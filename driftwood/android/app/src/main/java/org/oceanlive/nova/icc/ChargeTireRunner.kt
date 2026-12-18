package org.oceanlive.nova.icc

import android.content.Context
import android.os.Looper
import android.util.Log
import org.oceanlive.nova.icc.ChargeTire.Outcome
import org.oceanlive.nova.icc.ChargeTire.Step
import org.oceanlive.nova.icc.ChargeTire.Target
import org.oceanlive.nova.link.Gear
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The charge rate / charge limit self-check and the tire reset pulse (icc/ChargeTire.kt), with the car behind plain
 * functions so the whole sequence is unit-tested (ChargeTireEngineTest). [read]: a status as a whole number (null: not
 * read); [write]: one head-unit command through VhalBridge.writeProp (true: the bridge said OK). One operation at a time;
 * refused on the main thread, outside Park and in Demo. Nothing is ever repeated by itself.
 */
class ChargeTireEngine(
    private val read: (String) -> Int?,
    private val write: (String, Int) -> Boolean,
    private val parked: () -> Boolean,
    private val demo: () -> Boolean,
    private val mainThread: () -> Boolean,
    private val now: () -> Long,
    private val sleep: (Long) -> Unit,
    private val log: (String) -> Unit,
    private val markConfirmed: (Target) -> Unit,
    /** Lets the bridge accept writing [Int] back to the set property in any gear while a change is being checked (null: clear). */
    private val armRestore: (String, Int?) -> Unit = { _, _ -> },
) {
    private val busy = AtomicBoolean(false)

    private fun gate(): String? = when {
        mainThread() -> "Not on the main thread"
        demo() -> "Not in Demo"
        !parked() -> "Only in Park"
        else -> null
    }

    /** One press of − ([dir] < 0) or + ([dir] > 0) for [t]: one step from what the car reports, checked and undone if not followed. */
    fun step(t: Target, dir: Int): Outcome {
        gate()?.let { log("${t.label} refused: $it"); return Outcome.Refused(it) }
        if (!busy.compareAndSet(false, true)) return Outcome.Refused("Busy, try again")
        try {
            val current = read(t.statusProp)
            val s = ChargeTire.plan(t, current, dir)
            if (s !is Step.Go) return Outcome.Refused(ChargeTire.stepText(t, s) ?: "not read")
            log("${t.label}: write ${t.setProp}=${s.to} (car reports ${s.from})")
            // From here a request may be live in the car even when the bridge says it failed (a reply timeout after the
            // line went out reads as a failure), so anything that doesn't end Confirmed writes the reported value back.
            armRestore(t.setProp, s.from)
            var confirmed = false
            var restoreDone = false
            try {
                if (!write(t.setProp, s.to)) {
                    log("${t.label}: write ${t.setProp}=${s.to} failed, writing back ${s.from}")
                    val restored = write(t.setProp, s.from)
                    restoreDone = true
                    log("${t.label}: write back ${t.setProp}=${s.from} -> ${if (restored) "OK" else "failed"}")
                    return Outcome.WriteFailed("the car's bridge refused ${t.shown(s.to)}")
                }
                val samples = ArrayList<Int?>()
                val until = now() + ChargeTire.WATCH_MS
                while (now() < until) {
                    sleep(ChargeTire.POLL_MS)
                    val v = read(t.statusProp)
                    samples += v
                    if (v == s.to) break
                }
                if (ChargeTire.followed(s.to, samples)) {
                    confirmed = true
                    log("${t.label}: status followed (${s.to})")
                    markConfirmed(t)
                    return Outcome.Confirmed(s.to)
                }
                log("${t.label}: status didn't follow (read $samples), writing back ${s.from}")
                val restored = write(t.setProp, s.from)
                restoreDone = true
                log("${t.label}: write back ${t.setProp}=${s.from} -> ${if (restored) "OK" else "failed"}")
                return Outcome.NotConfirmed(s.from, s.to, restored)
            } finally {
                if (!confirmed && !restoreDone) {
                    // an exception during the write or the watch: still put back what the car reported
                    val restored = runCatching { write(t.setProp, s.from) }.getOrDefault(false)
                    log("${t.label}: interrupted, write back ${t.setProp}=${s.from} -> ${if (restored) "OK" else "failed"}")
                }
                runCatching { armRestore(t.setProp, null) }
            }
        } finally {
            busy.set(false)
        }
    }

    sealed class TpmsOutcome {
        data class Refused(val why: String) : TpmsOutcome()
        data class WriteFailed(val why: String) : TpmsOutcome()
        /** Sent; [started]: the calibration status changed. [released]: the request went back to 0. */
        data class Sent(val started: Boolean, val released: Boolean) : TpmsOutcome()
    }

    /** The tire pressure reset, once (after the owner's confirmation): the pulse, then [ChargeTire.TPMS_WATCH_MS] of watching. */
    fun resetTpms(): TpmsOutcome {
        gate()?.let { log("tire reset refused: $it"); return TpmsOutcome.Refused(it) }
        if (!busy.compareAndSet(false, true)) return TpmsOutcome.Refused("Busy, try again")
        try {
            val statuses = listOf(ChargeTire.TPMS_CAL, ChargeTire.TPMS_CAL_PREV)
            val before = statuses.map(read)
            var released = false
            var attempted = false
            var releaseTried = false
            try {
                for (p in ChargeTire.pulsePlan()) {
                    log("tire reset: write ${VhalBridge.WriteRules.TPMS_RESET}=${p.value}")
                    if (p.value != 0) {
                        attempted = true
                        if (!write(VhalBridge.WriteRules.TPMS_RESET, p.value)) {
                            // the 1 may have reached the car anyway (a reply timeout reads as a failure): end the request
                            log("tire reset: write ${p.value} failed, sending the release anyway")
                            releaseTried = true
                            released = release()
                            return TpmsOutcome.WriteFailed("the car's bridge refused the reset")
                        }
                    } else {
                        releaseTried = true
                        released = release()
                    }
                    if (p.holdMs > 0) sleep(p.holdMs)
                }
            } finally {
                // an exception between the 1 and the 0 (the hold, a write): the request still goes back to 0
                if (attempted && !releaseTried) released = release()
            }
            val samples = ArrayList<List<Int?>>()
            val until = now() + ChargeTire.TPMS_WATCH_MS
            while (now() < until) {
                sleep(ChargeTire.POLL_MS)
                val s = statuses.map(read)
                samples += s
                if (ChargeTire.calibrationStarted(before, listOf(s))) break
            }
            val started = ChargeTire.calibrationStarted(before, samples)
            log("tire reset: calibration status before $before, after $samples -> ${if (started) "started" else "not confirmed"}")
            return TpmsOutcome.Sent(started, released)
        } finally {
            busy.set(false)
        }
    }

    /** Ends the momentary request: the 0, tried again a few times if the bridge refused it (never the 1). */
    private fun release(): Boolean {
        repeat(RELEASE_TRIES) { i ->
            if (runCatching { write(VhalBridge.WriteRules.TPMS_RESET, 0) }.getOrDefault(false)) return true
            log("tire reset: write 0 failed (try ${i + 1})")
            if (i < RELEASE_TRIES - 1 && runCatching { sleep(ChargeTire.POLL_MS) }.isFailure) {
                Thread.currentThread().interrupt()   // keep trying without waiting; the interrupt is kept for the caller
            }
        }
        return false
    }

    companion object {
        const val RELEASE_TRIES = 6
    }
}

