package org.oceanlive.nova.copilot

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Prefs
import org.oceanlive.nova.car.Battery12VGuard
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.car.TripLog
import org.oceanlive.nova.charge.Charger
import org.oceanlive.nova.charge.Chargers
import org.oceanlive.nova.charge.ChargersState
import org.oceanlive.nova.charge.Geo
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.obd.Obd
import org.oceanlive.nova.route.RoutePlannerApi
import org.oceanlive.nova.ui.ChargerText
import org.oceanlive.nova.route.Deadline
import org.oceanlive.nova.route.PoliteHttp
import org.oceanlive.nova.route.RouteCache
import org.oceanlive.nova.route.RoutePrefs
import java.net.URLEncoder
import kotlin.math.roundToInt

/**
 * The copilot's tools on the real car. Read-only apart from [navigate] (opens a maps app on the ICC). Nothing here
 * touches the car: no CAN, no car controls. Runs on Dispatchers.IO (CopilotLoop runs the tools there).
 *
 * One instance per conversation: it remembers which charger each id ("c1") stands for, so navigate_to can resolve
 * it without a position ever leaving the car, and where each id came from ([CopilotIds]). Amenity lookups go to
 * Overpass, and weather to Open-Meteo with the position rounded (0.1°), through route/PoliteHttp (one shared per-host
 * rate limit and backoff with the route planner) and the planner's disk cache. With Ocean Live sign-in, routing and
 * weather go through Ocean Live's map gateway (route/MapGateway.kt), which keeps no logs; positions rounded (weather
 * to 0.01°). The car's coordinates never go to the copilot server, and distances to chargers go to it rounded
 * ([CopilotTools.coarseDist]).
 *
 * Tools run in parallel (CopilotLoop), so the id maps are guarded by [idLock]. Third-party text (map names, hours,
 * place labels) goes through [CopilotTools.untrusted] before it reaches Claude.
 */
class CopilotCarAndroid(context: Context) : CopilotCar {
    private val app = context.applicationContext
    private val idLock = Any()
    private val ids = LinkedHashMap<String, Charger>()           // "c1" -> charger
    private val idOf = HashMap<String, String>()                  // charger.id -> "c1"
    private val stopIds = LinkedHashMap<String, Pair<String, LatLon>>() // "s1" -> plan stop
    private val placeIds = LinkedHashMap<String, org.oceanlive.nova.route.Place>() // "p1" -> a searched place the driver may pick
    private val said = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** CopilotSession: the driver's question or follow-up, for navigate_to's check ([CopilotCar.driverSaid]). */
    fun noteDriverText(text: String) { said.add(text) }
    override fun driverSaid(): List<String> = said.toList()

    /** Where the ids came from: navigate_to goes only to ones found from something the driver asked for. */
    private val origins = CopilotIds { said.toList() }
    override fun idProblem(id: String): String? = origins.problem(id)

    /** Notes the ids in [list] (a tool result's) as found by searching for [from] (null: no search). */
    private fun given(list: JSONArray, from: String?) {
        for (i in 0 until list.length()) list.getJSONObject(i).let { origins.give(it.getString("id"), from, it.optString("name"), i + 1) }
    }

    override fun tripDestination(): String? {
        val ui = org.oceanlive.nova.nav.NavSession.ui.value
        if (ui.phase != org.oceanlive.nova.nav.NavPhase.PREVIEW && ui.phase != org.oceanlive.nova.nav.NavPhase.GUIDING) return null
        val d = ui.destination?.takeIf { it.lat.isFinite() && it.lon.isFinite() } ?: return null
        val p = org.oceanlive.nova.route.Place(d.name.ifBlank { "the destination" }, d.lat, d.lon)
        return placeId(p).also { origins.give(it, null, p.name, 1) }
    }

    private fun routeCache() = org.oceanlive.nova.route.RoutePlanner.cache(app)

    private fun units() = if (Prefs(app).units == "km") "km" else "mi"
    private fun temp() = if (org.oceanlive.nova.cluster.Units.fahrenheit(org.oceanlive.nova.cluster.Units.of(Prefs(app).units))) "F" else "C"
    private fun vehicle() = Hub.state.value.vehicle

    private fun here(): LatLon? = org.oceanlive.nova.nav.LiveMap.location.value?.let { LatLon(it.latitude, it.longitude) }
        ?: Chargers.state.value.here

