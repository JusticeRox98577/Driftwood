package org.oceanlive.nova.car

import java.time.Instant
import java.time.ZoneId

/** Ocean Live BatteryReport / car.Model, adapted to Driftwood's ChargeSession.
 * Never infer capacity from a charge whose energy was itself derived from SOC. */
internal data class CapacityEstimate(val usable: Double, val rated: Double, val samples: Int) {
    val percent get() = usable * 100 / rated
}

internal fun measuredCapacity(charge: ChargeSession): Double? {
    if (!charge.complete) return null
    val start = charge.socStart ?: return null
    val end = charge.socEnd ?: return null
    if (start !in 0.0..100.0 || end !in 0.0..100.0 || end - start < 20) return null
    return (charge.addedKwh / ((end - start) / 100)).takeIf { it in 40.0..140.0 }
}

internal fun capacityEstimate(charges: List<ChargeSession>, rated: Double): CapacityEstimate? {
    if (!rated.isFinite() || rated <= 0) return null
    val values = charges.mapNotNull(::measuredCapacity).sorted()
    // Match Ocean Live's upper median for even sample counts.
    return if (values.size < 2) null else CapacityEstimate(values[values.size / 2], rated, values.size)
}

/** [start]: what it is known by in the archive, as it was first seen: [end] less [ms] moves with every correction of the clock. */
internal data class ParkObservation(val end: Long, val ms: Long, val kwh: Double, val start: Long = end - ms) {
    val watts get() = kwh * 3_600_000_000.0 / ms
}

/** Latest uninterrupted observations, newest first. A saved partial interval becomes
 * historical on restart. Never connect measurements across sleep or a stale feed. */
internal class ParkLog {
    private var past = emptyList<ParkObservation>()
    private var current: ParkObservation? = null
    private var dirty = false
    private var savedMs = 0L

    fun update(end: Long, ms: Long, kwh: Double) {
        if (ms == 0L) {
            current?.let { past = (listOf(it) + past).take(30); dirty = true }
            current = null
            savedMs = 0L
        } else if (ms >= 60_000) current = ParkObservation(end, ms, kwh, current?.start ?: (end - ms))
    }

    fun observations() = listOfNotNull(current) + past

    fun checkpoint(): String? {
        val elapsed = current?.ms ?: 0L
        if (!dirty && (elapsed == 0L || savedMs > 0 && elapsed - savedMs < 300_000)) return null
        dirty = false
        savedMs = elapsed
        return observations().take(30).joinToString(";") { "${it.end},${it.ms},${it.kwh},${it.start}" }
    }

    fun restore(text: String?) {
        past = text.orEmpty().split(';').take(30).mapNotNull { row ->
            val fields = row.split(',')
            if (fields.size !in 3..4) return@mapNotNull null
            val end = fields[0].toLongOrNull() ?: return@mapNotNull null
            val ms = fields[1].toLongOrNull() ?: return@mapNotNull null
            val kwh = fields[2].toDoubleOrNull() ?: return@mapNotNull null
            if (ms >= 60_000 && end > 0 && kwh.isFinite() && kwh >= 0) ParkObservation(end, ms, kwh, fields.getOrNull(3)?.toLongOrNull() ?: (end - ms)) else null
        }
    }
}

// Count only local dates touched by an observation, including overnight intervals.
internal fun observedDays(parking: List<ParkObservation>, zone: ZoneId = ZoneId.systemDefault()): Int {
    val dates = mutableSetOf<Long>()
    for (sample in parking) {
        fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toEpochDay()
        val last = day(sample.end - 1)
        val first = day(sample.end - sample.ms)
        if (last - first in 0L..366L) dates.addAll(first..last)
    }
    return dates.size.coerceAtLeast(1)
}
