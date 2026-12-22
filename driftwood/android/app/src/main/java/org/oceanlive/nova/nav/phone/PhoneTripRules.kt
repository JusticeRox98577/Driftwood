package org.oceanlive.nova.nav.phone

import org.oceanlive.nova.nav.guide.NavGeo
import kotlin.math.ceil
import kotlin.math.max

/**
 * The pure rules behind trips from the phone (unit-tested on the JVM): how often the car asks the server, what it does
 * with a new trip (it always starts it by itself, the owner's choice), which charging stops are already behind the car,
 * whether the trip's start is far from the car, and how far to charge at each stop the owner picked.
 */
object PhoneTripRules {
    /** Poll fast for this long after Driftwood starts or the screen comes on (the owner may just have sent a trip). */
    const val FAST_WINDOW_MS = 3 * 60_000L
    const val FAST_MS = 10_000L
    const val NORMAL_MS = 30_000L
    /** Asleep, signed out or offline: no request, just look again after this long. */
    const val IDLE_MS = 60_000L
    /** The trip's start is "far" from the car beyond this. */
    const val FAR_FROM_START_M = 2_000.0
    /** A stop counts as behind the car when the car is this much nearer the destination than the stop is ([dropPassedStops]). */
    const val PASSED_MARGIN_M = 5_000.0
    /** How long the "New trip from your phone" note offers Undo. */
    const val UNDO_MS = 15_000L
    /** Without a battery estimate for the route: charge to this at each stop. */
    const val FALLBACK_CHARGE_TO_PCT = 80.0

    /** The last poll's outcome. */
    enum class Last { NONE, OK, SIGNED_OUT, NOT_ENABLED, OFF, LIMITED, FAILED }

    /** What the poller knows when it picks the next wait. */
    data class PollState(
        val signedIn: Boolean,
        val online: Boolean,
        val awake: Boolean,
        val msSinceWake: Long,
        val last: Last,
        /** Failed polls in a row (network trouble or a server error). */
        val fails: Int,
        /** Driftwood's own Navigate tab is open, or a trip is guiding (a changed trip should show quickly). */
        val navigating: Boolean = false,
    )

    /** Whether to ask the server at all now (no request while signed out, offline or asleep: quiet). */
    fun shouldAsk(s: PollState): Boolean = s.signedIn && s.online && s.awake

    /**
     * The wait before the next poll. 10 s in the first 3 minutes after a wake or while navigating, else 30 s. A 401
     * waits 10 min (the token is kept: the copilot owns sign-out), 403 not enabled 1 h, 404 (trips off on the server)
     * 6 h, 429 5 min; network trouble 20 s, 60 s, then 5 min.
     */
    fun nextPollMs(s: PollState): Long = when {
        !shouldAsk(s) -> IDLE_MS
        s.last == Last.SIGNED_OUT -> 10 * 60_000L
        s.last == Last.NOT_ENABLED -> 3_600_000L
        s.last == Last.OFF -> 6 * 3_600_000L
        s.last == Last.LIMITED -> 5 * 60_000L
        s.last == Last.FAILED || s.fails > 0 -> when {
            s.fails <= 1 -> 20_000L
            s.fails == 2 -> 60_000L
            else -> 300_000L
        }
        s.msSinceWake in 0 until FAST_WINDOW_MS || s.navigating -> FAST_MS
        else -> NORMAL_MS
    }

    /** A poll status code as the poller's outcome. */
    fun outcome(status: Int): Last = when (status) {
        200, 204, 304 -> Last.OK
        401 -> Last.SIGNED_OUT
        403 -> Last.NOT_ENABLED
        404 -> Last.OFF
        429 -> Last.LIMITED
        else -> Last.FAILED
    }

    /**
     * Pure: after the car's claim ("picked_up") came back with [status], is this trip version handled? Yes when the
     * claim worked (2xx) or the server said no for good (409: another car took it, or it changed: the next poll sees
     * the new version; 404: the trip was deleted). A 429, 5xx or no answer leaves it unseen, so the next poll tries again.
     */
    fun claimSettled(status: Int): Boolean = status in 200..299 || status == 409 || status == 404

    /** Pure: a server error can come after the claim was stored (the database answered too late), so it may have worked. */
    fun claimUnsure(status: Int): Boolean = status >= 500

    /**
     * Pure: the car's claim on [claimed] got no answer; [now] is the trip on the server and [takenBy] the device that
     * took it: did the claim go through? The next version, taken by a car and not started by one yet.
     */
    fun claimWentThrough(claimed: PhoneTrip, now: PhoneTrip, takenBy: String?): Boolean =
        now.id == claimed.id && now.version == claimed.version + 1 && now.status == "picked_up" && takenBy == PhoneTripPoll.DEVICE

    /** Pure: the version number in an ETag "<id>.<version>" (null if it isn't one). */
    fun etagVersion(etag: String): Int? = etag.substringAfterLast('.', "").toIntOrNull()

    /** Pure: the newer of two ETags of the same trip (by version; [a] when they can't be compared). */
    fun newerEtag(a: String, b: String?): String {
        if (b == null) return a
        val va = etagVersion(a) ?: return a
        val vb = etagVersion(b) ?: return a
        return if (vb > va) b else a
    }

    /** Pure: a trip status the server will never move on from (nothing more to report). */
    fun finalStatus(status: String?): Boolean = status == "done" || status == "dismissed" || status == "replaced"

