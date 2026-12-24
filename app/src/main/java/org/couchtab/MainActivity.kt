package org.couchtab

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import org.mozilla.geckoview.AllowOrDeny
import org.couchtab.Ui.showFocused
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.ContentDelegate.ContextElement
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.PanZoomController
import org.mozilla.geckoview.ScreenLength
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebResponse

class MainActivity : Activity(),
    TabManager.Listener,
    ExtensionsManager.Host,
    CursorView.Callback,
    StartPageView.Listener,
    TabSwitcher.Listener {

    private val app get() = application as CouchtabApp
    private val prefs get() = app.prefs
    private val runtime get() = app.runtime

    private lateinit var geckoView: GeckoView
    private lateinit var popupPanel: View
    private lateinit var popupView: GeckoView
    private lateinit var cursor: CursorView
    private lateinit var startPage: StartPageView
    private lateinit var toolbar: View
    private lateinit var progress: ProgressBar
    private lateinit var urlButton: TextView
    private lateinit var backButton: ImageButton
    private lateinit var forwardButton: ImageButton
    private lateinit var reloadButton: ImageButton
    private lateinit var bookmarkButton: ImageButton
    private lateinit var modeButton: ImageButton
    private lateinit var tabsButton: TextView
    private lateinit var extensionActions: LinearLayout

    private lateinit var tabs: TabManager
    private lateinit var extensions: ExtensionsManager
    private lateinit var prompts: PromptHandler
    private lateinit var tabSwitcher: TabSwitcher

    override val promptDelegate: GeckoSession.PromptDelegate get() = prompts
    override val permissionDelegate: GeckoSession.PermissionDelegate get() = prompts

    /** Arrow keys move a pointer (true) or go straight to the page (false, for TV-style sites). */
    private var cursorMode = true
    private var toolbarVisible = false

    private var popupSession: GeckoSession? = null
    private var popupExtensionId: String? = null
    private var extensionsDialog: AlertDialog? = null

    private var touchTarget: GeckoView? = null
    private var touchDownTime = 0L
    private var lastHoverTime = 0L
    private var lastBackTime = 0L
    private var backLongPressed = false
    /** The bookmark tile the current page was opened from, and when: it gets this page's picture
     *  even when the site redirected to another address. */
    private var openedBookmark: Triple<Tab, String, Long>? = null

    /** Tabs are saved shortly after every change, so they survive the app being killed. */
    private val saveTabsTask = Runnable { saveTabs() }

    private fun scheduleSaveTabs() {
        geckoView.removeCallbacks(saveTabsTask)
        geckoView.postDelayed(saveTabsTask, 1000)
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        geckoView = findViewById(R.id.gecko)
        popupPanel = findViewById(R.id.popup_panel)
        popupView = findViewById(R.id.popup_gecko)
        cursor = findViewById(R.id.cursor)
        startPage = findViewById(R.id.start_page)
        toolbar = findViewById(R.id.toolbar)
        progress = findViewById(R.id.progress)
        urlButton = findViewById(R.id.url)
        backButton = findViewById(R.id.btn_back)
        forwardButton = findViewById(R.id.btn_forward)
        reloadButton = findViewById(R.id.btn_reload)
        bookmarkButton = findViewById(R.id.btn_bookmark)
        modeButton = findViewById(R.id.btn_mode)
        tabsButton = findViewById(R.id.btn_tabs)
        extensionActions = findViewById(R.id.extension_actions)

        geckoView.coverUntilFirstPaint(getColor(R.color.background))
        // Two SurfaceViews cannot be stacked reliably; the popup renders into a TextureView.
        popupView.setViewBackend(GeckoView.BACKEND_TEXTURE_VIEW)

        cursor.callback = this
        cursor.speedFactor = prefs.cursorSpeed
        startPage.listener = this

        prompts = PromptHandler(this)
        if (app.lowRam) prompts.denyStoredMutedAutoplay(runtime.storageController)
        tabs = TabManager(this, runtime, prefs, this)
        extensions = ExtensionsManager(this, runtime, prefs, this)
        tabSwitcher = TabSwitcher(this, tabs, this)
        extensions.start()

        setupToolbar()
        android.util.Log.i("couchtab", "activity created ${SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()} ms after process start")
        // Opened with a link from another app: open only that link. Started from the TV home
        // screen: show the bookmarks at once instead of reloading the last page, which keeps a
        // TV busy for many seconds while the engine and the ad blocker are still starting.
        // The previous tabs stay in the tab switcher.
        val opensLink = intent?.action == Intent.ACTION_VIEW && intent?.dataString != null
        restoreTabs()
        if (!opensLink) openHome()
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        tabs.setVisible(true)
        memoryCheck.run()
    }

    override fun onPause() {
        super.onPause()
        saveTabs()
    }

    override fun onStop() {
        super.onStop()
        geckoView.removeCallbacks(memoryCheck)
        tabs.setVisible(false)
        tabs.unloadBackgroundTabs()
        releaseEngineMemory()
    }

    override fun onDestroy() {
        if (isFinishing) {
            closePopup()
            geckoView.releaseSession()
            tabs.tabs.forEach { if (it.session.isOpen) it.session.close() }
        }
        super.onDestroy()
    }

    private fun handleIntent(intent: Intent?) {
        if (BuildConfig.DEBUG && intent != null) applyDebugExtras(intent)
        val url = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString ?: return
        if (BuildConfig.DEBUG && intent.getBooleanExtra("couchtab.reuse", false) && tabs.current != null) {
            load(url) // measurements: keep using one tab
        } else {
            tabs.newTab(url)
        }
    }

    /** Debug builds only: switch settings from adb to compare page load times, e.g.
     *  `am start -a android.intent.action.VIEW -d URL --ez couchtab.fast false`. */
    private fun applyDebugExtras(intent: Intent) {
        if (intent.hasExtra("couchtab.fast")) {
            setFastBlocking(intent.getBooleanExtra("couchtab.fast", true))
        }
        if (intent.hasExtra("couchtab.desktop")) {
            prefs.desktopMode = intent.getBooleanExtra("couchtab.desktop", true)
            tabs.applyDesktopMode()
        }
        if (intent.getBooleanExtra("couchtab.closeall", false)) {
            tabs.tabs.toList().forEach { tabs.close(it) }
        }
        intent.getStringExtra("couchtab.adnauseam")?.let { state ->
            extensions.installed.firstOrNull { it.id == ExtensionsManager.ADNAUSEAM_ID }
                ?.let { extensions.setEnabled(it, state == "on") }
        }
    }

    /** Restores the tabs of the last run without loading any of them. */
    private fun restoreTabs() {
        prefs.savedTabs.forEach { tabs.restoreTab(it) }
    }

    /** Shows the start page (reusing an empty tab) or the custom home page in a new tab. */
    private fun openHome() {
        val home = prefs.homeUrl
        if (Prefs.isStartPage(home)) {
            val empty = tabs.tabs.lastOrNull { it.isStartPage }
            if (empty != null) tabs.select(empty) else tabs.newTab(Prefs.START_PAGE)
        } else {
            tabs.newTab(home)
        }
    }

    private fun saveTabs() {
        if (!::tabs.isInitialized || tabs.tabs.isEmpty()) return
        prefs.savedTabs = tabs.tabs.map { it.retryUrl ?: it.url.ifBlank { Prefs.START_PAGE } }
        prefs.savedTabIndex = tabs.tabs.indexOf(tabs.current).coerceAtLeast(0)
    }

    // ---------------------------------------------------------------- toolbar

    private fun setupToolbar() {
        backButton.setOnClickListener { tabs.current?.takeIf { it.canGoBack }?.session?.goBack() }
        forwardButton.setOnClickListener { tabs.current?.takeIf { it.canGoForward }?.session?.goForward() }
        reloadButton.setOnClickListener {
            val tab = tabs.current ?: return@setOnClickListener
            if (tab.loading) tab.session.stop() else tab.session.reload()
        }
        findViewById<View>(R.id.btn_home).setOnClickListener { load(prefs.homeUrl) }
        urlButton.setOnClickListener { openAddressDialog() }
        bookmarkButton.setOnClickListener { toggleBookmark() }
        tabsButton.setOnClickListener { showTabSwitcher() }
        findViewById<View>(R.id.btn_extensions).setOnClickListener { showExtensionsDialog() }
        modeButton.setOnClickListener { toggleCursorMode() }
        findViewById<View>(R.id.btn_settings).setOnClickListener { showSettingsDialog() }
    }

    private fun showToolbar(focus: Boolean = true) {
        toolbarVisible = true
        toolbar.visibility = View.VISIBLE
        cursor.stop()
        if (focus) urlButton.requestFocus()
        updateCursorVisibility()
    }

    private fun hideToolbar() {
        if (startPage.visibility == View.VISIBLE) return // the start page always shows the toolbar
        toolbarVisible = false
        toolbar.visibility = View.GONE
        geckoView.requestFocus()
        updateCursorVisibility()
    }

    private fun toggleToolbar() {
        when {
            // On the start page the toolbar is always shown: MENU jumps into it, or back to the tiles.
            startPage.visibility == View.VISIBLE ->
                if (toolbar.hasFocus()) startPage.focusGrid() else urlButton.requestFocus()
            toolbarVisible -> hideToolbar()
            else -> showToolbar()
        }
    }

    private fun toggleCursorMode() {
        cursorMode = !cursorMode
        modeButton.setImageResource(if (cursorMode) R.drawable.ic_mouse else R.drawable.ic_dpad)
        toast(getString(if (cursorMode) R.string.mode_cursor else R.string.mode_dpad))
        updateCursorVisibility()
    }

    private fun updateCursorVisibility() {
        val show = (cursorMode || popupPanel.visibility == View.VISIBLE) &&
            !toolbarVisible && startPage.visibility != View.VISIBLE
        cursor.visibility = if (show) View.VISIBLE else View.GONE
        if (show) cursor.reveal()
    }

    // Last values shown in the toolbar. Pages report progress and titles many times a second;
    // touching views only when something changed keeps the UI thread free for the remote.
    private var shownReloadIcon = 0
    private var shownStarIcon = 0
    private var shownAddress: String? = null

    private fun updateUi() {
        val tab = tabs.current ?: return
        backButton.alpha = if (tab.canGoBack) 1f else 0.35f
        forwardButton.alpha = if (tab.canGoForward) 1f else 0.35f
        val reloadIcon = if (tab.loading) R.drawable.ic_close else R.drawable.ic_refresh
        if (reloadIcon != shownReloadIcon) {
            shownReloadIcon = reloadIcon
            reloadButton.setImageResource(reloadIcon)
        }
        val address = if (tab.isStartPage) getString(R.string.address_hint) else tab.url
        if (address != shownAddress) {
            shownAddress = address
            urlButton.text = address
        }
        val starIcon = if (!tab.isStartPage && prefs.isBookmarked(tab.url)) R.drawable.ic_star else R.drawable.ic_star_border
        if (starIcon != shownStarIcon) {
            shownStarIcon = starIcon
            bookmarkButton.setImageResource(starIcon)
        }
        val count = tabs.tabs.size.toString()
        if (tabsButton.text != count) tabsButton.text = count
        val progressVisibility = if (tab.loading && !tab.fullScreen) View.VISIBLE else View.GONE
        if (progress.visibility != progressVisibility) progress.visibility = progressVisibility
        if (progress.progress != tab.progress) progress.progress = tab.progress
        updateStartPage(tab)
        updateKeepScreenOn()
    }

    private fun updateStartPage(tab: Tab) {
        val show = tab.isStartPage
        val visible = startPage.visibility == View.VISIBLE
        if (show == visible) return
        if (show) {
            startPage.setBookmarks(prefs.bookmarks)
            startPage.visibility = View.VISIBLE
            showToolbar(focus = false)
            // The grid can only take focus once it has been laid out.
            startPage.post { startPage.focusGrid() }
        } else {
            startPage.visibility = View.GONE
            hideToolbar()
        }
        updateCursorVisibility()
    }

    private fun updateKeepScreenOn() {
        val tab = tabs.current
        val keepOn = tab != null && (tab.mediaPlaying || tab.fullScreen)
        if (keepOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    /** Loads [url] in the current tab. The start page is hidden right away. */
    private fun load(url: String) {
        val tab = tabs.current ?: run { tabs.newTab(url); return }
        if (tab.isStartPage && !Prefs.isStartPage(url)) tab.startPageBelow = true
        tab.url = url
        tab.session.loadUri(url)
        hideToolbarAfterLoad()
        updateUi()
    }

    private fun hideToolbarAfterLoad() {
        if (!Prefs.isStartPage(tabs.current?.url.orEmpty())) {
            startPage.visibility = View.GONE
            hideToolbar()
        }
    }

    private fun openAddressDialog() {
        val tab = tabs.current
        val initial = if (tab == null || tab.isStartPage) "" else tab.url
        Ui.input(this, getString(R.string.address_title), initial, getString(R.string.address_hint), uri = true) { text ->
            UrlUtils.fromInput(text, prefs.searchEngine)?.let { load(it) }
        }
    }

    // ---------------------------------------------------------------- bookmarks

    private fun toggleBookmark() {
        val tab = tabs.current ?: return
        if (tab.isStartPage) {
            onAddBookmark()
            return
        }
        if (prefs.isBookmarked(tab.url)) {
            prefs.removeBookmark(tab.url)
            Thumbnails.delete(this, tab.url)
            toast(getString(R.string.bookmark_removed))
        } else {
            prefs.addBookmark(Bookmark(tab.title.ifBlank { tab.url }, tab.url))
            captureThumbnails(listOf(tab.url))
            toast(getString(R.string.bookmark_added))
        }
        updateUi()
    }

    /** Bookmarks whose tile should show the page that is open in [tab]. */
    private fun thumbnailTargets(tab: Tab): List<String> {
        if (tab.isStartPage || !(tab.url.startsWith("http://") || tab.url.startsWith("https://"))) return emptyList()
        val pageKey = Thumbnails.key(tab.url)
        val urls = prefs.bookmarks.map { it.url }.filter { Thumbnails.key(it) == pageKey }.toMutableList()
        openedBookmark?.let { (openedTab, url, at) ->
            if (openedTab === tab && SystemClock.uptimeMillis() - at < OPENED_BOOKMARK_WINDOW_MS && url !in urls) urls += url
        }
        return urls
    }

    /**
     * Pictures for bookmark tiles. Heavy pages (YouTube, news sites) first show grey placeholders
     * and fill in their content many seconds later on a TV, so the picture is taken several times
     * during a visit and each one replaces the one before: a while after the first paint, after
     * the page finished loading, and once more later. Every visit refreshes it.
     */
    private fun scheduleThumbnail(tab: Tab, delayMs: Long) {
        if (tab !== tabs.current || thumbnailTargets(tab).isEmpty()) return
        val pageUrl = tab.url
        geckoView.postDelayed({
            if (tabs.current !== tab || tab.url != pageUrl || tab.fullScreen || startPage.visibility == View.VISIBLE) {
                return@postDelayed
            }
            val targets = thumbnailTargets(tab)
            if (targets.isNotEmpty()) captureThumbnails(targets)
        }, delayMs)
    }

    private fun captureThumbnails(urls: List<String>) {
        geckoView.capturePixels().accept({ bitmap ->
            // Nothing painted yet: one of the later pictures of this visit will do.
            if (bitmap == null || runCatching { Thumbnails.isBlank(bitmap) }.getOrDefault(true)) return@accept
            android.util.Log.i("couchtab", "bookmark picture saved for ${urls.joinToString()}")
            Thumbnails.saveAsync(this, urls, bitmap) {
                if (startPage.visibility == View.VISIBLE) startPage.setBookmarks(prefs.bookmarks)
            }
        }, { /* the page has no frame yet */ })
    }

    private fun editBookmarkDialog(existing: Bookmark?, index: Int) {
        val name = Ui.editText(this, existing?.title.orEmpty(), getString(R.string.bookmark_name)).apply {
            imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        val address = Ui.editText(this, existing?.url ?: "https://", getString(R.string.bookmark_address), uri = true)
        val dialog = Ui.dialog(this)
            .setTitle(if (existing == null) R.string.add_bookmark else R.string.edit_bookmark)
            .setView(Ui.column(this, name, address))
            .setPositiveButton(R.string.save) { _, _ ->
                val url = UrlUtils.fromInput(address.text.toString(), prefs.searchEngine) ?: return@setPositiveButton
                val title = name.text.toString().ifBlank { Uri.parse(url).host.orEmpty() }
                val list = prefs.bookmarks.toMutableList()
                val updated = Bookmark(title, url)
                if (existing != null && index in list.indices) {
                    if (existing.url != url) Thumbnails.delete(this, existing.url)
                    list[index] = updated
                } else {
                    list.removeAll { it.url == url }
                    list += updated
                }
                prefs.bookmarks = list
                refreshStartPage(list.indexOf(updated))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        // Keyboard "Next" jumps to the address, "Done" saves.
        address.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.performClick()
                true
            } else {
                false
            }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
        name.requestFocus()
    }

    private fun refreshStartPage(focusIndex: Int = 0) {
        startPage.setBookmarks(prefs.bookmarks)
        if (startPage.visibility == View.VISIBLE) startPage.focusGrid(focusIndex)
        updateUi()
    }


    override fun onOpenBookmark(bookmark: Bookmark) {
        load(bookmark.url)
        tabs.current?.let { openedBookmark = Triple(it, bookmark.url, SystemClock.uptimeMillis()) }
    }

    override fun onAddBookmark() = editBookmarkDialog(null, -1)

    override fun onBookmarkOptions(bookmark: Bookmark, index: Int) {
        val options = arrayOf(
            getString(R.string.open_in_new_tab),
            getString(R.string.edit_bookmark),
            getString(R.string.move_left),
            getString(R.string.move_right),
            getString(R.string.delete),
        )
        Ui.dialog(this)
            .setTitle(bookmark.title)
            .setItems(options) { _, which ->
                val list = prefs.bookmarks.toMutableList()
                when (which) {
                    0 -> tabs.newTab(bookmark.url)
                    1 -> editBookmarkDialog(bookmark, index)
                    2, 3 -> {
                        val target = if (which == 2) index - 1 else index + 1
                        if (index in list.indices && target in list.indices) {
                            list.add(target, list.removeAt(index))
                            prefs.bookmarks = list
                            refreshStartPage(target)
                        }
                    }
                    4 -> {
                        prefs.removeBookmark(bookmark.url)
                        Thumbnails.delete(this, bookmark.url)
                        refreshStartPage((index - 1).coerceAtLeast(0))
                    }
                }
            }
            .showFocused()
    }

    // ---------------------------------------------------------------- tabs

    private fun showTabSwitcher() {
        tabSwitcher.show()
        // A fresh picture of the page that is open now, for its card.
        val tab = tabs.current ?: return
        if (tab.isStartPage) return
        geckoView.capturePixels().accept({ bitmap ->
            if (bitmap == null || runCatching { Thumbnails.isBlank(bitmap) }.getOrDefault(true)) return@accept
            Thumbnails.previewAsync(bitmap) { preview ->
                tab.preview = preview
                tabSwitcher.updatePreview(tab)
            }
        }, { })
    }

    override fun onSwitcherSelect(tab: Tab) = tabs.select(tab)

    override fun onSwitcherClose(tab: Tab) = tabs.close(tab)

    override fun onSwitcherNewTab() {
        tabs.newTab(prefs.homeUrl)
    }

    override fun onSwitcherCloseOthers(keep: Tab) {
        tabs.tabs.filter { it !== keep }.forEach { tabs.close(it) }
    }

    // ---------------------------------------------------------------- TabManager.Listener

    override fun onTabSelected(tab: Tab) {
        if (geckoView.session !== tab.session) {
            geckoView.releaseSession()
            geckoView.setSession(tab.session)
            redrawWindowSoon()
        }
        if (!tab.isStartPage) {
            startPage.visibility = View.GONE
            hideToolbar()
        }
        updateUi()
    }

    override fun onTabUpdated(tab: Tab) {
        if (tab.url != tab.savedUrl) {
            tab.savedUrl = tab.url
            scheduleSaveTabs()
        }
        if (tab !== tabs.current) return
        updateUi()
    }

    override fun onFirstPaint(tab: Tab) {
        // The previous page is gone now, but its images and textures are still in memory.
        freeMemoryIfLow(minGapMs = 10_000)
        scheduleThumbnail(tab, 6_000)
        scheduleThumbnail(tab, 15_000)
    }

    override fun onPageLoaded(tab: Tab) = scheduleThumbnail(tab, 4_000)

    private fun setFastBlocking(on: Boolean) {
        prefs.fastBlocking = on
        extensions.applyHiddenHosts()
        tabs.applyFastBlocking()
    }

    override fun onEngineBlocked(uri: String) = extensions.hideBlockedHost(uri)

    override fun onTabsChanged() {
        if (!::tabsButton.isInitialized) return // called while tabs are restored in onCreate
        tabsButton.text = tabs.tabs.size.toString()
        scheduleSaveTabs()
        if (::tabSwitcher.isInitialized) tabSwitcher.refresh()
    }

    override fun onFullScreen(tab: Tab, fullScreen: Boolean) {
        android.util.Log.i("couchtab", "onFullScreen $fullScreen")
        if (tab !== tabs.current) return
        if (fullScreen) hideToolbar()
        // A TV has no system bars and the app is already full screen. Toggling them anyway makes
        // the window re-layout, which forces Gecko to rebuild its rendering surface (seconds on a
        // weak TV chip) every time a video enters or leaves full screen.
        if (!isTv) {
            if (fullScreen) hideSystemBars() else showSystemBars()
        }
        updateUi()
        redrawWindowSoon()
    }

    /**
     * Android applies a new position/size of the web page's surface only together with the next
     * frame of this window. When nothing in our own views changes (toolbar hidden, pointer faded),
     * no frame comes and the screen stays frozen for seconds, e.g. after leaving full-screen video.
     * Drawing a few frames right away lets the change through.
     */
    private fun redrawWindowSoon() {
        val root = window.decorView
        root.invalidate()
        root.postOnAnimation { root.invalidate() }
        root.postDelayed({ root.invalidate() }, 120)
        root.postDelayed({ root.invalidate() }, 400)
    }

    private val isTv: Boolean by lazy {
        (getSystemService(UI_MODE_SERVICE) as android.app.UiModeManager).currentModeType ==
            android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
    }

    override fun onContextMenu(tab: Tab, element: ContextElement) {
        val link = element.linkUri
        val media = element.srcUri.takeIf { element.type != ContextElement.TYPE_NONE }
        if (link == null && media == null) return
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (link != null) {
            actions += getString(R.string.open_in_new_tab) to { tabs.newTab(link).closeOnBack = true }
            actions += getString(R.string.bookmark_link) to {
                prefs.addBookmark(Bookmark(element.linkText?.takeIf { it.isNotBlank() } ?: link, link))
                toast(getString(R.string.bookmark_added))
            }
        }
        if (media != null) {
            actions += getString(R.string.open_media) to { tabs.newTab(media).closeOnBack = true }
        }
        Ui.dialog(this)
            .setTitle(link ?: media)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .showFocused()
    }

    override fun onExternalResponse(tab: Tab, response: WebResponse) {
        val contentType = response.headers.entries
            .firstOrNull { it.key.equals("content-type", ignoreCase = true) }?.value.orEmpty()
        runCatching { response.body?.close() }
        if (contentType.contains("x-xpinstall") || response.uri.substringBefore('?').endsWith(".xpi")) {
            extensions.install(response.uri)
        } else {
            toast(getString(R.string.downloads_unsupported))
        }
    }

    private var lastPopupToast = 0L

    override fun onPopupBlocked(tab: Tab, uri: String) {
        val now = SystemClock.uptimeMillis()
        if (tab !== tabs.current || now - lastPopupToast < 4000) return
        lastPopupToast = now
        toast(getString(R.string.popup_blocked))
    }

    private val memoryCheck = object : Runnable {
        override fun run() {
            freeMemoryIfLow(minGapMs = 60_000)
            geckoView.postDelayed(this, 5_000)
        }
    }

    private var memoryReleasedAt = 0L

    /**
     * Frees memory before the TV starts swapping. Android warns too late for that, if at all, and
     * GeckoView only reacts to the last warning. [minGapMs] keeps the engine from being asked over
     * and over on a TV that never has more memory free.
     */
    private fun freeMemoryIfLow(minGapMs: Long) {
        if (availableMemoryMb() > LOW_MEMORY_MB) return
        tabs.unloadBackgroundTabs()
        if (SystemClock.elapsedRealtime() - memoryReleasedAt >= minGapMs) releaseEngineMemory()
    }

    /** The kernel's own estimate: ActivityManager.MemoryInfo also counts shared memory in use as free. */
    private fun availableMemoryMb(): Long = runCatching {
        File("/proc/meminfo").useLines { lines ->
            lines.first { it.startsWith("MemAvailable:") }.filter(Char::isDigit).toLong() / 1024
        }
    }.getOrDefault(Long.MAX_VALUE)

    /** Makes all engine processes collect garbage and drop caches, unused images and textures. */
    private fun releaseEngineMemory() {
        android.util.Log.i("couchtab", "asking the engine to free memory, ${availableMemoryMb()} MB available")
        memoryReleasedAt = SystemClock.elapsedRealtime()
        application.onLowMemory() // GeckoView listens for this call from Android
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Android is getting short of memory (or the user left the app): unload all background
        // tabs early, before the TV starts swapping and everything freezes.
        if (level >= TRIM_MEMORY_RUNNING_MODERATE && ::tabs.isInitialized) tabs.unloadBackgroundTabs()
    }

    override fun onMediaChanged(tab: Tab) {
        if (tab === tabs.current) updateKeepScreenOn()
    }

    override fun onExternalUri(tab: Tab, uri: String): String? {
        if (uri.startsWith("intent:", ignoreCase = true)) {
            val intent = runCatching { Intent.parseUri(uri, Intent.URI_INTENT_SCHEME) }.getOrNull() ?: return null
            val fallback = intent.getStringExtra("browser_fallback_url")
            intent.addCategory(Intent.CATEGORY_BROWSABLE)
            intent.component = null
            intent.selector = null
            return if (tryStart(intent)) null else fallback
        }
        if (!tryStart(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addCategory(Intent.CATEGORY_BROWSABLE))) {
            toast(getString(R.string.no_app_for_link))
        }
        return null
    }

    private fun tryStart(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    // ---------------------------------------------------------------- extensions

    override fun confirmInstall(
        extension: WebExtension,
        permissions: Array<String>,
        origins: Array<String>,
    ): GeckoResult<WebExtension.PermissionPromptResponse> {
        val result = GeckoResult<WebExtension.PermissionPromptResponse>()
        var done = false
        fun answer(granted: Boolean) {
            if (done) return
            done = true
            result.complete(WebExtension.PermissionPromptResponse(granted, false, false))
        }
        Ui.dialog(this)
            .setTitle(getString(R.string.ext_install_title, extension.metaData.name ?: extension.id))
            .setMessage(describePermissions(permissions, origins))
            .setPositiveButton(R.string.install) { _, _ -> answer(true) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> answer(false) }
            .setOnDismissListener { answer(false) }
            .showFocused()
        return result
    }

    override fun confirmPermissions(
        extension: WebExtension,
        permissions: Array<String>,
        origins: Array<String>,
    ): GeckoResult<AllowOrDeny> {
        val result = GeckoResult<AllowOrDeny>()
        var done = false
        fun answer(value: AllowOrDeny) {
            if (done) return
            done = true
            result.complete(value)
        }
        Ui.dialog(this)
            .setTitle(getString(R.string.ext_permissions_title, extension.metaData.name ?: extension.id))
            .setMessage(describePermissions(permissions, origins))
            .setPositiveButton(R.string.allow) { _, _ -> answer(AllowOrDeny.ALLOW) }
            .setNegativeButton(R.string.deny) { _, _ -> answer(AllowOrDeny.DENY) }
            .setOnDismissListener { answer(AllowOrDeny.DENY) }
            .showFocused()
        return result
    }

    private fun describePermissions(permissions: Array<String>, origins: Array<String>): String {
        val sites = when {
            origins.any { it == "<all_urls>" || it.startsWith("*://*/") } -> getString(R.string.ext_all_sites)
            origins.isEmpty() -> null
            else -> origins.joinToString(", ")
        }
        return buildString {
            append(getString(R.string.ext_permissions_intro))
            if (sites != null) append("\n\n• ").append(getString(R.string.ext_site_access, sites))
            if (permissions.isNotEmpty()) append("\n• ").append(permissions.joinToString(", "))
        }
    }

    override fun onExtensionsChanged(extensions: List<WebExtension>) {
        tabs.extensions = extensions
        rebuildExtensionButtons()
        if (extensionsDialog?.isShowing == true) {
            extensionsDialog?.dismiss()
            showExtensionsDialog()
        }
    }

    override fun onBrowserActionChanged(extension: WebExtension, action: WebExtension.Action) = rebuildExtensionButtons()

    /** Each enabled extension with a toolbar action (e.g. AdNauseam) gets a toolbar button. */
    private fun rebuildExtensionButtons() {
        extensionActions.removeAllViews()
        val iconSize = Ui.dp(this, 28)
        for (extension in extensions.installed) {
            if (!extension.metaData.enabled) continue
            val action = extensions.browserActions[extension.id] ?: continue
            val button = LayoutInflater.from(this).inflate(R.layout.toolbar_extension_button, extensionActions, false) as ImageButton
            button.contentDescription = action.title ?: extension.metaData.name
            button.setImageResource(R.drawable.ic_extension)
            action.icon?.getBitmap(iconSize)?.accept({ bitmap ->
                if (bitmap != null) {
                    button.imageTintList = null
                    button.setImageBitmap(bitmap)
                }
            }, { })
            button.setOnClickListener { action.click() }
            extensionActions.addView(button)
        }
    }

    override fun openPopup(extension: WebExtension, action: WebExtension.Action, toggle: Boolean): GeckoResult<GeckoSession>? {
        android.util.Log.i("couchtab", "openPopup ${extension.id} toggle=$toggle")
        if (toggle && popupSession != null && popupExtensionId == extension.id) {
            closePopup()
            return null
        }
        closePopup()
        val session = GeckoSession(GeckoSessionSettings.Builder().build())
        session.setPromptDelegate(prompts)
        session.setContentDelegate(object : GeckoSession.ContentDelegate {
            override fun onCloseRequest(session: GeckoSession) = closePopup()
        })
        session.setNavigationDelegate(object : GeckoSession.NavigationDelegate {
            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession> {
                val newSession = tabs.createSession()
                tabs.adoptSession(newSession, uri, select = true)
                closePopup()
                return GeckoResult.fromValue(newSession)
            }
        })
        session.open(runtime)
        // Dark instead of a white panel until the extension's popup has painted.
        popupView.coverUntilFirstPaint(getColor(R.color.background))
        popupView.setSession(session)
        popupSession = session
        popupExtensionId = extension.id
        popupPanel.visibility = View.VISIBLE
        hideToolbar()
        updateCursorVisibility()
        popupPanel.post {
            // Put the pointer into the popup so it can be used right away.
            val panel = IntArray(2).also { popupPanel.getLocationOnScreen(it) }
            val origin = IntArray(2).also { cursor.areaLocationOnScreen(it) }
            cursor.moveTo(
                panel[0] - origin[0] + popupPanel.width / 2f,
                panel[1] - origin[1] + popupPanel.height / 3f,
            )
        }
        return GeckoResult.fromValue(session)
    }

    private fun closePopup() {
        val session = popupSession ?: return
        popupSession = null
        popupExtensionId = null
        if (touchTarget === popupView) touchTarget = null
        popupPanel.visibility = View.GONE
        popupView.releaseSession()
        if (session.isOpen) session.close()
        updateCursorVisibility()
    }

    override fun openExtensionTab(extension: WebExtension, url: String?, active: Boolean): GeckoResult<GeckoSession> {
        android.util.Log.i("couchtab", "openExtensionTab ${extension.id} $url active=$active")
        val session = tabs.createSession()
        tabs.adoptSession(session, url, select = active)
        if (active) closePopup()
        return GeckoResult.fromValue(session)
    }

    override fun openOptionsPage(extension: WebExtension) {
        val url = extension.metaData.optionsPageUrl
        if (url == null) {
            toast(getString(R.string.ext_no_settings))
            return
        }
        closePopup()
        tabs.newTab(url).closeOnBack = true
    }

    override fun showMessage(message: String) = toast(message)

    override fun onExtensionInstalled(extension: WebExtension) {
        if (extension.id != ExtensionsManager.ADNAUSEAM_ID) return
        // AdNauseam's welcome page starts with every protection switched off.
        geckoView.postDelayed({
            if (isFinishing) return@postDelayed
            Ui.dialog(this)
                .setTitle(R.string.adnauseam_setup_title)
                .setMessage(R.string.adnauseam_setup_message)
                .setPositiveButton(android.R.string.ok, null)
                .showFocused()
        }, 1500)
    }

    private fun showExtensionsDialog() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = Ui.dp(this@MainActivity, 20)
            setPadding(pad, Ui.dp(this@MainActivity, 8), pad, pad)
        }
        val gap = Ui.dp(this, 8)
        fun buttonRow(vararg buttons: Pair<String, () -> Unit>): LinearLayout = Ui.row(this).apply {
            buttons.forEach { (label, onClick) ->
                addView(Ui.button(this@MainActivity, label, onClick), LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(0, gap / 2, gap, gap / 2) })
            }
        }

        val installed = extensions.installed
        if (installed.isEmpty()) {
            content.addView(Ui.label(this, getString(R.string.ext_none_installed), secondary = true))
        }
        for (ext in installed) {
            val meta = ext.metaData
            val state = if (meta.enabled) "" else "  (${getString(R.string.ext_disabled)})"
            content.addView(Ui.label(this, "${meta.name ?: ext.id}  ${meta.version}$state", 19f).apply {
                setPadding(0, gap * 2, 0, gap / 2)
            })
            val buttons = mutableListOf<Pair<String, () -> Unit>>()
            val action = extensions.browserActions[ext.id]
            if (meta.enabled && action != null) {
                buttons += getString(R.string.ext_open) to { extensionsDialog?.dismiss(); action.click() }
            }
            if (meta.enabled && meta.optionsPageUrl != null) {
                buttons += getString(R.string.ext_settings) to { extensionsDialog?.dismiss(); openOptionsPage(ext) }
            }
            buttons += getString(if (meta.enabled) R.string.ext_disable else R.string.ext_enable) to {
                extensions.setEnabled(ext, !meta.enabled)
            }
            buttons += getString(R.string.ext_update) to { extensions.update(ext) }
            buttons += getString(R.string.ext_remove) to {
                Ui.dialog(this)
                    .setMessage(getString(R.string.ext_remove_confirm, meta.name ?: ext.id))
                    .setPositiveButton(R.string.ext_remove) { _, _ -> extensions.uninstall(ext) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .showFocused()
            }
            content.addView(buttonRow(*buttons.toTypedArray()))
        }

        val recommended = ExtensionsManager.RECOMMENDED.filterNot { extensions.isInstalled(it.id) }
        if (recommended.isNotEmpty()) {
            content.addView(Ui.label(this, getString(R.string.ext_recommended), 15f, secondary = true).apply {
                setPadding(0, gap * 3, 0, 0)
            })
            for (rec in recommended) {
                content.addView(Ui.label(this, rec.name, 19f).apply { setPadding(0, gap, 0, 0) })
                content.addView(Ui.label(this, rec.description, 14f, secondary = true))
                content.addView(buttonRow(getString(R.string.install) to { extensions.install(rec.xpiUrl) }))
            }
        }

        content.addView(Ui.label(this, getString(R.string.ext_more), 15f, secondary = true).apply {
            setPadding(0, gap * 3, 0, 0)
        })
        content.addView(buttonRow(
            getString(R.string.ext_install_url) to { installFromUrlDialog() },
            getString(R.string.ext_browse_amo) to {
                extensionsDialog?.dismiss()
                tabs.newTab(ExtensionsManager.AMO_URL)
            },
        ))

        val dialog = Ui.dialog(this)
            .setTitle(R.string.extensions)
            .setView(ScrollView(this).apply { addView(content) })
            .setNegativeButton(R.string.close, null)
            .create()
        dialog.setOnShowListener { firstButton(content)?.requestFocus() }
        dialog.show()
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.62f).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
        extensionsDialog = dialog
    }

    private fun firstButton(group: android.view.ViewGroup): View? {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is android.widget.Button) return child
            if (child is android.view.ViewGroup) firstButton(child)?.let { return it }
        }
        return null
    }

    private fun installFromUrlDialog() {
        Ui.input(this, getString(R.string.ext_install_url), "", getString(R.string.ext_install_url_hint), uri = true) { text ->
            val input = text.trim()
            if (input.isEmpty()) return@input
            val slug = Regex("""addons\.mozilla\.org/.*/addon/([^/?#]+)""").find(input)?.groupValues?.get(1)
            val url = when {
                slug != null -> "https://addons.mozilla.org/firefox/downloads/latest/$slug/latest.xpi"
                input.startsWith("http://") || input.startsWith("https://") -> input
                else -> "https://addons.mozilla.org/firefox/downloads/latest/$input/latest.xpi"
            }
            extensions.install(url)
        }
    }

    // ---------------------------------------------------------------- settings

    private fun showSettingsDialog() {
        val on = getString(R.string.on)
        val off = getString(R.string.off)
        val home = if (Prefs.isStartPage(prefs.homeUrl)) getString(R.string.start_page) else prefs.homeUrl
        val speed = getString(
            when {
                prefs.cursorSpeed < 0.9f -> R.string.speed_slow
                prefs.cursorSpeed > 1.2f -> R.string.speed_fast
                else -> R.string.speed_normal
            },
        )
        // Label and action of each row; the per-site switch only shows on a web page.
        val rows = mutableListOf<Pair<String, () -> Unit>>()
        val pageUrl = tabs.current?.url.orEmpty()
        val site = tabs.blockingSiteOf(pageUrl)
        if (prefs.fastBlocking && site != null) {
            val siteOn = tabs.isBlockingOn(pageUrl)
            rows += getString(R.string.setting_site_blocking, site, if (siteOn) on else off) to {
                tabs.setSiteBlocking(site, !siteOn)
                Toast.makeText(
                    this,
                    getString(if (siteOn) R.string.site_blocking_off else R.string.site_blocking_on, site),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
        rows += getString(R.string.setting_desktop, if (prefs.desktopMode) on else off) to {
            prefs.desktopMode = !prefs.desktopMode
            tabs.applyDesktopMode()
            showSettingsDialog()
        }
        rows += getString(R.string.setting_search, prefs.searchEngine.name) to { chooseSearchEngine() }
        rows += getString(R.string.setting_block_popups, if (prefs.blockPopups) on else off) to {
            prefs.blockPopups = !prefs.blockPopups
            showSettingsDialog()
        }
        rows += getString(R.string.setting_fast_blocking, if (prefs.fastBlocking) on else off) to {
            setFastBlocking(!prefs.fastBlocking)
            showSettingsDialog()
        }
        rows += getString(R.string.setting_home, home) to { chooseHomePage() }
        rows += getString(R.string.setting_cursor_speed, speed) to { chooseCursorSpeed() }
        rows += getString(R.string.setting_clear_data) to { confirmClearData() }
        rows += getString(R.string.setting_about_config) to { tabs.newTab("about:config") }
        rows += getString(R.string.setting_about) to { showAbout() }
        Ui.dialog(this)
            .setTitle(R.string.settings)
            .setItems(rows.map { it.first }.toTypedArray()) { _, which -> rows[which].second() }
            .setNegativeButton(R.string.close, null)
            .showFocused()
    }

    private fun chooseSearchEngine() {
        val names = Prefs.SEARCH_ENGINES.map { it.name }.toTypedArray()
        Ui.dialog(this)
            .setTitle(R.string.search_engine)
            .setSingleChoiceItems(names, prefs.searchEngineIndex) { dialog, which ->
                prefs.searchEngineIndex = which
                dialog.dismiss()
                showSettingsDialog()
            }
            .showFocused()
    }

    private fun chooseHomePage() {
        val current = tabs.current
        val options = mutableListOf<Pair<String, () -> Unit>>()
        options += getString(R.string.start_page) to { prefs.homeUrl = Prefs.START_PAGE }
        if (current != null && !current.isStartPage) {
            options += getString(R.string.home_use_current) to { prefs.homeUrl = current.url }
        }
        options += getString(R.string.home_custom) to {
            val initial = prefs.homeUrl.takeUnless { Prefs.isStartPage(it) } ?: "https://"
            Ui.input(this, getString(R.string.home_page), initial, uri = true) { text ->
                UrlUtils.fromInput(text, prefs.searchEngine)?.let { url -> prefs.homeUrl = url }
            }
        }
        Ui.dialog(this)
            .setTitle(R.string.home_page)
            .setItems(options.map { it.first }.toTypedArray()) { _, which -> options[which].second() }
            .showFocused()
    }

    private fun chooseCursorSpeed() {
        val speeds = floatArrayOf(0.6f, 1f, 1.6f)
        val names = arrayOf(getString(R.string.speed_slow), getString(R.string.speed_normal), getString(R.string.speed_fast))
        val selected = speeds.indexOfFirst { kotlin.math.abs(it - prefs.cursorSpeed) < 0.05f }
        Ui.dialog(this)
            .setTitle(R.string.cursor_speed)
            .setSingleChoiceItems(names, selected) { dialog, which ->
                prefs.cursorSpeed = speeds[which]
                cursor.speedFactor = speeds[which]
                dialog.dismiss()
            }
            .showFocused()
    }

    private fun confirmClearData() {
        Ui.dialog(this)
            .setMessage(R.string.clear_data_confirm)
            .setPositiveButton(R.string.clear) { _, _ ->
                runtime.storageController.clearData(StorageController.ClearFlags.ALL)
                    .accept({ toast(getString(R.string.clear_data_done)) }, { })
            }
            .setNegativeButton(android.R.string.cancel, null)
            .showFocused()
    }

    private fun showAbout() {
        Ui.dialog(this)
            .setTitle(R.string.app_name)
            .setMessage(
                getString(
                    R.string.about_text,
                    BuildConfig.VERSION_NAME,
                    org.mozilla.geckoview.BuildConfig.MOZ_APP_VERSION,
                ),
            )
            .setPositiveButton(android.R.string.ok, null)
            .showFocused()
    }

    // ---------------------------------------------------------------- remote control

    private val isCursorActive: Boolean
        get() = (cursorMode || popupPanel.visibility == View.VISIBLE) &&
            !toolbarVisible && startPage.visibility != View.VISIBLE

    /**
     * Some TVs (TCL) let their keyboard service swallow MENU before the app sees it, because a
     * text input connection is always open for the web page. The root view hands MENU to us first.
     */
    fun onKeyPreIme(event: KeyEvent): Boolean {
        if (event.keyCode !in MENU_KEYS) return false
        if (event.action == KeyEvent.ACTION_UP) toggleToolbar()
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        val up = event.action == KeyEvent.ACTION_UP

        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) return handleBackKey(event)
        if (code in MENU_KEYS) {
            if (up) toggleToolbar()
            return true
        }
        if (handleMediaKey(event)) return true

        if (!isCursorActive) {
            // Toolbar and start page use normal focus navigation; DOWN out of the toolbar closes it.
            if (down && code == KeyEvent.KEYCODE_DPAD_DOWN && toolbarVisible &&
                startPage.visibility != View.VISIBLE && toolbar.hasFocus()
            ) {
                hideToolbar()
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                val dx = when (code) { KeyEvent.KEYCODE_DPAD_LEFT -> -1; KeyEvent.KEYCODE_DPAD_RIGHT -> 1; else -> 0 }
                val dy = when (code) { KeyEvent.KEYCODE_DPAD_UP -> -1; KeyEvent.KEYCODE_DPAD_DOWN -> 1; else -> 0 }
                if (down) {
                    // A pending OK release would turn this move into a drag: finish the click first.
                    if (okHeld && !okKeyDown) finishOkPress()
                    val wasAtTop = cursor.atTop
                    // Every key-down goes to the pointer: it tells auto-repeat and IR pulses from new presses.
                    val fresh = cursor.press(dx, dy)
                    // A new UP press at the top edge of a page scrolled to the top opens the toolbar.
                    if (fresh && dy < 0 && wasAtTop && touchTarget == null &&
                        popupPanel.visibility != View.VISIBLE && (tabs.current?.scrollY ?: 0) <= 0
                    ) {
                        cursor.stop()
                        showToolbar()
                    }
                } else if (up) {
                    cursor.release(dx, dy)
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                if (down) {
                    okKeyDown = true
                    if (event.repeatCount == 0) {
                        if (okHeld) {
                            // IR remotes repeat a held OK as down/up pairs: still the same press.
                            cursor.removeCallbacks(okRelease)
                        } else {
                            okHeld = true
                            cursor.clickPressed = true
                            cursor.reveal()
                            sendTouch(MotionEvent.ACTION_DOWN)
                        }
                    }
                } else if (up) {
                    okKeyDown = false
                    // Lift the finger only if no next pulse follows, so a held OK is one long press
                    // (link menu) and never two taps (which the page could take as a double tap).
                    cursor.removeCallbacks(okRelease)
                    cursor.postDelayed(okRelease, OK_RELEASE_GRACE_MS)
                }
                return true
            }
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                if (down) scrollPage(-1)
                return true
            }
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (down) scrollPage(1)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** OK is held down as a touch on the page (merging IR pulses). */
    private var okHeld = false
    private var okKeyDown = false
    private val okRelease = Runnable { finishOkPress() }

    private fun finishOkPress() {
        cursor.removeCallbacks(okRelease)
        if (!okHeld) return
        okHeld = false
        cursor.clickPressed = false
        sendTouch(MotionEvent.ACTION_UP)
    }

    private fun handleBackKey(event: KeyEvent): Boolean {
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    backLongPressed = false
                } else if (!backLongPressed && (event.isLongPress || event.eventTime - event.downTime > LONG_PRESS_MS)) {
                    backLongPressed = true // hold BACK = show/hide the toolbar
                    toggleToolbar()
                }
            }
            KeyEvent.ACTION_UP -> {
                if (backLongPressed) {
                    backLongPressed = false
                } else if (!event.isCanceled) {
                    onBack()
                }
            }
        }
        return true
    }

    private fun onBack() {
        val tab = tabs.current
        when {
            popupPanel.visibility == View.VISIBLE -> closePopup()
            tab?.fullScreen == true -> {
                android.util.Log.i("couchtab", "BACK: exitFullScreen")
                tab.session.exitFullScreen()
            }
            toolbarVisible && startPage.visibility != View.VISIBLE -> hideToolbar()
            tab?.canGoBack == true -> tab.session.goBack()
            // The start page leaves no history entry: go back to it by hand.
            tab != null && tab.startPageBelow && !tab.isStartPage -> {
                tab.startPageBelow = false
                load(Prefs.START_PAGE)
            }
            tab != null && tab.closeOnBack && tabs.tabs.size > 1 -> tabs.close(tab)
            SystemClock.uptimeMillis() - lastBackTime < EXIT_WINDOW_MS -> finish()
            else -> {
                lastBackTime = SystemClock.uptimeMillis()
                toast(getString(R.string.press_back_to_exit))
                if (!toolbarVisible) showToolbar()
            }
        }
    }

    private fun handleMediaKey(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code !in MEDIA_KEYS) return false
        val tab = tabs.current ?: return false
        val media = tab.mediaSession ?: return false // no media session: let the page handle it
        if (event.action != KeyEvent.ACTION_UP) return true
        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK ->
                if (tab.mediaPlaying) media.pause() else media.play()
            KeyEvent.KEYCODE_MEDIA_PLAY -> media.play()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> media.pause()
            KeyEvent.KEYCODE_MEDIA_STOP -> media.stop()
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> media.seekForward()
            KeyEvent.KEYCODE_MEDIA_REWIND -> media.seekBackward()
            KeyEvent.KEYCODE_MEDIA_NEXT -> media.nextTrack()
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> media.previousTrack()
        }
        return true
    }

    // ---------------------------------------------------------------- pointer -> page events

    /** The GeckoView under the pointer and the pointer position in its coordinates. */
    private fun targetUnderCursor(): Triple<GeckoView, Float, Float>? {
        val origin = IntArray(2).also { cursor.areaLocationOnScreen(it) }
        val screenX = cursor.cursorX + origin[0]
        val screenY = cursor.cursorY + origin[1]
        val candidates = listOfNotNull(popupView.takeIf { popupPanel.visibility == View.VISIBLE }, geckoView)
        for (view in candidates) {
            val loc = IntArray(2).also { view.getLocationOnScreen(it) }
            val x = screenX - loc[0]
            val y = screenY - loc[1]
            if (x >= 0 && y >= 0 && x < view.width && y < view.height) return Triple(view, x, y)
        }
        return null
    }

    private fun sendTouch(action: Int) {
        val now = SystemClock.uptimeMillis()
        val view: GeckoView
        val x: Float
        val y: Float
        if (action == MotionEvent.ACTION_DOWN) {
            val target = targetUnderCursor() ?: return
            view = target.first
            x = target.second
            y = target.third
            touchTarget = view
            touchDownTime = now
            if (view === geckoView && !geckoView.hasFocus()) geckoView.requestFocus()
        } else {
            view = touchTarget ?: return
            val loc = IntArray(2).also { view.getLocationOnScreen(it) }
            val origin = IntArray(2).also { cursor.areaLocationOnScreen(it) }
            x = cursor.cursorX + origin[0] - loc[0]
            y = cursor.cursorY + origin[1] - loc[1]
        }
        val event = obtainEvent(touchDownTime, now, action, x, y, InputDevice.SOURCE_TOUCHSCREEN, MotionEvent.TOOL_TYPE_FINGER)
        view.dispatchTouchEvent(event)
        event.recycle()
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) touchTarget = null
    }

    override fun onCursorMoved(x: Float, y: Float) {
        if (touchTarget != null) {
            sendTouch(MotionEvent.ACTION_MOVE) // OK held + arrows = drag
            return
        }
        // Every hover makes the page re-check :hover styles; on heavy pages that is costly,
        // so send few while moving and one more where the pointer stops.
        val now = SystemClock.uptimeMillis()
        if (now - lastHoverTime < HOVER_INTERVAL_MS) return
        lastHoverTime = now
        sendHover()
    }

    override fun onCursorRest(x: Float, y: Float) {
        android.util.Log.i("couchtab", "pointer at ${x.toInt()},${y.toInt()}")
        if (touchTarget == null) sendHover()
    }

    private fun sendHover() {
        val (view, lx, ly) = targetUnderCursor() ?: return
        val now = SystemClock.uptimeMillis()
        val event = obtainEvent(now, now, MotionEvent.ACTION_HOVER_MOVE, lx, ly, InputDevice.SOURCE_MOUSE, MotionEvent.TOOL_TYPE_MOUSE)
        view.panZoomController.onMotionEvent(event)
        event.recycle()
    }

    override fun onCursorEdge(dx: Float, dy: Float) {
        if (touchTarget != null) return
        val (view, lx, ly) = targetUnderCursor() ?: return
        // A mouse wheel event scrolls whatever is under the pointer, including inner scroll boxes.
        val now = SystemClock.uptimeMillis()
        val factor = view.panZoomController.scrollFactor.takeIf { it > 0f } ?: 1f
        val event = obtainEvent(
            now, now, MotionEvent.ACTION_SCROLL, lx, ly, InputDevice.SOURCE_MOUSE, MotionEvent.TOOL_TYPE_MOUSE,
            hScroll = dx / factor, vScroll = -dy / factor,
        )
        view.panZoomController.onMotionEvent(event)
        event.recycle()
    }

    private fun scrollPage(direction: Int) {
        val view = targetUnderCursor()?.first ?: geckoView
        view.panZoomController.scrollBy(
            ScreenLength.zero(),
            ScreenLength.fromVisualViewportHeight(0.8 * direction),
            PanZoomController.SCROLL_BEHAVIOR_SMOOTH,
        )
    }

    private fun obtainEvent(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float,
        source: Int,
        toolType: Int,
        hScroll: Float = 0f,
        vScroll: Float = 0f,
    ): MotionEvent {
        val properties = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            this.toolType = toolType
        })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = 1f
            size = 1f
            if (hScroll != 0f) setAxisValue(MotionEvent.AXIS_HSCROLL, hScroll)
            if (vScroll != 0f) setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll)
        })
        return MotionEvent.obtain(downTime, eventTime, action, 1, properties, coords, 0, 0, 1f, 1f, 0, 0, source, 0)
    }

    // ---------------------------------------------------------------- misc

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.hide(WindowInsets.Type.systemBars())
        } else {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }

    @Suppress("DEPRECATION")
    private fun showSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.show(WindowInsets.Type.systemBars())
        } else {
            window.decorView.systemUiVisibility = 0
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private companion object {
        const val LONG_PRESS_MS = 600L
        const val EXIT_WINDOW_MS = 2500L
        const val HOVER_INTERVAL_MS = 300L
        const val OK_RELEASE_GRACE_MS = 140L

        /** The 2 GB test TV has about 700 MB available before couchtab starts and 180-290 MB with it. */
        const val LOW_MEMORY_MB = 300L

        /** How long after opening a bookmark tile its page counts as that bookmark's page. */
        const val OPENED_BOOKMARK_WINDOW_MS = 40_000L

        val MENU_KEYS = setOf(
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BOOKMARK, KeyEvent.KEYCODE_GUIDE,
            KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_BUTTON_Y,
        )
        val MEDIA_KEYS = setOf(
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        )
    }
}
