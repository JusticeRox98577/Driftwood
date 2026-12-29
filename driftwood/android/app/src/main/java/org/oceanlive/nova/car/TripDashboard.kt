package org.oceanlive.nova.car

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import org.json.JSONArray
import org.json.JSONObject

internal data class TripMeter(val id: String, val name: String, val start: Long, val endDay: LocalDate? = null)
internal fun saveMeters(items: List<TripMeter>) = JSONArray().apply {
    items.forEach { m -> put(JSONObject().put("id", m.id).put("name", m.name)
        .put("start", m.start).putOpt("end", m.endDay?.toString())) }
}.toString()

internal fun readMeters(json: String?, a: Long, b: Long): List<TripMeter> = runCatching {
    val list = JSONArray(requireNotNull(json))
    List(list.length()) { index ->
        val o = list.getJSONObject(index)
        TripMeter(o.getString("id"), o.getString("name"), o.getLong("start"),
            if (o.has("end")) LocalDate.parse(o.getString("end")) else null)
    }
}.getOrElse { listOf(TripMeter("a", "Trip A", a), TripMeter("b", "Trip B", b)) }

internal fun Long.tripDay(zone: ZoneId) = Instant.ofEpochMilli(this).atZone(zone).toLocalDate()
/** Clock adjustments can make distinct drives overlap. Flag both and keep the measurements. */
internal fun overlappingDrives(trips: List<Trip>): Set<Trip> = buildSet {
    var latest: Trip? = null
    for (trip in trips.sortedBy { it.start }) {
        if (trip.end <= trip.start) continue
        val prior = latest
        if (prior != null && prior.end > trip.start) {
            add(prior)
            add(trip)
        }
        if (prior == null || trip.end > prior.end) latest = trip
    }
}

internal data class DriveStats(val drives: List<Trip>) {
    val km = drives.sumOf { it.distanceKm }
    val ms = drives.sumOf { it.durationMs }
    /** Drives with a power reading. Energy, and whatever is worked out from it, covers these and their distance only. */
    val measured = drives.filter { it.hasPower && it.usedKwh.isFinite() && it.regenKwh.isFinite() }
    val measuredKm = measured.sumOf { it.distanceKm }
    val drawn = if (measured.isNotEmpty()) measured.sumOf { it.usedKwh } else null
    val recovered = if (measured.isNotEmpty()) measured.sumOf { it.regenKwh } else null
    val net = if (drawn != null && recovered != null) drawn - recovered else null
    val efficiency = if (measuredKm > 0) net?.div(measuredKm) else null
    val recovery = if (drawn != null && drawn > 0) recovered?.times(100)?.div(drawn) else null
    val speed = if (ms >= 60_000) km * 3600000 / ms else null
    val temp = drives.mapNotNull { it.outsideC }.average().takeIf { it.isFinite() }
    val best = drives.filter { it.whPerKm != null }.minByOrNull { it.whPerKm!! }
    val worst = drives.filter { it.whPerKm != null }.maxByOrNull { it.whPerKm!! }
    val longest = drives.maxByOrNull { it.distanceKm }
}

internal data class TripBucket(val day: LocalDate, val km: Double, val efficiency: Double?)
internal data class TripWindow(val stats: DriveStats, val days: Long, val monthly: Boolean, val buckets: List<TripBucket>, val from: LocalDate)

/** The day of the oldest record of a list that is full, so that older ones are gone; null while everything is kept. */
internal fun keptSince(starts: List<Long>, most: Int, zone: ZoneId): LocalDate? =
    if (starts.size < most) null else starts.min().tripDay(zone)

/** Window boundaries follow local midnights, even across daylight saving changes. */
internal fun tripWindow(history: List<Trip>, today: LocalDate, zone: ZoneId, period: String,
    lastCharge: Long? = null, meter: TripMeter? = null, keptSince: LocalDate? = null): TripWindow {
    val days = period.substringBefore(' ').toLongOrNull()?.takeIf { it in listOf(7L,30L,365L) }
    val end = minOf(meter?.endDay ?: today, today)
    val cutoff = when {
        meter != null -> meter.start
        period == "Since charge" -> lastCharge ?: Long.MAX_VALUE
        days != null -> today.minusDays(days - 1).atStartOfDay(zone).toInstant().toEpochMilli()
        else -> 0L
    }
    val until = end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val selected = history.filter { it.start >= cutoff && it.start < until && it.distanceKm.isFinite() && it.distanceKm > 0 }
        .sortedByDescending { it.start }
    val wanted = if (cutoff in 1 until until) cutoff.tripDay(zone) else selected.lastOrNull()?.start?.tripDay(zone) ?: end
    val from = if (keptSince != null && keptSince in wanted..end) keptSince else wanted
    val span = ChronoUnit.DAYS.between(from, end) + 1
    val monthly = span > 31 || period == "All recorded"
    fun key(day: LocalDate) = if (monthly) day.withDayOfMonth(1) else day
    val groups = selected.groupBy { key(it.start.tripDay(zone)) }
    val bins = generateSequence(key(from)) { if (monthly) it.plusMonths(1) else it.plusDays(1) }
        .takeWhile { it <= end }.map { day ->
            val stats = DriveStats(groups[day].orEmpty())
            TripBucket(day, stats.km, stats.efficiency)
        }.toList()
    return TripWindow(DriveStats(selected), span, monthly, bins, from)
}

internal fun annualKm(history: List<Trip>, today: LocalDate, zone: ZoneId): Double? {
    val from = today.minusDays(89).atStartOfDay(zone).toInstant().toEpochMilli()
    val until = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    if (history.none { it.start.tripDay(zone) <= today.minusDays(89) }) return null
    return history.filter { it.start in from until until }.sumOf { it.distanceKm } * 365 / 90
}

internal data class FuelComparison(val mpg: Double, val pricePerGallon: Double) {
    fun cost(km: Double) = km / org.oceanlive.nova.cluster.Units.KM_PER_MI / mpg * pricePerGallon
}
