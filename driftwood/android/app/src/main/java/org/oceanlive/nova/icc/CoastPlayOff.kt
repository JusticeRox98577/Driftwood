package org.oceanlive.nova.icc

import android.content.Context
import org.oceanlive.nova.Platform
import org.oceanlive.nova.car.Driving

/**
 * Turns CoastPlay off altogether, and on again: "pm hide" over the car's own ADB. Android then neither lists nor starts it, not when a
 * phone is plugged in either, and its data stays. Everything of Driftwood's that belongs to it goes with it: its key in the menu, the
 * floating swap button, and its updates ([CoastPlayInstall.hidden]). In Park only, from a tap.
 */
object CoastPlayOff {
    const val PARK = "Only in Park"
    const val NO_ADB = "Driftwood can't reach this car's ADB. Settings, Developer options, ADB says why"
    const val OFF = "CoastPlay is off on this car"
    const val ON = "CoastPlay is on again"

    /** Only on the car's own screen: that is where Driftwood has ADB. */
    fun offered(context: Context): Boolean = Platform.get(context) == Platform.ICC

    /** Pure: the one command for [pkg]; null: not one of CoastPlay's names. */
    fun command(pkg: String, off: Boolean): String? = if (pkg in CoastPlaySwap.PACKAGES) "pm ${if (off) "hide" else "unhide"} $pkg" else null

    /** Pure: what to say. [hidden]: what Android says of it afterwards, which alone counts; [answer]: the command's own words. */
    fun said(off: Boolean, hidden: Boolean, answer: String): String = when {
        hidden == off -> if (off) OFF else ON
        else -> "That didn't work" + answer.trim().lineSequence().firstOrNull()?.takeIf { it.isNotBlank() }?.let { ": ${it.take(120)}" }.orEmpty()
    }

    /** Off or on; returns what to tell the driver. Blocking. */
    fun set(context: Context, off: Boolean): String {
        val app = context.applicationContext ?: context
        if (!Driving.parked(org.oceanlive.nova.Hub.state.value.vehicle)) return PARK
        val pm = app.packageManager
        val pkg = (if (off) CoastPlaySwap.present(pm) else CoastPlaySwap.PACKAGES.firstOrNull { CoastPlayInstall.hidden(pm, it) }) ?: return if (off) "CoastPlay isn't on this car" else ON
        if (!LocalAdb.available()) return NO_ADB
        val answer = runCatching { LocalAdb.exec(command(pkg, off)!!, 15_000) }.getOrElse { it.message.orEmpty() }
        val line = said(off, CoastPlayInstall.hidden(pm, pkg), answer)
        DriveLog.add("CoastPlay ${if (off) "off" else "on"}: $line")
        BackButtonService.coastPlayChanged()
        return line
    }
}
