package org.oceanlive.nova.icc

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * "Keys over other apps" (Settings, Car buttons): the car's key lines read live from its log and handed to
 * CarButtonsRunner's key path, so the volume roller, the scroll wheel and the left pad work whichever app is in front
 * (icc/CarKeyLog.kt has the why and every rule). Started and stopped with CarButtonsRunner, so with Driftwood's service.
 *
 * Reads through a logcat process of its own (Driftwood has READ_LOGS: Grants), else, or where that won't run, through one
 * command over the car's ADB on a connection of its own (LocalAdb.follow), so neither the gear's reader nor any other ADB
 * user ever waits for it.
 * logcat itself drops everything but the car's key tag: only key lines ever reach Driftwood. It runs while the car is on and
 * the keys are Driftwood's to act on ([CarKeyLog.waits]); a reading that ends is started again after a growing pause.
 */
object CarKeyLogReader {
    const val PREF = "keysOverApps"
    /** The car's software (Build.FINGERPRINT) that was seen to write the key lines, and who wrote them. */
    private const val PROVEN = "carKeyLogSeen"
    /** How often it looks whether it still should read, and, while it shouldn't, whether it should again. */
    private const val LOOK_MS = 2_000L
    private const val LAUNCHER_LOOK_MS = 250L
    /** The screens are dark: how often it looks whether somebody is back, so that the first press after it isn't lost. */
    private const val ASLEEP_LOOK_MS = 700L
    /** The key path's name for these presses (adb logcat -s CarKeys). */
    const val WHERE = "the car's log"

    @Volatile private var thread: Thread? = null
    @Volatile private var generation = 0
    @Volatile private var process: Process? = null
    @Volatile private var coastInstalled = false

