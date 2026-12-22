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
    data class Network(val ssid: String, val security: Security, val level: Int) {   // level 0..4
        /** Two networks of one name with different locks are two networks (an open copy of your home's isn't your home's). */
        val key: String get() = "$security|$ssid"
    }

    private fun wm(c: Context) = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    fun available(c: Context) = wm(c) != null
    fun isOn(c: Context) = wm(c)?.isWifiEnabled == true

    /** Blocking (the ADB fallback): call off the main thread. */
    fun setOn(c: Context, on: Boolean) {
        val ok = runCatching { wm(c)?.setWifiEnabled(on) == true }.getOrDefault(false)
        if (!ok) runCatching { LocalAdb.exec("svc wifi ${if (on) "enable" else "disable"}", 15_000) }
    }

    fun scan(c: Context) { runCatching { wm(c)?.startScan() } }

    /** The networks in range, strongest first, one per name and lock. */
    fun networks(c: Context): List<Network> = runCatching {
        distinct(wm(c)!!.scanResults.filter { it.SSID.isNotBlank() }
            .map { Network(it.SSID, security(it.capabilities), WifiManager.calculateSignalLevel(it.level, 5)) })
    }.getOrDefault(emptyList())

    /** Pure: [found] (one per access point) as the list to show: the strongest of each name and lock, strongest first. */
    fun distinct(found: List<Network>): List<Network> =
        found.groupBy { it.key }.map { (_, same) -> same.maxBy { it.level } }.sortedByDescending { it.level }

    /** The network it's on now, or null. */
    fun current(c: Context): String? = runCatching {
        val info = wm(c)!!.connectionInfo
        if (info == null || info.networkId == -1) null else unquote(info.ssid)
    }.getOrNull()?.takeUnless { it.isBlank() || it == "<unknown ssid>" }

    /** The lock of the network it's on now, or null (not known). */
    fun currentSecurity(c: Context): Security? = runCatching {
        val id = wm(c)!!.connectionInfo.networkId
        wm(c)!!.configuredNetworks.firstOrNull { it.networkId == id }?.let { lockOf(it) }
    }.getOrNull()

    /** Whether it is really on [ssid] now: joined, with an address (not only trying). */
    fun joined(c: Context, ssid: String): Boolean = runCatching {
        val info = wm(c)!!.connectionInfo
        unquote(info.ssid) == ssid && info.supplicantState == android.net.wifi.SupplicantState.COMPLETED && info.ipAddress != 0
    }.getOrDefault(false)

    private fun lockOf(w: WifiConfiguration): Security = when {
        w.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.WPA_PSK) || w.preSharedKey != null -> Security.WPA
        w.wepKeys?.any { it != null } == true -> Security.WEP
        w.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.NONE) || w.allowedKeyManagement.isEmpty -> Security.OPEN
        else -> Security.WPA                                 // a company login and the like: protected
    }

    /** Pure: joining an open network [wanted] while one of the same name with a password is saved ([saved]: name, lock). */
    fun openTwin(wanted: Network, saved: List<Pair<String, Security>>): Boolean =
        wanted.security == Security.OPEN && saved.any { (ssid, lock) -> ssid == wanted.ssid && lock != Security.OPEN }

    const val OPEN_TWIN = "Careful: your saved network with this name has a password, and this one is open. Anyone can make one " +
        "with that name. Tap Connect again only if you're sure it's yours."

    /**
     * Joins [n] (replacing a saved one of the same name and lock). Returns null when Android accepted it, else why not;
     * [OPEN_TWIN] when it is the open copy of a protected network saved here, until asked again with [sure].
     */
    fun connect(c: Context, n: Network, password: String, sure: Boolean = false): String? {
        val w = wm(c) ?: return "This screen has no Wi-Fi."
        if (n.security != Security.OPEN && password.isEmpty()) return "Enter the password."
        if (n.security == Security.WPA && password.length < 8) return "Wi-Fi passwords are at least 8 characters."
        val saved = runCatching { w.configuredNetworks }.getOrNull().orEmpty()
        if (!sure && openTwin(n, saved.map { unquote(it.SSID) to lockOf(it) })) return OPEN_TWIN
        runCatching { saved.filter { unquote(it.SSID) == n.ssid && lockOf(it) == n.security }.forEach { w.removeNetwork(it.networkId) } }
        val conf = WifiConfiguration().apply {
            SSID = quote(n.ssid)
            when (n.security) {
                Security.OPEN -> allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                Security.WEP -> { allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE); wepKeys[0] = quote(password); wepTxKeyIndex = 0 }
                Security.WPA -> preSharedKey = quote(password)
            }
        }
        val id = w.addNetwork(conf)
        if (id == -1) return "Android didn't take that network."
        w.enableNetwork(id, true)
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
