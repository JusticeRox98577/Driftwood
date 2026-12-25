package org.oceanlive.nova.route

import org.json.JSONArray
import org.json.JSONObject
import org.oceanlive.nova.charge.Charger
import org.oceanlive.nova.charge.ChargerParse
import org.oceanlive.nova.charge.LatLon
import java.io.IOException
import java.util.Locale

/**
 * Requests and replies of Ocean Live's map gateway (hardware.oceanlive.org/api/maps/...), without Android or the
 * network: the route reply as a [RawRoute] plus its navigation data ([NavRoute]), places, chargers, weather, and
 * which failures fall back to the public services. Unit-tested on the JVM, as RouteParse.
 */
object GatewayParse {
    /** The gateway's request kinds; each has its own daily cap on the server. TRIP: trips from the phone (nav/phone). */
    enum class Kind { ROUTE, GEOCODE, REVERSE, CHARGERS, WEATHER, TRIP }

    /** A non-200 gateway reply: [code] / [reason] from its `{error, code, reason}` body, [retryAfterS] from the header. */
    class Failure(val status: Int, val code: String?, val reason: String?, message: String?, val retryAfterS: Long?) :
        IOException(message ?: "HTTP $status")

    /** What Nova does with a reply status. */
    enum class Verdict { OK, FALLBACK, NO_ROUTE, REJECTED, SPLIT }

    /** The failure in a non-200 reply ([body] may be anything, or null). */
    fun failure(status: Int, body: String?, retryAfterS: Long?): Failure {
        val o = body?.trim()?.takeIf { it.startsWith("{") }?.let { runCatching { JSONObject(it) }.getOrNull() }
        return Failure(status, o?.optString("code")?.ifBlank { null }, o?.optString("reason")?.ifBlank { null },
            o?.optString("error")?.ifBlank { null }, retryAfterS)
    }

    /**
     * 422 no_route and 400 route_rejected are real answers (the public routers would say the same): they are
     * thrown. 413 too_long (chargers) is split into smaller pieces. Everything else falls back to the public path.
     */
    fun classify(status: Int, code: String?): Verdict = when {
        status == 200 -> Verdict.OK
        status == 422 && code == "no_route" -> Verdict.NO_ROUTE
        status == 400 && code == "route_rejected" -> Verdict.REJECTED
        status == 413 -> Verdict.SPLIT
        else -> Verdict.FALLBACK
    }

    /** The driver's message for a gateway answer that ends the routing attempt, or null to fall back. */
    fun routeError(f: Failure): RouteException? = when (classify(f.status, f.code)) {
        Verdict.NO_ROUTE -> RouteException("No road route to that destination.", "no_route")
        Verdict.REJECTED -> RouteException("The route service can't plan that trip (too long, or too many stops?).", "route_rejected")
        else -> null
    }

    /** How long to leave the gateway alone after a failure: for every request ([all]) or only this [kind]. */
    class Pause(val all: Boolean, val ms: Long)

    const val MAX_RETRY_MS = 60_000L
    const val DAY_MS = 24 * 3_600_000L

    /**
     * The pause after [f]: 401 and 403 not_enabled five minutes (the copilot owns sign-out; the token is never deleted
     * here; owners re-test soon after an account change), a daily cap until it resets (Retry-After, at most a day; only
     * that kind for a per-kind cap), anything else with Retry-After at most [MAX_RETRY_MS]. Null: no pause.
     */
    fun pause(f: Failure, kind: Kind): Pause? {
        val retryMs = f.retryAfterS?.takeIf { it > 0 }?.times(1000)
        return when {
            f.status == 401 -> Pause(true, 5 * 60_000L)
            f.status == 403 && f.code == "not_enabled" -> Pause(true, 5 * 60_000L)
            f.status == 429 && f.reason != null && f.reason.startsWith("daily_") && f.reason != "daily_limit" ->
                Pause(false, (retryMs ?: 3_600_000L).coerceAtMost(DAY_MS))
            // the weather service's shared cap: only weather pauses
            f.status == 429 && f.reason == "meteo_daily" -> Pause(false, (retryMs ?: 3_600_000L).coerceAtMost(DAY_MS))
            f.status == 429 && f.reason in DAILY_ALL -> Pause(true, (retryMs ?: 3_600_000L).coerceAtMost(DAY_MS))
            retryMs != null -> Pause(true, retryMs.coerceAtMost(MAX_RETRY_MS))
            f.status == 429 || f.code == "busy" -> Pause(true, 5_000L)
            else -> null
        }
    }
    private val DAILY_ALL = setOf("daily_limit", "network_daily", "global")