    private val stateNow = MutableStateFlow(CarKeyLog.State.LOOKING)
    val state: StateFlow<CarKeyLog.State> get() = stateNow

    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)
    fun enabled(c: Context): Boolean = prefs(c).getBoolean(PREF, true)
    fun setEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean(PREF, on).apply()
        if (!on) end(process) else thread?.interrupt()          // a pause before the next try ends now
    }

    @Synchronized fun start(context: Context) {
        if (thread?.isAlive == true) return
        val c = context.applicationContext
        val gen = ++generation
        val t = Thread({ loop(c, gen) }, "car-key-log").apply { isDaemon = true }
        thread = t                                              // before it runs: [note] asks who it is
        t.start()
    }

    @Synchronized fun stop() {
        generation++
        end(process)
        thread?.interrupt(); thread = null
        note(CarKeyLog.State.LOOKING)
    }

    private fun end(p: Process?) { runCatching { p?.destroy() } }

    private fun note(s: CarKeyLog.State) {
        // a reading that was stopped ends a moment later: it has nothing to say any more
        if (s == stateNow.value || (s != CarKeyLog.State.LOOKING && Thread.currentThread() !== thread)) return
        stateNow.value = s
        CarButtonsRunner.keyLog("keys from the car's log: ${s.name}")
        // for the owner's report, once per change; not the ones that only say the car is resting or a pause is running
        if (s == logged || !(s.works || s == CarKeyLog.State.NO_WRITER || s == CarKeyLog.State.NO_ACCESS || s == CarKeyLog.State.RESTART)) return
        logged = s
        runCatching { DriveLog.add("keys over other apps: ${s.line}") }
    }
    @Volatile private var logged: CarKeyLog.State? = null

    private fun waits(c: Context) = CarKeyLog.waits(enabled(c), CarButtonsRunner.enabled(c), ClimateOverlay.launcher.value, CarButtonsRunner.carOn(c))

    private fun loop(c: Context, gen: Int) {
        val intake = CarKeyLog.Intake({ HeadUnit.makersUid(c, it) }, System::currentTimeMillis)
        var fails = 0
        var ownBad = 0                                          // Driftwood's own logcat ended at once, in a row
        while (gen == generation) {
            try {
                val why = waits(c)
                if (why != null) {
                    note(why); fails = 0
                    Thread.sleep(when (why) { CarKeyLog.State.LOOKING -> LAUNCHER_LOOK_MS; CarKeyLog.State.ASLEEP -> ASLEEP_LOOK_MS; else -> LOOK_MS }); continue
                }
                val from = SystemClock.elapsedRealtime()
                coastInstalled = CoastPlaySwap.present(c.packageManager) != null
                intake.fresh()
                val keep = { gen == generation && waits(c) == null }
                val may = CarKeyLog.mayRead(runCatching { java.io.File("/proc/self/status").readText() }.getOrDefault(""))
                val own = may && CarKeyLog.ownFirst(ownBad)
                val ran = try { if (own) readOwn(c, intake, keep) else readOverAdb(c, intake, keep) }
                    catch (e: InterruptedException) { throw e }
                    // no logcat, an ADB that wants a key, no memory for a thread: nothing here may end Driftwood
                    catch (e: Throwable) { CarButtonsRunner.keyLog("keys from the car's log: $e"); false }
                if (!keep()) continue
                val lasted = SystemClock.elapsedRealtime() - from
                ownBad = if (own) { if (lasted < CarKeyLog.SHORT_RUN_MS) ownBad + 1 else 0 } else if (ran) ownBad else 0
                note(if (ran || may) CarKeyLog.State.AGAIN else CarKeyLog.missing(
                    c.checkSelfPermission(android.Manifest.permission.READ_LOGS) == android.content.pm.PackageManager.PERMISSION_GRANTED))
                fails = if (lasted >= CarKeyLog.GOOD_RUN_MS) 1 else fails + 1
                Thread.sleep(CarKeyLog.retryMs(fails))
            } catch (_: InterruptedException) {                 // stopped (the loop's own check), or asked to look again now
            } catch (e: Throwable) {
                CarButtonsRunner.keyLog("keys from the car's log: $e")
                try { Thread.sleep(CarKeyLog.retryMs(++fails)) } catch (_: InterruptedException) { }
            }
        }
    }

    /** Driftwood's own logcat, until it ends or [keep] says no. Returns whether it started. */
    private fun readOwn(c: Context, intake: CarKeyLog.Intake, keep: () -> Boolean): Boolean {
        val p = ProcessBuilder(CarKeyLog.LOGCAT).redirectErrorStream(true).start()
        var watch: Thread? = null
        try {
            process = p
            // logcat says nothing for as long as no key is pressed: someone else looks whether it should still run
            watch = kotlin.concurrent.thread(name = "car-key-log-watch", isDaemon = true) {
                try { while (keep()) Thread.sleep(LOOK_MS) } catch (_: InterruptedException) { }
                end(p)
            }
            reading(c, intake)
            LogText.pieces(p.inputStream) { t -> take(c, intake) { intake.text(t) } }
        } catch (_: java.io.IOException) {                       // destroyed
        } finally { end(p); watch?.interrupt(); if (process === p) process = null }
        return true
    }

    /** The same through the car's ADB. Returns whether adbd started it. */
    private fun readOverAdb(c: Context, intake: CarKeyLog.Intake, keep: () -> Boolean): Boolean =
        LocalAdb.follow(CarKeyLog.SHELL, keep, onStart = { reading(c, intake) }) { t -> take(c, intake) { intake.text(t) } }

    /** What the reading just showed: the events go to the key path, on its own thread. */
    private inline fun take(c: Context, intake: CarKeyLog.Intake, events: () -> List<CarKeyLog.Event>) {
        val proven = stateNow.value.works                        // before this press: only then /claimed listed it
        val got = events()
        val now = SystemClock.elapsedRealtime()
        for (e in got) CarButtonsRunner.postLogKey(c, e, now - e.ageMs, proven)
        if (!stateNow.value.works) reading(c, intake)
    }

    private fun reading(c: Context, intake: CarKeyLog.Intake) {
        val car = android.os.Build.FINGERPRINT.orEmpty()
        if (intake.seen && prefs(c).getString(PROVEN, null) != car) prefs(c).edit().putString(PROVEN, car).apply()
        note(when {
            intake.seen -> CarKeyLog.State.WORKS
            intake.unsigned -> CarKeyLog.State.NO_WRITER
            prefs(c).getString(PROVEN, null) == car -> CarKeyLog.State.WORKS
            else -> CarKeyLog.State.LISTENING
        })
    }

    // ---- whose a press is ----

    private fun coast() = CarKeyLog.coastOnScreen(BackButtonService.frontApp.value, BackButtonService.coastUp.value, coastInstalled)

    /** CoastPlay has the screen, and the tracks are its own to do there ([CarKeyLog.coastsTracks]). */
    private fun coastsTracks() = CarKeyLog.coastsTracks(coast(), org.oceanlive.nova.media.Media.besidesCoast.value, org.oceanlive.nova.media.Media.last.value)

    private fun scope(c: Context, reading: Boolean) = CarKeyLog.scope(reading, ClimateOverlay.launcher.value, BackButtonService.frontApp.value, coastsTracks(),
        ProjectionKeys.enabled(c), CarKeyLog.coastKeepsTracks(org.oceanlive.nova.media.Media.last.value))

    /** For SettingsProvider's /claimed: only once this car was seen to write the lines, or nobody would act on a press listed. */
    fun claims(c: Context): CarKeyLog.Scope = scope(c, state.value.works)

    /** The keys the last answer from /claimed listed (SettingsProvider): what CoastPlay leaves alone until it reads again. */
    @Volatile var listed: Set<Int> = emptySet()

    /**
     * Whether Driftwood acts on this press from the log. [proven]: /claimed has listed it; before that CoastPlay, on
     * screen, may act on it itself. As CoastPlay comes on screen its track keys are Driftwood's until it has read /claimed
     * again ([listed]); as another player is heard over its screen they stay CoastPlay's until then.
     */
    fun takes(c: Context, code: Int, action: CarButtons.Action?, proven: Boolean): Boolean {
        if (!enabled(c) || (!proven && coast())) return false
        val scope = scope(c, reading = true)
        if (coast() && CarKeyLog.notYetListed(scope, action, code in listed)) return false
        if (CarKeyLog.takes(scope, code, action)) return true
        return scope == CarKeyLog.Scope.NOT_TRACKS && CarKeyLog.takes(CarKeyLog.Scope.ALL, code, action) &&
            CarKeyLog.stillListed(code in listed, SystemClock.elapsedRealtime() - maxOf(BackButtonService.frontAtMs, org.oceanlive.nova.media.Media.besidesAtMs))
    }

    /** For Settings: whether next, previous and play over other apps are Driftwood's to do (CarKeyLog.line). */
    fun tracksKnown(): Boolean = BackButtonService.frontApp.value != null || BackButtonService.coastUp.value || !coastInstalled
}
