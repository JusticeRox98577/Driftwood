package org.oceanlive.nova.route

import android.annotation.SuppressLint
import android.content.Context
import android.location.LocationManager
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Prefs
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.car.TripLog
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.cluster.ClusterConfig
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.nav.energy.TripEnergy
import org.oceanlive.nova.obd.Battery
import org.oceanlive.nova.obd.Obd
import java.io.File

/**
 * The route planner: from the car's position and battery to a destination, with charging stops. Found by the copilot
 * at run time (copilot/CopilotCarAndroid.plannerOrNull) through [RoutePlannerApi]; the Route screen uses [state],
 * [search] and [planAsync].
 *
 * Signed in to Ocean Live, each step goes through Ocean Live's map gateway first (route/MapGateway.kt; it keeps
 * no logs), with the public services below as the fallback.
 * Steps: geocode (Nominatim) -> route with elevation (Valhalla; OSRM + Open-Meteo elevation as the fallback) ->
 * forecast along the route (Open-Meteo) -> DC chargers along the route (Overpass) -> energy per km
 * (EnergyModel, fitted to the owner's trips) -> stops (StopPlanner with ChargeCurve). All off the main thread.
 * The car's position goes only to the routing service (the start rounded to ~100 m): the map gateway when signed
 * in, else the public routers. It never goes to the copilot server.
 */
object RoutePlanner : RoutePlannerApi {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow<PlannerState>(PlannerState.Idle)
    val state: StateFlow<PlannerState> = _state.asStateFlow()

    private val planLock = Mutex()
    @Volatile private var fit: EnergyFit? = null
    @Volatile private var curve: ChargeCurve = ChargeCurve.OCEAN_DEFAULT
    @Volatile private var watching = false
    private var job: Job? = null

    /** Keeps the energy fit and charge curve current: refits (debounced 5 s) whenever the trip log changes. Idempotent. */
    fun start(context: Context) {
        if (watching) return
        watching = true
        val app = context.applicationContext
        scope.launch {
            combine(TripLog.trips, TripLog.charges) { t, c -> t to c }.collectLatest { (t, c) ->
                delay(5_000)
                refit(app, t, c)
            }
        }
    }

    private fun refit(app: Context, trips: List<org.oceanlive.nova.car.Trip>, charges: List<org.oceanlive.nova.car.ChargeSession>) {
        val nominal = runCatching { Battery.of(Prefs(app).obdBattery).usableKwh }.getOrDefault(Battery.BIG.usableKwh)
        fit = EnergyModel.fit(trips.map { TripObservation.from(it) }, charges, nominal)
        curve = ChargeCurve.learn(charges)
    }

    /** The current fit (fitted now if the watcher hasn't run yet). */
    fun currentFit(context: Context): EnergyFit = fit ?: run {
        refit(context.applicationContext, TripLog.trips.value, TripLog.charges.value); fit!!
    }

    fun prefs(context: Context) = RoutePrefs(context)

    /** The planner's disk cache (also used by the copilot's charger and weather lookups). */
    fun cache(c: Context) = RouteCache(File(c.applicationContext.cacheDir, "route"))

