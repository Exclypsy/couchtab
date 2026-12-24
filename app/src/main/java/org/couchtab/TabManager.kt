package org.couchtab

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.ContentDelegate.ContextElement
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse

class Tab(var session: GeckoSession) {
    var title = ""
    var url = ""
    var canGoBack = false
    var canGoForward = false
    var progress = 100
    var loading = false
    var scrollY = 0
    var fullScreen = false
    var mediaSession: MediaSession? = null
    var mediaPlaying = false

    /** The session must be (re)created and [url] loaded when the tab is shown: the content
     *  process died in the background, or the tab was restored lazily at startup. */
    var needsRecovery = false

    /** Opened by a page or an extension: BACK with no history closes it and returns to the opener. */
    var closeOnBack = false

    /** When the tab was last shown; the least recently used tabs are unloaded first. */
    var lastUsed = 0L

    /** Recent content-process deaths, to stop endless reloads of a page that runs out of memory. */
    val processDeaths = ArrayDeque<Long>()

    /** The page that was replaced by the "out of memory" notice, so it is what gets saved and retried. */
    var retryUrl: String? = null

    /** Address last written to the saved-tabs list; avoids saving on every progress update. */
    var savedUrl: String? = null

    /** For the load-time log lines. */
    var loadStartedAt = 0L
    var blockedCount = 0

    /** Opened from the start page: BACK on its first page returns to the bookmarks. */
    var startPageBelow = false

    /** Small screenshot for the tab switcher, taken when the tab was last shown. */
    var preview: android.graphics.Bitmap? = null

    val isStartPage: Boolean get() = Prefs.isStartPage(url)

    val displayTitle: String get() = title.ifBlank { url }.ifBlank { "…" }
}

/**
 * Owns all tabs (one [GeckoSession] each) and translates GeckoView callbacks into
 * simple [Listener] events for the UI.
 */
