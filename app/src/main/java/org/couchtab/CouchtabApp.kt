package org.couchtab

import android.app.Application
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings

class CouchtabApp : Application() {

    val prefs: Prefs by lazy { Prefs(this) }

    /**
     * One Gecko engine per process. Created lazily so that GeckoView's own child processes
     * (which also instantiate this Application class) never start a second engine.
     */
    val runtime: GeckoRuntime by lazy {
        val settings = GeckoRuntimeSettings.Builder()
            // Lets the "Add to Firefox" button on addons.mozilla.org install extensions.
            .extensionsWebAPIEnabled(true)
            .extensionsProcessEnabled(true)
            // One content process for all sites instead of one per site (Fission): a TV has
            // 1.5–2 GB of RAM and ad-heavy pages would otherwise spawn dozens of processes.
            .fissionEnabled(false)
            // Let Gecko free caches when Android reports memory pressure.
            .lowMemoryDetection(true)
            .aboutConfigEnabled(true)
            // TV text fields should not zoom the page in when focused.
            .inputAutoZoomEnabled(false)
            .consoleOutput(BuildConfig.DEBUG)
            .remoteDebuggingEnabled(BuildConfig.DEBUG)
            .build()
        GeckoRuntime.create(this, settings)
    }
}
