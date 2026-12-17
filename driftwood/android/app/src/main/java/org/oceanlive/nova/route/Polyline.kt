package org.oceanlive.nova.route

import org.oceanlive.nova.charge.Geo
import org.oceanlive.nova.charge.LatLon
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Google-style encoded polylines (Valhalla and OSRM with geometries=polyline6 use precision 6). */
object Polyline {
    fun decode(s: String, precision: Int = 6): List<LatLon> {
        val factor = Math.pow(10.0, precision.toDouble())
        val out = ArrayList<LatLon>(s.length / 4)
        var i = 0; var lat = 0L; var lon = 0L
        fun next(): Long? {
            var result = 0L; var shift = 0
            while (true) {
                if (i >= s.length) return null
                val b = s[i++].code - 63
                if (b < 0) return null
                result = result or ((b and 0x1f).toLong() shl shift)
                shift += 5
                if (b < 0x20) break
                if (shift > 60) return null
            }
            return if (result and 1L != 0L) (result shr 1).inv() else result shr 1
        }
        while (i < s.length) {
            val dLat = next() ?: break
            val dLon = next() ?: break
            lat += dLat; lon += dLon
            out.add(LatLon(lat / factor, lon / factor))
        }
        return out
    }

    fun encode(points: List<LatLon>, precision: Int = 6): String {
        val factor = Math.pow(10.0, precision.toDouble())
        val sb = StringBuilder()
        var pLat = 0L; var pLon = 0L
        fun put(v: Long) {
            var x = if (v < 0) (v shl 1).inv() else v shl 1
            while (x >= 0x20) { sb.append(((0x20 or (x and 0x1f).toInt()) + 63).toChar()); x = x shr 5 }
            sb.append((x + 63).toInt().toChar())
        }
        for (p in points) {
            val lat = Math.round(p.lat * factor); val lon = Math.round(p.lon * factor)
            put(lat - pLat); put(lon - pLon); pLat = lat; pLon = lon
        }
        return sb.toString()
    }

    /** Cumulative distance along [points], km (first is 0). */
    fun cumulativeKm(points: List<LatLon>): DoubleArray {
        val out = DoubleArray(points.size)
        for (k in 1 until points.size) out[k] = out[k - 1] + Geo.distanceKm(points[k - 1], points[k])
        return out
    }

    /** At most [max] points of [points], evenly by index, always keeping the first and last. */
    fun thin(points: List<LatLon>, max: Int): List<LatLon> {
        if (points.size <= max || max < 2) return points
        val step = (points.size - 1).toDouble() / (max - 1)
        return List(max) { points[min(points.size - 1, Math.round(it * step).toInt())] }
    }
}

/**
 * Turns a [RawRoute] into a [RouteProfile] of ~[stepKm] segments: position, bearing, the time-weighted speed of the
 * edges each segment covers, and elevation interpolated from the service's samples. Linear in the number of points,
 * so a 1000 km route (tens of thousands of points) takes a few ms.
 */
object ProfileBuilder {
    const val SHAPE_POINTS = 500
    /** The cruise speed never goes above this (km/h). */
    const val MAX_CRUISE_KMH = 140.0

    /**
     * Pure: the speed the car is expected to really drive a segment at, for the drag, from the router's speed [vT]
     * (its time estimate: Valhalla times a 65 mph two-lane highway at ~74 km/h) and the posted [limit] (km/h, null
     * unknown). Open roads of 55 mph and more flow about 5 km/h over the limit; 60+ km/h roads at the limit; in town
     * the router's speed (stop-start is in the time, and so in the base load). Without a limit: a motorway-speed edge
     * gets 8 km/h more, a rural road timed at the router's default at least 97 km/h (60 mph).
     */
    fun cruiseKmh(vT: Double, limit: Double?): Double = when {
        limit != null && limit >= 88 -> max(vT, limit + 5)
        limit != null && limit >= 60 -> max(vT, limit)
        limit != null -> vT
        vT >= 95 -> vT + 8
        vT >= 65 -> max(vT, 97.0)
        else -> vT
    }

