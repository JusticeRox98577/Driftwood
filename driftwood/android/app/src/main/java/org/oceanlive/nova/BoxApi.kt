package org.oceanlive.nova

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** A phone's public key in a pairing request (the server passes it on, so it is checked before anything uses it). */
object PhoneKey {
    /** Pure: the 32 bytes of [hex], or null when it isn't a key. */
    fun parse(hex: String?): ByteArray? {
        if (hex == null || hex.length != 64 || !hex.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }) return null
        return ByteArray(32) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    /**
     * Pure: the short check of a key, shown here and in the Ocean Live app (NovaCommands.keyCheck there): the first 12
     * hex digits of its SHA-256. The same on both screens: the key came from that phone, unchanged.
     */
    fun check(key: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(key).take(6).joinToString("") { "%02X".format(it) }.chunked(4).joinToString(" ")
}

/** hardware.oceanlive.org's SuperNova endpoints used by the car screen (pairing). Blocking: call off the UI thread. */
object BoxApi {
    const val BASE = "https://hardware.oceanlive.org"

    /** The server's own refusal ([code]: the HTTP status), as opposed to a connection that failed. */
    class Refused(val code: Int, message: String) : IllegalStateException(message)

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
        if (c.responseCode !in 200..299)
            throw Refused(c.responseCode, runCatching { JSONObject(text).optString("error") }.getOrNull()?.takeIf { it.isNotEmpty() } ?: "HTTP ${c.responseCode}")
        return JSONObject(text)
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
        if (e is Refused && e.code == 403) "Pairing from the car's screen isn't available yet. It comes with a Driftwood update."
        else "Couldn't get a pairing code: ${e.message}"

    /** Pure: whether asking again can't help (the code expired or was refused): a 4xx answer, except "too many requests". */
    fun isFinal(e: Throwable): Boolean = e is Refused && e.code in 400..499 && e.code != 429

    /**
     * [pairFinish], tried again when the connection fails: the phone isn't paired on the server until this gets through.
     * Null when the server has it, else why not. A try whose answer was lost shows up as "paired" when asked again.
     */
    fun pairFinishSurely(p: Pairing, slot: Int?, tries: Int = 4, finish: (Pairing, Int?) -> Unit = ::pairFinish,
                         poll: (Pairing) -> Request = ::pairPoll, wait: (Long) -> Unit = Thread::sleep): String? {
        var why = "no answer"
        for (i in 1..tries) {
            try { finish(p, slot); return null } catch (e: Exception) {
                why = e.message ?: e.javaClass.simpleName
                val done = runCatching { poll(p).status }.getOrNull()
                if (done == "paired" || done == "refused" && (slot == null || slot < 0)) return null
                if (isFinal(e)) return why
            }
            if (i < tries) wait(i * 1500L)
        }
        return why
    }
    /** "novapair:<code>", what the phone scans. */
    fun qrText(code: String) = "novapair:$code"
}
