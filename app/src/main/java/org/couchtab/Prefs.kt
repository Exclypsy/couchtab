package org.couchtab

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

data class Bookmark(val title: String, val url: String)

data class SearchEngine(val name: String, val template: String) {
    fun urlFor(query: String): String = template.replace("%s", URLEncoder.encode(query, "UTF-8"))
}

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("couchtab", Context.MODE_PRIVATE)

    var homeUrl: String
        get() = sp.getString(KEY_HOME, DEFAULT_HOME) ?: DEFAULT_HOME
        set(value) = sp.edit().putString(KEY_HOME, value).apply()

    var searchEngineIndex: Int
        get() = sp.getInt(KEY_SEARCH, 0).coerceIn(SEARCH_ENGINES.indices)
        set(value) = sp.edit().putInt(KEY_SEARCH, value).apply()

    val searchEngine: SearchEngine get() = SEARCH_ENGINES[searchEngineIndex]

    /** Desktop sites fit a TV screen better than phone layouts, so this is on by default. */
    var desktopMode: Boolean
        get() = sp.getBoolean(KEY_DESKTOP, true)
        set(value) = sp.edit().putBoolean(KEY_DESKTOP, value).apply()

    /**
     * Block known ad, tracker, cryptominer and fingerprinting domains inside the engine, before
     * anything is downloaded. Much faster on ad-heavy sites than letting ads
     * load and hiding them afterwards.
     */
    var fastBlocking: Boolean
        get() = sp.getBoolean(KEY_FAST_BLOCKING, true)
        set(value) = sp.edit().putBoolean(KEY_FAST_BLOCKING, value).apply()

    /** Sites (registrable domains such as "example.com") where [fastBlocking] is switched off. */
    var blockingExceptions: Set<String>
        get() = sp.getStringSet(KEY_BLOCKING_EXCEPTIONS, null)?.toSet() ?: emptySet()
        set(value) = sp.edit().putStringSet(KEY_BLOCKING_EXCEPTIONS, value.toSet()).apply()

    /** Hosts that [fastBlocking] has stopped before; they are hidden from extensions (ExtensionsManager). */
    var engineBlockedHosts: Set<String>
        get() = sp.getStringSet(KEY_ENGINE_BLOCKED_HOSTS, null)?.toSet() ?: emptySet()
        set(value) = sp.edit().putStringSet(KEY_ENGINE_BLOCKED_HOSTS, value.toSet()).apply()

    /** Block windows that pages open to other sites (almost always ads on a TV). */
    var blockPopups: Boolean
        get() = sp.getBoolean(KEY_BLOCK_POPUPS, true)
        set(value) = sp.edit().putBoolean(KEY_BLOCK_POPUPS, value).apply()

    /** Cursor speed multiplier (1 = default). */
    var cursorSpeed: Float
        get() = sp.getFloat(KEY_CURSOR_SPEED, 1f)
        set(value) = sp.edit().putFloat(KEY_CURSOR_SPEED, value).apply()

    var savedTabs: List<String>
        get() = readArray(KEY_TABS).let { arr -> (0 until arr.length()).map { arr.getString(it) } }
        set(value) = sp.edit().putString(KEY_TABS, JSONArray(value).toString()).apply()

    var savedTabIndex: Int
        get() = sp.getInt(KEY_TAB_INDEX, 0)
        set(value) = sp.edit().putInt(KEY_TAB_INDEX, value).apply()

    /** Parsed once and kept in memory: the toolbar asks "is this page bookmarked?" very often. */
    private var bookmarkCache: List<Bookmark>? = null
    private var bookmarkUrls: Set<String> = emptySet()

    var bookmarks: List<Bookmark>
        get() = bookmarkCache ?: loadBookmarks().also { cacheBookmarks(it) }
        set(value) {
            cacheBookmarks(value)
            val arr = JSONArray()
            value.forEach { arr.put(JSONObject().put("title", it.title).put("url", it.url)) }
            sp.edit().putString(KEY_BOOKMARKS, arr.toString()).apply()
        }

    private fun loadBookmarks(): List<Bookmark> {
        if (!sp.contains(KEY_BOOKMARKS)) return DEFAULT_BOOKMARKS
        val arr = readArray(KEY_BOOKMARKS)
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Bookmark(o.optString("title"), o.optString("url"))
        }
    }

    private fun cacheBookmarks(list: List<Bookmark>) {
        bookmarkCache = list
        bookmarkUrls = list.mapTo(HashSet()) { it.url }
    }

    private fun readArray(key: String): JSONArray =
        runCatching { JSONArray(sp.getString(key, "[]")) }.getOrElse { JSONArray() }

    fun isBookmarked(url: String): Boolean {
        bookmarks // loads the cache on first use
        return url in bookmarkUrls
    }

    fun addBookmark(bookmark: Bookmark) {
        bookmarks = bookmarks.filterNot { it.url == bookmark.url } + bookmark
    }

    fun removeBookmark(url: String) {
        bookmarks = bookmarks.filterNot { it.url == url }
    }

    companion object {
        /** The native start page (bookmark tiles) is shown over a blank document. */
        const val START_PAGE = "about:blank"
        const val DEFAULT_HOME = START_PAGE

        val DEFAULT_BOOKMARKS = listOf(
            Bookmark("YouTube", "https://www.youtube.com/"),
            Bookmark("DuckDuckGo", "https://duckduckgo.com/"),
            Bookmark("Wikipedia", "https://www.wikipedia.org/"),
        )

        fun isStartPage(url: String) = url.isEmpty() || url == START_PAGE

        val SEARCH_ENGINES = listOf(
            SearchEngine("DuckDuckGo", "https://duckduckgo.com/?q=%s"),
            SearchEngine("Google", "https://www.google.com/search?q=%s"),
            SearchEngine("Bing", "https://www.bing.com/search?q=%s"),
            SearchEngine("Startpage", "https://www.startpage.com/do/search?q=%s"),
        )

        private const val KEY_HOME = "home_url"
        private const val KEY_SEARCH = "search_engine"
        private const val KEY_DESKTOP = "desktop_mode"
        private const val KEY_CURSOR_SPEED = "cursor_speed"
        private const val KEY_BLOCK_POPUPS = "block_popups"
        private const val KEY_FAST_BLOCKING = "fast_blocking"
        private const val KEY_BLOCKING_EXCEPTIONS = "blocking_exceptions"
        private const val KEY_ENGINE_BLOCKED_HOSTS = "engine_blocked_hosts"
        private const val KEY_TABS = "tabs"
        private const val KEY_TAB_INDEX = "tab_index"
        private const val KEY_BOOKMARKS = "bookmarks"
    }
}

object UrlUtils {
    private val KNOWN_SCHEMES = listOf(
        "http:", "https:", "about:", "file:", "data:", "moz-extension:", "resource:", "view-source:",
    )
    private val HOST_LIKE = Regex("""^([^\s/.:?#]+\.)+[^\s/.:?#\d]{2,}(:\d+)?([/?#].*)?$""")
    private val LOCAL_LIKE = Regex("""^(localhost|\d{1,3}(\.\d{1,3}){3})(:\d+)?([/?#].*)?$""")

    /** Turns whatever was typed into the address bar into a URL (or a web search). */
    fun fromInput(input: String, engine: SearchEngine): String? {
        val text = input.trim()
        if (text.isEmpty()) return null
        val lower = text.lowercase()
        if (KNOWN_SCHEMES.any { lower.startsWith(it) }) return text
        if (!text.contains(' ')) {
            if (LOCAL_LIKE.matches(text)) return "http://$text"
            if (HOST_LIKE.matches(text)) return "https://$text"
        }
        return engine.urlFor(text)
    }
}
