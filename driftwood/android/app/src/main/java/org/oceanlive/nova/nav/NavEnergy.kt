package org.oceanlive.nova.nav

import android.content.Context
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.nav.energy.ChargeStop
import org.oceanlive.nova.nav.energy.ChargeStops
import org.oceanlive.nova.nav.energy.EcoRule
import org.oceanlive.nova.nav.energy.EnergyConditions
import org.oceanlive.nova.nav.energy.ReserveLevel
import org.oceanlive.nova.nav.energy.ReserveRule
import org.oceanlive.nova.nav.energy.ScoredRoute
import org.oceanlive.nova.nav.energy.TripEnergy
import org.oceanlive.nova.nav.guide.NavRoute
import org.oceanlive.nova.obd.Obd
import org.oceanlive.nova.route.EnergyFit
import org.oceanlive.nova.route.GatewayParse
import org.oceanlive.nova.route.PlanBuilder
import org.oceanlive.nova.route.PlanResult
import org.oceanlive.nova.route.Place
import org.oceanlive.nova.route.ProfileBuilder
import org.oceanlive.nova.route.RouteProfile
import org.oceanlive.nova.route.RoutePlanner
import org.oceanlive.nova.route.RoutePrefs
import org.oceanlive.nova.route.RouteWeather
import org.oceanlive.nova.route.SegmentWeather
import org.oceanlive.nova.route.StopPlanner
import org.oceanlive.nova.route.WeatherAlong

/** Fastest or Eco, as the preview labels a route. */
enum class OptionKind { FASTEST, ECO }

/**
 * One route the preview offers: the route to guide on, its energy profile (null when it couldn't be scored), the
 * gateway profile asked for it from now on (through charging stops, reroutes), and what the battery does on it.
 */
data class RouteOption(
    val kind: OptionKind,
    val route: NavRoute,
    val profile: RouteProfile?,
    val apiProfile: String,
    val kwh: Double? = null,
    /** Battery % on arrival at the destination (after any charging stops), null when the battery % is unknown: an estimate (the model's mean). */
    val arrivalPct: Double? = null,
    val reserve: ReserveLevel = ReserveLevel.OK,
    val warning: String? = null,
    val stops: List<ChargeStop> = emptyList(),
    val chargeMinutes: Double = 0.0,
    /** Eco against Fastest: "+6 min, +9% battery". */
    val delta: String? = null,
    /** About the charging stops: why there are none when the trip needs some. */
    val stopsNote: String? = null,
    /** The trip needs charging (judged at cautious consumption) and stops weren't planned yet. */
    val needsCharging: Boolean = false,
    /** The estimate's spread: arrival % if consumption runs one sd high ([arrivalLowPct]) or low ([arrivalHighPct]). */
    val arrivalLowPct: Double? = null,
    val arrivalHighPct: Double? = null,
    /** Arrival % at the owner's cautious consumption (mean + z sd): what the reserve warning is judged on. */
    val cautiousPct: Double? = null,
    /** The estimate assumes the eco costing's top speed (its own route; an alternate of the fastest answer isn't capped). */
    val capped: Boolean = apiProfile == NavApi.PROFILE_ECO,
) {
    val minutes: Double get() = route.totalMin + chargeMinutes

    /** "est. 22% (10–34%)": the card's label for the arrival battery, or null without one. */
    val rangeText: String? get() = NavEnergy.rangeText(arrivalLowPct, arrivalHighPct)
}

/** The battery and planning settings a preview is scored with. */
data class EnergyInputs(
    val fit: EnergyFit,
    val socPct: Double?,
    val tempC: Double?,
    val reservePct: Double,
    val stopMinPct: Double,
    val cautiousZ: Double,
    val cruiseCapKmh: Double = 0.0,
    val speedFactor: Double = 1.0,
    /** The forecast along the trip (fetched once, applied to each route), null without one. */
    val weather: RouteWeather? = null,
    /** [tempC] is a cautious seasonal value (no forecast, no car sensor): the estimate is less sure. */
    val seasonalTemp: Boolean = false,
) {
    val cond: EnergyConditions get() = EnergyConditions.of(fit, tempC)

    /** The conditions for [p]: the forecast on its segments when there is one, departing at [departUnixS]. */
    fun condFor(p: RouteProfile?, departUnixS: Long = System.currentTimeMillis() / 1000): EnergyConditions =
        if (p == null || weather == null) cond else cond.copy(wx = weather.on(p, departUnixS))
}

