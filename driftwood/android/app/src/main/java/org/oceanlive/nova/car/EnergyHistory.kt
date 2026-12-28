package org.oceanlive.nova.car

import kotlin.math.abs
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.link.Gear

// Keep one extra interval at either end of the one-minute graph. An unavailable
// sample interrupts the line instead of inserting a zero or clearing the trace.
internal fun powerWindow(old: List<Pair<Double, Double>>, now: Double, kw: Double?): List<Pair<Double, Double>> =
    old.filter { now - it.first in 0.0..65.0 && it.first < now }.takeLast(34) +
        (now to (kw?.takeIf { it in -500.0..500.0 }?.let { -it } ?: Double.NaN))

internal const val FORECAST_MIN_KM = 20 * Units.KM_PER_MI
internal const val CRUISE_MIN_KM = 10 * Units.KM_PER_MI
internal val cruiseTargets = mapOf(Units.MI to listOf(45, 55, 65, 75), Units.KM to listOf(70, 90, 110, 120))

// The ICC truncates SOC_SHOWN for its display. Restore only its matching fraction
// for the distance trace, never an older whole percent or a different OBD value.
internal fun tracePercent(reported: Double?, raw: String?): Double? {
    val soc = reported?.takeIf { it in 0.0..100.0 } ?: return null
    if (soc % 1.0 != 0.0) return soc
    return raw?.trim()?.toDoubleOrNull()?.takeIf { it in 0.0..100.0 && it.toInt().toDouble() == soc } ?: soc
}

internal data class ChargePoint(val km: Double, val percent: Double)
internal data class Cruise(val speed: Int, val km: Double?, val sampledKm: Double, val drives: Int) {
    val learned get() = sampledKm >= CRUISE_MIN_KM && drives >= 2
}
internal data class Forecast(val km: Double?, val speeds: List<Cruise>, val measuredKm: Double = 0.0)
internal data class EnergyReading(val sample: TripSample, val instant: Double?, val points: List<ChargePoint>,
    val parkedKwh: Double?, val parkedMinutes: Long, val consumption: List<Pair<Double, Double>> = emptyList())

/** Shares the trip recorder's clock and samples. Stores no route or position. */
internal class EnergyHistory {
    private data class Band(var km: Double = 0.0, var kwh: Double = 0.0, var drives: Int = 0, var last: Long = -1)
    private data class Slice(val end: Long, val ms: Long, val km: Double, val kwh: Double)
    // Keep the original four mph slots first so older checkpoints still load.
    private fun offset(units: Units) = if (units == Units.MI) 0 else cruiseTargets.getValue(Units.MI).size
    private val speeds = cruiseTargets.values.flatten()
    private val bands = speeds.map { Band() }
    private val efficiencyWindowMs = 5000L
    private val instantSlices = ArrayDeque<Slice>()
    // Bound memory by distance even in slow traffic. Only current efficiency needs full-resolution slices.
    private data class Bucket(val km: Double, val kwh: Double)
    private val recent = ArrayDeque<Bucket>()
    private var bucketKm = 0.0
    private var bucketKwh = 0.0
    private var distance = 0.0
    private var energy = 0.0
    private var latest: TripSample? = null
    private var drive: Long? = null
    // Distance and measured net kWh/km per completed segment. Bound memory even on long drives.
    private val consumption = mutableListOf<Pair<Double, Double>>()
    private var segmentKm = 0.0
    private var segmentKwh = 0.0
    private var segmentLength = .5
    private val trace = mutableListOf<ChargePoint>()
    private var step = 0.5
    private val parked = ParkLog()
    @Synchronized fun parking() = parked.observations()
    @Synchronized fun saveParking() = parked.checkpoint()
    @Synchronized fun restoreParking(data: String?) = parked.restore(data)
    private var parkedMs = 0L
    private var parkedEnergy = 0.0
    private var dirty = false
    private var lastSave = 0L
    private var recentDirty = false
    private var recentSavedAt = 0L
    private var savedEnough = false

    // Only distance and net energy survive a reboot. No wall clock, location,
    // active trip, instant power or short-term samples cross this boundary.
    @Synchronized fun restoreRecent(saved: String?) {
        if (latest != null || recent.isNotEmpty() || saved == null || saved.length > 16000) return
        val rows = saved.split('|')
        if (rows.size !in 1..260) return
        val buckets = rows.mapIndexed { index, row ->
            val km = row.substringBefore(',').toDoubleOrNull() ?: return
            val kwh = row.substringAfter(',', "").toDoubleOrNull() ?: return
            if (!kwh.isFinite() || abs(kwh) > 200.0) return
            if (index == rows.lastIndex) {
                if (km !in 0.0..0.25) return
            } else if (km !in 0.25..0.64) return
            Bucket(km, kwh)
        }
        val total = buckets.sumOf { it.km }
        if (total > 2 * FORECAST_MIN_KM + 1e-6) return
        recent.addAll(buckets.dropLast(1))
        bucketKm = buckets.last().km
        bucketKwh = buckets.last().kwh
        distance = total
        energy = buckets.sumOf { it.kwh }
        savedEnough = distance >= FORECAST_MIN_KM
    }

