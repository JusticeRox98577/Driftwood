package org.oceanlive.nova.nav

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.oceanlive.nova.nav.guide.NavRoute
import org.oceanlive.nova.route.GatewayParse
import org.oceanlive.nova.route.MapGateway
import org.oceanlive.nova.route.blockingConnection
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A place from the gateway's search (or a recent / favourite); [hit]: what the search said about it (far, web, ...). */
data class NavPlace(val name: String, val label: String, val lat: Double, val lon: Double, val km: Double? = null,
                    val hit: org.oceanlive.nova.route.SearchHit? = null)

/** A search's places in the gateway's order (near first), and why its web search wasn't used, if it wasn't. */
data class NavSearch(val places: List<NavPlace>, val smartUnavailable: String? = null, val conflictNote: String? = null)

/**
 * The Ocean Live map gateway (Fisker-Ocean-Apps hardware/src/maps.ts, /api/maps/... on hardware.oceanlive.org): routes,
 * search and the map style. The server does the heavy work (Valhalla, Nominatim, speed limits) and sends compact JSON.
 * Signed in with the copilot's Ocean Live session, through [MapGateway] (shared with the Route tab); search only on a
 * driver's press, never on a timer (Nominatim's rule). Every call runs on Dispatchers.IO.
 */
object NavApi {
    /** The gateway's own deadline is 25 s (MAPS_DEADLINE_MS). */
    private const val READ_MS = 28_000L
    /** A business search (the gateway asks Claude with web search, then geocodes each address) can take 10-45 s. */
    const val SEARCH_MS = 55_000L
    private const val CONNECT_MS = 8_000
    /** A map style or the style list, all told. */
    private const val STYLE_MS = 20_000L
    private const val MAX_BYTES = 8 * 1024 * 1024

    /** Why a call failed, in words for the screen. [signIn]: the session is missing or no longer valid. */
    class NavError(message: String, val signIn: Boolean = false, val code: String? = null) : IOException(message)

    /** Signed in with a token that looks like one (the same rule as the Route tab: [MapGateway]). */
    fun signedIn(c: Context): Boolean = MapGateway.signedIn(c)

    private fun ua(c: Context) = "OceanLive-Nova/" + org.oceanlive.nova.BuildConfigInfo.version(c) + " (Android; navigation)"

    /**
     * One signed-in gateway call through [MapGateway], so navigation and the Route tab share its pauses (429, daily
     * limit, a bad sign-in) and its debug-only gateway URL. A running pause answers at once, without a request.
     */
    private suspend fun call(c: Context, kind: GatewayParse.Kind, path: String, body: JSONObject? = null, timeoutMs: Long = READ_MS): JSONObject {
        MapGateway.pausedBy(c, kind)?.let { throw navError(it) }
        val text = try { MapGateway.call(c, kind, path, body?.toString(), timeoutMs = timeoutMs) }
            catch (f: GatewayParse.Failure) { throw navError(f) }
        return runCatching { JSONObject(text) }.getOrNull() ?: throw NavError("The map service sent a reply Driftwood can't read.")
    }

    /** Pure: a gateway failure in words for the screen (and whether signing in again would help). */
    fun navError(f: GatewayParse.Failure): NavError {
        val msg = f.message?.takeIf { it != "HTTP ${f.status}" && it != "not signed in" }
        return when {
            f.status == 401 -> NavError(SIGN_IN, signIn = true, code = f.code)
            f.status == 403 -> NavError(msg ?: "Maps aren't turned on for this Ocean Live account yet.", code = f.code)
            f.status == 429 -> NavError(msg ?: "Too many map requests. Try again in a minute.", code = f.code)
            f.status == 404 && f.code == "not_found" -> NavError("Couldn't find that place.", code = f.code)
            f.status == 422 -> NavError("No route found to there.", code = f.code)
            else -> NavError(msg ?: "The map service didn't answer (HTTP ${f.status}).", code = f.code)
        }
    }

