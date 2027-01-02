package org.oceanlive.nova.charge

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import org.oceanlive.nova.BuildConfigInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.coroutines.resume

/** What the charger map shows. */
data class ChargersState(
    val status: Status = Status.IDLE,
    /** Where the car was when the list was made. */
    val here: LatLon? = null,
    /** Nearest first. */
    val items: List<NearCharger> = emptyList(),
    /** The list is from the disk (the network failed). */
    val offline: Boolean = false,
    /** When the shown data was fetched (ms), null if never. */
    val savedAt: Long? = null,
    val radiusKm: Double = 0.0,
    /** When Open Charge Map's live status in [items] was fetched (ms); null without one. */
    val liveAt: Long? = null,
    /** Open Charge Map's sites were merged in (without their status when the reply was too old: then not [live]). */
    val ocm: Boolean = false,
    /** The middle of the circle [items] cover, out to [radiusKm]; null reads as [here]. */
    val center: LatLon? = null,
) {
    enum class Status { IDLE, LOCATING, LOADING, READY, NO_LOCATION, ERROR }

    /** Open Charge Map's live status was merged in. */
    val live: Boolean get() = liveAt != null

    /** The live status was good when the list was made, but is too old now to say what works. */
    fun statusOld(now: Long): Boolean = liveAt != null && !ChargerCache.fresh(liveAt, now, Chargers.OCM_TTL_MS)

    /** The area has more chargers than one reply holds: beyond [radiusKm] some are missing (0: maybe near ones too). */
    val partial: Boolean get() = savedAt != null && radiusKm < Chargers.FIRST_KM

    /** How far around [at] no charger was left out, km (0: even near ones may be missing). */
    fun completeKm(at: LatLon): Double = (center ?: here)?.let { (radiusKm - Geo.distanceKm(it, at)).coerceAtLeast(0.0) } ?: 0.0

    /**
     * The list isn't good (any more) for a car at [at]: over a day old, or the car has left the part of the circle it
     * covers well. A saved list shown offline counts from where the last try was: trying again on the spot won't help.
     */
    fun outdated(at: LatLon, now: Long): Boolean {
        val tried = offline && status == Status.READY
        val from = (if (tried) here else center ?: here) ?: return false
        if (Geo.distanceKm(from, at) > Chargers.coverKm(radiusKm)) return true
        return !tried && savedAt != null && !ChargerCache.fresh(savedAt, now, Chargers.TTL_MS)
    }
}

/**
 * Public chargers around the car: OpenStreetMap through Overpass (no key), plus Open Charge Map's live status when the
 * driver has set an OCM key. Everything runs on Dispatchers.IO; the UI only collects [state]. Results are cached per
 * area for [TTL_MS], so opening the screen again doesn't ask the servers again. Nova only reads here; nothing is sent
 * to the car.
 */
object Chargers {
    const val TTL_MS = ChargerCache.DAY
    /** How long Open Charge Map's status says what works now. */
    const val OCM_TTL_MS = 30 * 60 * 1000L
    /** The first circle asked for; a wider one follows while there are few chargers. */
    const val FIRST_KM = 25.0
    private val RADII_KM = listOf(FIRST_KM, 50.0, 80.0)
    /** The circles to ask for next when a reply was cut off at [MAX_RESULTS] (dense cities). */
    val NARROW_KM = listOf(10.0, 5.0)
    private const val ENOUGH = 8
    /**
     * The most chargers one Overpass reply holds. Overpass cuts it off by element id, not by distance, so a reply this
     * long may lack the nearest ones.
     */
    const val MAX_RESULTS = 1000
    private val OVERPASS = listOf("https://overpass-api.de/api/interpreter", "https://overpass.kumi.systems/api/interpreter")
    /** [MAX_RESULTS] chargers are well below this, also with 30 tags each; a bigger reply is something else. */
    private const val MAX_BYTES = 3 shl 20
    /** At most one forced refresh (Refresh button) a minute: each can be several Overpass queries. */
    private const val FORCE_MIN_MS = 60_000L
    /** After a failed attempt (offline, server down), no new one for this long. */
    private const val RETRY_MS = 2 * 60_000L
    /** After 429 / 504 (the server asks clients to back off), at least this long, or its Retry-After. */
    private const val BACKOFF_MS = 5 * 60_000L
    /** A saved reply is used for another square while the car is this far inside its circle. */
    private const val COVER_MARGIN_KM = 15.0
    /** All Overpass questions of one refresh together stop after this; whatever came back by then is used. */
    private const val OVERPASS_BUDGET_MS = 60_000L
    /** Open Charge Map gets at most this long, and is asked for sites this far around. */
    private const val OCM_BUDGET_MS = 30_000L
    private const val OCM_RADIUS_KM = 25.0
    /** Locate, after the live map and last-known fixes, waits this long for one GPS fix. */
    private const val FIX_WAIT_MS = 30_000L
    /** A last-known fix older than this isn't "here" (a parked car with no sky still uses one up to this age). */
    private const val MAX_FALLBACK_AGE_MS = 24 * 60 * 60 * 1000L