    const val SIGN_IN_TEXT = "Route planning on this car needs an Ocean Live sign-in (Settings › Copilot)."
    const val SIGN_IN_AGAIN_TEXT = "Sign in to Ocean Live again (Settings › Copilot)."
    const val NOT_ENABLED_TEXT = "Maps aren't turned on for this Ocean Live account yet."
    const val TROUBLE_TEXT = "The map service is having trouble. Try again in a minute."
    const val TOO_LONG_TEXT = "The routing service took too long to answer. Try again in a moment."
    const val SECURE_TEXT = "Couldn't make a secure connection to the map service."
    const val OFFLINE_TEXT = "Couldn't reach the routing service. Check the connection."

    /**
     * The driver's message when the gateway and the public routers all failed. [gw]: what the gateway failed with
     * (a [Failure], a network exception, or the failure behind its current pause), null if it wasn't tried.
     * [publicTls]: a public router's TLS handshake failed (this Android has no TLS 1.3); [publicTimeout]: they all
     * ran out of time. The gateway's own answer comes first: on the car it is the path that can work.
     */
    fun failureText(gw: Throwable?, publicTls: Boolean, publicTimeout: Boolean, signedIn: Boolean): String {
        if (gw is Failure) return when {
            gw.status == 429 && (gw.reason == "per_minute" || gw.reason == "signin_failures" || gw.reason == "network") ->
                "Too many map requests just now. Try again in a minute."
            gw.status == 429 -> "Map limit for today reached; try again later."
            gw.code == "busy" -> "The map service is busy. Try again in a few seconds."
            gw.status == 401 -> SIGN_IN_AGAIN_TEXT
            gw.status == 403 && gw.code == "not_enabled" -> NOT_ENABLED_TEXT
            gw.status == 504 || gw.code == "timeout" -> TOO_LONG_TEXT
            else -> TROUBLE_TEXT
        }
        if (gw != null) {
            val chain = generateSequence(gw) { it.cause }.take(6).toList()
            return when {
                chain.any { it is java.net.SocketTimeoutException } -> TOO_LONG_TEXT
                chain.any { it is javax.net.ssl.SSLException } -> SECURE_TEXT
                else -> OFFLINE_TEXT                     // no DNS, no connection, or another network failure
            }
        }
        return when {
            publicTls && !signedIn -> SIGN_IN_TEXT
            publicTimeout -> TOO_LONG_TEXT
            else -> OFFLINE_TEXT
        }
    }

    /**
     * One failure for the log, without free text (an exception's message can hold a request URL, and so a
     * position): its class, the deepest cause's class, and a gateway reply's status / code / reason.
     */
    fun logLine(e: Throwable): String {
        val root = generateSequence(e) { it.cause }.take(6).last()
        val detail = when (e) {
            is Failure -> " ${e.status}" + (e.code?.let { " $it" } ?: "") + (e.reason?.let { "/$it" } ?: "")
            is PoliteHttp.HttpStatus -> " ${e.code}"
            else -> ""
        }
        return e.javaClass.simpleName + detail + (if (root !== e) " <- " + root.javaClass.simpleName else "")
    }

    // ---------------- Route ----------------

    /** The POST /api/maps/route body: always km, no via or alternates, [heading] only when the car is moving. */
    fun routeRequest(from: LatLon, to: LatLon, lang: String, heading: Double? = null): String = JSONObject()
        .put("from", pt(from)).put("to", pt(to)).put("units", "km").put("costing", "auto").put("locale", lang)
        .apply { heading?.takeIf { it.isFinite() }?.let { put("heading", (((Math.round(it) % 360) + 360) % 360).toInt()) } }
        .toString()

