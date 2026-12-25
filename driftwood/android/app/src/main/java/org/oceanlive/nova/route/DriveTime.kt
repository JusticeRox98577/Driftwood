package org.oceanlive.nova.route

import org.json.JSONArray
import org.json.JSONObject
import org.oceanlive.nova.charge.Geo
import org.oceanlive.nova.charge.LatLon

/**
 * How long a gateway route really takes: the router's time for each step, except on open roads that it times far below
 * their posted limit. Valhalla times a 65 mph two-lane highway without a surveyed speed at ~74 km/h, and with its default
 * speeds table slower still, which adds an hour to a trip of two.
 *
 * The one source of the time Driftwood shows and uses: the turn-by-turn route (nav/guide/NavRoute: the cards, Fastest or
 * Eco, the arrival clock, the time left) and the energy profile ([GatewayParse.route]: heating and base load, the hour of
 * the forecast, when a charging stop is reached) both take it from here. The drag keeps its own cruise speed
 * ([ProfileBuilder.cruiseKmh]), and the driver's speed is measured against that one, so nothing is counted twice.
 *
 * The router's time stays in towns, on ramps, at turns, on winding roads and wherever no limit is known, and no stretch
 * is ever timed above its limit or slower than the router has it.
 */
object DriveTime {
    /** A road with at least this limit (55 mph) is open road; below it, lights and turnings make the router's time the better one. */
    const val OPEN_LIMIT_KMH = 87.5
    /** The router is clearly too slow when it times a step's open road below this share of the limit. */
    const val TOO_SLOW = 0.8
    /** What a car averages on open road, as a share of the limit: slower cars and bends included. */
    const val OF_LIMIT = 0.95
    /** Less open road than this in one step is a ramp or the way out of a town. */
    const val MIN_OPEN_KM = 2.0
    /** A kilometre that turns more than this (degrees) is winding: the limit there isn't what cars drive. */
    const val WINDING_DEG_PER_KM = 150.0
    /** Shape points nearer than this say nothing about the road's direction. */
    private const val MIN_BEARING_KM = 0.008

    /** [stepMin]: minutes per maneuver; [edgeKmh]: the speed on each edge of the line that adds up to them. */
    class Times(val stepMin: DoubleArray, val totalMin: Double, val edgeKmh: FloatArray)

    /** The times of a gateway route ([pts]: its decoded line), or null when the router's own times stand. */
    fun of(o: JSONObject, pts: List<LatLon>): Times? {
        val ms = o.optJSONArray("maneuvers") ?: return null
        val limitSteps = o.optJSONArray("speed_limits")?.let { GatewayParse.steps(it) } ?: return null
        if (pts.size < 2 || limitSteps.none { it.second >= OPEN_LIMIT_KMH }) return null
        val totalKm = o.optDouble("km", 0.0)
        val cum = Polyline.cumulativeKm(pts)
        val n = pts.size - 1
        val limit = GatewayParse.perEdge(pts, totalKm, limitSteps)
        val router = o.optJSONArray("edge_speeds")?.let { GatewayParse.perEdge(pts, totalKm, GatewayParse.steps(it)) }
        val winding by lazy { windingKm(pts, cum) }
        // the eco costing's own top speed holds for its time as well
        val top = if (o.optString("profile") == "eco") org.oceanlive.nova.nav.NavApi.ECO_TOP_SPEED_KMH.toDouble() else Double.MAX_VALUE
        fun real(k: Int) = minOf(limit[k] * OF_LIMIT, top)

        val min = DoubleArray(ms.length()) { ms.optJSONObject(it)?.optDouble("min", 0.0)?.takeIf(Double::isFinite) ?: 0.0 }
        val edge = FloatArray(n) { Float.NaN }
        var saved = 0.0
        for (i in 0 until ms.length()) {
            val m = ms.optJSONObject(i) ?: continue
            val b = m.optInt("shape_index", 0).coerceIn(0, n)
            val e = (ms.optJSONObject(i + 1)?.optInt("shape_index", n) ?: n).coerceIn(b, n)
            val km = m.optDouble("km", 0.0)
            val line = cum[e] - cum[b]
            if (!(min[i] > 0) || !(km > 0) || line <= 0) continue
            // the step's time, shared out over its edges as the router's edge speeds say
            val hours = DoubleArray(e - b) { j ->
                val k = b + j
                (cum[k + 1] - cum[k]) / (router?.get(k)?.toDouble()?.takeIf { it >= 3 } ?: (km / (min[i] / 60)))
            }
            val scale = min[i] / 60 / hours.sum()
            for (j in hours.indices) hours[j] *= scale
            val f = km / line                                             // the gateway's km per km of the line
            var openKm = 0.0; var openH = 0.0; var limitH = 0.0
            for (j in hours.indices) {
                val k = b + j
                if (!(limit[k] >= OPEN_LIMIT_KMH)) continue
                if (winding[cum[k].toInt().coerceAtMost(winding.size - 1)]) continue
                val d = (cum[k + 1] - cum[k]) * f
                openKm += d; openH += hours[j]; limitH += d / minOf(limit[k].toDouble(), top)
            }
            if (openKm >= MIN_OPEN_KM && limitH < TOO_SLOW * openH) {
                for (j in hours.indices) {
                    val k = b + j
                    if (!(limit[k] >= OPEN_LIMIT_KMH) || winding[cum[k].toInt().coerceAtMost(winding.size - 1)]) continue
                    hours[j] = minOf(hours[j], (cum[k + 1] - cum[k]) * f / real(k))
                }
                val now = hours.sum() * 60
                saved += min[i] - now
                min[i] = now
            }
            for (j in hours.indices) if (hours[j] > 0) edge[b + j] = ((cum[b + j + 1] - cum[b + j]) * f / hours[j]).toFloat()
        }
        if (saved <= 0) return null
        RouteParse.fillGaps(edge)
        val total = o.optDouble("min", 0.0).takeIf(Double::isFinite) ?: 0.0
        return Times(min, (total - saved).coerceAtLeast(0.0), edge)
    }

