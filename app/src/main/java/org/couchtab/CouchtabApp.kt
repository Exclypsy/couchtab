package org.couchtab

import android.app.ActivityManager
import android.app.Application
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import java.io.File

class CouchtabApp : Application() {

    val prefs: Prefs by lazy { Prefs(this) }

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
            .consoleOutput(BuildConfig.DEBUG)
            .remoteDebuggingEnabled(BuildConfig.DEBUG)
            .build()
        GeckoRuntime.create(this, settings)
    }

    /**
     * Gecko preferences tuned for TVs with 1.5–2 GB of RAM. GeckoView reads this file at startup
     * because its path is passed explicitly (works in release builds too).
     */
    private fun writeGeckoConfig(): File {
        val prefs = LinkedHashMap(GECKO_PREFS)
        if (totalRamBytes() <= LOW_RAM_BYTES) {
            // Page animations and scrolling at 30 instead of 60 frames per second: halves the
            // rendering work on weak TV chips. Video playback keeps its own frame rate.
            prefs["layout.frame_rate"] = "30"
        }
        val yaml = buildString {
            appendLine("prefs:")
            prefs.forEach { (name, value) -> appendLine("  $name: $value") }
        }
        val file = File(filesDir, "geckoview-config.yaml")
        if (!file.exists() || file.readText() != yaml) file.writeText(yaml)
        return file
    }

    private fun totalRamBytes(): Long {
        val info = ActivityManager.MemoryInfo()
        (getSystemService(ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(info)
        return info.totalMem
    }

    private companion object {
        const val LOW_RAM_BYTES = 3L * 1024 * 1024 * 1024

        val GECKO_PREFS = linkedMapOf(
            // Don't give each site its own process (0 = isolate nothing).
            "fission.webContentIsolationStrategy" to "0",
            // No spare content process kept warm in the background.
            "dom.ipc.processPrelaunch.enabled" to "false",
            "dom.ipc.processCount" to "1",
            // Compositing in the main process instead of a separate GPU process.
            "layers.gpu-process.enabled" to "false",
            // Don't keep previous pages alive in memory for an instant BACK.
            "browser.sessionhistory.max_total_viewers" to "0",
            // Smaller in-memory caches (KB).
            "browser.cache.memory.capacity" to "16384",
            "image.mem.surfacecache.max_size_kb" to "98304",
            // No speculative downloads and connections.
            "network.prefetch-next" to "false",
            "network.dns.disablePrefetch" to "true",
            "network.predictor.enabled" to "false",
        )
    }
}
