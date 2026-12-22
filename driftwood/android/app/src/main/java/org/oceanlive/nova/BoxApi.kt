package org.oceanlive.nova

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** hardware.oceanlive.org's SuperNova endpoints used by the car screen (pairing). Blocking: call off the UI thread. */
object BoxApi {
    const val BASE = "https://hardware.oceanlive.org"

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
        if (c.responseCode !in 200..299) throw IllegalStateException(j.optString("error", "HTTP ${c.responseCode}"))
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

    private const val CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // no 0/O, 1/I

    /**
     * What this screen and the phone both show before the owner approves. Each works it out itself (the phone: the
     * Ocean Live app's NovaCommands.checkCode) from the pairing [code] and the phone's public key ([phonePub], hex), so
     * a key swapped on the way, or another phone using the code, gives another one. 60 bits: too many to find a match.
     */
    fun checkCode(code: String, phonePub: String): String {
        val h = MessageDigest.getInstance("SHA-256").digest("nova-pair:$code:${phonePub.lowercase()}".toByteArray())
        return h.take(12).map { CODE_CHARS[it.toInt() and 31] }.joinToString("").chunked(4).joinToString("-")
    }

    /** "novapair:<code>", what the phone scans. */
    fun qrText(code: String) = "novapair:$code"
}
