package org.oceanlive.nova.nav.guide

/** What the screen, the voice and the cluster need after each fix. */
data class GuidanceState(
    /** The fix landed on (or near) the route. */
    val matched: Boolean,
    /** Where to draw the car: on the road when matched, else the raw fix. */
    val lat: Double,
    val lon: Double,
    /** Heading for the map (road direction when matched and moving, else the GPS bearing). */
    val bearing: Double?,
    val alongM: Double,
    val remainingM: Double,
    val remainingS: Double,
    /** Index of the next maneuver in [NavRoute.steps], or -1 after the last. */
    val nextIdx: Int,
    val distToNextM: Double,
    val offRoute: Boolean,
    val arrived: Boolean,
    val speedLimit: SpeedLimitAt?,
    val speedMps: Double,
)

/**
 * The guidance engine for one route: snap ([Matcher]), step progress, off-route ([OffRoute]) and arrival. Pure Kotlin;
 * the session runs it on one background thread, once per GPS fix. A new route means a new engine.
 */
class Guidance(val route: NavRoute, startMs: Long) {
    private val matcher = Matcher(route)
    private val offRoute = OffRoute(startMs)
    private var arrived = false
    var last: GuidanceState? = null
        private set

    fun update(f: Fix): GuidanceState {
        val m = matcher.match(f)
        val off = offRoute.update(f, m)
        // a poor fix (network, tunnel exit) is drawn where it is but doesn't move progress
        val near = m != null && m.offM <= 50.0 && f.accuracyM <= Matcher.MAX_TRUST_ACCURACY_M
        val along = if (m != null && near) m.alongM else last?.alongM ?: m?.alongM ?: 0.0
        val total = route.totalM
        val n = route.size
        val toEnd = NavGeo.distanceM(f.lat, f.lon, route.lat[n - 1], route.lon[n - 1])
        // the raw distance only counts near the end of progress: passing the destination on the other carriageway,
        // before the route's U-turn, isn't arriving
        if (!arrived && ((total - along < ARRIVE_M && near) || (toEnd < ARRIVE_M && total - along < ARRIVE_RAW_WITHIN_M))) arrived = true
        val next = nextStep(route, along)
        val dist = if (next >= 0) route.stepM[next] - along else maxOf(0.0, total - along)
        val bearing = when {
            near && f.speedMps > 1.5 -> m!!.routeBearing
            f.bearing != null -> f.bearing
            m != null -> m.routeBearing
            else -> null
        }
        val s = GuidanceState(
            matched = near,
            lat = if (near) m!!.lat else f.lat,
            lon = if (near) m!!.lon else f.lon,
            bearing = bearing,
            alongM = along,
            remainingM = maxOf(0.0, total - along),
            remainingS = remainingSeconds(route, along, next),
            nextIdx = next,
            distToNextM = maxOf(0.0, dist),
            offRoute = off && !arrived,
            arrived = arrived,
            speedLimit = route.speedLimitAt(along),
            speedMps = f.speedMps,
        )
        last = s
        return s
    }

    companion object {
        /** Within this many metres of the end counts as arrived. */
        const val ARRIVE_M = 30.0
        /** The straight-line arrival check needs progress within this many metres of the end. */
        const val ARRIVE_RAW_WITHIN_M = 200.0
        /** A maneuver counts as passed this many metres before its point (the turn itself). */
        const val PASS_M = 5.0

        /** The first maneuver (after the start) still ahead of [alongM], or -1. */
        fun nextStep(r: NavRoute, alongM: Double): Int {
            for (k in 1 until r.steps.size) if (r.stepM[k] > alongM + PASS_M) return k
            return -1
        }

        /** Time left: the unfinished part of the current step (by its share of distance) plus every later step. */
        fun remainingSeconds(r: NavRoute, alongM: Double, next: Int): Double {
            if (r.steps.isEmpty()) return 0.0
            if (next < 0) {
                val last = r.steps.size - 1
                val span = r.totalM - r.stepM[last]
                return if (span <= 1) 0.0 else r.steps[last].min * 60 * ((r.totalM - alongM) / span).coerceIn(0.0, 1.0)
            }
            val cur = next - 1
            val span = r.stepM[next] - r.stepM[cur]
            val part = if (span <= 1) 0.0 else ((r.stepM[next] - alongM) / span).coerceIn(0.0, 1.0)
            var s = r.steps[cur].min * 60 * part
            for (k in next until r.steps.size) s += r.steps[k].min * 60
            return s
        }
    }
}
