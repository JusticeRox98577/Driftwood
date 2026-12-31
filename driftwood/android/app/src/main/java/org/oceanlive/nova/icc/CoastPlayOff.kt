package org.oceanlive.nova.icc

import android.content.Context
import org.oceanlive.nova.Platform
import org.oceanlive.nova.car.Driving

/**
 * Turns CoastPlay off altogether, and on again: Android's own "disabled", set over the car's ADB. Android then doesn't start it, not when a
 * phone is plugged in either, and its data stays. (Hiding it isn't allowed to ADB on this car.) Everything of Driftwood's that belongs to it goes with it: its key in the menu, the
 * floating swap button, and its updates ([CoastPlaySwap.genuine] and [CoastPlayInstall.isOff]). Only from a tap, and off
 * not while driving: its directions and music would go with it.
 */
object CoastPlayOff {
    const val DRIVING = "Not while driving"
    const val NO_ADB = "Driftwood can't reach this car's ADB. Settings, Developer options, ADB says why"
    const val OFF = "CoastPlay is off on this car"
    const val ON = "CoastPlay is on again"

    /** Only on the car's own screen: that is where Driftwood has ADB. */
    fun offered(context: Context): Boolean = Platform.get(context) == Platform.ICC

    /** Pure: the one command for [pkg]; null: not one of CoastPlay's names. (The car drops a line whose first word is "pm": the echo comes first.) */
    fun command(pkg: String, off: Boolean): String? =
        if (pkg in CoastPlaySwap.PACKAGES) "echo; pm ${if (off) "disable-user" else "enable"} --user 0 $pkg 2>&1" else null

    /** Pure: what to say. [isOff]: what Android says of it afterwards, which alone counts; [answer]: the command's own words. */
    fun said(off: Boolean, isOff: Boolean, answer: String): String = when {
        isOff == off -> if (off) OFF else ON
        else -> "That didn't work" + answer.trim().lineSequence().firstOrNull()?.trim()?.takeIf { it.isNotBlank() }?.let { ": ${it.take(120)}" }.orEmpty()
    }

    /** Off or on; returns what to tell the driver. Blocking. */
    fun set(context: Context, off: Boolean): String {
        val app = context.applicationContext ?: context
        if (off && Driving.knownDriving(org.oceanlive.nova.Hub.state.value.vehicle)) return DRIVING
        val pm = app.packageManager
        val pkg = CoastPlaySwap.present(pm) ?: return "CoastPlay isn't on this car"
        if (!LocalAdb.available()) return NO_ADB
        val answer = runCatching { LocalAdb.exec(command(pkg, off)!!, 15_000) }.getOrElse { it.message.orEmpty() }
        val line = said(off, CoastPlayInstall.isOff(pm), answer)
        DriveLog.add("CoastPlay ${if (off) "off" else "on"}: $line")
        BackButtonService.coastPlayChanged()
        return line
    }
}
