package org.oceanlive.nova.network

import android.content.Context
import android.location.Location
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.oceanlive.nova.BoxApi
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.car.ChargeSession
import org.oceanlive.nova.car.TripLog
import org.oceanlive.nova.charge.Charger
import org.oceanlive.nova.charge.Chargers
import org.oceanlive.nova.charge.Geo
import org.oceanlive.nova.charge.LatLon
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom

/** How a charger worked for other Oceans (hardware/src/network.ts, Result). */
data class ChargerResult(val cars: Int, val visits: Int, val worked: Int, val kw: Int?, val daysAgo: Int, val lastWorked: Boolean)

/**
 * The network's rules, without Android (OceanNetworkTest): which charge is shared, as what, and the words for a result.
 */
object NetworkRules {
    /** A public charger this near to where the car charged is the one it charged at. */
    const val AT_CHARGER_KM = 0.12
    /** Two chargers whose distances differ by less than this can't be told apart: then nothing is shared. */
    const val CLEARLY_NEARER_KM = 0.03

    /** The server's name of a charger ("node/123", "ocm/456"), or null for one it doesn't know. */
    fun serverId(id: String): String? = when {
        id.startsWith("osm:") -> id.removePrefix("osm:").takeIf { Regex("""(?:node|way|relation)/\d{1,15}""").matches(it) }
        id.startsWith("ocm:") -> id.removePrefix("ocm:").takeIf { Regex("""\d{1,12}""").matches(it) }?.let { "ocm/$it" }
        else -> null
    }

    /** This car's name at one charger: another one at every charger, so nobody can join them. */
    fun who(secret: String, charger: String): String =
        MessageDigest.getInstance("SHA-256").digest("$secret|$charger".toByteArray()).take(16).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /**
     * The public fast charger the car stands at, or null: none near, or two that could both be it. Only fast chargers: a
     * charge at home, at work or at a friend's is never shared, also with a public post in the same street.
     */
    fun chargerAt(at: LatLon, chargers: List<Charger>): Charger? {
        val near = chargers.filter { it.dcFast && it.access != "private" && serverId(it.id) != null }
            .map { it to Geo.distanceKm(at, it.pos) }.filter { it.second <= AT_CHARGER_KM }.sortedBy { it.second }
        val first = near.firstOrNull() ?: return null
        val second = near.getOrNull(1)
        return if (second != null && second.second - first.second < CLEARLY_NEARER_KM) null else first.first
    }

    /** Whether [c] says something about a fast charger: a real, seen DC charge, not one guessed from a jump of the battery. */
    fun tellable(c: ChargeSession): Boolean = c.dc && !c.unseen && c.addedKwh >= 1.0

    fun report(charger: String, secret: String, c: ChargeSession?): JSONObject {
        val o = JSONObject().put("charger", charger).put("who", who(secret, charger)).put("worked", c != null)
        if (c != null) o.put("peakKw", Math.round(c.peakKw)).put("kwh", Math.round(c.addedKwh)).put("minutes", c.durationMs / 60_000)
        return o
    }

    fun results(body: String): Map<String, ChargerResult> {
        val o = JSONObject(body).optJSONObject("chargers") ?: return emptyMap()
        val out = HashMap<String, ChargerResult>()
        for (k in o.keys()) {
            val r = o.optJSONObject(k) ?: continue
            out[k] = ChargerResult(r.optInt("cars"), r.optInt("visits"), r.optInt("worked"),
                if (r.isNull("kw")) null else r.optInt("kw"), r.optInt("daysAgo"), r.optBoolean("lastWorked"))
        }
        return out
    }

    private fun ago(days: Int) = when { days <= 0 -> "today"; days == 1 -> "yesterday"; days < 60 -> "$days days ago"; else -> "${days / 30} months ago" }

    /** One line for the charger's card. */
    fun words(r: ChargerResult): String {
        val cars = if (r.cars == 1) "1 Ocean" else "${r.cars} Oceans"
        val speed = r.kw?.takeIf { it > 0 }?.let { ", about $it kW at best" } ?: ""
        return when {
            r.worked == 0 -> "Didn't work for $cars, last tried ${ago(r.daysAgo)}"
            r.worked == r.visits -> "Worked for $cars$speed, last ${ago(r.daysAgo)}"
            else -> "Worked ${r.worked} of ${r.visits} times for $cars$speed. ${if (r.lastWorked) "Worked" else "Didn't work"} ${ago(r.daysAgo)}"
        }
    }

    /** Worth a warning colour: it failed the last time, or half the time and more. */
    fun doubtful(r: ChargerResult): Boolean = !r.lastWorked || r.worked * 2 <= r.visits
}

/**
 * The Ocean network in the car: shares how a public fast charger worked, and shows how it worked for other Oceans. Off
 * until the driver switches it on; then a finished fast charge at a public charger sends the charger, that it worked, the
 * highest speed, the energy and the minutes. Never the car, the driver, the battery %, the time or any other place.
 * Only in the test builds for now ([OwnerPreview.enabled]).
 */
object OceanNetwork {
    private const val PREFS = "ocean_network"
    private const val ON = "on"
    private const val SECRET = "secret"
    /** The chargers this car has rows for, so they can be taken back. */
    private const val SENT = "sent"
    /** Results not sent yet (no signal): a JSON array of reports. */
    private const val WAITING = "waiting"
    private const val MAX_WAITING = 20
    private const val MAX_IDS = 200

    val available: Boolean get() = OwnerPreview.enabled

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _on = MutableStateFlow(false)
    val on: StateFlow<Boolean> = _on.asStateFlow()
    private val _results = MutableStateFlow<Map<String, ChargerResult>>(emptyMap())
    /** By the server's charger name ([NetworkRules.serverId]). */
    val results: StateFlow<Map<String, ChargerResult>> = _results.asStateFlow()
    @Volatile private var started = false

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun result(c: Charger): ChargerResult? = NetworkRules.serverId(c.id)?.let { _results.value[it] }

