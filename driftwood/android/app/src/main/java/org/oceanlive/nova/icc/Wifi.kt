package org.oceanlive.nova.icc

import android.content.Context
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager

/**
 * Wi-Fi on the ICC, for a phone's hotspot or a home network (Settings, Wi-Fi). Android 8.1 still lets an app switch
 * Wi-Fi and add networks itself; the car's ADB is the fallback for switching it on.
 */
@Suppress("DEPRECATION")
object Wifi {
    enum class Security { OPEN, WEP, WPA }
    data class Network(val ssid: String, val security: Security, val level: Int)   // level 0..4

    private fun wm(c: Context) = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    fun available(c: Context) = wm(c) != null
    fun isOn(c: Context) = wm(c)?.isWifiEnabled == true

    /** Blocking (the ADB fallback): call off the main thread. */
    fun setOn(c: Context, on: Boolean) {
        val ok = runCatching { wm(c)?.setWifiEnabled(on) == true }.getOrDefault(false)
        if (!ok) runCatching { LocalAdb.exec("svc wifi ${if (on) "enable" else "disable"}", 15_000) }
    }

    fun scan(c: Context) { runCatching { wm(c)?.startScan() } }

    /** The networks in range, strongest first, one per name. */
    fun networks(c: Context): List<Network> = runCatching {
        wm(c)!!.scanResults.filter { it.SSID.isNotBlank() }
            .map { Network(it.SSID, security(it.capabilities), WifiManager.calculateSignalLevel(it.level, 5)) }
            .groupBy { it.ssid }.map { (_, same) -> same.maxBy { it.level } }
            .sortedByDescending { it.level }
    }.getOrDefault(emptyList())

    /** The network it's on now, or null. */
    fun current(c: Context): String? = runCatching {
        val info = wm(c)!!.connectionInfo
        if (info == null || info.networkId == -1) null else unquote(info.ssid)
    }.getOrNull()?.takeUnless { it.isBlank() || it == "<unknown ssid>" }

    /**
     * Which Wi-Fi this is, for something that may only run on the one it was started on: the name, "id:<n>" (Android's
     * own number for the saved network) when the name is hidden from us, or null when not on Wi-Fi.
     */
    fun here(c: Context): String? = current(c) ?: runCatching {
        wm(c)!!.connectionInfo?.networkId?.takeIf { it != -1 }?.let { "id:$it" }
    }.getOrNull()

    /**
     * Joins [n] (replacing one of the same name saved by Driftwood). One saved elsewhere (Android's Wi-Fi settings, the
     * car's own set-up) can't be changed by another app: that one is used as it is. Returns null when Android accepted it.
     */
    fun connect(c: Context, n: Network, password: String): String? {
        val w = wm(c) ?: return "This screen has no Wi-Fi."
        if (n.security != Security.OPEN && password.isEmpty()) return "Enter the password."
        if (n.security == Security.WPA && password.length < 8) return "Wi-Fi passwords are at least 8 characters."
        val old = runCatching { w.configuredNetworks?.filter { unquote(it.SSID) == n.ssid } }.getOrNull().orEmpty().map { it.networkId }
        val conf = WifiConfiguration().apply {
            SSID = quote(n.ssid)
            when (n.security) {
                Security.OPEN -> allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                Security.WEP -> { allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE); wepKeys[0] = quote(password); wepTxKeyIndex = 0 }
                Security.WPA -> preSharedKey = quote(password)
            }
        }
        // The new one first: a working network is only dropped once Android has taken its replacement (for the same name
        // and lock Android updates the saved one and answers with its number).
        val added = w.addNetwork(conf)
        val id = if (added != -1) added else old.firstOrNull() ?: return "Android didn't take that network."
        if (added != -1) old.filter { it != added }.forEach { runCatching { w.removeNetwork(it) } }
        if (!w.enableNetwork(id, true)) return "Android didn't take that network."
        w.reconnect()
        return null
    }

    /** Pure: the kind of lock from a scan result's capabilities ("[WPA2-PSK-CCMP][ESS]"). */
    fun security(capabilities: String?): Security {
        val c = capabilities.orEmpty().uppercase()
        return when { c.contains("WEP") -> Security.WEP; c.contains("WPA") || c.contains("PSK") || c.contains("SAE") -> Security.WPA; else -> Security.OPEN }
    }

    /** Pure: a name the way Android's network settings want it (in quotes). */
    fun quote(s: String) = "\"" + s + "\""
    fun unquote(s: String?) = s.orEmpty().removeSurrounding("\"")
}