    /** The car's heading in degrees, when GPS has one and the car is moving. */
    private fun heading(): Double? = org.oceanlive.nova.nav.LiveMap.location.value
        ?.takeIf { it.hasBearing() && it.speed > 2f }?.bearing?.toDouble()

    override fun carStatus(): JSONObject {
        val s = Hub.signals.value
        val u = units(); val t = temp()
        val o = JSONObject()
        (s[CarKeys.SOC] ?: Obd.recentSoc())?.let { o.put("battery_pct", it.roundToInt()) }
        s[CarKeys.RANGE_KM]?.let { o.put("range_$u", CopilotTools.dist(it, u).roundToInt()) }
        if ((s[CarKeys.RANGE_ESTIMATED] ?: 0.0) >= 1.0) o.put("range_is_estimate", true)
        o.put("charging", (s[CarKeys.CHARGING] ?: 0.0) >= 1.0 || s[CarKeys.DRIVE_STATE] == 2.0)
        s[CarKeys.POWER_KW]?.let { o.put("power_kw_into_pack", CopilotTools.round1(it)) }
        s[CarKeys.OUTSIDE_C]?.let { o.put("outside_$t", CopilotTools.temp(it, t)) }
        s[CarKeys.HV_TEMP]?.let { o.put("battery_temp_$t", CopilotTools.temp(it, t)) }
        s[CarKeys.DRIVE_MODE]?.let { o.put("drive_mode", when (it.toInt()) { 0 -> "Earth"; 1 -> "Fun"; 2 -> "Hyper"; else -> "unknown" }) }
        vehicle()?.let { v ->
            o.put("gear", v.gear.name)
            o.put("speed_" + (if (u == "mi") "mph" else "kmh"), (if (u == "mi") v.speedKmh / CopilotTools.KM_PER_MI else v.speedKmh).roundToInt())
        }
        o.put("usable_battery_kwh", org.oceanlive.nova.obd.Battery.of(Prefs(app).obdBattery).usableKwh)
        recentWhPerKm(TripLog.trips.value)?.let { whKm ->
            o.put("recent_average_wh_per_$u", (if (u == "mi") whKm * CopilotTools.KM_PER_MI else whKm).roundToInt())
        }
        if (o.length() <= 3) o.put("note", "Few live readings: the car link may be down.")
        return o
    }

    override fun battery12v(): JSONObject {
        val st = Battery12VGuard.state.value
        val v = st.verdict
        return JSONObject().put("health", v.health.name.lowercase()).apply {
            st.lastVolts?.let { put("latest_volts", CopilotTools.round1(it)) }
            v.restingV?.let { put("resting_volts", (it * 100).roundToInt() / 100.0) }
            v.worstDip?.let { put("lowest_wake_dip_volts_14d", CopilotTools.round1(it)) }
            v.slopePerDay?.let { put("resting_trend_volts_per_day", (it * 1000).roundToInt() / 1000.0) }
        }
    }

    override fun trips(days: Int, limit: Int): JSONObject =
        CopilotTools.tripsSummary(TripLog.trips.value, TripLog.charges.value, System.currentTimeMillis(), days, limit, units(), temp())

    override fun tripsOn(period: String, limit: Int): JSONObject {
        val now = System.currentTimeMillis()
        val w = CopilotTools.calendarWindow(period, now) ?: return trips(1, limit)
        return CopilotTools.tripsSummary(TripLog.trips.value, TripLog.charges.value, now, 1, limit, units(), temp(), window = w)
            .put("day", period)
    }

    override fun latestTrip(): JSONObject =
        CopilotTools.latestTripSummary(TripLog.trips.value, System.currentTimeMillis(), units(), temp())

