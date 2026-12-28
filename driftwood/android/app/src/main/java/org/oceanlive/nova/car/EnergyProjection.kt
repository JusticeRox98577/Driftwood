package org.oceanlive.nova.car

import org.oceanlive.nova.route.*
import org.oceanlive.nova.nav.energy.ChargeStop
import org.oceanlive.nova.cluster.Units
import kotlin.math.*

internal data class RangeEffect(val name: String, val km: Double)
internal data class RangeEffects(val reference: String, val rows: List<RangeEffect>)
internal data class ArrivalOutlook(
    val actual: List<ChargePoint>, val original: List<ChargePoint>, val future: List<ChargePoint>,
    val source: String, val effects: RangeEffects? = null, val stop: Boolean = false
)

internal fun forecastReason(active: Boolean, recalculating: Boolean, km: Double?, soc: Double?, phone: Boolean): String = when {
    !active -> "Start directions to see the arrival forecast."
    recalculating -> "Route recalculating. The forecast will resume when the route is ready."
    km == null -> if (phone) "Waiting for remaining distance from CoastPlay." else "Waiting for route distance."
    km <= 0.0 -> "At the end of the route."
    soc == null -> "Waiting for battery level from the car."
    phone -> "Waiting for vehicle range or a route energy estimate."
    else -> "Waiting for Driftwood’s route energy estimate."
}

// A flat, mild reference at a fixed speed separates air/rolling resistance from
// heating and cooling. The residual includes road, speed and other driving effects.
internal fun drivingEffects(usable: Double?, learnedKm: Double?, temp: Double?, units: Units,
                            params: EnergyParams): RangeEffects? {
    if (usable == null || usable !in 0.1..200.0) return null
    val speed = if (units == Units.MI) 65 else 110
    val segment = EnergySegment(1.0, if (units == Units.MI) speed * Units.KM_PER_MI else speed.toDouble())
    val base = EnergyModel.segmentWh(segment, params)
    if (base <= 0) return null
    val initial = usable * 1000 / base
    var previous = initial
    val rows = mutableListOf<RangeEffect>()
    fun add(name: String, range: Double) {
        if (!range.isFinite()) return
        rows += RangeEffect(name, range - previous)
        previous = range
    }
    if (temp != null && temp in -50.0..60.0) {
        val atTemp = EnergyModel.breakdown(segment.copy(tempC = temp), params)
        add("Outside temperature", usable * 1000 / (atTemp.totalWh - atTemp.climateWh))
        add("Heating and cooling", usable * 1000 / atTemp.totalWh)
    }
    if (learnedKm != null && learnedKm > 0) add("Other driving effects", learnedKm)
    if (rows.isEmpty()) return null
    return RangeEffects("Estimates vs ${units.distance(initial).roundToInt()} ${units.distance} at $speed ${units.speed} in mild, still air", rows)
}

