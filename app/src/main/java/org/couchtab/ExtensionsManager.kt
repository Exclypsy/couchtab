package org.couchtab

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.ExperimentalGeckoViewApi
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController

/** An extension we offer as a one-click install from addons.mozilla.org. */
data class RecommendedExtension(val id: String, val name: String, val description: String, val slug: String) {
    val xpiUrl: String get() = "https://addons.mozilla.org/firefox/downloads/latest/$slug/latest.xpi"
}

/**
 * Installs and manages Firefox WebExtensions (signed .xpi files from addons.mozilla.org)
 * through GeckoView's [WebExtensionController].
 */
class ExtensionsManager(
    private val context: Context,
    private val runtime: GeckoRuntime,
    private val prefs: Prefs,
    private val host: Host,
) {

    interface Host {
        /** Ask the user to accept the permissions of an extension that is about to be installed. */
        fun confirmInstall(extension: WebExtension, permissions: Array<String>, origins: Array<String>): GeckoResult<WebExtension.PermissionPromptResponse>

        /** Ask the user to accept new permissions (update or permissions.request()). */
        fun confirmPermissions(extension: WebExtension, permissions: Array<String>, origins: Array<String>): GeckoResult<AllowOrDeny>

        fun onExtensionsChanged(extensions: List<WebExtension>)
        fun onBrowserActionChanged(extension: WebExtension, action: WebExtension.Action)

        /** The extension wants its toolbar popup shown. Return an *open* session to render it in. */
        fun openPopup(extension: WebExtension, action: WebExtension.Action, toggle: Boolean): GeckoResult<GeckoSession>?

        /** tabs.create(): return a new, *unopened* session; Gecko loads the page into it. */
        fun openExtensionTab(extension: WebExtension, url: String?, active: Boolean): GeckoResult<GeckoSession>?

        fun openOptionsPage(extension: WebExtension)
        fun showMessage(message: String)

        /** Called after the user installed [extension] from the app. */
        fun onExtensionInstalled(extension: WebExtension)
    }

    private val controller: WebExtensionController get() = runtime.webExtensionController

    var installed: List<WebExtension> = emptyList()
        private set

    /** Default (not tab-specific) toolbar action of each extension, by extension id. */
    val browserActions = linkedMapOf<String, WebExtension.Action>()

    fun start() {
        controller.setPromptDelegate(object : WebExtensionController.PromptDelegate {
            override fun onInstallPromptRequest(
                extension: WebExtension,
                permissions: Array<String>,
                origins: Array<String>,
                dataCollectionPermissions: Array<String>,
            ): GeckoResult<WebExtension.PermissionPromptResponse> = host.confirmInstall(extension, permissions, origins)

            override fun onUpdatePrompt(
                extension: WebExtension,
                newPermissions: Array<String>,
                newOrigins: Array<String>,
                newDataCollectionPermissions: Array<String>,
            ): GeckoResult<AllowOrDeny> = host.confirmPermissions(extension, newPermissions, newOrigins)

            override fun onOptionalPrompt(
                extension: WebExtension,
                permissions: Array<String>,
                origins: Array<String>,
                dataCollectionPermissions: Array<String>,
            ): GeckoResult<AllowOrDeny> = host.confirmPermissions(extension, permissions, origins)
        })

        // Gecko stops starting the extension process after repeated crashes, on a TV because it ran
        // out of memory. Restarting it at once would only repeat that until Android kills the whole
        // app, so pages load without extensions for a minute (the engine's own blocking stays on).
        controller.setExtensionProcessDelegate(object : WebExtensionController.ExtensionProcessDelegate {
            override fun onDisabledProcessSpawning() {
                Log.w(TAG, "Extension process crashed repeatedly; retrying in $PROCESS_RETRY_MS ms")
                host.showMessage(context.getString(R.string.ext_paused))
                Handler(Looper.getMainLooper()).postDelayed({ controller.enableExtensionProcessSpawning() }, PROCESS_RETRY_MS)
            }
        })

        controller.setAddonManagerDelegate(object : WebExtensionController.AddonManagerDelegate {
            override fun onInstalled(extension: WebExtension) = refresh()
            override fun onUninstalled(extension: WebExtension) {
                browserActions.remove(extension.id)
                refresh()
            }
            override fun onEnabled(extension: WebExtension) = refresh()
            override fun onDisabled(extension: WebExtension) = refresh()
            override fun onReady(extension: WebExtension) = refresh()
        })

        refresh()
        applyHiddenHosts()
    }

    private val handler = Handler(Looper.getMainLooper())
    private val hiddenHosts = prefs.engineBlockedHosts.toMutableSet()
    private val applyHidden = Runnable { applyHiddenHosts() }

    /** Gecko's own list of domains that extensions may not touch (Mozilla's account and add-on sites). */
    private var mozillaDomains: String? = null

    /**
     * Stops asking extensions about the host of [uri], which the engine has just blocked itself.
     *
     * Gecko asks extensions first, and AdNauseam answers for each ad request by searching the text
     * of all its filter lists. Every other request waits meanwhile: on ad-heavy pages that added up
     * to several seconds per page load, for requests the engine then blocked anyway.
     */
    fun hideBlockedHost(uri: String) {
        val name = Uri.parse(uri).host?.lowercase() ?: return
        // shortcut: no eviction, networks with random subdomains could fill the list; add it if that is ever seen.
        if (name in hiddenHosts || hiddenHosts.size >= MAX_HIDDEN_HOSTS) return
        if (SELF_ADVERTISERS.any { name == it || name.endsWith(".$it") }) return
        hiddenHosts += name
        prefs.engineBlockedHosts = hiddenHosts
        handler.removeCallbacks(applyHidden)
        handler.postDelayed(applyHidden, 1000) // a page brings many new hosts at once
    }

    /**
     * Hands the hidden hosts to Gecko; none while the engine's blocking is off.
     * shortcut: sites with a blocking exception share this list, so extensions do not see these ad
     * hosts there either; make it follow the open site if that matters.
     */
    @OptIn(ExperimentalGeckoViewApi::class)
    fun applyHiddenHosts() {
        val mozilla = mozillaDomains
        if (mozilla == null) {
            GeckoPreferenceController.getGeckoPref(RESTRICTED_DOMAINS_PREF).accept({ pref ->
                mozillaDomains = pref?.defaultValue as? String ?: return@accept
                applyHiddenHosts()
            }, { Log.w(TAG, "Could not read $RESTRICTED_DOMAINS_PREF", it) })
            return
        }
        val hosts = if (prefs.fastBlocking) hiddenHosts else emptySet()
        GeckoPreferenceController.setGeckoPref(
            RESTRICTED_DOMAINS_PREF,
            (listOf(mozilla) + hosts).joinToString(","),
            GeckoPreferenceController.PREF_BRANCH_DEFAULT,
        ).accept({ Log.i(TAG, "${hosts.size} blocked hosts hidden from extensions") }, { Log.w(TAG, "Could not hide hosts", it) })
    }

    fun refresh() {
        controller.list().accept({ list ->
            installed = list.orEmpty().filterNot { it.isBuiltIn }
            installed.forEach(::attachDelegates)
            host.onExtensionsChanged(installed)
        }, { error ->
            Log.w(TAG, "Could not list extensions", error)
        })
    }

    fun isInstalled(id: String) = installed.any { it.id == id }

    fun install(url: String) {
        host.showMessage(context.getString(R.string.ext_downloading))
        controller.install(url, WebExtensionController.INSTALLATION_METHOD_MANAGER).accept({ extension ->
            if (extension != null) {
                host.showMessage(context.getString(R.string.ext_installed, extension.metaData.name ?: extension.id))
                host.onExtensionInstalled(extension)
            }
            refresh()
        }, { error ->
            Log.w(TAG, "Install failed: $url", error)
            val cancelled = (error as? WebExtension.InstallException)?.code ==
                WebExtension.InstallException.ErrorCodes.ERROR_USER_CANCELED
            if (!cancelled) host.showMessage(installErrorMessage(error))
        })
    }

    fun uninstall(extension: WebExtension) {
        controller.uninstall(extension).accept({ refresh() }, { host.showMessage(context.getString(R.string.ext_failed, it?.message)) })
    }

    fun setEnabled(extension: WebExtension, enabled: Boolean) {
        val result = if (enabled) {
            controller.enable(extension, WebExtensionController.EnableSource.USER)
        } else {
            controller.disable(extension, WebExtensionController.EnableSource.USER)
        }
        result.accept({ refresh() }, { host.showMessage(context.getString(R.string.ext_failed, it?.message)) })
    }

    fun update(extension: WebExtension) {
        controller.update(extension).accept({ updated ->
            host.showMessage(
                if (updated == null) context.getString(R.string.ext_up_to_date)
                else context.getString(R.string.ext_updated, updated.metaData.version),
            )
            refresh()
        }, { host.showMessage(context.getString(R.string.ext_failed, it?.message)) })
    }

    private fun attachDelegates(extension: WebExtension) {
        extension.setActionDelegate(object : WebExtension.ActionDelegate {
            override fun onBrowserAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) {
                if (session != null) return // per-tab overrides are not shown
                browserActions[extension.id] = action
                host.onBrowserActionChanged(extension, action)
            }

            override fun onOpenPopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? =
                host.openPopup(extension, action, toggle = false)

            override fun onTogglePopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? =
                host.openPopup(extension, action, toggle = true)
        })

        extension.setTabDelegate(object : WebExtension.TabDelegate {
            override fun onNewTab(source: WebExtension, createDetails: WebExtension.CreateTabDetails): GeckoResult<GeckoSession>? =
                host.openExtensionTab(source, createDetails.url, createDetails.active != false)

            override fun onOpenOptionsPage(source: WebExtension) = host.openOptionsPage(source)
        })
    }

    private fun installErrorMessage(error: Throwable?): String {
        val e = error as? WebExtension.InstallException
            ?: return context.getString(R.string.ext_install_failed, error?.message.orEmpty())
        val reason = when (e.code) {
            WebExtension.InstallException.ErrorCodes.ERROR_NETWORK_FAILURE -> R.string.ext_err_network
            WebExtension.InstallException.ErrorCodes.ERROR_SIGNEDSTATE_REQUIRED -> R.string.ext_err_unsigned
            WebExtension.InstallException.ErrorCodes.ERROR_CORRUPT_FILE -> R.string.ext_err_corrupt
            WebExtension.InstallException.ErrorCodes.ERROR_INCOMPATIBLE -> R.string.ext_err_incompatible
            WebExtension.InstallException.ErrorCodes.ERROR_BLOCKLISTED -> R.string.ext_err_blocked
            WebExtension.InstallException.ErrorCodes.ERROR_USER_CANCELED -> R.string.ext_err_cancelled
            else -> null
        }
        return context.getString(R.string.ext_install_failed, reason?.let { context.getString(it) } ?: "#${e.code}")
    }

    companion object {
        private const val TAG = "CouchtabExtensions"
        private const val PROCESS_RETRY_MS = 60_000L
        private const val RESTRICTED_DOMAINS_PREF = "extensions.webextensions.restrictedDomains"
        private const val MAX_HIDDEN_HOSTS = 400

        /**
         * Ad and tracking domains of companies with popular sites of their own. The engine lets them
         * through on those sites (Google's ads on YouTube), where the extension has to filter them.
         */
        private val SELF_ADVERTISERS = listOf(
            "google.com", "doubleclick.net", "googleadservices.com", "googlesyndication.com",
            "googletagmanager.com", "googletagservices.com", "google-analytics.com", "youtube.com",
            "facebook.com", "facebook.net", "amazon-adsystem.com", "bing.com", "yahoo.com",
            "twitter.com", "ads-twitter.com", "tiktok.com", "yandex.ru", "seznam.cz", "imedia.cz",
        )

        val RECOMMENDED = listOf(
            RecommendedExtension(
                id = "adnauseam@rednoise.org",
                name = "AdNauseam",
                description = "Blocks ads and quietly clicks them to pollute tracker profiles (uBlock Origin based).",
                slug = "adnauseam",
            ),
            RecommendedExtension(
                id = "uBlock0@raymondhill.net",
                name = "uBlock Origin",
                description = "Efficient wide-spectrum content blocker.",
                slug = "ublock-origin",
            ),
        )

        const val AMO_URL = "https://addons.mozilla.org/android/"
        const val ADNAUSEAM_ID = "adnauseam@rednoise.org"
    }
}
