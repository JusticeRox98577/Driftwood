package org.oceanlive.nova.icc

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * A network over Bluetooth for the reverse bridge, for when the car's Wi-Fi won't join anything. A computer or
 * phone shares a network over Bluetooth (a Mac: Internet Sharing to "Bluetooth PAN"; Android: Bluetooth
 * tethering), the car joins it as a client (PAN user), gets an address on a bt-pan/bnep interface, and the
 * reverse bridge connects out to the sharing side, which is the gateway of that interface.
 *
 * Joining is Android's hidden BluetoothPan.connect (8.1 needs only Bluetooth admin, which Nova has), reached by
 * reflection; if that's refused, Android's Bluetooth settings (the device's "Internet access" switch) do the same.
 */
@SuppressLint("MissingPermission")
object BtNetwork {
    const val PAN = 5                          // BluetoothProfile.PAN (hidden)

    data class Paired(val address: String, val name: String)
    data class Link(val iface: String, val address: String, val gateway: String)

    private val adapter: BluetoothAdapter? get() = runCatching { BluetoothAdapter.getDefaultAdapter() }.getOrNull()
    @Volatile private var pan: BluetoothProfile? = null

    fun available() = adapter != null
    fun isOn() = runCatching { adapter?.isEnabled == true }.getOrDefault(false)

    /** Returns a message when it couldn't ask Android to switch Bluetooth on. */
    fun turnOn(): String? {
        val a = adapter ?: return "This screen has no Bluetooth for Android."
        if (a.isEnabled) return null
        return if (runCatching { a.enable() }.getOrDefault(false)) null
        else "Android didn't switch Bluetooth on. Use Bluetooth settings."
    }

    /** Asks for the hidden PAN profile; call once the screen opens (the answer comes back on its own). */
    fun start(context: Context) {
        val a = adapter ?: return
        if (pan != null) return
        runCatching {
            a.getProfileProxy(context.applicationContext, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { if (profile == PAN) pan = proxy }
                override fun onServiceDisconnected(profile: Int) { if (profile == PAN) pan = null }
            }, PAN)
        }
    }

    /** Whether Android on this car offers the network profile at all (null: not known yet). */
    fun panSupported(): Boolean? = if (pan != null) true else null

    fun paired(): List<Paired> = runCatching {
        adapter!!.bondedDevices.orEmpty().map { Paired(it.address, it.name ?: it.address) }.sortedBy { it.name.lowercase() }
    }.getOrDefault(emptyList())

    /** Joins the network [address] shares. Returns null when Android accepted the request. */
    fun join(address: String): String? {
        val a = adapter ?: return "This screen has no Bluetooth for Android."
        if (!a.isEnabled) return "Switch Bluetooth on first."
        val p = pan ?: return "Android's Bluetooth network service isn't ready. Try again in a few seconds, or use Bluetooth settings."
        val d: BluetoothDevice = runCatching { a.getRemoteDevice(address) }.getOrNull() ?: return "Unknown device."
        return runCatching { p.javaClass.getMethod("connect", BluetoothDevice::class.java).invoke(p, d) as Boolean }
            .fold({ if (it) null else "Android refused. Use Bluetooth settings: the device's gear, then Internet access." },
                { "Android refused (${it.cause?.javaClass?.simpleName ?: it.javaClass.simpleName}). Use Bluetooth settings." })
    }

    fun leave(address: String) {
        val p = pan ?: return
        runCatching { p.javaClass.getMethod("disconnect", BluetoothDevice::class.java).invoke(p, adapter!!.getRemoteDevice(address)) }
    }

    /** Addresses of the devices the car is on a Bluetooth network with now. */
    fun joined(): Set<String> = runCatching { pan!!.connectedDevices.map { it.address }.toSet() }.getOrDefault(emptySet())

    /** Android's Bluetooth settings (Fisker hides them); falls back to the car's ADB. */
    fun openSettings(context: Context) {
        val i = Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(i) }.isFailure)
            Thread { runCatching { LocalAdb.exec("am start -a android.settings.BLUETOOTH_SETTINGS", 15_000) } }.start()
    }

    /** The car's address on the Bluetooth network and the sharing side's (the gateway), or null if not on one. */
    fun link(): Link? {
        val ifaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }.getOrDefault(emptyList())
        val routes = runCatching { File("/proc/net/route").readText() }.getOrDefault("")
        for (ni in ifaces) {
            if (!isPanInterface(ni.name) || !runCatching { ni.isUp }.getOrDefault(false)) continue
            val ip = ni.inetAddresses.toList().filterIsInstance<Inet4Address>().firstOrNull()?.hostAddress ?: continue
            return Link(ni.name, ip, gatewayFor(routes, ni.name) ?: guessGateway(ip))
        }
        return null
    }

    /** Pure: Android names the Bluetooth network interface bt-pan (as the sharing side) or bnepN (as a client). */
    fun isPanInterface(name: String) = name == "bt-pan" || name.matches(Regex("bnep\\d+"))

    /**
     * Pure: the gateway of [iface] from /proc/net/route ("Iface Destination Gateway ..." with addresses in
     * little-endian hex), or null when it has no route through a gateway.
     */
    fun gatewayFor(routes: String, iface: String): String? = routes.lineSequence().drop(1)
        .map { it.trim().split(Regex("\\s+")) }
        .filter { it.size >= 3 && it[0] == iface && it[2] != "00000000" }
        .mapNotNull { hexToIp(it[2]) }
        .firstOrNull()

    /** Pure: "0102A8C0" -> "192.168.2.1". */
    fun hexToIp(hex: String): String? {
        if (hex.length != 8) return null
        val v = hex.toLongOrNull(16) ?: return null
        return listOf(v and 0xff, (v shr 8) and 0xff, (v shr 16) and 0xff, (v shr 24) and 0xff).joinToString(".")
    }

    /** Pure: without a route, the sharing side is usually .1 of the car's /24 (Mac 192.168.2.1, Android 192.168.44.1). */
    fun guessGateway(ip: String): String = ip.substringBeforeLast('.') + ".1"
}