    /**
     * Place search; only call on the driver's press. The results come nearest first as the gateway ranks them; the
     * screen lists them and the driver picks one (never the first by itself). A business search waits for the
     * gateway's web search ([SEARCH_MS]).
     */
    suspend fun search(c: Context, query: String, nearLat: Double?, nearLon: Double?): NavSearch = withContext(Dispatchers.IO) {
        val q = java.net.URLEncoder.encode(query.trim(), "UTF-8")
        val near = if (nearLat != null && nearLon != null) "&near=%.4f,%.4f".format(java.util.Locale.US, nearLat, nearLon) else ""
        val lang = java.net.URLEncoder.encode(java.util.Locale.getDefault().toLanguageTag(), "UTF-8")
        val o = call(c, GatewayParse.Kind.GEOCODE, "/api/maps/geocode?q=$q$near&limit=5&lang=$lang", timeoutMs = SEARCH_MS)
        parseSearch(o)
    }

    /** Pure: a geocode reply as the list the screen shows. */
    fun parseSearch(o: JSONObject): NavSearch =
        NavSearch(parsePlaces(o.optJSONArray("results")), o.optString("smart_unavailable").ifBlank { null }, GatewayParse.conflictNote(o))

    /** A route from the car to [to] (or to a free-text place [query]); [heading] keeps the first instruction sensible. */
    suspend fun route(c: Context, fromLat: Double, fromLon: Double, heading: Double?, to: NavPlace?, query: String? = null, imperial: Boolean,
                      via: List<NavPlace> = emptyList(), profile: String = PROFILE_FASTEST): NavRoute =
        parseRoute(routeReply(c, fromLat, fromLon, heading, to, query, imperial, via, profile))

    /** Pure: a route reply (or one of its alternates) as a route to guide on. */
    fun parseRoute(o: JSONObject): NavRoute =
        try { NavRoute.fromGateway(o) } catch (e: IllegalArgumentException) { throw NavError("The route came back empty.") }

    /**
     * POST /api/maps/route's whole answer: the route, its elevation and speeds (for the energy score), and up to
     * [alternates] other routes (only without [via]: Valhalla gives none for a route with stops). [via] are charging
     * stops ("break" stops: each starts a new leg). [profile] is "fastest" or "eco" (the gateway's energy-friendly
     * costing: lower top speed, fewer motorways).
     */
    suspend fun routeReply(c: Context, fromLat: Double, fromLon: Double, heading: Double?, to: NavPlace?, query: String? = null,
                           imperial: Boolean, via: List<NavPlace> = emptyList(), profile: String = PROFILE_FASTEST,
                           alternates: Int = 0): JSONObject = withContext(Dispatchers.IO) {
        call(c, GatewayParse.Kind.ROUTE, "/api/maps/route", routeBody(fromLat, fromLon, heading, to, query, imperial, via, profile, alternates))
    }

    /** Pure: the request body for [routeReply]. */
    fun routeBody(fromLat: Double, fromLon: Double, heading: Double?, to: NavPlace?, query: String?, imperial: Boolean,
                  via: List<NavPlace> = emptyList(), profile: String = PROFILE_FASTEST, alternates: Int = 0,
                  locale: String = java.util.Locale.getDefault().toLanguageTag()): JSONObject {
        val body = JSONObject()
            .put("from", JSONObject().put("lat", fromLat).put("lon", fromLon))
            .put("costing", "auto")
            .put("units", if (imperial) "mi" else "km")
            .put("locale", locale)
        if (to != null) body.put("to", JSONObject().put("lat", to.lat).put("lon", to.lon))
        else body.put("to", JSONObject().put("query", query ?: throw NavError("No destination.")))
        if (heading != null) body.put("heading", Math.floorMod(Math.round(heading).toInt(), 360))
        val stops = via.filter { !it.lat.isNaN() && !it.lon.isNaN() }.take(MAX_VIA)
        if (stops.isNotEmpty()) body.put("via", JSONArray().also { a -> stops.forEach { a.put(JSONObject().put("lat", it.lat).put("lon", it.lon)) } })
        if (profile != PROFILE_FASTEST) body.put("profile", profile)
        if (alternates > 0 && stops.isEmpty()) body.put("alternates", alternates.coerceAtMost(2))
        return body
    }

