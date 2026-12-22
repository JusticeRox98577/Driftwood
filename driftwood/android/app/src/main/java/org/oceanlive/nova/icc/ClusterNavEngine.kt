package org.oceanlive.nova.icc

import org.oceanlive.nova.nav.guide.ClusterTurn

/** What one cluster transaction did. The transport never throws: everything is one of these. */
sealed class ClusterSendResult {
    /** transact() returned true and the reply carried no exception. */
    object Ok : ClusterSendResult()
    /** No `clusterproxyservice` (missing, or the lookup failed). */
    object NoService : ClusterSendResult()
    /** transact() returned false, or a RemoteException / DeadObjectException. The cached binder is dropped. */
    data class Failed(val why: String) : ClusterSendResult()
    /** The reply carried an exception (the receiver refused the event): its class name. */
    data class Refused(val exception: String) : ClusterSendResult()
}

/** The one thing that talks to the car: sends one event (event 1026 through transaction 4) and reports the result. */
fun interface ClusterTransport {
    fun send(values: Map<String, ClusterEvent.Value>): ClusterSendResult
}

/** The status line in Settings, Driver display. */
enum class ClusterNavStatus(val line: String) {
    OFF("Off"),
    READY("Shows while a Driftwood trip is guiding"),
    SHOWING("Showing Driftwood's directions"),
    WAITING_OTHER("Waiting: another app is guiding"),
    NOT_AVAILABLE("Not available on this car (no cluster service)"),
    LOOKING("Looking for the driver display"),
    NOT_TAKEN("The driver display did not take the last update"),
}

/**
 * Who else may be guiding on the cluster (docs/icc-cluster-nav.md §7). Pure. CarPlay (CoastPlay) and the car's own
 * navigation come first, Google Maps / Waze on the head unit too: Nova shows its turn only while none of them guides.
 */
object ClusterOwners {
    /** CarAppFocusManager's NAVIGATION app type. Nova never requests it, so when it is active someone else holds it. */
    const val APP_FOCUS_NAVIGATION = 1

    fun otherGuiding(externalApp: Boolean, activeFocusTypes: IntArray?, coastPlayUp: Boolean): Boolean =
        externalApp || otherWriting(activeFocusTypes, coastPlayUp)

    /**
     * The sources that write their own turn to the cluster (CoastPlay, the car's navigation through CarService): Nova
     * yields to them without a clear. Google Maps / Waze never write there, so for them Nova clears its own turn.
     */
    fun otherWriting(activeFocusTypes: IntArray?, coastPlayUp: Boolean): Boolean =
        coastPlayUp || (activeFocusTypes?.contains(APP_FOCUS_NAVIGATION) == true)
}

/**
 * The send, update and clear rules (docs/icc-cluster-nav.md §6 to §8) as a single-threaded state machine. Pure: the
 * time comes in ([now] = SystemClock.elapsedRealtime), the transport is injected, and [pump] says when to run again.
 * [IccClusterNav] runs it on its own thread.
 *
 * - Full snapshots only; a snapshot is sent when it differs from the last one sent successfully, at most one
 *   transaction per [MIN_GAP_MS], and again every [REFRESH_MS] while Nova owns the cluster and fixes keep coming.
 * - Clears only what Nova put there ([up]) and never while another source guides.
 * - Yields at once to another source and comes back with a full snapshot when it ends: without a clear to a source
 *   that writes its own turn (CoastPlay, the car's navigation), with a clear to one that doesn't (Maps / Waze).
 * - Snapshots carry the trip they belong to: a late fix of a trip that has ended is ignored.
 * - While rerouting nothing is sent; after [HOLD_MAX_MS] the old turn is cleared.
 * - Failures back off 1 s, 2 s, 4 s … 60 s; [MAX_REFUSALS] refusals in a row stop it for the rest of the trip.
 */