/**
 * Battery on the Navigate tab, the Android side: the car's battery % and temperature, the gateway calls for Fastest,
 * Eco and the route through charging stops, and the planner for the stops. The arithmetic is in nav/energy (pure).
 */
object NavEnergy {
    /** The car's battery % for planning (head unit, else the OBD adapter, also its last reading), guarded: null when it can't be right. */
    fun carSoc(): Double? = TripEnergy.validSoc(Hub.signals.value[CarKeys.SOC]) ?: TripEnergy.validSoc(Obd.recentSoc())

    /** The car's battery % and its source (TripEnergy.SOC_HEAD / SOC_OBD), staying on [prefer] while it answers. Live only: it measures the drive. */
    fun carSocSourced(prefer: Int): Pair<Double, Int>? =
        TripEnergy.pickSoc(Hub.signals.value[CarKeys.SOC], Obd.state.value.snapshot.soc, prefer)

    fun carTempC(): Double? = Hub.signals.value[CarKeys.OUTSIDE_C]?.takeIf { it.isFinite() && it in -50.0..60.0 }

    /**
     * Everything a preview is scored with, now (the forecast comes later, in [plan]). Without the car's outside
     * temperature (this car reads none) a cautious seasonal one, never a neutral 18 °C with no heating. Blocking
     * (SharedPreferences): off the main thread.
     */
    fun inputs(c: Context): EnergyInputs {
        val p = RoutePrefs(c)
        val car = carTempC()
        val lat = runCatching { LiveMap.location.value?.latitude }.getOrNull()
        return EnergyInputs(RoutePlanner.currentFit(c), carSoc(), car ?: RoutePlanner.seasonalC(lat), p.reservePct.toDouble(), p.stopMinPct.toDouble(),
            p.cautiousZ.toDouble(), p.cruiseCapKmh.toDouble(), p.speedFactor.toDouble(), seasonalTemp = car == null)
    }

    /**
     * Pure: a gateway route (or one of its alternates) as the planner's ~1 km energy profile; null when unusable.
     * [topSpeedKmh]: the Eco route's top speed (its cruise speed is capped there, as its card says).
     */
    fun profileOf(o: JSONObject, cruiseCapKmh: Double = 0.0, speedFactor: Double = 1.0, topSpeedKmh: Double = 0.0): RouteProfile? = runCatching {
        ProfileBuilder.build(GatewayParse.route(o).first, cruiseCapKmh = cruiseCapKmh, speedFactor = speedFactor, topSpeedKmh = topSpeedKmh)
    }.getOrNull()

    /** The cruise cap of a gateway profile: Eco's top speed for "eco", none for the fastest. */
    fun topSpeedOf(apiProfile: String): Double = if (apiProfile == NavApi.PROFILE_ECO) NavApi.ECO_TOP_SPEED_KMH.toDouble() else 0.0

    /** A route candidate before scoring. */
    class Candidate(val route: NavRoute, val profile: RouteProfile?, val apiProfile: String)

    /** Pure: the candidates of one gateway reply: its main route and each alternate, timed alike ([DriveTime.shareLimits]). */
    fun candidatesOf(o: JSONObject, apiProfile: String, inp: EnergyInputs): List<Candidate> {
        val out = ArrayList<Candidate>()
        val top = topSpeedOf(apiProfile)
        org.oceanlive.nova.route.DriveTime.shareLimits(listOf(o))
        out.add(Candidate(NavApi.parseRoute(o), profileOf(o, inp.cruiseCapKmh, inp.speedFactor, top), apiProfile))
        val alts = o.optJSONArray("alternates")
        if (alts != null) for (i in 0 until alts.length()) {
            val a = alts.optJSONObject(i) ?: continue
            val r = runCatching { NavRoute.fromGateway(a.put("attribution", o.optString("attribution"))) }.getOrNull() ?: continue
            out.add(Candidate(r, profileOf(a, inp.cruiseCapKmh, inp.speedFactor, top), apiProfile))
        }
        return out
    }

