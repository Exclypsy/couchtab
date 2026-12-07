package org.couchtab

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.TextView
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * The page shown in a new tab: a search button and a grid of bookmark tiles that is
 * navigated with the arrow keys. The last tile adds a new bookmark.
 */
class StartPageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    interface Listener {
        fun onOpenBookmark(bookmark: Bookmark)
        fun onAddBookmark()
        fun onBookmarkOptions(bookmark: Bookmark, index: Int)
    }

    var listener: Listener? = null

    private val grid: GridView
    private val adapter = TileAdapter()
    private var bookmarks: List<Bookmark> = emptyList()

    /** The tile drawn grown and raised: the selected one while the grid has focus. */
    private var lifted: View? = null

    init {
        LayoutInflater.from(context).inflate(R.layout.view_start_page, this, true)
        grid = findViewById(R.id.start_grid)
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, position, _ ->
            val bookmark = bookmarks.getOrNull(position)
            if (bookmark != null) listener?.onOpenBookmark(bookmark) else listener?.onAddBookmark()
        }
        grid.setOnItemLongClickListener { _, _, position, _ ->
            val bookmark = bookmarks.getOrNull(position) ?: return@setOnItemLongClickListener false
            listener?.onBookmarkOptions(bookmark, position)
            true
        }
        // tvOS-style focus: the selected tile grows and lifts instead of getting a frame drawn
        // around it by the grid.
        grid.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = updateLift()
            override fun onNothingSelected(parent: AdapterView<*>?) = updateLift()
        }
        grid.setOnFocusChangeListener { _, _ -> updateLift() }
        grid.viewTreeObserver.addOnGlobalLayoutListener { updateLift() }
    }

    private fun updateLift() {
        val target = if (grid.hasFocus()) grid.selectedView else null
        if (target === lifted) return
        lifted?.let { setLifted(it, false, animate = true) }
        target?.let { setLifted(it, true, animate = true) }
        lifted = target
    }

    private fun setLifted(tile: View, on: Boolean, animate: Boolean) {
        val frame = tile.findViewById<View>(R.id.tile_frame) as FrameLayout
        val scale = if (on) LIFT_SCALE else 1f
        val shadow = if (on) Ui.dp(context, 14).toFloat() else 0f
        // The picture's caption moves down with the grown picture so they never overlap.
        val shift = if (on) Ui.dp(context, 7).toFloat() else 0f
        val captions = listOf(tile.findViewById<View>(R.id.tile_title), tile.findViewById<View>(R.id.tile_host))
        frame.foreground = if (on) context.getDrawable(R.drawable.fg_tile_focus) else null
        // Drawn above the neighbouring tiles while raised.
        tile.translationZ = shadow
        if (animate) {
            frame.animate().scaleX(scale).scaleY(scale).translationZ(shadow)
                .setDuration(LIFT_MS).setInterpolator(EASE).start()
            captions.forEach { it.animate().translationY(shift).setDuration(LIFT_MS).setInterpolator(EASE).start() }
        } else {
            frame.animate().cancel()
            frame.scaleX = scale
            frame.scaleY = scale
            frame.translationZ = shadow
            captions.forEach {
                it.animate().cancel()
                it.translationY = shift
            }
        }
    }

    fun setBookmarks(list: List<Bookmark>) {
        bookmarks = list
        adapter.notifyDataSetChanged()
    }

    fun focusGrid(position: Int = 0) {
        grid.requestFocus()
        grid.setSelection(position.coerceIn(0, adapter.count - 1))
    }

    private inner class TileAdapter : BaseAdapter() {
        override fun getCount() = bookmarks.size + 1
        override fun getItem(position: Int): Bookmark? = bookmarks.getOrNull(position)
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(context).inflate(R.layout.item_tile, parent, false)
            if (convertView != null) {
                // A recycled tile starts flat; updateLift() raises the right one after layout.
                setLifted(view, false, animate = false)
                if (view === lifted) lifted = null
            }
            val frame = view.findViewById<View>(R.id.tile_frame)
            val letter = view.findViewById<TextView>(R.id.tile_letter)
            val thumb = view.findViewById<ImageView>(R.id.tile_thumb)
            val title = view.findViewById<TextView>(R.id.tile_title)
            val host = view.findViewById<TextView>(R.id.tile_host)
            frame.clipToOutline = true

            val bookmark = getItem(position)
            if (bookmark == null) {
                frame.background = tileBackground(0xFF2A2E37.toInt())
                letter.text = "+"
                thumb.setImageDrawable(null)
                title.setText(R.string.add_bookmark)
                host.text = ""
            } else {
                val hostName = Uri.parse(bookmark.url).host.orEmpty().removePrefix("www.")
                frame.background = tileBackground(colorFor(hostName.ifEmpty { bookmark.url }))
                letter.text = (bookmark.title.ifBlank { hostName }).firstOrNull()?.uppercase() ?: "?"
                thumb.setImageBitmap(Thumbnails.load(context, bookmark.url))
                title.text = bookmark.title.ifBlank { hostName }
                host.text = hostName
            }
            return view
        }

        private fun tileBackground(color: Int) = GradientDrawable().apply {
            setColor(color)
            cornerRadius = Ui.dp(context, 12).toFloat()
        }

        private fun colorFor(key: String): Int = PALETTE[(key.hashCode() and 0x7fffffff) % PALETTE.size]
    }

    private companion object {
        const val LIFT_SCALE = 1.1f
        const val LIFT_MS = 160L
        val EASE = DecelerateInterpolator(2f)

        // Muted tones that sit quietly on the brand's Ink background (letters are Paper).
        val PALETTE = intArrayOf(
            0xFF2B3A55.toInt(), 0xFF3A2F4F.toInt(), 0xFF4A3328.toInt(), 0xFF1F4A3A.toInt(),
            0xFF4A2C33.toInt(), 0xFF2E4048.toInt(), 0xFF3D3D2B.toInt(), 0xFF2C3440.toInt(),
        )
    }
}

