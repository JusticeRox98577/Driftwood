package org.oceanlive.nova.route

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import org.oceanlive.nova.charge.Charger
import org.oceanlive.nova.charge.ChargerParse
import org.oceanlive.nova.charge.LatLon
import java.net.URLEncoder
import java.util.Locale

// The network side of the planner: geocoding, routing (with elevation), weather and corridor chargers, each through
// Ocean Live's map gateway when signed in (MapGateway), else PoliteHttp, and the disk cache. Every function is suspend and runs on Dispatchers.IO (PoliteHttp switches).

/**
 * A time limit for one plan (the copilot's plan_route has to answer within its tool budget). [ms] is how long the
 * next network step may take: its usual timeout, cut to what is left minus [keep] for the steps after it.
 * [atMs] is on the elapsedRealtime clock; null means no limit (the Route screen).
 */
class Deadline(val atMs: Long?, private val clock: () -> Long = { SystemClock.elapsedRealtime() }) {
    fun left(): Long = if (atMs == null) Long.MAX_VALUE else atMs - clock()
    fun ms(usual: Long, keep: Long = 0): Long = minOf(usual, left() - keep)
    /** Under [minMs] left for a step: skip it (and say so) rather than start a request that can't finish. */
    fun tooLate(minMs: Long = 2_000, keep: Long = 0): Boolean = ms(Long.MAX_VALUE, keep) < minMs

    companion object {
        val NONE = Deadline(null)
        fun inMs(ms: Long?) = Deadline(ms?.let { SystemClock.elapsedRealtime() + it })
    }
}

/**
 * Place search, only on submit (no search-as-you-type, per Nominatim's policy); results cached 30 days. Signed in to
 * Ocean Live: the map gateway first, else (or when it fails) Nominatim directly, which works on the car's Android.
 *
 * A business-like query goes to the gateway's smart search (Claude with web search names the businesses near the
 * car, the gateway geocodes their addresses), which takes 10-45 s on a miss. With a position, its request runs for
 * up to [SMART_CALL_MS] whoever waits, and its answer is cached when it arrives, so a caller that gave up (the
 * copilot's tool budget) finds it next time. [waitForSmart]: the caller waits for it (the screens, navigate_to,
 * plan_route; whatever the query looks like, [org.oceanlive.nova.nav.PlaceList.waitsForWeb]) and a slow answer is
 * a "try again" rather than Nominatim's free-text guess,
 * which is what sent drivers to the wrong place; otherwise (weather, chargers near a place) Nominatim gets its
 * fair try as before. A reply whose smart search couldn't be used (smart_unavailable) is not cached.
 */
object Geocoder {
    /** How long one gateway search for a business may run (the gateway's own smart deadline is 45 s). */
    const val SMART_CALL_MS = 50_000L

    /**
     * A search's places, and how far to trust them. [smartUnavailable]: why the gateway's web search wasn't used
     * (its reason, or "gateway" when the car fell back to Nominatim directly for a business-like query), for the
     * note under the list. [webMissed]: a business-like search answered by map guesses only (no web result), so the
     * copilot asks instead of going ([org.oceanlive.nova.copilot.CopilotPlaces.decide]). [conflictNote]: some results
     * are one address at more than one map point (conflict), shown over the list; nothing picks among them by itself.
     */
    data class Result(val places: List<Place>, val smartUnavailable: String? = null, val webMissed: Boolean = false,
                      val conflictNote: String? = null)

    private fun fromGateway(body: String) =
        Result(GatewayParse.places(body), GatewayParse.smartUnavailable(body), GatewayParse.webMissed(body), GatewayParse.conflictNote(body))

    /** One request per query at a time: the copilot can ask for the same new place from several tools at once. */
    private val inFlight = HashMap<String, Deferred<String>>()
    private val flights = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun flight(key: String, fetch: suspend () -> String): Deferred<String> = synchronized(inFlight) {
        inFlight[key]?.takeIf { it.isActive } ?: flights.async { fetch() }.also { d ->
            inFlight[key] = d
            d.invokeOnCompletion { synchronized(inFlight) { if (inFlight[key] === d) inFlight.remove(key) } }
        }
    }

