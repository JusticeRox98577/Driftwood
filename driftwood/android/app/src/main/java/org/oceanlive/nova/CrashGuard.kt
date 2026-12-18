package org.oceanlive.nova

import android.content.Context
import android.os.Handler
import android.os.Message
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Pure: the crash window. Crash times are elapsedRealtime (a clock set by GPS can't make one look old or new); they are
 * stored with the boot they happened in ([bootId]) and an earlier boot's times are all dropped, so a crash loop never
 * spans a reboot (elapsedRealtime starts again at 0, so its numbers alone can't tell). [LIMIT] crashes within
 * [WINDOW_MS] is a crash loop.
 */
object CrashWindow {
    const val WINDOW_MS = 60_000L
    const val LIMIT = 3
    /** The most times kept (more is never needed to decide). */
    const val KEEP = 8

    /**
     * [times] plus a crash at [now]: only the ones in the window before it, oldest first. [sameBoot] false (the times
     * were stored in an earlier boot) drops them all, whatever their numbers.
     */
    fun record(times: List<Long>, now: Long, sameBoot: Boolean = true): List<Long> =
        ((if (sameBoot) times else emptyList()).filter { it in (now - WINDOW_MS)..now } + now).sorted().takeLast(KEEP)

    /**
     * This boot of the car's screen: Android's boot count when it has one ([bootCount] >= 0), else the wall-clock time
     * it booted ([wallMs] - [elapsedMs]) to the 10 minutes (a clock corrected later by a few minutes still matches).
     */
    fun bootId(bootCount: Int, wallMs: Long, elapsedMs: Long): String =
        if (bootCount >= 0) "c$bootCount" else "w${(wallMs - elapsedMs) / 600_000L}"

    /** Whether [times] (with the latest at [now]) are a crash loop: [LIMIT] or more within the window. */
    fun loop(times: List<Long>, now: Long): Boolean = times.count { it in (now - WINDOW_MS)..now } >= LIMIT

    fun encode(times: List<Long>): String = times.joinToString(",")

    /** Tolerant: anything that isn't a number is skipped. */
    fun decode(s: String?): List<Long> = s.orEmpty().split(',').mapNotNull { it.trim().toLongOrNull() }

    /** One line for the log and the notice: the thread, the exception and its message (cut short). */
    fun describe(thread: String, e: Throwable): String {
        val root = generateSequence(e) { it.cause?.takeIf { c -> c !== it } }.take(10).last()
        val what = (root.javaClass.name.substringAfterLast('.') + (root.message?.let { ": $it" } ?: "")).take(240)
        return "$what (thread $thread)"
    }
}

/**
 * Pure: whether a safe start carries on at this start. It ends by itself: a new version of Driftwood, the next boot of
 * the car's screen, or [EXPIRE_MS] of running without a crash (SafeStart.load's timer) each give a normal start.
 */
object SafeStartRules {
    /** How long a safe-started Driftwood runs without crashing before everything comes back by itself. */
    const val EXPIRE_MS = 5 * 60_000L

    fun active(flag: Boolean, flagVersion: Long, currentVersion: Long, flagBoot: String? = null, currentBoot: String? = null): Boolean =
        flag && flagVersion == currentVersion && flagBoot == currentBoot
}

/**
 * Safe start: after [CrashWindow.LIMIT] crashes within a minute, the next start leaves out the overlay windows (the
 * Drive overlay over the driving lock, the quick settings strip and sheet, the voice panel) and the Road view's poller;
 * the home screen says so, with a button that brings them back, and a toast says so at the start (the home screen may
 * be under the driving lock). The climate display strip and the car buttons poller keep running: they are the car's
 * only climate strip and button handling (Fisker's are disabled), and are plain Views and polling, not the overlays'
 * Compose windows. It ends by itself after [SafeStartRules.EXPIRE_MS] without a crash, at the next boot, or with a new
 * version.
 */
object SafeStart {
    private const val PREFS = "driftwood_crash"
    private const val TIMES = "times"
    private const val SAFE = "safe"
    private const val SAFE_VERSION = "safe_version"
    private const val LAST = "last"
    private const val BOOT = "boot"            // the boot the times were stored in
    private const val SAFE_BOOT = "safe_boot"  // the boot the flag was set in

    private val pausedState = MutableStateFlow(false)
    /** Whether this process started in safe mode (and the owner hasn't resumed yet). */
    val pausedFlow: StateFlow<Boolean> get() = pausedState
    val paused: Boolean get() = pausedState.value

    /** The last crash, for the notice ("" when unknown). */
    @Volatile var lastCrash: String = ""
        private set

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    internal fun bootId(c: Context): String = CrashWindow.bootId(
        runCatching { android.provider.Settings.Global.getInt(c.contentResolver, android.provider.Settings.Global.BOOT_COUNT) }.getOrDefault(-1),
        System.currentTimeMillis(), SystemClock.elapsedRealtime())

    private val main by lazy { Handler(android.os.Looper.getMainLooper()) }
    private var expiry: Runnable? = null

    @Suppress("DEPRECATION")
    internal fun versionCode(c: Context): Long = runCatching {
        val pi = c.packageManager.getPackageInfo(c.packageName, 0)
        if (android.os.Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
    }.getOrDefault(0L)

    /** Application start: reads the flag; in a safe start, says so and sets the timer that ends it. */
    fun load(c: Context) {
        runCatching {
            val p = prefs(c)
            lastCrash = p.getString(LAST, "") ?: ""
            val boot = bootId(c)
            val on = SafeStartRules.active(p.getBoolean(SAFE, false), p.getLong(SAFE_VERSION, -1L), versionCode(c),
                p.getString(SAFE_BOOT, null), boot)
            if (!on && p.getBoolean(SAFE, false)) p.edit().putBoolean(SAFE, false).remove(TIMES).commit()   // an update or a reboot
            pausedState.value = on
            if (on) {
                Log.w(CrashGuard.TAG, "safe start: overlays paused after repeated crashes ($lastCrash); " +
                    "back by themselves after ${SafeStartRules.EXPIRE_MS / 60_000} min without a crash")
                runCatching { org.oceanlive.nova.icc.DriveLog.add("Safe start after repeated crashes: overlays paused for " +
                    "${SafeStartRules.EXPIRE_MS / 60_000} min ($lastCrash)") }
                val app = c.applicationContext ?: c
                main.post {
                    runCatching { android.widget.Toast.makeText(app, "Driftwood restarted after repeated crashes - " +
                        "overlays paused for ${SafeStartRules.EXPIRE_MS / 60_000} min", android.widget.Toast.LENGTH_LONG).show() }
                }
                // still running (no crash: a crash ends the process) after the wait: everything back
                val r = Runnable { if (paused) { Log.i(CrashGuard.TAG, "safe start ended: no crash for a while"); resume(app) } }
                expiry = r
                main.postDelayed(r, SafeStartRules.EXPIRE_MS)
            }
        }
    }

    /** From the crash handler (any thread, the process about to end): records the crash, synchronously. Never throws. */
    internal fun recordCrash(c: Context, description: String) {
        try {
            val p = prefs(c)
            val now = SystemClock.elapsedRealtime()
            val boot = bootId(c)
            val times = CrashWindow.record(CrashWindow.decode(p.getString(TIMES, null)), now, sameBoot = p.getString(BOOT, null) == boot)
            val e = p.edit().putString(TIMES, CrashWindow.encode(times)).putString(BOOT, boot).putString(LAST, description.take(300))
            if (CrashWindow.loop(times, now)) e.putBoolean(SAFE, true).putLong(SAFE_VERSION, versionCode(c)).putString(SAFE_BOOT, boot)
            e.commit()
        } catch (_: Throwable) {
        }
    }

    /** The notice's Resume (or the timer): the flag off and the paused parts started now. */
    fun resume(c: Context) {
        runCatching { prefs(c).edit().putBoolean(SAFE, false).remove(TIMES).commit() }
        expiry?.let { r -> runCatching { main.removeCallbacks(r) } }
        expiry = null
        pausedState.value = false
        val app = c.applicationContext ?: c
        if (runCatching { Platform.isIcc(app) }.getOrDefault(false)) {
            runCatching { org.oceanlive.nova.icc.DriveLog.add("Safe start ended: overlays back") }
            // (both keep running in a safe start; started here too in case they had stopped: each starts once)
            runCatching { org.oceanlive.nova.icc.ClimateOverlay.start(app) }
            runCatching { org.oceanlive.nova.icc.CarButtonsRunner.start(app) }
            runCatching { org.oceanlive.nova.icc.BackButtonService.resumeAfterSafeStart() }
        }
    }

    /** Tests and previews. */
    internal fun setForTest(on: Boolean) { pausedState.value = on }
}

/**
 * The process-wide crash handler: logs the crash (tag DriftwoodCrash), records it for [SafeStart] and hands it on to
 * Android's own handler (which ends the process, as before). It never throws itself.
 */
object CrashGuard {
    const val TAG = "DriftwoodCrash"

    fun install(context: Context) {
        try {
            val app = context.applicationContext ?: context
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            if (previous is Guard) return
            Thread.setDefaultUncaughtExceptionHandler(Guard(app, previous))
        } catch (_: Throwable) {
        }
    }

    private class Guard(private val app: Context, private val previous: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        @Volatile private var handling = false

        override fun uncaughtException(t: Thread, e: Throwable) {
            if (!handling) {
                handling = true
                val line = try { CrashWindow.describe(t.name, e) } catch (_: Throwable) { "crash" }
                try { Log.e(TAG, "Driftwood crashed: $line", e) } catch (_: Throwable) {}
                SafeStart.recordCrash(app, line)
            }
            try {
                if (previous != null) { previous.uncaughtException(t, e); return }
            } catch (_: Throwable) {
            }
            // no handler before ours: end the process the way Android's would
            try { android.os.Process.killProcess(android.os.Process.myPid()) } catch (_: Throwable) {}
            kotlin.system.exitProcess(10)
        }
    }
}

/**
 * Pure: whether [e] is the activity launch race of Android 8.x (the head unit runs 8.1, API 27): an activity of ours was finished or removed by the system
 * between being scheduled and its launch on our side; ActivityThread.handleLaunchActivity then asks for it in
 * reportSizeConfigurations and gets "ActivityRecord not found" (fixed in Android 10). Nothing of ours is in that stack.
 */
object LaunchRace {
    fun isRace(e: Throwable): Boolean = generateSequence(e) { it.cause?.takeIf { c -> c !== it } }.take(10).any { t ->
        t is IllegalArgumentException && (
            t.message?.contains("reportSizeConfigurations") == true ||
                t.stackTrace.any { it.methodName == "reportSizeConfigurations" })
    }

    /** Whether the safety net is wanted on this Android (API 26 to 28, i.e. 8.0, 8.1 (the head unit, API 27) and 9: the race was fixed in 10). */
    fun wanted(sdk: Int, robolectric: Boolean): Boolean = sdk in 26..28 && !robolectric
}

/**
 * The safety net for [LaunchRace]: Android's main-thread handler (ActivityThread.mH) runs each activity launch; the one
 * that fails only because the system already dropped the activity is logged and skipped instead of ending Driftwood.
 * Everything else goes on exactly as before. Reflection on Android 8.0-9 (API 26-28) only; if anything is missing it does nothing.
 */
object LaunchRaceGuard {
    @Volatile private var installed = false

    fun install() {
        if (installed) return
        try {
            if (!LaunchRace.wanted(android.os.Build.VERSION.SDK_INT, android.os.Build.FINGERPRINT == "robolectric")) return
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getMethod("currentActivityThread").invoke(null) ?: return
            val hField = at.getDeclaredField("mH").apply { isAccessible = true }
            val h = hField.get(thread) as? Handler ?: return
            val cbField = Handler::class.java.getDeclaredField("mCallback").apply { isAccessible = true }
            val before = cbField.get(h) as? Handler.Callback
            if (before is Net) return
            cbField.set(h, Net(h, before))
            installed = true
        } catch (_: Throwable) {
        }
    }

    private class Net(private val h: Handler, private val before: Handler.Callback?) : Handler.Callback {
        override fun handleMessage(msg: Message): Boolean {
            if (before?.handleMessage(msg) == true) return true
            try {
                h.handleMessage(msg)
            } catch (e: RuntimeException) {
                if (!LaunchRace.isRace(e)) throw e
                try { Log.w(CrashGuard.TAG, "activity launch skipped: the system already removed it (Android 8.1 launch race)", e) } catch (_: Throwable) {}
            }
            return true
        }
    }
}
