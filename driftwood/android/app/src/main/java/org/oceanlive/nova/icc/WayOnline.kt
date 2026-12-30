package org.oceanlive.nova.icc

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * Whether the screen is online without a Wi-Fi of its own. The Ocean's screen has two ways: its own Wi-Fi, and a cable to
 * the car's modem, which has a SIM and can join a Wi-Fi by itself. A hotspot for wireless CarPlay takes the screen off its
 * own Wi-Fi on every drive (seen on a car, 2026-12-29), and "not connected" alone then reads as "offline" while it isn't.
 */
object WayOnline {
    /** Under Wi-Fi, when that is on and joined to nothing, but the car's modem brings the internet. */
    const val THROUGH_CAR = "Online through the car"

    /** Pure: [there] a network Android uses, [wifi] over Wi-Fi, [works] Android got an answer over it. */
    fun throughCar(there: Boolean, wifi: Boolean, works: Boolean): Boolean = there && !wifi && works

    /** Pure: the words under a Wi-Fi switch that is on: the network's name with [named], else how it is online, else [none]. */
    fun words(network: String?, throughCar: Boolean, none: String, named: (String) -> String = { it }): String =
        network?.let(named) ?: if (throughCar) THROUGH_CAR else none

    /** Blocks shortly: it asks Android's service. */
    fun throughCar(c: Context): Boolean = runCatching {
        val cm = c.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        throughCar(caps != null, caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true, caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
    }.getOrDefault(false)
}
