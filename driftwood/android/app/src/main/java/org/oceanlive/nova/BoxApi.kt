package org.oceanlive.nova

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** hardware.oceanlive.org's SuperNova endpoints used by the car screen (pairing). Blocking: call off the UI thread. */
object BoxApi {
    const val BASE = "https://hardware.oceanlive.org"

    /** The server answered, and said no. */
    class Refused(val status: Int, message: String) : IllegalStateException(message)

    private fun call(path: String, body: JSONObject? = null): JSONObject {
        val c = URL(BASE + path).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 15_000
        if (body != null) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val stream = if (c.responseCode in 200..299) c.inputStream else c.errorStream
        val text = stream?.bufferedReader()?.readText() ?: "{}"
        val j = JSONObject(text)
        if (c.responseCode !in 200..299) throw Refused(c.responseCode, j.optString("error", "HTTP ${c.responseCode}"))
        return j
    }

    /** A pairing for this car's nRF9151: the code is shown on screen (10 minutes); the secret stays here and
     *  proves to the server that this screen is the one approving. */
    data class Pairing(val code: String, val secret: String)

    fun pairStart(uid: String): Pairing = call("/api/box/pair/start", JSONObject().put("uid", uid)).let {
        Pairing(it.getString("code"), it.getString("secret"))
    }

    data class Request(val status: String, val phoneName: String?, val phonePub: String?)

    fun pairPoll(p: Pairing): Request {
        val j = call("/api/box/pair/poll?code=${p.code}&secret=${p.secret}")
        return Request(j.getString("status"), j.optString("phoneName").ifEmpty { null }, j.optString("phonePub").ifEmpty { null })
    }

    fun pairFinish(p: Pairing, slot: Int?) {
        val b = JSONObject().put("code", p.code).put("secret", p.secret)
        if (slot == null || slot < 0) b.put("refused", true) else b.put("slot", slot)
        call("/api/box/pair/finish", b)
    }

    /**
     * Pure: why no pairing code came. 403: the server takes a pairing only when it is signed with the car's own key, and
     * the nRF9151 can't sign one for the screen yet (docs/nrf.md).
     */
    fun startProblem(e: Exception): String =
        if (e is Refused && e.status == 403) "Pairing from the car's screen isn't available yet. It comes with a Driftwood update."
        else "Couldn't get a pairing code: ${e.message}"

    /** Pure: a short check of a phone's public key (hex) to read out: the first 8 digits of its SHA-256, "3F2A 91C0"; null if it isn't a key. */
    fun keyCheck(phonePub: String?): String? {
        val hex = phonePub?.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' } } ?: return null
        val key = ByteArray(32) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        return java.security.MessageDigest.getInstance("SHA-256").digest(key).take(4).joinToString("") { "%02X".format(it) }.chunked(4).joinToString(" ")
    }

    /** "novapair:<code>", what the phone scans. */
    fun qrText(code: String) = "novapair:$code"
}