    override suspend fun chargers(q: CopilotCar.ChargerQuery): JSONObject {
        if (q.near != null) return chargersNear(q)
        val dl = Deadline.inMs(CHARGERS_BUDGET_MS)
        var st = Chargers.state.value
        val from = here()
        // Not loaded, or loaded somewhere else, long ago (its live status: half an hour) or from the disk: load it again
        // (what there is stays meanwhile).
        val t = System.currentTimeMillis()
        if (st.items.isEmpty() || st.status != ChargersState.Status.READY || st.offline || st.statusOld(t) || (from != null && st.outdated(from, t))) {
            Chargers.refresh(app)
            withTimeoutOrNull(dl.ms(LIST_WAIT_MS)) {
                while (true) {
                    val s = Chargers.state.value.status
                    if (s == ChargersState.Status.READY || s == ChargersState.Status.ERROR || s == ChargersState.Status.NO_LOCATION) break
                    delay(300)
                }
            }
            st = Chargers.state.value
        }
        if (st.items.isEmpty()) return JSONObject().put("error", when (st.status) {
            ChargersState.Status.NO_LOCATION -> "no_location"
            else -> "no_chargers"
        }).put("message", when {
            st.status == ChargersState.Status.NO_LOCATION -> "The car has no GPS position."
            st.status == ChargersState.Status.READY && !st.offline -> "No public chargers within ${CopilotTools.dist(st.radiusKm, units())} ${units()}."
            else -> "No charger list yet (no internet?)."
        })
        // The list may come from the cache with no GPS fix now: then there is nothing to measure from.
        val at = here() ?: st.here ?: return JSONObject().put("error", "no_location").put("message", "The car has no GPS position.")
        val units = units()
        val heading = if (q.ahead) heading() else null
        val now = System.currentTimeMillis()
        // still the old status (Open Charge Map didn't answer in time): it doesn't say what works now
        val all = st.items.map { it.charger }.let { if (st.statusOld(now)) Chargers.withoutStatus(it) else it }
        var list = Geo.sortByDistance(all, at)
            .filter { it.km <= q.maxKm }
            .filter { wanted(q, it.charger) }
            .filter { nc -> heading == null || nc.km < 1.0 || CopilotTools.ahead(nc.bearing, heading) }
        val out = JSONObject().put("from", "the car's position").put("distances", "straight-line").put("data_note", CopilotTools.THIRD_PARTY_NOTE)
        if (q.ahead && heading == null) out.put("note_heading", "The car's heading is unknown (parked or no GPS), so chargers are not filtered to the ones ahead.")
        if (st.offline) out.put("note_data", "Offline: list from the cache.")
        searched(out, minOf(st.completeKm(at), q.maxKm))
        if (st.outdated(at, now)) out.put("note_area", "The list is for another area or old; no newer one could be loaded, so nearer chargers may be missing.")
        var pois: Map<String, List<Pair<CopilotTools.Poi, Int>>>? = null
        if (q.amenity != "none" && list.isNotEmpty()) {
            val cands = list.take(12)
            pois = runCatching { amenities(cands.associate { it.charger.id to LatLon(it.charger.lat, it.charger.lon) }, q.amenity, dl) }
                .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; null }
            if (pois == null) out.put("note_amenity", "Couldn't check for ${q.amenity} (no internet?).")
            else {
                val with = cands.filter { pois[it.charger.id].orEmpty().isNotEmpty() }
                if (with.isEmpty()) out.put("note_amenity", "None of the ${cands.size} nearest matching chargers has ${q.amenity} within 300 m.")
                else list = with
            }
        }
        val arr = JSONArray()
        for (nc in list.take(q.limit)) arr.put(CopilotTools.chargerJson(idFor(nc.charger), nc, units, pois?.get(nc.charger.id)))
        given(arr, null)
        return out.put("chargers", arr).put("count", arr.length())
    }

    /**
     * near_destination: the place is geocoded on the car and its chargers fetched from Overpass (cached a week in the
     * planner's cache); distances from there. Kept inside [CopilotTools.timeoutMs] for find_chargers near_destination.
     */
    private suspend fun chargersNear(q: CopilotCar.ChargerQuery): JSONObject {
        val dl = Deadline.inMs(NEAR_BUDGET_MS)
        val known = placeById(q.near!!)
        val place = known ?: try { org.oceanlive.nova.route.RoutePlanner.resolve(app, q.near, dl.ms(8_000, keep = 8_000)) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Throwable) { return JSONObject().put("error", "not_found").put("message", "Couldn't find \"${CopilotTools.untrusted(q.near, 60)}\".") }
        val at = LatLon(place.lat, place.lon)
        val label = CopilotTools.untrusted(org.oceanlive.nova.route.RoutePlanner.label(place), 60) ?: "the destination"
        val asked = ArrayList<Chargers.Fetched>()
        val widest = q.maxKm.coerceAtMost(30.0)
        for (r in listOf(widest) + Chargers.NARROW_KM.filter { it < widest }) {
            val query = Chargers.overpassQuery(org.oceanlive.nova.charge.ChargerCache.coarse(at), (r * 1000).toInt(), 25)
            val body = overpass("near|$query", query, dl, RouteCache.Kind.CHARGERS) { org.oceanlive.nova.charge.ChargerParse.overpassOrNull(it) != null } ?: break
            asked += Chargers.Fetched(body, r, org.oceanlive.nova.charge.ChargerParse.overpassOrNull(body) ?: break)
            if (!asked.last().cut) break      // else some were left out, maybe the nearest: a smaller circle too
        }
        val found = Chargers.joined(asked)
            ?: return JSONObject().put("error", "offline").put("message", "Couldn't get chargers near $label (no internet, or the charger service is busy).")
        val list = Geo.sortByDistance(found.list, at).filter { wanted(q, it.charger) }
        val out = JSONObject().put("from", label).put("distances", "straight-line from there").put("data_note", CopilotTools.THIRD_PARTY_NOTE)
        searched(out, minOf(found.radiusKm, widest))
        var shown = list
        var pois: Map<String, List<Pair<CopilotTools.Poi, Int>>>? = null
        if (q.amenity != "none" && list.isNotEmpty()) {
            val cands = list.take(12)
            pois = runCatching { amenities(cands.associate { it.charger.id to LatLon(it.charger.lat, it.charger.lon) }, q.amenity, dl) }
                .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; null }
            if (pois == null) out.put("note_amenity", "Couldn't check for ${q.amenity} (no internet?).")
            else cands.filter { pois[it.charger.id].orEmpty().isNotEmpty() }.let { if (it.isEmpty()) out.put("note_amenity", "None has ${q.amenity} within 300 m.") else shown = it }
        }
        val arr = JSONArray()
        // a place the car knows (the trip's destination) is as private as the car's position: rounded distances too
        for (nc in shown.take(q.limit)) arr.put(CopilotTools.chargerJson(idFor(nc.charger), nc, units(), pois?.get(nc.charger.id), coarse = known != null))
        given(arr, origins.sourceOf(q.near))
        return out.put("chargers", arr).put("count", arr.length())
    }

    /**
     * Says how far around no charger was left out ([km], in whole units), so "none found" is never taken for "none within
     * max_distance"; or, when even near ones may be missing, that.
     */
    private fun searched(out: JSONObject, km: Double) {
        val r = CopilotTools.dist(km, units()).toInt()
        if (r >= 1) out.put("searched_radius_${units()}", r)
        else out.put("note_area", "Not every charger here could be loaded, so nearer ones may be missing.")
    }

    /** Whether a search wants this one: asked for power or a fast charger, only sites the Ocean can really use ([Charger.fits]). */
    private fun wanted(q: CopilotCar.ChargerQuery, c: Charger): Boolean = (!q.fastOnly && q.minKw <= 0) || c.fits(q.fastOnly, q.minKw)

    private fun idFor(c: Charger): String = synchronized(idLock) { idOf.getOrPut(c.id) { "c${ids.size + 1}".also { ids[it] = c } } }

    /**
     * An Overpass query through PoliteHttp: the disk cache first ([kind]'s lifetime), then each Overpass server of the
     * planner's settings while [dl] allows, then a stale cached copy. Null when nothing usable came back.
     */
    private suspend fun overpass(key: String, query: String, dl: Deadline, kind: RouteCache.Kind, ok: (String) -> Boolean): String? {
        val cache = routeCache()
        withContext(Dispatchers.IO) { cache.get(kind, key) }?.let { return it }
        val form = "data=" + URLEncoder.encode(query, "UTF-8")
        for (url in RoutePrefs(app).overpassUrls) {
            if (dl.tooLate(3_000)) break
            val got = try { PoliteHttp.fetch(app, url, form, "application/x-www-form-urlencoded", timeoutMs = dl.ms(40_000), maxBytes = 4 shl 20) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
            if (got != null && ok(got)) { withContext(Dispatchers.IO) { cache.put(kind, key, got) }; return got }
        }
        return withContext(Dispatchers.IO) { cache.get(kind, key, allowStale = true) }
    }

    private suspend fun amenities(points: Map<String, LatLon>, kind: String, dl: Deadline): Map<String, List<Pair<CopilotTools.Poi, Int>>> {
        val now = SystemClock.elapsedRealtime()
        val missing = points.filterKeys { k -> poiCache["$kind|$k"]?.let { now - it.first > POI_TTL_MS } ?: true }
        if (missing.isNotEmpty()) {
            val q = CopilotTools.amenityQuery(missing.values.toList(), kind)
            val body = overpass("poi|$q", q, dl, RouteCache.Kind.CHARGERS) { runCatching { JSONObject(it).has("elements") }.getOrDefault(false) }
                ?: throw java.io.IOException("no amenity data")
            val pois = CopilotTools.parsePois(body)
            for ((k, v) in CopilotTools.matchPois(missing, pois)) poiCache["$kind|$k"] = now to v
        }
        return points.keys.associateWith { poiCache["$kind|$it"]?.second.orEmpty() }
    }

    override suspend fun weather(hours: Int, destination: String?): JSONObject {
        var label: String? = null
        // Inside CopilotTools.timeoutMs (here 10 s, a destination 15 s), with room to answer.
        val dl = Deadline.inMs(if (destination != null) 14_000L else 9_000L)
        val at = if (destination != null) {
            val p = placeById(destination) ?: try { org.oceanlive.nova.route.RoutePlanner.resolve(app, destination, dl.ms(8_000, keep = 5_000)) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Throwable) { return JSONObject().put("error", "not_found").put("message", "Couldn't find \"${CopilotTools.untrusted(destination, 60)}\".") }
            label = CopilotTools.untrusted(org.oceanlive.nova.route.RoutePlanner.label(p), 60)
            LatLon(p.lat, p.lon)
        } else here() ?: return JSONObject().put("error", "no_location").put("message", "The car has no GPS position.")
        val u = units(); val t = temp()
        val cache = routeCache()
        // Signed in: Ocean Live's map gateway first (it forecasts 12 hours); Open-Meteo directly when it fails.
        // The gateway leaves 3 s for Open-Meteo.
        if (hours <= 12 && !dl.tooLate(2_000, keep = 3_000) &&
            org.oceanlive.nova.route.MapGateway.usable(app, org.oceanlive.nova.route.GatewayParse.Kind.WEATHER)) {
            val path = org.oceanlive.nova.route.GatewayParse.weatherPath(at, imperial = u == "mi")
            val gw = withContext(Dispatchers.IO) { cache.get(RouteCache.Kind.WEATHER, "gw|$path") } ?: try {
                org.oceanlive.nova.route.MapGateway.call(app, org.oceanlive.nova.route.GatewayParse.Kind.WEATHER, path, timeoutMs = dl.ms(6_000, keep = 3_000))
                    .also { b -> withContext(Dispatchers.IO) { cache.put(RouteCache.Kind.WEATHER, "gw|$path", b) } }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
            val summary = gw?.let { runCatching { CopilotTools.weatherSummary(org.oceanlive.nova.route.GatewayParse.weatherAsOpenMeteo(it), hours, u, t, away = destination != null) }.getOrNull() }
            if (summary != null) return summary.apply { put("place", label ?: "where the car is") }
        }
        val lat = (at.lat * 10).roundToInt() / 10.0
        val lon = (at.lon * 10).roundToInt() / 10.0
        val url = RoutePrefs(app).openMeteoUrl + "/v1/forecast?latitude=$lat&longitude=$lon" +
            "&current=temperature_2m,precipitation,weather_code,wind_speed_10m,wind_direction_10m" +
            "&hourly=temperature_2m,precipitation_probability,weather_code,wind_speed_10m&forecast_hours=${hours.coerceAtLeast(1)}" +
            "&timezone=auto" + (if (t == "F") "&temperature_unit=fahrenheit" else "") + (if (u == "mi") "&wind_speed_unit=mph" else "")
        val body = withContext(Dispatchers.IO) { cache.get(RouteCache.Kind.WEATHER, url) } ?: try {
            PoliteHttp.fetch(app, url, timeoutMs = dl.ms(8_000).coerceAtLeast(1_000)).also { b -> withContext(Dispatchers.IO) { cache.put(RouteCache.Kind.WEATHER, url, b) } }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
            return JSONObject().put("error", "offline").put("message", "Couldn't reach the weather service.")
        }
        return CopilotTools.weatherSummary(body, hours, u, t, away = destination != null).apply { put("place", label ?: "where the car is") }
    }

    override suspend fun planRoute(destination: String, arriveMinPct: Int?, startPct: Int?): JSONObject {
        val planner = plannerOrNull() ?: return JSONObject().put("error", "planner_unavailable")
            .put("message", "Route planning isn't available in this Driftwood version.")
        // The destination first: a place id the driver picked ("p2"), else a search that goes on only when the words
        // clearly mean one place (else the candidates go back to Claude to ask the driver).
        val dl = Deadline.inMs(PLAN_TOTAL_MS)
        val dest = placeById(destination) ?: when (val r = resolvePlace(destination, dl.ms(PLACE_SEARCH_MS, keep = 18_000), CopilotTools.PLAN_ROUTE)) {
            is Resolved.Found -> r.place
            is Resolved.Answer -> return r.json
        }
        // The requested arrival % becomes the planner's reserve (never below the owner's setting), so stops are
        // planned for it; the planner answers inside plan_route's budget with whatever charger data it got.
        val p = try { planner.planPlace(app, dest, startPct?.toDouble(), arriveMinPct?.toDouble(), dl.ms(PLAN_BUDGET_MS).coerceAtLeast(15_000)) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: org.oceanlive.nova.route.RouteException) {
            return JSONObject().put("error", "plan_failed").put("message", CopilotTools.untrusted(e.message, 160) ?: "The route could not be planned.")
        }
        catch (e: Throwable) { return JSONObject().put("error", "plan_failed").put("message", "The route could not be planned.") }
        val u = units()
        val o = JSONObject().put("destination", CopilotTools.untrusted(p.destination, 60) ?: destination.take(60))
            .put("distance_$u", CopilotTools.dist(p.distanceKm, u).roundToInt())
            .put("drive_minutes", p.driveMinutes).put("arrival_battery_pct", p.arrivalSocPct.roundToInt()).put("feasible", p.feasible)
        arriveMinPct?.let { o.put("requested_arrival_pct", it).put("arrives_above_requested_minimum", p.arrivalSocPct >= it) }
        startPct?.let { o.put("assumed_start_pct", it) }
        val stops = JSONArray()
        for (s in p.stops) {
            // numbered on through the conversation: "s1" of an earlier plan keeps meaning that plan's stop
            val id = synchronized(idLock) { "s${stopIds.size + 1}".also { stopIds[it] = s.name to LatLon(s.lat, s.lon) } }
            stops.put(JSONObject().put("id", id).put("name", CopilotTools.untrusted(s.name) ?: "charger").put("at_$u", CopilotTools.dist(s.kmFromStart, u).roundToInt())
                .put("arrive_pct", s.arriveSocPct.roundToInt()).put("leave_pct", s.departSocPct.roundToInt())
                .put("charge_minutes", s.chargeMinutes).apply { s.maxKw?.let { put("max_kw", it.roundToInt()) } })
        }
        given(stops, origins.sourceOf(destination))
        o.put("charging_stops", stops)
        p.confidence?.let { o.put("confidence", it) }
        p.note?.let { o.put("note", CopilotTools.untrusted(it, 400)) }
        if (stops.length() > 0) o.put("data_note", CopilotTools.THIRD_PARTY_NOTE)
        return o
    }

    override suspend fun navigate(chargerId: String?, place: String?): JSONObject {
        val v = vehicle()
        if (org.oceanlive.nova.car.Driving.reversing(v)) return inReverse()
        val charger = chargerId?.let { synchronized(idLock) { ids[it] } }
        val stop = chargerId?.let { synchronized(idLock) { stopIds[it] } }
        val picked = chargerId?.let { placeById(it) }
        return when {
            charger != null -> open(CopilotTools.untrusted(charger.name) ?: "charger", ChargerText.geoUri(charger), charger.lat, charger.lon, null)
            stop != null -> stop.let { (name, at) -> open(CopilotTools.untrusted(name) ?: "charger", geoUri(name, at), at.lat, at.lon, null) }
            picked != null -> open(CopilotTools.untrusted(picked.name) ?: "place", geoUri(picked.name, picked.pos), picked.lat, picked.lon, null)
            chargerId != null -> JSONObject().put("error", "unknown_id")
                .put("message", "No charger, stop or place $chargerId in this conversation; call find_chargers, plan_route or navigate_to with the destination first.")
            else -> {
                // The driver's words are searched on the car first; Nova goes only where they clearly point (one
                // place nearby), else the candidates go back to Claude, which asks the driver (never the first
                // result by itself: that sent the owner to the wrong place).
                val nova = org.oceanlive.nova.nav.NavHandoff.available(app, org.oceanlive.nova.Demo.hardwarePresent(app))
                when (val r = resolvePlace(place!!, NAV_SEARCH_MS, CopilotTools.NAVIGATE)) {
                    is Resolved.Found -> withDistance(open(CopilotTools.untrusted(r.place.name) ?: place.take(60), geoUri(r.place.name, r.place.pos), r.place.lat, r.place.lon, null), r)
                    is Resolved.Answer ->
                        // no search here (offline, signed out) and no Nova navigation: the maps app searches by itself, as before
                        if (!nova && r.json.optString("error") == "offline") open(place, "geo:0,0?q=" + URLEncoder.encode(place, "UTF-8").replace("+", "%20"), null, null, place)
                        else r.json
                }
            }
        }
    }

    /**
     * A destination Nova went to by itself (no question asked): the result also says how far it is and its address,
     * and asks Claude to say both, so a wrong guess is heard at once ("Portland, Maine, 1,200 miles away").
     */
    private fun withDistance(o: JSONObject, r: Resolved.Found): JSONObject {
        if (!o.optBoolean("ok")) return o
        val u = units()
        CopilotTools.untrusted(r.place.detail?.takeIf { it != r.place.name }, 90)?.let { o.put("address", it) }
        r.km?.let {
            o.put("distance_$u", CopilotTools.dist(it, u))
            if (it > CopilotPlaces.FAR_KM) o.put("far", true)
        }
        o.put("message", o.optString("message") + " Tell the driver the destination's name" +
            (if (r.km != null) " and how far away it is" else "") + ", so they can stop it if it's the wrong place.")
        return o
    }

    private fun geoUri(name: String, at: LatLon) =
        "geo:%.6f,%.6f?q=%.6f,%.6f(%s)".format(java.util.Locale.US, at.lat, at.lon, at.lat, at.lon, URLEncoder.encode(name, "UTF-8").replace("+", "%20"))

    private fun inReverse() = JSONObject().put("error", "in_reverse").put("message", "Not while reversing.")

    /** Nova's own navigation when it works here, else the installed maps app (within the driving allow-list). */
    private fun open(label: String, uri: String, lat: Double?, lon: Double?, query: String?): JSONObject {
        val v = vehicle()
        // asked again: the search for the place took a while, and the car may be backing out by now
        if (org.oceanlive.nova.car.Driving.reversing(v)) return inReverse()
        // Nova's own navigation when it works here (Navigate tab shown, signed in): the route is planned now and
        // guidance starts by itself (no tap while driving); "Open in <maps app>" is there for the external app.
        // The route isn't planned yet, so the answer says "planning", not that it's ready.
        if (org.oceanlive.nova.nav.NavHandoff.offer(app, label, lat, lon, query, uri, null)) {
            return JSONObject().put("ok", true).put("destination", label).put("app", "Driftwood navigation")
                .put("message", "Planning the route on Driftwood's Navigate screen. Guidance starts by itself in a few seconds; tap Cancel there to stop it.")
        }
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
        val pm = app.packageManager
        val maps = pm.resolveActivity(geo, 0)?.activityInfo?.packageName?.takeIf { it != "android" && it != app.packageName }
            ?: pm.queryIntentActivities(geo, 0).firstOrNull()?.activityInfo?.packageName?.takeIf { it != app.packageName }
            ?: return JSONObject().put("error", "no_maps_app").put("message", "No navigation app is installed.")
        // The driving allow-list: only apps allowed while moving open while the car isn't parked.
        if (!Driving.mayOpen(maps, v)) return JSONObject().put("error", "not_while_driving")
            .put("message", "That maps app only opens in Park.")
        geo.setPackage(maps).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ok = runCatching { app.startActivity(geo) }.isSuccess
        val appLabel = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(maps, 0)).toString() }.getOrDefault(maps)
        return if (ok) JSONObject().put("ok", true).put("destination", label).put("app", appLabel)
        else JSONObject().put("error", "open_failed").put("message", "The maps app didn't open.")
    }

    private sealed class Resolved {
        /** [km]: straight-line distance from the car, when known. */
        class Found(val place: org.oceanlive.nova.route.Place, val km: Double? = null) : Resolved()
        /** Nothing to go to yet: the candidates to ask about, or an error, as the tool result. */
        class Answer(val json: JSONObject) : Resolved()
    }

    /** A place id ("p2") from an earlier search in this conversation. */
    private fun placeById(text: String): org.oceanlive.nova.route.Place? =
        text.trim().takeIf { CopilotTools.isId(it) }?.let { synchronized(idLock) { placeIds[it] } }

    private fun placeId(p: org.oceanlive.nova.route.Place): String = synchronized(idLock) {
        placeIds.entries.firstOrNull { (_, q) -> q.name == p.name && kotlin.math.abs(q.lat - p.lat) < 1e-5 && kotlin.math.abs(q.lon - p.lon) < 1e-5 }?.key
            ?: "p${placeIds.size + 1}".also { placeIds[it] = p }
    }

    /**
     * The driver's [text] as one place, or the tool result that asks which (CopilotPlaces.decide), within [budgetMs].
     * Distances are measured on the car; the candidates Claude sees carry no coordinates, only ids.
     */
    private suspend fun resolvePlace(text: String, budgetMs: Long, tool: String): Resolved {
        val result = try { org.oceanlive.nova.route.RoutePlanner.lookup(app, text, budgetMs.coerceAtLeast(2_000)) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: org.oceanlive.nova.route.RouteException) {
            return Resolved.Answer(if (e.code == "slow") JSONObject().put("error", "still_searching")
                .put("message", "Still searching the web for \"${CopilotTools.untrusted(text, 60)}\". Tell the driver it takes a few more seconds, then call $tool again with the same destination (the answer will be ready).")
            else JSONObject().put("error", "offline").put("message", CopilotTools.untrusted(e.message, 160) ?: "Couldn't reach the place search."))
        }
        catch (e: Throwable) { return Resolved.Answer(JSONObject().put("error", "offline").put("message", "Couldn't reach the place search.")) }
        val found = result.places
        val here = here()
        val cands = found.map { p ->
            CopilotPlaces.Cand(p.name, p.detail, p.lat, p.lon,
                km = p.hit?.km ?: here?.let { Geo.distanceKm(it, p.pos) },
                web = p.hit?.web == true, confidence = p.hit?.confidence, category = p.hit?.category,
                own = p.hit == null && p.kind != org.oceanlive.nova.route.PlaceKind.SEARCH,
                conflict = p.hit?.conflict == true)
        }
        // a far town goes by itself only for a trip (plan_route); navigate_to asks first
        return when (val pick = CopilotPlaces.decide(text, cands, webMissed = result.webMissed, farTownOk = tool == CopilotTools.PLAN_ROUTE)) {
            is CopilotPlaces.Pick.Go -> Resolved.Found(found[pick.index], cands[pick.index].km)
            is CopilotPlaces.Pick.Ask -> {
                val byCand = cands.zip(found).toMap()
                Resolved.Answer(CopilotPlaces.askJson(text, pick.reason, cands, here, units(), tool) { c -> placeId(byCand.getValue(c)) }
                    .also { given(it.getJSONArray("candidates"), text) })
            }
            CopilotPlaces.Pick.None -> Resolved.Answer(JSONObject().put("error", "not_found")
                .put("message", "Couldn't find \"${CopilotTools.untrusted(text, 60)}\". Ask the driver for the street or town."))
        }
    }

    companion object {
        /** Inside CopilotTools.timeoutMs (plan_route 35 s with its search, near_destination 20 s), with room to answer. */
        const val PLAN_BUDGET_MS = 30_000L
        /**
         * plan_route all told (inside its 35 s tool limit, which stays under the server's ~40 s tool round): the
         * destination search, then the plan with what is left (at most [PLAN_BUDGET_MS]).
         */
        const val PLAN_TOTAL_MS = 33_000L
        /**
         * plan_route's destination search may take this long. A business search on a cache miss can take longer: the
         * tool then answers "still searching", the search goes on in the background and is cached for the retry.
         */
        const val PLACE_SEARCH_MS = 12_000L
        /** navigate_to's search (inside its 35 s tool limit; the same "still searching" answer when it runs over). */
        const val NAV_SEARCH_MS = 30_000L
        const val NEAR_BUDGET_MS = 17_000L
        /** find_chargers around the car (inside its 25 s tool limit): the list first, then the amenities with what is left. */
        const val CHARGERS_BUDGET_MS = 23_000L
        private const val LIST_WAIT_MS = 20_000L

        /** The average use of the last ten logged trips ([trips] newest first, as TripLog keeps them), Wh/km; null without any. */
        internal fun recentWhPerKm(trips: List<org.oceanlive.nova.car.Trip>): Double? =
            trips.filter { it.whPerKm != null }.take(10).takeIf { it.isNotEmpty() }?.let { ts -> ts.sumOf { it.netKwh } * 1000 / ts.sumOf { it.distanceKm } }

        private const val POI_TTL_MS = 24 * 3_600_000L
        private val poiCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<Pair<CopilotTools.Poi, Int>>>>()

        /** The planner's `object RoutePlanner`, found at run time so the copilot builds without it. */
        fun plannerOrNull(): RoutePlannerApi? = runCatching {
            Class.forName("org.oceanlive.nova.route.RoutePlanner").getField("INSTANCE").get(null) as? RoutePlannerApi
        }.getOrNull()
    }
}