    /** Pure: "est. 10–34%" from the arrival spread, or null. */
    fun rangeText(low: Double?, high: Double?): String? {
        if (low == null || high == null || !low.isFinite() || !high.isFinite()) return null
        return "est. ${Math.round(low)}–${Math.round(high)}%"
    }

    /**
     * Pure: the warning line for an arrival estimate: judged on the cautious figure ([cautious], the owner's mean + z
     * sd), worded with it when the mean alone would look fine ("could arrive with as little as 8%").
     */
    fun warningText(level: ReserveLevel, mean: Double, cautious: Double, reservePct: Double): String? = when {
        level == ReserveLevel.OK -> null
        mean >= reservePct && cautious >= 0 ->
            "Could arrive with as little as ${Math.round(cautious).coerceAtLeast(0)}%, below your ${Math.round(reservePct)}% reserve"
        else -> ReserveRule.text(level, minOf(mean, cautious), reservePct)
    }

    /** The line when a trip needs charging and no plan came: never the green "fine" estimate. */
    const val CHARGING_NEEDED = "Charging needed on the way"

    /**
     * Pure: [o] when it needs charging but no charging plan could be made: the warning says so ([CHARGING_NEEDED]) and
     * the reserve level is at least "below reserve"; [note] says why (no charger found, or the charger search failed).
     */
    fun noPlan(o: RouteOption, note: String?): RouteOption {
        val level = if (o.reserve == ReserveLevel.OK) ReserveLevel.BELOW_RESERVE else o.reserve
        return o.copy(needsCharging = false, reserve = level, warning = CHARGING_NEEDED, stopsNote = note ?: "No charging plan found for this route.")
    }

    /**
     * Pure: the line while the stops are being looked for. The search starts when the cautious arrival is under the
     * reserve plus 5 %, so the card's own (likely) figure can still look fine: then the line says why it looks anyway.
     */
    fun findingText(o: RouteOption, reservePct: Double): String {
        val a = o.arrivalPct
        val r = "your ${Math.round(reservePct)}% reserve"
        return if (a != null && a >= reservePct) "You would arrive close to $r. Looking for charging stops…"
        else "You would arrive below $r. Looking for charging stops…"
    }

    /** One route's search for charging stops may take this long in all (the planner's 40 s, then the route through them). */
    const val STOPS_LIMIT_MS = 75_000L
    const val STOPS_TOO_SLOW = "The search for charging stops took too long. Check your chargers before you go."

    /**
     * [find]'s answer for [o], or [noPlan] with a plain word when it fails, takes over [limitMs] or a request inside it
     * ran out of time (which arrives as a cancellation, and used to leave the preview searching for ever).
     */
    internal suspend fun stopsOrWord(o: RouteOption, limitMs: Long = STOPS_LIMIT_MS, find: suspend () -> RouteOption): RouteOption {
        val got = try { withTimeoutOrNull(limitMs) { find() } }
            catch (e: kotlinx.coroutines.CancellationException) { kotlinx.coroutines.currentCoroutineContext().ensureActive(); null }
            catch (e: Exception) { return noPlan(o, "Couldn't plan charging stops: ${failWord(e)}.") }
        return when { got == null -> noPlan(o, STOPS_TOO_SLOW); got.needsCharging -> noPlan(got, null); else -> got }
    }

    /** Pure: why it failed, for the driver: our own words when there are some, never Java's ("Unable to resolve host"). */
    private fun failWord(e: Exception): String = when (e) {
        is NavApi.NavError, is org.oceanlive.nova.route.RouteException -> e.message?.trimEnd('.')?.ifBlank { null }
        is java.io.IOException -> null
        else -> "something went wrong"
    } ?: "no connection to the map service"

