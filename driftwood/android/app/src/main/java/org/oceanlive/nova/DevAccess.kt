package org.oceanlive.nova

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import org.oceanlive.nova.link.BootHello
import org.oceanlive.nova.link.NovaState
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Developer access check-ins (docs/updates.md). Only boxes whose bootloader holds a developer
 * certificate check in: the bootloader's HELLO, the app version, uptime, what's on screen. The reply
 * carries lease renewals or a revocation, which NovaService hands to the bootloader.
 * Ordinary boxes (no certificate) never contact the server from here.
 */
class DevAccess(private val context: Context, private val onTokens: (List<ByteArray>) -> Unit) {
    private val io = Executors.newSingleThreadExecutor()
    private val lastSent = HashMap<Int, Long>()
    private val lastHello = HashMap<Int, BootHello>()

    /** Call on every bootloader HELLO (supervisor or video card), and from time to time with the state. */
    @Synchronized
    fun maybeCheckIn(state: NovaState, h: BootHello, force: Boolean = false) {
        if (!shouldCheckIn(h)) return
        val now = SystemClock.elapsedRealtime()
        val sent = lastSent[h.target] ?: (Long.MIN_VALUE / 2)
        val changed = h != lastHello[h.target]
        if (!force && !changed && now - sent < PERIOD_MS) return
        if (now - sent < MIN_GAP_MS && !changed) return
        lastSent[h.target] = now
        lastHello[h.target] = h
        val body = body(h, state, versionName(), Build.VERSION.RELEASE, now / 1000)
        io.execute { post(body) }
    }

    private fun post(body: String) {
        try {
            val c = URL(URL_CHECKIN).openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.connectTimeout = 15_000
            c.readTimeout = 15_000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
            if (c.responseCode != 200) return
            val tokens = parseTokens(c.inputStream.bufferedReader().readText())
            if (tokens.isNotEmpty()) onTokens(tokens)
        } catch (e: Exception) {
            Log.i("DevAccess", "check-in failed: ${e.message}") // offline: try again later
        }
    }

    private fun versionName() = BuildConfigInfo.version(context)

    companion object {
        const val URL_CHECKIN = "https://hardware.oceanlive.org/api/dev/checkin"
        const val PERIOD_MS = 6 * 60 * 60 * 1000L
        const val MIN_GAP_MS = 60 * 1000L

        /** A certificate on the box, or the bootloader refusing to start for a developer reason. */
        fun shouldCheckIn(h: BootHello) = h.hasCertificate || h.startCheck == 13 || h.startCheck == 14

        fun body(h: BootHello, s: NovaState, app: String, android: String, uptimeS: Long): String = JSONObject()
            .put("hello", h.raw.joinToString("") { "%02x".format(it) })
            .put("app", app)
            .put("android", android)
            .put("uptimeS", uptimeS)
            .put("power", s.status?.power?.ordinal ?: 0)
            .put("onScreen", s.status?.novaOnScreen == true)
            .toString()

        fun parseTokens(json: String): List<ByteArray> {
            val a = JSONObject(json).optJSONArray("tokens") ?: return emptyList()
            return (0 until a.length()).mapNotNull { i ->
                val t = a.getString(i)
                if (t.length != 192 || !t.all { it in "0123456789abcdef" }) null
                else ByteArray(96) { t.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            }
        }
    }
}
