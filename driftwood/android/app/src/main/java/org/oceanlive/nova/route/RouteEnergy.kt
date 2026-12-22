package org.oceanlive.nova.route

import org.oceanlive.nova.charge.LatLon
import kotlin.math.max
import kotlin.math.min

/**
 * Energy along a [RouteProfile], through the energy model's public functions (EnergyModel.segmentWh and
 * EnergyModel.predict): the weather each segment meets, Wh per segment, and the battery % used up to each km.
 */
object RouteEnergy {
    /** 10 m forecast wind to wind at the car's height (log profile over open country, z0 ~0.1 m). */
    const val WIND_HEIGHT_FACTOR = 0.6
    /** Forecast points along the route: at most this many, at least this far apart. */
    const val MAX_WX_POINTS = 12
    const val WX_STEP_KM = 80.0

    /** Where to ask for the forecast: the start, every [WX_STEP_KM] or so, and the end, with each point's km. */
    fun weatherSamples(p: RouteProfile): List<Pair<LatLon, Double>> {
        val total = p.totalKm
        val k = min(MAX_WX_POINTS - 1, max(1, Math.ceil(total / WX_STEP_KM).toInt()))
        return (0..k).map { j ->
            val km = total * j / k
            (if (j == k) p.end else p.indexAt(km).let { LatLon(p.lat[it], p.lon[it]) }) to km
        }
    }

    /**
     * Each segment's temperature and headwind: the nearest forecast point along the route, at the hour the car
     * gets there (departing at [departUnixS]). [fallbackTempC] (the car's outside temperature) fills in when there is
     * no forecast; points.size must match [kmOfPoint].size.
     */
    fun assign(p: RouteProfile, points: List<WeatherPoint>, kmOfPoint: List<Double>, departUnixS: Long, fallbackTempC: Double?): SegmentWeather {
        val n = p.size
        val temp = FloatArray(n) { fallbackTempC?.toFloat() ?: Float.NaN }
        val head = FloatArray(n)
        if (points.isEmpty() || points.size != kmOfPoint.size) return SegmentWeather(temp, head)
        var w = 0
        for (i in 0 until n) {
            val km = p.startKm[i] + p.lenKm[i] / 2
            while (w < points.size - 1 && kotlin.math.abs(kmOfPoint[w + 1] - km) <= kotlin.math.abs(kmOfPoint[w] - km)) w++
            val wp = points[w]
            val h = wp.hourIndex(departUnixS + p.etaS[i].toLong())
            if (h < 0) continue
            val t = wp.tempC[h]
            if (!t.isNaN()) temp[i] = t
            val ws = wp.windKmh[h]; val wd = wp.windFromDeg[h]
            if (!ws.isNaN() && !wd.isNaN()) {
                head[i] = (EnergyModel.headwindKmh(p.bearingDeg[i].toDouble(), ws * WIND_HEIGHT_FACTOR, wd.toDouble())).toFloat()
            }
        }
        return SegmentWeather(temp, head)
    }

    /**
     * Wh at the pack for every segment: drag at the cruise speed, base load and climate over the router's time. A
     * fitted model's route total stays within 0.85..1.40 of the prior's (EnergyModel.boundFactor).
     */
    fun segmentWh(p: RouteProfile, wx: SegmentWeather, params: EnergyParams): DoubleArray {
        fun at(i: Int, pp: EnergyParams) = EnergyModel.segmentWh(p.lenKm[i].toDouble(), p.cruiseKmh[i].toDouble(),
            (p.elevEndM[i] - p.elevStartM[i]).toDouble(), wx.temp(i), wx.headwindKmh[i].toDouble(), pp, p.speedKmh[i].toDouble())
        val out = DoubleArray(p.size) { at(it, params) }
        if (!EnergyModel.isPrior(params)) {
            val pp = EnergyModel.priorOf(params)
            var prior = 0.0
            for (i in 0 until p.size) prior += at(i, pp)
            val f = EnergyModel.boundFactor(out.sum(), prior)
            if (f != 1.0) for (i in out.indices) out[i] *= f
        }
        return out
    }

    /** The route as the model's segments, for [EnergyModel.predict]'s uncertainty. */
    fun energySegments(p: RouteProfile, wx: SegmentWeather): List<EnergySegment> = List(p.size) { i ->
        EnergySegment(p.lenKm[i].toDouble(), p.cruiseKmh[i].toDouble(), p.elevStartM[i].toDouble(), p.elevEndM[i].toDouble(),
            wx.temp(i), wx.headwindKmh[i].toDouble(), p.speedKmh[i].toDouble())
    }

    /** Battery % used from the start to each segment boundary (size n + 1), for [usableKwh] of usable pack, times [factor]. */
    fun cumulativePct(segWh: DoubleArray, usableKwh: Double, factor: Double = 1.0): DoubleArray {
        val out = DoubleArray(segWh.size + 1)
        val k = factor / (usableKwh * 10.0)               // Wh -> % of the pack
        for (i in segWh.indices) out[i + 1] = out[i] + segWh[i] * k
        return out
    }

    /** Segment boundaries in km (size n + 1). */
    fun boundariesKm(p: RouteProfile): DoubleArray = DoubleArray(p.size + 1) { if (it < p.size) p.startKm[it] else p.totalKm }

    fun degrees(c: Double, fahrenheit: Boolean): String = if (fahrenheit) "${Math.round(c * 9 / 5 + 32)} °F" else "${Math.round(c)} °C"

    /** One line about the weather on the way, when it matters (cold, heat, a strong head or tail wind). */
    fun weatherNote(p: RouteProfile, wx: SegmentWeather, metric: Boolean, fahrenheit: Boolean = !metric): String? {
        var tSum = 0.0; var tKm = 0.0; var hSum = 0.0; var km = 0.0
        for (i in 0 until p.size) {
            val l = p.lenKm[i].toDouble()
            wx.temp(i)?.let { tSum += it * l; tKm += l }
            hSum += wx.headwindKmh[i] * l; km += l
        }
        val parts = ArrayList<String>()
        if (tKm > 0) {
            val t = tSum / tKm
            if (t < 5) parts.add("cold (" + degrees(t, fahrenheit) + ")")
            else if (t > 30) parts.add("hot (" + degrees(t, fahrenheit) + ")")
        }
        if (km > 0) {
            val h = hSum / km
            val v = if (metric) "${Math.round(kotlin.math.abs(h))} km/h" else "${Math.round(kotlin.math.abs(h) / 1.609344)} mph"
            if (h > 8) parts.add("headwind about $v") else if (h < -8) parts.add("tailwind about $v")
        }
        return if (parts.isEmpty()) null else "Weather on the way: " + parts.joinToString(", ") + "."
    }
}