class ClusterNavEngine(
    private val transport: ClusterTransport,
    private val log: (String) -> Unit = {},
    /** Nova's belief that its turn is on the cluster changed (persisted as iccClusterNavUp). */
    private val onUp: (Boolean) -> Unit = {},
    /** A transaction failed (true) or succeeded after failing (false): the persisted last-failure mark. */
    private val onFailureMark: (Boolean) -> Unit = {},
) {
    sealed class Decision {
        data class Send(val turn: ClusterTurn) : Decision()
        object Clear : Decision()
        data class Wait(val ms: Long) : Decision()
        object Idle : Decision()
    }

    var enabled = true
        private set
    /** A Nova trip is guiding (or has just arrived) and offering snapshots. */
    var guiding = false
        private set
    private var wanted: ClusterTurn? = null
    /** After a reroute: the snapshot in hand is the old route's; wait for the next offer. */
    private var needOffer = false
    private var lastFixAt = Long.MIN_VALUE / 4
    private var holdSince: Long? = null
    /** Another source writes its own turn to the cluster (CoastPlay, the car's navigation). */
    var otherWriting = false
        private set
    /** Another source guides on the head unit without writing to the cluster (Google Maps, Waze). */
    var otherNotWriting = false
        private set
    /** Someone else is guiding: Nova shows nothing of its own. */
    val otherGuiding: Boolean get() = otherWriting || otherNotWriting
    /** The trip being (or last) guided, and the newest trip that has ended. */
    private var trip = 0L
    private var endedTrip = Long.MIN_VALUE
    /** Nova believes its turn is on the cluster. */
    var up = false
        private set
    var lastSent: ClusterTurn? = null
        private set
    private var lastSentAt = Long.MIN_VALUE / 4
    private var lastTxAt = Long.MIN_VALUE / 4
    /** Send the snapshot even if it equals the last one (route installed, another source ended, switched on). */
    private var force = false

    private var failures = 0
    private var refusals = 0
    private var retryAt = Long.MIN_VALUE / 4
    var disabledForTrip = false
        private set
    private var clearGaveUp = false
    private var clearFailures = 0
    private var serviceMissing = false
    private var nextLookupAt = Long.MIN_VALUE / 4
    private var serviceSeenThisTrip = false
    private var lookedUpThisTrip = false
    private var noServiceLogged = false
    var notAvailable = false
        private set
    /** The last transaction failed and none has succeeded since (also from before a restart). */
    var failedSinceOk = false
        private set
    /** Transactions made, for tests and diagnostics. */
    var transactions = 0
        private set

    // ------------------------------------------------------------------ inputs

    /**
     * A new snapshot for the Nova trip that is guiding (one per GPS fix); null: nothing to show (arrived). [trip]: the
     * trip it belongs to (default: the one guiding, or a new one); a trip that has ended can't start again.
     */
    fun offer(turn: ClusterTurn?, now: Long, trip: Long = if (guiding) this.trip else maxOf(this.trip, endedTrip) + 1) {
        if (trip <= endedTrip) return                 // a late fix of a trip that has ended: its turn stays cleared
        if (!guiding) startTrip()
        if (trip > this.trip) this.trip = trip
        lastFixAt = now
        wanted = turn
        needOffer = false
    }

    /** The trip ended (End, "stop navigation", the arrived timer): clear what Nova showed. [trip]: which one. */
    fun tripEnded(trip: Long = this.trip) {
        if (trip > endedTrip) endedTrip = trip
        if (guiding && trip < this.trip) return       // an older trip: a newer one has already taken over
        if (guiding) {
            if (lookedUpThisTrip) notAvailable = !serviceSeenThisTrip
            if (noServiceLogged && !serviceSeenThisTrip) log("no cluster service during this trip")
        }
        guiding = false
        wanted = null
        holdSince = null
        // stopped for the trip after refusals: the trip is over, so one clear may be tried (the next trip tries again)
        disabledForTrip = false
        needOffer = false
        force = false
    }

    /** A new route replaced the one guided on (a new trip taking over without a gap): send it in full at once. */
    fun routeChanged() { force = true }

    /** Rerouting started ([on]) or the new route is in (or the reroute failed): nothing is sent meanwhile. */
    fun hold(on: Boolean, now: Long) {
        if (on) { if (holdSince == null) holdSince = now; return }
        if (holdSince == null) return
        holdSince = null
        needOffer = true
        force = true
    }

    fun setEnabled(on: Boolean) {
        if (on == enabled) return
        enabled = on
        clearGaveUp = false; clearFailures = 0
        if (on) force = true
    }

    /** Another source that writes to the cluster (CarPlay, the car's navigation) is guiding, or not. */
    fun setOtherGuiding(on: Boolean) = setOthers(writing = on, notWriting = otherNotWriting)

    /**
     * Who else is guiding. [writing] (CoastPlay, the car's navigation): Nova stops at once without a clear, because
     * their turn is on screen now. [notWriting] (Maps / Waze on the head unit, which never write to the cluster): Nova
     * stops and clears its own turn, which would otherwise stay there frozen.
     */
    fun setOthers(writing: Boolean, notWriting: Boolean) {
        if (writing == otherWriting && notWriting == otherNotWriting) return
        val wasOther = otherGuiding
        otherWriting = writing
        otherNotWriting = notWriting
        if (writing) {
            if (up) log("another source is guiding on the driver display: yielding it")
            setUp(false)
            lastSent = null
        }
        if (otherGuiding && !wasOther) {
            if (!writing) log("another app is guiding on the head unit: clearing Nova's turn")
        } else if (!otherGuiding && wasOther) {
            log("the other source stopped guiding")
            force = true
        }
    }

    /** At app start: Nova's turn was left on the cluster by a process that died ([persistedUp]); clear it if no trip runs. */
    fun restore(persistedUp: Boolean, failedBefore: Boolean) {
        // another source guiding now: its turn is on screen, Nova's is gone (no clear)
        if (persistedUp) { if (otherWriting) onUp(false) else up = true }
        if (failedBefore) failedSinceOk = true
    }

    // ------------------------------------------------------------------ the worker

    /**
     * Does what is due now (at most one transaction, the rate limit sees to that) and returns how long until the
     * next run, or null when nothing is due until an input changes.
     */
    fun pump(now: Long): Long? {
        var d = decide(now)
        if (d is Decision.Send || d is Decision.Clear) {
            execute(d, now)
            d = decide(now)
        }
        return when (d) {
            is Decision.Wait -> maxOf(1L, d.ms)
            else -> null       // (a second transaction in the same run can't be due: the gap rules it out)
        }
    }

    /** What is due at [now]. Pure apart from reading the state. */
    fun decide(now: Long): Decision {
        if (otherWriting || disabledForTrip) return Decision.Idle
        val holdExpired = holdSince?.let { now - it >= HOLD_MAX_MS } == true
        val nothingToShow = wanted == null && !needOffer
        val clearWanted = up && !clearGaveUp && (!enabled || !guiding || nothingToShow || holdExpired || otherNotWriting)
        if (clearWanted) return gated(now, Decision.Clear)
        // (expired and still up: the clear was given up, so nothing is due until something changes)
        holdSince?.let { h -> return if (up && !holdExpired) Decision.Wait(h + HOLD_MAX_MS - now) else Decision.Idle }
        val w = wanted
        if (!enabled || !guiding || w == null || needOffer || otherNotWriting) return Decision.Idle
        val fixFresh = now - lastFixAt < GPS_STALE_MS
        val changed = force || w != lastSent
        val refreshDue = up && fixFresh && now - lastSentAt >= REFRESH_MS
        if (changed || refreshDue) {
            if (serviceMissing && now < nextLookupAt) return Decision.Wait(nextLookupAt - now)
            return gated(now, Decision.Send(w))
        }
        if (up && fixFresh) return Decision.Wait(lastSentAt + REFRESH_MS - now)
        return Decision.Idle
    }

    private fun gated(now: Long, d: Decision): Decision {
        val at = maxOf(lastTxAt + MIN_GAP_MS, retryAt)
        return if (now < at) Decision.Wait(at - now) else d
    }

    private fun execute(d: Decision, now: Long) {
        val clear = d is Decision.Clear
        val values = if (d is Decision.Send) ClusterEvent.snapshot(d.turn) else ClusterEvent.clear()
        if (guiding) lookedUpThisTrip = true
        val r = try { transport.send(values) } catch (e: Throwable) { ClusterSendResult.Failed(e.javaClass.simpleName) }
        lastTxAt = now
        transactions++
        when (r) {
            ClusterSendResult.Ok -> {
                if (failures > 0) log("the driver display took an update again")
                failures = 0; refusals = 0; clearFailures = 0; retryAt = Long.MIN_VALUE / 4
                clearGaveUp = false                               // the display answers again: a clear may be tried again
                serviceMissing = false; serviceSeenThisTrip = true; notAvailable = false
                if (failedSinceOk) { failedSinceOk = false; onFailureMark(false) }
                if (clear) {
                    lastSent = null
                    setUp(false)
                } else {
                    lastSent = (d as Decision.Send).turn
                    lastSentAt = now
                    force = false
                    setUp(true)
                }
            }
            ClusterSendResult.NoService -> {
                serviceMissing = true
                nextLookupAt = now + LOOKUP_EVERY_MS
                if (clear) { lastSent = null; setUp(false) }      // no renderer: nothing of Nova's is shown
                else if (!noServiceLogged) { noServiceLogged = true; log("no cluster service") }
            }
            is ClusterSendResult.Failed, is ClusterSendResult.Refused -> {
                serviceSeenThisTrip = serviceSeenThisTrip || guiding
                failures++
                if (r is ClusterSendResult.Refused) refusals++ else refusals = 0
                retryAt = now + backoffMs(failures)
                if (!failedSinceOk) { failedSinceOk = true; onFailureMark(true) }
                if (failures == 1) log("cluster update failed: ${(r as? ClusterSendResult.Failed)?.why ?: (r as ClusterSendResult.Refused).exception}")
                if (refusals >= MAX_REFUSALS && !clear) {
                    disabledForTrip = true
                    log("the driver display refused $refusals updates in a row (${(r as ClusterSendResult.Refused).exception}): stopped for this trip")
                }
                if (clear) clearFailures++ else clearFailures = 0
                if (clear && clearFailures >= MAX_REFUSALS) {
                    clearGaveUp = true
                    log("couldn't clear the driver display")
                }
            }
        }
    }

    private fun setUp(v: Boolean) {
        if (up == v) return
        up = v
        onUp(v)
    }

    private fun startTrip() {
        guiding = true
        disabledForTrip = false
        refusals = 0; failures = 0; retryAt = Long.MIN_VALUE / 4
        serviceMissing = false; nextLookupAt = Long.MIN_VALUE / 4
        serviceSeenThisTrip = false; lookedUpThisTrip = false; noServiceLogged = false
        clearGaveUp = false; clearFailures = 0
        force = true
    }

    /** The line for Settings. */
    fun status(): ClusterNavStatus = when {
        !enabled -> ClusterNavStatus.OFF
        guiding && otherGuiding -> ClusterNavStatus.WAITING_OTHER
        disabledForTrip -> ClusterNavStatus.NOT_TAKEN
        guiding && up && !failedSinceOk -> ClusterNavStatus.SHOWING
        failedSinceOk -> ClusterNavStatus.NOT_TAKEN
        guiding && serviceMissing && !serviceSeenThisTrip -> ClusterNavStatus.LOOKING
        notAvailable -> ClusterNavStatus.NOT_AVAILABLE
        else -> ClusterNavStatus.READY
    }

    companion object {
        const val MIN_GAP_MS = 1_000L
        const val REFRESH_MS = 10_000L
        const val HOLD_MAX_MS = 15_000L
        const val GPS_STALE_MS = 30_000L
        const val LOOKUP_EVERY_MS = 30_000L
        const val MAX_BACKOFF_MS = 60_000L
        const val MAX_REFUSALS = 5

        /** 1 s, 2 s, 4 s … up to 60 s after the [failures]th failure in a row. */
        fun backoffMs(failures: Int): Long =
            if (failures <= 0) 0L else minOf(MAX_BACKOFF_MS, 1_000L shl minOf(failures - 1, 16))
    }
}
