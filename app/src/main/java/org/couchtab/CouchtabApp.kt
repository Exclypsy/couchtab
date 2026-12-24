package org.couchtab

import android.app.ActivityManager
import android.app.Application
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import java.io.File

class CouchtabApp : Application() {

    val prefs: Prefs by lazy { Prefs(this) }

    /** Most TVs and streaming sticks: 1.5-2 GB of RAM, shared with the system and the graphics chip. */
    val lowRam: Boolean by lazy {
        val memory = ActivityManager.MemoryInfo()
        getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        memory.totalMem < 3L * 1024 * 1024 * 1024
    }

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
                    .antiTracking(BLOCKED_CATEGORIES)
                    // The base lists, as in Firefox's Standard mode. The strict ones also mark
                    // video CDNs as trackers, which delays or blocks embedded players.
                    .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.DEFAULT)
                    .build(),
            )
            // Off even in debug builds: logging every page's JavaScript console costs CPU, and some
            // video sites read console use as "developer tools are open" and refuse to play.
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

    companion object {
        /**
         * Ads, analytics, cryptominers, fingerprinters and email trackers are not loaded at all;
         * social trackers only lose their cookies. "Tracking content" (CONTENT) and social widgets
         * are left alone: those lists hold CDNs and players (unpkg.com, video embeds), and blocking
         * them stops videos on many sites. AdNauseam still filters those requests precisely.
         */
        const val BLOCKED_CATEGORIES =
            ContentBlocking.AntiTracking.AD or
                ContentBlocking.AntiTracking.ANALYTIC or
                ContentBlocking.AntiTracking.CRYPTOMINING or
                ContentBlocking.AntiTracking.FINGERPRINTING or
                ContentBlocking.AntiTracking.STP or
                ContentBlocking.AntiTracking.EMAIL

        private val GECKO_PREFS = linkedMapOf(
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
            // couchtab has no page translation; its language detector alone took 18 MB.
            "browser.translations.enable" to "false",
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
            // AdNauseam rebuilds 500,000 filters when its lists update. With Gecko's desktop defaults
            // its process then holds about 1 GB, mostly garbage, and Android kills it or the app.
            // Collect once the heap has grown by 20 % instead of 50-200 %.
            "javascript.options.mem.gc_high_frequency_small_heap_growth" to "150",
            "javascript.options.mem.gc_high_frequency_large_heap_growth" to "120",
            "javascript.options.mem.gc_low_frequency_heap_growth" to "120",
            "javascript.options.mem.gc_malloc_threshold_base_mb" to "16",
            "javascript.options.mem.gc_allocation_threshold_mb" to "10",
            "javascript.options.mem.nursery.max_kb" to "8192",
            // Two kills of the extension process within two minutes mean the TV is out of memory:
            // stop restarting it for a while (see ExtensionsManager) before the whole app is killed.
            "extensions.webextensions.crash.threshold" to "1",
            "extensions.webextensions.crash.timeframe" to "120000",
        )
    }
}