    /** For each kilometre of the line: whether it is winding ([WINDING_DEG_PER_KM]). */
    private fun windingKm(pts: List<LatLon>, cum: DoubleArray): BooleanArray {
        val turned = DoubleArray(cum.last().toInt() + 1)
        var from = 0; var last = Double.NaN
        for (k in 1 until pts.size) {
            if (Geo.distanceKm(pts[from], pts[k]) < MIN_BEARING_KM) continue
            val h = Geo.bearing(pts[from], pts[k])
            if (!last.isNaN()) turned[cum[from].toInt().coerceAtMost(turned.size - 1)] += kotlin.math.abs((h - last + 540) % 360 - 180)
            last = h; from = k
        }
        return BooleanArray(turned.size) { turned[it] > WINDING_DEG_PER_KM }
    }

    /**
     * The gateway gives no limits for its alternates (each would cost it more calls). Where one runs on the same road as
     * a route of [replies] that has them, it gets them too ("speed_limits"), so the routes are timed alike and compared
     * fairly. The lines come from one router, so a shared road has the same points.
     */
    fun shareLimits(replies: List<JSONObject>) {
        val all = replies.flatMap { r -> listOf(r) + (r.optJSONArray("alternates")?.let { a -> (0 until a.length()).mapNotNull(a::optJSONObject) } ?: emptyList()) }
        val without = all.filter { it.optJSONArray("speed_limits") == null }
        if (without.isEmpty()) return
        val known = HashMap<Pair<LatLon, LatLon>, Double>()
        for (r in all) {
            val steps = r.optJSONArray("speed_limits")?.let { GatewayParse.steps(it, noLimitKmh = NONE) } ?: continue
            val pts = Polyline.decode(r.optString("polyline"))
            if (pts.size < 2) continue
            GatewayParse.perEdge(pts, r.optDouble("km", 0.0), steps).forEachIndexed { k, v -> if (!v.isNaN()) known[pts[k] to pts[k + 1]] = v.toDouble() }
        }
        if (known.isEmpty()) return
        for (r in without) {
            val pts = Polyline.decode(r.optString("polyline"))
            if (pts.size < 2) continue
            val cum = Polyline.cumulativeKm(pts)
            val km = r.optDouble("km", 0.0)
            val f = if (km > 0 && cum.last() > 0) (km / cum.last()).coerceIn(0.9, 1.1) else 1.0
            val out = JSONArray()
            var last: Double? = null; var any = false
            for (k in 0 until pts.size - 1) {
                val v = known[pts[k] to pts[k + 1]]
                if (v != null) any = true
                if (k > 0 && v == last) continue
                last = v
                out.put(JSONObject().put("km_from_start", cum[k] * f).put("kmh", if (v == null) JSONObject.NULL else if (v == NONE) "none" else v))
            }
            if (any) r.put("speed_limits", out)
        }
    }

    /** A road without a limit, among the shared ones. */
    private const val NONE = 999.0
}
