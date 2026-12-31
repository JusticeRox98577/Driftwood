package org.oceanlive.nova.icc

import android.content.Context
import org.oceanlive.nova.Platform
import org.oceanlive.nova.car.Driving

/**
 * Turns the Pulse Companion app off altogether, and on again: Android's own "disabled", set over the car's ADB, as [CoastPlayOff]
 * does for CoastPlay. Android then doesn't start it, not when the screen starts either, and its data and pairing stay.
 * Only one of the two has the car's data: with it off the car data bridge is Driftwood's again ([BridgeSetup.companionHere]) and starts at once.
 */
object PulseCompanionOff {
    const val PKG = "com.retechimagine.companion"
    const val LINE = "One at a time. The other one doesn't start, not with the car either"
    /** The two that can have it, the usual one last. */
    val CHOICES = listOf("Pulse Companion", "Driftwood")
    const val DRIVING = "Not while driving"
    const val OFF = "Driftwood has the car's data. Pulse Companion is off"
    const val ON = "Pulse Companion has the car's data. Driftwood's bridge is off"

    /** Whether it may run: true or false; null where it isn't installed, or this isn't the car's own screen. */
    fun isOn(context: Context): Boolean? =
        if (Platform.get(context) != Platform.ICC) null
        else runCatching { context.packageManager.getApplicationInfo(PKG, 0).enabled }.getOrNull()

    /** Pure. (The car drops a line whose first word is "pm": the echo comes first.) */
    fun command(on: Boolean): String = "echo; pm ${if (on) "enable" else "disable-user"} --user 0 $PKG 2>&1"

    /** Pure: what to say. [isOn]: what Android says of it afterwards, which alone counts; [answer]: the command's own words. */
    fun said(on: Boolean, isOn: Boolean?, answer: String): String = when {
        isOn == on -> if (on) ON else OFF
        else -> "That didn't work" + answer.trim().lineSequence().firstOrNull()?.trim()?.takeIf { it.isNotBlank() }?.let { ": ${it.take(120)}" }.orEmpty()
    }

    /** On or off; returns what to tell the driver. Blocking. */
    fun set(context: Context, on: Boolean): String {
        val app = context.applicationContext ?: context
        // not "known Park": without the bridge, which that app keeps off, the gear may not be told
        if (Driving.knownDriving(org.oceanlive.nova.Hub.state.value.vehicle)) return DRIVING
        if (!LocalAdb.available()) return CoastPlayOff.NO_ADB
        // Driftwood's own bridge goes first (it lives in Fisker's updater), but never while the car is being updated
        if (on && !VhalBridge.flashing()) runCatching { LocalAdb.exec("am force-stop ${Driving.FISKER_UPDATER}", 10_000) }
        val answer = runCatching { LocalAdb.exec(command(on), 15_000) }.getOrElse { it.message.orEmpty() }
        val now = isOn(app)
        val line = said(on, now, answer)
        DriveLog.add("Pulse Companion app ${if (on) "on" else "off"}: $line")
        // the bridge at once, not at its next try, which may be a quarter of an hour away
        if (!on && now == false && StartWithCar.bridgeOn(StartWithCar.load(app)) && BridgeSetup.mayStartNow())
            kotlin.concurrent.thread(name = "bridge-now", isDaemon = true) { runCatching { BridgeSetup.ensureStarted(app) } }
        return line
    }
}