    @Synchronized fun checkpointRecent(now: Long, force: Boolean = false): String? {
        val enough = distance >= FORECAST_MIN_KM
        if (!recentDirty || (!force && drive != null && enough == savedEnough &&
                now - recentSavedAt < 60_000L)) return null
        recentSavedAt = now
        savedEnough = enough
        recentDirty = false
        return buildString {
            for (b in recent) append("${b.km},${b.kwh}|")
            append("$bucketKm,$bucketKwh")
        }
    }

    @Synchronized fun restore(saved: String?) {
        saved?.split('|')?.takeIf { it.size == cruiseTargets.getValue(Units.MI).size || it.size == speeds.size }?.forEachIndexed { i, row ->
            val v = row.split(',')
            val km = v.getOrNull(0)?.toDoubleOrNull() ?: return@forEachIndexed
            val kwh = v.getOrNull(1)?.toDoubleOrNull() ?: return@forEachIndexed
            val drives = v.getOrNull(2)?.toIntOrNull() ?: return@forEachIndexed
            val last = v.getOrNull(3)?.toLongOrNull() ?: return@forEachIndexed
            if (km.isFinite() && km > 0 && kwh / km in 0.05..0.6 && drives > 0)
                bands[i].apply { this.km = km; this.kwh = kwh; this.drives = drives; this.last = last }
        }
    }

    @Synchronized fun checkpoint(now: Long): String? {
        if (!dirty || (drive != null && now - lastSave < 300_000)) return null
        lastSave = now
        dirty = false
        return bands.joinToString("|") { listOf(it.km, it.kwh, it.drives, it.last).joinToString(",") }
    }

    // The trip recorder owns this short trace, independent of pages and trip boundaries.
    private var power = emptyList<Pair<Double, Double>>()
    @Synchronized fun packDraw(nowMs: Long): List<Pair<Double, Double>> {
        val now = nowMs / 1000.0
        val points = power.filter { now - it.first in 0.0..65.0 }
        if (points.isEmpty() || now - points.last().first <= 3.5) return points
        return points + (now to Double.NaN)
    }

