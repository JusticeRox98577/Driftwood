package org.oceanlive.nova.nav.guide

/** One position fix, from GPS (or a replayed trace in tests). */
data class Fix(
    val lat: Double,
    val lon: Double,
    /** Horizontal accuracy, metres (0 or less: unknown). */
    val accuracyM: Double,
    /** Direction of travel, degrees, or null when the GPS gave none. */
    val bearing: Double?,
    /** Metres per second. */
    val speedMps: Double,
    /** Monotonic time, ms. */
    val timeMs: Long,
)

/** Where a fix lands on the route. */
data class Match(
    /** The shape segment (from point [seg] to [seg]+1). */
    val seg: Int,
    /** Metres from the route's start to the snapped point. */
    val alongM: Double,
    /** Metres between the fix and the route. */
    val offM: Double,
    /** Direction of the route there, degrees. */
    val routeBearing: Double,
    val lat: Double,
    val lon: Double,
)

/**
 * Snaps fixes to the route, looking only at a window around the last trusted match (50 m behind to 300 m ahead, wider
 * the longer since that match: 1.5 km or more after a gap or a tunnel; the whole route for the first fix), so each fix
 * costs a few dozen segment checks on the Atom. Candidates are scored by distance (relative to the fix's accuracy)
 * plus a heading penalty when moving, and progress never goes back more than 15 m, so a parallel road the other way
 * doesn't steal the match. Only a fix near the road with good accuracy moves the window (a 300 m network fix can't
 * jump progress ahead). The first fix prefers the start of the route, so a route that loops back past its start
 * doesn't skip its first turns. Pure, no Android.
 */
class Matcher(private val route: NavRoute) {
    private var last: Match? = null
    private var lastTime = 0L
    private val xy = DoubleArray(2)

    fun reset() { last = null }

    fun match(f: Fix): Match? {
        val prev = last
        val n = route.size
        val from: Int; val to: Int
        if (prev == null) { from = 0; to = n - 2 } else {
            val back = prev.alongM - BEHIND_M
            val ahead = prev.alongM + aheadM(f.timeMs - lastTime, f.speedMps)
            from = segAt(back); to = segAt(ahead)
        }
        val first = prev == null
        // a cold first fix is often 20-30 m out: score it loosely and lean towards the start of the route
        val sigma = maxOf(f.accuracyM, if (first) FIRST_SIGMA_M else 5.0)
        val useHeading = f.bearing != null && f.speedMps > 3.0
        var best: Match? = null; var bestScore = Double.MAX_VALUE
        for (i in from..minOf(to, n - 2)) {
            // the segment in metres around the fix (the fix is the origin)
            NavGeo.toXY(f.lat, f.lon, route.lat[i], route.lon[i], xy); val ax = xy[0]; val ay = xy[1]
            NavGeo.toXY(f.lat, f.lon, route.lat[i + 1], route.lon[i + 1], xy); val bx = xy[0]; val by = xy[1]
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 <= 1e-9) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
            val px = ax + t * dx; val py = ay + t * dy
            val d = Math.sqrt(px * px + py * py)
            val segLen = route.cumM[i + 1] - route.cumM[i]
            val along = route.cumM[i] + t * segLen
            if (prev != null && along < prev.alongM - BACK_TOLERANCE_M) continue
            val segBearing = NavGeo.norm(Math.toDegrees(Math.atan2(dx, dy)))
            var score = (d * d) / (sigma * sigma)
            if (useHeading && len2 > 1.0) {
                val diff = NavGeo.angleDiff(f.bearing!!, segBearing)
                score += (diff / 45.0).let { it * it }
            }
            // a little preference for staying near the last progress (stops jumps between close loops);
            // for the first fix, near the start (the route was planned from here)
            score += if (prev != null) Math.abs(along - prev.alongM) / 2000.0 else along / FIRST_ALONG_PENALTY_M
            if (score < bestScore) {
                bestScore = score
                val k = t
                best = Match(i, along, d, segBearing,
                    route.lat[i] + k * (route.lat[i + 1] - route.lat[i]), route.lon[i] + k * (route.lon[i + 1] - route.lon[i]))
            }
        }
        // only a good fix near the road moves the window (and its clock); others keep the old progress
        if (best != null && trusted(f, best, first)) { last = best; lastTime = f.timeMs }
        return best
    }

    /** How far ahead to look, [dtMs] after the last trusted match: 300 m, more at speed, at least 1.5 km after a gap. */
    fun aheadM(dtMs: Long, speedMps: Double): Double {
        val s = maxOf(0L, dtMs) / 1000.0
        var a = maxOf(AHEAD_M, speedMps * s * 1.5 + 200.0)
        if (dtMs > GAP_MS) a = maxOf(a, AHEAD_GAP_M, s * GAP_SPEED_MPS)   // a tunnel: as far as the car could have gone
        return a
    }

    private fun trusted(f: Fix, m: Match, first: Boolean): Boolean =
        f.accuracyM <= MAX_TRUST_ACCURACY_M && (first || m.offM <= TRUST_M)

    /** The segment containing [m] metres along (clamped). */
    fun segAt(m: Double): Int {
        val c = route.cumM
        if (m <= 0) return 0
        if (m >= c[c.size - 1]) return c.size - 2
        var lo = 0; var hi = c.size - 1
        while (hi - lo > 1) { val mid = (lo + hi) ushr 1; if (c[mid] <= m) lo = mid else hi = mid }
        return lo.coerceAtMost(c.size - 2)
    }

    companion object {
        const val BEHIND_M = 50.0
        const val AHEAD_M = 300.0
        const val AHEAD_GAP_M = 1500.0
        const val GAP_MS = 10_000L
        /** After a gap, the window reaches as far as the car could have gone at this speed (motorway, ~145 km/h). */
        const val GAP_SPEED_MPS = 40.0
        const val BACK_TOLERANCE_M = 15.0
        /** Matches further than this from the road don't move the search window. */
        const val TRUST_M = 60.0
        /** Fixes worse than this (network fixes in a tunnel or car park) never move progress. */
        const val MAX_TRUST_ACCURACY_M = 50.0
        const val FIRST_SIGMA_M = 15.0
        /** First fix: each this many metres along the route costs as much as being one sigma further from the road. */
        const val FIRST_ALONG_PENALTY_M = 100.0
    }
}