    private fun pt(p: LatLon) = JSONObject().put("lat", Math.round(p.lat * 1e6) / 1e6).put("lon", Math.round(p.lon * 1e6) / 1e6)

    /**
     * A route reply as the planner's [RawRoute] (source "gateway") and the turn-by-turn data, timed by [DriveTime]. Edge speeds come from
     * each maneuver's km and minutes over its shape span (shape_index is already global across legs); elevation
     * nulls are filled. Throws on a reply that isn't a route (the caller then falls back).
     */
    fun route(body: String): Pair<RawRoute, NavRoute> = route(JSONObject(body))

    /** The same for a reply already parsed (it is only read). */
    fun route(o: JSONObject): Pair<RawRoute, NavRoute> {
        val pts = Polyline.decode(o.optString("polyline"), 6)
        if (pts.size < 2) throw IOException("gateway route without a line")
        val speeds = FloatArray(pts.size - 1) { Float.NaN }
        val ms = o.optJSONArray("maneuvers") ?: JSONArray()
        val mans = ArrayList<NavManeuver>()
        val times = DriveTime.of(o, pts)
        for (i in 0 until ms.length()) {
            val m = ms.getJSONObject(i)
            mans.add(maneuver(m).let { x -> if (times == null) x else x.copy(min = times.stepMin[i]) })
            val b = m.optInt("shape_index", 0).coerceIn(0, speeds.size)
            val e = (if (i + 1 < ms.length()) ms.getJSONObject(i + 1).optInt("shape_index", pts.size - 1) else pts.size - 1).coerceIn(b, speeds.size)
            val km = m.optDouble("km", 0.0); val min = m.optDouble("min", 0.0)
            val v = if (km > 0 && min > 0) (km / (min / 60)).toFloat() else Float.NaN
            for (k in b until e) speeds[k] = v
        }
        RouteParse.fillGaps(speeds)
        val el = o.optJSONObject("elevation")
        val elev = el?.optJSONArray("m")?.takeIf { it.length() > 0 }?.let { a ->
            FloatArray(a.length()) { if (a.isNull(it)) Float.NaN else a.optDouble(it, Double.NaN).toFloat() }.also(RouteParse::fillGaps)
        }
        val step = el?.optDouble("step_km", 1.0)?.takeIf { it.isFinite() && it > 0 }?.coerceAtLeast(1.0) ?: 1.0
        // Valhalla's own edge speeds (finer than one speed per maneuver) and the posted limits, per edge: the limits
        // give the energy model the speed the car really cruises at (ProfileBuilder.cruiseKmh), the router's speeds
        // only the time
        val totalKm = o.optDouble("km", 0.0)
        val edgeSpeeds = o.optJSONArray("edge_speeds")?.let { steps(it) }?.takeIf { it.isNotEmpty() }
        if (edgeSpeeds != null) perEdge(pts, totalKm, edgeSpeeds).forEachIndexed { k, v -> if (!v.isNaN() && v >= 3f) speeds[k] = v }
        times?.edgeKmh?.copyInto(speeds)
        val limitSteps = o.optJSONArray("speed_limits")?.let { steps(it, noLimitKmh = NO_LIMIT_CRUISE_KMH) }?.takeIf { it.isNotEmpty() }
        val raw = RawRoute(pts, speeds, elev, step, totalKm, (times?.totalMin ?: o.optDouble("min", 0.0)) * 60, "gateway",
            limitSteps?.let { perEdge(pts, totalKm, it) })
        val limits = o.optJSONArray("speed_limits")?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { l ->
                val v = l.opt("kmh")
                l.optDouble("km_from_start", 0.0) to when (v) {
                    is Number -> v.toInt()
                    "none" -> NavRoute.NO_LIMIT
                    else -> null
                }
            }
        }
        val nav = NavRoute(o.optString("polyline"), mans, limits.orEmpty(), limits == null || o.optBoolean("speed_limits_partial"),
            o.optString("attribution"), complete = limits != null && !o.optBoolean("speed_limits_partial") && elev != null)
        return raw to nav
    }

    private fun str(o: JSONObject, k: String): String? = if (o.isNull(k)) null else o.optString(k).ifBlank { null }

    /** A road without a speed limit ("none"), as the energy model's posted limit: the cruise speed cap decides. */
    const val NO_LIMIT_CRUISE_KMH = 130.0

    /** `[{km_from_start, kmh}]` steps (speed limits or edge speeds), sorted; unknown values (null) as NaN. */
    internal fun steps(a: JSONArray, noLimitKmh: Double = Double.NaN): List<Pair<Double, Double>> =
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { l ->
            val km = l.optDouble("km_from_start", Double.NaN).takeIf { it.isFinite() && it >= 0 } ?: return@mapNotNull null
            km to when (val v = l.opt("kmh")) {
                is Number -> v.toDouble().takeIf { it.isFinite() && it > 0 } ?: Double.NaN
                "none" -> noLimitKmh
                else -> Double.NaN
            }
        }.sortedBy { it.first }

    /**
     * Pure: [steps] (each value holds from its km to the next step's) as one value per edge of [pts], at each edge's
     * middle. The route's own length [totalKm] maps the gateway's km onto the line's (they differ by a few %).
     */
    internal fun perEdge(pts: List<LatLon>, totalKm: Double, steps: List<Pair<Double, Double>>): FloatArray {
        val cum = Polyline.cumulativeKm(pts)
        val geo = cum.last()
        val scale = if (totalKm > 0 && geo > 0) (totalKm / geo).coerceIn(0.9, 1.1) else 1.0
        val out = FloatArray(pts.size - 1) { Float.NaN }
        var j = -1
        for (k in out.indices) {
            val mid = (cum[k] + cum[k + 1]) / 2 * scale
            while (j + 1 < steps.size && steps[j + 1].first <= mid) j++
            if (j >= 0) out[k] = steps[j].second.toFloat()
        }
        return out
    }

    private fun maneuver(m: JSONObject): NavManeuver {
        val lanes = m.optJSONArray("lanes")?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { l ->
                NavLane(l.optJSONArray("indications")?.let { ia -> (0 until ia.length()).map { ia.optString(it) } }.orEmpty(),
                    l.optBoolean("valid"), l.optBoolean("active"), str(l, "valid_indication"), str(l, "active_indication"))
            }
        }.orEmpty()
        val exit = m.optJSONObject("exit")?.let { e -> e.keys().asSequence().associateWith { e.optString(it) } }.orEmpty()
        return NavManeuver(m.optString("type"), m.optString("instruction"), str(m, "verbal_pre"), str(m, "verbal_post"),
            str(m, "verbal_alert"), m.optString("street"), m.optDouble("km_from_start", 0.0), m.optDouble("km", 0.0),
            m.optDouble("min", 0.0), m.optInt("shape_index", 0), m.optInt("leg", 0), lanes, exit,
            if (m.has("roundabout_exit")) m.optInt("roundabout_exit") else null)
    }

    // ---------------- Places ----------------

    fun geocodePath(q: String, near: LatLon?, lang: String, limit: Int = 5): String =
        "/api/maps/geocode?q=" + java.net.URLEncoder.encode(q.trim().take(200), "UTF-8") +
            (near?.let { String.format(Locale.US, "&near=%.1f,%.1f", it.lat, it.lon) } ?: "") +
            "&limit=$limit&lang=" + java.net.URLEncoder.encode(lang, "UTF-8")

    fun reversePath(at: LatLon, lang: String): String =
        String.format(Locale.US, "/api/maps/reverse?lat=%.4f&lon=%.4f&lang=", at.lat, at.lon) + java.net.URLEncoder.encode(lang, "UTF-8")

    /** A geocode reply as search results, best first. */
    fun places(body: String): List<Place> {
        val a = JSONObject(body).optJSONArray("results") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { r ->
            val lat = r.optDouble("lat"); val lon = r.optDouble("lon")
            if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return@mapNotNull null
            val label = r.optString("label")
            val name = r.optString("name").ifBlank { label }
            if (name.isBlank()) null else Place(name, lat, lon, label.ifBlank { null }, PlaceKind.SEARCH, hit(r))
        }
    }

    /** One geocode result's km, far, source ("smart" is a web result), confidence, category and type. */
    fun hit(r: JSONObject): SearchHit = SearchHit(
        km = r.optDouble("km").takeIf { it.isFinite() && it >= 0 },
        far = r.optBoolean("far", false),
        web = r.optString("source") == "smart",
        confidence = r.optDouble("confidence").takeIf { it.isFinite() }?.coerceIn(0.0, 1.0),
        category = str(r, "category"),
        type = str(r, "type"),
        conflict = r.optBoolean("conflict", false),
    )

    /**
     * The note over the list when the reply holds results with conflict: true (one address, more than one map
     * point): the gateway's own note, or [org.oceanlive.nova.nav.PlaceList.CONFLICT_NOTE]. Null otherwise.
     */
    fun conflictNote(body: String): String? = runCatching { conflictNote(JSONObject(body)) }.getOrNull()

    fun conflictNote(o: JSONObject): String? {
        val a = o.optJSONArray("results") ?: return null
        if ((0 until a.length()).none { a.optJSONObject(it)?.optBoolean("conflict", false) == true }) return null
        return o.optString("note").trim().take(200).ifBlank { null } ?: org.oceanlive.nova.nav.PlaceList.CONFLICT_NOTE
    }

    /**
     * Whether a geocode reply may be cached on the car: not when the gateway's smart search couldn't be used
     * (smart_unavailable: a limit or a failure), so the next search asks again instead of keeping map-only matches.
     */
    fun cacheable(body: String): Boolean = runCatching { !JSONObject(body).has("smart_unavailable") }.getOrDefault(false)

    /** Why a geocode reply's web search wasn't used (the gateway's smart_unavailable), or null. */
    fun smartUnavailable(body: String): String? = runCatching { JSONObject(body).optString("smart_unavailable").ifBlank { null } }.getOrNull()

    /**
     * Whether a geocode reply holds only map (Nominatim) guesses where the web search should have answered: its
     * smart search couldn't be used (smart_unavailable), or it ran (mode "smart") and none of its results came from
     * it. The copilot then never goes to a result by itself (copilot/CopilotPlaces.decide).
     */
    fun webMissed(body: String): Boolean = runCatching {
        val o = JSONObject(body)
        if (o.optString("smart_unavailable").isNotBlank()) return@runCatching true
        if (o.optString("mode") != "smart") return@runCatching false
        val a = o.optJSONArray("results") ?: return@runCatching true
        (0 until a.length()).none { a.optJSONObject(it)?.optString("source") == "smart" }
    }.getOrDefault(true)

    /** A reverse reply as a place, or null when the gateway found no address there. */
    fun reverse(body: String): Place? {
        val o = JSONObject(body)
        val r = if (o.isNull("result")) return null else o.optJSONObject("result") ?: return null
        val lat = r.optDouble("lat"); val lon = r.optDouble("lon")
        if (!lat.isFinite() || !lon.isFinite()) return null
        val name = r.optString("name").ifBlank { listOfNotNull(str(r, "house_number"), str(r, "road")).joinToString(" ") }
            .ifBlank { str(r, "label") ?: return null }
        return Place(name, lat, lon, str(r, "label"), PlaceKind.COORDS)
    }

    // ---------------- Chargers ----------------

    /**
     * The POST /api/maps/chargers-along body. No min_kw: the server would drop stations without kW tagged. dc_only:
     * the server drops AC-only stations before its 300-charger cut but keeps ones with no power or sockets tagged
     * (an older server ignores it).
     */
    fun chargersRequest(line: List<LatLon>, corridorKm: Double = CorridorChargers.CORRIDOR_KM): String =
        JSONObject().put("polyline", Polyline.encode(line, 6)).put("corridor_km", corridorKm).put("dc_only", true).toString()

    class ChargerReply(val chargers: List<Charger>, val truncated: Boolean, val partial: Boolean)

    /** A chargers-along reply, or null when [body] isn't one (an Overpass reply cached under the same key, say). */
    fun chargersOrNull(body: String): ChargerReply? = runCatching {
        val o = JSONObject(body)
        val a = o.optJSONArray("chargers") ?: return null
        ChargerReply((0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::charger) }, o.optBoolean("truncated"), o.optBoolean("partial"))
    }.getOrNull()

    /**
     * One gateway charger as Nova's: "osm:node/123" ids like ChargerParse's, so dedup and caching agree; the server's
     * Open Charge Map sites ("ocm/123") as "ocm:123", like the car's own OCM results.
     */
    fun charger(c: JSONObject): Charger? {
        val raw = str(c, "id") ?: return null
        val ocm = raw.startsWith("ocm/")
        val lat = c.optDouble("lat"); val lon = c.optDouble("lon")
        if (!lat.isFinite() || !lon.isFinite()) return null
        val operator = str(c, "operator") ?: str(c, "network")
        val plugs = c.optJSONArray("plugs")?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("type")?.let(ChargerParse::plugOfSocket) }.distinct().sorted()
        }.orEmpty()
        return Charger(
            id = if (ocm) "ocm:" + raw.removePrefix("ocm/") else "osm:$raw", lat = lat, lon = lon,
            name = str(c, "name") ?: operator ?: "Charging station",
            operator = operator,
            maxKw = if (c.isNull("kw")) null else c.optDouble("kw").takeIf { it.isFinite() && it > 0 },
            plugs = plugs,
            capacity = if (c.isNull("capacity")) null else c.optInt("capacity").takeIf { it > 0 },
            access = null,
            fee = when (str(c, "fee")?.lowercase()) { "yes" -> true; "no" -> false; else -> null },
            openingHours = str(c, "hours"),
            address = null,
            source = if (ocm) "ocm" else "osm",
        )
    }

    // ---------------- Weather ----------------

    /** Start, a third, two thirds and the end of the route's weather samples (fewer when there are fewer). */
    fun <T> fewSamples(samples: List<T>, n: Int = 4): List<T> {
        if (samples.size <= n) return samples
        return (0 until n).map { j -> samples[Math.round(j * (samples.size - 1) / (n - 1).toDouble()).toInt()] }
    }

    /** GET /api/maps/weather for [at], rounded to 2 decimals (~1 km) as the server rounds it too. */
    fun weatherPath(at: LatLon, imperial: Boolean = false): String =
        String.format(Locale.US, "/api/maps/weather?lat=%.2f&lon=%.2f&units=", at.lat, at.lon) + if (imperial) "imperial" else "metric"

    /**
     * A weather reply rebuilt with Open-Meteo's field names (temperature_2m, ...), so the copilot's weather summary
     * reads either source. Units are as asked in [weatherPath].
     */
    fun weatherAsOpenMeteo(body: String): String {
        val o = JSONObject(body)
        val out = JSONObject().put("timezone", o.opt("timezone") ?: JSONObject.NULL)
        o.optJSONObject("current")?.let { c ->
            out.put("current", JSONObject().put("time", c.opt("time")).put("temperature_2m", c.opt("temp"))
                .put("apparent_temperature", c.opt("feels")).put("wind_speed_10m", c.opt("wind"))
                .put("wind_direction_10m", c.opt("wind_dir")).put("wind_gusts_10m", c.opt("gust"))
                .put("precipitation", c.opt("precip")).put("weather_code", c.opt("code"))
                .put("is_day", when (c.opt("is_day")) { true -> 1; false -> 0; else -> JSONObject.NULL }))
        }
        o.optJSONObject("hourly")?.let { h ->
            out.put("hourly", JSONObject().put("time", h.optJSONArray("time") ?: JSONArray())
                .put("temperature_2m", h.optJSONArray("temp") ?: JSONArray()).put("wind_speed_10m", h.optJSONArray("wind") ?: JSONArray())
                .put("wind_direction_10m", h.optJSONArray("wind_dir") ?: JSONArray()).put("wind_gusts_10m", h.optJSONArray("gust") ?: JSONArray())
                .put("precipitation_probability", h.optJSONArray("precip_prob") ?: JSONArray())
                .put("precipitation", h.optJSONArray("precip") ?: JSONArray()).put("weather_code", h.optJSONArray("code") ?: JSONArray()))
        }
        return out.toString()
    }

    /** A weather reply as one point of the planner's forecast: local hour strings turned into unix seconds. */
    fun weatherPoint(body: String, at: LatLon): WeatherPoint? {
        val o = JSONObject(body)
        val h = o.optJSONObject("hourly") ?: return null
        val time = h.optJSONArray("time") ?: return null
        val tz = java.util.TimeZone.getTimeZone(o.optString("timezone").ifBlank { "GMT" })
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US).apply { timeZone = tz }
        val n = time.length()
        val ts = LongArray(n) { i -> runCatching { fmt.parse(time.optString(i))!!.time / 1000 }.getOrDefault(Long.MIN_VALUE) }
        if (n == 0 || ts.any { it == Long.MIN_VALUE }) return null
        fun f(k: String) = h.optJSONArray(k).let { a -> FloatArray(n) { if (a == null || a.isNull(it)) Float.NaN else a.optDouble(it, Double.NaN).toFloat() } }
        return WeatherPoint(at.lat, at.lon, ts, f("temp"), f("wind"), f("wind_dir"))
    }
}

