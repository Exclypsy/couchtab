package org.couchtab

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Remote-friendly tab overview: a row of cards with a picture of each page.
 *
 * LEFT/RIGHT moves between cards, OK opens one, DOWN reaches the card's close button. The
 * switcher stays open while closing, so several tabs can be closed in a row.
 */
class TabSwitcher(
    private val activity: Activity,
    private val tabs: TabManager,
    private val listener: Listener,
) {
    interface Listener {
        fun onSwitcherSelect(tab: Tab)
        fun onSwitcherClose(tab: Tab)
        fun onSwitcherNewTab()
        fun onSwitcherCloseOthers(keep: Tab)
    }

    private var dialog: AlertDialog? = null
    private var row: LinearLayout? = null
    private var scroll: HorizontalScrollView? = null
    private var title: TextView? = null

    /** True while this class itself changes the tabs, so it doesn't rebuild twice. */
    private var acting = false

    val isShowing: Boolean get() = dialog?.isShowing == true

    fun show() {
        if (isShowing) return
        val root = LayoutInflater.from(activity).inflate(R.layout.dialog_tab_switcher, null)
        title = root.findViewById(R.id.switcher_title)
        row = root.findViewById(R.id.switcher_row)
        scroll = root.findViewById(R.id.switcher_scroll)
        root.findViewById<View>(R.id.switcher_new).setOnClickListener {
            dismiss()
            listener.onSwitcherNewTab()
        }
        root.findViewById<View>(R.id.switcher_close_others).setOnClickListener {
            val keep = tabs.current ?: return@setOnClickListener
            act { listener.onSwitcherCloseOthers(keep) }
            rebuild(focus = keep)
        }

        val d = AlertDialog.Builder(activity, R.style.Theme_Couchtab_Dialog).setView(root).create()
        // The dialog moves focus to its first button once shown; put it on the open tab after that.
        d.setOnShowListener { root.post { focusCard(tabs.current) } }
        d.setOnDismissListener {
            dialog = null
            row = null
            scroll = null
            title = null
        }
        dialog = d
        fillCards()
        d.show()
        d.window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
        }
    }

    fun dismiss() {
        dialog?.dismiss()
    }

    /** The tabs changed elsewhere (e.g. a page opened a new one) while the switcher is open. */
    fun refresh() {
        if (!isShowing || acting) return
        val focused = row?.findFocus()?.let { cardTabOf(it) }
        rebuild(focus = focused ?: tabs.current)
    }

    /** A new picture of [tab] arrived. */
    fun updatePreview(tab: Tab) {
        val card = row?.findViewWithTag<View>(tab) ?: return
        bindPreview(card, tab)
    }

    private fun act(block: () -> Unit) {
        acting = true
        try {
            block()
        } finally {
            acting = false
        }
    }

    private fun rebuild(focus: Tab?) {
        fillCards()
        focusCard(focus)
    }

    private fun fillCards() {
        val row = row ?: return
        row.removeAllViews()
        title?.text = activity.getString(R.string.tabs_count, tabs.tabs.size)
        tabs.tabs.forEach { row.addView(card(it)) }
    }

    private fun card(tab: Tab): View {
        val view = LayoutInflater.from(activity).inflate(R.layout.item_tab_card, row, false)
        view.tag = tab
        val body = view.findViewById<View>(R.id.card_body)
        body.clipToOutline = true
        bindPreview(view, tab)

        val isStart = tab.isStartPage
        val host = Uri.parse(tab.url).host.orEmpty().removePrefix("www.")
        view.findViewById<TextView>(R.id.card_title).text =
            if (isStart) activity.getString(R.string.start_page) else tab.displayTitle
        view.findViewById<TextView>(R.id.card_host).text = if (isStart) "" else host
        view.findViewById<View>(R.id.card_current).visibility =
            if (tab === tabs.current) View.VISIBLE else View.GONE

        body.setOnClickListener {
            dismiss()
            listener.onSwitcherSelect(tab)
        }
        view.findViewById<View>(R.id.card_close).setOnClickListener {
            val index = tabs.tabs.indexOf(tab)
            act { listener.onSwitcherClose(tab) }
            // Focus the card that took this one's place (or the one before it).
            rebuild(focus = tabs.tabs.getOrNull(index) ?: tabs.tabs.getOrNull(index - 1))
        }
        // The focused card grows a little (as on TV home screens) and is kept in view.
        body.setOnFocusChangeListener { v, hasFocus ->
            val scale = if (hasFocus) 1.06f else 1f
            v.animate().scaleX(scale).scaleY(scale).setDuration(120).start()
            if (hasFocus) scrollToShow(v.parent as View)
        }
        return view
    }

    private fun bindPreview(card: View, tab: Tab) {
        val preview = card.findViewById<ImageView>(R.id.card_preview)
        val letter = card.findViewById<TextView>(R.id.card_letter)
        val picture = tab.preview
        when {
            tab.isStartPage -> {
                preview.scaleType = ImageView.ScaleType.CENTER_INSIDE
                val pad = Ui.dp(activity, 36)
                preview.setPadding(pad, pad, pad, pad)
                preview.setImageResource(R.drawable.logo_couchtab)
                letter.text = ""
            }
            picture != null -> {
                preview.scaleType = ImageView.ScaleType.CENTER_CROP
                preview.setPadding(0, 0, 0, 0)
                preview.setImageBitmap(picture)
                letter.text = ""
            }
            else -> {
                preview.setImageDrawable(null)
                val name = tab.title.ifBlank { Uri.parse(tab.url).host.orEmpty().removePrefix("www.") }
                letter.text = name.firstOrNull()?.uppercase() ?: "?"
            }
        }
    }

    private fun focusCard(tab: Tab?) {
        val row = row ?: return
        val card = tab?.let { row.findViewWithTag<View>(it) } ?: row.getChildAt(0) ?: return
        card.findViewById<View>(R.id.card_body).requestFocus()
        row.post { scrollToShow(card) }
    }

    private fun scrollToShow(card: View) {
        val scroll = scroll ?: return
        val left = card.left - Ui.dp(activity, 24)
        val right = card.right + Ui.dp(activity, 24)
        when {
            left < scroll.scrollX -> scroll.smoothScrollTo(left, 0)
            right > scroll.scrollX + scroll.width -> scroll.smoothScrollTo(right - scroll.width, 0)
        }
    }

    private fun cardTabOf(view: View): Tab? {
        var v: View? = view
        while (v != null && v.tag !is Tab) v = v.parent as? View
        return v?.tag as? Tab
    }
}
