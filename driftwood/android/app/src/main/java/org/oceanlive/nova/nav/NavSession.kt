package org.oceanlive.nova.nav

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import org.oceanlive.nova.cluster.ClusterConfig
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.nav.guide.Fix
import org.oceanlive.nova.nav.guide.Guidance
import org.oceanlive.nova.nav.guide.GuidanceState
import org.oceanlive.nova.nav.guide.NavFormat
import org.oceanlive.nova.nav.guide.NavRoute
import org.oceanlive.nova.nav.guide.PromptScheduler
import org.oceanlive.nova.nav.guide.RerouteGate
import org.oceanlive.nova.nav.energy.ChargeStop
import org.oceanlive.nova.nav.energy.ChargeStops
import org.oceanlive.nova.nav.energy.LiveArrival
import org.oceanlive.nova.nav.energy.ReserveLevel
import org.oceanlive.nova.nav.energy.ReserveRule
import org.oceanlive.nova.nav.energy.TripEnergy
import org.oceanlive.nova.route.RouteProfile
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/**
 * The battery while guiding: the estimate at the next charging stop ([stopName]) or at the destination, the
 * destination's after the stops' charging ([destPct]), and the reserve warning.
 */
data class LiveEnergy(
    val arrivalPct: Double,
    val stopName: String?,
    val destPct: Double,
    val level: ReserveLevel,
    val warning: String?,
)

/** Where a trip is. */
enum class NavPhase { IDLE, PLANNING, PREVIEW, GUIDING, ARRIVED }

/** Everything the Navigate screen draws. One value, replaced at most once per GPS fix. */
data class NavUi(
    val phase: NavPhase = NavPhase.IDLE,
    val destination: NavPlace? = null,
    val route: NavRoute? = null,
    /** Goes up with every new route (the map redraws the line only then). */
    val routeRev: Int = 0,
    val guidance: GuidanceState? = null,
    val error: String? = null,
    val signInNeeded: Boolean = false,
    val rerouting: Boolean = false,
    /** A short line under the banner ("No connection: keep following the road"). */
    val notice: String? = null,
    val muted: Boolean = false,
    /** The copilot's offer: the same destination in the installed maps app (label, then the geo: link). */
    val external: Pair<String, String>? = null,
    /** A voice request's preview starts by itself at this time (elapsedRealtime), unless Cancel is tapped. */
    val autoStartAt: Long? = null,
    /** A new destination is being planned while the current trip keeps guiding. */
    val replanning: Boolean = false,
    /** Another navigation app (Google Maps, Waze) is guiding, so Nova's voice is quiet. */
    val voiceBlocked: Boolean = false,
    /** The preview's routes (Fastest, and Eco when it saves enough battery) and the one picked; [route] is that one's. */
    val options: List<RouteOption> = emptyList(),
    val selected: Int = 0,
    /** Charging stops are being planned for the preview's routes. */
    val findingStops: Boolean = false,
    /** While guiding: the reserve setting and the charging stops of the trip. */
    val reservePct: Double = 15.0,
    val stops: List<ChargeStop> = emptyList(),
    /** While guiding: the live battery estimate, and the charging stop card (the stop, and whether the car is there). */
    val energy: LiveEnergy? = null,
    val chargeCard: Pair<ChargeStop, Boolean>? = null,
    /** While guiding: charging minutes still to come (the stops ahead, and what's left at the one the car is at). */
    val chargeMinLeft: Double = 0.0,
    /** Planning stopped for want of a position: why (the screen shows the matching message and button). */
    val gps: GpsState? = null,
    /** Planning is waiting for a GPS fix: for how long so far (the screen shows "Getting a GPS fix… 12 s"). */
    val gpsWaitMs: Long? = null,
    /** The route starts at the last-known position, not a fix of just now. */
    val approxStart: Boolean = false,
    /** The trip came from the phone (its id on the server): its charging stops are the owner's, never swapped. */
    val phoneTripId: String? = null,
    /** The charging stops are fixed (a trip from the phone): the car's own charger search doesn't run. */
    val fixedStops: Boolean = false,
    /** "New trip from your phone", with Undo until [PhoneNote.untilMs]. */
    val phoneNote: PhoneNote? = null,
)

/** The short note when a trip from the phone started by itself: Undo puts back what ran before, until [untilMs] (elapsedRealtime). */
data class PhoneNote(val text: String, val untilMs: Long)

/** Where planning starts: the position (null: none, [state] says why) and whether it's only the last-known one. */
internal data class StartFix(val loc: android.location.Location?, val approximate: Boolean, val state: GpsState)

/** One fix's battery result: the live estimate, the charging-stop card, and the charging minutes still to come. */
private data class EnergyStep(val energy: LiveEnergy?, val card: Pair<ChargeStop, Boolean>?, val chargeMinLeft: Double)

