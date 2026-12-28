package org.oceanlive.nova.car

import android.os.SystemClock
import org.json.JSONObject
import org.oceanlive.nova.icc.BackgroundCar
import java.util.concurrent.atomic.AtomicReference

/** Store differences in native counter units so a later calibration also applies to history. */
internal enum class EnergyUse(val title: String, suffix: String, val kwhPerUnit: Double = 1.0) {
    Driving("Driving", "VEHDRV"),
    Climate("Cabin climate", "ECC"),
    Conditioning("Battery conditioning", "BHM"),
    Accessories("Accessories", "ACSY");

    val property = "FISKER_BUS1_VCU_NOTCHRGMOD" + suffix + "CNSEEGY"
    fun recorded(trips: List<Trip>) = trips.mapNotNull { it.counterDeltas[name]?.times(kwhPerUnit) }
}

internal object EnergyCounterFeed {
    private val pending = AtomicReference<Pair<Long, Map<String, Double>>?>()
    fun start() {
        // One batch on the existing reader for the lifetime of TripLog. No screen dependency.
        BackgroundCar.also(EnergyUse.entries.map { it.property }, { state, _ ->
            if (state == BackgroundCar.Doing.DRIVING) BackgroundCar.BUSY_MS else null
        }) { raw -> pending.set(SystemClock.elapsedRealtime() to parse(raw)) }
    }

    fun parse(raw: Map<String, String>) = buildMap {
        for (use in EnergyUse.entries) {
            val v = raw[use.property]?.trim()?.toDoubleOrNull() ?: continue
            if (v.isFinite() && v >= 0) put(use.name, v)
        }
    }

    fun take(now: Long): Map<String, Double> {
        val (at, values) = pending.getAndSet(null) ?: return emptyMap()
        return if (now - at in 0..BackgroundCar.BUSY_MS) values else emptyMap()
    }
}

internal class EnergyCounters {
    private val last = mutableMapOf<String, Double>()
    private val totals = mutableMapOf<String, Double>()
    /** What a counter read before it fell, until it moves again and shows whether that was a reset or a bad reading. */
    private val fell = mutableMapOf<String, Double>()
    private val readAt = mutableMapOf<String, Long>()

    /** [mono]: the never-jumping clock, ms. */
    fun sample(values: Map<String, Double>, mono: Long) {
        for ((key, value) in values) {
            val elapsed = readAt.put(key, mono)?.let { (mono - it).coerceAtLeast(0) } ?: TripDetector.STALE_MS
            val prev = last.put(key, value) ?: continue
            if (value < prev) { fell.putIfAbsent(key, prev); continue }
            // Back at or above the old count at once: the low value was a bad reading, not a reset.
            val from = if (value == prev) prev else fell.remove(key)?.takeIf { value >= it } ?: prev
            val used = value - from
            // More than the pack can deliver in that time is a bad reading too. Only the baseline moves.
            if (used <= MAX_KW * elapsed / 3_600_000.0 + STEP_KWH) totals[key] = (totals[key] ?: 0.0) + used
        }
    }
    fun pause() { last.clear(); fell.clear(); readAt.clear() }
    fun snapshot() = totals.toMap()
    fun checkpoint() = JSONObject().put("last", JSONObject(last)).put("deltas", JSONObject(totals)).put("fell", JSONObject(fell))
    fun restore(saved: JSONObject?) {
        last.putAll(read(saved?.optJSONObject("last")))
        totals.putAll(read(saved?.optJSONObject("deltas")))
        fell.putAll(read(saved?.optJSONObject("fell")))
    }
    companion object {
        private const val MAX_KW = 500.0
        /** Room for the counter's own step size. */
        private const val STEP_KWH = 0.5
        fun read(obj: JSONObject?): Map<String, Double> = buildMap {
            if (obj != null) for (key in obj.keys()) {
                val v = obj.optDouble(key)
                if (v.isFinite() && v >= 0) put(key, v)
            }
        }
    }
}

/** Compare the same set of drives across all slices. The denominator is not gross pack draw. */
internal class EnergySplit(drives: List<Trip>) {
    private val matched = drives.filter { trip -> EnergyUse.entries.all { it.name in trip.counterDeltas } }
    val count = matched.size
    val amounts = EnergyUse.entries.map { it.recorded(matched).sum() }
    val total = amounts.sum()
    val shares = amounts.map { if (total > 0) it / total else null }
}