    suspend fun search(c: Context, query: String, near: LatLon?, cache: RouteCache, prefs: RoutePrefs, timeoutMs: Long = 15_000,
                       waitForSmart: Boolean = false): List<Place> = searchResult(c, query, near, cache, prefs, timeoutMs, waitForSmart).places

    /** [search] with the trust details ([Result]). */
    suspend fun searchResult(c: Context, query: String, near: LatLon?, cache: RouteCache, prefs: RoutePrefs, timeoutMs: Long = 15_000,
                             waitForSmart: Boolean = false): Result {
        val q = query.trim()
        if (q.length < 2) return Result(emptyList())
        Place.parseCoords(q)?.let { return Result(listOf(it)) }
        val lang = Locale.getDefault().toLanguageTag()
        val coarse = near?.let { LatLon(Math.round(it.lat * 10) / 10.0, Math.round(it.lon * 10) / 10.0) }
        val app = c.applicationContext
        val started = SystemClock.elapsedRealtime()
        val business = org.oceanlive.nova.nav.PlaceList.likelyWeb(q)
        // the caller waits for the web search whatever the query looks like (the gateway decides which search it is)
        val waitWeb = org.oceanlive.nova.nav.PlaceList.waitsForWeb(coarse != null, waitForSmart)
        if (MapGateway.usable(app, GatewayParse.Kind.GEOCODE) && timeoutMs >= 2_000) {
            val gkey = "gw2|$lang|$q|" + (coarse?.let { "${it.lat},${it.lon}" } ?: "")
            cache.get(RouteCache.Kind.GEOCODE, gkey)?.let { body -> runCatching { return fromGateway(body) } }
            // At most 2/5 of the time (6 s of 15 s), so Nominatim still has a fair try when the gateway is slow;
            // a business search the caller waits for gets nearly all of it.
            val gt = if (waitWeb) maxOf(1_000L, timeoutMs - 500) else minOf(12_000L, maxOf(3_000L, timeoutMs * 2 / 5), timeoutMs)
            try {
                val f = flight(gkey) {
                    MapGateway.call(app, GatewayParse.Kind.GEOCODE, GatewayParse.geocodePath(q, coarse, lang),
                        // with a position any query may become a web search: the request outlives a short wait
                        timeoutMs = if (coarse != null) maxOf(gt, SMART_CALL_MS) else gt).also {
                        GatewayParse.places(it)                       // only a readable reply is cached
                        if (GatewayParse.cacheable(it)) cache.put(RouteCache.Kind.GEOCODE, gkey, it)
                    }
                }
                return fromGateway(kotlinx.coroutines.withTimeout(gt) { f.await() })
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                // the search goes on (and is cached when it lands); a business guess from Nominatim's free text
                // is what sent drivers to the wrong place, so say "try again" instead
                if (waitWeb) throw RouteException("Still searching the web for \"${q.take(60)}\". Try again in a few seconds.", "slow")
            } catch (e: CancellationException) { throw e } catch (e: Exception) { /* Nominatim below */ }
        }
        val left = timeoutMs - (SystemClock.elapsedRealtime() - started)
        val path = RouteParse.nominatimPath(q, coarse)
        val key = "$lang|${path}"
        // Nominatim directly: for a business-like query that is a map guess, not the web search's answer
        val direct = { places: List<Place> -> Result(places, if (business && coarse != null) "gateway" else null, webMissed = business) }
        cache.get(RouteCache.Kind.GEOCODE, key)?.let { body -> runCatching { return direct(RouteParse.nominatim(body)) } }
        val body = try {
            if (left < 1_000) throw java.net.SocketTimeoutException("no time left")
            val f = flight(key) {
                PoliteHttp.fetch(app, prefs.nominatimUrl + path, timeoutMs = 15_000, headers = mapOf("Accept-Language" to lang))
                    .also { cache.put(RouteCache.Kind.GEOCODE, key, it) }
            }
            kotlinx.coroutines.withTimeout(left) { f.await() }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            cache.get(RouteCache.Kind.GEOCODE, key, allowStale = true)?.let { return direct(RouteParse.nominatim(it)) }
            throw RouteException("The place search took too long. Try again.", "offline")
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            cache.get(RouteCache.Kind.GEOCODE, key, allowStale = true)?.let { return direct(RouteParse.nominatim(it)) }
            throw RouteException("Couldn't reach the place search. Check the connection.", "offline")
        }
        return direct(RouteParse.nominatim(body))
    }
}