    /**
     * Pure: Fastest and (when it saves enough) Eco from the candidates, each with its energy, arrival battery %,
     * reserve warning and whether it needs charging. The first candidate is the gateway's fastest answer.
     */
    fun options(cands: List<Candidate>, inp: EnergyInputs, departUnixS: Long = System.currentTimeMillis() / 1000): List<RouteOption> {
        if (cands.isEmpty()) return emptyList()
        val conds = cands.map { inp.condFor(it.profile, departUnixS) }
        val est = cands.mapIndexed { i, c -> c.profile?.let { TripEnergy.estimate(it, conds[i], inp.fit) } }
        val kwh = est.map { it?.kwh }
        val usable = inp.cond.usableKwh
        val scored = cands.indices.filter { kwh[it] != null }.map { ScoredRoute(it, cands[it].route.totalMin, cands[it].route.totalKm, kwh[it]!!) }
        // Fastest is the quickest route by its driving time (route/DriveTime), scored or not: a route whose energy couldn't be scored
        // (no profile) must not hand the Fastest card to a slower alternate; then there is no Eco to compare
        val quickest = cands.indices.minWith(compareBy<Int> { cands[it].route.totalMin.takeIf { m -> m.isFinite() } ?: Double.MAX_VALUE }.thenBy { it })
        val d = EcoRule.decide(scored, usable)?.takeIf { it.fastest == quickest }
        val fastestIdx = d?.fastest ?: quickest
        fun option(i: Int, kind: OptionKind, delta: String?): RouteOption {
            val c = cands[i]
            val soc = inp.socPct
            val e = est[i]
            // an estimate, shown as one: the mean, the spread of one sd either way, and the cautious figure (mean + z sd)
            // that the reserve warning and the charging decision are judged on
            val sd = (e?.sdKwh ?: 0.0) * (if (inp.seasonalTemp && inp.weather == null) 1.25 else 1.0)
            fun at(k: Double) = if (soc != null && e != null) soc - TripEnergy.pct(k, usable) else null
            val arrival = e?.let { at(it.kwh) }
            val cautious = e?.let { at(it.kwh + inp.cautiousZ * sd) }
            val level = cautious?.let { ReserveRule.level(it, inp.reservePct) } ?: ReserveLevel.OK
            val needs = soc != null && c.profile != null && needsCharging(c.profile, inp, soc, conds[i])
            // an alternate of the fastest answer picked as Eco: its stops and reroutes are asked for as Eco all the same
            val ask = if (kind == OptionKind.ECO) NavApi.PROFILE_ECO else NavApi.PROFILE_FASTEST
            return RouteOption(kind, c.route, c.profile, ask, kwh[i], arrival, level,
                if (arrival != null && cautious != null) warningText(level, arrival, cautious, inp.reservePct) else null,
                delta = delta, needsCharging = needs,
                arrivalLowPct = e?.let { at(it.kwh + sd) }, arrivalHighPct = e?.let { at(it.kwh - sd) }, cautiousPct = cautious,
                capped = c.apiProfile == NavApi.PROFILE_ECO)
        }
        val out = arrayListOf(option(fastestIdx, OptionKind.FASTEST, null))
        if (d?.eco != null) out.add(option(d.eco, OptionKind.ECO, EcoRule.deltaText(d, inp.socPct != null)))
        return out
    }

    /**
     * Pure: whether the trip needs a charging stop, by the planner's own rule (RoutePlanner.doPlan): the battery
     * after the drive at cautious consumption (the fitted model plus [EnergyInputs.cautiousZ] sd) is under the
     * reserve plus 5 %.
     */
    fun needsCharging(p: RouteProfile, inp: EnergyInputs, socPct: Double, cond: EnergyConditions = inp.condFor(p)): Boolean {
        val wx = cond.wxFor(p.size) ?: SegmentWeather(FloatArray(p.size) { inp.tempC?.toFloat() ?: Float.NaN }, FloatArray(p.size))
        val need = PlanBuilder.cautiousNeedPct(p, wx, inp.fit, inp.cautiousZ)
        return socPct - need < inp.reservePct + 5
    }

    /** An optional second route gets this much longer once the needed one is there. */
    private const val OPTIONAL_WAIT_MS = 3_000L
    /** The Eco request for a free-text destination, asked only after the fastest answer. */
    private const val ECO_AFTER_MS = 6_000L

    /** The optional [reply], or null (and it's cancelled) when it takes over [waitMs]: it never holds up a route that is ready. */
    internal suspend fun <T : Any> optional(reply: Deferred<T?>, waitMs: Long = OPTIONAL_WAIT_MS): T? {
        val got = withTimeoutOrNull(waitMs) { reply.await() }
        if (got == null) reply.cancel()
        return got
    }