// Prefix sums are built once per route. Previewing the rest of a long trip
// takes a few binary searches, independent of the number of vehicle samples.
internal class OutlookProfile(
    private val boundaries: DoubleArray, segments: List<EnergySegment>, params: EnergyParams,
    val capacity: Double, private val elevation: Boolean, private val weather: Boolean,
    private val temperature: Boolean
) {
    private val totals = Array(5) { DoubleArray(segments.size + 1) }
    private val km = boundaries.last()
    init {
        require(boundaries.first() == 0.0 && segments.isNotEmpty() && boundaries.size == segments.size + 1 && km > 0 && capacity in 1.0..200.0)
        segments.forEachIndexed { i, s ->
            val flat = s.copy(elevStartM = 0.0, elevEndM = 0.0)
            val still = flat.copy(headwindKmh = 0.0)
            val warm = EnergyModel.breakdown(still, params)
            val wh = doubleArrayOf(EnergyModel.segmentWh(still.copy(tempC = null), params),
                warm.totalWh - warm.climateWh, warm.totalWh, EnergyModel.segmentWh(flat, params),
                EnergyModel.segmentWh(s, params))
            require(wh.all { it.isFinite() } && boundaries[i+1] > boundaries[i])
            for (k in totals.indices) totals[k][i+1] = totals[k][i] + wh[k]
        }
    }

    private fun left(k: Int, progress: Double): Double {
        val x = progress.coerceIn(0.0, 1.0) * km
        val i = boundaries.binarySearch(x)
        val a = totals[k]
        val used = if (i >= 0) a[i] else {
            val j = -i - 2
            a[j] + (a[j+1] - a[j]) * (x - boundaries[j]) / (boundaries[j+1] - boundaries[j])
        }
        return a.last() - used
    }

    fun percent(progress: Double) = left(4, progress) / (capacity * 10)
    fun effects(progress: Double, soc: Double, end: Double?, withStops: Boolean): RangeEffects? {
        val baseline = left(0, progress)
        if (baseline < 10 || progress >= 1) return null
        val perKm = baseline / (km * (1 - progress))
        val rows = mutableListOf<RangeEffect>()
        fun add(name: String, deltaWh: Double) { rows += RangeEffect(name, -deltaWh / perKm) }
        if (temperature) {
            add("Outside temperature", left(1,progress) - baseline)
            add("Heating and cooling", left(2,progress) - left(1,progress))
        }
        if (weather) add("Wind", left(3,progress) - left(2,progress))
        if (elevation) add("Terrain ahead", left(4,progress) - left(3,progress))
        if (!withStops && end != null && end in 0.0..99.99 && progress > 0.0)
            add("Driving adjustment", (soc - end) * capacity * 10 - left(4,progress))
        return if (rows.isEmpty()) null else RangeEffects("Estimated vs flat roads in mild, still air over the remaining route", rows)
    }
}

// Distances run from the start of guidance. Keep the first plan fixed when
// later route updates change the distance or the expected arrival percentage.
internal class OutlookTrip {
    private val trace = mutableListOf<ChargePoint>()
    private var original = emptyList<ChargePoint>()
    private var previous: Double? = null
    private var travelled = 0.0
    private var spacing = .25

    fun update(remaining: Double, soc: Double, arrival: Double?, source: String,
               profile: OutlookProfile? = null, progress: Double = 0.0, plan: Double? = null,
               stops: List<ChargeStop> = emptyList(), alongM: Double = 0.0, stop: Boolean = false,
               resetDistance: Boolean = false): ArrivalOutlook? {
        if (!remaining.isFinite() || remaining <= 0 || soc !in 0.0..100.0) return null
        if (resetDistance) previous = null
        previous?.let { travelled += (it - remaining).coerceAtLeast(0.0) }
        previous = min(previous ?: remaining, remaining)
        val now = ChargePoint(travelled, soc)
        if (trace.isEmpty() || travelled - trace.last().km >= spacing) {
            if (trace.size >= 120) {
                for (i in 1..59) trace[i] = trace[i * 2]
                trace.subList(60, trace.size).clear()
                spacing *= 2
            }
            trace.add(now)
        }
        val end = arrival?.takeIf { it.isFinite() && it <= 100 } ?: return null
        val pending = stops.filter { it.alongM > alongM && it.alongM < alongM + remaining * 1000 && it.arrivePct != null }
        fun curve(target: Double): List<ChargePoint> = buildList {
            add(now)
            fun leg(to: Double, pct: Double) {
                val from = last()
                val pieces = if (profile == null) 1 else 32
                fun left(x: Double) = profile?.percent(progress + (1-progress) * (x-travelled) / remaining) ?: 0.0
                val start = left(from.km)
                val change = start - left(to)
                for (i in 1..pieces) {
                    val f = i.toDouble() / pieces
                    val x = from.km + (to-from.km)*f
                    val shape = left(x) - start + change*f
                    add(ChargePoint(x, min(100.0, from.percent + (pct-from.percent)*f + shape)))
                }
            }
            for (s in pending) {
                val x = travelled + (s.alongM - alongM)/1000
                leg(x, s.arrivePct!!)
                add(ChargePoint(x, s.chargeToPct))
            }
            leg(travelled + remaining, target)
        }
        val future = curve(end)
        if (original.isEmpty()) original = plan?.takeIf { it.isFinite() && it <= 100 }?.let(::curve) ?: future
        val actual = if (trace.last().km == travelled) trace.dropLast(1) + now else trace + now
        return ArrivalOutlook(actual, original, future, source, profile?.effects(progress, soc, end, stops.isNotEmpty()), stop)
    }
}