/** One lane at a maneuver: its arrows, whether it is a lane to take, and the arrow to highlight. */
data class NavLane(val indications: List<String>, val valid: Boolean, val active: Boolean, val validIndication: String?, val activeIndication: String?)

/** One turn-by-turn step from the gateway (spoken lines from the routing engine, in the car's language). */
data class NavManeuver(
    val type: String,
    val instruction: String,
    val verbalPre: String?,
    val verbalPost: String?,
    val verbalAlert: String?,
    val street: String,
    val kmFromStart: Double,
    val km: Double,
    val min: Double,
    val shapeIndex: Int,
    val leg: Int,
    val lanes: List<NavLane>,
    val exit: Map<String, String>,
    val roundaboutExit: Int?,
)

/**
 * The navigation side of a gateway route: the line, maneuvers, speed limits as changes (km from start, km/h; null
 * unknown, [NO_LIMIT] none). [complete]: speed limits and elevation all came; otherwise it is cached only briefly.
 */
class NavRoute(
    val polyline: String,
    val maneuvers: List<NavManeuver>,
    val speedLimits: List<Pair<Double, Int?>>,
    val limitsPartial: Boolean,
    val attribution: String,
    val complete: Boolean,
) {
    fun toJson(): JSONObject = JSONObject().put("polyline", polyline).put("attribution", attribution)
        .put("partial", limitsPartial).put("complete", complete)
        .put("limits", JSONArray().also { a -> speedLimits.forEach { (km, v) -> a.put(JSONArray().put(km).put(v ?: JSONObject.NULL)) } })
        .put("maneuvers", JSONArray().also { a ->
            maneuvers.forEach { m ->
                a.put(JSONObject().put("type", m.type).put("instruction", m.instruction).put("verbal_pre", m.verbalPre)
                    .put("verbal_post", m.verbalPost).put("verbal_alert", m.verbalAlert).put("street", m.street)
                    .put("km_from_start", m.kmFromStart).put("km", m.km).put("min", m.min).put("shape_index", m.shapeIndex)
                    .put("leg", m.leg).put("roundabout_exit", m.roundaboutExit)
                    .put("exit", JSONObject(m.exit as Map<*, *>))
                    .put("lanes", JSONArray().also { la ->
                        m.lanes.forEach { l ->
                            la.put(JSONObject().put("indications", JSONArray(l.indications)).put("valid", l.valid).put("active", l.active)
                                .put("valid_indication", l.validIndication).put("active_indication", l.activeIndication))
                        }
                    }))
            }
        })

    companion object {
        /** A road with no speed limit ("none" from the gateway). */
        const val NO_LIMIT = Int.MAX_VALUE
        /** Cache lifetimes: complete navigation data like the profile; incomplete only an hour. */
        const val COMPLETE_TTL_MS = 7 * RouteCache.DAY
        const val PARTIAL_TTL_MS = 3_600_000L
    }
}