    /** NovaService, after TripLog.start; once per process. */
    fun start(context: Context) {
        if (!available || started) return
        started = true
        val app = context.applicationContext
        _on.value = prefs(app).getBoolean(ON, false)
        scope.launch { watchCharges(app) }
        scope.launch { Chargers.state.collect { s -> if (_on.value && s.items.isNotEmpty()) load(s.items.map { it.charger }) } }
        scope.launch { while (true) { if (_on.value) sendWaiting(app); delay(10 * 60_000L) } }
    }

    fun setOn(context: Context, want: Boolean) {
        if (!available) return
        prefs(context).edit().putBoolean(ON, want).apply()
        _on.value = want
        if (!want) { _results.value = emptyMap(); prefs(context).edit().remove(WAITING).apply() }
        else scope.launch { load(Chargers.state.value.items.map { it.charger }) }
    }

    /** The place is noted when the charge begins: by the time it counts as finished the car may have left. */
    private suspend fun watchCharges(app: Context) {
        while (!TripLog.loaded) delay(1_000)
        var place: LatLon? = null
        // (only one that ended here: a restored history may have newer ones, from elsewhere)
        var seen = TripLog.finished?.end ?: 0L
        while (true) {
            if (_on.value && !org.oceanlive.nova.Demo.on.value) {
                val live = TripLog.live.value
                if (live != null && !live.trip && place == null) { place = here(app); if (place != null) Chargers.refresh(app) }   // the chargers round here, from the saved list when there is one
                val last = TripLog.finished
                if (last != null && last.end > seen) {
                    seen = last.end
                    val at = place; place = null
                    if (at != null && NetworkRules.tellable(last))
                        NetworkRules.chargerAt(at, Chargers.state.value.items.map { it.charger })?.let { share(app, it, last) }
                } else if (live?.trip == true) place = null
            } else { place = null; seen = TripLog.finished?.end ?: seen }
            delay(5_000)
        }
    }

    private fun here(app: Context): LatLon? {
        val l: Location = org.oceanlive.nova.nav.GpsStatus.freshest(org.oceanlive.nova.nav.LiveMap.location.value, org.oceanlive.nova.nav.GpsStatus.lastKnown(app)) ?: return null
        val age = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000L
        return if (age in 0..10 * 60_000L && (!l.hasAccuracy() || l.accuracy <= 50f)) LatLon(l.latitude, l.longitude) else null
    }

    /** The driver says it doesn't charge (the button on the charger's card): [session] null. */
    fun share(context: Context, c: Charger, session: ChargeSession?) {
        val id = NetworkRules.serverId(c.id) ?: return
        if (!_on.value) return
        val app = context.applicationContext
        scope.launch {
            synchronized(this@OceanNetwork) {
                val p = prefs(app)
                val secret = p.getString(SECRET, null) ?: ByteArray(24).also { SecureRandom().nextBytes(it) }
                    .joinToString("") { "%02x".format(it.toInt() and 0xff) }.also { p.edit().putString(SECRET, it).apply() }
                val waiting = JSONArray(p.getString(WAITING, "[]"))
                while (waiting.length() >= MAX_WAITING) waiting.remove(0)
                waiting.put(NetworkRules.report(id, secret, session))
                p.edit().putString(WAITING, waiting.toString()).putStringSet(SENT, p.getStringSet(SENT, emptySet()).orEmpty() + id).commit()
            }
            sendWaiting(app)
        }
    }

    private fun sendWaiting(app: Context) = synchronized(this) {
        val p = prefs(app)
        val waiting = JSONArray(p.getString(WAITING, "[]"))
        var sent = false
        while (waiting.length() > 0) {
            val code = runCatching { post("/api/net/charge", waiting.getJSONObject(0)).first }.getOrDefault(0)
            // refused for good (400) goes too; no signal, a full hour or a server that is off keeps it for later
            if (code != 201 && code != 400) break
            waiting.remove(0); sent = true
            p.edit().putString(WAITING, waiting.toString()).commit()
        }
        sent
    }

    private fun load(chargers: List<Charger>) {
        val ids = chargers.filter { it.dcFast }.mapNotNull { NetworkRules.serverId(it.id) }.distinct().take(MAX_IDS)
        if (ids.isEmpty()) return
        val (code, body) = runCatching { post("/api/net/chargers", JSONObject().put("chargers", JSONArray(ids))) }.getOrNull() ?: return
        if (code == 200 && _on.value) runCatching { NetworkRules.results(body) }.getOrNull()?.let { _results.value = it }
    }

    /** Takes back everything this car shared, and starts over under new names. Null when done, else why not. Blocking. */
    fun forget(context: Context): String? = synchronized(this) {
        val p = prefs(context)
        val secret = p.getString(SECRET, null) ?: return null
        for (part in p.getStringSet(SENT, emptySet()).orEmpty().chunked(MAX_IDS)) {
            val items = JSONArray(part.map { JSONObject().put("charger", it).put("who", NetworkRules.who(secret, it)) })
            val code = runCatching { post("/api/net/forget", JSONObject().put("items", items)).first }.getOrDefault(0)
            if (code != 200) return "Couldn't reach the server. Nothing was deleted: try again with a signal."
        }
        p.edit().remove(SECRET).remove(SENT).remove(WAITING).commit()
        null
    }

    private fun post(path: String, body: JSONObject): Pair<Int, String> {
        val c = URL(BoxApi.BASE + path).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000; c.readTimeout = 15_000
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            return code to ((if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty())
        } finally { c.disconnect() }
    }
}
