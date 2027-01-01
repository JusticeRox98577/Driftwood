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

    /** Null also where asking for it fails (the picture tests' stand-in for Android has none and throws). */
    private fun wm(c: Context) = runCatching { c.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager }.getOrNull()

    fun available(c: Context) = wm(c) != null
    fun isOn(c: Context) = wm(c)?.isWifiEnabled == true

    /** Blocking (the ADB fallback): call off the main thread. */
    fun setOn(c: Context, on: Boolean) {
        val ok = runCatching { wm(c)?.setWifiEnabled(on) == true }.getOrDefault(false)
        if (!ok) runCatching { LocalAdb.exec("svc wifi ${if (on) "enable" else "disable"}", 15_000) }
    }

    /** Why Android lists no networks, whatever is in range: an app only sees them with the location permission and location switched on. */
    enum class Blind { PERMISSION, LOCATION_OFF }
    fun blind(c: Context): Blind? = when {
        c.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED -> Blind.PERMISSION
        runCatching { android.provider.Settings.Secure.getInt(c.contentResolver, android.provider.Settings.Secure.LOCATION_MODE) }.getOrDefault(3) == 0 -> Blind.LOCATION_OFF
        else -> null
    }

    /** Android's own question for it; the answer shows in [blind]. */
    fun askToSee(c: Context) {
        var x: Context? = c
        while (x is android.content.ContextWrapper && x !is android.app.Activity) x = x.baseContext
        runCatching { (x as? android.app.Activity)?.requestPermissions(arrayOf(android.Manifest.permission.ACCESS_COARSE_LOCATION, android.Manifest.permission.ACCESS_FINE_LOCATION), 71) }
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

    /**
     * Which Wi-Fi this is, for something that may only run on the one it was started on: the name, "id:<n>" (Android's
     * own number for the saved network) when the name is hidden from us, or null when not on Wi-Fi.
     */
    fun here(c: Context): String? = current(c) ?: runCatching {
        wm(c)!!.connectionInfo?.networkId?.takeIf { it != -1 }?.let { "id:$it" }
    }.getOrNull()

    /** The network it's on now: its name (null: hidden from us), its frequency in MHz and its speed in Mbps (null: not told). */
    data class Link(val ssid: String?, val mhz: Int?, val mbps: Int?)
    fun link(c: Context): Link? = runCatching {
        wm(c)!!.connectionInfo?.takeIf { it.networkId != -1 }?.let { i -> Link(current(c), i.frequency.takeIf { it > 0 }, i.linkSpeed.takeIf { it > 0 }) }
    }.getOrNull()

    /** Pure: the band of a frequency in MHz. */
    fun band(mhz: Int?): String? = when (mhz) { in 2400..2500 -> "2.4GHz"; in 4900..5899 -> "5GHz"; in 5925..7125 -> "6GHz"; else -> null }

    /**
     * Whether this screen is a hotspot itself now. Then Android lets no app switch Wi-Fi on, but the car's ADB, asked next by
     * [setOn], may: that ends the hotspot. Hidden in Android 8.1's API; null where it can't be asked.
     */
    fun hotspot(c: Context): Boolean? = runCatching { WifiManager::class.java.getMethod("isWifiApEnabled").invoke(wm(c)!!) as Boolean }.getOrNull()
    fun hotspotOn(c: Context): Boolean = hotspot(c) == true

    /** Pure: what stands for Wi-Fi while that is off: the chip may be the car's hotspot then. */
    fun offWords(hotspot: Boolean): String = if (hotspot) "Hotspot on" else "Off"

    /**
     * Switches the hotspot as the car's own screen does, with ConnectivityManager's start and stopTethering. Android 8.1
     * allows that to whoever may change its settings: the shell user may, so it goes over the car's ADB. It starts with the
     * name and password the car has for it, which are neither read nor shown here. False: not taken. Blocking.
     */
    fun setHotspot(on: Boolean): Boolean {
        val answer = runCatching { LocalAdb.exec(hotspotCommand(on, hotspotCall(on)), 15_000) }.getOrElse { it.message.orEmpty() }
        return hotspotTaken(answer).also { DriveLog.add("hotspot ${if (on) "on" else "off"}: " + if (it) "asked" else "not taken: ${answer.trim().take(200)}") }
    }

    /** The number of the call in this Android's own list. Throws where it has none. */
    private fun hotspotCall(on: Boolean): Int = Class.forName("android.net.IConnectivityManager\$Stub")
        .getDeclaredField(if (on) "TRANSACTION_startTethering" else "TRANSACTION_stopTethering").apply { isAccessible = true }.getInt(null)

    /** Pure: kind 0 is Wi-Fi; starting also takes who to tell (nobody) and whether to show a provider's page (no). */
    internal fun hotspotCommand(on: Boolean, call: Int): String =
        "service call connectivity $call i32 0 ${if (on) "i32 0 i32 0 " else ""}s16 com.android.shell 2>&1"

    /** Pure: whether Android took it: its answer starts with 0, an error with another number. */
    internal fun hotspotTaken(answer: String): Boolean = Regex("""Parcel\(\s*(0x[0-9a-f]+:\s*)?00000000\b""").containsMatchIn(answer)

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
     * Joins [n] (replacing one of the same name and lock saved by Driftwood). One saved elsewhere (Android's Wi-Fi
     * settings, the car's own set-up) can't be changed by another app: that one is used as it is. Returns null when
     * Android accepted it, else why not; [OPEN_TWIN] when it is the open copy of a protected network saved here, until
     * asked again with [sure].
     */
    fun connect(c: Context, n: Network, password: String, sure: Boolean = false): String? {
        val w = wm(c) ?: return "This screen has no Wi-Fi."
        if (n.security != Security.OPEN && password.isEmpty()) return "Enter the password."
        if (n.security == Security.WPA && password.length < 8) return "Wi-Fi passwords are at least 8 characters."
        val saved = runCatching { w.configuredNetworks }.getOrNull().orEmpty().filter { unquote(it.SSID) == n.ssid }
        if (!sure && openTwin(n, saved.map { unquote(it.SSID) to lockOf(it) })) return OPEN_TWIN
        val old = saved.filter { lockOf(it) == n.security }.map { it.networkId }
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
