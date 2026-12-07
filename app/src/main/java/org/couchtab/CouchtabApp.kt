package org.couchtab

import android.app.Application
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import java.io.File

class CouchtabApp : Application() {

    val prefs: Prefs by lazy { Prefs(this) }

    override fun onCreate() {
        super.onCreate()
        // Start the engine right away in the app's own process (not in GeckoView's child
        // processes, which run this class too), so it is warming up while the screen opens.
        if (isMainProcess()) runtime
    }

    private fun isMainProcess(): Boolean {
        val name = if (android.os.Build.VERSION.SDK_INT >= 28) {
            getProcessName()
        } else {
            runCatching { File("/proc/self/cmdline").readText().trim('\u0000', ' ') }.getOrDefault("")
        }
        return name == packageName
    }

    /**
     * One Gecko engine per process. Created lazily so that GeckoView's own child processes
     * (which also instantiate this Application class) never start a second engine.
     */
    val runtime: GeckoRuntime by lazy {
        val settings = GeckoRuntimeSettings.Builder()
            .configFilePath(writeGeckoConfig().path)
            // Lets the "Add to Firefox" button on addons.mozilla.org install extensions.
            .extensionsWebAPIEnabled(true)
            // Extensions need their own process (GeckoView no longer supports them in the main
            // one: their popups stay empty). The memory savings below keep it from being killed,
            // and ExtensionsManager restarts it if Gecko gives up after crashes.
            .extensionsProcessEnabled(true)
            // Fission stays on (extension popups need it), but the isolation strategy below puts
            // all websites into one shared content process instead of one process per site.
            .fissionEnabled(true)
            // Let Gecko free caches when Android reports memory pressure.
            .lowMemoryDetection(true)
            .aboutConfigEnabled(true)
            // TV text fields should not zoom the page in when focused.
            .inputAutoZoomEnabled(false)
            // Two quick OK presses must never zoom the page: on a TV that is always unintended.
            .doubleTapZoomingEnabled(false)
            // Lists for the engine's own ad/tracker blocking; sessions turn it on (Prefs.fastBlocking).
            .contentBlocking(
                ContentBlocking.Settings.Builder()
                    .antiTracking(ContentBlocking.AntiTracking.STRICT)
                    .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.STRICT)
                    .build(),
            )
            // Logging every page's JavaScript console costs CPU on busy sites.
            .consoleOutput(false)
            .remoteDebuggingEnabled(BuildConfig.DEBUG)
            .build()
        GeckoRuntime.create(this, settings)
    }

    /**
     * Gecko preferences tuned for TVs with 1.5–2 GB of RAM. GeckoView reads this file at startup
     * because its path is passed explicitly (works in release builds too).
     */
    private fun writeGeckoConfig(): File {
        // Measured on a TCL Smart TV Pro: capping Gecko at 30 fps or turning off its GPU process
        // makes 60 fps video drop most of its frames, so neither is done here.
        val prefs = LinkedHashMap(GECKO_PREFS)
        val yaml = buildString {
            appendLine("prefs:")
            prefs.forEach { (name, value) -> appendLine("  $name: $value") }
        }
        val file = File(filesDir, "geckoview-config.yaml")
        if (!file.exists() || file.readText() != yaml) file.writeText(yaml)
        return file
    }

    private companion object {
        val GECKO_PREFS = linkedMapOf(
            // Don't give each site its own process (0 = isolate nothing).
            "fission.webContentIsolationStrategy" to "0",
            // No spare content process kept warm in the background.
            "dom.ipc.processPrelaunch.enabled" to "false",
            "dom.ipc.processCount" to "1",
            // Don't keep previous pages alive in memory for an instant BACK.
            "browser.sessionhistory.max_total_viewers" to "0",
            // Smaller in-memory caches (KB).
            "browser.cache.memory.capacity" to "16384",
            "image.mem.surfacecache.max_size_kb" to "65536",
            // Streaming video buffers ahead at most 50 MB of video and 10 MB of audio
            // (Gecko's default allows about twice that, too much next to the TV's own apps).
            "media.mediasource.eviction_threshold.video" to "52428800",
            "media.mediasource.eviction_threshold.audio" to "10485760",
            // The pointer scrolls with many small wheel steps per second; animating each one
            // separately only costs CPU.
            "general.smoothScroll.mouseWheel" to "false",
            // No link prefetching (downloads whole pages the user may never open). DNS prefetch and
            // the network predictor stay on: they make pages start loading noticeably sooner.
            "network.prefetch-next" to "false",
        )
    }
}
