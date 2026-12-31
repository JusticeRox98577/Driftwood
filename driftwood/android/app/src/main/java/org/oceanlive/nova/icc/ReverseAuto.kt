package org.oceanlive.nova.icc

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock

/**
 * The reverse bridge (LocalAdb.startReverse) without typing the address again: Nova remembers the last address that
 * worked for each network, and while the car is on one of those it connects by itself and stays connected ([choose]).
 * Settings, Developer, "Reconnect automatically": off until the owner switches it on, and only while Developer options is
 * on. Started with NovaService, so after an ICC restart too. A bridge, the owner's own included, only ever runs on the
 * network it was started on ([check]).
 *
 * It connects once the car's network has settled ([Settle]) and moves with it. After a start the screen joins its own Wi-Fi
 * first; about a minute later Android drops that again, as soon as the car's modem has shown that it reaches the internet,
 * and everything goes through the modem. A bridge made in that first minute always died (seen on a car: every start, from
 * one address for 47 s, then from another).
 *
 * A network is a Wi-Fi by its name, or no Wi-Fi of the ICC's own. A hotspot for wireless CarPlay takes the ICC off
 * its Wi-Fi, on every drive; it then goes out through the car's modem, which can be on the owner's Wi-Fi by itself and
 * reaches the same computer (seen on a car, 2026-12-29). So the address of the last bridge that worked is tried there too.
 *
 * A Wi-Fi is known by its name only, nothing is known about the modem's network, and the computer isn't checked: whoever
 * answers at that address gets the car's shell. That is why it never switches itself on.
 */
object ReverseAuto {
    private const val PREFS = "reverse_bridge"
    /** The older "auto" isn't read: Driftwood switched it on by itself after a first connection, and it can't be told from the
     *  owner's own choice. So after that update it is off, also for an owner who had wanted it, until switched on here. */
    private const val AUTO = "autoByOwner"
    private const val TYPED = "typed"
    /** The last address that worked, on any network: the one tried without a Wi-Fi. */
    private const val LAST = "last"
    /** How often the network is looked at while this is on: its name lags the network, and not every change is reported. */
    private const val LOOK_MS = 15_000L
    /** The Wi-Fi's name can lag a change by a moment: whether a bridge has to end is looked at this long after one. */
    private const val CHECK_MS = 2_000L
    /** The network is asked about here, never on the main thread. */
    private val worker by lazy { Handler(HandlerThread("reverse-auto").apply { start() }.looper) }
    /** [startedOn] and the bridge's start or end belong together. */
    private val lock = Any()
    private var callbacks: List<ConnectivityManager.NetworkCallback> = emptyList()
    private var look: Runnable? = null

    /** Pure: the key an address is saved under for a Wi-Fi name (null: not on a named Wi-Fi). */
    fun key(ssid: String?): String = "addr:" + (ssid ?: "")