/** The real car for [ChargeTireEngine]: VhalBridge (VhalProps entries only), the head unit's gear, a small pref file. */
object ChargeTireRunner {
    private const val TAG = "ChargeTire"
    private const val PREFS = "charge_tire"

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Whether this car's status has followed a change of [t] before (then the "not confirmed yet" note is left out). */
    fun confirmed(c: Context, t: Target): Boolean = runCatching { prefs(c).getBoolean(t.prefKey, false) }.getOrDefault(false)

    /**
     * One status as a whole number, or null. Only [VhalProps] entries are asked for: the forbidden-classified statuses
     * (ChargeTire's note) aren't, so nothing is sent for them. Off the main thread (VhalBridge refuses it there).
     */
    fun readStatus(name: String): Int? {
        val p = VhalProps.byName[name] ?: return null
        return ChargeTire.parseStatus(VhalBridge.read(p))
    }

    /** Whether the head unit reads Park now (its own gear, speed 0, never Demo; unknown is not Park). */
    fun parked(): Boolean = runCatching { VhalBridge.gear() == Gear.P }.getOrDefault(false)

    fun demo(): Boolean = runCatching { org.oceanlive.nova.Demo.on.value }.getOrDefault(false)

    @Volatile private var engine: ChargeTireEngine? = null

    fun engine(c: Context): ChargeTireEngine = engine ?: synchronized(this) {
        engine ?: ChargeTireEngine(
            read = ::readStatus,
            write = { name, v -> VhalProps.byName[name]?.let { VhalBridge.writeProp(it, v.toString()).isOk } ?: false },
            parked = ::parked,
            demo = ::demo,
            mainThread = { runCatching { Looper.getMainLooper()?.thread === Thread.currentThread() }.getOrDefault(false) },
            now = { android.os.SystemClock.elapsedRealtime() },
            sleep = { Thread.sleep(it) },
            log = { m -> runCatching { Log.i(TAG, m) } },
            markConfirmed = { t -> runCatching { prefs(c).edit().putBoolean(t.prefKey, true).apply() } },
            armRestore = { name, v -> VhalBridge.armRestore(name, v?.toString()) },
        ).also { engine = it }
    }

    /** What the Charging and Tires sections show, read once (off the main thread). */
    data class Snapshot(val rate: Int?, val limit: Int?, val powerLimit: Int?, val lamps: List<Int?>,
                        val cal: Int?, val calPrev: Int?, val parked: Boolean, val demo: Boolean)

    fun snapshot(): Snapshot = Snapshot(
        rate = readStatus(ChargeTire.RATE_STATUS),
        limit = readStatus(ChargeTire.LIMIT_STATUS),
        powerLimit = readStatus(ChargeTire.POWER_LIMIT),
        lamps = ChargeTire.TPMS_LAMPS.map { readStatus(it.second) },
        cal = readStatus(ChargeTire.TPMS_CAL),
        calPrev = readStatus(ChargeTire.TPMS_CAL_PREV),
        parked = parked(),
        demo = demo(),
    )
}
