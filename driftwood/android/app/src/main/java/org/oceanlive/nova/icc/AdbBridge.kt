package org.oceanlive.nova.icc

import android.content.Context
import android.util.Log
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/**
 * "ADB to my computer" (Developer options): Driftwood connects OUT to the owner's computer and joins that connection to
 * this car's own adbd (127.0.0.1:9250, no key, see LocalAdb), so `adb connect` on the computer reaches the car's shell
 * directly, without Ocean Live's server. Off by default; the address is typed in by the owner (never built in); it
 * switches itself off [MAX_ON_MS] after it was switched on (also when Driftwood or the car restarted meanwhile), and with
 * Developer options; one link at a time; it reconnects (with a growing wait) while it's on.
 *
 * On the computer, a listener has to take the car's connection and hand it to adb, e.g. with socat:
 *   [SOCAT]     then   adb connect 127.0.0.1:5555
 * (5555 only for that computer itself: without "bind" anyone on its network would have the car's shell.) It gives the same rights as Driftwood's own ADB (the shell user): not root.
 */
object AdbBridge {
    private const val TAG = "AdbBridge"
    const val ADBD_PORT = 9250
    const val DEFAULT_PORT = 7000
    const val MAX_ON_MS = 2 * 60 * 60 * 1000L     // switches itself off after two hours
    /** What the computer runs. */
    const val SOCAT = "socat TCP-LISTEN:$DEFAULT_PORT,reuseaddr,fork TCP-LISTEN:5555,bind=127.0.0.1,reuseaddr"
    private const val UNTIL = "adbBridgeUntil"
    private const val EXPIRED = "Switched itself off after 2 hours"

    @Volatile var status = "Off"; private set
    @Volatile private var running = false
    // each start gets a new generation; a loop from an earlier start (switched off and on again) sees it and ends,
    // so there's never more than one link trying at a time
    private val generation = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var sockets: List<Socket> = emptyList()

    private fun prefs(c: Context) = org.oceanlive.nova.SecretPrefs.of(c)
    fun host(c: Context): String = prefs(c).getString("adbBridgeHost", "") ?: ""
    fun port(c: Context): Int = prefs(c).getInt("adbBridgePort", DEFAULT_PORT)
    fun enabled(c: Context) = prefs(c).getBoolean("adbBridge", false)

    /** Pure: a usable "host[:port]" the owner typed, or null. Host is a name or IPv4; port 1-65535. */
    fun parse(text: String, defaultPort: Int = DEFAULT_PORT): Pair<String, Int>? {
        val t = text.trim()
        if (t.isEmpty() || t.length > 253) return null
        val host = t.substringBeforeLast(':', t).takeIf { ':' in t } ?: t
        val port = if (':' in t) t.substringAfterLast(':').toIntOrNull() ?: return null else defaultPort
        if (port !in 1..65535) return null
        if (!Regex("^[A-Za-z0-9.-]+$").matches(host) || host.startsWith('.') || host.endsWith('-')) return null
        return host to port
    }

    /** Pure: the wait before the next try: 2 s doubling to 60 s. */
    fun backoffMs(failures: Int): Long = (2000L shl failures.coerceIn(0, 5)).coerceAtMost(60_000L)

    /** Pure: whether a switch-on that runs [until] is over at [now] (0: no end was saved; the clock may also have been set back). */
    fun over(now: Long, until: Long): Boolean = until <= 0 || now >= until || until - now > MAX_ON_MS

    /** Pure: when a link that is on ends: the [saved] time, or (on since an older Driftwood, which saved none) two hours from [now]. */
    fun endsAt(saved: Long, now: Long): Long = if (saved <= 0) now + MAX_ON_MS else saved

    fun setEnabled(c: Context, on: Boolean, address: String? = null) {
        val app = c.applicationContext
        val e = prefs(app).edit().putBoolean("adbBridge", on)
        if (on) e.putLong(UNTIL, System.currentTimeMillis() + MAX_ON_MS) else e.remove(UNTIL)
        address?.let { a -> parse(a)?.let { (h, p) -> e.putString("adbBridgeHost", h).putInt("adbBridgePort", p) } }
        e.apply()
        if (on) start(app) else stop()
    }

    fun stop() {
        generation.incrementAndGet()
        running = false
        sockets.forEach { runCatching { it.close() } }
        sockets = emptyList()
        status = "Off"
    }

    fun start(c: Context) {
        val app = c.applicationContext
        if (running || !enabled(app) || !org.oceanlive.nova.ui.DevMode.on(app)) return
        val saved = prefs(app).getLong(UNTIL, 0L)
        val until = endsAt(saved, System.currentTimeMillis())
        if (until != saved) prefs(app).edit().putLong(UNTIL, until).apply()
        if (over(System.currentTimeMillis(), until)) { setEnabled(app, false); status = EXPIRED; return }
        val host = host(app).ifEmpty { status = "Type your computer's address first"; return }
        val port = port(app)
        running = true
        val mine = generation.incrementAndGet()
        // ends the link that is up when the time is over, too (the loop below only looks between two links)
        thread(name = "adb-bridge-limit", isDaemon = true) {
            while (running && generation.get() == mine) {
                if (over(System.currentTimeMillis(), until)) { setEnabled(app, false); status = EXPIRED; break }
                Thread.sleep(5_000)
            }
        }
        thread(name = "adb-bridge", isDaemon = true) {
            var failures = 0
            fun current() = running && generation.get() == mine && enabled(app)
            while (current()) {
                if (over(System.currentTimeMillis(), until)) break
                status = "Connecting to $host:$port…"
                val ok = runCatching { link(host, port) }.onFailure { Log.i(TAG, "link ended: ${it.message}") }.isSuccess
                if (!current()) break
                failures = if (ok) 0 else failures + 1
                val wait = backoffMs(failures)
                status = "Waiting for $host:$port (retry in ${wait / 1000} s)"
                Thread.sleep(wait)
            }
            if (generation.get() != mine) return@thread   // a newer start owns the status and the sockets now
            sockets = emptyList()
            if (status.startsWith("Connect") || status.startsWith("Wait") || status.startsWith("Connected")) status = "Off"
        }
    }

    /** One link: computer <-> car's adbd, until either side closes. Returns normally when it closed cleanly. */
    private fun link(host: String, port: Int) {
        val remote = Socket().apply { tcpNoDelay = true; connect(InetSocketAddress(host, port), 10_000) }
        val local = try { Socket().apply { tcpNoDelay = true; connect(InetSocketAddress("127.0.0.1", ADBD_PORT), 5_000) } }
            catch (e: Exception) { remote.close(); throw e }
        sockets = listOf(remote, local)
        status = "Connected to $host:$port"
        Log.i(TAG, "linked $host:$port <-> adbd")
        val a = thread(name = "adb-bridge-up", isDaemon = true) { pump(local.getInputStream(), remote.getOutputStream(), remote, local) }
        pump(remote.getInputStream(), local.getOutputStream(), remote, local)
        a.join(2000)
    }

    private fun pump(from: InputStream, to: OutputStream, vararg close: Socket) {
        try { from.copyTo(to); to.flush() } catch (_: Exception) {
        } finally { close.forEach { runCatching { it.close() } } }
    }
}