/**
 * The address of a point (a map tap, "where am I"): through the map gateway only, cached 30 days. There is no public
 * fallback, so without a sign-in (or when the gateway fails) it throws "Couldn't look up that address."
 */
object ReverseGeocoder {
    suspend fun lookup(c: Context, at: LatLon, cache: RouteCache): Place? {
        val lang = Locale.getDefault().toLanguageTag()
        val key = String.format(Locale.US, "rev|%.4f,%.4f|%s", at.lat, at.lon, lang)
        cache.get(RouteCache.Kind.GEOCODE, key)?.let { b -> runCatching { return GatewayParse.reverse(b) } }
        val app = c.applicationContext
        if (!MapGateway.usable(app, GatewayParse.Kind.REVERSE)) throw RouteException("Couldn't look up that address.", "offline")
        val body = try {
            MapGateway.call(app, GatewayParse.Kind.REVERSE, GatewayParse.reversePath(at, lang), timeoutMs = 8_000)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            throw RouteException("Couldn't look up that address.", "offline")
        }
        val place = runCatching { GatewayParse.reverse(body) }.getOrElse { throw RouteException("Couldn't look up that address.", "offline") }
        cache.put(RouteCache.Kind.GEOCODE, key, body)
        return place
    }
}

/**
 * The route: signed in to Ocean Live, the map gateway first (it also brings turn-by-turn data, kept as a [NavRoute]);
 * else, or when it fails, Valhalla (road, speeds and elevation in one call), else the OSRM demo plus Open-Meteo
 * elevation. The public routers accept only TLS 1.3, which the car's Android lacks, so on the car the gateway is
 * the way that works; the message for a failure says so ([GatewayParse.failureText]).
 */
object Router {
    suspend fun route(c: Context, from: LatLon, to: LatLon, cache: RouteCache, prefs: RoutePrefs, dl: Deadline = Deadline.NONE): RouteProfile {
        val key = String.format(Locale.US, "%.3f,%.3f>%.4f,%.4f|cap%d|kv%.2f|t2", from.lat, from.lon, to.lat, to.lon,
            prefs.cruiseCapKmh, prefs.speedFactor)
        cache.get(RouteCache.Kind.ROUTE, key)?.let { s -> runCatching { RouteProfile.fromJson(org.json.JSONObject(s)) }.getOrNull()?.let { return it } }
        val failures = ArrayList<Throwable>()
        // What the gateway failed with (or the failure behind its pause): the driver's message is about it.
        var gw: Throwable? = MapGateway.pausedBy(c.applicationContext, GatewayParse.Kind.ROUTE)
        val app = c.applicationContext
        if (MapGateway.usable(app, GatewayParse.Kind.ROUTE)) {
            try {
                val p = gateway(app, from, to, cache, prefs, dl, key)
                cache.put(RouteCache.Kind.ROUTE, key, p.toJson().toString())
                return p
            } catch (e: CancellationException) { throw e } catch (e: GatewayParse.Failure) {
                GatewayParse.routeError(e)?.let { throw it }          // no route / rejected: the public routers would agree
                gw = e
            } catch (e: Exception) { gw = e }
        }
        val profile = try {
            valhalla(c, from, to, prefs, dl)
        } catch (e: CancellationException) { throw e } catch (e: RouteException) {
            if (e.code == "no_route") throw e                       // a real "no path": OSRM won't find one either
            failures.add(e); osrm(c, from, to, cache, prefs, dl, failures, gw)
        } catch (e: Exception) {
            failures.add(e); osrm(c, from, to, cache, prefs, dl, failures, gw)
        }
        cache.put(RouteCache.Kind.ROUTE, key, profile.toJson().toString())
        return profile
    }

    /** The car's heading, sent to the gateway only while moving faster than 10 km/h (else it would mislead). */
    private fun heading(): Double? = org.oceanlive.nova.nav.LiveMap.location.value
        ?.takeIf { it.hasBearing() && it.speed > 10 / 3.6f }?.bearing?.toDouble()

