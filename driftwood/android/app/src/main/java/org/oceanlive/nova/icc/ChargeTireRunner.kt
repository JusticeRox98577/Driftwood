package org.oceanlive.nova.icc

import android.content.Context
import android.os.Looper
import android.util.Log
import org.oceanlive.nova.icc.ChargeTire.Outcome
import org.oceanlive.nova.icc.ChargeTire.Rate
import org.oceanlive.nova.icc.ChargeTire.RateOutcome
import org.oceanlive.nova.icc.ChargeTire.Step
import org.oceanlive.nova.icc.ChargeTire.Target
import org.oceanlive.nova.link.Gear
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The charge rate choice, the charge limit self-check and the tire reset pulse (icc/ChargeTire.kt), with the car behind
 * plain functions so the whole sequence is unit-tested (ChargeTireEngineTest). [read]: a status as a whole number (null:
 * not read); [readPower]: the charging power, kW, signed (+ = into the battery; null: not read); [write]: one head-unit
 * command through VhalBridge.writeProp (true: the bridge said OK). One operation at a time;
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
    /** The charging power, kW, signed (ChargeStartStop.POWER); null: not read. */
    private val readPower: () -> Double? = { null },
    /** Legacy preference, separate from the live status. */
    private val markRate: (Rate) -> Unit = {},
) {
    private val busy = AtomicBoolean(false)

    private fun gate(): String? = when {
        mainThread() -> "Not on the main thread"
        demo() -> "Not in Demo"
        !parked() -> "Only in Park"
        else -> null
    }

    /**
     * Send one code, then check the limit in amps. A power change alone cannot confirm a setting.
     */
    fun setRate(r: Rate): RateOutcome {
        gate()?.let { log("Charge rate refused: $it"); return RateOutcome.Refused(it) }
        if (!busy.compareAndSet(false, true)) return RateOutcome.Refused("Busy, try again")
        try {
            val prop = VhalBridge.WriteRules.CHARGE_RATE_SET
            val before = runCatching { readPower() }.getOrNull()
            log("Charge rate: write $prop=${r.code} (${r.label}); charging power before: ${before?.let { "%.1f kW".format(java.util.Locale.US, it) } ?: "not read"}")
            if (!write(prop, r.code)) {
                log("Charge rate: write $prop=${r.code} failed")
                return RateOutcome.WriteFailed("the car's bridge refused ${r.label}")
            }
            markRate(r)
            val charging = before != null && before >= ChargeStartStop.CHARGING_KW
            var after: Double? = null
            val until = now() + ChargeTire.RATE_WATCH_MS
            while (now() < until) {
                sleep(ChargeTire.POLL_MS)
                if (read(ChargeTire.RATE_STATUS) == r.amps) {
                    log("AC limit confirmed at ${r.label}")
                    return RateOutcome.Set(r, before, after, verified = true)
                }
                if (charging && after == null) after = readPower()
            }
            ChargeTire.rateHint(r, before, after)?.let(log)
            return RateOutcome.Set(r, before, after)
        } finally {
            busy.set(false)
        }
    }

    /** One press of − ([dir] < 0) or + ([dir] > 0) for [t]: one step from what the car reports, checked and undone if not followed. */
    fun step(t: Target, dir: Int): Outcome = change(t) { current -> ChargeTire.plan(t, current, dir) }

    /** A burst of taps selects one absolute target. Re-read before writing, and never
     * overwrite a different setting applied elsewhere while the driver was tapping. */
    fun setLimit(expected: Int, wanted: Int): Outcome = change(Target.LIMIT, expected) { current ->
        when {
            current == null -> Step.NotRead
            !ChargeTire.allowed(Target.LIMIT, current) -> Step.Unsupported(current)
            else -> Step.Go(current, wanted)
        }
    }

    private fun change(t: Target, expected: Int? = null, plan: (Int?) -> Step): Outcome {
        gate()?.let { log("${t.label} refused: $it"); return Outcome.Refused(it) }
        if (!busy.compareAndSet(false, true)) return Outcome.Refused("Busy, try again")
        try {
            val current = read(t.statusProp)
            val s = plan(current)
            if (s !is Step.Go) return Outcome.Refused(ChargeTire.stepText(t, s) ?: "not read")
            if (!ChargeTire.allowed(t, s.to)) return Outcome.Refused("Invalid charge limit")
            if (s.from == s.to) return Outcome.Confirmed(s.to)
            if (expected != null && s.from != expected) return Outcome.Refused("Charge limit changed in the car. Check the new value.")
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

    /**
     * The rate last sent from Driftwood (the car's own status isn't read), or null. The old "confirmed" flag
     * ([ChargeTire.OLD_RATE_PREF]) is removed, and a saved value that isn't a code 1..3 is fixed or dropped
     * ([ChargeTire.migrateRatePref]).
     */
    fun savedRate(c: Context): Rate? = runCatching {
        val p = prefs(c)
        val raw = if (p.contains(ChargeTire.RATE_PREF)) p.getInt(ChargeTire.RATE_PREF, 0) else null
        val code = ChargeTire.migrateRatePref(raw)
        if (code != raw || p.contains(ChargeTire.OLD_RATE_PREF)) {
            val e = p.edit().remove(ChargeTire.OLD_RATE_PREF)
            if (code == null) e.remove(ChargeTire.RATE_PREF) else e.putInt(ChargeTire.RATE_PREF, code)
            e.apply()
        }
        Rate.ofCode(code)
    }.getOrNull()

    /** Whether this car's status has followed a change of [t] before (then the "not confirmed yet" note is left out). */
    fun confirmed(c: Context, t: Target): Boolean = runCatching { prefs(c).getBoolean(t.prefKey, false) }.getOrDefault(false)

    /**
     * One status as a whole number, or null. Only [VhalProps] entries are asked for. Off the main thread (VhalBridge refuses
     * it there).
     */
    fun readStatus(name: String): Int? {
        val p = VhalProps.byName[name] ?: return null
        val result = VhalBridge.read(p)
        if (name == ChargeTire.RATE_STATUS) return (result as? VhalBridge.Result.Ok)?.value?.trim()?.toIntOrNull()
        return ChargeTire.parseStatus(result)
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
            log = { m -> runCatching { Log.i(TAG, m) }; runCatching { DriveLog.add(if (m.startsWith("tire reset")) "Tires: $m" else "Charging: $m") } },
            markConfirmed = { t -> runCatching { prefs(c).edit().putBoolean(t.prefKey, true).apply() } },
            armRestore = { name, v -> VhalBridge.armRestore(name, v?.toString()) },
            readPower = { VhalProps.byName[ChargeStartStop.POWER]?.let { ChargeStartStop.parseNumber(VhalBridge.read(it)) } },
            markRate = { r -> runCatching { prefs(c).edit().putInt(ChargeTire.RATE_PREF, r.code).remove(ChargeTire.OLD_RATE_PREF).apply() } },
        ).also { engine = it }
    }

    /** What the Charging and Tires sections show, read once (off the main thread). */
    data class Snapshot(val limit: Int?, val powerLimit: Int?, val lamps: List<Int?>,
                        val cal: Int?, val calPrev: Int?, val parked: Boolean, val demo: Boolean,
                        val sampledAt: Long = 0L, val rate: Rate? = null)

    fun snapshot(): Snapshot = Snapshot(
        sampledAt = System.nanoTime(),
        rate = Rate.ofAmps(readStatus(ChargeTire.RATE_STATUS)),
        limit = readStatus(ChargeTire.LIMIT_STATUS),
        powerLimit = readStatus(ChargeTire.POWER_LIMIT),
        lamps = ChargeTire.TPMS_LAMPS.map { readStatus(it.second) },
        cal = readStatus(ChargeTire.TPMS_CAL),
        calPrev = readStatus(ChargeTire.TPMS_CAL_PREV),
        parked = parked(),
        demo = demo(),
    )
}
