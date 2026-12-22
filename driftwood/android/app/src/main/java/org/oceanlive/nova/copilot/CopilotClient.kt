package org.oceanlive.nova.copilot

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * The copilot's settings and its link to the owner's Ocean Live account, kept in private SharedPreferences "copilot".
 *
 * The car signs in with the existing email-code sign-in of the Ocean Live API (/auth/email/start, /auth/email/verify;
 * the code arrives on the owner's phone) and keeps the 365-day session token; /copilot requests carry it as
 * "Authorization: Bearer <token>". Sign out calls /auth/signout and forgets the token. Off by default: nothing is
 * sent anywhere until the owner switches the copilot on and signs in. Switching the copilot off stops its questions but
 * keeps the sign-in, which Navigate and routes (route/MapGateway) and trips from the phone (nav/phone/PhoneTripPoll) go
 * on using until Sign out. The natural voice (voice/CloudTts) stops with the copilot.
 */
object Copilot {
    /** Production host of ask-proxy (wrangler.toml routes: api.oceanlive.org is the app API). */
    const val DEFAULT_BASE_URL = "https://api.oceanlive.org"
    private const val FILE = "copilot"

    data class Status(
        val enabled: Boolean = false,
        val signedIn: Boolean = false,
        val email: String? = null,
        /**
         * Informational only: the on-car fallback transcription (used when the server can't be reached) ran slower than
         * real time in this run of Nova. It never pauses or disables the copilot.
         */
        val slowCpu: Boolean = false,
    ) {
        /** Questions go to the copilot (their audio is transcribed by the server, or on the car as a fallback). */
        val ready: Boolean get() = enabled && signedIn
    }

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()
    /** For the screenshot tests: the copilot's status without its prefs. */
    internal fun setForPreview(s: Status) { _status.value = s }
    @Volatile private var loaded = false

    private fun p(c: Context) = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(c: Context): Status {
        if (!loaded) synchronized(this) {
            if (!loaded) {
                val p = p(c)
                // Older builds paused the copilot for a slow CPU: anything such a build left behind is cleared, so a
                // paused copilot comes back after the upgrade.
                if (LEGACY_SLOW_CPU_KEYS.any { p.contains(it) }) p.edit().also { e -> LEGACY_SLOW_CPU_KEYS.forEach { e.remove(it) } }.apply()
                _status.value = _status.value.copy(enabled = p.getBoolean("enabled", false),
                    signedIn = !p.getString("token", null).isNullOrEmpty(), email = p.getString("email", null))
                loaded = true
            }
        }
        return _status.value
    }

    /** True when a question should go to the copilot right now. Cheap after the first call. */
    fun ready(c: Context): Boolean = load(c).ready

    fun setEnabled(c: Context, on: Boolean) {
        load(c)
        p(c).edit().putBoolean("enabled", on).apply()
        _status.value = _status.value.copy(enabled = on)
        if (!on) { CopilotSession.reset(); org.oceanlive.nova.voice.CloudVoice.clearCache(c) }     // the natural voice needs the copilot: its clips go too
    }

    private val LEGACY_SLOW_CPU_KEYS = listOf("slow_cpu", "slowCpu", "slow_cpu_paused")

    /**
     * The on-car fallback transcription measured slower than real time (VoiceEngine). Informational, in memory only:
     * the copilot keeps working (the server transcribes normally).
     */
    fun markSlowCpu() { _status.value = _status.value.copy(slowCpu = true) }

    /**
     * The API host. A "base_url" override is honoured only in debug builds: the session token goes to whatever host
     * this names, so a release build always talks to [DEFAULT_BASE_URL].
     */
    fun baseUrl(c: Context): String =
        (if ((c.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) p(c).getString("base_url", null)?.trimEnd('/')?.takeIf { it.startsWith("https://") } else null)
            ?: DEFAULT_BASE_URL

    internal fun token(c: Context): String? = p(c).getString("token", null)?.takeIf { it.isNotEmpty() }

    internal fun saveSignIn(c: Context, token: String, email: String?) {
        p(c).edit().putString("token", token).putString("email", email).apply()
        load(c)
        _status.value = _status.value.copy(signedIn = true, email = email)
    }

    /**
     * Forgets the token (after sign-out, or when the server says it is no longer valid). [andEmail]: the owner signed
     * out, so the address goes too (the car may be lent or sold); an expired sign-in keeps it for signing in again.
     */
    internal fun forgetToken(c: Context, andEmail: Boolean = false) {
        p(c).edit().remove("token").apply { if (andEmail) remove("email") }.apply()
        org.oceanlive.nova.voice.CloudVoice.clearCache(c)    // the natural voice's clips go with the sign-in
        load(c)
        _status.value = _status.value.let { it.copy(signedIn = false, email = if (andEmail) null else it.email) }
    }
}

/**
 * HTTP to the Ocean Live API: POST /copilot and the email-code sign-in. Blocking calls run on Dispatchers.IO.
 * HttpURLConnection, as everywhere in Nova (no HTTP library on the ICC build).
 */
object CopilotClient {
    private const val CONNECT_MS = 8_000
    /** One Claude call (adaptive thinking, effort low, short answers): normally 2-6 s. */
    private const val READ_MS = 30_000
    private const val MAX_REPLY_BYTES = 512 * 1024

    /** A non-200 reply. */
    class HttpError(val code: Int, val body: String?) : IOException("HTTP $code")

    private fun ua(c: Context) = "OceanliveNova/" + org.oceanlive.nova.BuildConfigInfo.version(c) + " (Android; +https://hardware.oceanlive.org)"

    /**
     * POST [json] to [path]; returns the 200 body. Throws [HttpError] or IOException. On Dispatchers.IO; cancelling
     * the caller (the panel closed, the question timed out) disconnects at once instead of waiting out [readMs].
     */
    internal suspend fun post(c: Context, path: String, json: String, token: String?, readMs: Int = READ_MS): String =
        postBytes(c, path, json.toByteArray(Charsets.UTF_8), "application/json; charset=utf-8", token, readMs)

    /** As [post], with a raw body of [contentType] (the copilot's WAV upload to /copilot/stt). */
    internal suspend fun postBytes(c: Context, path: String, bytes: ByteArray, contentType: String, token: String?,
                                   readMs: Int = READ_MS, connectMs: Int = CONNECT_MS): String =
        String(exchange(c, path, bytes, contentType, token, readMs, connectMs, "application/json", MAX_REPLY_BYTES), Charsets.UTF_8)

    /**
     * POST [json] to [path] and return the 200 body as bytes (Nova's natural voice: /copilot/tts answers an MP3 of at
     * most [maxBytes]). Errors as [post]: [HttpError] (its body as text) or IOException.
     */
    internal suspend fun postForBytes(c: Context, path: String, json: String, token: String?, accept: String, maxBytes: Int,
                                      readMs: Int = READ_MS, connectMs: Int = CONNECT_MS): ByteArray =
        exchange(c, path, json.toByteArray(Charsets.UTF_8), "application/json; charset=utf-8", token, readMs, connectMs, accept, maxBytes)

    private suspend fun exchange(c: Context, path: String, bytes: ByteArray, contentType: String, token: String?,
                                 readMs: Int, connectMs: Int, accept: String, maxBytes: Int): ByteArray {
        val url = URL(Copilot.baseUrl(c) + path)
        return org.oceanlive.nova.route.blockingConnection(url.openConnection() as HttpURLConnection) { conn -> try {
            conn.connectTimeout = connectMs
            conn.readTimeout = readMs
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", contentType)
            conn.setRequestProperty("Accept", accept)
            conn.setRequestProperty("User-Agent", ua(c))
            conn.setRequestProperty("Accept-Language", java.util.Locale.getDefault().toLanguageTag())
            conn.setRequestProperty("X-Nova-Version", org.oceanlive.nova.BuildConfigInfo.version(c))
            if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { s ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 shl 10)
                while (true) {
                    val n = s.read(buf); if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxOf(maxBytes, MAX_REPLY_BYTES)) throw IOException("reply too large")
                }
                out.toByteArray()
            }
            if (code != 200) throw HttpError(code, body?.let { String(it, Charsets.UTF_8) })
            if (body != null && body.size > maxBytes) throw IOException("reply too large")
            body ?: ByteArray(0)
        } finally { conn.disconnect() } }
    }

    /** Maps an HTTP failure of /copilot to a [CopilotError]. Pure. */
    fun errorOf(e: Throwable): CopilotError = when (e) {
        is CopilotError -> e
        is HttpError -> {
            val code = CopilotProtocol.errorCode(e.body)
            // a 429 or 503 isn't always the day's limit: the reason says which (ask-proxy src/copilot.ts)
            val reason = CopilotProtocol.errorReason(e.body)
            when {
                reason == "not_enabled" || reason == "blocked" || code == "not_configured" || code == "budget" ->
                    CopilotError(CopilotError.Kind.DISABLED, reason ?: code ?: "disabled", e)
                reason == "conversation_budget" -> CopilotError(CopilotError.Kind.TOO_LONG, reason, e)
                e.code == 401 -> CopilotError(CopilotError.Kind.SIGNED_OUT, code ?: "signin_required", e)
                e.code == 409 -> CopilotError(CopilotError.Kind.STALE, code ?: "stale_state", e)
                e.code == 429 || e.code == 402 || code == "limit" || code == "rate_limited" || code == "no_balance" ->
                    CopilotError(CopilotError.Kind.LIMIT, code ?: "limit", e)
                e.code == 404 || e.code == 403 || code == "copilot_disabled" -> CopilotError(CopilotError.Kind.DISABLED, code ?: "disabled", e)
                e.code == 413 -> CopilotError(CopilotError.Kind.TOO_LONG, code ?: "too_large", e)
                else -> CopilotError(CopilotError.Kind.SERVER, code ?: "http ${e.code}", e)
            }
        }
        is IOException -> CopilotError(CopilotError.Kind.OFFLINE, e.javaClass.simpleName, e)
        else -> CopilotError(CopilotError.Kind.SERVER, e.javaClass.simpleName, e)
    }

    /** The /copilot transport for [CopilotLoop]: on Dispatchers.IO, errors as [CopilotError]. */
    fun transport(c: Context): CopilotTransport = CopilotTransport { body ->
        withContext(Dispatchers.IO) {
            val token = Copilot.token(c) ?: throw CopilotError(CopilotError.Kind.SIGNED_OUT, "no token")
            val t = SystemClock.elapsedRealtime()
            try { post(c, "/copilot", body, token) }
            catch (e: Throwable) {
                val err = errorOf(e)
                if (err.kind == CopilotError.Kind.SIGNED_OUT) Copilot.forgetToken(c)
                throw err
            } finally {
                // Timing only, never the words (logcat can end up in diagnostic uploads).
                android.util.Log.i("NovaCopilot", "round ${body.length} B in ${SystemClock.elapsedRealtime() - t} ms")
            }
        }
    }

    // ---- sign-in (Settings, Copilot; parked only) ----

    /** The result of a sign-in step: null = OK, else words for the owner. */
    internal fun authProblem(e: Throwable): String = when (e) {
        is HttpError -> when (CopilotProtocol.errorCode(e.body)) {
            "bad_email" -> "That email address doesn't look right."
            "rate_limited" -> "Too many codes asked for. Try again in an hour."
            "code_expired" -> "That code has expired. Ask for a new one."
            "wrong_code" -> "That code isn't right. Check it and try again."
            "no_account" -> "There's no Ocean Live account for that address yet."
            "method_unavailable", "accounts_unavailable" -> "Sign-in is not available right now. Try again later."
            else -> "Sign-in failed (error ${e.code}). Try again."
        }
        is IOException -> "Driftwood can't reach Ocean Live. Check the internet connection."
        else -> "Sign-in failed. Try again."
    }

    /** Asks the server to email a 6-digit code to [email]. Returns null when sent, else a problem to show. */
    suspend fun startEmail(c: Context, email: String): String? = withContext(Dispatchers.IO) {
        runCatching { post(c, "/auth/email/start", JSONObject().put("email", email.trim()).toString(), null, 20_000) }
            .exceptionOrNull()?.let(::authProblem)
    }

    /** Checks the code and keeps the session token. Returns null when signed in, else a problem to show. */
    suspend fun verifyEmail(c: Context, email: String, code: String): String? = withContext(Dispatchers.IO) {
        val device = CopilotDevice.id(c)
        val body = JSONObject().put("email", email.trim()).put("code", code.filter { it.isDigit() }).put("device", device).toString()
        runCatching {
            val reply = JSONObject(post(c, "/auth/email/verify", body, null, 20_000))
            val token = reply.optString("token").takeIf { it.isNotEmpty() } ?: error("no token")
            val acct = reply.optJSONObject("account")
            Copilot.saveSignIn(c, token, acct?.optString("email")?.takeIf { it.isNotEmpty() } ?: email.trim().lowercase())
        }.exceptionOrNull()?.let(::authProblem)
    }

    /**
     * Ends the session on the server and forgets the token and the address here, whatever the server says. False when the
     * server couldn't be told: the session is then still valid there.
     */
    suspend fun signOut(c: Context): Boolean = withContext(Dispatchers.IO) {
        val token = Copilot.token(c)
        val ended = token == null || runCatching { post(c, "/auth/signout", "{}", token, 10_000) }
            .fold({ true }, { it is HttpError && it.code == 401 })          // 401: it wasn't valid any more
        // a profile linked "with the copilot" used the same sign-in: forgotten there too, whatever the server said
        if (token != null) org.oceanlive.nova.profile.Profiles.copilotSignedOut(token)
        Copilot.forgetToken(c, andEmail = true)
        CopilotSession.reset()
        ended
    }
}
