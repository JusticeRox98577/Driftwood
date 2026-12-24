package org.oceanlive.nova.icc

import android.content.Context
import android.util.Log
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/**
 * "ADB to my computer" (Developer options): Driftwood connects OUT to the owner's computer and joins that connection to
 * this car's own adbd (127.0.0.1:9250, no key, see LocalAdb), so `adb connect` on the computer reaches the car's shell
 * directly, without Ocean Live's server. Off by default; the address is typed in by the owner (never built in); it
 * switches itself off [MAX_ON_MS] after the owner switched it on, restarts of the car included, and closes the session
 * then, and with Developer options; it only runs on the Wi-Fi it was switched on with (the same address is somebody
 * else's computer elsewhere); one link at a time; it reconnects (with a growing wait) while it's on.
 *
 * On the computer, a listener has to take the car's connection and hand it to adb, e.g. with socat:
 *   [SOCAT]     then   adb connect 127.0.0.1:15555
 * (15555 only for that computer itself: without "bind" anyone on its network would have the car's shell. Not 5555: adb
 * takes whatever answers on 5555 to 5585 for an Android emulator and connects to it by itself, which uses up the one link,
 * so "adb connect" is refused.) It gives the same rights as Driftwood's own ADB (the shell user): not root.
 *
 * The computer's connections ride on ONE kept adbd connection ([keeper], see [AdbdKeeper]): the ICC's adbd exits a few
 * seconds after any of its connections closes, and init then kills every adb link to it (CoastPlay's, Driftwood's own
 * LocalAdb, the reverse bridge). So the adbd connection stays when the computer leaves or this is switched off, and the
 * computer's open streams are closed with CLSE instead.
 */
object AdbBridge {
    private const val TAG = "AdbBridge"
    const val DEFAULT_PORT = 7000
    const val MAX_ON_MS = 2 * 60 * 60 * 1000L     // switches itself off after two hours
    /** What the computer runs. */
    const val SOCAT = "socat TCP-LISTEN:$DEFAULT_PORT,reuseaddr,fork TCP-LISTEN:15555,bind=127.0.0.1,reuseaddr"

    @Volatile var status = "Off"; private set
    @Volatile private var running = false
    // each start gets a new generation; a loop from an earlier start (switched off and on again) sees it and ends,
    // so there's never more than one link trying at a time
    private val generation = java.util.concurrent.atomic.AtomicInteger(0)
    // the computer's connections; the adbd side is kept by [keeper] and not closed with them
    @Volatile private var sockets = LocalAdb.Sockets()
    /** This bridge's kept adbd connection (one of its own: the reverse bridge has another). */
    private val keeper by lazy { LocalAdb.newKeeper() }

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

    /**
     * Pure: how much longer it may stay on, from the end saved when it was switched on (wall clock, so it holds over a
     * restart of the car): 0 when that passed, was never saved (switched on in an older version), or lies
     * further ahead than it can (the clock was set back since: how long it has really been on isn't known any more).
     */
    fun leftMs(untilMs: Long, nowMs: Long): Long = (untilMs - nowMs).let { if (it in 1..MAX_ON_MS) it else 0L }

    /** A link shorter than this, or one that carried nothing, counts as a failed try: the wait before the next one grows. */
    const val SHORT_LINK_MS = 10_000L

    /** Pure: whether a link that lasted [ms] and carried [joined] (adb said something) worked. */
    fun linkWorked(joined: Boolean, ms: Long): Boolean = joined && ms >= SHORT_LINK_MS

    fun setEnabled(c: Context, on: Boolean, address: String? = null) {
        val app = c.applicationContext
        val e = prefs(app).edit().putBoolean("adbBridge", on)
        address?.let { a -> parse(a)?.let { (h, p) -> e.putString("adbBridgeHost", h).putInt("adbBridgePort", p) } }
        if (on) e.putLong("adbBridgeUntil", System.currentTimeMillis() + MAX_ON_MS).putString("adbBridgeWifi", Wifi.here(app))
        else e.remove("adbBridgeUntil").remove("adbBridgeWifi")
        e.apply()
        if (on) start(app) else stop()
    }

    fun stop() {
        generation.incrementAndGet()
        running = false
        sockets.closeAll()
        status = "Off"
    }

    fun start(c: Context) {
        val app = c.applicationContext
        if (running || !enabled(app) || !org.oceanlive.nova.ui.DevMode.on(app)) return
        val host = host(app).ifEmpty { status = "Type your computer's address first"; return }
        val port = port(app)
        val left = leftMs(prefs(app).getLong("adbBridgeUntil", 0L), System.currentTimeMillis())
        if (left == 0L) { expire(app); return }
        val wifi = prefs(app).getString("adbBridgeWifi", null)
        running = true
        val mine = generation.incrementAndGet()
        val until = android.os.SystemClock.elapsedRealtime() + left
        val links = LocalAdb.Sockets().also { sockets = it }
        fun current() = running && generation.get() == mine && enabled(app)
        fun here() = Wifi.here(app) == wifi
        thread(name = "adb-bridge", isDaemon = true) {
            var failures = 0
            while (current()) {
                if (!here()) { status = "Waiting for the Wi-Fi it was switched on with"; Thread.sleep(5_000); continue }
                status = "Connecting to $host:$port…"
                val ok = runCatching { link(host, port, links, ::current) }.onFailure { Log.i(TAG, "link ended: ${it.message}") }.getOrDefault(false)
                if (!current()) break
                failures = if (ok) 0 else failures + 1
                val wait = backoffMs(failures)
                status = "Waiting for $host:$port (retry in ${wait / 1000} s)"
                Thread.sleep(wait)
            }
            if (generation.get() != mine) return@thread   // a newer start owns the status and the sockets now
            links.closeAll()
            if (status.startsWith("Connect") || status.startsWith("Wait") || status.startsWith("Connected")) status = "Off"
        }
        // The two hours and the Wi-Fi hold for a session that's already running, too.
        thread(name = "adb-bridge-limit", isDaemon = true) {
            while (current()) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now >= until) { stop(); expire(app); return@thread }
                if (!here()) links.dropAll()
                Thread.sleep((until - now).coerceIn(1L, 5_000L))
            }
        }
    }

    /** The time it may stay on has run out: off, until the owner switches it on again. */
    private fun expire(app: Context) {
        prefs(app).edit().putBoolean("adbBridge", false).remove("adbBridgeUntil").remove("adbBridgeWifi").apply()
        status = "Switched itself off after 2 hours"
    }

    /**
     * One link: the computer's connection, joined to adbd through [keeper] once adb's hello arrives, until the computer
     * leaves or adbd ends. Returns [linkWorked]; [links] closes it from outside.
     */
    private fun link(host: String, port: Int, links: LocalAdb.Sockets, current: () -> Boolean): Boolean {
        val remote = Socket()
        if (!links.add(remote)) return false
        try {
            remote.tcpNoDelay = true
            remote.connect(InetSocketAddress(host, port), 10_000)
            LocalAdb.keepAlive(remote)
            if (!current()) return false
            status = "Connected to $host:$port"
            val hello = keeper.readHello(remote.getInputStream())
            if (hello == null || !current()) return false      // the computer closed first: nothing joined
            val from = android.os.SystemClock.elapsedRealtime()
            Log.i(TAG, "linked $host:$port <-> adbd")
            LocalAdb.serveComputer(keeper, remote, hello, links)
            return linkWorked(true, android.os.SystemClock.elapsedRealtime() - from)
        } finally {
            links.drop(remote)
        }
    }
}