/**
 * The one owner of a Nova trip, app-wide (NovaApp is composed twice: the main screen and the driving overlay, so no
 * trip state lives in Compose). Plans through the gateway ([NavApi]), runs the pure engine ([Guidance],
 * [PromptScheduler]) on one background thread once per fix, speaks through Nova's voice ([VoiceTts] via [say]),
 * reroutes when the car leaves the route (at most every 10 s), and hands the next turn to the cluster.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object NavSession {
    private val _ui = MutableStateFlow(NavUi())
    val ui: StateFlow<NavUi> = _ui.asStateFlow()

    /** For the screenshot tests: the screen's state without a trip running. */
    internal fun setForPreview(ui: NavUi) { _ui.value = ui }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** Guidance runs here: one fix at a time, no locks. */
    private val engineThread = Dispatchers.Default.limitedParallelism(1)

    private var app: Context? = null
    private var guidance: Guidance? = null
    private var prompts: PromptScheduler? = null
    private val gate = RerouteGate()
    @Volatile private var planJob: Job? = null
    @Volatile private var rerouteJob: Job? = null
    @Volatile private var arrivedJob: Job? = null
    /** The trip the driver display's snapshots belong to (a late fix of an ended trip must not show its turn again). */
    private val clusterTripSeq = java.util.concurrent.atomic.AtomicLong(0)
    @Volatile private var clusterTrip = 0L
    @Volatile private var autoStartJob: Job? = null
    private var announcedReroute = false
    @Volatile private var stopsJob: Job? = null
    /** Goes up with every plan: a late charging-stop answer for an older plan is dropped. */
    private val planSeq = AtomicInteger()
    /** The battery inputs of the last plan (fit, reserve, stop minimum), and the guided trip's estimate. */
    @Volatile private var planInputs: EnergyInputs? = null
    /** On [engineThread]: the trip's charging stops, its live estimate, the gateway profile for reroutes. */
    private var stops: List<ChargeStop> = emptyList()
    private var live: LiveArrival? = null
    @Volatile private var apiProfile: String = NavApi.PROFILE_FASTEST
    private var liveLevel = ReserveLevel.OK
    /** The destination's level (with hysteresis too, so the warning line and colour don't flicker). */
    private var destLevel = ReserveLevel.OK
    /** What the live warning is about: a stop's [ChargeStop.key], or "dest". Keys survive reroutes. */
    private var liveTargetKey: String? = null
    private var spokenLevel = ReserveLevel.OK
    private var spokenKey: String? = null
    /** Stop keys: announced on arrival, arrived at (a reroute doesn't go back there), charged to the target. */
    private val announcedStops = HashSet<String>()
    private val visitedStops = HashSet<String>()
    private val doneStops = HashSet<String>()
    /** The stop the car is at, kept (also across a reroute in the charger's car park) until charged or driven away. */
    private var currentStop: ChargeStop? = null
    /** Where the trip's battery % comes from (TripEnergy.SOC_*): one source per trip, a switch restarts the measurement. */
    private var socSource = 0
    /** The notice the reroute code put up (the next good fix clears only that one, not a planning error). */
    @Volatile private var rerouteNotice: String? = null

    /** A trip from the phone as the server knows it: its id and the ETag of its current version. */
    private class PhoneRef(val id: String, @Volatile var etag: String)
    /** What ran before a phone trip took over, for Undo: a guided trip (destination, profile, stops ahead) or nothing. */
    private data class Previous(val dest: NavPlace, val apiProfile: String, val stops: List<NavEnergy.FixedVia>, val phone: PhoneRef?)
    private class Undo(val newRef: PhoneRef, val previous: Previous?)
    /** The phone trip planned or guiding now (status goes back to the server), and the Undo on offer. */
    @Volatile private var phoneRef: PhoneRef? = null
    @Volatile private var undo: Undo? = null
    @Volatile private var undoJob: Job? = null
    /**
     * Held while a phone trip changes hands (a plan's hand-over, a new phone trip, Undo, the driver's own plan): Undo on
     * the main thread and a plan finishing on a worker thread can't interleave, so Undo either sees the new trip landed
     * or stops it before it lands.
     */
    private val phoneLock = Any()
    /** The phone trip being planned now, until its route lands (a trip superseded before that is told to the server). */
    @Volatile private var planningRef: PhoneRef? = null
    /** Undo puts back a phone trip that already started: superseded before it lands, it is "done", not "dismissed". */
    @Volatile private var planningRestores = false

    /** The phone trip still being planned is dropped (another trip takes its place): the server is told. */
    private fun dropPlanning(c: Context, exceptId: String? = null) {
        val p = planningRef ?: return
        planningRef = null
        if (p === phoneRef || p.id == exceptId) return
        org.oceanlive.nova.nav.phone.PhoneTripPoll.report(c, p.id, p.etag, if (planningRestores) "done" else "dismissed")
    }

    fun imperial(): Boolean = ClusterConfig.settings.value.units == Units.MI

    /**
     * Plans a route to [place] (or to free text [query]) from the car's position and shows the preview. While a trip
     * is guiding, it keeps guiding until the new route is there (a failed plan leaves it running). [autoStart]: a
     * voice request, so the preview starts by itself after a few seconds (no tap needed while driving).
     */
    fun plan(context: Context, place: NavPlace?, query: String? = null, external: Pair<String, String>? = null, autoStart: Boolean = false) {
        val c = context.applicationContext; app = c
        lastPlan = Triple(place, query, external)
        synchronized(phoneLock) {
            planJob?.cancel(); cancelAutoStart()
            // the driver's own trip: an Undo still on offer for a phone trip is over (it must not wipe this one)
            dropPlanning(c)
            settleUndo(c)
            undoJob?.cancel(); undoJob = null
            _ui.update { if (it.phoneNote != null) it.copy(phoneNote = null) else it }
        }
        if (!NavApi.signedIn(c)) {
            if (_ui.value.phase == NavPhase.GUIDING) { _ui.update { it.copy(notice = NavApi.SIGN_IN) }; return }
            _ui.update { NavUi(error = NavApi.SIGN_IN, signInNeeded = true, muted = it.muted, external = external) }
            return
        }
        // the old trip's 90 s "arrived" timer must not end the new one
        if (_ui.value.phase == NavPhase.ARRIVED) end(c, quiet = true)
        val replacing = _ui.value.phase == NavPhase.GUIDING
        if (replacing) _ui.update { it.copy(replanning = true) }
        else _ui.update { NavUi(phase = NavPhase.PLANNING, destination = place ?: query?.let { NavPlace(it, "", Double.NaN, Double.NaN) },
            muted = it.muted, external = external, routeRev = it.routeRev) }
        NavLocation.acquire(c, "plan")
        planJob = scope.launch {
            try {
                runCatching { ClusterConfig.load(c) }   // the car's units (km or mi) for the route's sentences
                val start = waitForPosition(c, showWait = !replacing)
                val here = start.loc
                if (here == null) {
                    fail(c, replacing, GpsStatus.message(start.state) ?: "Waiting for GPS. Try again in a moment.")
                    if (!(replacing && _ui.value.phase == NavPhase.GUIDING)) _ui.update { it.copy(gps = start.state, gpsWaitMs = null) }
                    return@launch
                }
                val heading = if (here.hasBearing() && here.hasSpeed() && here.speed > 2f) here.bearing.toDouble() else null
                val seq = planSeq.incrementAndGet()
                val inp0 = withContext(Dispatchers.IO) { NavEnergy.inputs(c) }
                // (the inputs come back with the forecast along the trip: the live estimate and the stops use it too)
                val (opts, _, inp) = NavEnergy.plan(c, here.latitude, here.longitude, heading, place, query, imperial(), inp0)
                val r = opts.first().route
                val dest = place ?: NavPlace(r.destinationName ?: query.orEmpty(), "", r.lat.last(), r.lon.last())
                planInputs = inp
                val finding = opts.any { it.needsCharging }
                // the new route is here: only now does the old trip make way, and the new one starts at once (no
                // preview and no gap in guidance while the car is moving)
                val handOver = replacing && _ui.value.phase == NavPhase.GUIDING
                if (handOver) end(c, quiet = true, handOver = true)
                finishPhone(c, "done")                  // a trip from the phone made way for this one
                val at = if (autoStart && !handOver) SystemClock.elapsedRealtime() + AUTO_START_MS else null
                _ui.update { NavUi(phase = NavPhase.PREVIEW, route = r, destination = dest, routeRev = it.routeRev + 1,
                    muted = it.muted, external = external, autoStartAt = at, options = opts, findingStops = finding,
                    reservePct = inp.reservePct, approxStart = start.approximate) }
                if (finding) findStops(c, seq, dest, here.latitude, here.longitude, heading, inp)
                if (handOver) start(c)
                else if (at != null) {
                    autoStartJob = scope.launch {
                        delay(AUTO_START_MS)
                        // a trip that needs charging waits (a little) for its stops, so it starts on the route through them
                        var waited = 0L
                        while (_ui.value.findingStops && waited < STOPS_WAIT_MS) { delay(500); waited += 500 }
                        val u = _ui.value
                        if (u.phase == NavPhase.PREVIEW && planSeq.get() == seq && u.autoStartAt != null) start(c)
                    }
                }
            } catch (e: NavApi.NavError) {
                fail(c, replacing, e.message ?: "Couldn't plan the route.", e.signIn)
            } catch (e: java.io.IOException) {
                fail(c, replacing, "No connection to the map service.")
            } finally {
                NavLocation.release(c, "plan")
                // (a newer plan may have taken over: its own flag stays)
                if (replacing && planJob === kotlin.coroutines.coroutineContext[Job]) _ui.update { it.copy(replanning = false) }
            }
        }
    }

    /** A failed plan: back to the search, or, when a trip is still guiding, a notice and the trip goes on. */
    private fun fail(c: Context, replacing: Boolean, msg: String, signIn: Boolean = false) {
        if (replacing && _ui.value.phase == NavPhase.GUIDING) {
            val line = "New route failed: $msg"
            _ui.update { it.copy(notice = line, replanning = false) }
            say(c, "Couldn't plan the new route. Continuing the current one.")
            return
        }
        fail(msg, signIn)
    }

    private fun cancelAutoStart() {
        autoStartJob?.cancel(); autoStartJob = null
        if (_ui.value.autoStartAt != null) _ui.update { it.copy(autoStartAt = null) }
    }

    /**
     * Plans the charging stops of the preview's routes that need them (the route planner picks the chargers, the
     * gateway routes through them), then shows them; a trip started meanwhile switches to the route through its stops.
     */
    private fun findStops(c: Context, seq: Int, dest: NavPlace, lat: Double, lon: Double, heading: Double?, inp: EnergyInputs) {
        stopsJob?.cancel()
        stopsJob = scope.launch {
            val opts = _ui.value.options
            val done = opts.map { o ->
                async {
                    if (!o.needsCharging) o
                    else try { NavEnergy.withStops(c, o, dest, lat, lon, heading, imperial(), inp) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { NavEnergy.noPlan(o, "Couldn't plan charging stops: ${(e.message ?: "no connection").trimEnd('.')}.") }
                }
            }.awaitAll().let { NavEnergy.withDelta(it) }   // Eco's line against Fastest, after charging
            if (planSeq.get() != seq) return@launch
            val u = _ui.value
            when (u.phase) {
                NavPhase.PREVIEW -> _ui.update {
                    it.copy(options = done, findingStops = false, route = done.getOrNull(it.selected)?.route ?: it.route, routeRev = it.routeRev + 1)
                }
                NavPhase.GUIDING -> {
                    val o = done.getOrNull(u.selected)
                    _ui.update { it.copy(options = done, findingStops = false) }
                    if (o != null && o.stops.isNotEmpty()) {
                        // the car has moved on since the preview was planned: the route through the stops starts where
                        // it is now (a route from the old start would begin behind the car and reroute at once)
                        val routed = routeFromHere(c, o, dest, inp)
                        if (planSeq.get() != seq || _ui.value.phase != NavPhase.GUIDING) return@launch
                        val (r, prof, st) = routed ?: Triple(o.route, o.profile, o.stops)
                        rerouteJob?.cancel()                    // its answer would drop the stops
                        withContext(engineThread) { install(r, prof, st, keepFactor = true) }
                        org.oceanlive.nova.icc.IccClusterNav.routeChanged()
                        rerouteNotice = null
                        val line = if (st.size == 1) "Charging stop added: ${st[0].name}" else "${st.size} charging stops added, first: ${st[0].name}"
                        _ui.update { it.copy(route = r, routeRev = it.routeRev + 1, stops = st, rerouting = false, notice = line) }
                        clearNoticeLater(line)
                        say(c, if (st.size == 1) "A charging stop was added to the route." else "${st.size} charging stops were added to the route.")
                    } else if (o?.stopsNote != null) {
                        // planning failed after the trip started: say so once (the preview's note isn't on screen now)
                        _ui.update { it.copy(notice = o.stopsNote) }
                        clearNoticeLater(o.stopsNote)
                        say(c, "Couldn't plan charging stops for this trip. Keep an eye on the battery estimate.")
                    }
                }
                else -> _ui.update { it.copy(findingStops = false) }
            }
        }
    }

    /** The route through [o]'s stops from the car's position now; null when there's no fix or the gateway fails. */
    private suspend fun routeFromHere(c: Context, o: RouteOption, dest: NavPlace, inp: EnergyInputs): Triple<NavRoute, RouteProfile?, List<ChargeStop>>? {
        val l = NavLocation.last ?: return null
        val heading = if (l.hasBearing() && l.hasSpeed() && l.speed > 2f) l.bearing.toDouble() else null
        return try {
            val reply = NavApi.routeReply(c, l.latitude, l.longitude, heading, dest, null, imperial(),
                via = o.stops.map { NavPlace(it.name, "", it.lat, it.lon) }, profile = o.apiProfile)
            val r = NavApi.parseRoute(reply)
            val st = o.stops.take(NavApi.MAX_VIA).mapIndexed { k, s -> s.copy(alongM = r.legEndM.getOrElse(k) { Double.NaN }) }
            Triple(r, NavEnergy.profileOf(reply, inp.cruiseCapKmh, inp.speedFactor, NavEnergy.topSpeedOf(o.apiProfile)), st)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { null }
    }

    /** A one-off notice under the banner goes after a few seconds (unless something else replaced it). */
    private fun clearNoticeLater(line: String) {
        scope.launch { delay(NOTICE_MS); _ui.update { if (it.notice == line) it.copy(notice = null) else it } }
    }

    /** The preview's route card tapped: guide on that one (Fastest or Eco). */
    fun choose(i: Int) {
        val u = _ui.value
        if (u.phase != NavPhase.PREVIEW || i !in u.options.indices || i == u.selected) return
        cancelAutoStart()
        _ui.update { it.copy(selected = i, route = it.options[i].route, routeRev = it.routeRev + 1) }
    }

    /**
     * A new route to guide on (start, reroute, stops added): engine, prompts, and the battery estimate on its profile
     * ([keepFactor]: what the estimate learnt about this drive carries over). On [engineThread].
     */
    private fun install(r: NavRoute, profile: RouteProfile?, newStops: List<ChargeStop>, keepFactor: Boolean) {
        guidance = Guidance(r, SystemClock.elapsedRealtime())
        prompts = scheduler(r, announceStart = true)
        gate.succeeded(); announcedReroute = false; repeatedPre = -1
        stops = newStops
        val inp = planInputs
        val prior = if (keepFactor) live?.factor ?: 1.0 else 1.0
        live = if (profile != null && inp != null) LiveArrival(profile, inp.condFor(profile), prior) else null
        // the warning levels are keyed by target (stop or destination), not by route: a reroute doesn't re-arm them
    }

    /**
     * The live battery estimate, the charging-stop card and the charging minutes left, for one fix. On [engineThread].
     * At a stop (arrived, not charged yet) the warning is off: the car is about to charge, and the estimate after it
     * is projected from the stop's target. The stop stays the target until the car has charged or driven away.
     */
    private fun energyStep(c: Context, r: NavRoute, s: GuidanceState, nowMs: Long): EnergyStep {
        val inp = planInputs
        val la = live
        // one battery source per trip: a switch (head unit vs OBD) restarts the measurement instead of reading as a jump
        val reading = NavEnergy.carSocSourced(socSource)
        if (reading != null && socSource != 0 && reading.second != socSource) la?.restartMeasurement()
        if (reading != null) socSource = reading.second
        val soc = reading?.first

        var card = ChargeStops.cardFor(stops.filter { it.key !in doneStops }, s.alongM, soc)
        if (card != null && card.second) { currentStop = card.first; visitedStops.add(card.first.key) }
        currentStop?.let { cur ->
            val away = org.oceanlive.nova.nav.guide.NavGeo.distanceM(s.lat, s.lon, cur.lat, cur.lon) > ChargeStops.HIDE_AFTER_M
            when {
                ChargeStops.charged(cur, soc) -> { doneStops.add(cur.key); currentStop = null; if (card?.first?.key == cur.key) card = null }
                away -> currentStop = null
                card == null || card.first.key != cur.key -> card = cur to true      // a reroute at the charger keeps the card
            }
        }
        val atStop = card?.takeIf { it.second }?.first
        val ahead = ChargeStops.ahead(stops, s.alongM, visitedStops)
        val chargeLeft = ChargeStops.minutesLeft(ahead, atStop, soc, org.oceanlive.nova.route.StopPlanner.STOP_OVERHEAD_MIN)

        var energy: LiveEnergy? = null
        if (la != null && inp != null) {
            val p = la.profile
            fun km(m: Double) = TripEnergy.kmOnProfile(m, r.totalM, p)
            val temp = NavEnergy.carTempC()
            val known = ahead.filter { it.alongM.isFinite() }
            val next = if (atStop != null) null else known.firstOrNull()
            val nowKm = km(s.alongM)
            val nextKm = next?.let { km(it.alongM) }
            val est = la.update(nowKm, soc, temp, s.speedMps * 3.6, nowMs, if (atStop != null) nowKm else nextKm ?: p.totalKm)
            if (est != null) {
                // the destination after the stops: each charged to its target (or more, if the car arrives fuller),
                // then the rest of the way; at a stop, from what it charges to
                var destPct = est.arrivalPct
                var after: Pair<String, Double>? = null
                val chain: Pair<Double, Double>? = when {
                    atStop != null -> nowKm to maxOf(est.socPct, atStop.chargeToPct)
                    next != null && nextKm != null -> nextKm to maxOf(next.chargeToPct, est.arrivalPct)
                    else -> null
                }
                if (chain != null) {
                    var (from, at) = chain
                    for (st in known.filter { next == null || it.alongM > next.alongM }) {
                        val k = km(st.alongM)
                        val arrive = la.project(from, at, k, temp)
                        if (after == null && atStop != null) after = st.name to arrive
                        at = maxOf(st.chargeToPct, arrive); from = k
                    }
                    destPct = la.project(from, at, p.totalKm, temp)
                }
                val key = atStop?.key ?: next?.key ?: "dest"
                if (key != liveTargetKey) { liveTargetKey = key; liveLevel = ReserveLevel.OK; destLevel = ReserveLevel.OK }
                if (key != spokenKey) { spokenKey = key; spokenLevel = ReserveLevel.OK }
                if (atStop != null) {
                    energy = LiveEnergy(after?.second ?: destPct, after?.first, destPct, ReserveLevel.OK, null)
                } else {
                    val threshold = if (next != null) inp.stopMinPct else inp.reservePct
                    liveLevel = ReserveRule.live(liveLevel, est.arrivalPct, threshold)
                    destLevel = if (next != null) ReserveRule.live(destLevel, destPct, inp.reservePct) else liveLevel
                    val warning = ReserveRule.text(liveLevel, est.arrivalPct, threshold, atStop = next != null)
                        ?: ReserveRule.text(destLevel, destPct, inp.reservePct)
                    val worst = if (destLevel.ordinal > liveLevel.ordinal) destLevel else liveLevel
                    if (worst.ordinal > spokenLevel.ordinal) {
                        spokenLevel = worst
                        val toStop = next != null && liveLevel == worst
                        say(c, when {
                            worst == ReserveLevel.CANNOT_REACH -> "The battery may not last to the ${if (toStop) "charging stop" else "destination"}. Consider charging sooner."
                            toStop -> "Battery: arriving at the charging stop below ${Math.round(threshold)} percent."
                            else -> "Battery: arriving below your reserve."
                        })
                    }
                    // the stat's colour is about the % it shows (the next stop's, or the destination's); a destination
                    // warning beyond a stop is in the text line
                    energy = LiveEnergy(est.arrivalPct, next?.name, destPct, liveLevel, warning)
                }
            }
        }
        if (card != null && card.second && announcedStops.add(card.first.key)) {
            val st = card.first
            say(c, "Charging stop. Charge to ${Math.round(st.chargeToPct)} percent, about ${maxOf(1, Math.round(st.minutes))} minutes.")
        }
        return EnergyStep(energy, card, chargeLeft)
    }

    private fun fail(msg: String, signIn: Boolean = false) =
        _ui.update { it.copy(phase = NavPhase.IDLE, route = null, error = msg, signInNeeded = signIn, gps = null, gpsWaitMs = null) }

    /**
     * Where to start the route. A fix of just now at once (one of the last 2 minutes after a moment, when no newer one
     * came: [GpsStatus.startNow]); no location access or location off: at once, so the screen can offer to change it.
     * Otherwise, once [APPROX_AFTER_MS] have gone by, the best last-known position (under 30 min old) as an
     * approximate start, so planning goes on; with none, up to [GpsStatus.FIX_WAIT_MS] for a fix, with progress on
     * screen ([showWait]).
     */
    private suspend fun waitForPosition(c: Context, showWait: Boolean): StartFix {
        val t0 = SystemClock.elapsedRealtime()
        try {
            while (true) {
                val waited = SystemClock.elapsedRealtime() - t0
                val l = GpsStatus.freshest(NavLocation.last, LiveMap.location.value)
                val age = l?.let { GpsStatus.ageMs(it) }
                if (l != null && !GpsStatus.isApproximate(age)) {
                    // (no updates to wait for when Android refused them)
                    if (GpsStatus.startNow(age, waited) || !NavLocation.registered) return StartFix(l, false, GpsState.OK)
                    delay(250)
                    continue
                }
                val st = GpsStatus.state(c, hasFix = false)
                // location off: the driver is told rather than started on an old position that then never updates
                if (st == GpsState.NO_PERMISSION || st == GpsState.LOCATION_OFF) return StartFix(null, false, st)
                if (waited >= APPROX_AFTER_MS) {
                    val known = approximate(c, l)
                    if (known != null) return StartFix(known, true, GpsState.OK)
                }
                if (waited >= GpsStatus.FIX_WAIT_MS) {
                    // a position under 30 min old still beats no route at all; an older or undated one may be
                    // from before a reboot, somewhere else
                    val known = approximate(c, l)
                    if (known != null) return StartFix(known, true, GpsState.OK)
                    // the GPS itself is off and the network gave nothing: offer to turn it on, not to try again
                    return StartFix(null, false, if (GpsStatus.gpsSwitchedOff(c)) GpsState.LOCATION_OFF else GpsState.NO_FIX_YET)
                }
                if (showWait && waited >= 1000L && _ui.value.phase == NavPhase.PLANNING) _ui.update { it.copy(gpsWaitMs = waited) }
                delay(500)
            }
        } finally {
            if (showWait && _ui.value.gpsWaitMs != null) _ui.update { it.copy(gpsWaitMs = null) }
        }
    }

    /** The freshest position known, [l] or Android's last one, if it's recent enough to start from. */
    private fun approximate(c: Context, l: android.location.Location?): android.location.Location? =
        GpsStatus.freshest(l, GpsStatus.lastKnown(c))?.takeIf { (GpsStatus.ageMs(it) ?: -1L) in 0..GpsStatus.LAST_KNOWN_MAX_AGE_MS }

    /** The last plan asked for (place, query, maps-app offer), for [retry]. */
    @Volatile private var lastPlan: Triple<NavPlace?, String?, Pair<String, String>?>? = null

    /**
     * After location access was granted or location switched on: Android is asked for updates again (no restart of
     * the app), and the plan that stopped for want of a position is tried again.
     */
    fun retry(context: Context) {
        val c = context.applicationContext
        NavLocation.refresh(c)
        val u = _ui.value
        val p = lastPlan
        if (p != null && u.gps != null && u.phase == NavPhase.IDLE) plan(c, p.first, p.second, p.third)
        else if (u.gps != null) _ui.update { it.copy(gps = null, error = null) }
    }

    /** Starts guidance on the previewed route. */
    fun start(context: Context) {
        val c = context.applicationContext; app = c
        val s = _ui.value
        val r = s.route ?: return
        if (s.phase != NavPhase.PREVIEW) return
        autoStartJob?.cancel(); autoStartJob = null
        arrivedJob?.cancel(); arrivedJob = null
        s.destination?.let { d -> if (!d.lat.isNaN()) runCatching { NavPlaces.addRecent(c, d) } }
        val opt = s.options.getOrNull(s.selected)
        clusterTrip = clusterTripSeq.incrementAndGet()
        scope.launch(engineThread) {
            announcedStops.clear(); visitedStops.clear(); doneStops.clear(); currentStop = null; socSource = 0
            spokenLevel = ReserveLevel.OK; spokenKey = null; liveLevel = ReserveLevel.OK; destLevel = ReserveLevel.OK; liveTargetKey = null
            live = null
            install(r, opt?.profile, opt?.stops.orEmpty(), keepFactor = false)
            apiProfile = opt?.apiProfile ?: NavApi.PROFILE_FASTEST
            runCatching { org.oceanlive.nova.voice.VoiceTts.takeDroppedNav() }   // an old trip's prompt is not said again
        }
        _ui.update { it.copy(phase = NavPhase.GUIDING, error = null, notice = null, external = null, autoStartAt = null,
            stops = opt?.stops.orEmpty(), energy = null, chargeCard = null, chargeMinLeft = 0.0) }
        NavLocation.onFix = { f, _ -> scope.launch(engineThread) { step(f) } }
        NavLocation.acquire(c, "trip")
        NavLocation.last?.let { l -> scope.launch(engineThread) { step(NavLocation.toFix(l)) } }
    }

    /**
     * Ends the trip (End button, "stop navigation", or a while after arriving). [handOver]: a new trip starts at once
     * in its place, so the driver display keeps the turn (the new trip's first snapshot replaces it) instead of a clear.
     */
    fun end(context: Context, quiet: Boolean = false, handOver: Boolean = false) {
        val c = context.applicationContext
        rerouteJob?.cancel(); arrivedJob?.cancel(); arrivedJob = null
        if (handOver) org.oceanlive.nova.icc.IccClusterNav.routeChanged() else org.oceanlive.nova.icc.IccClusterNav.tripEnded(clusterTrip)
        val wasTrip = NavLocation.onFix != null
        NavLocation.onFix = null
        if (wasTrip) NavLocation.release(c, "trip")
        NavNotifications.setNova(null)
        // on the engine thread too, after any step already queued: a late step can't put the old turn back
        stopsJob?.cancel()
        scope.launch(engineThread) { guidance = null; prompts = null; live = null; stops = emptyList(); NavNotifications.setNova(null) }
        rerouteNotice = null
        if (!handOver) finishPhone(c, "done")
        _ui.update { if (quiet) it.copy(phase = NavPhase.IDLE, rerouting = false, notice = null, phoneTripId = null, fixedStops = false)
            else NavUi(muted = it.muted, routeRev = it.routeRev, phoneNote = it.phoneNote) }
    }

    // ── Trips from the phone (nav/phone) ─────────────────────────────────────────────────────

    /** The ETag of the phone trip planned or guiding now, if any (the poller skips that version). */
    fun runningPhoneEtag(): String? = phoneRef?.etag

    /** The phone trip ends ([state] "done" or "dismissed"): the server is told, once. */
    private fun finishPhone(c: Context, state: String) {
        val ref = phoneRef ?: return
        phoneRef = null
        org.oceanlive.nova.nav.phone.PhoneTripPoll.report(c, ref.id, ref.etag, state)
    }

    /**
     * A trip from the phone ([etag]: its version after the car claimed it) starts by itself, the owner's choice: no tap,
     * nothing to type. A running trip is replaced (it keeps guiding until the new route is there). The note "New trip
     * from your phone" offers Undo for [org.oceanlive.nova.nav.phone.PhoneTripRules.UNDO_MS]. The trip's charging stops are
     * the owner's: the car works out how far to charge at each, and never searches for others.
     */
    fun startPhoneTrip(context: Context, trip: org.oceanlive.nova.nav.phone.PhoneTrip, etag: String) {
        val c = context.applicationContext; app = c
        synchronized(phoneLock) { startPhoneTripLocked(c, trip, etag) }
    }

    private fun startPhoneTripLocked(c: Context, trip: org.oceanlive.nova.nav.phone.PhoneTrip, etag: String) {
        val u = _ui.value
        // an earlier phone trip whose route never landed (this one cancels its plan): told to the server
        dropPlanning(c, exceptId = trip.id)
        val previous = if (u.phase == NavPhase.GUIDING) u.destination?.takeIf { !it.lat.isNaN() }?.let { d ->
            val along = u.guidance?.alongM ?: 0.0
            val ahead = ChargeStops.ahead(u.stops, along, emptySet()).map { NavEnergy.FixedVia(it.name, it.lat, it.lon, it.kw) }
            Previous(d, apiProfile, ahead, phoneRef)
        } else null
        // an Undo still on offer from an earlier phone trip: its own previous trip is now final
        settleUndo(c)
        val ref = PhoneRef(trip.id, etag)
        undo = Undo(ref, previous)
        val until = SystemClock.elapsedRealtime() + org.oceanlive.nova.nav.phone.PhoneTripRules.UNDO_MS
        val note = PhoneNote("New trip from your phone", until)
        _ui.update { it.copy(phoneNote = note) }
        undoJob?.cancel()
        undoJob = scope.launch {
            delay(org.oceanlive.nova.nav.phone.PhoneTripRules.UNDO_MS)
            _ui.update { if (it.phoneNote === note) it.copy(phoneNote = null) else it }
            settleUndo(c)
        }
        say(c, "New trip from your phone, to ${trip.destination.name}.")
        val dest = NavPlace(trip.destination.name, "", trip.destination.lat, trip.destination.lon)
        val via = trip.stops.map { NavEnergy.FixedVia(it.name, it.lat, it.lon, it.kw) }
        planFixed(c, dest, if (trip.eco) NavApi.PROFILE_ECO else NavApi.PROFILE_FASTEST, via, ref, trip.origin)
        org.oceanlive.nova.voice.VoiceActions.openTab(c, org.oceanlive.nova.ui.Tab.NAVIGATE)
    }

    /** The Undo window is over (or another phone trip came): a phone trip it replaced is done on the server. */
    private fun settleUndo(c: Context) {
        val u = undo ?: return
        undo = null
        val prevPhone = u.previous?.phone
        if (prevPhone != null && prevPhone !== phoneRef && prevPhone.id != u.newRef.id && prevPhone.id != phoneRef?.id) org.oceanlive.nova.nav.phone.PhoneTripPoll.report(c, prevPhone.id, prevPhone.etag, "done")
    }

    /**
     * Undo on the "New trip from your phone" note: the phone trip is dismissed on the server, and what ran before comes
     * back: the trip that was guiding (from where the car is now, through its stops still ahead), or nothing.
     */
    fun undoPhoneTrip(context: Context) {
        val c = context.applicationContext; app = c
        synchronized(phoneLock) { undoPhoneTripLocked(c) }
    }

    private fun undoPhoneTripLocked(c: Context) {
        val u = undo ?: run { _ui.update { it.copy(phoneNote = null) }; return }
        undo = null
        undoJob?.cancel(); undoJob = null
        _ui.update { it.copy(phoneNote = null) }
        val landed = phoneRef === u.newRef
        org.oceanlive.nova.nav.phone.PhoneTripPoll.report(c, u.newRef.id, u.newRef.etag, "dismissed")
        if (landed) phoneRef = null
        if (!landed) {
            if (planningRef === u.newRef) planningRef = null
            // the new route wasn't there yet: stop planning it; a trip that was guiding simply goes on
            planJob?.cancel()
            when (_ui.value.phase) {
                NavPhase.GUIDING -> _ui.update { it.copy(replanning = false) }
                NavPhase.PLANNING, NavPhase.PREVIEW -> clear()
                else -> Unit
            }
            return
        }
        val p = u.previous
        if (p == null) { if (_ui.value.phase == NavPhase.PLANNING || _ui.value.phase == NavPhase.PREVIEW) clear() else end(c); return }
        say(c, "Going back to your trip to ${p.dest.name.ifBlank { "your destination" }}.")
        planFixed(c, p.dest, p.apiProfile, p.stops, p.phone, null, tellStarted = false)
    }

    /**
     * Plans the route to [dest] through the fixed stops [via] (a trip from the phone, or the trip Undo puts back) and
     * starts guiding at once: no preview countdown, no charger search. While a trip is guiding it keeps guiding until
     * the new route is there (a failed plan leaves it running). [ref]: the phone trip this is, told "started" (unless
     * Undo is putting it back: [tellStarted] false).
     */
    private fun planFixed(c: Context, dest: NavPlace, profile: String, via: List<NavEnergy.FixedVia>, ref: PhoneRef?,
                          origin: org.oceanlive.nova.nav.phone.PhonePlace?, tellStarted: Boolean = true) {
        planJob?.cancel(); cancelAutoStart()
        lastPlan = Triple(dest, null, null)
        if (!NavApi.signedIn(c)) {
            if (_ui.value.phase == NavPhase.GUIDING) { _ui.update { it.copy(notice = NavApi.SIGN_IN) }; return }
            _ui.update { NavUi(error = NavApi.SIGN_IN, signInNeeded = true, muted = it.muted, phoneNote = it.phoneNote) }
            return
        }
        if (_ui.value.phase == NavPhase.ARRIVED) end(c, quiet = true)
        if (ref != null) { planningRef = ref; planningRestores = !tellStarted }
        val replacing = _ui.value.phase == NavPhase.GUIDING
        if (replacing) _ui.update { it.copy(replanning = true) }
        else _ui.update { NavUi(phase = NavPhase.PLANNING, destination = dest, muted = it.muted, routeRev = it.routeRev, phoneNote = it.phoneNote) }
        NavLocation.acquire(c, "plan")
        planJob = scope.launch {
            try {
                runCatching { ClusterConfig.load(c) }
                val start = waitForPosition(c, showWait = !replacing)
                val here = start.loc
                if (here == null) {
                    fail(c, replacing, GpsStatus.message(start.state) ?: "Waiting for GPS. Try again in a moment.")
                    if (!(replacing && _ui.value.phase == NavPhase.GUIDING)) _ui.update { it.copy(gps = start.state, gpsWaitMs = null) }
                    return@launch
                }
                val heading = if (here.hasBearing() && here.hasSpeed() && here.speed > 2f) here.bearing.toDouble() else null
                planSeq.incrementAndGet()
                stopsJob?.cancel()
                val inp0 = withContext(Dispatchers.IO) { NavEnergy.inputs(c) }
                val target = org.oceanlive.nova.nav.phone.PhonePlace(dest.name, dest.lat, dest.lon)
                val ahead = org.oceanlive.nova.nav.phone.PhoneTripRules.dropPassedStops(here.latitude, here.longitude, via, target) { it.lat to it.lon }
                val (opt, inp) = NavEnergy.fixedRoute(c, here.latitude, here.longitude, heading, dest, ahead, profile, imperial(), inp0)
                planInputs = inp
                val skipped = via.size - ahead.size
                val notes = listOfNotNull(
                    origin?.takeIf { org.oceanlive.nova.nav.phone.PhoneTripRules.farFromStart(here.latitude, here.longitude, it) }
                        ?.let { org.oceanlive.nova.nav.phone.PhoneTripRules.farNote(it) },
                    if (skipped > 0) "Skipping $skipped charging ${if (skipped == 1) "stop" else "stops"} already behind you." else null)
                // the hand-over runs under phoneLock, after a last check: an Undo (or a newer plan) that came while the
                // route was planned has cancelled this job, and then nothing changes hands
                val landed = synchronized(phoneLock) {
                    if (!kotlin.coroutines.coroutineContext.isActive) return@synchronized false
                    val handOver = replacing && _ui.value.phase == NavPhase.GUIDING
                    if (handOver) end(c, quiet = true, handOver = true)
                    // a phone trip running before this one (not the one Undo restores) is done
                    if (phoneRef != null && phoneRef !== ref && undo?.previous?.phone !== phoneRef) finishPhone(c, "done")
                    phoneRef = ref
                    if (planningRef === ref) planningRef = null
                    _ui.update { NavUi(phase = NavPhase.PREVIEW, route = opt.route, destination = dest, routeRev = it.routeRev + 1,
                        muted = it.muted, options = listOf(opt), reservePct = inp.reservePct, approxStart = start.approximate,
                        phoneTripId = ref?.id, fixedStops = true, phoneNote = it.phoneNote) }
                    start(c)
                    if (ref != null && tellStarted) org.oceanlive.nova.nav.phone.PhoneTripPoll.report(c, ref.id, ref.etag, "started") { ref.etag = it }
                    true
                }
                if (!landed) return@launch
                val line = (notes + listOfNotNull(opt.warning)).joinToString(" ").ifBlank { null }
                if (line != null) { _ui.update { it.copy(notice = line) }; clearNoticeLater(line) }
            } catch (e: NavApi.NavError) {
                fail(c, replacing, e.message ?: "Couldn't plan the route.", e.signIn)
            } catch (e: java.io.IOException) {
                fail(c, replacing, "No connection to the map service.")
            } finally {
                NavLocation.release(c, "plan")
                if (replacing && planJob === kotlin.coroutines.coroutineContext[Job]) _ui.update { it.copy(replanning = false) }
            }
        }
    }

    /** Back from the preview to the search. */
    fun clear() {
        planJob?.cancel(); autoStartJob?.cancel(); autoStartJob = null
        if (_ui.value.phase != NavPhase.GUIDING) { stopsJob?.cancel(); planSeq.incrementAndGet() }
        if (_ui.value.phase != NavPhase.GUIDING) _ui.update { NavUi(muted = it.muted, routeRev = it.routeRev) }
    }

    /** Mutes Nova's navigation prompts only (a copilot reply being spoken is left alone). */
    fun setMuted(on: Boolean) { _ui.update { it.copy(muted = on) } }

    /** True while a trip is on screen (guiding or just arrived). */
    fun active(): Boolean = _ui.value.phase == NavPhase.GUIDING || _ui.value.phase == NavPhase.ARRIVED

    private fun scheduler(r: NavRoute, announceStart: Boolean) = PromptScheduler(r, announceStart, imperial(),
        english = java.util.Locale.getDefault().language == "en")

    /** One fix: engine, voice, reroute, cluster. On [engineThread]. */
    private fun step(f: Fix) {
        val g = guidance ?: return
        val s = g.update(f)
        val c = app ?: return
        val blocked = NavNotifications.externalActive
        val e = runCatching { energyStep(c, g.route, s, f.timeMs) }.getOrDefault(EnergyStep(null, null, 0.0))
        _ui.update { if (it.phase == NavPhase.GUIDING || it.phase == NavPhase.ARRIVED)
            it.copy(guidance = s, phase = if (s.arrived) NavPhase.ARRIVED else it.phase, voiceBlocked = blocked,
                energy = e.energy ?: it.energy?.takeIf { live != null }, chargeCard = e.card, stops = stops,
                chargeMinLeft = e.chargeMinLeft) else it }
        val said = prompts?.next(s)?.also { say(c, it) }
        if (said == null) repeatCutPre(c, s)
        NavNotifications.setNova(clusterManeuver(g.route, s))
        // the car's own driver display (ICC only): Nova's trip while guiding; arrived clears it
        // (never in the way of guidance: anything thrown here is dropped)
        if (org.oceanlive.nova.icc.IccClusterNav.active && (s.arrived || _ui.value.phase == NavPhase.GUIDING)) runCatching {
            val turn = if (s.arrived) null else org.oceanlive.nova.nav.guide.ClusterTurnMap.of(g.route, s, imperial(),
                rightHandTraffic = !org.oceanlive.nova.icc.DriveSide.rhd, o = org.oceanlive.nova.icc.IccClusterNav.options)
            org.oceanlive.nova.icc.IccClusterNav.offer(c, turn, clusterTrip)
        }
        if (s.arrived) {
            if (arrivedJob == null) arrivedJob = scope.launch { delay(ARRIVED_END_MS); end(c) }
            return
        }
        if (s.offRoute) reroute(c, f) else rerouteNotice?.let { n ->
            if (!_ui.value.rerouting) { rerouteNotice = null; _ui.update { if (it.notice == n) it.copy(notice = null) else it } }
        }
    }

    private fun reroute(c: Context, f: Fix) {
        if (rerouteJob?.isActive == true) return
        val now = f.timeMs
        if (!gate.mayAsk(now)) return
        gate.asked(now)
        if (!announcedReroute) { announcedReroute = true; say(c, "Rerouting.") }
        val dest = _ui.value.destination ?: return
        val raw = NavLocation.last
        rerouteNotice = REROUTING
        _ui.update { it.copy(rerouting = true, notice = REROUTING) }
        // the old route's distance is wrong now: the driver display holds (and clears after 15 s)
        org.oceanlive.nova.icc.IccClusterNav.holdForReroute(true)
        // the charging stops not reached yet stay on the new route (as via points, in order); one the car has been
        // at is never routed through again (leaving a charger's car park must not lead back to it)
        val along = guidance?.last?.alongM ?: 0.0
        val ahead = ChargeStops.ahead(stops, along, visitedStops)
        val profileName = apiProfile
        rerouteJob = scope.launch {
            try { try {
                // the GPS heading only: the old route's direction is the road the car has just left
                val reply = NavApi.routeReply(c, raw?.latitude ?: f.lat, raw?.longitude ?: f.lon, f.bearing,
                    if (dest.lat.isNaN()) null else dest, if (dest.lat.isNaN()) dest.name else null, imperial(),
                    via = ahead.map { NavPlace(it.name, "", it.lat, it.lon) }, profile = profileName)
                val r = NavApi.parseRoute(reply)
                val inp = planInputs
                val profile = NavEnergy.profileOf(reply, inp?.cruiseCapKmh ?: 0.0, inp?.speedFactor ?: 1.0, NavEnergy.topSpeedOf(profileName))
                val moved = ahead.take(NavApi.MAX_VIA).mapIndexed { k, st -> st.copy(alongM = r.legEndM.getOrElse(k) { Double.NaN }) }
                withContext(engineThread) {
                    install(r, profile, moved, keepFactor = true)
                    // released before any fix on the new route offers its snapshot, so that one goes out at once
                    org.oceanlive.nova.icc.IccClusterNav.holdForReroute(false)
                }
                rerouteNotice = null
                _ui.update { it.copy(route = r, routeRev = it.routeRev + 1, rerouting = false, notice = null, stops = moved) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                val tell = kotlinx.coroutines.withContext(engineThread) { gate.failed() }
                val (shown, spoken) = rerouteFailure(e)
                if (tell) say(c, spoken)
                rerouteNotice = shown
                _ui.update { it.copy(rerouting = false, notice = shown) }
            }
            } finally {
                // new route installed (its next snapshot goes out in full), failed (the old one goes on) or cancelled
                org.oceanlive.nova.icc.IccClusterNav.holdForReroute(false)
            }
        }
    }

    /** What the screen shows and the voice says when a reroute fails: the real reason, not always "no connection". */
    private fun rerouteFailure(e: Exception): Pair<String, String> = when {
        e is NavApi.NavError && e.signIn -> NavApi.SIGN_IN to "Navigation needs you to sign in to Ocean Live again. Keep following the road."
        e is NavApi.NavError -> (e.message ?: NO_CONNECTION).let { m -> m to "Couldn't reroute: ${m.trimEnd('.')}. Keep following the road." }
        else -> NO_CONNECTION to "No connection. Keep following the road."
    }

    /** The maneuver whose cut-off pre prompt was already said again (once only). On [engineThread]. */
    private var repeatedPre = -1

    /**
     * A pre prompt cut off by the mic opening or Cancel is said again once the mic has closed, while the turn is still
     * the next one and more than 40 m away ([PromptScheduler.worthRepeating]). On [engineThread].
     */
    private fun repeatCutPre(c: Context, s: GuidanceState) {
        if (org.oceanlive.nova.voice.VoiceEngine.state.value is org.oceanlive.nova.voice.VoiceState.Listening) return
        val dropped = runCatching { org.oceanlive.nova.voice.VoiceTts.takeDroppedNav() }.getOrNull() ?: return
        val (idx, text) = prompts?.lastPre ?: return
        if (dropped != text || idx == repeatedPre || !PromptScheduler.worthRepeating(idx, s)) return
        repeatedPre = idx
        say(c, text)
    }

    /**
     * Speaks a prompt through Nova's voice, unless muted or another navigation app is already guiding (one voice
     * only). The navigation path: offline voice, ahead of copilot replies (VoiceTts.sayNav).
     */
    private fun say(c: Context, text: String) {
        if (_ui.value.muted || NavNotifications.externalActive) return
        runCatching { org.oceanlive.nova.voice.VoiceTts.sayNav(c, text) }
    }

    /** The cluster's turn panel (and the bb dashboard) read [NavNotifications.maneuver]. */
    fun clusterManeuver(r: NavRoute, s: GuidanceState): Maneuver? {
        if (s.nextIdx < 0 && !s.arrived) return null
        val step = if (s.nextIdx >= 0) r.steps[s.nextIdx] else r.steps.lastOrNull() ?: return null
        return Maneuver(if (s.arrived) Turn.ARRIVE else step.turn, NavFormat.distance(s.distToNextM, imperial()),
            step.street.ifBlank { step.instruction }, "Driftwood")
    }

    /** How long the "You have arrived" screen stays before the trip ends by itself. */
    private const val ARRIVED_END_MS = 90_000L
    /** A voice request's preview starts by itself after this long. */
    const val AUTO_START_MS = 5_000L
    /** ...or, when the trip needs charging, once its stops are planned (waiting at most this much longer). */
    private const val STOPS_WAIT_MS = 30_000L
    /** No fix of just now after this long: the best last-known position starts the route (marked approximate). */
    private const val APPROX_AFTER_MS = 3_000L
    /** A one-off notice (a charging stop added, stops not planned) stays this long. */
    private const val NOTICE_MS = 12_000L
    private const val REROUTING = "Rerouting…"
    private const val NO_CONNECTION = "No connection: keep following the road"
}
