package org.oceanlive.nova.car

import java.time.LocalDate

/** Justice: populate from validated PVIU readings once the bridge defines status, scale and reset
 * semantics. Power is in watts, counters and local-day buckets in kWh. Publish immutable snapshots.
 * A missing day means unknown. Never distribute a counter delta across a sleep gap. */
internal object SolarBridge {
    @Volatile var latest = SolarReport()
}

internal data class SolarReport(
    val watts: Double? = null,
    val sampledAtElapsedMs: Long? = null,
    val yearKwh: Double? = null,
    val lifetimeKwh: Double? = null,
    val days: Map<LocalDate, Double> = emptyMap(),
    val through: LocalDate? = null
) {
    fun validated(now: Long, today: LocalDate): SolarReport {
        fun Double?.usable() = this?.takeIf { it.isFinite() && it >= 0 }
        val fresh = sampledAtElapsedMs?.let { now - it in 0L..30000L } == true
        return copy(watts = watts.usable().takeIf { fresh },
            yearKwh = yearKwh.usable().takeIf { through?.year == today.year && through <= today },
            lifetimeKwh = lifetimeKwh.usable(),
            days = days.filter { (date, value) -> date <= today && value.usable() != null }.toSortedMap())
    }

    val empty get() = watts == null && yearKwh == null && lifetimeKwh == null && days.isEmpty()
}

internal data class SolarPeriod(val daily: Map<LocalDate, Double>, val kwh: Double,
    val equivalentKm: Double?, val cost: Double?, val contribution: Double?)

internal fun solarPeriod(days: Map<LocalDate, Double>, today: LocalDate, count: Int?,
    trips: List<Trip>, price: Double?, zone: java.time.ZoneId): SolarPeriod? {
    val start = count?.let { today.minusDays(it.toLong() - 1) }
    val daily = days.filterKeys { it <= today && (start == null || it >= start) }.toSortedMap()
    if (daily.isEmpty()) return null
    val energy = daily.values.sum()
    val matching = trips.filter { java.time.Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate() in daily }
    val measured = matching.isNotEmpty() && matching.all { it.hasPower && it.netKwh.isFinite() }
    val drive = matching.sumOf { it.netKwh }.takeIf { measured && it > 0 }
    val km = matching.sumOf { it.distanceKm }.takeIf { it.isFinite() && it > 0 }
    return SolarPeriod(daily, energy,
        if (drive != null && km != null) energy * km / drive else null,
        price?.takeIf { it.isFinite() && it >= 0 }?.let { energy * it },
        drive?.let { energy * 100 / it })
}