    @Synchronized fun record(s: TripSample, live: LiveRecording?, cachedKw: Double? = null, rawSoc: String? = null) {
        power = powerWindow(power, s.mono / 1000.0, s.powerKw?.takeIf { it in -500.0..500.0 } ?: cachedKw)
        val old = latest
        latest = s
        val id = live?.takeIf { it.trip }?.since
        // Integrate only uninterrupted, observed time in Park. Sleep gaps carry no inferred loss.
        fun parked(x: TripSample) = x.gear == Gear.P && x.charging == false && !x.reportsCharging &&
            x.speedKmh == 0.0 && x.powerKw != null && x.powerKw in -500.0..0.0
        if (live == null && drive == null && old != null && parked(old) && parked(s) && s.mono - old.mono in 1..5500L) {
            val dt = s.mono - old.mono
            parkedMs += dt
            parkedEnergy -= (old.powerKw!! + s.powerKw!!) * .5 * dt / 3600000.0
        } else {
            parkedMs = 0L
            parkedEnergy = 0.0
        }
        this.parked.update(s.at, parkedMs, parkedEnergy)
        val newDrive = id != drive
        if (newDrive) {
            drive = id
            trace.clear()
            consumption.clear()
            segmentLength = .5
            segmentKm = 0.0
            segmentKwh = 0.0
            step = 0.5
            instantSlices.clear()
        }
        if (id == null || s.reportsCharging) {
            instantSlices.clear()
            segmentKm = 0.0
            segmentKwh = 0.0
            return
        }
        val charge = tracePercent(s.soc, rawSoc)
        if (charge != null && live.km.isFinite()) {
            if (trace.isEmpty() || live.km >= trace.last().km + step) {
                if (trace.size == 120) {
                    for (i in 1..59) trace[i] = trace[2*i]
                    trace.subList(60, 120).clear()
                    step *= 2
                }
                trace.add(ChargePoint(live.km, charge))
            }
        }
        if (newDrive || old == null || s.mono - old.mono !in 1..5500L || old.reportsCharging ||
            old.speedKmh == null || s.speedKmh == null || old.powerKw == null || s.powerKw == null ||
            old.speedKmh !in 0.0..250.0 || s.speedKmh !in 0.0..250.0 ||
            old.powerKw !in -800.0..800.0 || s.powerKw !in -800.0..800.0) {
            instantSlices.clear()
            segmentKm = 0.0
            segmentKwh = 0.0
            return
        }
        val ms = s.mono - old.mono
        val hours = ms / 3600000.0
        val km = (old.speedKmh + s.speedKmh) * 0.5 * hours
        val kwh = -(old.powerKw + s.powerKw) * 0.5 * hours
        segmentKm += km
        segmentKwh += kwh
        if (segmentKm >= segmentLength && live.km.isFinite() && live.km > (consumption.lastOrNull()?.first ?: 0.0)) {
            if (consumption.size >= 120) {
                // Preserve the distance-weighted mean of each pair.
                var start = 0.0
                for (i in 0..59) {
                    val (middle, a) = consumption[i*2]
                    val (end, b) = consumption[i*2+1]
                    consumption[i] = end to (a * (middle-start) + b * (end-middle)) / (end-start)
                    start = end
                }
                consumption.subList(60,120).clear()
                segmentLength *= 2
            }
            consumption.add(live.km to segmentKwh / segmentKm)
            segmentKm = 0.0
            segmentKwh = 0.0
        }
        val slice = Slice(s.mono, ms, km, kwh)
        instantSlices.addLast(slice)
        while (instantSlices.size > 64 || instantSlices.first().end <= s.mono - efficiencyWindowMs) instantSlices.removeFirst()
        if (km != 0.0 || kwh != 0.0) recentDirty = true
        bucketKm += km
        bucketKwh += kwh
        if (bucketKm >= .25) {
            recent.addLast(Bucket(bucketKm, bucketKwh))
            bucketKm = 0.0
            bucketKwh = 0.0
        }
        distance += km
        energy += kwh
        while (distance > 2 * FORECAST_MIN_KM && recent.isNotEmpty()) {
            val first = recent.removeFirst()
            distance -= first.km
            energy -= first.kwh
        }
        // No grade signal in TripSample. Reject transients and extreme loads, not all hills.
        if (km <= 0 || kwh / km !in 0.05..0.6 || abs(s.speedKmh - old.speedKmh) > 1.5 * ms / 1000 ||
            abs(s.powerKw - old.powerKw) > 8.0) return
        // Learn both unit systems in one pass. A sample can match one target in each.
        for ((units, targets) in cruiseTargets) {
            val tolerance = if (units == Units.MI) 3.0 else 5.0
            val before = units.speed(old.speedKmh)
            val after = units.speed(s.speedKmh)
            val i = targets.indexOfFirst { abs(before - it) <= tolerance && abs(after - it) <= tolerance }
            if (i < 0) continue
            bands[offset(units) + i].apply {
                this.km += km
                this.kwh += kwh
                if (last != id) { drives++; last = id }
            }
            dirty = true
        }
    }

    private fun currentEfficiency(): Double? {
        val start = (latest?.mono ?: return null) - efficiencyWindowMs
        var km = 0.0
        var kwh = 0.0
        for (i in instantSlices.indices.reversed()) {
            val s = instantSlices[i]
            if (s.end <= start) break
            val fraction = minOf(s.ms, s.end - start).toDouble() / s.ms
            km += s.km * fraction
            kwh += s.kwh * fraction
        }
        return if (km >= 0.01) kwh / km else null
    }

    @Synchronized fun reading(now: Long): EnergyReading? {
        val s = latest?.takeIf { now - it.mono in 0..5500L && !it.empty } ?: return null
        return EnergyReading(s, if ((s.speedKmh ?: 0.0) > 3) currentEfficiency() else null, trace.toList(),
            parkedEnergy.takeIf { parkedMs >= 60000L }, parkedMs / 60000L, consumption.toList())
    }

    @Synchronized fun forecast(available: Double?, units: Units = Units.MI): Forecast {
        val usable = available?.takeIf { it in 0.0..200.0 }
        val offset = offset(units)
        val rows = cruiseTargets.getValue(units).mapIndexed { i, speed ->
            val b = bands[offset + i]
            val row = Cruise(speed, null, b.km, b.drives)
            if (!row.learned || usable == null) row
            else row.copy(km = RangeCheck.validKm(usable / (b.kwh / b.km), kwh = usable))
        }
        if (usable == null) return Forecast(null, rows, distance)
        val rate = if (distance >= FORECAST_MIN_KM && energy / distance in 0.08..0.65) energy / distance else null
        return Forecast(RangeCheck.validKm(rate?.let { usable / it }, kwh = usable), rows, distance)
    }
}