    /**
     * [topSpeedKmh] > 0: the cruise speed is capped there too (the Eco route, whose card says "max 105 km/h").
     */
    fun build(raw: RawRoute, end: LatLon? = null, stepKm: Double = 1.0, cruiseCapKmh: Double = 0.0, speedFactor: Double = 1.0,
              topSpeedKmh: Double = 0.0): RouteProfile {
        val pts = raw.points
        val cum = Polyline.cumulativeKm(pts)
        val geoLen = cum.last()
        if (geoLen <= 0.0) throw RouteException("The route is empty.", "no_route")
        // The service's own length is the better figure (road, not straight lines between shape points).
        val kmScale = if (raw.distanceKm > 0) (raw.distanceKm / geoLen).coerceIn(0.9, 1.1) else 1.0
        // A last piece under 5 % of a step (rounding) joins the segment before it.
        val n = max(1, ceil(geoLen / stepKm - 0.05).toInt())
        val lat = DoubleArray(n); val lon = DoubleArray(n)
        val len = FloatArray(n); val brg = FloatArray(n); val spd = FloatArray(n); val cru = FloatArray(n)
        val limit = DoubleArray(n) { Double.NaN }
        val e0 = FloatArray(n); val e1 = FloatArray(n); val startKm = DoubleArray(n); val eta = DoubleArray(n)
        val timeS = DoubleArray(n)

        var e = 0                                   // current edge: pts[e] -> pts[e+1]
        fun pointAt(km: Double): LatLon {
            while (e < pts.size - 2 && cum[e + 1] < km) e++
            val a = pts[e]; val b = pts[e + 1]
            val el = cum[e + 1] - cum[e]
            val f = if (el > 0) ((km - cum[e]) / el).coerceIn(0.0, 1.0) else 0.0
            return LatLon(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f)
        }
        // Time over [a, b] km: the edges' lengths over their speeds.
        var te = 0
        fun hoursBetween(a: Double, b: Double): Double {
            while (te < pts.size - 2 && cum[te + 1] <= a) te++
            var h = 0.0; var k = te
            while (k < pts.size - 1 && cum[k] < b) {
                val lo = max(a, cum[k]); val hi = min(b, cum[k + 1])
                if (hi > lo) h += (hi - lo) / raw.edgeSpeedKmh[k].toDouble().coerceIn(3.0, 200.0)
                k++
            }
            return h
        }
        // The posted limit over [a, b] km: length-weighted over the edges that have one, when they cover half of it.
        var le = 0
        fun limitBetween(a: Double, b: Double): Double {
            val lim = raw.limitKmh ?: return Double.NaN
            while (le < pts.size - 2 && cum[le + 1] <= a) le++
            var sum = 0.0; var known = 0.0; var k = le
            while (k < pts.size - 1 && cum[k] < b) {
                val lo = max(a, cum[k]); val hi = min(b, cum[k + 1])
                val l = lim[k]
                if (hi > lo && !l.isNaN() && l > 0) { sum += l * (hi - lo); known += hi - lo }
                k++
            }
            return if (b > a && known >= 0.5 * (b - a)) sum / known else Double.NaN
        }
        for (i in 0 until n) {
            val a = i * stepKm; val b = if (i == n - 1) geoLen else min(geoLen, (i + 1) * stepKm)
            val pa = pointAt(a); val pb = pointAt(b)
            lat[i] = pa.lat; lon[i] = pa.lon
            len[i] = ((b - a) * kmScale).toFloat()
            brg[i] = if (Geo.distanceKm(pa, pb) > 1e-6) Geo.bearing(pa, pb).toFloat() else (if (i > 0) brg[i - 1] else 0f)
            timeS[i] = hoursBetween(a, b) * 3600.0
            limit[i] = limitBetween(a, b)
            e0[i] = elevAt(raw, a * kmScale); e1[i] = elevAt(raw, b * kmScale)
            startKm[i] = a * kmScale
        }
        // Match the service's total time (its maneuver times include junctions the edge speeds don't).
        val sum = timeS.sum()
        val tScale = if (raw.timeS > 0 && sum > 0) (raw.timeS / sum).coerceIn(0.7, 1.5) else 1.0
        var t = 0.0
        val sf = speedFactor.coerceIn(0.85, 1.15)
        for (i in 0 until n) {
            var vT = len[i] / max(1e-6, timeS[i] * tScale / 3600.0)
            if (vT.isNaN() || vT.isInfinite()) vT = 50.0
            vT = vT.coerceIn(5.0, 160.0)
            var v = (vT / sf).coerceIn(5.0, 160.0)   // speedFactor > 1: this owner drives slower
            if (cruiseCapKmh > 0) v = min(v, cruiseCapKmh)
            spd[i] = v.toFloat()
            var vE = (cruiseKmh(vT, limit[i].takeIf { !it.isNaN() }) / sf).coerceIn(5.0, MAX_CRUISE_KMH)
            if (cruiseCapKmh > 0) vE = min(vE, cruiseCapKmh)
            if (topSpeedKmh > 0) vE = min(vE, topSpeedKmh)
            cru[i] = max(vE, min(v, MAX_CRUISE_KMH)).toFloat()
            eta[i] = t
            t += len[i] / v * 3600.0
        }
        val shape = Polyline.thin(lat.indices.map { LatLon(lat[it], lon[it]) } + pts.last(), SHAPE_POINTS)
        return RouteProfile(lat, lon, len, brg, spd, e0, e1, startKm, eta, end ?: pts.last(), raw.elevation != null, raw.source, shape, cru)
    }

