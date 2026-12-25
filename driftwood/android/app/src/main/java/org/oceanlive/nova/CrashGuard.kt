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
 * Compose windows. A Stock look gives way to the Driftwood look for good ([StockTrial]). It ends by itself after
 * [SafeStartRules.EXPIRE_MS] without a crash, at the next boot, or with a new version.
 */
object SafeStart {
    internal const val PREFS = "driftwood_crash"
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
 * The way back from the Stock look: Driftwood is the home screen, so a look that can't start would take the theme picker,
 * the climate strip and the car's buttons with it. Once per process, before Stock is drawn, Themes.load asks [giveUp]: in a
 * safe start, or after [MOST] starts in a row that didn't last a minute (a crash too slow or too deep for the crash
 * window, a hang, a black screen that was ended), it goes back to the Driftwood look and saves that. The home screen says
 * so ([gaveUp], ui/SafeStartNotice.kt) until the owner has seen it or picked a look.
 */
object StockTrial {
    /** So many starts in a row may end early; the next one gives up. */
    const val MOST = 3
    /** A start that runs this long, its main thread answering, counts as a good one. */
    const val GOOD_MS = 60_000L
    private const val STARTS = "stock_starts"
    private const val GAVE_UP = "stock_gave_up"

    private val gaveUpState = MutableStateFlow(false)
    /** Whether Driftwood went back from Stock by itself, and the owner hasn't been told yet. */
    val gaveUp: StateFlow<Boolean> get() = gaveUpState

    @Volatile private var asked = false
    private fun prefs(c: Context) = c.getSharedPreferences(SafeStart.PREFS, Context.MODE_PRIVATE)

    /** Runs a job later on the main thread (replaceable in tests). */
    internal var later: (Long, () -> Unit) -> Unit = LATER

    /** Application start, after [SafeStart.load]: whether there is still something to say. */
    fun load(c: Context) { gaveUpState.value = runCatching { prefs(c).getBoolean(GAVE_UP, false) }.getOrDefault(false) }

    /** Whether Stock, the saved look, isn't to be drawn any more: the caller saves the Driftwood look then. Answers once per process. */
    fun giveUp(c: Context): Boolean {
        if (asked) return false
        asked = true
        return runCatching {
            val p = prefs(c)
            val n = p.getInt(STARTS, 0) + 1
            if (SafeStart.paused || n > MOST) {
                Log.w(CrashGuard.TAG, "the Stock look is given up: " + if (SafeStart.paused) "safe start" else "$MOST starts didn't last a minute")
                p.edit().remove(STARTS).putBoolean(GAVE_UP, true).commit()
                gaveUpState.value = true
                true
            } else {
                // written before anything is drawn: a start that ends early leaves its mark
                p.edit().putInt(STARTS, n).commit()
                later(GOOD_MS) { runCatching { p.edit().remove(STARTS).apply() } }
                false
            }
        }.getOrDefault(false)
    }

    /** The owner picked a look ([stock]: this one, so it gets a new chance, also in a safe start) or read the notice. */
    fun seen(c: Context, stock: Boolean = false) {
        if (stock) asked = true
        gaveUpState.value = false
        runCatching { prefs(c).edit().remove(GAVE_UP).also { if (stock) it.remove(STARTS) }.apply() }
    }

    private val LATER: (Long, () -> Unit) -> Unit get() = { ms, job -> Handler(android.os.Looper.getMainLooper()).postDelayed(job, ms) }

    /** Tests: a new process. */
    internal fun resetForTest() { asked = false; gaveUpState.value = false; later = LATER }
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

        override fun uncaughtException(t: Thread, crash: Throwable) {
            // the Android 8.1 activity launch race escaped LaunchRaceGuard (its hook missing or reset): the failed
            // launch is already consumed, so the main thread's loop carries on instead of ending Driftwood
            val e = LaunchRaceGuard.resumeMainLoop(t, crash) ?: return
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
    /** The most launch races the main loop is resumed after in one process (CrashGuard's fallback); more ends it as before. */
    const val MAX_RESUMES = 5

    fun isRace(e: Throwable): Boolean = generateSequence(e) { it.cause?.takeIf { c -> c !== it } }.take(10).any { t ->
        t is IllegalArgumentException && (
            t.message?.contains("reportSizeConfigurations") == true ||
                t.stackTrace.any { it.methodName == "reportSizeConfigurations" })
    }

    /** Whether the safety net is wanted on this Android (API 26 to 28, i.e. 8.0, 8.1 (the head unit, API 27) and 9: the race was fixed in 10). */
    fun wanted(sdk: Int, robolectric: Boolean): Boolean = sdk in 26..28 && !robolectric

    /**
     * Pure: one message of the main thread's handler, as the safety net runs it: [before] (the callback that was there,
     * if any) first; then [handle] (the handler's own handleMessage) inside the try. A launch race is given to [skipped]
     * and swallowed; anything else is thrown on unchanged. Always true (handled): the handler's own handleMessage must
     * never run a second time, outside the try.
     */
    fun <M> dispatch(msg: M, before: ((M) -> Boolean)?, handle: (M) -> Unit, skipped: (Throwable) -> Unit): Boolean {
        if (before?.invoke(msg) == true) return true
        try {
            handle(msg)
        } catch (e: RuntimeException) {
            if (!isRace(e)) throw e
            try { skipped(e) } catch (_: Throwable) {}
        }
        return true
    }

    /** Pure: whether the crash handler resumes the main loop after [e] on the main thread ([mainThread]), [resumed] times so far. */
    fun mayResume(mainThread: Boolean, e: Throwable, resumed: Int, sdk: Int): Boolean =
        mainThread && sdk in 26..28 && resumed < MAX_RESUMES && isRace(e)
}

/**
 * The safety net for [LaunchRace]: Android's main-thread handler (ActivityThread.mH) runs each activity launch; the one
 * that fails only because the system already dropped the activity is logged and skipped instead of ending Driftwood.
 * Everything else goes on exactly as before. Reflection on Android 8.0-9 (API 26-28) only; if anything is missing it does nothing.
 */
object LaunchRaceGuard {
    @Volatile private var installed = false
    /** What the last install said (Settings' Performance panel, the Drive log): "on", "off on API n", or why it failed. */
    @Volatile var status: String = "not installed yet"
        private set
    /** Launch races caught (by the hook, or by the crash handler's fallback) in this process. */
    @Volatile var caught = 0
        private set
    @Volatile private var resumed = 0

