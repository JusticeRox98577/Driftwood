package org.oceanlive.nova.profile

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.oceanlive.nova.copilot.Copilot
import org.oceanlive.nova.copilot.CopilotClient
import org.oceanlive.nova.copilot.CopilotProtocol
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * A linked profile on the driver's Ocean Live account: GET, PUT and DELETE /nova/profile on api.oceanlive.org
 * (ask-proxy src/profiles.ts), and the email-code sign-in that links it (the copilot's own: /auth/email/start and
 * /auth/email/verify). The profile's session token is kept in the profile's file (left out of Android backups,
 * res/xml): its own after an email-code sign-in, or the copilot's when the driver chose "Use the copilot's account"
 * (then signing the copilot out asks the profile to sign in again). Blocking calls on Dispatchers.IO; HttpURLConnection as everywhere in Nova. Never logs the contents.
 */
object ProfileSync {
    private const val CONNECT_MS = 8_000
    private const val READ_MS = 15_000
    private const val MAX_REPLY = 96 * 1024

    sealed class Get {
        data class Found(val remote: RemoteProfile) : Get()
        object Unchanged : Get()
        object None : Get()
        object SignedOut : Get()
        data class Failed(val why: String) : Get()
    }

    sealed class Put {
        data class Saved(val version: Int) : Put()
        /** The account holds another version ([remote]), or none at all (null: send again with version 0). */
        data class Conflict(val remote: RemoteProfile?) : Put()
        object SignedOut : Put()
        data class Failed(val why: String) : Put()
    }

    private class Reply(val code: Int, val body: String?)

    private fun ua(c: Context) = "OceanliveNova/" + org.oceanlive.nova.BuildConfigInfo.version(c) + " (Android; +https://hardware.oceanlive.org)"

