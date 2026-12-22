package org.oceanlive.nova.route

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * HTTP for the free OpenStreetMap-based services (FOSSGIS Valhalla, Nominatim, Overpass, OSRM demo, Open-Meteo), as
 * their usage policies ask: Nova's own User-Agent and a Referer, one connection and at most one request a second per
 * host, a total deadline, and after 429/503 that host is left alone for Retry-After (at least 5 minutes; a 504, which
 * busy Overpass servers send often, only 1 minute). Every third-party call in Nova (planner and copilot) goes through
 * here, so the per-host gap and backoff are shared. Cancelling the caller disconnects the connection at once
 * ([blockingConnection]). Android's HttpURLConnection asks for gzip and unpacks it by itself. Always on Dispatchers.IO.
 */
object PoliteHttp {
    private const val MIN_GAP_MS = 1_000L
    private const val BACKOFF_MS = 5 * 60_000L
    /** 504 is a gateway timeout (one slow query), not "go away": a short pause only. */
    private const val BACKOFF_504_MS = 60_000L
    const val DEFAULT_MAX_BYTES = 4 shl 20

    private val locks = HashMap<String, Mutex>()
    private val lastAt = HashMap<String, Long>()
    private val backoffUntil = HashMap<String, Long>()

    /** A non-200 reply. */
    class HttpStatus(val code: Int, val retryAfterS: Long?) : IOException("HTTP $code")
    /** The host asked Nova to wait (an earlier 429/503/504). */
    class BackingOff(val host: String, val seconds: Long) : IOException("$host is busy; wait ${seconds}s")

    fun userAgent(c: Context) = "OceanliveNova/" + org.oceanlive.nova.BuildConfigInfo.version(c) + " (Android; +https://hardware.oceanlive.org)"

    private fun lock(host: String) = synchronized(locks) { locks.getOrPut(host) { Mutex() } }

    /**
     * GET [url] (or POST [body] with [contentType]); throws on failure, a non-200 reply or [timeoutMs] passing (waiting
     * for the host's turn included).
     * [headers] go along (Accept-Language for Nominatim).
     */
    suspend fun fetch(
        c: Context, url: String, body: String? = null, contentType: String = "application/json",
        timeoutMs: Long = 30_000, maxBytes: Int = DEFAULT_MAX_BYTES, headers: Map<String, String> = emptyMap(),
    ): String = withContext(Dispatchers.IO) {
        val host = URL(url).host
        synchronized(backoffUntil) {
            val left = (backoffUntil[host] ?: 0L) - SystemClock.elapsedRealtime()
            if (left > 0) throw BackingOff(host, left / 1000)
        }
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        lock(host).withLockIn(timeoutMs) {
            val wait = synchronized(lastAt) { (lastAt[host] ?: 0L) + MIN_GAP_MS - SystemClock.elapsedRealtime() }
            if (wait > 0) delay(wait)
            try {
                request(c, url, body, contentType, deadline, maxBytes, headers)
            } catch (e: HttpStatus) {
                if (e.code == 429 || e.code == 503 || e.code == 504) synchronized(backoffUntil) {
                    val base = if (e.code == 504) BACKOFF_504_MS else BACKOFF_MS
                    backoffUntil[host] = SystemClock.elapsedRealtime() + maxOf(base, minOf(e.retryAfterS ?: 0L, 3600L) * 1000)
                }
                throw e
            } finally {
                synchronized(lastAt) { lastAt[host] = SystemClock.elapsedRealtime() }
            }
        }
    }

    private suspend fun request(c: Context, url: String, body: String?, contentType: String, deadline: Long, maxBytes: Int, headers: Map<String, String>): String {
        fun left(): Int {
            val ms = deadline - SystemClock.elapsedRealtime()
            if (ms <= 0) throw java.net.SocketTimeoutException("deadline")
            return ms.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
        return blockingConnection(URL(url).openConnection() as HttpURLConnection) { conn -> try {
            conn.connectTimeout = minOf(10_000, left())
            conn.readTimeout = left()
            conn.setRequestProperty("User-Agent", userAgent(c))
            conn.setRequestProperty("Referer", "https://hardware.oceanlive.org")
            conn.setRequestProperty("Accept", "application/json")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            // Android would send an API key on to whatever host a redirect names: a 3xx is a failure then
            if (headers.keys.any { it.equals("X-API-Key", ignoreCase = true) }) conn.instanceFollowRedirects = false
            if (body != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", contentType)
                conn.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = conn.responseCode
            if (code != 200) {
                // Valhalla explains a failed route in a 400 body: hand that back so the parser can say why.
                if (code == 400) {
                    val err = runCatching { conn.errorStream?.use { readStart(it, 8192) { conn.readTimeout = left() } } }.getOrNull()
                    if (err != null && err.trimStart().startsWith("{") && "error" in err) return@blockingConnection err
                }
                throw HttpStatus(code, conn.getHeaderField("Retry-After")?.trim()?.toLongOrNull())
            }
            val bytes = conn.inputStream.use { s ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 shl 10)
                while (true) {
                    val n = s.read(buf); if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes) throw IOException("reply too large")
                    conn.readTimeout = left()
                }
                out.toByteArray()
            }
            String(bytes, Charsets.UTF_8)
        } finally { conn.disconnect() } }
    }

    /** The first [max] bytes of [s] as UTF-8 text (an error body: never read whole); [beforeRead] runs before each read. */
    internal fun readStart(s: java.io.InputStream, max: Int, beforeRead: () -> Unit = {}): String {
        val buf = ByteArray(max)
        var n = 0
        while (n < max) { beforeRead(); val k = s.read(buf, n, max - n); if (k < 0) break; n += k }
        return String(buf, 0, n, Charsets.UTF_8)
    }
}

/** [block] under this lock, waiting for it at most [timeoutMs] (then SocketTimeoutException); [block] has its own limit. */
internal suspend fun <T> Mutex.withLockIn(timeoutMs: Long, block: suspend () -> T): T {
    var held = false
    try {
        // (set inside: the time can run out just after the lock was taken, and then it still has to be given back)
        withTimeoutOrNull(timeoutMs) { lock(); held = true }
        if (!held) throw java.net.SocketTimeoutException("deadline")
        return block()
    } finally { if (held) unlock() }
}

/**
 * Runs the blocking [block] on [conn] on Dispatchers.IO so that cancelling the caller really ends it. A blocked
 * connect or read never sees coroutine cancellation (it returns only at its socket timeout, up to 75 s here), so a
 * watcher disconnects the connection when the caller is cancelled, and the blocked call throws at once. The I/O error
 * that follows is reported as the cancellation it is.
 */
suspend fun <T> blockingConnection(conn: HttpURLConnection, block: (HttpURLConnection) -> T): T = withContext(Dispatchers.IO) {
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        try { awaitCancellation() } finally { runCatching { conn.disconnect() } }
    }
    try { block(conn) }
    catch (e: IOException) { ensureActive(); throw e }
    finally { watcher.cancel() }
}
