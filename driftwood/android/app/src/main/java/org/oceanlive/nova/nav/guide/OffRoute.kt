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
 * row it waits [COOLDOWN_MS] (the driver hears "No connection: keep following the road" once). Pure.
 */
class RerouteGate {
    private var lastAsk = Long.MIN_VALUE / 2
    var fails = 0
        private set

    fun mayAsk(now: Long): Boolean {
        val gap = if (fails >= MAX_FAILS) COOLDOWN_MS else MIN_GAP_MS
        return now - lastAsk >= gap
    }

    fun asked(now: Long) { lastAsk = now }
    fun succeeded() { fails = 0 }
    /** Returns true when this failure is the one that hits the limit (time to tell the driver). */
    fun failed(): Boolean { fails++; return fails == MAX_FAILS }

    companion object {
        const val MIN_GAP_MS = 10_000L
        const val MAX_FAILS = 3
        const val COOLDOWN_MS = 60_000L
    }
}
