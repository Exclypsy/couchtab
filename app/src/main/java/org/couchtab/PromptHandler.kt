package org.couchtab

import android.app.Activity
import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.mozilla.geckoview.AllowOrDeny
import org.couchtab.Ui.showFocused
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate.AlertPrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.AuthPrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.BeforeUnloadPrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ButtonPrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ChoicePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse
import org.mozilla.geckoview.GeckoSession.PromptDelegate.RepostConfirmPrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.TextPrompt
import org.mozilla.geckoview.StorageController

/**
 * Shows web page dialogs (alert/confirm/prompt, <select> pickers, HTTP auth) as TV dialogs
 * and answers permission requests without bothering the user.
 */
class PromptHandler(private val activity: Activity) : PromptDelegate, PermissionDelegate {

    /** Completes a [GeckoResult] once, no matter how many dialog callbacks fire. */
    private class Once<T>(val result: GeckoResult<T> = GeckoResult()) {
        private var done = false
        fun complete(value: T) {
            if (!done) {
                done = true
                result.complete(value)
            }
        }
    }

    private fun canShow() = !activity.isFinishing && !activity.isDestroyed

    override fun onAlertPrompt(session: GeckoSession, prompt: AlertPrompt): GeckoResult<PromptResponse>? {
        if (!canShow()) return null
        val once = Once<PromptResponse>()
        Ui.dialog(activity)
            .setTitle(prompt.title?.takeIf { it.isNotBlank() })
            .setMessage(prompt.message)
            .setPositiveButton(android.R.string.ok) { _, _ -> once.complete(prompt.dismiss()) }
            .setOnDismissListener { once.complete(prompt.dismiss()) }
            .showFocused()
        return once.result
    }

    override fun onButtonPrompt(session: GeckoSession, prompt: ButtonPrompt): GeckoResult<PromptResponse>? {
        if (!canShow()) return null
        val once = Once<PromptResponse>()
        Ui.dialog(activity)
            .setTitle(prompt.title?.takeIf { it.isNotBlank() })
            .setMessage(prompt.message)
            .setPositiveButton(android.R.string.ok) { _, _ -> once.complete(prompt.confirm(ButtonPrompt.Type.POSITIVE)) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> once.complete(prompt.confirm(ButtonPrompt.Type.NEGATIVE)) }
            .setOnDismissListener { once.complete(prompt.dismiss()) }
            .showFocused()
        return once.result
    }

    override fun onTextPrompt(session: GeckoSession, prompt: TextPrompt): GeckoResult<PromptResponse>? {
        if (!canShow()) return null
        val once = Once<PromptResponse>()
        val message = Ui.label(activity, prompt.message.orEmpty())
        val field = Ui.editText(activity, prompt.defaultValue.orEmpty())
        Ui.dialog(activity)
            .setTitle(prompt.title?.takeIf { it.isNotBlank() })
            .setView(Ui.column(activity, message, field))
            .setPositiveButton(android.R.string.ok) { _, _ -> once.complete(prompt.confirm(field.text.toString())) }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { once.complete(prompt.dismiss()) }
            .showFocused()
        return once.result
    }