    private suspend fun gateway(c: Context, from: LatLon, to: LatLon, cache: RouteCache, prefs: RoutePrefs, dl: Deadline, key: String): RouteProfile {
        // 30 s sits just above the server's own 25 s limit, so its "too slow" answer arrives first. With a deadline,
        // 80 % of what is left: on the car the public routers can't be reached anyway.
        val timeout = if (dl.atMs == null) 30_000L else minOf(30_000L, dl.left() * 8 / 10)
        val body = MapGateway.call(c, GatewayParse.Kind.ROUTE, "/api/maps/route",
            GatewayParse.routeRequest(from, to, Locale.getDefault().toLanguageTag(), heading()), timeout)
        val (raw, nav) = GatewayParse.route(body)
        var p = ProfileBuilder.build(raw, to, cruiseCapKmh = prefs.cruiseCapKmh.toDouble(), speedFactor = prefs.speedFactor.toDouble())
        // Incomplete navigation data (speed limits or elevation missing) is kept an hour, complete data a week.
        val ttl = if (nav.complete) NavRoute.COMPLETE_TTL_MS else NavRoute.PARTIAL_TTL_MS
        cache.put(RouteCache.Kind.ROUTE, "$key|nav", nav.toJson().put("until", System.currentTimeMillis() + ttl).toString())
        if (!p.hasElevation && !dl.tooLate(8_000)) {
            p = runCatching { Elevation.fill(c, p, cache, prefs, dl) }.getOrElse { if (it is CancellationException) throw it; p }
        }
        return p
    }

    private suspend fun valhalla(c: Context, from: LatLon, to: LatLon, prefs: RoutePrefs, dl: Deadline): RouteProfile {
        // With a deadline, Valhalla gets at most 60 % of what is left, so the OSRM fallback still has a chance.
        val body = PoliteHttp.fetch(c, prefs.valhallaUrl + "/route", RouteParse.valhallaRequest(from, to, Locale.getDefault().toLanguageTag()),
            timeoutMs = if (dl.atMs == null) 45_000 else minOf(45_000L, dl.left() * 6 / 10), maxBytes = 8 shl 20)
        val raw = RouteParse.valhalla(body)
        return ProfileBuilder.build(raw, to, cruiseCapKmh = prefs.cruiseCapKmh.toDouble(), speedFactor = prefs.speedFactor.toDouble())
    }

    private suspend fun osrm(c: Context, from: LatLon, to: LatLon, cache: RouteCache, prefs: RoutePrefs, dl: Deadline,
                             earlier: MutableList<Throwable>, gw: Throwable?): RouteProfile {
        val body = try {
            if (dl.tooLate(3_000)) throw java.net.SocketTimeoutException("no time left")
            PoliteHttp.fetch(c, prefs.osrmUrl + RouteParse.osrmPath(from, to), timeoutMs = dl.ms(45_000), maxBytes = 8 shl 20)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            earlier.add(e)
            // What each step failed with, for the log (a handshake failure means no TLS 1.3 on this Android). No
            // free text: a message can hold the request URL, and so the trip's ends.
            android.util.Log.w("Router", "routing failed: gateway " + (gw?.let(GatewayParse::logLine) ?: "not tried") +
                " | " + earlier.joinToString(" | ", transform = GatewayParse::logLine))
            throw RouteException(GatewayParse.failureText(gw, earlier.any(::isTls), earlier.isNotEmpty() && earlier.all(::isTimeout),
                MapGateway.signedIn(c)), "offline")
        }
        val raw = RouteParse.osrm(body)
        val p = ProfileBuilder.build(raw, to, cruiseCapKmh = prefs.cruiseCapKmh.toDouble(), speedFactor = prefs.speedFactor.toDouble())
        // Elevation is a refinement: skipped when the deadline is near (the plan then notes that hills aren't counted).
        if (dl.tooLate(8_000)) return p
        return runCatching { Elevation.fill(c, p, cache, prefs, dl) }.getOrElse { if (it is CancellationException) throw it; p }
    }

