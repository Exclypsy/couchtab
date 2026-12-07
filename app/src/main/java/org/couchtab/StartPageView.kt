package org.couchtab

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.util.AttributeSet
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.TextView
import java.io.File
import java.security.MessageDigest

/**
 * The page shown in a new tab: a search button and a grid of bookmark tiles that is
 * navigated with the arrow keys. The last tile adds a new bookmark.
 */
class StartPageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    interface Listener {
        fun onStartPageSearch()
        fun onOpenBookmark(bookmark: Bookmark)
        fun onAddBookmark()
        fun onBookmarkOptions(bookmark: Bookmark, index: Int)
    }

    var listener: Listener? = null

    private val grid: GridView
    private val adapter = TileAdapter()
    private var bookmarks: List<Bookmark> = emptyList()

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
        findViewById<View>(R.id.start_search).setOnClickListener { listener?.onStartPageSearch() }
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
            cornerRadius = Ui.dp(context, 10).toFloat()
        }

        private fun colorFor(key: String): Int = PALETTE[(key.hashCode() and 0x7fffffff) % PALETTE.size]
    }

    private companion object {
        // Muted tones that sit quietly on the brand's Ink background (letters are Paper).
        val PALETTE = intArrayOf(
            0xFF2B3A55.toInt(), 0xFF3A2F4F.toInt(), 0xFF4A3328.toInt(), 0xFF1F4A3A.toInt(),
            0xFF4A2C33.toInt(), 0xFF2E4048.toInt(), 0xFF3D3D2B.toInt(), 0xFF2C3440.toInt(),
        )
    }
}

/** Small screenshots of bookmarked pages, stored in the app's private files. */
object Thumbnails {
    private val cache = LruCache<String, Bitmap>(48)
    private val missing = mutableSetOf<String>()

    private fun file(context: Context, url: String): File {
        val digest = MessageDigest.getInstance("SHA-1").digest(url.toByteArray())
        val name = digest.joinToString("") { "%02x".format(it) }
        return File(File(context.filesDir, "thumbs").apply { mkdirs() }, "$name.jpg")
    }

    fun has(context: Context, url: String) = cache.get(url) != null || file(context, url).exists()

    fun load(context: Context, url: String): Bitmap? {
        cache.get(url)?.let { return it }
        if (url in missing) return null
        val f = file(context, url)
        val bitmap = if (f.exists()) BitmapFactory.decodeFile(f.path) else null
        if (bitmap != null) cache.put(url, bitmap) else missing += url
        return bitmap
    }

    fun save(context: Context, url: String, source: Bitmap) {
        val width = 384
        val height = (width * 9f / 16f).toInt()
        // Keep the top of the page (16:9 crop), scaled down.
        val cropHeight = minOf(source.height, (source.width * 9f / 16f).toInt())
        val cropped = Bitmap.createBitmap(source, 0, 0, source.width, cropHeight)
        val scaled = Bitmap.createScaledBitmap(cropped, width, height, true)
        runCatching {
            file(context, url).outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        }
        cache.put(url, scaled)
        missing -= url
    }

    fun delete(context: Context, url: String) {
        cache.remove(url)
        file(context, url).delete()
    }
}