    private suspend fun call(c: Context, method: String, token: String, body: String? = null, headers: Map<String, String> = emptyMap()): Reply {
        val conn = URL(Copilot.baseUrl(c) + PATH).openConnection() as HttpURLConnection
        return org.oceanlive.nova.route.blockingConnection(conn) { k -> try {
            k.connectTimeout = CONNECT_MS; k.readTimeout = READ_MS
            k.requestMethod = method
            k.setRequestProperty("Accept", "application/json")
            k.setRequestProperty("User-Agent", ua(c))
            k.setRequestProperty("X-Nova-Version", org.oceanlive.nova.BuildConfigInfo.version(c))
            k.setRequestProperty("Authorization", "Bearer $token")
            headers.forEach { (h, v) -> k.setRequestProperty(h, v) }
            if (body != null) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                k.doOutput = true
                k.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                k.setFixedLengthStreamingMode(bytes.size)
                k.outputStream.use { it.write(bytes) }
            }
            val code = k.responseCode
            val text = (if (code in 200..299) k.inputStream else k.errorStream)?.use { s ->
                val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(8 shl 10)
                while (true) { val n = s.read(buf); if (n < 0) break; out.write(buf, 0, n); if (out.size() > MAX_REPLY) throw IOException("reply too large") }
                String(out.toByteArray(), Charsets.UTF_8)
            }
            Reply(code, text)
        } finally { k.disconnect() } }
    }

    private fun failed(code: Int, body: String?) = when {
        code == 429 -> "The account saved this profile too often today. It saves again tomorrow."
        code == 413 -> "This profile is too big to save to the account."
        code == 503 -> "Ocean Live can't save profiles right now."
        else -> "Saving to the account failed (" + (CopilotProtocol.errorCode(body) ?: "error $code") + ")."
    }

    /** The account's copy. [knownVersion] > 0 asks for it only if it changed (If-None-Match). */
    suspend fun get(c: Context, token: String, knownVersion: Int): Get = withContext(Dispatchers.IO) {
        try {
            val r = call(c, "GET", token, headers = if (knownVersion > 0) mapOf("If-None-Match" to "\"$knownVersion\"") else emptyMap())
            log("GET", r.code)
            when (r.code) {
                200 -> ProfileWire.parse(r.body?.let { runCatching { JSONObject(it) }.getOrNull() })?.let { Get.Found(it) } ?: Get.Failed("bad reply")
                304 -> Get.Unchanged
                404 -> Get.None
                401 -> Get.SignedOut
                else -> Get.Failed(failed(r.code, r.body))
            }
        } catch (e: IOException) { Get.Failed("offline") }
    }

    /** Saves [p] (based on its version) to the account. */
    suspend fun put(c: Context, p: Profile): Put = withContext(Dispatchers.IO) {
        val token = p.token ?: return@withContext Put.SignedOut
        try {
            val r = call(c, "PUT", token, ProfileWire.putBody(p).toString(), mapOf("If-Match" to "\"${p.version}\""))
            log("PUT", r.code)
            val o = r.body?.let { runCatching { JSONObject(it) }.getOrNull() }
            when (r.code) {
                200 -> o?.optInt("version", -1)?.takeIf { it > 0 }?.let { Put.Saved(it) } ?: Put.Failed("bad reply")
                409 -> Put.Conflict(ProfileWire.parse(o?.optJSONObject("profile")))
                401 -> Put.SignedOut
                else -> Put.Failed(failed(r.code, r.body))
            }
        } catch (e: IOException) { Put.Failed("offline") }
    }

    /**
     * Removes the profile from the account. Null when it is gone (also when there was nothing to remove:
     * {"deleted": false}), else words for the driver.
     */
    suspend fun delete(c: Context, token: String): String? = withContext(Dispatchers.IO) {
        try {
            val r = call(c, "DELETE", token)
            log("DELETE", r.code)
            when (r.code) {
                200 -> null
                401 -> "Ocean Live asked to sign in again, so it couldn't be removed from the account. Sign in again (in Park), then try again."
                429 -> "The account had too many saves today, so it couldn't be removed from the account. Try again tomorrow."
                else -> "Couldn't remove it from the account (" + (CopilotProtocol.errorCode(r.body) ?: "error ${r.code}") + "). Try again."
            }
        } catch (e: IOException) { "Couldn't reach Ocean Live to remove it from the account. Try again when online." }
    }

    // ---- linking (Settings, Profiles; in Park only)

    data class SignIn(val token: String, val email: String, val name: String?)

    /** Emails a 6-digit code to [email]. Null when sent, else words for the driver. */
    suspend fun startEmail(c: Context, email: String): String? = CopilotClient.startEmail(c, email)

    /** Checks the code; the session token is the profile's own (the copilot's sign-in is untouched). */
    suspend fun verifyEmail(c: Context, email: String, code: String): Result<SignIn> = withContext(Dispatchers.IO) {
        val device = org.oceanlive.nova.copilot.CopilotDevice.id(c)
        val body = JSONObject().put("email", email.trim()).put("code", code.filter { it.isDigit() }).put("device", device).toString()
        runCatching {
            val reply = JSONObject(CopilotClient.post(c, "/auth/email/verify", body, null, 20_000))
            val token = reply.optString("token").takeIf { it.isNotEmpty() } ?: error("no token")
            val acct = reply.optJSONObject("account")
            SignIn(token, acct?.optString("email")?.takeIf { it.isNotEmpty() } ?: email.trim().lowercase(),
                acct?.optString("name")?.takeIf { it.isNotEmpty() && it != "null" })
        }.recoverCatching { throw IOException(CopilotClient.authProblem(it)) }
    }

    /** Ends a profile's session on the server (best effort). Never the copilot's own token. */
    suspend fun signOut(c: Context, token: String) = withContext(Dispatchers.IO) {
        if (token == Copilot.token(c)) return@withContext
        runCatching { CopilotClient.post(c, "/auth/signout", "{}", token, 10_000) }
    }

    /** Timing and status only, never the profile (logcat can end up in diagnostic uploads). */
    private fun log(method: String, code: Int) = runCatching { android.util.Log.i("NovaProfile", "$method /nova/profile $code") }

    const val PATH = "/nova/profile"
}