    private fun mainHandler(): Handler? {
        val at = Class.forName("android.app.ActivityThread")
        val thread = at.getMethod("currentActivityThread").invoke(null) ?: return null.also { status = "no ActivityThread yet" }
        val hField = at.getDeclaredField("mH").apply { isAccessible = true }
        return hField.get(thread) as? Handler ?: null.also { status = "ActivityThread.mH isn't a Handler" }
    }

    private val callbackField by lazy { Handler::class.java.getDeclaredField("mCallback").apply { isAccessible = true } }

    /**
     * Puts the safety net in place. Called as early as the process allows (DriftwoodApp.attachBaseContext, before the
     * first activity launch message), then again from MainActivity.onCreate and the buttons service ([ensure]).
     * Every outcome is logged (tag DriftwoodCrash), never thrown.
     */
    fun install() {
        try {
            if (!LaunchRace.wanted(android.os.Build.VERSION.SDK_INT, android.os.Build.FINGERPRINT == "robolectric")) {
                status = "off on API ${android.os.Build.VERSION.SDK_INT}"; return
            }
            val h = mainHandler() ?: run { Log.w(CrashGuard.TAG, "launch race net not installed: $status"); return }
            val before = callbackField.get(h) as? Handler.Callback
            if (before is Net) { installed = true; status = "on"; return }
            callbackField.set(h, Net(h, before))
            if (callbackField.get(h) !is Net) { status = "the handler's callback can't be replaced"; Log.w(CrashGuard.TAG, "launch race net: $status"); return }
            installed = true
            status = "on" + (before?.let { " (after ${it.javaClass.name})" } ?: "")
            Log.i(CrashGuard.TAG, "launch race net installed on API ${android.os.Build.VERSION.SDK_INT}: $status")
        } catch (e: Throwable) {
            status = "failed: ${e.javaClass.simpleName}: ${e.message}"
            try { Log.w(CrashGuard.TAG, "launch race net not installed", e) } catch (_: Throwable) {}
        }
    }

    /** Whether the net is still in place; puts it back if something replaced the handler's callback. Main thread or any. */
    fun ensure() {
        if (!LaunchRace.wanted(android.os.Build.VERSION.SDK_INT, android.os.Build.FINGERPRINT == "robolectric")) return
        val ok = try { mainHandler()?.let { callbackField.get(it) is Net } == true } catch (_: Throwable) { false }
        if (ok) return
        if (installed) try { Log.w(CrashGuard.TAG, "launch race net was gone: installing it again") } catch (_: Throwable) {}
        installed = false
        install()
    }

    /**
     * The crash handler's fallback (CrashGuard.Guard): a launch race that reached the main thread's top anyway. The launch
     * message is already consumed, so the loop is started again (and again for each later race, up to
     * [LaunchRace.MAX_RESUMES]). Returns what the ordinary crash path reports: [e] when this isn't the case, or what
     * ended a resumed loop; null (the loop carries on) never returns in practice.
     */
    fun resumeMainLoop(t: Thread, e: Throwable): Throwable? {
        val main = try { android.os.Looper.getMainLooper()?.thread } catch (_: Throwable) { null } ?: return e
        if (!LaunchRace.mayResume(t === main, e, resumed, android.os.Build.VERSION.SDK_INT)) return e
        var err: Throwable = e
        while (LaunchRace.mayResume(true, err, resumed, android.os.Build.VERSION.SDK_INT)) {
            resumed++; caught++
            try { Log.w(CrashGuard.TAG, "activity launch race reached the main loop ($status): carrying on", err) } catch (_: Throwable) {}
            try {
                android.os.Looper.loop()
                return null                          // the main loop never quits
            } catch (next: Throwable) {
                err = next
            }
        }
        // something else (or too many): the ordinary crash path, with what ended the resumed loop
        return err
    }

    private class Net(private val h: Handler, private val before: Handler.Callback?) : Handler.Callback {
        override fun handleMessage(msg: Message): Boolean =
            LaunchRace.dispatch(msg, before?.let { b -> { m: Message -> b.handleMessage(m) } }, { h.handleMessage(it) }) { e ->
                caught++
                Log.w(CrashGuard.TAG, "activity launch skipped: the system already removed it (Android 8.1 launch race)", e)
            }
    }
}
