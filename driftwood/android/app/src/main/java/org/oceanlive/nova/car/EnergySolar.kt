package org.oceanlive.nova.car

import java.time.LocalDate
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.VhalProps

/** The ICC lifetime counter is Wh. Owner confirmed the live
 * ACTPOWER value is watts on this Ocean. */
internal object SolarBridge {
    val names = listOf("FISKER_BUS1_BMS_PVIU_ACTPOWER", "FISKER_BUS1_BMS_PVIU_ENERGYOVERALL")
    private val fields = names.map { VhalProps.byName.getValue(it) }

    fun read(now: Long, batch: (List<VhalProps.Prop>) -> List<VhalBridge.Result> = { VhalBridge.readBatch(it) }): SolarReport {
        val values = batch(fields)
        fun value(index: Int) = (values.getOrNull(index) as? VhalBridge.Result.Ok)?.value?.trim()?.toIntOrNull()
        return parse(now, value(0), value(1))
    }

    fun parse(now: Long, powerRaw: Int?, lifetimeRaw: Int?): SolarReport {
        // The roof data uses 10 and 24 bits respectively. Ignore all-ones and missing replies.
        val power = powerRaw?.takeIf { it in 0..1022 }
        val lifetime = lifetimeRaw?.takeIf { it in 0..0xfffffe }
        // An unsupported roof can return all zeros. Never infer that a roof is present from zeros.
        if ((power ?: 0) == 0 && (lifetime ?: 0) == 0) return SolarReport()
        return SolarReport(watts = power?.toDouble(), lifetimeKwh = lifetime?.div(1000.0),
            sampledAtElapsedMs = now, active = power?.let { it > 0 })
    }
}

internal data class SolarReport(
    val watts: Double? = null,
    val sampledAtElapsedMs: Long? = null,
    val yearKwh: Double? = null,
    val lifetimeKwh: Double? = null,
    val days: Map<LocalDate, Double> = emptyMap(),
    val through: LocalDate? = null,
    val active: Boolean? = null,
    val hours: Map<Int, Double> = emptyMap(),
    val typical: Map<Int, Double> = emptyMap(),
    val peak: Pair<Int, Double>? = null,
    val recordW: Double? = null
) {
    fun validated(now: Long, today: LocalDate): SolarReport {
        fun Double?.usable() = this?.takeIf { it.isFinite() && it >= 0 }
        val fresh = sampledAtElapsedMs?.let { now - it in 0L..30000L } == true
        return copy(active = active.takeIf { fresh }, watts = watts.usable().takeIf { fresh },
            yearKwh = yearKwh.usable().takeIf { through?.year == today.year && through <= today },
            lifetimeKwh = lifetimeKwh.usable(),
            days = days.filter { (date, value) -> date <= today && value.usable() != null }.toSortedMap())
    }

    val empty get() = active == null && watts == null && yearKwh == null && lifetimeKwh == null && days.isEmpty()
}

internal data class SolarPeriod(val daily: Map<LocalDate, Double>, val kwh: Double,
    val equivalentKm: Double?, val cost: Double?, val contribution: Double?, val drivingKwh: Double? = null)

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
        drive?.let { energy * 100 / it }, drive)
}
