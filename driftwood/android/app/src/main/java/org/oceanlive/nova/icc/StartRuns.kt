package org.oceanlive.nova.icc

import android.content.Context

/**
 * The runs in Fisker's app that are set for a car start: climate AUTO (icc/ClimateAutoOnStart.kt) and FiPilot's page
 * (icc/FiPilotShortcut.kt). Both move the climate: AUTO is pressed, and Fisker's app sends the car the climate it has
 * stored as its screen comes up. So a driver's own climate waits until they are over (icc/OwnClimate.kt).
 */
internal object StartRuns {
    /** They ended, or were left out: nothing more comes at this start. */
    @Volatile private var over = false
    fun over() { over = true }

    /** Whether one runs now. */
    val running: Boolean get() = ClimateAutoOnStart.running || FiPilotShortcut.running

    /** Whether the car started just now and has the service that begins them, which may only come up after this is asked. */
    @Volatile internal var soon: (Context) -> Boolean = { CarStart.justNow(it) && Setup.backButtonOn(it) }

    /** Whether one runs, or is still to come at this car start. */
    fun wait(c: Context?): Boolean = running || c != null && !over && runCatching { soon(c) && (ClimateAutoOnStart.due(c) || FiPilotShortcut.due(c)) }.getOrDefault(false)

    internal fun resetForTest() { over = false; soon = { CarStart.justNow(it) && Setup.backButtonOn(it) } }
}