    private val _state = MutableStateFlow(ChargersState())
    val state: StateFlow<ChargersState> = _state.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    // network pacing, on SystemClock.elapsedRealtime (never jumps)
    @Volatile private var lastForcedAt = Long.MIN_VALUE / 2
    @Volatile private var retryAt = 0L
    @Volatile private var backoffAt = 0L
    /**
     * The last parsed list, so opening the tab again doesn't re-read and re-parse a large reply. [at]: the middle of its
     * circle, known only for a reply fetched in this run (the file keeps just its ~11 km square).
     */
    private class Memo(val key: String, val savedAt: Long, val list: List<Charger>, val at: LatLon? = null, val radiusKm: Double = 0.0)
    @Volatile private var memo: Memo? = null
    @Volatile private var ua = "OceanliveNova"
    /** The OCM key changed while a refresh was running: ask OCM again once it ends. */
    @Volatile private var liveAgain = false

    /** How far from the middle of a circle of [radiusKm] the car may be while its list is still good. Pure. */
    fun coverKm(radiusKm: Double): Double = maxOf(radiusKm - COVER_MARGIN_KM, radiusKm / 3, NARROW_KM.last() / 3)

    /** The Open Charge Map key (Nova's own preference), or null. Read off the main thread. */
    fun ocmKey(context: Context): String? =
        prefs(context).getString("ocm_key", null)?.trim()?.ifBlank { null }

    fun setOcmKey(context: Context, key: String?) {
        prefs(context).edit().putString("ocm_key", key?.trim()?.ifBlank { null }).apply()
    }

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("chargers", Context.MODE_PRIVATE)