class TabManager(
    private val context: Context,
    private val runtime: GeckoRuntime,
    private val prefs: Prefs,
    private val listener: Listener,
) {
    interface Listener {
        fun onTabSelected(tab: Tab)
        fun onTabUpdated(tab: Tab)
        fun onTabsChanged()
        fun onFullScreen(tab: Tab, fullScreen: Boolean)
        fun onContextMenu(tab: Tab, element: ContextElement)
        fun onExternalResponse(tab: Tab, response: WebResponse)
        fun onMediaChanged(tab: Tab)

        /** A link with a non-web scheme (intent:, market:, mailto: ...). Returns a URL to load instead, if any. */
        fun onExternalUri(tab: Tab, uri: String): String?

        /** A page tried to open a window on another site and it was blocked. */
        fun onPopupBlocked(tab: Tab, uri: String)

        /** The page showed its first content. */
        fun onFirstPaint(tab: Tab)

        /** The engine's own blocking stopped a request to [uri]. */
        fun onEngineBlocked(uri: String)

        /** The page finished loading. */
        fun onPageLoaded(tab: Tab)
        val promptDelegate: GeckoSession.PromptDelegate
        val permissionDelegate: GeckoSession.PermissionDelegate
    }

    private val handler = Handler(Looper.getMainLooper())

    val tabs = mutableListOf<Tab>()

    var current: Tab? = null
        private set

    /** False while the app is not on the screen. */
    private var visible = true

    /**
     * The app left the screen or came back. While hidden, the current page and its media are
     * paused, and if Android kills the page it is loaded again only when the app is shown.
     */
    fun setVisible(visible: Boolean) {
        this.visible = visible
        val tab = current ?: return
        if (visible && tab.needsRecovery) return recover(tab)
        if (!tab.session.isOpen) return
        tab.session.setActive(visible)
        runtime.webExtensionController.setTabActive(tab.session, visible)
    }

    /** Installed extensions. Every session needs a tab delegate per extension (tabs.update / tabs.remove). */
    var extensions: List<WebExtension> = emptyList()
        set(value) {
            field = value
            tabs.forEach { if (it.session.isOpen) registerExtensionDelegates(it) }
        }

    fun createSession(): GeckoSession {
        val desktop = prefs.desktopMode
        val settings = GeckoSessionSettings.Builder()
            .userAgentMode(userAgentMode(desktop))
            .viewportMode(viewportMode(desktop))
            .useTrackingProtection(prefs.fastBlocking)
            // Background tabs stop playing media instead of decoding it unseen.
            .suspendMediaWhenInactive(true)
            .build()
        return GeckoSession(settings)
    }

    fun applyFastBlocking() {
        tabs.forEach { syncBlocking(it.session, it.url) }
        current?.session?.reload()
    }

    /** Whether the engine's ad/tracker blocking applies to [url] (off for excepted sites). */
    fun isBlockingOn(url: String): Boolean {
        if (!prefs.fastBlocking) return false
        val site = siteOf(url) ?: return true
        return site !in prefs.blockingExceptions
    }

    /** The site [url] belongs to, for the per-site blocking switch; null for non-web pages. */
    fun blockingSiteOf(url: String): String? =
        if (url.startsWith("http:") || url.startsWith("https:")) siteOf(url) else null

    /** Turns the engine's blocking on or off for [site] and reloads its open pages. */
    fun setSiteBlocking(site: String, on: Boolean) {
        prefs.blockingExceptions = if (on) prefs.blockingExceptions - site else prefs.blockingExceptions + site
        tabs.forEach {
            if (siteOf(it.url) == site && syncBlocking(it.session, it.url) && it.session.isOpen) it.session.reload()
        }
    }

    /** Applies the blocking choice for [url] to [session]; true if it changed. */
    private fun syncBlocking(session: GeckoSession, url: String): Boolean {
        val on = isBlockingOn(url)
        if (session.settings.useTrackingProtection == on) return false
        session.settings.setUseTrackingProtection(on)
        return true
    }

    fun applyDesktopMode() {
        val desktop = prefs.desktopMode
        tabs.forEach {
            it.session.settings.setUserAgentMode(userAgentMode(desktop))
            it.session.settings.setViewportMode(viewportMode(desktop))
        }
        current?.session?.reload()
    }

    /** Opens [url] in a new tab that we create and load ourselves. */
    fun newTab(url: String, select: Boolean = true): Tab {
        Log.i(TAG, "newTab $url select=$select")
        val session = createSession()
        val tab = addTab(session, url, select)
        session.open(runtime)
        session.loadUri(url)
        return tab
    }

    /**
     * Wraps a session that Gecko asked us for (window.open, an extension's tabs.create).
     * Gecko opens and loads such sessions itself, so we must not.
     */
    fun adoptSession(session: GeckoSession, url: String?, select: Boolean): Tab {
        Log.i(TAG, "adoptSession $url select=$select")
        return addTab(session, url, select).also { it.closeOnBack = true }
    }

    /** Restores a tab from the last run without loading it until it is first shown. */
    fun restoreTab(url: String): Tab {
        val tab = Tab(createSession())
        tab.url = url
        tab.needsRecovery = true
        tabs.add(tab)
        listener.onTabsChanged()
        return tab
    }

    private fun addTab(session: GeckoSession, url: String?, select: Boolean): Tab {
        val tab = Tab(session)
        tab.url = url.orEmpty()
        attachDelegates(tab)
        val index = current?.let { tabs.indexOf(it) + 1 } ?: tabs.size
        tabs.add(index.coerceIn(0, tabs.size), tab)
        whenOpen(tab) { registerExtensionDelegates(tab) }
        if (select || current == null) select(tab)
        listener.onTabsChanged()
        return tab
    }

    fun select(tab: Tab) {
        Log.i(TAG, "select #${tabs.indexOf(tab)} ${tab.url} recover=${tab.needsRecovery}")
        val previous = current
        current = tab
        tab.lastUsed = SystemClock.elapsedRealtime()
        if (previous != null && previous !== tab && previous.session.isOpen) {
            previous.session.setActive(false)
            runtime.webExtensionController.setTabActive(previous.session, false)
        }
        if (tab.needsRecovery) {
            recover(tab)
            unloadBackgroundTabs(MAX_LOADED_TABS - 1)
            return
        }
        whenOpen(tab) {
            if (current === tab) {
                tab.session.setActive(true)
                runtime.webExtensionController.setTabActive(tab.session, true)
                listener.onTabSelected(tab)
            }
        }
        unloadBackgroundTabs(MAX_LOADED_TABS - 1)
    }

    /**
     * Frees memory by closing the sessions of background tabs, keeping the [keep] most recently
     * used ones (and any that play media). Unloaded tabs keep their address and reload when shown.
     * A TV has 1.5–2 GB of RAM shared with the system, so only a few pages can stay loaded.
     */
    fun unloadBackgroundTabs(keep: Int = 0) {
        tabs.filter { it !== current && !it.needsRecovery && !it.mediaPlaying && it.session.isOpen }
            .sortedByDescending { it.lastUsed }
            .drop(keep)
            .forEach { tab ->
                Log.i(TAG, "unload #${tabs.indexOf(tab)} ${tab.url}")
                tab.needsRecovery = true
                runCatching { tab.session.close() }
            }
    }

    fun close(tab: Tab) {
        val index = tabs.indexOf(tab)
        if (index < 0) return
        tabs.removeAt(index)
        if (current === tab) {
            current = null
            val next = tabs.getOrNull(index) ?: tabs.getOrNull(index - 1)
            if (next != null) select(next) else newTab(prefs.homeUrl)
        }
        listener.onTabsChanged()
        if (tab.session.isOpen) tab.session.close()
    }

    fun findBySession(session: GeckoSession): Tab? = tabs.firstOrNull { it.session === session }

    /** Sessions given to Gecko are opened by Gecko shortly after we hand them over. */
    private fun whenOpen(tab: Tab, attempt: Int = 0, block: () -> Unit) {
        when {
            tab.session.isOpen -> block()
            attempt < 100 && tab in tabs -> handler.postDelayed({ whenOpen(tab, attempt + 1, block) }, 20)
        }
    }

    /**
     * Starts a fresh session for a tab whose content process died (TVs are low on RAM), or that was
     * unloaded or restored lazily. With [outOfMemory] a notice is shown instead of loading the
     * page again, which would only run out of memory once more.
     */
    private fun recover(tab: Tab, outOfMemory: Boolean = false) {
        tab.needsRecovery = false
        val old = tab.session
        val fresh = createSession()
        tab.session = fresh
        attachDelegates(tab)
        fresh.open(runtime)
        registerExtensionDelegates(tab)
        val target = tab.retryUrl ?: tab.url.ifBlank { prefs.homeUrl }
        if (outOfMemory) {
            tab.retryUrl = target
            tab.processDeaths.clear()
            fresh.loadUri(outOfMemoryPage(target))
        } else {
            fresh.loadUri(target)
        }
        if (current === tab) {
            fresh.setActive(true)
            runtime.webExtensionController.setTabActive(fresh, true)
            listener.onTabSelected(tab)
        }
        runCatching { if (old.isOpen) old.close() }
    }

    private fun onProcessGone(tab: Tab) {
        Log.w(TAG, "content process gone for #${tabs.indexOf(tab)} ${tab.url}")
        val now = SystemClock.elapsedRealtime()
        while (tab.processDeaths.isNotEmpty() && now - tab.processDeaths.first() > CRASH_WINDOW_MS) {
            tab.processDeaths.removeFirst()
        }
        tab.processDeaths.addLast(now)
        if (current !== tab || !visible) {
            tab.needsRecovery = true
            return
        }
        val outOfMemory = tab.processDeaths.size >= MAX_CRASHES_IN_WINDOW
        handler.post { if (current === tab) recover(tab, outOfMemory) else tab.needsRecovery = true }
    }

    private fun registerExtensionDelegates(tab: Tab) {
        val controller = tab.session.webExtensionController
        extensions.forEach { extension ->
            controller.setTabDelegate(extension, object : WebExtension.SessionTabDelegate {
                override fun onCloseTab(source: WebExtension?, session: GeckoSession): GeckoResult<AllowOrDeny> {
                    handler.post { close(tab) }
                    return GeckoResult.allow()
                }

                override fun onUpdateTab(
                    source: WebExtension,
                    session: GeckoSession,
                    details: WebExtension.UpdateTabDetails,
                ): GeckoResult<AllowOrDeny> {
                    if (details.active == true) handler.post { select(tab) }
                    return GeckoResult.allow()
                }
            })
        }
    }

    private fun attachDelegates(tab: Tab) {
        val session = tab.session

        session.setContentDelegate(object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                tab.title = title.orEmpty()
                listener.onTabUpdated(tab)
            }

            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
                tab.fullScreen = fullScreen
                listener.onFullScreen(tab, fullScreen)
            }

            override fun onCloseRequest(session: GeckoSession) {
                handler.post { close(tab) }
            }

            override fun onContextMenu(session: GeckoSession, screenX: Int, screenY: Int, element: ContextElement) {
                listener.onContextMenu(tab, element)
            }

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                listener.onExternalResponse(tab, response)
            }

            override fun onFirstContentfulPaint(session: GeckoSession) {
                Log.i(TAG, "first paint +${SystemClock.elapsedRealtime() - tab.loadStartedAt} ms ${tab.url}")
                listener.onFirstPaint(tab)
            }

            override fun onCrash(session: GeckoSession) = onProcessGone(tab)

            override fun onKill(session: GeckoSession) = onProcessGone(tab)
        })

        session.setNavigationDelegate(object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                tab.url = url.orEmpty()
                // Covers navigations that skip onLoadRequest (history, restored tabs).
                if (tab.url.startsWith("http")) syncBlocking(session, tab.url)
                if (!tab.url.startsWith("data:")) tab.retryUrl = null
                listener.onTabUpdated(tab)
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                tab.canGoBack = canGoBack
                listener.onTabUpdated(tab)
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                tab.canGoForward = canGoForward
                listener.onTabUpdated(tab)
            }

            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny>? {
                val scheme = request.uri.substringBefore(':', "").lowercase()
                if (scheme == "http" || scheme == "https") {
                    // Set before the page starts loading, so its own requests follow the site's choice.
                    if (request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_CURRENT) {
                        syncBlocking(session, request.uri)
                    }
                    return null
                }
                if (scheme in WEB_SCHEMES) return null // let Gecko load it
                val replacement = listener.onExternalUri(tab, request.uri)
                if (replacement != null) handler.post { session.loadUri(replacement) }
                return GeckoResult.deny()
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                // Pop-ups to other sites are almost always ads on a TV: block them, which also
                // keeps them from filling the memory with extra tabs.
                if (prefs.blockPopups && !isAllowedNewWindow(tab.url, uri)) {
                    Log.i(TAG, "pop-up blocked: $uri (opener ${tab.url})")
                    listener.onPopupBlocked(tab, uri)
                    return null
                }
                val newSession = createSession()
                adoptSession(newSession, uri, select = true)
                return GeckoResult.fromValue(newSession)
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError,
            ): GeckoResult<String> = GeckoResult.fromValue(errorPage(uri, error))
        })

        session.setProgressDelegate(object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                tab.loadStartedAt = SystemClock.elapsedRealtime()
                tab.blockedCount = 0
                Log.i(TAG, "load start $url")
                tab.loading = true
                tab.progress = 5
                tab.scrollY = 0
                listener.onTabUpdated(tab)
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                Log.i(TAG, "load done +${SystemClock.elapsedRealtime() - tab.loadStartedAt} ms ok=$success blocked=${tab.blockedCount} ${tab.url}")
                tab.loading = false
                tab.progress = 100
                listener.onTabUpdated(tab)
                if (success) listener.onPageLoaded(tab)
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                tab.progress = progress
                listener.onTabUpdated(tab)
            }
        })

        session.setScrollDelegate(object : GeckoSession.ScrollDelegate {
            override fun onScrollChanged(session: GeckoSession, scrollX: Int, scrollY: Int) {
                tab.scrollY = scrollY
            }
        })

        session.setMediaSessionDelegate(object : MediaSession.Delegate {
            override fun onActivated(session: GeckoSession, mediaSession: MediaSession) {
                tab.mediaSession = mediaSession
                listener.onMediaChanged(tab)
            }

            override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) {
                tab.mediaSession = null
                tab.mediaPlaying = false
                listener.onMediaChanged(tab)
            }

            override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
                tab.mediaPlaying = true
                listener.onMediaChanged(tab)
            }

            override fun onPause(session: GeckoSession, mediaSession: MediaSession) {
                tab.mediaPlaying = false
                listener.onMediaChanged(tab)
            }

            override fun onStop(session: GeckoSession, mediaSession: MediaSession) {
                tab.mediaPlaying = false
                listener.onMediaChanged(tab)
            }
        })

        session.setContentBlockingDelegate(object : ContentBlocking.Delegate {
            override fun onContentBlocked(session: GeckoSession, event: ContentBlocking.BlockEvent) {
                tab.blockedCount++
                if (event.isBlocking && event.antiTrackingCategory and CouchtabApp.BLOCKED_CATEGORIES != 0) {
                    listener.onEngineBlocked(event.uri)
                }
                if (BuildConfig.DEBUG && tab.blockedCount <= 60) {
                    Log.i(TAG, "blocked at=${event.antiTrackingCategory} sb=${event.safeBrowsingCategory} " +
                        "cookie=${event.cookieBehaviorCategory} block=${event.isBlocking} ${event.uri}")
                }
            }
        })

        session.setPromptDelegate(listener.promptDelegate)
        session.setPermissionDelegate(listener.permissionDelegate)
    }

    private fun errorPage(uri: String?, error: WebRequestError): String = noticePage(
        title = context.getString(R.string.load_error_title),
        address = uri.orEmpty(),
        text = context.getString(R.string.load_error_text, "${error.category}/0x${Integer.toHexString(error.code)}"),
    )

    private fun outOfMemoryPage(uri: String): String = noticePage(
        title = context.getString(R.string.memory_error_title),
        address = uri,
        text = context.getString(R.string.memory_error_text),
        retryUrl = uri,
    )

    private fun noticePage(title: String, address: String, text: String, retryUrl: String? = null): String {
        val enc = { value: String -> TextUtils.htmlEncode(value) }
        val retry = retryUrl?.let {
            """<p><a href="${enc(it)}">${enc(context.getString(R.string.memory_error_retry))}</a></p>"""
        }.orEmpty()
        val html = """
            <!doctype html><html><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width">
            <title>${enc(title)}</title>
            <style>
              body{background:#0f1115;color:#f4f2ee;font:20px sans-serif;display:flex;
                   align-items:center;justify-content:center;height:90vh;margin:0}
              div{max-width:70%} h1{font-size:30px} code{color:#9aa0aa;word-break:break-all}
              a{display:inline-block;margin-top:12px;padding:14px 28px;border-radius:28px;
                background:#f4f2ee;color:#0f1115;text-decoration:none;font-weight:bold}
            </style></head><body><div>
            <h1>${enc(title)}</h1>
            <p><code>${enc(address)}</code></p>
            <p>${enc(text)}</p>
            $retry
            </div></body></html>
        """.trimIndent()
        return "data:text/html;charset=utf-8," + Uri.encode(html)
    }

    /** New windows are allowed to the opener's own site and from/to extension pages. */
    private fun isAllowedNewWindow(openerUrl: String, targetUrl: String): Boolean {
        if (openerUrl.startsWith("moz-extension:") || targetUrl.startsWith("moz-extension:")) return true
        val opener = siteOf(openerUrl) ?: return false
        return opener == siteOf(targetUrl)
    }

    /** Rough "registrable domain": www.news.example.co.uk -> example.co.uk, m.sme.sk -> sme.sk. */
    private fun siteOf(url: String): String? {
        val host = Uri.parse(url).host?.lowercase()?.trimEnd('.') ?: return null
        val labels = host.split('.')
        if (labels.size <= 2) return host
        val secondLevel = labels[labels.size - 2]
        val keep = if (labels.last().length == 2 && secondLevel in SECOND_LEVEL_SUFFIXES) 3 else 2
        return labels.takeLast(keep).joinToString(".")
    }

    private fun userAgentMode(desktop: Boolean) =
        if (desktop) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE

    private fun viewportMode(desktop: Boolean) =
        if (desktop) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE

    companion object {
        private const val TAG = "couchtab"

        /** Pages kept loaded at once (the visible one included). */
        const val MAX_LOADED_TABS = 2
        private const val CRASH_WINDOW_MS = 60_000L
        private const val MAX_CRASHES_IN_WINDOW = 2
        private val SECOND_LEVEL_SUFFIXES = setOf("co", "com", "net", "org", "gov", "edu", "ac", "or", "ne", "go")

        private val WEB_SCHEMES = setOf(
            "http", "https", "about", "data", "blob", "file", "moz-extension", "resource",
            "javascript", "view-source", "chrome",
        )
    }
}
