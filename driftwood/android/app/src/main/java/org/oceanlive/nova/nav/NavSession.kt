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
    @Volatile private var guidance: Guidance? = null
    private var prompts: PromptScheduler? = null
    private val gate = RerouteGate()
    @Volatile private var planJob: Job? = null
    @Volatile private var rerouteJob: Job? = null
    @Volatile private var arrivedJob: Job? = null
    /** The trip the driver display's snapshots belong to (a late fix of an ended trip must not show its turn again). */
    private val clusterTripSeq = java.util.concurrent.atomic.AtomicLong(0)
    @Volatile private var clusterTrip = 0L
    /** On [engineThread]: the trip [guidance] belongs to. A step of any other trip than [clusterTrip] is too late. */
    private var engineTrip = 0L
    /** The running trip holds the GPS (once, whoever starts or ends it). Under [phoneLock]. */
    private var tripHeld = false
    @Volatile private var autoStartJob: Job? = null
    private var announcedReroute = false
    /** On [engineThread]: the driver display's turn is held, as the car is off the route and the next reroute is a while away. */
    private var displayHeld = false
    @Volatile private var stopsJob: Job? = null
    /** Goes up with every plan: a late charging-stop answer for an older plan is dropped. */
    private val planSeq = AtomicInteger()
    /** The battery inputs of the last plan (fit, reserve, stop minimum), and the guided trip's estimate. */
    @Volatile private var planInputs: EnergyInputs? = null
    /** On [engineThread]: the trip's charging stops, its live estimate, the gateway profile for reroutes. */
    private var stops: List<ChargeStop> = emptyList()
    @Volatile private var live: LiveArrival? = null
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
    /**
     * The trip that was guiding when a phone trip took over, for Undo: its screen state, engine, battery estimate and
     * inputs as they were, so it goes on at once, also without a connection.
     */
    private class Previous(val ui: NavUi, val guidance: Guidance, val live: LiveArrival?, val inputs: EnergyInputs?,
                           val apiProfile: String, val phone: PhoneRef?)
    /** [previous]: set when the phone trip's route lands (null: nothing was guiding). */
    private class Undo(val newRef: PhoneRef, var previous: Previous? = null)
    /** The phone trip planned or guiding now (status goes back to the server), and the Undo on offer. */
    @Volatile private var phoneRef: PhoneRef? = null
    @Volatile private var undo: Undo? = null
    @Volatile private var undoJob: Job? = null
    /**
     * Held while a trip changes hands (start, end, a plan's hand-over, a new phone trip, Undo, the driver's own plan):
     * Undo on the main thread and a plan finishing on a worker thread can't interleave, so Undo either sees the new trip
     * landed or stops it before it lands.
     */
    private val phoneLock = Any()
    /** The phone trip being planned now, until its route lands (a trip superseded before that is told to the server). */
    @Volatile private var planningRef: PhoneRef? = null
    /** Plans that phone trip again after its route failed ([planAgainLater]). */
    @Volatile private var phoneRetryJob: Job? = null

    /** The phone trip still being planned is dropped (another trip takes its place): the server is told. */
    private fun dropPlanning(c: Context, exceptId: String? = null) {
        val p = planningRef ?: return
        planningRef = null
        if (p === phoneRef || p.id == exceptId) return
        org.oceanlive.nova.nav.phone.PhoneTripPoll.report(c, p.id, p.etag, "dismissed")
    }

    /** Read the active route model without starting or changing guidance. */
    internal fun outlookInputs(snapshot: NavUi): Pair<RouteProfile, EnergyInputs>? {
        val profile = live?.profile ?: return null
        val inputs = planInputs ?: return null
        if (snapshot.route !== ui.value.route || snapshot.rerouting || snapshot.guidance == null) return null
        return profile to inputs
    }

    fun imperial(): Boolean = ClusterConfig.settings.value.units == Units.MI

    /** One line on the Navigate tab, over the trip under way or the route on the preview, gone after a few seconds. */
    fun notice(text: String) { _ui.update { it.copy(notice = text) }; clearNoticeLater(text) }

    /**
     * Plans a route to [place] (or to free text [query]) from the car's position and shows the preview. While a trip
     * is guiding, it keeps guiding until the new route is there (a failed plan leaves it running). [autoStart]: a
     * voice request, so the preview starts by itself after a few seconds (no tap needed while driving).
     */
    fun plan(context: Context, place: NavPlace?, query: String? = null, external: Pair<String, String>? = null, autoStart: Boolean = false) {
        val c = context.applicationContext; app = c
        // (under the lock to the end: the voice countdown can't start the old preview halfway through)
        synchronized(phoneLock) { planLocked(c, place, query, external, autoStart) }
    }

    private fun planLocked(c: Context, place: NavPlace?, query: String?, external: Pair<String, String>?, autoStart: Boolean) {
        lastPlan = Ask.Plan(place, query, external)
        planJob?.cancel(); phoneRetryJob?.cancel(); cancelAutoStart()
        // the driver's own trip: an Undo still on offer for a phone trip is over (it must not wipe this one)
        dropPlanning(c)
        settleUndo(c)
        undoJob?.cancel(); undoJob = null
        _ui.update { if (it.phoneNote != null) it.copy(phoneNote = null) else it }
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
                    synchronized(phoneLock) {
                        if (!kotlin.coroutines.coroutineContext.isActive) return@launch      // a newer plan's state isn't touched
                        fail(c, replacing, GpsStatus.message(start.state) ?: "Waiting for GPS. Try again in a moment.")
                        if (!(replacing && _ui.value.phase == NavPhase.GUIDING)) _ui.update { it.copy(gps = start.state, gpsWaitMs = null) }
                    }
                    return@launch
                }
                val heading = if (here.hasBearing() && here.hasSpeed() && here.speed > 2f) here.bearing.toDouble() else null
                val inp0 = withContext(Dispatchers.IO) { NavEnergy.inputs(c) }
                // (the inputs come back with the forecast along the trip: the live estimate and the stops use it too)
                val (opts, _, inp) = NavEnergy.plan(c, here.latitude, here.longitude, heading, place, query, imperial(), inp0)
                val r = opts.first().route
                val dest = place ?: NavPlace(r.destinationName ?: query.orEmpty(), "", r.lat.last(), r.lon.last())
                val finding = opts.any { it.needsCharging }
                synchronized(phoneLock) {
                    if (!kotlin.coroutines.coroutineContext.isActive) return@launch
                    // the new route is here: only now does the old trip make way (until then, and when the plan fails, it
                    // still gets the charging stops being found for it), and the new one starts at once (no preview and
                    // no gap in guidance while the car is moving)
                    val seq = planSeq.incrementAndGet()
                    planInputs = inp
                    val phase = _ui.value.phase
                    val handOver = replacing && phase == NavPhase.GUIDING
                    if (handOver) end(c, quiet = true, handOver = true)
                    else if (replacing && phase == NavPhase.ARRIVED) end(c, quiet = true)     // it got there meanwhile
                    finishPhone(c, "done")                  // a trip from the phone made way for this one
                    val at = if (autoStart && !handOver) SystemClock.elapsedRealtime() + AUTO_START_MS else null
                    _ui.update { NavUi(phase = NavPhase.PREVIEW, route = r, destination = dest, routeRev = it.routeRev + 1,
                        muted = it.muted, external = external, autoStartAt = at, options = opts, findingStops = finding,
                        reservePct = inp.reservePct, approxStart = start.approximate, notice = NavHandoff.noticeKept(it)) }
                    if (finding) findStops(c, seq, dest, here.latitude, here.longitude, heading, inp)
                    if (at != null) autoStartJob = scope.launch {
                        delay(AUTO_START_MS)
                        // a trip that needs charging waits (a little) for its stops, so it starts on the route through them
                        var waited = 0L
                        while (_ui.value.findingStops && waited < STOPS_WAIT_MS) { delay(500); waited += 500 }
                        synchronized(phoneLock) {
                            val u = _ui.value
                            if (u.phase == NavPhase.PREVIEW && planSeq.get() == seq && u.autoStartAt != null) start(c) else Unit
                        }
                    }
                    if (handOver) start(c) else Unit
                }
            } catch (e: java.io.IOException) {
                val nav = e as? NavApi.NavError
                synchronized(phoneLock) {
                    if (kotlin.coroutines.coroutineContext.isActive)
                        fail(c, replacing, if (nav == null) "No connection to the map service." else nav.message ?: "Couldn't plan the route.", nav?.signIn == true)
                    else Unit                                                               // a newer plan's state isn't touched
                }
            } finally {
                // (a newer plan may have taken over: its own flag stays)
                if (replacing && planJob === kotlin.coroutines.coroutineContext[Job]) _ui.update { it.copy(replanning = false) }
            }
        }.also { it.invokeOnCompletion { NavLocation.release(c, "plan") } }     // also when cancelled before it began
    }

    /**
     * A failed plan: back to the search, or, when a trip is still guiding, a notice and the trip goes on ([tell]: and the
     * voice says so).
     */
    private fun fail(c: Context, replacing: Boolean, msg: String, signIn: Boolean = false, tell: Boolean = true) {
        if (replacing && _ui.value.phase == NavPhase.GUIDING) {
            val line = "New route failed: $msg"
            _ui.update { it.copy(notice = line, replanning = false) }
            clearNoticeLater(line)
            if (tell) say(c, "Couldn't plan the new route. Continuing the current one.")
            return
        }
        if (replacing && _ui.value.phase == NavPhase.ARRIVED) end(c)     // the old trip got there meanwhile: it is over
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
                    else NavEnergy.stopsOrWord(o) { NavEnergy.withStops(c, o, dest, lat, lon, heading, imperial(), inp) }
                }
            }.awaitAll().let { NavEnergy.withDelta(it) }   // Eco's line against Fastest, after charging
            // under the lock [start] takes, so a trip is either still a preview (and starts with its stops) or has started
            // (its route is on its way to the engine, and the one through the stops comes after it)
            val u = synchronized(phoneLock) {
                if (planSeq.get() != seq) return@launch
                _ui.value.also {
                    _ui.update {
                        if (it.phase != NavPhase.PREVIEW) it
                        else it.copy(options = done, findingStops = false, route = done.getOrNull(it.selected)?.route ?: it.route, routeRev = it.routeRev + 1)
                    }
                }
            }
            when (u.phase) {
                NavPhase.PREVIEW -> Unit
                NavPhase.GUIDING -> {
                    val o = done.getOrNull(u.selected)
                    _ui.update { if (planSeq.get() == seq) it.copy(options = done, findingStops = false) else it }
                    if (o != null && o.stops.isNotEmpty()) {
                        // the car has moved on since the preview was planned: the route through the stops starts where
                        // it is now (a route from the old start would begin behind the car and reroute at once)
                        val routed = routeFromHere(c, o, dest, inp)
                        if (planSeq.get() != seq || _ui.value.phase != NavPhase.GUIDING) return@launch
                        val (r, prof, st) = routed ?: Triple(o.route, o.profile, o.stops)
                        rerouteJob?.cancel()                    // its answer would drop the stops
                        withContext(engineThread) { install(r, prof, st, keepFactor = true) }
                        val line = if (st.size == 1) "Charging stop added: ${st[0].name}" else "${st.size} charging stops added, first: ${st[0].name}"
                        synchronized(phoneLock) {
                            if (planSeq.get() != seq || _ui.value.phase != NavPhase.GUIDING) return@launch       // ended or replaced meanwhile
                            org.oceanlive.nova.icc.IccClusterNav.routeChanged()
                            rerouteNotice = null
                            _ui.update { it.copy(route = r, routeRev = it.routeRev + 1, stops = st, rerouting = false, notice = line) }
                        }
                        clearNoticeLater(line)
                        say(c, if (st.size == 1) "A charging stop was added to the route." else "${st.size} charging stops were added to the route.")
                    } else if (o?.stopsNote != null && o.warning == NavEnergy.CHARGING_NEEDED) {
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
            org.oceanlive.nova.route.DriveTime.shareLimits(listOf(reply), o.route)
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
     * ([keepFactor]: what the estimate learnt about this drive carries over). [rerouted]: a reroute's; while those don't
     * get the car back on a route ([RerouteGate.lost]), the voice stays quiet about each new one. On [engineThread].
     */
    private fun install(r: NavRoute, profile: RouteProfile?, newStops: List<ChargeStop>, keepFactor: Boolean, rerouted: Boolean = false) {
        guidance = Guidance(r, SystemClock.elapsedRealtime())
        if (rerouted) gate.succeeded() else { gate.reset(); announcedReroute = false }
        prompts = scheduler(r, announceStart = gate.lost <= 1)
        repeatedPre = -1
        releaseDisplay()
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

    /** What was asked for: the driver's own plan (with the maps-app offer), or a trip from the phone with its fixed stops. */
    private sealed class Ask {
        class Plan(val place: NavPlace?, val query: String?, val external: Pair<String, String>?) : Ask()
        class Phone(val dest: NavPlace, val profile: String, val via: List<NavEnergy.FixedVia>, val ref: PhoneRef,
                    val origin: org.oceanlive.nova.nav.phone.PhonePlace?) : Ask()
    }

    /** The last plan asked for, for [retry]. */
    @Volatile private var lastPlan: Ask? = null

    /**
     * After location access was granted or location switched on: Android is asked for updates again (no restart of
     * the app), and the plan that stopped for want of a position is tried again.
     */
    fun retry(context: Context) {
        val c = context.applicationContext
        NavLocation.refresh(c)
        val u = _ui.value
        val p = if (u.gps != null && u.phase == NavPhase.IDLE) lastPlan else null
        when (p) {
            is Ask.Plan -> plan(c, p.place, p.query, p.external)
            is Ask.Phone -> synchronized(phoneLock) { planFixed(c, p) }
            null -> if (u.gps != null) _ui.update { it.copy(gps = null, error = null) }
        }
    }

    /** Starts guidance on the previewed route. */
    fun start(context: Context) {
        val c = context.applicationContext; app = c
        synchronized(phoneLock) { startLocked(c, null) }
    }

    /** [back]: the trip Undo puts back, on the preview: its own engine and battery estimate go on where they were. */
    private fun startLocked(c: Context, back: Previous?) {
        // (under the lock, so only one caller gets past this: the Start button and the voice countdown can come together)
        if (_ui.value.phase != NavPhase.PREVIEW) return
        // before GUIDING shows, so a late fix of the trip before can't touch this one
        val trip = clusterTripSeq.incrementAndGet()
        clusterTrip = trip
        var s: NavUi
        do {
            s = _ui.value
            if (s.phase != NavPhase.PREVIEW || s.route == null) return
        } while (!_ui.compareAndSet(s, s.copy(phase = NavPhase.GUIDING, error = null, notice = null, external = null, autoStartAt = null,
                stops = back?.ui?.stops ?: s.options.getOrNull(s.selected)?.stops.orEmpty(), energy = null, chargeCard = null, chargeMinLeft = 0.0)))
        val r = s.route ?: return
        val opt = s.options.getOrNull(s.selected)
        autoStartJob?.cancel(); autoStartJob = null
        arrivedJob?.cancel(); arrivedJob = null
        s.destination?.let { d -> if (!d.lat.isNaN()) runCatching { NavPlaces.addRecent(c, d) } }
        scope.launch(engineThread) {
            announcedStops.clear(); visitedStops.clear(); doneStops.clear(); currentStop = null; socSource = 0
            spokenLevel = ReserveLevel.OK; spokenKey = null; liveLevel = ReserveLevel.OK; destLevel = ReserveLevel.OK; liveTargetKey = null
            live = null
            install(r, opt?.profile, back?.ui?.stops ?: opt?.stops.orEmpty(), keepFactor = false)
            apiProfile = back?.apiProfile ?: opt?.apiProfile ?: NavApi.PROFILE_FASTEST
            if (back != null) { guidance = back.guidance; live = back.live; prompts = scheduler(r, announceStart = false) }
            engineTrip = trip
            runCatching { org.oceanlive.nova.voice.VoiceTts.takeDroppedNav() }   // an old trip's prompt is not said again
        }
        NavLocation.onFix = { f, _ -> scope.launch(engineThread) { step(f) } }
        if (!tripHeld) { tripHeld = true; NavLocation.acquire(c, "trip") }
        NavLocation.last?.let { l -> scope.launch(engineThread) { step(NavLocation.toFix(l)) } }
    }

    /**
     * Ends the trip (End button, "stop navigation", or a while after arriving). [handOver]: a new trip starts at once
     * in its place, so the driver display keeps the turn (the new trip's first snapshot replaces it) instead of a clear.
     */
    fun end(context: Context, quiet: Boolean = false, handOver: Boolean = false) {
        val c = context.applicationContext
        synchronized(phoneLock) { endLocked(c, quiet, handOver) }
    }

    private fun endLocked(c: Context, quiet: Boolean, handOver: Boolean) {
        rerouteJob?.cancel(); arrivedJob?.cancel(); arrivedJob = null
        if (handOver) org.oceanlive.nova.icc.IccClusterNav.routeChanged() else org.oceanlive.nova.icc.IccClusterNav.tripEnded(clusterTrip)
        NavLocation.onFix = null
        if (tripHeld) { tripHeld = false; NavLocation.release(c, "trip") }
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
        // an earlier phone trip whose route never landed (this one cancels its plan): told to the server
        dropPlanning(c, exceptId = trip.id)
        // an Undo still on offer from an earlier phone trip: its own previous trip is now final
        settleUndo(c)
        val ref = PhoneRef(trip.id, etag)
        offerUndo(c, ref, trip.destination.name)
        val dest = NavPlace(trip.destination.name, "", trip.destination.lat, trip.destination.lon)
        val via = trip.stops.map { NavEnergy.FixedVia(it.name, it.lat, it.lon, it.kw) }
        planFixed(c, Ask.Phone(dest, if (trip.eco) NavApi.PROFILE_ECO else NavApi.PROFILE_FASTEST, via, ref, trip.origin))
        NavHandoff.showTrip(c)
    }

    /** Says that the phone trip [ref] (to [name]) takes over, and offers Undo for a few seconds. */
    private fun offerUndo(c: Context, ref: PhoneRef, name: String) {
        undo = Undo(ref)
        val until = SystemClock.elapsedRealtime() + org.oceanlive.nova.nav.phone.PhoneTripRules.UNDO_MS
        val note = PhoneNote("New trip from your phone", until)
        _ui.update { it.copy(phoneNote = note) }
        undoJob?.cancel()
        undoJob = scope.launch {
            delay(org.oceanlive.nova.nav.phone.PhoneTripRules.UNDO_MS)
            _ui.update { if (it.phoneNote === note) it.copy(phoneNote = null) else it }
            settleUndo(c)
        }
        say(c, "New trip from your phone, to $name.")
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
     * back: the trip that was guiding (on its own route, at once: there may be no connection; a car that has left it
     * reroutes, through the stops still ahead), or nothing.
     */
    fun undoPhoneTrip(context: Context) {
        val c = context.applicationContext; app = c
        synchronized(phoneLock) { undoPhoneTripLocked(c) }
    }

    private fun undoPhoneTripLocked(c: Context) {
        val u = undo ?: run { _ui.update { it.copy(phoneNote = null) }; return }
        undo = null
        lastPlan = null                       // nothing brings the phone trip back
        undoJob?.cancel(); undoJob = null
        _ui.update { it.copy(phoneNote = null) }
        val landed = phoneRef === u.newRef
        org.oceanlive.nova.nav.phone.PhoneTripPoll.report(c, u.newRef.id, u.newRef.etag, "dismissed")
        if (landed) phoneRef = null
        if (!landed) {
            if (planningRef === u.newRef) planningRef = null
            // the new route wasn't there yet: stop planning it (and don't try it again); a trip that was guiding simply goes on
            planJob?.cancel(); phoneRetryJob?.cancel()
            when (_ui.value.phase) {
                NavPhase.GUIDING -> _ui.update { it.copy(replanning = false, notice = it.notice?.takeIf { n -> !n.endsWith(TRY_AGAIN) }) }
                NavPhase.PLANNING, NavPhase.PREVIEW -> clear()
                NavPhase.IDLE -> _ui.update { it.copy(error = null, gps = null) }     // why it couldn't be planned
                else -> Unit
            }
            return
        }
        val p = u.previous
        if (p == null) { if (_ui.value.phase == NavPhase.PLANNING || _ui.value.phase == NavPhase.PREVIEW) clear() else end(c); return }
        val dest = p.ui.destination; val here = NavLocation.last; val inp = p.inputs
        say(c, "Going back to your trip to ${dest?.name?.ifBlank { null } ?: "your destination"}.")
        end(c, quiet = true, handOver = true)
        phoneRef = p.phone
        planInputs = inp
        val seq = planSeq.incrementAndGet()
        // (its charging stops still being found when it made way: they are again)
        val find = p.ui.findingStops && inp != null && dest != null && here != null
        _ui.update { p.ui.copy(phase = NavPhase.PREVIEW, routeRev = it.routeRev + 1, muted = it.muted, rerouting = false,
            replanning = false, findingStops = find, phoneNote = null) }
        startLocked(c, p)
        if (find && inp != null && dest != null && here != null) findStops(c, seq, dest, here.latitude, here.longitude, null, inp)
    }

    /** The guided trip as it is now, for Undo to put back; null when none is guiding. */
    private fun runningTrip(): Previous? {
        val u = _ui.value
        val g = guidance
        if (u.phase != NavPhase.GUIDING || g == null) return null
        return Previous(u.copy(route = g.route), g, live, planInputs, apiProfile, phoneRef)
    }

    /**
     * Plans the route of a trip from the phone through its fixed stops and starts guiding at once: no preview countdown,
     * no charger search. While a trip is guiding it keeps guiding until the new route is there (a failed plan leaves it
     * running, and is tried again: [planAgainLater]; [tried]: how often it has been). The server is told "started".
     */
    private fun planFixed(c: Context, ask: Ask.Phone, tried: Int = 0) {
        val dest = ask.dest; val via = ask.via; val ref = ask.ref; val origin = ask.origin
        planJob?.cancel(); phoneRetryJob?.cancel(); cancelAutoStart()
        lastPlan = ask
        if (!NavApi.signedIn(c)) {
            if (_ui.value.phase == NavPhase.GUIDING) { _ui.update { it.copy(notice = NavApi.SIGN_IN) }; return }
            _ui.update { NavUi(error = NavApi.SIGN_IN, signInNeeded = true, muted = it.muted, phoneNote = it.phoneNote) }
            return
        }
        if (_ui.value.phase == NavPhase.ARRIVED) end(c, quiet = true)
        planningRef = ref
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
                    // no fix yet: again later. No location access, or location off: when that's fixed ([retry], from the
                    // search screen's card; while a trip is guiding there is no card, so again later too)
                    synchronized(phoneLock) {
                        val guiding = replacing && _ui.value.phase == NavPhase.GUIDING
                        if (failFixed(c, ask, tried, replacing, GpsStatus.message(start.state) ?: "Waiting for GPS.",
                                if (start.state == GpsState.NO_FIX_YET || guiding) Next.TRY_AGAIN else Next.WAIT) && !guiding)
                            _ui.update { it.copy(gps = start.state, gpsWaitMs = null) }
                    }
                    return@launch
                }
                val heading = if (here.hasBearing() && here.hasSpeed() && here.speed > 2f) here.bearing.toDouble() else null
                val inp0 = withContext(Dispatchers.IO) { NavEnergy.inputs(c) }
                val target = org.oceanlive.nova.nav.phone.PhonePlace(dest.name, dest.lat, dest.lon)
                val ahead = org.oceanlive.nova.nav.phone.PhoneTripRules.dropPassedStops(here.latitude, here.longitude, via, target, origin) { it.lat to it.lon }
                val (opt, inp) = NavEnergy.fixedRoute(c, here.latitude, here.longitude, heading, dest, ahead, ask.profile, imperial(), inp0)
                val skipped = via.size - ahead.size
                val notes = listOfNotNull(
                    origin?.takeIf { org.oceanlive.nova.nav.phone.PhoneTripRules.farFromStart(here.latitude, here.longitude, it) }
                        ?.let { org.oceanlive.nova.nav.phone.PhoneTripRules.farNote(it) },
                    if (skipped > 0) "Skipping $skipped charging ${if (skipped == 1) "stop" else "stops"} already behind you." else null)
                // the hand-over runs under phoneLock, after a last check: an Undo (or a newer plan) that came while the
                // route was planned has cancelled this job, and then nothing changes hands
                val landed = synchronized(phoneLock) {
                    if (!kotlin.coroutines.coroutineContext.isActive) return@synchronized false
                    // the first tries failed and it takes over only now: said again, with Undo again
                    if (tried > 0 && undo == null) offerUndo(c, ref, dest.name)
                    // what Undo puts back
                    undo?.takeIf { it.newRef === ref }?.previous = runningTrip()
                    planSeq.incrementAndGet()
                    stopsJob?.cancel()
                    planInputs = inp
                    // (also a trip that arrived while this route was planned: its GPS hold and its "arrived" timer)
                    if (replacing && (_ui.value.phase == NavPhase.GUIDING || _ui.value.phase == NavPhase.ARRIVED)) end(c, quiet = true, handOver = true)
                    // a phone trip running before this one (not the one Undo restores) is done
                    if (phoneRef != null && phoneRef !== ref && undo?.previous?.phone !== phoneRef) finishPhone(c, "done")
                    phoneRef = ref
                    if (planningRef === ref) planningRef = null
                    _ui.update { NavUi(phase = NavPhase.PREVIEW, route = opt.route, destination = dest, routeRev = it.routeRev + 1,
                        muted = it.muted, options = listOf(opt), reservePct = inp.reservePct, approxStart = start.approximate,
                        phoneTripId = ref.id, fixedStops = true, phoneNote = it.phoneNote) }
                    start(c)
                    org.oceanlive.nova.nav.phone.PhoneTripPoll.report(c, ref.id, ref.etag, "started") { ref.etag = it }
                    true
                }
                if (!landed) return@launch
                val line = (notes + listOfNotNull(opt.warning)).joinToString(" ").ifBlank { null }
                if (line != null) { _ui.update { it.copy(notice = line) }; clearNoticeLater(line) }
            } catch (e: java.io.IOException) {
                val nav = e as? NavApi.NavError
                val next = when {
                    org.oceanlive.nova.nav.phone.PhoneTripRetry.canHelp(e) -> Next.TRY_AGAIN
                    nav?.signIn == true -> Next.WAIT                 // (the server can't be told either)
                    else -> Next.GIVE_UP
                }
                failFixed(c, ask, tried, replacing, if (nav == null) "No connection to the map service." else nav.message ?: "Couldn't plan the route.", next, nav?.signIn == true)
            } finally {
                if (replacing && planJob === kotlin.coroutines.coroutineContext[Job]) _ui.update { it.copy(replanning = false) }
            }
        }.also { it.invokeOnCompletion { NavLocation.release(c, "plan") } }     // also when cancelled before it began
    }

    /** What happens to a phone trip whose route failed. */
    private enum class Next { TRY_AGAIN, WAIT, GIVE_UP }

    /**
     * A phone trip's route failed. The car has claimed it, so no poll brings it again: it is planned again by itself when
     * that can help, else the server is told the car dropped it, so the phone doesn't go on showing it as picked up.
     * False: the trip was dropped meanwhile (Undo, another trip), and nothing was done.
     */
    private fun CoroutineScope.failFixed(c: Context, ask: Ask.Phone, tried: Int, replacing: Boolean, msg: String, next: Next, signIn: Boolean = false): Boolean {
        synchronized(phoneLock) {
            if (!isActive || planningRef !== ask.ref) return false
            fail(c, replacing, if (next == Next.TRY_AGAIN) "$msg $TRY_AGAIN" else msg, signIn, tell = tried == 0)
            if (next == Next.TRY_AGAIN) planAgainLater(c, ask, tried)
            if (next == Next.GIVE_UP) { lastPlan = null; dropPlanning(c) }
            return true
        }
    }

    /**
     * Plans the phone trip again a little later, once there is a connection; after the last try it is given up. Dropped
     * when the owner switches "Trips from your phone" off meanwhile (Settings, Copilot).
     */
    private fun planAgainLater(c: Context, ask: Ask.Phone, tried: Int) {
        phoneRetryJob?.cancel()
        phoneRetryJob = scope.launch {
            val wait = org.oceanlive.nova.nav.phone.PhoneTripRetry.waitMs(tried)
            fun off() = !org.oceanlive.nova.nav.phone.PhoneTripPoll.enabled(c)
            if (wait != null) do delay(wait) while (!off() && !org.oceanlive.nova.nav.phone.PhoneTripPoll.online(c))
            synchronized(phoneLock) {
                if (!kotlin.coroutines.coroutineContext.isActive || planningRef !== ask.ref) return@launch
                if (wait != null && !off()) { planFixed(c, ask, tried + 1); return@launch }
                dropPlanning(c); lastPlan = null
                val line = if (off()) "Trips from your phone are off, so that trip isn't started."
                    else "Couldn't plan the trip from your phone. Send it again."
                clearNoticeLater(line)
                _ui.update {
                    when (it.phase) {
                        NavPhase.IDLE -> it.copy(error = line, gps = null)
                        NavPhase.GUIDING -> it.copy(notice = line)
                        else -> it
                    }
                }
            }
        }
    }

    /** Back from the preview to the search. */
    fun clear() {
        synchronized(phoneLock) {
            planJob?.cancel(); phoneRetryJob?.cancel(); autoStartJob?.cancel(); autoStartJob = null
            app?.let { dropPlanning(it) }           // Cancel while a phone trip is planned: the server is told
            if (_ui.value.phase != NavPhase.GUIDING) { stopsJob?.cancel(); planSeq.incrementAndGet() }
            _ui.update { if (it.phase != NavPhase.GUIDING) NavUi(muted = it.muted, routeRev = it.routeRev) else it }
        }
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
        val trip = engineTrip
        if (trip != clusterTrip) return          // a late fix of a trip that has made way for another
        val s = g.update(f)
        val c = app ?: return
        val blocked = NavNotifications.externalActive
        val e = runCatching { energyStep(c, g.route, s, f.timeMs) }.getOrDefault(EnergyStep(null, null, 0.0))
        _ui.update { if (trip == clusterTrip && (it.phase == NavPhase.GUIDING || it.phase == NavPhase.ARRIVED))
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
            org.oceanlive.nova.icc.IccClusterNav.offer(c, turn, trip)
        }
        if (s.arrived) {
            // (only this trip: a late fix can start the timer after End, when another preview or trip may follow)
            if (arrivedJob?.isActive != true) arrivedJob = scope.launch {
                delay(ARRIVED_END_MS)
                synchronized(phoneLock) { if (tripHeld && clusterTrip == trip) end(c) else Unit }
            }
            return
        }
        // back on the route for a while: the next time the car leaves it, that is news again
        if (gate.seen(f.timeMs, s.matched && !s.offRoute)) announcedReroute = false
        if (s.offRoute) reroute(c, f, trip) else {
            releaseDisplay()
            rerouteNotice?.let { n ->
                if (!_ui.value.rerouting) { rerouteNotice = null; _ui.update { if (it.notice == n) it.copy(notice = null) else it } }
            }
        }
    }

    private fun releaseDisplay() {
        if (displayHeld) { displayHeld = false; org.oceanlive.nova.icc.IccClusterNav.holdForReroute(false) }
    }

    /** Whether [trip] is still the one guiding, in [u]. */
    private fun guiding(trip: Long, u: NavUi) = trip == clusterTrip && u.phase == NavPhase.GUIDING

    /** A new route for [trip] from where the car is; dropped when that trip has ended or made way for another meanwhile. */
    private fun reroute(c: Context, f: Fix, trip: Long) {
        if (rerouteJob?.isActive == true || !guiding(trip, _ui.value)) return
        val now = f.timeMs
        if (!gate.mayAsk(now)) {
            if (gate.lost > 1 && !displayHeld) { displayHeld = true; org.oceanlive.nova.icc.IccClusterNav.holdForReroute(true) }
            return
        }
        gate.asked(now)
        if (!announcedReroute) { announcedReroute = true; say(c, "Rerouting.") }
        val dest = _ui.value.destination ?: return
        val raw = NavLocation.last
        rerouteNotice = REROUTING
        _ui.update { if (guiding(trip, it)) it.copy(rerouting = true, notice = REROUTING) else it }
        // the old route's distance is wrong now: the driver display holds (and clears after 15 s); the reroute lets go of it
        displayHeld = false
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
                org.oceanlive.nova.route.DriveTime.shareLimits(listOf(reply), _ui.value.route)   // the rest of the same road: the arrival doesn't jump
                val r = NavApi.parseRoute(reply)
                val inp = planInputs
                val profile = NavEnergy.profileOf(reply, inp?.cruiseCapKmh ?: 0.0, inp?.speedFactor ?: 1.0, NavEnergy.topSpeedOf(profileName))
                val moved = ahead.take(NavApi.MAX_VIA).mapIndexed { k, st -> st.copy(alongM = r.legEndM.getOrElse(k) { Double.NaN }) }
                withContext(engineThread) {
                    if (!guiding(trip, _ui.value)) throw kotlinx.coroutines.CancellationException("the trip is over")
                    install(r, profile, moved, keepFactor = true, rerouted = true)
                    // released before any fix on the new route offers its snapshot, so that one goes out at once
                    org.oceanlive.nova.icc.IccClusterNav.holdForReroute(false)
                }
                rerouteNotice = null
                _ui.update { if (guiding(trip, it)) it.copy(route = r, routeRev = it.routeRev + 1, rerouting = false, notice = null, stops = moved) else it }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                val tell = kotlinx.coroutines.withContext(engineThread) { gate.failed() }
                val (shown, spoken) = rerouteFailure(e)
                if (tell) say(c, spoken)
                rerouteNotice = shown
                _ui.update { if (guiding(trip, it)) it.copy(rerouting = false, notice = shown) else it }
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
            step.street.ifBlank { step.instruction }, APP)
    }

    /** [Maneuver.app] of Driftwood's own turn-by-turn. */
    const val APP = "Driftwood"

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
    /** Ends the line about a phone trip that couldn't be planned yet. */
    private const val TRY_AGAIN = "Driftwood will try your phone's trip again."
    private const val NO_CONNECTION = "No connection: keep following the road"
}