/**
 * Small screenshots of bookmarked pages, stored in the app's private files.
 *
 * Files are keyed by a normalized address ([key]) so that a bookmark typed as `example.com`
 * matches the page it redirects to (`https://www.example.com/`). Scaling and disk writes run on
 * a background thread to keep the remote responsive.
 */
object Thumbnails {
    private const val WIDTH = 384
    private const val HEIGHT = 216

    private val cache = LruCache<String, Bitmap>(48)
    private val missing = mutableSetOf<String>()
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** example.com, www.example.com/ and https://example.com all map to "example.com". */
    fun key(url: String): String {
        val uri = Uri.parse(url.trim())
        val host = uri.host?.lowercase()?.removePrefix("www.")
            ?: return url.trim().lowercase().removePrefix("www.").trimEnd('/')
        val path = uri.path.orEmpty().trimEnd('/')
        val query = uri.query?.let { "?$it" }.orEmpty()
        return host + path + query
    }

    private fun dir(context: Context) = File(context.filesDir, "thumbs").apply { mkdirs() }

    private fun sha1(text: String) =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun file(context: Context, url: String) = File(dir(context), sha1(key(url)) + ".jpg")

    /** 0.1.x stored files by the exact address; adopt such a file under the new name. */
    private fun legacyFile(context: Context, url: String) = File(dir(context), sha1(url) + ".jpg")

    fun load(context: Context, url: String): Bitmap? {
        val k = key(url)
        cache.get(k)?.let { return it }
        if (k in missing) return null
        var f = file(context, url)
        if (!f.exists()) {
            val legacy = legacyFile(context, url)
            if (legacy.exists()) legacy.renameTo(f) else f = legacy
        }
        var bitmap = if (f.exists()) BitmapFactory.decodeFile(f.path) else null
        if (bitmap != null && runCatching { isBlank(bitmap) }.getOrDefault(false)) {
            // Older versions sometimes saved a picture taken before the page had painted.
            f.delete()
            bitmap = null
        }
        if (bitmap != null) cache.put(k, bitmap) else missing += k
        return bitmap
    }

    /** Saves a page screenshot for each of [urls] in the background, then calls [done] on the UI thread. */
    fun saveAsync(context: Context, urls: List<String>, screenshot: Bitmap, done: () -> Unit = {}) {
        val appContext = context.applicationContext
        worker.execute {
            val thumb = runCatching { crop16x9(screenshot, WIDTH, HEIGHT, Bitmap.Config.ARGB_8888) }.getOrNull()
                ?: return@execute
            for (url in urls) {
                runCatching { file(appContext, url).outputStream().use { thumb.compress(Bitmap.CompressFormat.JPEG, 85, it) } }
            }
            main.post {
                for (url in urls) {
                    cache.put(key(url), thumb)
                    missing -= key(url)
                }
                done()
            }
        }
    }

    /** A small copy of [screenshot] for the tab switcher, made in the background. */
    fun previewAsync(screenshot: Bitmap, done: (Bitmap) -> Unit) {
        worker.execute {
            val preview = runCatching { crop16x9(screenshot, 320, 180, Bitmap.Config.RGB_565) }.getOrNull()
                ?: return@execute
            main.post { done(preview) }
        }
    }

    /** Top 16:9 part of the page, scaled down. */
    private fun crop16x9(source: Bitmap, width: Int, height: Int, config: Bitmap.Config): Bitmap {
        val cropHeight = minOf(source.height, (source.width * 9f / 16f).toInt())
        val out = Bitmap.createBitmap(width, height, config)
        Canvas(out).drawBitmap(
            source,
            Rect(0, 0, source.width, cropHeight),
            Rect(0, 0, width, height),
            Paint(Paint.FILTER_BITMAP_FLAG),
        )
        return out
    }

    /** A screenshot taken before the page painted is a single flat color: not worth keeping. */
    fun isBlank(bitmap: Bitmap): Boolean {
        if (bitmap.width < 8 || bitmap.height < 8) return true
        val first = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
        for (gx in 1..7) for (gy in 1..7) {
            val p = bitmap.getPixel(bitmap.width * gx / 8, bitmap.height * gy / 8)
            if (Math.abs(Color.red(p) - Color.red(first)) + Math.abs(Color.green(p) - Color.green(first)) +
                Math.abs(Color.blue(p) - Color.blue(first)) > 24
            ) return false
        }
        return true
    }

    fun delete(context: Context, url: String) {
        cache.remove(key(url))
        file(context, url).delete()
        legacyFile(context, url).delete()
    }
}
