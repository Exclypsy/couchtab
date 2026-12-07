package org.couchtab

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** Small helpers for remote-control friendly dialogs. */
object Ui {

    fun dialog(context: Context): AlertDialog.Builder = AlertDialog.Builder(context, R.style.Theme_Couchtab_Dialog)

    /**
     * Shows the dialog with remote-friendly initial focus: the list if there is one,
     * otherwise the positive button.
     */
    fun AlertDialog.Builder.showFocused(): AlertDialog {
        val dialog = create()
        dialog.setOnShowListener {
            val list = dialog.listView
            if (list != null) {
                list.requestFocus()
            } else {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.takeIf { it.visibility == android.view.View.VISIBLE }?.requestFocus()
            }
        }
        dialog.show()
        return dialog
    }

    fun dp(context: Context, value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()

    fun editText(context: Context, initial: String = "", hint: String = "", uri: Boolean = false): EditText =
        EditText(context).apply {
            setText(initial)
            this.hint = hint
            isSingleLine = true
            inputType = if (uri) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            } else {
                InputType.TYPE_CLASS_TEXT
            }
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setSelectAllOnFocus(true)
        }

    fun column(context: Context, vararg views: android.view.View): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(context, 20)
            setPadding(pad, dp(context, 8), pad, 0)
            views.forEach { addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        }

    /** Single text field dialog. The keyboard opens immediately; its Done key confirms. */
    fun input(
        context: Context,
        title: String,
        initial: String = "",
        hint: String = "",
        uri: Boolean = false,
        onOk: (String) -> Unit,
    ): AlertDialog {
        val field = editText(context, initial, hint, uri)
        val dialog = dialog(context)
            .setTitle(title)
            .setView(column(context, field))
            .setPositiveButton(android.R.string.ok) { _, _ -> onOk(field.text.toString()) }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        field.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO) {
                dialog.dismiss()
                onOk(field.text.toString())
                true
            } else {
                false
            }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
        field.requestFocus()
        return dialog
    }

    /** A big, clearly focusable button for custom dialog layouts. */
    fun button(context: Context, text: String, onClick: () -> Unit): Button =
        Button(context, null, 0, R.style.Couchtab_Button).apply {
            this.text = text
            isAllCaps = false
            isSingleLine = true
            setOnClickListener { onClick() }
        }

    fun label(context: Context, text: CharSequence, sizeSp: Float = 16f, secondary: Boolean = false): TextView =
        TextView(context).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(context.getColor(if (secondary) R.color.text_secondary else R.color.text_primary))
            gravity = Gravity.START
        }

    fun row(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
    }
}