    override fun onChoicePrompt(session: GeckoSession, prompt: ChoicePrompt): GeckoResult<PromptResponse>? {
        if (!canShow()) return null
        val once = Once<PromptResponse>()

        // Flatten <optgroup>s; separators and disabled options are not selectable.
        val choices = mutableListOf<ChoicePrompt.Choice>()
        val labels = mutableListOf<String>()
        fun collect(items: Array<ChoicePrompt.Choice>?, prefix: String) {
            items?.forEach { choice ->
                when {
                    choice.separator -> Unit
                    choice.items != null -> collect(choice.items, "${choice.label} › ")
                    !choice.disabled -> {
                        choices += choice
                        labels += prefix + choice.label
                    }
                }
            }
        }
        collect(prompt.choices, "")
        if (choices.isEmpty()) return GeckoResult.fromValue(prompt.dismiss())

        val builder = Ui.dialog(activity).setTitle(prompt.title?.takeIf { it.isNotBlank() })
        if (prompt.type == ChoicePrompt.Type.MULTIPLE) {
            val checked = BooleanArray(choices.size) { choices[it].selected }
            builder.setMultiChoiceItems(labels.toTypedArray(), checked) { _, which, isChecked -> checked[which] = isChecked }
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val selected = choices.filterIndexed { i, _ -> checked[i] }.toTypedArray()
                    once.complete(prompt.confirm(selected))
                }
                .setNegativeButton(android.R.string.cancel, null)
        } else {
            val selectedIndex = choices.indexOfFirst { it.selected }
            builder.setSingleChoiceItems(labels.toTypedArray(), selectedIndex) { dialog, which ->
                once.complete(prompt.confirm(choices[which]))
                dialog.dismiss()
            }
        }
        builder.setOnDismissListener { once.complete(prompt.dismiss()) }.showFocused()
        return once.result
    }

    override fun onAuthPrompt(session: GeckoSession, prompt: AuthPrompt): GeckoResult<PromptResponse>? {
        if (!canShow()) return null
        val once = Once<PromptResponse>()
        val onlyPassword = prompt.authOptions.flags and AuthPrompt.AuthOptions.Flags.ONLY_PASSWORD != 0
        val user = Ui.editText(activity, prompt.authOptions.username.orEmpty(), activity.getString(R.string.username)).apply {
            imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        val pass = Ui.editText(activity, prompt.authOptions.password.orEmpty(), activity.getString(R.string.password)).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val message = Ui.label(activity, prompt.message.orEmpty())
        val content = if (onlyPassword) Ui.column(activity, message, pass) else Ui.column(activity, message, user, pass)
        Ui.dialog(activity)
            .setTitle(prompt.title?.takeIf { it.isNotBlank() } ?: activity.getString(R.string.sign_in))
            .setView(content)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                once.complete(
                    if (onlyPassword) prompt.confirm(pass.text.toString())
                    else prompt.confirm(user.text.toString(), pass.text.toString()),
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { once.complete(prompt.dismiss()) }
            .showFocused()
        return once.result
    }

    override fun onBeforeUnloadPrompt(session: GeckoSession, prompt: BeforeUnloadPrompt): GeckoResult<PromptResponse>? {
        if (!canShow()) return null
        val once = Once<PromptResponse>()
        Ui.dialog(activity)
            .setTitle(R.string.leave_page_title)
            .setMessage(R.string.leave_page_message)
            .setPositiveButton(R.string.leave) { _, _ -> once.complete(prompt.confirm(AllowOrDeny.ALLOW)) }
            .setNegativeButton(R.string.stay) { _, _ -> once.complete(prompt.confirm(AllowOrDeny.DENY)) }
            .setOnDismissListener { once.complete(prompt.confirm(AllowOrDeny.DENY)) }
            .showFocused()
        return once.result
    }

    /** Gecko's own pop-up blocker caught a window opened without a click: keep it blocked. */
    override fun onPopupPrompt(session: GeckoSession, prompt: PromptDelegate.PopupPrompt): GeckoResult<PromptResponse> =
        GeckoResult.fromValue(prompt.confirm(AllowOrDeny.DENY))

    override fun onRepostConfirmPrompt(session: GeckoSession, prompt: RepostConfirmPrompt): GeckoResult<PromptResponse>? {
        if (!canShow()) return null
        val once = Once<PromptResponse>()
        Ui.dialog(activity)
            .setMessage(R.string.repost_message)
            .setPositiveButton(R.string.resend) { _, _ -> once.complete(prompt.confirm(AllowOrDeny.ALLOW)) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> once.complete(prompt.confirm(AllowOrDeny.DENY)) }
            .setOnDismissListener { once.complete(prompt.confirm(AllowOrDeny.DENY)) }
            .showFocused()
        return once.result
    }

    // --- Permissions: allow what video sites need, deny everything that needs hardware or tracks you.

    override fun onContentPermissionRequest(session: GeckoSession, perm: ContentPermission): GeckoResult<Int> {
        val allow = when (perm.permission) {
            PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE,
            PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS, // DRM video (Widevine)
            PermissionDelegate.PERMISSION_PERSISTENT_STORAGE,
            PermissionDelegate.PERMISSION_STORAGE_ACCESS,
            -> true
            // Muted videos that start on their own are trailers and ads behind the page. One took
            // 150 MB and most of the CPU. Once the user has pressed OK on a page they may play.
            PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE -> !(activity.application as CouchtabApp).lowRam
            else -> false
        }
        return GeckoResult.fromValue(if (allow) ContentPermission.VALUE_ALLOW else ContentPermission.VALUE_DENY)
    }

    /** Gecko remembers the answers per site, and versions up to 0.1.8 let muted videos start everywhere. */
    fun denyStoredMutedAutoplay(storage: StorageController) {
        storage.allPermissions.accept({ permissions ->
            permissions.orEmpty()
                .filter { it.permission == PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE }
                .filter { it.value == ContentPermission.VALUE_ALLOW }
                .forEach { storage.setPermission(it, ContentPermission.VALUE_DENY) }
        }, { android.util.Log.w("couchtab", "Could not read stored permissions", it) })
    }

    override fun onAndroidPermissionsRequest(
        session: GeckoSession,
        permissions: Array<out String>?,
        callback: PermissionDelegate.Callback,
    ) = callback.reject()

    override fun onMediaPermissionRequest(
        session: GeckoSession,
        uri: String,
        video: Array<out PermissionDelegate.MediaSource>?,
        audio: Array<out PermissionDelegate.MediaSource>?,
        callback: PermissionDelegate.MediaCallback,
    ) = callback.reject()
}
