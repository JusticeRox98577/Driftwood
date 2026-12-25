package org.oceanlive.nova.nav.guide

import org.json.JSONArray
import org.json.JSONObject
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.nav.Turn
import org.oceanlive.nova.route.DriveTime

/** One lane at a maneuver, as the gateway sends it (Valhalla's bitmasks turned into words server-side). */
data class NavLane(
    /** "straight", "left", "slight right", "uturn", "merge to left"… */
    val indications: List<String>,
    /** This lane can be used for the route. */
    val valid: Boolean,
    /** The preferred lane. */
    val active: Boolean,
    /** The arrow to highlight in this lane, or null. */
    val validIndication: String?,
)

/** One maneuver of the route (gateway field names in brackets). */
data class NavStep(
    /** Valhalla's maneuver type as a word ("right", "roundabout_enter", "destination"…) [type]. */
    val type: String,
    val instruction: String,
    val verbalPre: String?,
    val verbalPost: String?,
    val verbalAlert: String?,
    val street: String,
    /** Length of this step, km [km]. */
    val km: Double,
    /** Time of this step, minutes ([min], made believable by route/DriveTime). */
    val min: Double,
    /** Index into the route's shape where the maneuver happens [shape_index]. */
    val shapeIndex: Int,
    val leg: Int,
    val lanes: List<NavLane>,
    /** Exit number / toward text from the signs, if any. */
    val exitNumber: String?,
    val exitToward: String?,
    val roundaboutExit: Int?,
) {
    val turn: Turn get() = ManeuverMap.turn(type)
    val isArrival: Boolean get() = ManeuverMap.isArrival(type)
}

/** A speed limit change along the route: from [fromM] metres, [kmh] (null unknown, 0 no limit). */
data class SpeedLimitAt(val fromM: Double, val kmh: Int?)

/**
 * A route ready to guide on: the shape as primitive arrays with cumulative metres, the steps with the metre mark of
 * each maneuver, speed limits, and the totals. Built once off the main thread from the gateway's answer.
 */
class NavRoute(
    val lat: DoubleArray,
    val lon: DoubleArray,
    /** Metres from the start to each shape point. */
    val cumM: DoubleArray,
    val steps: List<NavStep>,
    /** Metres from the start to each step's maneuver (same order as [steps]). */
    val stepM: DoubleArray,
    val speedLimits: List<SpeedLimitAt>,
    val totalKm: Double,
    val totalMin: Double,
    val destinationName: String?,
    val attribution: String,
    /** The polyline as sent (precision 6), for the map layer. */
    val polyline: String,
    /**
     * Metres from the start to the end of each leg but the last: where each via stop (a charging stop) is reached.
     * Empty for a route without stops.
     */
    val legEndM: DoubleArray = DoubleArray(0),
) {
    val size get() = lat.size
    val totalM: Double get() = if (cumM.isEmpty()) 0.0 else cumM[cumM.size - 1]

    /** The speed limit at [alongM] metres, or null when unknown (also when the route has none). */
    fun speedLimitAt(alongM: Double): SpeedLimitAt? {
        var hit: SpeedLimitAt? = null
        for (s in speedLimits) { if (s.fromM <= alongM + 1) hit = s else break }
        return hit
    }

    companion object {
        /**
         * Parses POST /api/maps/route's answer. Throws IllegalArgumentException when there is no usable shape.
         * Metre marks come from our own decode of the polyline (so snapping and maneuvers agree), the length from the server,
     * the times from it through [DriveTime].
         */
        fun fromGateway(o: JSONObject): NavRoute {
            val polyline = o.optString("polyline")
            val pts = Polyline6.decode(polyline)
            require(pts.size >= 2) { "route has no shape" }
            val cum = Polyline6.cumulativeM(pts)
            val steps = ArrayList<NavStep>()
            val times = DriveTime.of(o, List(pts.size) { LatLon(pts.lat[it], pts.lon[it]) })
            val ms = o.optJSONArray("maneuvers") ?: JSONArray()
            for (k in 0 until ms.length()) {
                val m = ms.optJSONObject(k) ?: continue
                steps.add(step(m, pts.size, times?.stepMin?.get(k)))
            }
            val stepM = DoubleArray(steps.size) { cum[steps[it].shapeIndex.coerceIn(0, pts.size - 1)] }
            // speed limits: km_from_start in km, kmh a number, null (unknown) or "none" (no limit)
            val limits = ArrayList<SpeedLimitAt>()
            o.optJSONArray("speed_limits")?.let { a ->
                for (k in 0 until a.length()) {
                    val s = a.optJSONObject(k) ?: continue
                    val raw = s.opt("kmh")
                    val kmh = when {
                        raw == "none" -> 0
                        raw is Number && raw.toDouble() > 0 -> Math.round(raw.toDouble()).toInt()
                        else -> null
                    }
                    limits.add(SpeedLimitAt(s.optDouble("km_from_start", 0.0) * 1000.0, kmh))
                }
            }
            limits.sortBy { it.fromM }
            // each intermediate leg ends at its last maneuver (the "waypoint" arrival)
            val lastLeg = steps.maxOfOrNull { it.leg } ?: 0
            val legEnd = DoubleArray(lastLeg) { l ->
                val k = steps.indexOfLast { it.leg == l }
                if (k >= 0) stepM[k] else Double.NaN
            }
            val dest = o.optJSONObject("destination")?.let { d -> d.optString("name").ifBlank { null } }
            return NavRoute(
                pts.lat, pts.lon, cum, steps, stepM, limits,
                totalKm = o.optDouble("km", cum[cum.size - 1] / 1000.0).takeUnless { it.isNaN() } ?: (cum[cum.size - 1] / 1000.0),
                totalMin = (times?.totalMin ?: o.optDouble("min", 0.0)).takeUnless { it.isNaN() } ?: 0.0,
                destinationName = dest,
                attribution = o.optString("attribution", "© OpenStreetMap contributors"),
                polyline = polyline,
                legEndM = legEnd,
            )
        }

        private fun str(o: JSONObject, k: String): String? = if (o.isNull(k)) null else o.optString(k).ifBlank { null }

        private fun step(m: JSONObject, n: Int, min: Double?): NavStep {
            val lanes = ArrayList<NavLane>()
            m.optJSONArray("lanes")?.let { a ->
                for (k in 0 until a.length()) {
                    val l = a.optJSONObject(k) ?: continue
                    val ind = l.optJSONArray("indications")?.let { x -> (0 until x.length()).map { x.optString(it) } } ?: emptyList()
                    lanes.add(NavLane(ind, l.optBoolean("valid"), l.optBoolean("active"), str(l, "valid_indication")))
                }
            }
            val exit = m.optJSONObject("exit")
            return NavStep(
                type = m.optString("type", "continue"),
                instruction = m.optString("instruction"),
                verbalPre = str(m, "verbal_pre"),
                verbalPost = str(m, "verbal_post"),
                verbalAlert = str(m, "verbal_alert"),
                street = m.optString("street"),
                km = m.optDouble("km", 0.0),
                min = min ?: m.optDouble("min", 0.0),
                shapeIndex = m.optInt("shape_index", 0).coerceIn(0, n - 1),
                leg = m.optInt("leg", 0),
                lanes = lanes,
                exitNumber = exit?.let { str(it, "number") },
                exitToward = exit?.let { str(it, "toward") ?: str(it, "guide_toward") },
                roundaboutExit = if (m.has("roundabout_exit")) m.optInt("roundabout_exit") else null,
            )
        }
    }
}
