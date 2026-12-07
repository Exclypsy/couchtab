package org.couchtab

import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.widget.FrameLayout

/** Root view that lets [MainActivity] see keys before the input method can consume them. */
class RootLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    override fun dispatchKeyEventPreIme(event: KeyEvent): Boolean {
        val activity = context as? MainActivity
        if (activity != null && activity.onKeyPreIme(event)) return true
        return super.dispatchKeyEventPreIme(event)
    }
}