    /**
     * Finds the car and loads the chargers around it. Uses the day-old cache unless [force] (at most once a minute;
     * more often it is a normal refresh). Does nothing while a refresh is already running. [state] says LOCATING at
     * once, so a caller that waits for the result never reads the end of an earlier try.
     */
    @Synchronized
    fun refresh(context: Context, force: Boolean = false) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        val mono = SystemClock.elapsedRealtime()
        val f = force && mono - lastForcedAt >= FORCE_MIN_MS
        if (f) lastForcedAt = mono
        _state.value = _state.value.copy(status = ChargersState.Status.LOCATING)
        job = scope.launch { runCatching { load(app, f, ocmForce = f) }.onFailure { _state.value = _state.value.copy(status = ChargersState.Status.ERROR) } }
    }

    /** The Open Charge Map key changed: asks OCM again (or drops its status); OpenStreetMap's cached list stays. */
    @Synchronized
    fun refreshLiveStatus(context: Context) {
        val app = context.applicationContext
        val running = job
        if (running?.isActive == true) {
            // don't drop it: run once the current refresh ends (which may have used the old key)
            liveAgain = true
            running.invokeOnCompletion { if (liveAgain) scope.launch { refreshLiveStatus(app) } }
            return
        }
        liveAgain = false
        _state.value = _state.value.copy(status = ChargersState.Status.LOCATING)
        job = scope.launch { runCatching { load(app, force = false, ocmForce = true) }.onFailure { _state.value = _state.value.copy(status = ChargersState.Status.ERROR) } }
    }

    private suspend fun load(app: Context, force: Boolean, ocmForce: Boolean) {
        ua = "OceanliveNova/" + BuildConfigInfo.version(app) + " (Android; +https://hardware.oceanlive.org)"
        _state.value = _state.value.copy(status = ChargersState.Status.LOCATING)
        val cache = ChargerCache(File(app.cacheDir, "chargers"))
        val here = locate(app)
        if (here == null) {
            _state.value = _state.value.copy(status = ChargersState.Status.NO_LOCATION)
            return
        }
        _state.value = _state.value.copy(status = ChargersState.Status.LOADING, here = here)
        val now = System.currentTimeMillis()
        cache.prune(now)

        val key = ChargerCache.key("osm", here)
        var chargers: List<Charger>? = null
        var savedAt: Long? = null
        var radius = 0.0
        var center: LatLon? = null
        var offline = false
        // a city's smaller circle fetched in this run, while the car is still well inside it (0 km: it never came, ask again)
        val near = memo?.takeIf { m ->
            !force && m.at != null && m.radiusKm > 0 && m.radiusKm < FIRST_KM && ChargerCache.fresh(m.savedAt, now, TTL_MS) &&
                Geo.distanceKm(m.at, here) <= coverKm(m.radiusKm)
        }
        if (near != null) {
            chargers = near.list; savedAt = near.savedAt; radius = near.radiusKm; center = near.at
        } else if (!force) {
            // this square's reply, else a fresh one for a nearby square whose circle still covers the car well (the file
            // doesn't say where in its square a small circle was, so that one is only for when the network fails)
            val hit = cache.header(key)?.takeIf { ChargerCache.fresh(it.savedAt, now, TTL_MS) && it.radiusKm >= FIRST_KM }?.let { key to it }
                ?: cache.nearest(here, RADII_KM.last(), "osm", body = false) { e, d ->
                    ChargerCache.fresh(e.savedAt, now, TTL_MS) && d <= e.radiusKm - COVER_MARGIN_KM
                }
            if (hit != null) {
                chargers = parsed(cache, hit.first, hit.second.savedAt)
                if (chargers != null) { savedAt = hit.second.savedAt; radius = hit.second.radiusKm; center = LatLon(hit.second.lat, hit.second.lon) }
            }
        }
        if (chargers == null) {
            val fetched = fetchOverpass(here, force)
            if (fetched != null) {
                cache.save(key, now, here, fetched.radiusKm, fetched.body)   // a full disk only loses the cache
                memo = Memo(key, now, fetched.list, ChargerCache.coarse(here), fetched.radiusKm)
                chargers = fetched.list; savedAt = now; radius = fetched.radiusKm; center = ChargerCache.coarse(here)
            } else {
                // offline: the newest saved reply for this area, or the nearest saved area
                val old = cache.header(key)?.let { key to it } ?: cache.nearest(here, 60.0, "osm", body = false)
                if (old != null) {
                    chargers = parsed(cache, old.first, old.second.savedAt)
                    if (chargers != null) { savedAt = old.second.savedAt; radius = old.second.radiusKm; center = LatLon(old.second.lat, old.second.lon) }
                }
                offline = true
            }
        }

        val ocm = ocmKey(app)?.let { k -> fetchOcm(cache, k, here, now, ocmForce) }
        if (ocm != null) {
            if (chargers == null) { radius = OCM_RADIUS_KM; center = ChargerCache.coarse(here) }
            chargers = ChargerParse.merge(chargers.orEmpty(), ocm.list)
        }

        if (chargers == null) {
            _state.value = _state.value.copy(status = ChargersState.Status.ERROR, offline = true)
            return
        }
        _state.value = ChargersState(
            status = ChargersState.Status.READY, here = here,
            items = Geo.sortByDistance(chargers, here),
            offline = offline, savedAt = savedAt, radiusKm = radius, liveAt = ocm?.liveAt, ocm = ocm != null, center = center,
        )
    }

    /** The chargers of a saved Overpass reply, from memory when it's the one parsed last; null when it's no good. */
    private fun parsed(cache: ChargerCache, key: String, savedAt: Long): List<Charger>? {
        memo?.let { if (it.key == key && it.savedAt == savedAt) return it.list }
        val e = cache.load(key) ?: return null
        val list = ChargerParse.overpassOrNull(e.body) ?: return null
        memo = Memo(key, e.savedAt, list)
        return list
    }

    /** The Overpass query for chargers within [radiusM] of [at]. */
    fun overpassQuery(at: LatLon, radiusM: Int, timeoutS: Int = 25): String {
        val a = "around:$radiusM,${"%.5f".format(java.util.Locale.US, at.lat)},${"%.5f".format(java.util.Locale.US, at.lon)}"
        return "[out:json][timeout:$timeoutS];(node[amenity=charging_station]($a);way[amenity=charging_station]($a););out center tags $MAX_RESULTS;"
    }

    /** A good Overpass reply for the circle of [radiusKm]. */
    internal class Fetched(val body: String, val radiusKm: Double, val list: List<Charger>) {
        /** Overpass left chargers out ([MAX_RESULTS]). */
        val cut: Boolean get() = list.size >= MAX_RESULTS
    }

    /**
     * Pure: the circle to ask for after [got] (in the order asked), or null when that is enough. A reply that was cut
     * off is followed by a smaller circle; one with few chargers, or none that is a fast charger for the Ocean, by a
     * wider one.
     */
    internal fun nextRadius(got: List<Fetched>): Double? {
        val last = got.lastOrNull() ?: return FIRST_KM
        return when {
            last.cut -> if (last.radiusKm > FIRST_KM) null else NARROW_KM.firstOrNull { it < last.radiusKm }
            last.radiusKm < FIRST_KM -> null
            last.list.size >= ENOUGH && last.list.any { it.fits(fast = true) } -> null
            else -> RADII_KM.firstOrNull { it > last.radiusKm }
        }
    }

    /**
     * Pure: the replies as one list, null for none. Its radius is that of the widest circle that wasn't cut off; what a
     * cut-off reply had beyond it is kept. When all were: the smallest circle there is, or 0 while that one wasn't
     * answered (the near ones may be missing).
     */
    internal fun joined(got: List<Fetched>): Fetched? {
        if (got.none { it.cut }) return got.lastOrNull()    // each circle holds the ones before it
        val body = ChargerParse.joinOverpass(got.map { it.body })
        val radius = got.filter { !it.cut }.maxOfOrNull { it.radiusKm }
            ?: NARROW_KM.last().takeIf { s -> got.any { it.radiusKm <= s } } ?: 0.0
        return Fetched(body, radius, got.flatMap { it.list }.distinctBy { it.id })
    }

    /** A non-200 reply, with its Retry-After (seconds) when given. */
    private class HttpStatus(val code: Int, val retryAfterS: Long?) : java.io.IOException("HTTP $code")

    /**
     * Asks Overpass, circle after circle ([nextRadius]). Only a reply that parses and has no error
     * remark counts (else the other server is tried). The position sent is rounded to ~1 km. On 429 / 504 it stops
     * and waits (Retry-After, at least 5 min) without trying the other server; after other failures it waits 2 min
     * (a forced refresh skips that short wait). Null when nothing good came back.
     */
    private fun fetchOverpass(here: LatLon, force: Boolean): Fetched? {
        val mono = SystemClock.elapsedRealtime()
        if (mono < backoffAt || (!force && mono < retryAt)) return null
        val deadline = mono + OVERPASS_BUDGET_MS
        val at = ChargerCache.coarse(here)
        val all = ArrayList<Fetched>()
        while (true) {
            val r = nextRadius(all) ?: break
            val timeout = if (r <= 25.0) 25 else 60
            val q = "data=" + URLEncoder.encode(overpassQuery(at, (r * 1000).toInt(), timeout), "UTF-8")
            var got: Fetched? = null
            for (url in OVERPASS) {
                if (deadline - SystemClock.elapsedRealtime() < 5_000) break
                val res = runCatching { http(url, q, readTimeoutMs = (timeout + 15) * 1000, deadline = deadline) }
                val e = res.exceptionOrNull()
                if (e is HttpStatus && (e.code == 429 || e.code == 504)) {
                    backoffAt = SystemClock.elapsedRealtime() + maxOf(BACKOFF_MS, minOf(e.retryAfterS ?: 0L, 3600L) * 1000)
                    return joined(all)
                }
                if (e is java.net.SocketTimeoutException && all.isNotEmpty()) return joined(all)   // slow servers: keep what we have
                val body = res.getOrNull() ?: continue
                val list = ChargerParse.overpassOrNull(body) ?: continue
                got = Fetched(body, r, list)
                break
            }
            if (got == null) {
                if (all.isEmpty()) retryAt = SystemClock.elapsedRealtime() + RETRY_MS
                break
            }
            all += got
        }
        return joined(all)
    }

    /** Open Charge Map's sites; [liveAt]: when their status was fetched, null when that is too long ago to show it. */
    private class Ocm(val list: List<Charger>, val liveAt: Long?)

    /** Pure: sites from a reply that is too old to say what works now: where they are and their plugs, without a status. */
    internal fun withoutStatus(list: List<Charger>): List<Charger> = list.map { it.copy(status = null, operational = null) }

    private fun fetchOcm(cache: ChargerCache, key: String, here: LatLon, now: Long, force: Boolean): Ocm? {
        val ck = ChargerCache.key("ocm", here)
        val saved = cache.load(ck)
        saved?.takeIf { !force && ChargerCache.fresh(it.savedAt, now, OCM_TTL_MS) }
            ?.let { s -> runCatching { ChargerParse.openChargeMap(s.body) }.getOrNull()?.let { return Ocm(it, s.savedAt) } }
        val at = ChargerCache.coarse(here)
        val fresh = runCatching {
            val url = "https://api.openchargemap.io/v3/poi?output=json&compact=false&verbose=false&maxresults=100" +
                String.format(java.util.Locale.US, "&distanceunit=KM&distance=%.0f&latitude=%.2f&longitude=%.2f", OCM_RADIUS_KM, at.lat, at.lon)
            // the key in a header, not the URL (no proxy logs it; http() doesn't follow a redirect with it)
            val body = http(url, null, headers = mapOf("X-API-Key" to key), deadline = SystemClock.elapsedRealtime() + OCM_BUDGET_MS)
            ChargerParse.openChargeMap(body).also { cache.save(ck, now, here, OCM_RADIUS_KM, body) }
        }.getOrNull()
        if (fresh != null) return Ocm(fresh, now)
        val old = saved?.let { s -> runCatching { ChargerParse.openChargeMap(s.body) }.getOrNull() } ?: return null
        return if (ChargerCache.fresh(saved.savedAt, now, OCM_TTL_MS)) Ocm(old, saved.savedAt) else Ocm(withoutStatus(old), null)
    }

    /**
     * GET (or POST [form]) with timeouts, a size cap and a total [deadline] (SystemClock.elapsedRealtime ms; a reply
     * that trickles in doesn't reset it). Throws on failure or a non-200 reply ([HttpStatus]).
     */
    private fun http(url: String, form: String?, readTimeoutMs: Int = 35_000, headers: Map<String, String> = emptyMap(), deadline: Long): String {
        fun left(): Int {
            val ms = deadline - SystemClock.elapsedRealtime()
            if (ms <= 0) throw java.net.SocketTimeoutException("deadline")
            return ms.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = minOf(10_000, left())
            c.readTimeout = minOf(readTimeoutMs, left())
            c.setRequestProperty("User-Agent", ua)
            c.setRequestProperty("Accept", "application/json")
            for ((k, v) in headers) c.setRequestProperty(k, v)
            // Android would send our own headers (the Open Charge Map key) on to whatever host a redirect names
            if (headers.isNotEmpty()) c.instanceFollowRedirects = false
            if (form != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                c.outputStream.use { it.write(form.toByteArray()) }
            }
            val code = c.responseCode
            if (code != 200) throw HttpStatus(code, c.getHeaderField("Retry-After")?.trim()?.toLongOrNull())
            val bytes = c.inputStream.use { s ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 shl 10)
                while (true) {
                    val n = s.read(buf); if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) error("reply too large")
                    c.readTimeout = minOf(readTimeoutMs, left())
                }
                out.toByteArray()
            }
            return String(bytes, Charsets.UTF_8)
        } finally { c.disconnect() }
    }

    /**
     * The car's position: the live map's fix if it has one, else the newest last-known fix (under an hour old; under
     * 2 minutes while the car is moving, when an older one may be far behind), else one GPS fix (up to 30 s), else a
     * last-known fix under a day old while parked. Ages are on the monotonic clock (the ICC's wall clock may be set
     * late after boot). Null when there's none (permission missing, location off, no sky).
     */
    @SuppressLint("MissingPermission")
    private suspend fun locate(app: Context): LatLon? {
        val lm = app.getSystemService(LocationManager::class.java) ?: return null
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val known = (listOfNotNull(org.oceanlive.nova.nav.LiveMap.location.value) +
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
                .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() })
            .mapNotNull { l -> fixAgeMs(nowNs, l.elapsedRealtimeNanos)?.let { l to it } }
            .minByOrNull { it.second }
        val moving = (org.oceanlive.nova.Hub.state.value.vehicle?.speedKmh ?: 0.0) > 5.0
        val maxAge = if (moving) 2 * 60 * 1000L else 60 * 60 * 1000L
        if (known != null && known.second < maxAge) return LatLon(known.first.latitude, known.first.longitude)
        val fix = withTimeoutOrNull(FIX_WAIT_MS) { singleFix(lm) }
        val fallback = known?.takeIf { !moving && it.second < MAX_FALLBACK_AGE_MS }?.first
        return (fix ?: fallback)?.let { LatLon(it.latitude, it.longitude) }
    }

    /**
     * How old a fix is (ms), from [Location.getElapsedRealtimeNanos] against SystemClock.elapsedRealtimeNanos; null
     * when it can't be told (no timestamp, or one from before this boot, which reads as in the future).
     */
    internal fun fixAgeMs(nowElapsedNs: Long, fixElapsedNs: Long): Long? =
        if (fixElapsedNs <= 0L || fixElapsedNs > nowElapsedNs) null else (nowElapsedNs - fixElapsedNs) / 1_000_000L

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    internal suspend fun singleFix(lm: LocationManager): Location? = withContext(Dispatchers.Main) {
        // location off: nothing to wait for, and nothing left registered
        if (!runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) return@withContext null
        suspendCancellableCoroutine { cont ->
            val l = object : LocationListener {
                override fun onLocationChanged(loc: Location) { if (cont.isActive) cont.resume(loc) }
                @Deprecated("") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
                override fun onProviderEnabled(p: String) {}
                override fun onProviderDisabled(p: String) {   // GPS off: don't wait 40 s
                    runCatching { lm.removeUpdates(this) }
                    if (cont.isActive) cont.resume(null)
                }
            }
            val ok = runCatching { lm.requestSingleUpdate(LocationManager.GPS_PROVIDER, l, Looper.getMainLooper()) }.isSuccess
            if (!ok && cont.isActive) cont.resume(null)
            cont.invokeOnCancellation { runCatching { lm.removeUpdates(l) } }
        }
    }
}
