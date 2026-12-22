package org.oceanlive.nova.nav.guide

/**
 * Off-route detection: the car counts as off the route when, for [HOLD_MS] in a row, it is more than
 * max(50 m, 2 × accuracy) from the route AND heading away from it (more than 45° from the road's direction), or
 * simply more than 100 m away. Ignored: fixes worse than 50 m, crawling below 10 km/h (car parks), and the first
 * [GRACE_MS] of a new route. Pure; feed it every fix with its match.
 */
class OffRoute(private val startMs: Long) {
    private var since: Long? = null
    var off = false
        private set

    /** Returns true while off the route. */
    fun update(f: Fix, m: Match?): Boolean {
        if (f.timeMs - startMs < GRACE_MS) { since = null; off = false; return false }
        if (f.accuracyM > MAX_ACCURACY_M) return off   // a bad fix changes nothing
        if (m != null && m.offM <= ON_ROUTE_M) { since = null; off = false; return false }
        if (f.speedMps < MIN_SPEED_MPS) { since = null; return off }
        val dev = deviating(f, m)
        if (!dev) { since = null; off = false; return false }
        val s = since ?: f.timeMs.also { since = it }
        if (f.timeMs - s >= HOLD_MS) off = true
        return off
    }

    companion object {
        const val HOLD_MS = 5_000L
        const val GRACE_MS = 10_000L
        const val MAX_ACCURACY_M = 50.0
        const val MIN_SPEED_MPS = 10.0 / 3.6
        const val ON_ROUTE_M = 25.0

        /** One fix's verdict (no timing): far, or beyond the limit and heading away from the road. */
        fun deviating(f: Fix, m: Match?): Boolean {
            if (m == null) return true
            val limit = maxOf(50.0, 2 * maxOf(f.accuracyM, 0.0))
            if (m.offM > 100.0 && m.offM > limit) return true
            if (m.offM <= limit) return false
            val b = f.bearing ?: return true   // far and no heading: off
            return NavGeo.angleDiff(b, m.routeBearing) > 45.0
        }
    }
}

/**
 * When to ask the gateway for a new route: at most one request per [MIN_GAP_MS], and after [MAX_FAILS] failures in a
 * row it waits [COOLDOWN_MS] (the driver hears "No connection: keep following the road" once). New routes that never
 * get the car back on one (a new road, a private road or a large site the map doesn't have) come further and further
 * apart ([LOST_GAPS_MS]), until the car has been on its route for [SETTLED_MS]. Pure.
 */
class RerouteGate {
    private var lastAsk = Long.MIN_VALUE / 2
    var fails = 0
        private set
    /** Reroutes in a row since the car was last on its route for [SETTLED_MS]. */
    var lost = 0
        private set
    private var onSince: Long? = null

    fun mayAsk(now: Long): Boolean {
        val gap = maxOf(if (fails >= MAX_FAILS) COOLDOWN_MS else MIN_GAP_MS, LOST_GAPS_MS[minOf(lost, LOST_GAPS_MS.size - 1)])
        return now - lastAsk >= gap
    }

    fun asked(now: Long) { lastAsk = now }
    /** A reroute brought a new route. */
    fun succeeded() { fails = 0; lost++; onSince = null }
    /** A new trip (or its route through charging stops): the reroutes before it don't count. */
    fun reset() { fails = 0; lost = 0; onSince = null }
    /** Every fix, with whether it's [on] the route; true once the car has been on it for [SETTLED_MS] in a row. */
    fun seen(now: Long, on: Boolean): Boolean {
        if (!on) { onSince = null; return false }
        val s = onSince ?: now.also { onSince = it }
        if (now - s < SETTLED_MS) return false
        lost = 0
        return true
    }
    /** Returns true when this failure is the one that hits the limit (time to tell the driver). */
    fun failed(): Boolean { fails++; return fails == MAX_FAILS }

    companion object {
        const val MIN_GAP_MS = 10_000L
        const val MAX_FAILS = 3
        const val COOLDOWN_MS = 60_000L
        const val SETTLED_MS = 10_000L
        /** The gap after 0, 1, 2, … reroutes in a row that didn't get the car onto its route (then the last one). */
        val LOST_GAPS_MS = longArrayOf(MIN_GAP_MS, MIN_GAP_MS, 30_000L, 60_000L, 120_000L)
    }
}
