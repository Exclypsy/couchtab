package org.couchtab

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import org.mozilla.geckoview.AllowOrDeny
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

    val isStartPage: Boolean get() = Prefs.isStartPage(url)

    val displayTitle: String get() = title.ifBlank { url }.ifBlank { "…" }
}

/**
 * Owns all tabs (one [GeckoSession] each) and translates GeckoView callbacks into
 * simple [Listener] events for the UI.
 */
class TabManager(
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
        val promptDelegate: GeckoSession.PromptDelegate
        val permissionDelegate: GeckoSession.PermissionDelegate
    }

    private val handler = Handler(Looper.getMainLooper())

    val tabs = mutableListOf<Tab>()

    var current: Tab? = null
        private set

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
            .build()
        return GeckoSession(settings)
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
    fun adoptSession(session: GeckoSession, url: String?, select: Boolean): Tab =
        addTab(session, url, select).also { it.closeOnBack = true }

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
        val previous = current
        current = tab
        if (previous != null && previous !== tab && previous.session.isOpen) {
            previous.session.setActive(false)
            runtime.webExtensionController.setTabActive(previous.session, false)
        }
        if (tab.needsRecovery) {
            recover(tab)
            return
        }
        whenOpen(tab) {
            if (current === tab) {
                tab.session.setActive(true)
                runtime.webExtensionController.setTabActive(tab.session, true)
                listener.onTabSelected(tab)
            }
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

    /** The content process crashed or was killed (TVs are low on RAM): start a fresh session. */
    private fun recover(tab: Tab) {
        tab.needsRecovery = false
        val old = tab.session
        val fresh = createSession()
        tab.session = fresh
        attachDelegates(tab)
        fresh.open(runtime)
        registerExtensionDelegates(tab)
        fresh.loadUri(tab.url.ifBlank { prefs.homeUrl })
        if (current === tab) {
            fresh.setActive(true)
            runtime.webExtensionController.setTabActive(fresh, true)
            listener.onTabSelected(tab)
        }
        runCatching { if (old.isOpen) old.close() }
    }

    private fun onProcessGone(tab: Tab) {
        if (current === tab) handler.post { recover(tab) } else tab.needsRecovery = true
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
                if (scheme in WEB_SCHEMES) return null // let Gecko load it
                val replacement = listener.onExternalUri(tab, request.uri)
                if (replacement != null) handler.post { session.loadUri(replacement) }
                return GeckoResult.deny()
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession> {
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
                tab.loading = true
                tab.progress = 5
                tab.scrollY = 0
                listener.onTabUpdated(tab)
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                tab.loading = false
                tab.progress = 100
                listener.onTabUpdated(tab)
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

        session.setPromptDelegate(listener.promptDelegate)
        session.setPermissionDelegate(listener.permissionDelegate)
    }

    private fun errorPage(uri: String?, error: WebRequestError): String {
        val target = TextUtils.htmlEncode(uri.orEmpty())
        val html = """
            <!doctype html><html><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width">
            <title>Page not available</title>
            <style>
              body{background:#0f1115;color:#f4f2ee;font:20px sans-serif;display:flex;
                   align-items:center;justify-content:center;height:90vh;margin:0}
              div{max-width:70%} h1{font-size:30px} code{color:#9ab}
            </style></head><body><div>
            <h1>This page could not be loaded</h1>
            <p><code>$target</code></p>
            <p>Error ${error.category}/0x${Integer.toHexString(error.code)}. Check the address or the network connection.</p>
            </div></body></html>
        """.trimIndent()
        return "data:text/html;charset=utf-8," + Uri.encode(html)
    }

    private fun userAgentMode(desktop: Boolean) =
        if (desktop) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE

    private fun viewportMode(desktop: Boolean) =
        if (desktop) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE

    companion object {
        private val WEB_SCHEMES = setOf(
            "http", "https", "about", "data", "blob", "file", "moz-extension", "resource",
            "javascript", "view-source", "chrome",
        )
    }
}