    private fun elevAt(raw: RawRoute, km: Double): Float {
        val ev = raw.elevation ?: return 0f
        if (ev.isEmpty()) return 0f
        val x = (km / raw.elevIntervalKm).coerceIn(0.0, (ev.size - 1).toDouble())
        val i = x.toInt().coerceAtMost(ev.size - 1)
        val j = min(ev.size - 1, i + 1)
        val f = (x - i).toFloat()
        return ev[i] + (ev[j] - ev[i]) * f
    }

    /** Fills a profile's elevation from samples taken every [intervalKm] (the OSRM fallback's Open-Meteo lookup). */
    fun withElevation(p: RouteProfile, samples: FloatArray, intervalKm: Double): RouteProfile {
        if (samples.isEmpty()) return p
        fun at(km: Double): Float {
            val x = (km / intervalKm).coerceIn(0.0, (samples.size - 1).toDouble())
            val i = x.toInt().coerceAtMost(samples.size - 1); val j = min(samples.size - 1, i + 1)
            return samples[i] + (samples[j] - samples[i]) * (x - i).toFloat()
        }
        val e0 = FloatArray(p.size) { at(p.startKm[it]) }
        val e1 = FloatArray(p.size) { at(p.startKm[it] + p.lenKm[it]) }
        return RouteProfile(p.lat, p.lon, p.lenKm, p.bearingDeg, p.speedKmh, e0, e1, p.startKm, p.etaS, p.end, true, p.source, p.shape, p.cruiseKmh)
    }

    /** Where to sample elevation for a profile: every [intervalKm] from the start to the end, at most [max] points. */
    fun samplePoints(p: RouteProfile, max: Int = 300): Pair<List<LatLon>, Double> {
        val total = p.totalKm
        val interval = max(1.0, total / (max - 1))
        val k = ceil(total / interval).toInt()
        val pts = (0..k).map { j ->
            val km = min(total, j * interval)
            val i = p.indexAt(km)
            if (km >= total) p.end else LatLon(p.lat[i], p.lon[i])
        }
        return pts to interval
    }
}