    /** What the car does with a trip that just came in. */
    enum class Action {
        /** Nothing running: plan it and start guiding. */
        START,
        /** A trip (or a preview) is on screen: replace it, with Undo for a few seconds. */
        REPLACE,
        /** This version is the one already running or already handled: nothing to do. */
        IGNORE,
    }

    /**
     * Pure: the owner's rule is "auto always": a new trip from the phone starts by itself, replacing whatever runs.
     * [busy]: a trip is guiding or being planned or previewed. [runningEtag]: the phone trip running now, if any;
     * [seenEtag]: the last trip version the car took. An edited trip (same id, newer version) is a new version and
     * replaces the old one.
     */
    fun decide(trip: PhoneTrip, busy: Boolean, runningEtag: String?, seenEtag: String?): Action = when {
        trip.etag == runningEtag || trip.etag == seenEtag -> Action.IGNORE
        busy -> Action.REPLACE
        else -> Action.START
    }

    /**
     * Pure: the stops still ahead when the car starts the trip from [lat]/[lon]. A stop is behind the car (dropped)
     * when the car is already [PASSED_MARGIN_M] nearer the destination than the stop is; only from the front of the
     * list, so a stop after one still ahead is always kept. A stop may be the other way on purpose (a charger near
     * home first): with the trip's start known ([origin]), the car must also be that far off the way from the start (or
     * the stop before) to the stop, so nothing is dropped at the start.
     */
    fun <T> dropPassedStops(lat: Double, lon: Double, stops: List<T>, dest: PhonePlace, origin: PhonePlace? = null, at: (T) -> Pair<Double, Double>): List<T> {
        val carToDest = NavGeo.distanceM(lat, lon, dest.lat, dest.lon)
        var k = 0
        var from = origin?.let { it.lat to it.lon }
        while (k < stops.size) {
            val (sl, so) = at(stops[k])
            val stopToDest = NavGeo.distanceM(sl, so, dest.lat, dest.lon)
            if (carToDest >= stopToDest - PASSED_MARGIN_M) break
            // the extra way over the car's position: there and back, so twice the margin
            val extra = from?.let { (fl, fo) ->
                NavGeo.distanceM(fl, fo, lat, lon) + NavGeo.distanceM(lat, lon, sl, so) - NavGeo.distanceM(fl, fo, sl, so) }
            if (extra != null && extra <= 2 * PASSED_MARGIN_M) break
            if (from != null) from = sl to so
            k++
        }
        return stops.drop(k)
    }

    /** Pure: the car is more than [FAR_FROM_START_M] from the trip's start (null start: from the car, never far). */
    fun farFromStart(lat: Double, lon: Double, origin: PhonePlace?): Boolean =
        origin != null && NavGeo.distanceM(lat, lon, origin.lat, origin.lon) > FAR_FROM_START_M

    /**
     * Pure: the Eco route through the owner's stops is used only when it takes at most EcoRule's allowance longer
     * than the fastest through the same stops (20 %, at least 10 min: the route-time fix), else the fastest.
     */
    fun useEco(ecoMin: Double, fastestMin: Double): Boolean =
        !ecoMin.isFinite() || !fastestMin.isFinite() ||
            ecoMin - fastestMin <= org.oceanlive.nova.nav.energy.EcoRule.extraAllowanceMin(fastestMin)

    /** The note when the car starts somewhere else than the trip's start. */
    fun farNote(origin: PhonePlace): String = "Starting from where you are, not ${origin.name}."

    /**
     * One stop's battery plan: [arrivePct] the expected arrival % (mean consumption), [chargeToPct] what to charge to,
     * [short]: even 100 % would not be enough for the next leg at cautious consumption.
     */
    data class Target(val arrivePct: Double, val chargeToPct: Double, val short: Boolean)

    /**
     * Pure: how far to charge at each of the owner's stops, so the car reaches the next stop with [stopMinPct] and the
     * destination with [reservePct], judged at cautious consumption ([cautiousFactor] times the mean, as the car's
     * planner does), rounded up to a whole percent, never below the arrival % and never over 100. [stopKm]: each
     * stop's km along the route; [energyBetween]: mean kWh between two km marks. The arrival % assumes each earlier
     * stop charged to its target.
     */
    fun chargeTargets(startPct: Double, stopKm: List<Double>, totalKm: Double, usableKwh: Double, cautiousFactor: Double,
                      stopMinPct: Double, reservePct: Double, energyBetween: (Double, Double) -> Double): List<Target> {
        fun pct(kwh: Double) = if (usableKwh > 0) kwh / usableKwh * 100.0 else 0.0
        val f = max(1.0, cautiousFactor)
        val out = ArrayList<Target>()
        var soc = startPct; var prev = 0.0
        for ((k, km) in stopKm.withIndex()) {
            val arrive = soc - pct(energyBetween(prev, km))
            val nextKm = stopKm.getOrNull(k + 1) ?: totalKm
            val floor = if (k + 1 < stopKm.size) stopMinPct else reservePct
            val need = floor + pct(energyBetween(km, nextKm)) * f
            val target = ceil(need - 1e-9)
            val chargeTo = max(arrive, target).coerceAtMost(100.0)
            out.add(Target(arrive, chargeTo, target > 100.0))
            soc = chargeTo; prev = km
        }
        return out
    }
}