    /** A TLS handshake failure anywhere in [e]'s causes. */
    private fun isTls(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(6).any { it is javax.net.ssl.SSLException }
    private fun isTimeout(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(6).any { it is java.net.SocketTimeoutException }
}

/** Open-Meteo elevation, only for routes that came without it (OSRM). Up to 100 points a call, 3 calls at most. */
object Elevation {
    suspend fun fill(c: Context, p: RouteProfile, cache: RouteCache, prefs: RoutePrefs, dl: Deadline = Deadline.NONE): RouteProfile {
        val (pts, interval) = ProfileBuilder.samplePoints(p, 300)
        val out = FloatArray(pts.size)
        for (start in pts.indices step 100) {
            val chunk = pts.subList(start, minOf(pts.size, start + 100))
            val path = RouteParse.elevationPath(chunk)
            val body = cache.get(RouteCache.Kind.ELEVATION, path)
                ?: PoliteHttp.fetch(c, prefs.openMeteoUrl + path, timeoutMs = dl.ms(20_000, keep = 5_000)).also { cache.put(RouteCache.Kind.ELEVATION, path, it) }
            val e = RouteParse.elevation(body)
            if (e.size != chunk.size) throw RouteException("Elevation reply didn't match.", "no_elevation")
            e.copyInto(out, start)
        }
        return ProfileBuilder.withElevation(p, out, interval)
    }
}

/**
 * The Open-Meteo forecast at points along the route, at each point's arrival hour. Missing weather is not an error.
 * Open-Meteo directly first (one call for all points and the whole trip; it works on the car's Android); signed in
 * to Ocean Live and with that failing, up to 4 points through the map gateway for trips of 11 hours or less.
 */
object WeatherAlong {
    /** Less than this left for the forecast: not asked. */
    internal const val MIN_MS = 2_000L
    /** What the planner keeps back for its steps after the weather (the chargers and the stops). */
    internal const val PLAN_KEEP_MS = 6_000L
    /** Navigate asks for the forecast alone, with a budget of its own: nothing to keep back. */
    internal const val ALONG_KEEP_MS = 0L

    /** The weather per segment, and whether it came from a forecast (else only [fallbackTempC], no wind). */
    suspend fun fetch(c: Context, p: RouteProfile, departUnixS: Long, cache: RouteCache, prefs: RoutePrefs, fallbackTempC: Double?,
                      dl: Deadline = Deadline.NONE): Pair<SegmentWeather, Boolean> {
        val got = points(c, p, cache, prefs, dl, PLAN_KEEP_MS)
        if (got != null) return RouteEnergy.assign(p, got.first, got.second, departUnixS, fallbackTempC) to true
        return RouteEnergy.assign(p, emptyList(), emptyList(), departUnixS, fallbackTempC) to false
    }

    /**
     * The forecast along [p] once, for the Navigate tab to apply to each of its routes ([RouteWeather.on]); null when
     * neither Open-Meteo nor the gateway answered (the caller then plans at [fallbackTempC]).
     */
    suspend fun along(c: Context, p: RouteProfile, cache: RouteCache, prefs: RoutePrefs, fallbackTempC: Double?,
                      dl: Deadline = Deadline.NONE): RouteWeather? =
        points(c, p, cache, prefs, dl, ALONG_KEEP_MS)?.let { RouteWeather(it.first, fallbackTempC) }

    /** The forecast points along [p] and their km, or null; [keep] of [dl] stays for the caller's later steps. */
    private suspend fun points(c: Context, p: RouteProfile, cache: RouteCache, prefs: RoutePrefs, dl: Deadline, keep: Long): Pair<List<WeatherPoint>, List<Double>>? {
        val samples = RouteEnergy.weatherSamples(p)
        val hours = (Math.ceil(p.totalS / 3600.0).toInt() + 2 + (p.totalS / 3600.0 / 3).toInt())   // charging adds time
        val path = RouteParse.forecastPath(samples.map { it.first }, hours)
        val body = cache.get(RouteCache.Kind.WEATHER, path) ?: try {
            if (dl.tooLate(MIN_MS, keep)) null
            else PoliteHttp.fetch(c, prefs.openMeteoUrl + path, timeoutMs = dl.ms(15_000, keep)).also { cache.put(RouteCache.Kind.WEATHER, path, it) }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        val points = body?.let { runCatching { RouteParse.forecast(it) }.getOrNull() }.orEmpty()
        if (points.size == samples.size && points.isNotEmpty()) return points to samples.map { it.second }
        return gateway(c, p, samples, cache, dl, keep)
    }

    /** Up to 4 points one after another through the gateway (it forecasts 12 hours); null unless all of them came. */
    private suspend fun gateway(c: Context, p: RouteProfile, samples: List<Pair<LatLon, Double>>, cache: RouteCache,
                                dl: Deadline, keep: Long): Pair<List<WeatherPoint>, List<Double>>? {
        if (p.totalS > 11 * 3600.0 || !MapGateway.usable(c, GatewayParse.Kind.WEATHER)) return null
        val few = GatewayParse.fewSamples(samples)
        val pts = ArrayList<WeatherPoint>()
        for ((at, _) in few) {
            val path = GatewayParse.weatherPath(at)
            val body = cache.get(RouteCache.Kind.WEATHER, "gw|$path") ?: try {
                if (dl.tooLate(MIN_MS, keep)) return null
                MapGateway.call(c, GatewayParse.Kind.WEATHER, path, timeoutMs = dl.ms(10_000, keep))
                    .also { cache.put(RouteCache.Kind.WEATHER, "gw|$path", it) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { return null }
            pts.add(runCatching { GatewayParse.weatherPoint(body, at) }.getOrNull() ?: return null)
        }
        return pts to few.map { it.second }
    }
}

/**
 * DC chargers along the route, one query per ~250 km chunk, all chunks at once, cached a week. Per chunk, at the same
 * time: signed in to Ocean Live, the map gateway (OpenStreetMap through its own Overpass, server-side and cached);
 * with the owner's Open Charge Map key, OCM's corridor search from the car; and only when the gateway can't be used
 * (not signed in, paused, unreachable), the public Overpass mirrors directly (after a gateway 503 they are down for it
 * too). OSM and OCM results are merged (ChargerParse.merge: 60 m match, OSM kept, OCM fills power, plugs and status).
 * A chunk counts as missing only when no source answered for it, so the plan can tell "the search failed" from "no
 * charger there" ([Result.search]). With a [Deadline], cached chunks are used first and a chunk with no time left
 * comes from the stale cache or counts as missing (a partial plan with a note beats no answer).
 */
object CorridorFetch {
    class Result(val chargers: List<Charger>, val missingChunks: Int, val outOfTime: Boolean = false, val truncated: Boolean = false,
                 val totalChunks: Int = 0, val sources: String = "", val failedChunks: Int = missingChunks) {
        /** OK, PARTIAL or FAILED (no chunk answered at all), for the plan's notes. */
        val search: ChargerSearch get() = ChargerSearch.of(totalChunks, missingChunks, outOfTime, truncated, failedChunks)
    }

    private const val TAG = "CorridorFetch"
    const val OCM_URL = "https://api.openchargemap.io/v3/poi"
    /** Open Charge Map's corridor search for one chunk: DC (level 3) sites within [km] of the line, at most 500. */
    fun ocmPath(line: List<LatLon>, km: Double = CorridorChargers.CORRIDOR_KM): String =
        "?output=json&compact=false&verbose=false&maxresults=500&levelid=3&distanceunit=KM&distance=" +
            String.format(Locale.US, "%.0f", km) + "&polyline=" + URLEncoder.encode(Polyline.encode(line, 5), "UTF-8")

    /** A cached chunk: a gateway reply or an Overpass reply (both are kept under the chunk's key). */
    internal fun parseChunk(body: String): GatewayParse.ChargerReply? = GatewayParse.chargersOrNull(body)
        ?: ChargerParse.overpassOrNull(body)?.let { GatewayParse.ChargerReply(it, truncated = false, partial = false) }

    private class Chunk(val chargers: List<Charger>?, val outOfTime: Boolean, val truncated: Boolean, val partial: Boolean, val log: String)

    suspend fun fetch(c: Context, p: RouteProfile, cache: RouteCache, prefs: RoutePrefs, dl: Deadline = Deadline.NONE,
                      onProgress: (Int, Int) -> Unit = { _, _ -> }): Result {
        val chunks = CorridorChargers.chunks(p)
        val ocmKey = runCatching { org.oceanlive.nova.charge.Chargers.ocmKey(c) }.getOrNull()
        val done = java.util.concurrent.atomic.AtomicInteger()
        val got = kotlinx.coroutines.coroutineScope {
            chunks.map { line ->
                async {
                    chunk(c, line, cache, prefs, dl, ocmKey).also { onProgress(done.incrementAndGet(), chunks.size) }
                }
            }.map { it.await() }
        }
        val all = ArrayList<Charger>()
        var failed = 0; var partial = 0
        for (g in got) { if (g.chargers == null) failed++ else { all.addAll(g.chargers); if (g.partial) partial++ } }
        val sources = got.withIndex().joinToString(" | ") { (k, g) -> "chunk ${k + 1}: ${g.log}" }
        // (positions never go to the log: only what each source answered)
        android.util.Log.i(TAG, "${chunks.size} chunks, ${all.size} chargers, $failed failed, $partial partial: $sources")
        return Result(all.distinctBy { it.id }, failed + partial, got.any { it.outOfTime && it.chargers == null },
            got.any { it.truncated }, chunks.size, sources, failed)
    }

    /** One chunk from every source that can answer, merged. */
    private suspend fun chunk(c: Context, line: List<LatLon>, cache: RouteCache, prefs: RoutePrefs, dl: Deadline, ocmKey: String?): Chunk =
        kotlinx.coroutines.coroutineScope {
            val key = CorridorChargers.chunkKey(line)
            val log = java.util.Collections.synchronizedList(ArrayList<String>())
            val ocm = async { if (ocmKey == null) { log.add("ocm off"); null } else ocmChunk(c, line, cache, key, ocmKey, dl, log) }
            // (a cached gateway reply still says it was cut off, so the plan's note stays)
            val cached = cache.get(RouteCache.Kind.CHARGERS, key)?.let(::parseChunk)?.also { log.add("osm cached") }
            var osm = cached?.chargers
            var truncated = cached?.truncated == true; var partial = false; var outOfTime = false
            var gwTried = false; var gwAnswered = false
            if (osm == null && MapGateway.usable(c, GatewayParse.Kind.CHARGERS) && !dl.tooLate(4_000, keep = 1_500)) {
                gwTried = true
                val (r, err) = gatewayChunk(c, line, cache, key, dl)
                if (r != null) {
                    osm = r.chargers; truncated = r.truncated; partial = r.partial; gwAnswered = true
                    log.add("gateway ${r.chargers.size}" + (if (r.partial) " partial" else ""))
                } else {
                    log.add("gateway failed " + (err?.let(GatewayParse::logLine) ?: "unreadable"))
                    // a gateway that answered 5xx ran Overpass itself and found it down: the mirrors are down for it too
                    // (a 401/403/429 never reached Overpass: the mirrors are still worth a try)
                    if (err is GatewayParse.Failure && err.status in 500..599) gwAnswered = true
                }
            }
            if (osm == null && !gwAnswered) {
                // not signed in, paused or unreachable: the public Overpass mirrors directly
                var body: String? = null
                val q = "data=" + URLEncoder.encode(CorridorChargers.overpassQuery(line, (CorridorChargers.SEARCH_KM * 1000).toInt()), "UTF-8")
                for (url in prefs.overpassUrls) {
                    // Leave ~1.5 s for the stop planner; a chunk that can't get 4 s isn't worth starting.
                    if (dl.tooLate(4_000, keep = 1_500)) { outOfTime = true; log.add("overpass out of time"); break }
                    val got = try {
                        PoliteHttp.fetch(c, url, q, "application/x-www-form-urlencoded", timeoutMs = dl.ms(75_000, keep = 1_500), maxBytes = 6 shl 20)
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { log.add("overpass ${hostOf(url)} " + GatewayParse.logLine(e)); null }
                    if (got != null && ChargerParse.overpassOrNull(got) != null) {
                        body = got; cache.put(RouteCache.Kind.CHARGERS, key, got); log.add("overpass ${hostOf(url)} ok"); break
                    } else if (got != null) log.add("overpass ${hostOf(url)} bad reply")
                }
                osm = body?.let(::parseChunk)?.chargers
            } else if (osm == null && !gwTried && dl.tooLate(4_000, keep = 1_500)) { outOfTime = true; log.add("out of time") }
            val stale = if (osm == null) cache.get(RouteCache.Kind.CHARGERS, key, allowStale = true)?.let(::parseChunk) else null
            if (stale != null) { osm = stale.chargers; truncated = stale.truncated; log.add("osm stale cache") }
            val fromOcm = ocm.await()
            val merged = when {
                osm != null && fromOcm != null -> ChargerParse.merge(osm, fromOcm)
                else -> osm ?: fromOcm
            }
            Chunk(merged, outOfTime, truncated, partial && fromOcm == null, log.joinToString(", "))
        }

    private fun hostOf(url: String) = runCatching { java.net.URL(url).host }.getOrDefault("?")

    /** Open Charge Map's DC sites along one chunk (the owner's key, in a header), cached a week; null when it failed. */
    private suspend fun ocmChunk(c: Context, line: List<LatLon>, cache: RouteCache, key: String, apiKey: String, dl: Deadline,
                                 log: MutableList<String>): List<Charger>? {
        val ck = "ocm|$key"
        cache.get(RouteCache.Kind.CHARGERS, ck)?.let { b -> runCatching { ChargerParse.openChargeMap(b) }.getOrNull()?.let { log.add("ocm cached"); return it } }
        if (dl.tooLate(4_000, keep = 1_500)) { log.add("ocm out of time"); return staleOcm(cache, ck, log) }
        return try {
            val body = PoliteHttp.fetch(c, OCM_URL + ocmPath(line, CorridorChargers.SEARCH_KM), timeoutMs = dl.ms(25_000, keep = 1_500), maxBytes = 6 shl 20,
                headers = mapOf("X-API-Key" to apiKey))
            val list = ChargerParse.openChargeMap(body)
            cache.put(RouteCache.Kind.CHARGERS, ck, body)
            log.add("ocm ${list.size}")
            list
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            log.add("ocm failed " + GatewayParse.logLine(e))
            staleOcm(cache, ck, log)
        }
    }

    private fun staleOcm(cache: RouteCache, ck: String, log: MutableList<String>): List<Charger>? =
        cache.get(RouteCache.Kind.CHARGERS, ck, allowStale = true)?.let { b -> runCatching { ChargerParse.openChargeMap(b) }.getOrNull() }
            ?.also { log.add("ocm stale cache") }

    /**
     * One chunk through the gateway: 28 s at most (just above its own 25 s limit), split in half once if it is too
     * long for one search (413). A complete, unsplit reply is cached under the chunk's key. Null when it failed.
     */
    private suspend fun gatewayChunk(c: Context, line: List<LatLon>, cache: RouteCache, key: String, dl: Deadline): Pair<GatewayParse.ChargerReply?, Throwable?> {
        suspend fun ask(part: List<LatLon>): String =
            MapGateway.call(c, GatewayParse.Kind.CHARGERS, "/api/maps/chargers-along", GatewayParse.chargersRequest(part, CorridorChargers.SEARCH_KM),
                timeoutMs = minOf(28_000L, dl.left() - 1_500))
        return try {
            val body = ask(line)
            val r = GatewayParse.chargersOrNull(body) ?: return null to null
            if (!r.partial) cache.put(RouteCache.Kind.CHARGERS, key, body)
            r to null
        } catch (e: CancellationException) { throw e } catch (e: GatewayParse.Failure) {
            if (GatewayParse.classify(e.status, e.code) != GatewayParse.Verdict.SPLIT || line.size < 4) return null to e
            val mid = line.size / 2
            val halves = listOf(line.subList(0, mid + 1), line.subList(mid, line.size)).map { part ->
                try { GatewayParse.chargersOrNull(ask(part)) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            }
            if (halves.all { it == null }) return null to e
            GatewayParse.ChargerReply(halves.flatMap { it?.chargers.orEmpty() }.distinctBy { it.id },
                halves.any { it?.truncated == true }, halves.any { it == null || it.partial }) to null
        } catch (e: Exception) { null to e }
    }
}