    /**
     * Place search for the screen (on submit only). Recents and favourites whose name matches come first; offline,
     * they are still returned (the search error is raised only when nothing local matches either). The result's
     * smartUnavailable says why the web search wasn't used (the note under the list).
     */
    suspend fun search(context: Context, query: String): Geocoder.Result = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val p = RoutePrefs(app)
        val q = query.trim().lowercase()
        val local = (p.favourites + p.recents).filter { q.isNotEmpty() && it.name.lowercase().contains(q) }.distinctBy { it.name to it.lat }
        val here = locate(app)
        // a business search waits for the gateway's web search (it takes a few seconds); distances from the car itself
        val remote = try { Geocoder.searchResult(app, query, here, cache(app), p, timeoutMs = SCREEN_SEARCH_MS, waitForSmart = true) }
        catch (e: RouteException) { if (local.isEmpty()) throw e else Geocoder.Result(emptyList()) }
        remote.copy(places = local + org.oceanlive.nova.nav.PlaceList.measured(remote.places, here))
    }

    /** The Route screen waits this long for a search (a business search on a cache miss takes 10-45 s). */
    const val SCREEN_SEARCH_MS = 55_000L

    /**
     * The places [text] may mean, for the copilot to choose from (navigate_to, plan_route): typed coordinates or a
     * favourite / recent of that name alone (the driver's own places), else the search results nearest first with
     * distances from the car, and whether those are map guesses only where the web search should have answered
     * ([Geocoder.Result.webMissed]). The copilot never takes the first one blindly (copilot/CopilotPlaces.decide).
     */
    suspend fun lookup(context: Context, text: String, timeoutMs: Long): Geocoder.Result = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val p = RoutePrefs(app)
        val t = text.trim().removePrefix("my ").trim()
        Place.parseCoords(t)?.let { return@withContext Geocoder.Result(listOf(it)) }
        (p.favourites + p.recents).firstOrNull { it.name.equals(t, ignoreCase = true) }?.let { return@withContext Geocoder.Result(listOf(it)) }
        val here = locate(app)
        val r = Geocoder.searchResult(app, t, here, cache(app), p, timeoutMs, waitForSmart = true)
        r.copy(places = org.oceanlive.nova.nav.PlaceList.measured(r.places, here))
    }

    /** The copilot's plan to a place it already resolved (with [lookup]): no second search. */
    override suspend fun planPlace(context: Context, dest: Place, startSocPct: Double?, reservePct: Double?, budgetMs: Long?): RoutePlan {
        val app = context.applicationContext
        val dl = Deadline.inMs(budgetMs)
        val r = planTo(app, dest.copy(hit = null), startSocPct?.coerceIn(1.0, 100.0), quiet = true, reservePct = reservePct?.coerceIn(0.0, 90.0), deadline = dl)
        return PlanBuilder.toRoutePlan(r, label(dest))
    }

    /** Plans to [dest] in the background for the screen; the result arrives in [state]. A new call replaces a running one. */
    fun planAsync(context: Context, dest: Place) {
        val app = context.applicationContext
        job?.cancel()
        job = scope.launch {
            try { planTo(app, dest) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { /* planTo already put the failure in state */ }
        }
    }

    /** The screen's Cancel: stops the screen's own plan (a copilot plan runs quietly and is not touched). */
    fun cancel() { job?.cancel(); _state.value = PlannerState.Idle }

    fun clear() { if (_state.value !is PlannerState.Working) _state.value = PlannerState.Idle }

    /** Words for the driver for an unexpected failure (never a Java class name). */
    internal fun failureText(e: Throwable): String = when (e) {
        is java.net.SocketTimeoutException -> "The route services took too long to answer. Try again in a moment."
        is java.io.IOException -> "Couldn't reach the route services. Check the connection."
        else -> "The route could not be planned. Try again."
    }

    /**
     * Plans from the car to [dest]; updates [state] as it goes. Throws [RouteException] with a message for the driver.
     * [quiet] (the copilot): no progress on the Route screen, no recent added, no wait behind the screen's plan; a
     * finished plan is shown on the screen only if the screen has nothing of its own. [reservePct] overrides the
     * arrival reserve setting (never lower than it); [deadline] limits the whole plan (partial data past it).
     */
    suspend fun planTo(context: Context, dest: Place, startSocPct: Double? = null, quiet: Boolean = false,
                       reservePct: Double? = null, deadline: Deadline = Deadline.NONE): PlanResult = withContext(Dispatchers.Default) {
        val app = context.applicationContext
        start(app)
        if (quiet) {
            val r = try { doPlan(app, dest, startSocPct, reservePct, deadline) { } }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: RouteException) { throw e }
            catch (e: Exception) { throw RouteException(failureText(e)) }
            _state.compareAndSet(PlannerState.Idle, PlannerState.Done(r))
            return@withContext r
        }
        planLock.withLock {
            try {
                val r = doPlan(app, dest, startSocPct, reservePct, deadline) { s -> _state.value = PlannerState.Working(s, dest) }
                _state.value = PlannerState.Done(r)
                withContext(Dispatchers.IO) { RoutePrefs(app).addRecent(dest) }
                r
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Cancelled (Cancel tapped, a new plan): never leave the screen stuck on a step.
                if (_state.value is PlannerState.Working) _state.value = PlannerState.Idle
                throw e
            } catch (e: RouteException) {
                _state.value = PlannerState.Failed(e.message ?: "The route could not be planned.", dest); throw e
            } catch (e: Exception) {
                val msg = failureText(e)
                _state.value = PlannerState.Failed(msg, dest); throw RouteException(msg)
            }
        }
    }

    private suspend fun doPlan(app: Context, dest: Place, startSocOverride: Double?, reserveOverride: Double?, dl: Deadline,
                               step: (String) -> Unit): PlanResult {
        val prefs = withContext(Dispatchers.IO) { RoutePrefs(app) }
        val cache = cache(app)
        withContext(Dispatchers.IO) { ClusterConfig.load(app); cache.prune() }

        step("Finding the car's position…")
        // The start goes to the public routing servers: rounded to ~100 m (3 decimals), as the route cache key already is.
        val here = locate(app)?.let { LatLon(Math.round(it.lat * 1000) / 1000.0, Math.round(it.lon * 1000) / 1000.0) }
            ?: throw RouteException("No GPS position yet. Try again in a moment.", "no_location")
        val notes = ArrayList<String>()
        val signals = Hub.signals.value
        // a reading that can't be one (0 from a dead read) is skipped, as in Navigate (TripEnergy.validSoc)
        val soc = startSocOverride ?: TripEnergy.validSoc(signals[CarKeys.SOC]) ?: TripEnergy.validSoc(Obd.state.value.snapshot.soc)
            ?: TripEnergy.validSoc(Obd.recentSoc())?.also { notes.add("Battery level from the car's last reading: ${Math.round(it)} %.") }
            ?: 80.0.also { notes.add("Battery level unknown: planned from 80 %.") }
        val carC = signals[CarKeys.OUTSIDE_C]?.takeIf { it.isFinite() && it in -50.0..60.0 }
        // no forecast and no sensor (this car reads none): a cautious seasonal value, never a neutral 18 °C
        val seasonal = if (carC == null) seasonalC(here.lat) else null
        val outsideC = carC ?: seasonal

        step("Planning the route…")
        val profile = Router.route(app, here, dest.pos, cache, prefs, dl)
        if (profile.totalKm < 0.2) throw RouteException("You're already there.", "too_close")

        step("Checking the weather on the way…")
        val departS = System.currentTimeMillis() / 1000
        val (wx, hasWeather) = WeatherAlong.fetch(app, profile, departS, cache, prefs, outsideC, dl)

        val metric = ClusterConfig.settings.value.units == Units.KM
        val reserve = maxOf(prefs.reservePct.toDouble(), reserveOverride ?: 0.0).coerceAtMost(90.0)
        val opts = PlanOptions(reserve, prefs.stopMinPct.toDouble(), prefs.minChargerKw.toDouble(), prefs.cautiousZ.toDouble(), metric,
            Units.fahrenheit(ClusterConfig.settings.value.units))

        // Trips well within range need no charger search: judged with the fitted model and the weather (cautious
        // consumption), not a fixed Wh/km, so a cold or windy trip that needs a stop still gets its chargers.
        val fit = currentFit(app)
        val needPct = PlanBuilder.cautiousNeedPct(profile, wx, fit, opts.cautiousZ)
        var search = ChargerSearch.SKIPPED
        val near = if (soc - needPct >= reserve + 5) emptyList() else {
            step("Looking for chargers along the route…")
            val got = CorridorFetch.fetch(app, profile, cache, prefs, dl) { k, n -> if (n > 1) step("Looking for chargers along the route ($k of $n)…") }
            search = got.search
            CorridorChargers.project(got.chargers, profile)
        }

        step("Working out the stops…")
        return PlanBuilder.build(here, dest, profile, wx, fit, curve, near, soc, opts, notes, hasWeather, search = search,
            seasonalTempC = seasonal)
    }

    /** The cautious seasonal outside temperature for today at [lat] (EnergyModel.seasonalC). */
    internal fun seasonalC(lat: Double?): Double =
        EnergyModel.seasonalC(java.util.Calendar.getInstance().get(java.util.Calendar.MONTH) + 1, lat)

    /** The current charge curve (learnt from the owner's sessions). */
    fun currentCurve(): ChargeCurve = curve

    /**
     * Charging stops for a route the Navigate tab already has ([profile], built from the gateway's answer): the same
     * steps as [planTo] after the routing (weather on the way, DC chargers along the route, [PlanBuilder.build] with
     * the owner's settings), within [budgetMs]. Doesn't touch the Route screen's state or recents.
     */
    suspend fun planStops(context: Context, profile: RouteProfile, dest: Place, startSocPct: Double, budgetMs: Long = 40_000): PlanResult =
        withContext(Dispatchers.Default) {
            val app = context.applicationContext
            start(app)
            val dl = Deadline.inMs(budgetMs)
            val prefs = withContext(Dispatchers.IO) { RoutePrefs(app) }
            val cache = cache(app)
            withContext(Dispatchers.IO) { ClusterConfig.load(app) }
            val carC = Hub.signals.value[CarKeys.OUTSIDE_C]?.takeIf { it.isFinite() && it in -50.0..60.0 }
            val seasonal = if (carC == null) seasonalC(profile.start.lat) else null
            val metric = ClusterConfig.settings.value.units == Units.KM
            val opts = PlanOptions(prefs.reservePct.toDouble(), prefs.stopMinPct.toDouble(), prefs.minChargerKw.toDouble(), prefs.cautiousZ.toDouble(), metric,
                Units.fahrenheit(ClusterConfig.settings.value.units))
            // the forecast and the charger search at the same time: a slow forecast must not starve the chargers
            val (wxGot, got) = kotlinx.coroutines.coroutineScope {
                val w = async { WeatherAlong.fetch(app, profile, System.currentTimeMillis() / 1000, cache, prefs, carC ?: seasonal, dl) }
                val ch = async { CorridorFetch.fetch(app, profile, cache, prefs, dl) }
                w.await() to ch.await()
            }
            val (wx, hasWeather) = wxGot
            val near = CorridorChargers.project(got.chargers, profile)
            PlanBuilder.build(profile.start, dest, profile, wx, currentFit(app), curve, near, startSocPct, opts, emptyList(), hasWeather,
                search = got.search, seasonalTempC = seasonal)
        }

    /** [RoutePlannerApi] for the copilot: a favourite/recent by name, typed coordinates, else the best search hit. */
    override suspend fun plan(context: Context, destination: String): RoutePlan = plan(context, destination, null)

    override suspend fun plan(context: Context, destination: String, startSocPct: Double?): RoutePlan =
        plan(context, destination, startSocPct, null, null)

    override suspend fun plan(context: Context, destination: String, startSocPct: Double?, reservePct: Double?, budgetMs: Long?): RoutePlan {
        val app = context.applicationContext
        val dl = Deadline.inMs(budgetMs)
        val dest = resolve(app, destination, dl.ms(15_000, keep = 10_000))
        val r = planTo(app, dest, startSocPct?.coerceIn(1.0, 100.0), quiet = true, reservePct = reservePct?.coerceIn(0.0, 90.0), deadline = dl)
        return PlanBuilder.toRoutePlan(r, label(dest))
    }

    /**
     * The destination text as a place: favourites by name first (so "home" works), then recents the driver chose
     * on the Route screen, then Nominatim. [timeoutMs] limits the search.
     */
    suspend fun resolve(context: Context, text: String, timeoutMs: Long = 15_000): Place = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val p = RoutePrefs(app)
        val t = text.trim().removePrefix("my ").trim()
        Place.parseCoords(t)?.let { return@withContext it }
        (p.favourites + p.recents).firstOrNull { it.name.equals(t, ignoreCase = true) }?.let { return@withContext it }
        Geocoder.search(app, t, locate(app), cache(app), p, timeoutMs).firstOrNull()
            ?: throw RouteException("Couldn't find \"${t.take(60)}\".", "not_found")
    }

    /** A short name for a place: "Kalamazoo, Michigan" from Nominatim's long display name. */
    fun label(p: Place): String {
        val parts = p.detail?.split(", ")?.filter { it.isNotBlank() } ?: return p.name
        if (parts.size <= 2) return parts.joinToString(", ")
        // name, then the state/region (skipping counties and postcodes)
        val region = parts.drop(1).dropLast(1).lastOrNull { !it.contains("County") && it.none(Char::isDigit) }
        return listOfNotNull(parts[0], region?.takeIf { it != parts[0] }).joinToString(", ")
    }

    /** The car's position: the live map's fix (under 10 min old), else a last-known fix under an hour old. */
    @SuppressLint("MissingPermission")
    internal fun locate(app: Context): LatLon? {
        val nowNs = SystemClock.elapsedRealtimeNanos()
        fun age(l: android.location.Location) = (nowNs - l.elapsedRealtimeNanos).takeIf { l.elapsedRealtimeNanos in 1..nowNs }?.div(1_000_000L)
        org.oceanlive.nova.nav.LiveMap.location.value?.let { l -> if ((age(l) ?: Long.MAX_VALUE) < 10 * 60_000L) return LatLon(l.latitude, l.longitude) }
        val lm = app.getSystemService(LocationManager::class.java) ?: return null
        val best = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .mapNotNull { l -> age(l)?.let { l to it } }
            .minByOrNull { it.second }
        return best?.takeIf { it.second < 60 * 60_000L }?.first?.let { LatLon(it.latitude, it.longitude) }
    }
}