    const val PROFILE_FASTEST = "fastest"
    const val PROFILE_ECO = "eco"
    /** The gateway takes at most 5 via stops. */
    const val MAX_VIA = 5
    /** The gateway's eco costing caps speeds at this (hardware/src/maps.ts ECO_COSTING.top_speed): the card says so. */
    const val ECO_TOP_SPEED_KMH = 105

    /**
     * The gateway's map style list (/api/maps/tiles): Ocean Live's own style first while its own tiles answer, then
     * OpenFreeMap's styles. [org.oceanlive.nova.nav.map.MapStyleChoice] picks from it. Public: no sign-in, no limits.
     */
    suspend fun styleList(c: Context): String = withContext(Dispatchers.IO) {
        // where the car is, to the whole degree (~100 km): the gateway offers our own tiles only where they exist,
        // which the network's country can't tell (a roaming SIM, a VPN)
        val at = runCatching { GpsStatus.lastKnown(c, 24 * 3_600_000L) }.getOrNull()
        fetchText(c, MapGateway.baseUrl(c) + "/api/maps/tiles" + nearQuery(at?.latitude, at?.longitude))
    }

    /** Pure: "?near=lat,lon" rounded to whole degrees, or "" when the position isn't known. */
    fun nearQuery(lat: Double?, lon: Double?): String {
        if (lat == null || lon == null || lat.isNaN() || lon.isNaN() || kotlin.math.abs(lat) > 90 || kotlin.math.abs(lon) > 180) return ""
        return "?near=${Math.round(lat)},${Math.round(lon)}"
    }

    /**
     * Fetches a style JSON. The session token goes only to the gateway's own host (a style served by its tile
     * proxy needs the sign-in); the public tile host gets none. Within [STYLE_MS]; cancelling the caller (the map
     * closed) ends the connection.
     */
    suspend fun fetchText(c: Context, url: String): String = withContext(Dispatchers.IO) {
        require(url.startsWith("https://"))
        val deadline = android.os.SystemClock.elapsedRealtime() + STYLE_MS
        fun left(): Int = (deadline - android.os.SystemClock.elapsedRealtime()).toInt().also { if (it <= 0) throw java.net.SocketTimeoutException("deadline") }
        blockingConnection(URL(url).openConnection() as HttpURLConnection) { conn -> try {
            conn.connectTimeout = CONNECT_MS; conn.readTimeout = left()
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", ua(c))
            val token = if (sameHost(url, MapGateway.baseUrl(c))) MapGateway.token(c) else null
            if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
            if (conn.responseCode != 200) throw NavError("Map style HTTP ${conn.responseCode}")
            conn.inputStream.use { readBounded(it) { conn.readTimeout = left() } }
        } finally { conn.disconnect() } }
    }

    /** Pure: both https URLs name the same host (case aside); anything unparsable is "not the same". */
    fun sameHost(a: String, b: String): Boolean {
        val ha = runCatching { java.net.URI(a).host }.getOrNull() ?: return false
        val hb = runCatching { java.net.URI(b).host }.getOrNull() ?: return false
        return ha.equals(hb, ignoreCase = true) && a.startsWith("https://") && b.startsWith("https://")
    }

    /** Reads at most [MAX_BYTES] (InputStream.readNBytes needs Android 13; the ICC runs 8.1); [onRead] after each part. */
    private fun readBounded(s: java.io.InputStream, onRead: () -> Unit): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (out.size() < MAX_BYTES) {
            val n = s.read(buf, 0, minOf(buf.size, MAX_BYTES - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
            onRead()
        }
        return out.toString("UTF-8")
    }

    fun parsePlaces(a: JSONArray?): List<NavPlace> {
        if (a == null) return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val p = a.optJSONObject(i) ?: return@mapNotNull null
            val lat = p.optDouble("lat"); val lon = p.optDouble("lon")
            if (lat.isNaN() || lon.isNaN()) null
            else {
                val hit = GatewayParse.hit(p)
                NavPlace(p.optString("name").ifBlank { p.optString("label") }, p.optString("label"), lat, lon, hit.km, hit)
            }
        }
    }

    const val SIGN_IN = "Sign in to Ocean Live (Settings, Copilot) to use navigation."
}
