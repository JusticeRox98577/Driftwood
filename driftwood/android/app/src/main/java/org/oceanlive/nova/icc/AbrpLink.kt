package org.oceanlive.nova.icc

import android.content.Context
import android.location.Location
import org.json.JSONObject
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.CarKeys
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

/**
 * Live car data to A Better Routeplanner (Iternio's telemetry API): battery %, speed, power, odometer and charging, so
 * ABRP plans with the car's real state of charge and consumption; the car's position only with "Send the position too"
 * on. Needs two codes in Settings: the owner's ABRP token (ABRP, car settings, Live data, Generic) and an Iternio
 * API key for Nova. Every 10 s while driving, every 60 s otherwise. The codes and the data go in the request's header
 * and body, never in its address (addresses end up in the logs of every server on the way).
 */
object AbrpLink {
    private const val API = "https://api.iternio.com/1/tlm/send"
    @Volatile private var running = false
    /** Each start and save-off moves this on: a sender from before (asleep or waiting on the network) then stops. */
    private val generation = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var worker: Thread? = null
    @Volatile var status = "Off"; private set

    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)
    fun enabled(c: Context) = prefs(c).getBoolean("abrpOn", false)
    private fun secrets(c: Context) = org.oceanlive.nova.SecretPrefs.of(c)
    fun token(c: Context) = secrets(c).getString("abrpToken", "").orEmpty()
    fun apiKey(c: Context) = secrets(c).getString("abrpKey", "").orEmpty()

    private const val POSITION = "abrpPosition"
    /**
     * "Send the position too". The first time it is asked it is settled for good: on for an owner whose link already
     * runs with a token, as their position went along before this switch existed; off for everybody else.
     */
    fun position(c: Context): Boolean = position(prefs(c), token(c))
    internal fun position(p: android.content.SharedPreferences, token: String): Boolean {
        if (!p.contains(POSITION)) p.edit().putBoolean(POSITION, p.getBoolean("abrpOn", false) && token.isNotBlank()).apply()
        return p.getBoolean(POSITION, false)
    }
    fun setPosition(c: Context, on: Boolean) { prefs(c).edit().putBoolean(POSITION, on).apply() }

    fun save(c: Context, on: Boolean, token: String, key: String) {
        position(c)                                          // settled from before this change: a new link starts without it
        secrets(c).edit().putString("abrpToken", token.trim()).putString("abrpKey", key.trim()).apply()
        prefs(c).edit().putBoolean("abrpOn", on).apply()
        if (on) start(c) else { running = false; generation.incrementAndGet(); worker?.interrupt(); worker = null; status = "Off" }
    }

    /**
     * Pure: the telemetry record ABRP takes, or null without a battery %. ABRP's power is positive when the car uses
     * power and negative when charging; Nova's is positive into the pack, so the sign flips.
     */
    fun record(sig: Map<String, Double>, speedKmh: Double?, loc: Location?, nowMs: Long): JSONObject? {
        val soc = sig[CarKeys.SOC] ?: return null
        val power = sig[CarKeys.POWER_KW]
        val charging = sig[CarKeys.CHARGING] == 1.0 || sig[CarKeys.DRIVE_STATE] == 2.0 ||
            (power != null && power > 0.5 && (speedKmh ?: 0.0) < 1.0)
        return JSONObject().apply {
            put("utc", nowMs / 1000)
            put("soc", soc)
            speedKmh?.let { put("speed", it) }
            power?.let { put("power", -it) }
            put("is_charging", if (charging) 1 else 0)
            put("is_parked", if ((speedKmh ?: 0.0) < 1.0 && sig[CarKeys.DRIVE_STATE] != 1.0) 1 else 0)
            sig[CarKeys.ODOMETER_KM]?.let { put("odometer", it) }
            // Only the car's own range: HeadUnit publishes it as not estimated only while fresh; checked once more here.
            sig[CarKeys.RANGE_KM]?.takeIf { sig[CarKeys.RANGE_ESTIMATED] != 1.0 }
                ?.let { org.oceanlive.nova.car.RangeCheck.validKm(it, soc, sig[HeadUnit.ENERGY_KWH]) }?.let { put("est_battery_range", it) }
            sig[CarKeys.OUTSIDE_C]?.let { put("ext_temp", it) }
            sig[CarKeys.HV_TEMP]?.let { put("batt_temp", it) }
            loc?.let {
                put("lat", it.latitude); put("lon", it.longitude)
                if (it.hasAltitude()) put("elevation", it.altitude)
                if (it.hasBearing()) put("heading", it.bearing)
            }
        }
    }

    /** Pure: the request's body, form-encoded as Iternio's API takes a POST: the owner's token and the telemetry record. */
    fun body(token: String, record: JSONObject): String = "token=${enc(token)}&tlm=${enc(record.toString())}"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /**
     * Pure: null when ABRP took the data (HTTP 200 and its answer's status is "ok"), otherwise what it said: its own
     * error words, else the start of the answer. An error page or "token not ok" is no success.
     */
    fun refused(code: Int, body: String): String? {
        val o = runCatching { JSONObject(body) }.getOrNull()
        if (code == 200 && o?.optString("status").equals("ok", ignoreCase = true)) return null
        val words = listOf("errors", "error", "message", "status").firstNotNullOfOrNull { k ->
            o?.opt(k)?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
        } ?: body.trim()
        return "ABRP answered $code ${words.take(80)}".trim()
    }

    fun start(context: Context) {
        val app = context.applicationContext
        if (!enabled(app)) {
            thread(name = "abrp-codes", isDaemon = true) { runCatching { secrets(app) } }     // switched off: the codes still move out of the backup
            return
        }
        if (running) return
        running = true
        val mine = generation.incrementAndGet()
        fun live() = running && generation.get() == mine
        worker = thread(name = "abrp", isDaemon = true) {
            // every location fix only while the position is really sent (the owner's switch may change meanwhile)
            var held = false
            fun hold(on: Boolean) { if (on != held) { held = on; org.oceanlive.nova.nav.LiveMap.hold(app, "abrp", on) } }
            try { while (live() && enabled(app)) {
                val token = token(app); val key = apiKey(app)
                hold(position(app) && token.isNotEmpty() && key.isNotEmpty())
                val driving = (Hub.state.value.vehicle?.speedCentiKmh ?: 0) > 100
                if (token.isEmpty() || key.isEmpty()) status = "Needs your ABRP token and Driftwood's Iternio API key"
                else runCatching {
                    val speed = Hub.state.value.vehicle?.speedCentiKmh?.let { it / 100.0 }
                    val loc = if (position(app)) org.oceanlive.nova.nav.LiveMap.location.value else null
                    val rec = record(Hub.signals.value, speed, loc, System.currentTimeMillis())
                    if (rec == null) { status = "Waiting for the battery level"; return@runCatching }
                    val c = URL(API).openConnection() as HttpURLConnection
                    c.connectTimeout = 10_000; c.readTimeout = 15_000
                    val code: Int; val body: String
                    try {
                        c.requestMethod = "POST"; c.doOutput = true
                        c.setRequestProperty("Authorization", "APIKEY $key")
                        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                        c.outputStream.use { it.write(body(token, rec).toByteArray()) }
                        code = c.responseCode
                        body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                    } finally { c.disconnect() }
                    if (!live()) return@runCatching
                    status = refused(code, body)
                        ?: "Sending: ${rec.optDouble("soc").toInt()}% at ${java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())}"
                }.onFailure { status = "Can't reach ABRP: ${it.message}" }
                try { Thread.sleep(if (driving) 10_000 else 60_000) } catch (_: InterruptedException) { break }
            } } finally { hold(false) }
            // only the current sender clears the flag (an old one ending must not let a third one start)
            if (generation.get() == mine) running = false
        }
    }
}
