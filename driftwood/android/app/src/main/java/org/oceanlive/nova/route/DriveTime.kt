package org.oceanlive.nova.route

import org.json.JSONArray
import org.json.JSONObject
import org.oceanlive.nova.charge.Geo
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.nav.guide.NavRoute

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
 * is ever timed above its limit or slower than the router has it. The lift is a floor, not a switch: a road the router
 * calls slower never comes out faster than one it calls quicker, or the wrong road would become Fastest.
 */
object DriveTime {
    /** A road with at least this limit (55 mph) is open road; below it, lights and turnings make the router's time the better one. */
    const val OPEN_LIMIT_KMH = 87.5
    /**
     * The least a car averages on straight open road, as a share of the limit: slower cars, junctions and lights included.
     * The router's own times for roads it knows are at or above it, so those hardly change.
     */
    const val FLOOR_OF_LIMIT = 0.88
    /** Less open road than this in one step is a ramp or the way out of a town. */
    const val MIN_OPEN_KM = 2.0
    /** Up to this turning per km (degrees) a road counts as straight and the floor holds in full; it then fades... */
    const val STRAIGHT_DEG_PER_KM = 45.0
    /** ...to nothing here: on a road this winding the limit isn't what cars drive, and the router's time stands. */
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
        val straight by lazy { straightKm(pts, cum) }
        // the eco costing's own top speed holds for its time as well
        val top = if (o.optString("profile") == "eco") org.oceanlive.nova.nav.NavApi.ECO_TOP_SPEED_KMH.toDouble() else Double.MAX_VALUE
        /** How far the floor holds on edge [k]: 1 on straight open road, 0 where the router's time stands. */
        fun open(k: Int) = if (limit[k] >= OPEN_LIMIT_KMH) straight[cum[k].toInt().coerceAtMost(straight.size - 1)] else 0.0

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
            val openKm = hours.indices.sumOf { j -> if (open(b + j) > 0) (cum[b + j + 1] - cum[b + j]) * f else 0.0 }
            if (openKm >= MIN_OPEN_KM) {
                for (j in hours.indices) {
                    val k = b + j
                    val share = open(k)
                    if (share <= 0 || hours[j] <= 0) continue
                    val d = (cum[k + 1] - cum[k]) * f
                    val v = d / hours[j]
                    val floor = minOf(limit[k] * FLOOR_OF_LIMIT, top)
                    if (v < floor) hours[j] = d / (v + share * (floor - v))
                }
                val now = minOf(hours.sum() * 60, min[i])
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

    /** For each kilometre of the line: 1 when it is straight, less the more it turns, 0 when it is winding ([WINDING_DEG_PER_KM]). */
    private fun straightKm(pts: List<LatLon>, cum: DoubleArray): DoubleArray {
        val turned = DoubleArray(cum.last().toInt() + 1)
        var from = 0; var last = Double.NaN
        for (k in 1 until pts.size) {
            if (Geo.distanceKm(pts[from], pts[k]) < MIN_BEARING_KM) continue
            val h = Geo.bearing(pts[from], pts[k])
            if (!last.isNaN()) turned[cum[from].toInt().coerceAtMost(turned.size - 1)] += kotlin.math.abs((h - last + 540) % 360 - 180)
            last = h; from = k
        }
        return DoubleArray(turned.size) { ((WINDING_DEG_PER_KM - turned[it]) / (WINDING_DEG_PER_KM - STRAIGHT_DEG_PER_KM)).coerceIn(0.0, 1.0) }
    }

    /**
     * The gateway gives no limits for its alternates (each would cost it more calls), and none or only some when its own
     * lookup was too slow. Where a reply runs on the same road as another of [replies], or as the route shown until now
     * ([before]: a preview that gets charging stops, a reroute), it gets that one's ("speed_limits"), so the routes are
     * timed alike, compared fairly, and the time doesn't jump. The lines come from one router, so a shared road has the
     * same points.
     */
    fun shareLimits(replies: List<JSONObject>, before: NavRoute? = null) {
        val all = replies.flatMap { r -> listOf(r) + (r.optJSONArray("alternates")?.let { a -> (0 until a.length()).mapNotNull(a::optJSONObject) } ?: emptyList()) }
        class Line(val o: JSONObject) {
            val pts = Polyline.decode(o.optString("polyline"))
            val km = o.optDouble("km", 0.0)
            /** The limit on each edge, NaN where it isn't known. */
            val limit: FloatArray = if (pts.size < 2) FloatArray(0)
                else GatewayParse.perEdge(pts, km, o.optJSONArray("speed_limits")?.let { GatewayParse.steps(it, noLimitKmh = NONE) } ?: emptyList())
        }
        if (all.isEmpty() || (all.size == 1 && before == null)) return
        val lines = all.map(::Line)
        if (lines.none { l -> l.limit.any(Float::isNaN) }) return
        val known = HashMap<Pair<LatLon, LatLon>, Float>()
        fun learn(pts: List<LatLon>, limit: FloatArray) = limit.forEachIndexed { k, v -> if (!v.isNaN()) known[pts[k] to pts[k + 1]] = v }
        if (before != null && before.speedLimits.isNotEmpty()) {
            val pts = Polyline.decode(before.polyline)
            if (pts.size >= 2) learn(pts, GatewayParse.perEdge(pts, before.totalKm,
                before.speedLimits.map { it.fromM / 1000 to when (it.kmh) { null -> Double.NaN; 0 -> NONE; else -> it.kmh.toDouble() } }))
        }
        for (l in lines) learn(l.pts, l.limit)
        if (known.isEmpty()) return
        for (l in lines) {
            var any = false
            for (k in l.limit.indices) if (l.limit[k].isNaN()) known[l.pts[k] to l.pts[k + 1]]?.let { l.limit[k] = it; any = true }
            if (!any) continue
            val cum = Polyline.cumulativeKm(l.pts)
            val f = if (l.km > 0 && cum.last() > 0) (l.km / cum.last()).coerceIn(0.9, 1.1) else 1.0
            val out = JSONArray()
            for (k in l.limit.indices) {
                val v = l.limit[k]
                if (k > 0 && v.compareTo(l.limit[k - 1]) == 0) continue
                out.put(JSONObject().put("km_from_start", cum[k] * f)
                    .put("kmh", if (v.isNaN()) JSONObject.NULL else if (v == NONE.toFloat()) "none" else v.toDouble()))
            }
            l.o.put("speed_limits", out)
        }
    }

    /** A road without a limit, among the shared ones. */
    private const val NONE = 999.0
}