    /**
     * Fastest (with up to two alternates) and Eco from the gateway, scored. Eco is asked in parallel when the
     * destination is a point; after the fastest answer when it's free text (the gateway resolves it once). A failed
     * or slow Eco request just leaves Fastest. Throws [NavApi.NavError] when the fastest route fails.
     */
    suspend fun plan(c: Context, fromLat: Double, fromLon: Double, heading: Double?, to: NavPlace?, query: String?, imperial: Boolean,
                     inp0: EnergyInputs): Triple<List<RouteOption>, JSONObject, EnergyInputs> = coroutineScope {
        val eco = if (to != null) async {
            runCatching { NavApi.routeReply(c, fromLat, fromLon, heading, to, null, imperial, profile = NavApi.PROFILE_ECO) }.getOrNull()
        } else null
        val fast = NavApi.routeReply(c, fromLat, fromLon, heading, to, query, imperial, alternates = 2)
        val ecoReply = if (eco != null) optional(eco) else {
            val r = NavApi.parseRoute(fast)
            withTimeoutOrNull(ECO_AFTER_MS) {
                runCatching { NavApi.routeReply(c, fromLat, fromLon, heading, NavPlace("", "", r.lat.last(), r.lon.last()), null, imperial,
                    profile = NavApi.PROFILE_ECO) }.getOrNull()
            }
        }
        org.oceanlive.nova.route.DriveTime.shareLimits(listOfNotNull(fast, ecoReply))
        val cands = candidatesOf(fast, NavApi.PROFILE_FASTEST, inp0) +
            (ecoReply?.let { runCatching { candidatesOf(it, NavApi.PROFILE_ECO, inp0) }.getOrNull() } ?: emptyList())
        // the forecast along the trip (temperature and wind per segment, as the stop planner uses), once for all routes
        val inp = cands.firstNotNullOfOrNull { it.profile }?.let { p -> forecast(c, p, inp0) } ?: inp0
        Triple(options(cands, inp), fast, inp)
    }

