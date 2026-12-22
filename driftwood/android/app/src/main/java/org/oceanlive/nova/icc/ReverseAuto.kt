package org.oceanlive.nova.icc

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper

/**
 * The reverse bridge (LocalAdb.startReverse) without typing the address again: Nova remembers the last address that
 * worked for each Wi-Fi network (by name), and when the car is on one of those networks it connects by itself and
 * keeps retrying until the Wi-Fi goes. Settings, Developer, "Reconnect automatically": off until the owner switches it
 * on (the computer isn't checked, so it's never switched on for them). Started with NovaService, so after an ICC
 * restart too. A bridge, the owner's own included, only ever runs on the Wi-Fi it was started on ([check]).
 */
object ReverseAuto {
    private const val PREFS = "reverse_bridge"
    private const val AUTO = "auto"
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var callback: ConnectivityManager.NetworkCallback? = null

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
    fun savedAll(c: Context): Map<String, String> =
        prefs(c).all.filterKeys { it.startsWith("addr:") && it.length > 5 }.map { (k, v) -> k.removePrefix("addr:") to v.toString() }.toMap()
    /** Forgets the address of [ssid], and ends a bridge running to it. */
    fun forget(c: Context, ssid: String) {
        val address = saved(c, ssid)
        prefs(c).edit().remove(key(ssid)).apply()
        if (address != null && LocalAdb.reverseTarget == address) LocalAdb.stopReverse()
    }
    fun enabled(c: Context): Boolean = prefs(c).getBoolean(AUTO, false)
    fun setEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean(AUTO, on).apply()
        if (on) tryStart(c.applicationContext) else if (LocalAdb.reverseAuto) LocalAdb.stopReverse()
    }

    /** The owner's own bridge to [address] carried an adb session on the Wi-Fi [ssid]: remember it for that Wi-Fi. */
    private fun remember(c: Context, ssid: String, address: String) = prefs(c).edit().putString(key(ssid), address).apply()

    /** Where the running bridge was started ([Wifi.here]; null: not on Wi-Fi, e.g. a phone's Bluetooth network). */
    @Volatile private var startedOn: String? = null

    /** Pure: whether a bridge started on [startedOn] may run where the car is [now]: only on that same network. */
    fun mayRun(startedOn: String?, now: String?): Boolean = startedOn == now

    /** Starts the bridge to [address] (the switch) and remembers it once an adb session came over it. */
    fun startManual(c: Context, address: String): Boolean {
        val (h, port) = parse(address) ?: return false
        val app = c.applicationContext
        val ssid = Wifi.current(app)
        val here = Wifi.here(app)
        startedOn = here
        var saved = false
        LocalAdb.startReverse(h, port, minutes = 30, here = { mayRun(here, Wifi.here(app)) }, onConnected = {
            if (!saved && ssid != null && Wifi.current(app) == ssid) { saved = true; remember(app, ssid, "$h:$port") }
        })
        return true
    }

    /** Ends a bridge (the owner's own too) once the car isn't on the network it was started on. */
    private fun check(c: Context) {
        if (LocalAdb.reverseRunning && !mayRun(startedOn, Wifi.here(c))) LocalAdb.stopReverse()
    }

    /** Watches Wi-Fi from now on (NovaService). */
    fun start(context: Context) {
        if (callback != null) return
        val app = context.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        callback = object : ConnectivityManager.NetworkCallback() {
            // the network's name can lag the network itself by a moment
            override fun onAvailable(network: Network) { main.postDelayed({ check(app); tryStart(app) }, 3000) }
            override fun onLost(network: Network) { main.postDelayed({ check(app) }, 2000) }
        }
        runCatching {
            cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback!!)
        }
        main.postDelayed({ tryStart(app) }, 5000)
    }

    fun stop(context: Context) {
        callback?.let { cb -> runCatching { context.applicationContext.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } }
        callback = null
    }

    /** On a Wi-Fi with a saved address and reconnecting on: run the bridge there (no time limit), else leave it. */
    fun tryStart(c: Context) {
        if (!enabled(c)) return
        val ssid = Wifi.current(c) ?: return
        val address = saved(c, ssid) ?: return
        if (LocalAdb.reverseRunning && (!LocalAdb.reverseAuto || LocalAdb.reverseTarget == address)) return   // already, or the owner's own
        val (h, port) = parse(address) ?: return
        startedOn = ssid
        LocalAdb.startReverse(h, port, minutes = null, auto = true, here = { mayRun(ssid, Wifi.here(c)) })
    }
}