    /** Pure: "host" or "host:port" -> host and port (7001 when none), or null when there is no host. */
    fun parse(address: String): Pair<String, Int>? {
        val a = address.trim()
        val host = a.substringBeforeLast(':', a).takeIf { a.contains(':') } ?: a
        val port = if (a.contains(':')) a.substringAfterLast(':').toIntOrNull() ?: return null else 7001
        return host.takeIf { it.isNotBlank() && port in 1..65535 }?.let { it to port }
    }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun saved(c: Context, ssid: String?): String? = prefs(c).getString(key(ssid), null)
    /** The address last typed in Settings, so leaving the page doesn't lose it. Only fills the box: never connected to by itself. */
    fun typed(c: Context): String? = prefs(c).getString(TYPED, null)
    fun setTyped(c: Context, address: String) = prefs(c).edit().putString(TYPED, address).apply()
    /** Pure: what the address box starts with: the address that worked on this Wi-Fi, else the one last typed, else [example]. */
    fun shown(saved: String?, typed: String?, example: String): String = saved ?: typed?.takeIf { it.isNotBlank() } ?: example
    fun savedAll(c: Context): Map<String, String> =
        prefs(c).all.filterKeys { it.startsWith("addr:") && it.length > 5 }.map { (k, v) -> k.removePrefix("addr:") to v.toString() }.toMap()
    /** Forgets the address of [ssid], also as the last one that worked, and ends a bridge running to it. */
    fun forget(c: Context, ssid: String) {
        val address = saved(c, ssid)
        prefs(c).edit().remove(key(ssid)).apply { if (address != null && prefs(c).getString(LAST, null) == address) remove(LAST) }.apply()
        if (address != null && LocalAdb.reverseTarget == address) LocalAdb.stopReverse()
    }
    fun enabled(c: Context): Boolean = prefs(c).getBoolean(AUTO, false)
    /** It was on before that update and hasn't been switched here since: Settings says why it is off now. */
    fun offSinceUpdate(c: Context): Boolean = prefs(c).run { getBoolean("auto", false) && !contains(AUTO) }
    fun setEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean(AUTO, on).apply()
        if (on) resume(c) else synchronized(lock) { if (LocalAdb.reverseAuto) LocalAdb.stopReverse() }
    }

    /** The owner's own bridge to [address] carried an adb session on the Wi-Fi [ssid] (null: none): remember it there, and as the last one. */
    private fun remember(c: Context, ssid: String?, address: String) =
        prefs(c).edit().putString(LAST, address).apply { if (ssid != null) putString(key(ssid), address) }.apply()

    /** Pure: the address to connect to by itself: the Wi-Fi's own; without a Wi-Fi the last one that worked; on any other Wi-Fi none. */
    fun choose(ssid: String?, here: String?, saved: (String) -> String?, last: String?): String? = when {
        ssid != null -> saved(ssid)
        here == null -> last
        else -> null                                  // a Wi-Fi whose name is hidden from us
    }

    /** The last address that worked; before this was kept: the only one saved, if there is just one. */
    private fun last(c: Context): String? = prefs(c).getString(LAST, null) ?: savedAll(c).values.distinct().singleOrNull()

    /** Where the running bridge was started ([Wifi.here]; null: not on Wi-Fi, e.g. the car's modem or a phone's Bluetooth network). */
    @Volatile private var startedOn: String? = null

    /** Pure: whether a bridge started on [startedOn] may run where the car is [now]: only on that same network. */
    fun mayRun(startedOn: String?, now: String?): Boolean = startedOn == now

    /** The network a bridge of its own was started over ([Net.way]). */
    @Volatile private var startedOver: String? = null

    /** The car's network at one look. [here]: its Wi-Fi ([Wifi.here]); [way]: what everything goes out over, null: nothing; [changing]: it won't stay so. */
    data class Net(val here: String?, val way: String?, val changing: Boolean)

    /**
     * Pure: when the network has settled: the [Net.way] the same for [QUIET_MS], and nothing about to change it, which is waited
     * for at most [CHANGING_MS] (a modem that never gets online stays "about to" for good).
     */
    class Settle {
        private var way: String? = null
        private var since: Long? = null
        private var changingSince: Long? = null

        /** How long until it has, going by [net] at [now]; 0: it has. */
        fun waitMs(net: Net, now: Long): Long {
            if (since == null || way != net.way) { way = net.way; since = now }
            changingSince = if (net.changing) changingSince ?: now else null
            return maxOf(0L, since!! + QUIET_MS - now, changingSince?.let { it + CHANGING_MS - now } ?: 0L)
        }

        companion object { const val QUIET_MS = 5_000L; const val CHANGING_MS = 75_000L }
    }
    private val settle = Settle()

    /**
     * Pure: whether the network is about to change. Android prefers a wired network, the car's modem here, once that is online:
     * over Wi-Fi while there is a modem ([wired]), it will; over the modem with the Wi-Fi still there ([here]), the Wi-Fi goes in
     * a moment. Over a Wi-Fi without its name, the name comes.
     */
    fun changing(overWifi: Boolean, here: String?, wired: Boolean): Boolean = if (overWifi) wired || here == null else wired && here != null

    private fun net(c: Context): Net {
        val here = Wifi.here(c)
        val cm = c.getSystemService(ConnectivityManager::class.java) ?: return Net(here, null, false)
        val active = cm.activeNetwork
        val address = active?.let { cm.getLinkProperties(it) }?.linkAddresses?.map { it.address }?.filterIsInstance<java.net.Inet4Address>()?.joinToString { it.hostAddress.orEmpty() }
        val overWifi = active?.let { cm.getNetworkCapabilities(it) }?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        @Suppress("DEPRECATION")
        val wired = cm.allNetworks.any { n -> cm.getNetworkCapabilities(n)?.let {
            it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) } == true }
        return Net(here, active?.let { "$it $address" }, changing(overWifi, here, wired))
    }

    /** Starts the bridge to [address] (the switch) and remembers it once an adb session came over it. */
    fun startManual(c: Context, address: String): Boolean {
        val (h, port) = parse(address) ?: return false
        val app = c.applicationContext
        val ssid = Wifi.current(app)
        val here = Wifi.here(app)
        var saved = false
        synchronized(lock) {
            startedOn = here
            LocalAdb.startReverse(h, port, minutes = 30, here = { mayRun(here, Wifi.here(app)) }, onConnected = {
                if (!saved && Wifi.current(app) == ssid) { saved = true; remember(app, ssid, "$h:$port") }
            })
        }
        return true
    }

    /** Ends a bridge (the owner's own too) once the car isn't on the network it was started on. */
    private fun check(c: Context): Unit = synchronized(lock) {
        if (LocalAdb.reverseRunning && !mayRun(startedOn, Wifi.here(c))) LocalAdb.stopReverse()
    }

    /** Watches the network from now on (NovaService). */
    @Synchronized fun start(context: Context) {
        if (callbacks.isNotEmpty()) return
        val app = context.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        val now = Runnable { settled(app) }
        val end = Runnable { check(app); settled(app) }
        fun changed() {
            worker.removeCallbacks(now); worker.post(now)
            worker.removeCallbacks(end); worker.postDelayed(end, CHECK_MS)
        }
        // one for every network that comes and goes, one for the one in use
        fun watch() = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = changed()
            override fun onLost(network: Network) = changed()
            override fun onLinkPropertiesChanged(network: Network, p: LinkProperties) = changed()
        }
        val any = watch(); val used = watch()
        callbacks = listOf(any, used)
        runCatching { cm.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), any) }
        runCatching { cm.registerDefaultNetworkCallback(used) }
        look = object : Runnable {
            override fun run() { check(app); settled(app); worker.postDelayed(this, LOOK_MS) }
        }.also { worker.postDelayed(it, 5000) }
    }

    @Synchronized fun stop(context: Context) {
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
        callbacks.forEach { cb -> runCatching { cm?.unregisterNetworkCallback(cb) } }
        callbacks = emptyList()
        worker.removeCallbacksAndMessages(null); look = null
    }

    /** Developer options just went on (RemoteAccess). */
    fun resume(c: Context) { val app = c.applicationContext; worker.post { settled(app) } }

    /** With reconnecting on: [tryStart] once the network has settled. On [worker]. */
    private fun settled(c: Context) {
        if (!enabled(c) || !org.oceanlive.nova.ui.DevMode.on(c)) return
        worker.removeCallbacksAndMessages(AGAIN)
        val net = net(c)
        val wait = settle.waitMs(net, SystemClock.elapsedRealtime())
        if (wait > 0) worker.postAtTime({ settled(c) }, AGAIN, SystemClock.uptimeMillis() + wait) else tryStart(c, net)
    }
    private val AGAIN = Any()

    /** Pure: whether a running bridge stays as it is: the owner's own always, one of its own to the same [address] on the same network. */
    fun stays(auto: Boolean, target: String, address: String, startedOver: String?, way: String?): Boolean =
        !auto || (target == address && startedOver == way)

    /**
     * With reconnecting on, where the car has an address ([choose]): run the bridge there until it leaves or this is switched off.
     * On a new network it dials again at once; the car's own end of it stays (AdbdKeeper).
     */
    private fun tryStart(c: Context, net: Net): Unit = synchronized(lock) {
        val here = net.here
        val address = choose(Wifi.current(c), here, { saved(c, it) }, last(c)) ?: return
        if (LocalAdb.reverseRunning && stays(LocalAdb.reverseAuto, LocalAdb.reverseTarget, address, startedOver, net.way)) return
        val (h, port) = parse(address) ?: return
        startedOn = here; startedOver = net.way
        DriveLog.add("reverse bridge: connecting over ${if (here != null) "Wi-Fi" else "the car's modem"}")
        LocalAdb.startReverse(h, port, minutes = LocalAdb.NO_LIMIT, auto = true, here = { mayRun(here, Wifi.here(c)) })
    }
}
