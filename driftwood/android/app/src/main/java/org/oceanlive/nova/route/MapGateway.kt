package org.oceanlive.nova.route

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Ocean Live's map gateway (hardware.oceanlive.org/api/maps/...), in front of the public map services when the car is
 * signed in to Ocean Live (the copilot's sign-in). The car's Android has no TLS 1.3, which the public routers now
 * require; the gateway speaks TLS 1.2 with a root this Android trusts, and keeps no logs.
 *
 * Not through PoliteHttp: its 1 request/s per-host gap would queue every call, and one "busy" reply would pause the
 * gateway for 5 minutes. Instead, [pause]s from [GatewayParse.pause], in memory only, each with the failure behind it
 * (so the driver hears why, [pausedBy]) and dropped when the token changes (a new sign-in tries again at once). A 401
 * never deletes the shared token (the copilot owns sign-out). Replies and request rules: GatewayParse.
 */
object MapGateway {
    const val DEFAULT_URL = "https://hardware.oceanlive.org"
    private val TOKEN = Regex("[A-Za-z0-9_-]{20,200}")
    private const val CONNECT_MS = 8_000
    private const val MAX_BYTES = 8 shl 20

    /** Paused until (elapsedRealtime), and why: "all", or a [GatewayParse.Kind] name. */
    private class Paused(val until: Long, val why: GatewayParse.Failure)
    private val pausedUntil = HashMap<String, Paused>()
    /** Which token the pauses belong to (its hash; in memory only). */
    private var pausedToken: Int? = null

    /** The Ocean Live session token, when it looks like one. */
    fun token(c: Context): String? = org.oceanlive.nova.copilot.Copilot.token(c)?.takeIf { TOKEN.matches(it) }

    fun signedIn(c: Context): Boolean = token(c) != null

    /** Worth trying now: signed in, and no pause for [kind] or for everything. */
    fun usable(c: Context, kind: GatewayParse.Kind): Boolean = token(c) != null && pausedBy(c, kind) == null

    /** The failure behind a pause for [kind] (or for everything) that is still running, else null. */
    fun pausedBy(c: Context, kind: GatewayParse.Kind): GatewayParse.Failure? {
        val t = token(c) ?: return null
        val now = SystemClock.elapsedRealtime()
        return synchronized(pausedUntil) {
            if (pausedToken != t.hashCode()) { pausedUntil.clear(); null }
            else listOfNotNull(pausedUntil["all"], pausedUntil[kind.name]).filter { it.until > now }.maxByOrNull { it.until }?.why
        }
    }

    /**
     * The gateway host. A "urlGateway" setting is honoured only in debug builds: the session token goes to whatever
     * host this names, so a release build always talks to [DEFAULT_URL] (the same rule as the copilot's base URL).
     */
    fun baseUrl(c: Context): String =
        (if ((c.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) RoutePrefs(c).gatewayUrlOverride else null)
            ?: DEFAULT_URL

    private fun pause(f: GatewayParse.Failure, kind: GatewayParse.Kind, token: String) {
        val p = GatewayParse.pause(f, kind) ?: return
        val until = SystemClock.elapsedRealtime() + p.ms
        synchronized(pausedUntil) {
            if (pausedToken != token.hashCode()) { pausedUntil.clear(); pausedToken = token.hashCode() }
            val k = if (p.all) "all" else kind.name
            if ((pausedUntil[k]?.until ?: 0L) < until) pausedUntil[k] = Paused(until, f)
        }
    }

    /**
     * GET [path] (or POST [body] as JSON) within [timeoutMs]; the body of a 200 reply. Throws
     * [GatewayParse.Failure] for any other status (after noting its pause), IOException for network trouble.
     * Cancelling the caller ends the connection ([blockingConnection]).
     */
    suspend fun call(c: Context, kind: GatewayParse.Kind, path: String, body: String? = null, timeoutMs: Long): String = withContext(Dispatchers.IO) {
        val token = token(c) ?: throw GatewayParse.Failure(401, "signin_required", null, "not signed in", null)
        if (timeoutMs < 1_000) throw java.net.SocketTimeoutException("no time left")
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        fun left(): Int {
            val ms = deadline - SystemClock.elapsedRealtime()
            if (ms <= 0) throw java.net.SocketTimeoutException("deadline")
            return ms.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
        val conn = URL(baseUrl(c) + path).openConnection() as HttpURLConnection
        blockingConnection(conn) { cn -> try {
            cn.connectTimeout = minOf(CONNECT_MS, left())
            cn.readTimeout = left()
            cn.instanceFollowRedirects = false               // a redirect is a failure (public fallback), never followed
            cn.setRequestProperty("User-Agent", PoliteHttp.userAgent(c))
            cn.setRequestProperty("Accept", "application/json")
            cn.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                cn.requestMethod = "POST"
                cn.doOutput = true
                cn.setRequestProperty("Content-Type", "application/json")
                cn.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = cn.responseCode
            if (code != 200) {
                val err = runCatching { cn.errorStream?.use { readAtMost(it, 16 shl 10) } }.getOrNull()
                val f = GatewayParse.failure(code, err, cn.getHeaderField("Retry-After")?.trim()?.toLongOrNull())
                pause(f, kind, token)
                throw f
            }
            val bytes = cn.inputStream.use { s ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 shl 10)
                while (true) {
                    val n = s.read(buf); if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) throw IOException("reply too large")
                    cn.readTimeout = left()
                }
                out.toByteArray()
            }
            String(bytes, Charsets.UTF_8)
        } finally { cn.disconnect() } }
    }

    /** A conditional call's answer: the status, the body (200 and error replies), and the reply's ETag (quotes removed). */
    class Reply(val status: Int, val body: String?, val etag: String?)

    /**
     * A trip call (nav/phone): [method] on [path] with an optional JSON [body], [ifNoneMatch] / [ifMatch] ETags (sent
     * quoted). Unlike [call], every status comes back as a [Reply] (200, 201, 204 and 304 are normal answers here) and
     * nothing is paused: the trip poller keeps its own back-off, so a trip reply never stops routes or search. Throws
     * only IOException (network trouble) or a 401 Failure when not signed in.
     */
    suspend fun callConditional(c: Context, method: String, path: String, body: String? = null, ifNoneMatch: String? = null,
                                ifMatch: String? = null, timeoutMs: Long = 20_000): Reply = withContext(Dispatchers.IO) {
        val token = token(c) ?: throw GatewayParse.Failure(401, "signin_required", null, "not signed in", null)
        val conn = URL(baseUrl(c) + path).openConnection() as HttpURLConnection
        blockingConnection(conn) { cn -> try {
            cn.connectTimeout = minOf(CONNECT_MS.toLong(), timeoutMs).toInt()
            cn.readTimeout = timeoutMs.toInt()
            cn.instanceFollowRedirects = false
            cn.useCaches = false
            cn.requestMethod = method
            cn.setRequestProperty("User-Agent", PoliteHttp.userAgent(c))
            cn.setRequestProperty("Accept", "application/json")
            cn.setRequestProperty("Authorization", "Bearer $token")
            ifNoneMatch?.let { cn.setRequestProperty("If-None-Match", "\"$it\"") }
            ifMatch?.let { cn.setRequestProperty("If-Match", "\"$it\"") }
            if (body != null) {
                cn.doOutput = true
                cn.setRequestProperty("Content-Type", "application/json")
                cn.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = cn.responseCode
            val tag = cn.getHeaderField("ETag")?.trim()?.removePrefix("W/")?.trim('"')
            val text = when (code) {
                204, 304 -> null
                in 200..299 -> cn.inputStream.use { readAtMost(it, 64 shl 10) }
                else -> runCatching { cn.errorStream?.use { readAtMost(it, 16 shl 10) } }.getOrNull()
            }
            Reply(code, text, tag)
        } finally { cn.disconnect() } }
    }

    /** At most [max] bytes of [s] as UTF-8 text (an error body: only its start is read). */
    private fun readAtMost(s: java.io.InputStream, max: Int): String {
        val buf = ByteArray(max)
        var n = 0
        while (n < max) { val k = s.read(buf, n, max - n); if (k < 0) break; n += k }
        return String(buf, 0, n, Charsets.UTF_8)
    }
}