    /** [inp] with the forecast along [p] (8 s at most; cached); [inp] as it is when none came. */
    internal suspend fun forecast(c: Context, p: RouteProfile, inp: EnergyInputs): EnergyInputs = runCatching {
        val prefs = RoutePrefs(c)
        WeatherAlong.along(c, p, RoutePlanner.cache(c), prefs, inp.tempC, org.oceanlive.nova.route.Deadline.inMs(8_000))
            ?.let { inp.copy(weather = it) }
    }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; null } ?: inp

    /**
     * Charging stops for [o]: the planner picks them along its profile, then the gateway routes through them (via
     * points as "break" stops, one leg each). Returns the option with the route through the stops, the stops (with
     * where each leg ends), charging minutes and the arrival battery % after them; or with a note when no plan works.
     */
    suspend fun withStops(c: Context, o: RouteOption, dest: NavPlace, fromLat: Double, fromLon: Double, heading: Double?,
                          imperial: Boolean, inp: EnergyInputs): RouteOption {
        val p = o.profile ?: return o.copy(needsCharging = false)
        val soc = inp.socPct ?: return o.copy(needsCharging = false)
        val plan = RoutePlanner.planStops(c, p, Place(dest.name.ifBlank { "Destination" }, dest.lat, dest.lon), soc)
        withoutStops(o, plan)?.let { return it }
        val picked = plan.stops.take(NavApi.MAX_VIA)
        val via = picked.map { NavPlace(it.charger.charger.name, "", it.charger.charger.lat, it.charger.charger.lon) }
        val reply = NavApi.routeReply(c, fromLat, fromLon, heading, dest, null, imperial, via = via, profile = o.apiProfile)
        org.oceanlive.nova.route.DriveTime.shareLimits(listOf(reply), o.route)      // timed like the preview it replaces
        val route = NavApi.parseRoute(reply)
        val vp = profileOf(reply, inp.cruiseCapKmh, inp.speedFactor, topSpeedOf(o.apiProfile))
        return applyPlan(o, plan, route, vp, inp, plan.stops.size > picked.size)
    }

    const val NO_STOP_NEEDED = "No charging stop needed."

    /**
     * Pure: [o] when [plan] has no stops to route through, else null. A feasible plan without stops means the car
     * arrives above the reserve without charging ([needsCharging] looks 5 % above it): [o] as it is. With no plan at
     * all, the trip needs charging: it says so and why (the search note comes first), never a green estimate.
     */
    fun withoutStops(o: RouteOption, plan: PlanResult): RouteOption? = when {
        !plan.feasible -> noPlan(o, plan.notes.take(2).joinToString(" ").ifBlank { null })
        // the search ends with a word; a reserve warning, when there is one, already says how it stands
        plan.stops.isEmpty() -> o.copy(needsCharging = false, stopsNote = if (o.warning == null) NO_STOP_NEEDED else null)
        else -> null
    }

    /**
     * Pure: [o] on the [route] through the planned stops ([vp] its energy profile). The route already drives the
     * detours to the chargers, so the extra time is only the charging and the planner's per-stop overhead. When the
     * reply's legs don't line up with the stops (fewer legs, or one without an end), the planner's own figures are used.
     */
    fun applyPlan(o: RouteOption, plan: PlanResult, route: NavRoute, vp: RouteProfile?, inp: EnergyInputs, more: Boolean): RouteOption {
        val picked = plan.stops.take(NavApi.MAX_VIA)
        val legsOk = route.legEndM.size >= picked.size && (0 until picked.size).all { route.legEndM[it].isFinite() }
        val stops = picked.mapIndexed { k, s ->
            ChargeStop(s.charger.charger.name.ifBlank { "Charger" }, s.charger.charger.lat, s.charger.charger.lon,
                route.legEndM.getOrElse(k) { Double.NaN }, s.arriveSocPct, s.departSocPct, s.chargeMinutes, s.charger.kw)
        }
        val soc = inp.socPct ?: plan.startSocPct
        var arrival = plan.arrivalSocPct
        var withArrivals = stops
        if (vp != null && legsOk) {
            val kms = stops.map { TripEnergy.kmOnProfile(it.alongM, route.totalM, vp) }
            val cond = inp.condFor(vp)
            val (at, end) = ChargeStops.arrivals(soc, stops, kms, vp.totalKm, cond.usableKwh) { a, b -> TripEnergy.energyKwh(vp, cond, a, b) }
            if (at.size == stops.size && at.all { it.isFinite() } && end.isFinite()) {
                withArrivals = stops.mapIndexed { k, s -> s.copy(arrivePct = at[k]) }
                arrival = end
            }
        }
        val level = ReserveRule.level(arrival, inp.reservePct)
        val notes = listOfNotNull(
            if (more) "This trip needs more than ${NavApi.MAX_VIA} stops; only the first ${NavApi.MAX_VIA} are routed. Plan again at the last stop." else null,
            if (!legsOk) "The route through the chargers came back incomplete: battery figures are the planner's estimate." else null)
        return o.copy(route = route, profile = vp ?: o.profile, stops = withArrivals, arrivalPct = arrival, reserve = level,
            warning = ReserveRule.text(level, arrival, inp.reservePct), arrivalLowPct = null, arrivalHighPct = null, cautiousPct = null,
            chargeMinutes = picked.sumOf { it.chargeMinutes } + picked.size * StopPlanner.STOP_OVERHEAD_MIN,
            needsCharging = false, stopsNote = notes.joinToString(" ").ifBlank { null }, capped = o.apiProfile == NavApi.PROFILE_ECO)
    }

    /** A charging stop the owner picked on the phone: where it is, and its power when listed. */
    data class FixedVia(val name: String, val lat: Double, val lon: Double, val kw: Double?)

    /**
     * The route to [dest] through the owner's own charging stops [via] (a trip from the phone: the car never swaps
     * them), on [apiProfile]. For Eco, the fastest route through the same stops is asked too, and when Eco would take
     * much longer (EcoRule's allowance, the route-time fix) the fastest is used with a note (a slow answer to that
     * second question is not waited for). The car works out how far to charge at each stop ([fixedOption]). Throws [NavApi.NavError] when the route fails.
     */
    suspend fun fixedRoute(c: Context, fromLat: Double, fromLon: Double, heading: Double?, dest: NavPlace, via: List<FixedVia>,
                           apiProfile: String, imperial: Boolean, inp0: EnergyInputs): Pair<RouteOption, EnergyInputs> = coroutineScope {
        val places = via.take(NavApi.MAX_VIA).map { NavPlace(it.name, "", it.lat, it.lon) }
        val fastAsync = if (apiProfile == NavApi.PROFILE_ECO) async {
            runCatching { NavApi.routeReply(c, fromLat, fromLon, heading, dest, null, imperial, via = places) }.getOrNull()
        } else null
        val first = NavApi.routeReply(c, fromLat, fromLon, heading, dest, null, imperial, via = places, profile = apiProfile)
        var reply = first
        var profile = apiProfile
        var note: String? = null
        val fast = fastAsync?.let { optional(it) }
        if (fast != null) {
            if (ecoTooSlow(first, fast)) {
                reply = fast; profile = NavApi.PROFILE_FASTEST
                note = "Eco was much slower on this trip, so Driftwood uses the fastest route."
            }
        }
        val route = NavApi.parseRoute(reply)
        val vp = profileOf(reply, inp0.cruiseCapKmh, inp0.speedFactor, topSpeedOf(profile))
        val inp = vp?.let { forecast(c, it, inp0) } ?: inp0
        val kind = if (profile == NavApi.PROFILE_ECO) OptionKind.ECO else OptionKind.FASTEST
        val o = fixedOption(kind, profile, route, vp, via.take(NavApi.MAX_VIA), inp, RoutePlanner.currentCurve())
        val notes = listOfNotNull(note, o.stopsNote).joinToString(" ").ifBlank { null }
        o.copy(stopsNote = notes) to inp
    }

    /** Whether the [eco] reply takes much longer than the [fast] one, both timed with the same limits. */
    internal fun ecoTooSlow(eco: JSONObject, fast: JSONObject): Boolean {
        org.oceanlive.nova.route.DriveTime.shareLimits(listOf(eco, fast))
        val ecoMin = runCatching { NavApi.parseRoute(eco).totalMin }.getOrNull() ?: return false
        val fastMin = runCatching { NavApi.parseRoute(fast).totalMin }.getOrNull() ?: return false
        return !org.oceanlive.nova.nav.phone.PhoneTripRules.useEco(ecoMin, fastMin)
    }

    /**
     * Pure: a route through the owner's fixed stops [via], scored: each stop's charge-to % worked out by the car
     * ([org.oceanlive.nova.nav.phone.PhoneTripRules.chargeTargets], at cautious consumption as the planner judges), the
     * minutes from the charge curve, and the arrival % after the stops. Without a battery % or a usable profile, each
     * stop charges to [org.oceanlive.nova.nav.phone.PhoneTripRules.FALLBACK_CHARGE_TO_PCT] and a note says so. The
     * car's own charger search never runs on this option ([RouteOption.needsCharging] is false).
     */
    fun fixedOption(kind: OptionKind, apiProfile: String, route: NavRoute, vp: RouteProfile?, via: List<FixedVia>, inp: EnergyInputs,
                    curve: org.oceanlive.nova.route.ChargeCurve): RouteOption {
        val rules = org.oceanlive.nova.nav.phone.PhoneTripRules
        val legsOk = route.legEndM.size >= via.size && (via.indices).all { route.legEndM[it].isFinite() }
        val soc = inp.socPct
        val usable = inp.cond.usableKwh
        fun kwOf(v: FixedVia) = v.kw ?: org.oceanlive.nova.route.CorridorChargers.MAYBE_DC_KW
        val base = RouteOption(kind, route, vp, apiProfile)
        if (vp == null || !legsOk || soc == null) {
            val stops = via.mapIndexed { k, v ->
                ChargeStop(v.name.ifBlank { "Charger" }, v.lat, v.lon, route.legEndM.getOrElse(k) { Double.NaN }, null,
                    rules.FALLBACK_CHARGE_TO_PCT, curve.minutesToCharge(20.0, rules.FALLBACK_CHARGE_TO_PCT, kwOf(v), inp.tempC, usable), v.kw)
            }
            return base.copy(stops = stops,
                chargeMinutes = stops.sumOf { it.minutes } + stops.size * StopPlanner.STOP_OVERHEAD_MIN,
                stopsNote = if (stops.isEmpty()) null
                    else "Driftwood couldn't estimate the battery for this route: charge to ${rules.FALLBACK_CHARGE_TO_PCT.toInt()}% at each stop.")
        }
        val cond = inp.condFor(vp)
        val est = TripEnergy.estimate(vp, cond, inp.fit)
        val sd = est.sdKwh * (if (inp.seasonalTemp && inp.weather == null) 1.25 else 1.0)
        val factor = if (est.kwh > 0) maxOf(1.0, (est.kwh + inp.cautiousZ * sd) / est.kwh) else 1.0
        val energy = { a: Double, b: Double -> TripEnergy.energyKwh(vp, cond, a, b) }
        val kms = via.indices.map { TripEnergy.kmOnProfile(route.legEndM[it], route.totalM, vp) }
        val targets = rules.chargeTargets(soc, kms, vp.totalKm, usable, factor, inp.stopMinPct, inp.reservePct, energy)
        val stops = via.mapIndexed { k, v ->
            val t = targets[k]
            val temp = cond.tempC
            ChargeStop(v.name.ifBlank { "Charger" }, v.lat, v.lon, route.legEndM[k], t.arrivePct, t.chargeToPct,
                if (t.chargeToPct > t.arrivePct) curve.minutesToCharge(maxOf(0.0, t.arrivePct), t.chargeToPct, kwOf(v), temp, usable) else 0.0, v.kw)
        }
        val (_, end) = ChargeStops.arrivals(soc, stops, kms, vp.totalKm, usable, energy)
        // the first stop the car may not reach, or where even a full charge isn't enough for the next leg
        val lowAt = stops.indexOfFirst { (it.arrivePct ?: 100.0) < inp.stopMinPct }
        val shortAt = targets.indexOfFirst { it.short }
        val arrival = end.takeIf { it.isFinite() }
        val level = when {
            lowAt >= 0 && (stops[lowAt].arrivePct ?: 0.0) <= 0.0 -> ReserveLevel.CANNOT_REACH
            lowAt >= 0 || shortAt >= 0 -> ReserveLevel.BELOW_RESERVE
            arrival != null -> ReserveRule.level(arrival, inp.reservePct)
            else -> ReserveLevel.OK
        }
        val warning = when {
            lowAt >= 0 -> "You may reach ${stops[lowAt].name} with ${Math.round(stops[lowAt].arrivePct ?: 0.0).coerceAtLeast(0)}%"
            shortAt >= 0 -> "Even a full charge at ${stops[shortAt].name} may not be enough for the next part of the trip"
            arrival != null -> ReserveRule.text(level, arrival, inp.reservePct)
            else -> null
        }
        return base.copy(kwh = est.kwh, stops = stops, arrivalPct = arrival, reserve = level, warning = warning,
            chargeMinutes = stops.sumOf { it.minutes } + stops.size * StopPlanner.STOP_OVERHEAD_MIN, needsCharging = false)
    }

    /**
     * Pure: the Eco card's line against Fastest, from the options as they are now (after any charging stops): time
     * difference including charging, and the battery at arrival; with stops on either route, the arrival % depends on
     * what each stop charges to, so the line compares charging time instead.
     */
    fun withDelta(opts: List<RouteOption>): List<RouteOption> {
        val fast = opts.firstOrNull { it.kind == OptionKind.FASTEST } ?: return opts
        return opts.map { o -> if (o.kind != OptionKind.ECO) o else o.copy(delta = compare(fast, o)) }
    }

    /** Pure: "+6 min, +9% battery" / "+6 min, 8 min less charging" / "+6 min, −2.1 kWh". */
    fun compare(fast: RouteOption, eco: RouteOption): String {
        val m = Math.round(eco.minutes - fast.minutes).toInt()
        val time = when { m > 0 -> "+$m min"; m < 0 -> "−${-m} min"; else -> "same time" }
        if (fast.stops.isNotEmpty() || eco.stops.isNotEmpty()) {
            val less = Math.round(fast.chargeMinutes - eco.chargeMinutes).toInt()
            return when { less > 0 -> "$time, $less min less charging"; less < 0 -> "$time, ${-less} min more charging"; else -> time }
        }
        val a = eco.arrivalPct; val b = fast.arrivalPct
        if (a != null && b != null) return "$time, +${Math.round(a - b).toInt().coerceAtLeast(1)}% battery"
        val k = (fast.kwh ?: 0.0) - (eco.kwh ?: 0.0)
        return if (k > 0) "$time, −${"%.1f".format(java.util.Locale.US, k)} kWh" else time
    }
}
