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
 * worked for each Wi-Fi network (by name), and when the car is on one of those networks it connects by itself, for
 * [AUTO_MINUTES] or until the Wi-Fi goes. Settings, Developer, "Reconnect automatically": off until the owner switches it
 * on, and only while Developer options is on. Started with NovaService, so after an ICC restart too.
 *
 * A Wi-Fi is known by its name only, and the computer isn't checked: whoever makes a Wi-Fi with that name and answers at
 * that address gets the car's shell. That is why it never switches itself on and stops by itself.
 */
object ReverseAuto {
    private const val PREFS = "reverse_bridge"
    /** The older "auto" isn't read: Driftwood switched it on by itself after a first connection, and it can't be told from the
     *  owner's own choice. So after that update it is off, also for an owner who had wanted it, until switched on here. */
    private const val AUTO = "autoByOwner"
    /** How long an automatic connection may run before it stops by itself (it starts again on the next Wi-Fi connect). */
    const val AUTO_MINUTES = 120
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
    fun forget(c: Context, ssid: String) = prefs(c).edit().remove(key(ssid)).apply()
    fun enabled(c: Context): Boolean = prefs(c).getBoolean(AUTO, false)
    /** It was on before that update and hasn't been switched here since: Settings says why it is off now. */
    fun offSinceUpdate(c: Context): Boolean = prefs(c).run { getBoolean("auto", false) && !contains(AUTO) }
    fun setEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean(AUTO, on).apply()
        if (on) tryStart(c.applicationContext) else if (LocalAdb.reverseAuto) LocalAdb.stopReverse()
    }

    /** A connection worked: remember the address for this Wi-Fi. */
    fun remember(c: Context, address: String) { prefs(c).edit().putString(key(Wifi.current(c)), address).apply() }

    /** Starts the bridge to [address] (the switch) and remembers it once the computer answers. */
    fun startManual(c: Context, address: String): Boolean {
        val (h, port) = parse(address) ?: return false
        val app = c.applicationContext
        var saved = false
        LocalAdb.startReverse(h, port, minutes = 30, onConnected = { if (!saved) { saved = true; remember(app, "$h:$port") } })
        return true
    }

    /** Watches Wi-Fi from now on (NovaService). */
    fun start(context: Context) {
        if (callback != null) return
        val app = context.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        callback = object : ConnectivityManager.NetworkCallback() {
            // the network's name can lag the network itself by a moment
            override fun onAvailable(network: Network) { main.postDelayed({ tryStart(app) }, 3000) }
            override fun onLost(network: Network) {
                main.postDelayed({ if (LocalAdb.reverseAuto && Wifi.current(app) == null) LocalAdb.stopReverse() }, 2000)
            }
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

    /** On a Wi-Fi with a saved address and reconnecting on: run the bridge there (for [AUTO_MINUTES]), else leave it. */
    fun tryStart(c: Context) {
        if (!enabled(c) || !org.oceanlive.nova.ui.DevMode.on(c)) return
        val ssid = Wifi.current(c) ?: return
        val address = saved(c, ssid) ?: return
        if (LocalAdb.reverseRunning && (!LocalAdb.reverseAuto || LocalAdb.reverseTarget == address)) return   // already, or the owner's own
        val (h, port) = parse(address) ?: return
        LocalAdb.startReverse(h, port, minutes = AUTO_MINUTES, auto = true, onConnected = { remember(c, address) })
    }
}
