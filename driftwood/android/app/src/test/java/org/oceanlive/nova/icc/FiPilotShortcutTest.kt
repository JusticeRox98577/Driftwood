package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FiPilotShortcutTest {
    @Test fun matchesWholeLabelOnly() {
        val l = listOf("Fahrassistenzsystem", "FiPilot")
        assertTrue(FiPilotShortcut.matches("  fipilot ", l))
        assertTrue(FiPilotShortcut.matches("Fahrassistenzsystem", l))
        assertFalse(FiPilotShortcut.matches("FiPilot Pro", l))
        assertFalse(FiPilotShortcut.matches(null, l))
    }

    @Test fun pathIsSettingsAssistanceFiPilot() {
        assertEquals(3, FiPilotShortcut.STEPS.size)
        assertEquals(listOf("fsr_settings_driving_assistance_fi_pilot_menu"), FiPilotShortcut.STEPS.last())
        assertTrue(FiPilotShortcut.TARGET.first().contains("speed_limit"))
    }

    @Test fun oncePerCarStartAndOnlyInPark() {
        fun check(enabled: Boolean = true, gearKnown: Boolean = true, parked: Boolean = true, last: String? = "a", waited: Long = 0) =
            FiPilotShortcut.startCheck(enabled, gearKnown, parked, bootId = "b", lastBootId = last, waitedMs = waited)
        assertEquals(FiPilotShortcut.Start.RUN, check())
        assertEquals(FiPilotShortcut.Start.RUN, check(last = null))
        assertEquals(FiPilotShortcut.Start.SKIP, check(last = "b"))                 // Driftwood restarted within the same car start
        assertEquals(FiPilotShortcut.Start.SKIP, check(enabled = false))
        assertEquals(FiPilotShortcut.Start.SKIP, check(parked = false))             // driving off already
        assertEquals(FiPilotShortcut.Start.WAIT, check(gearKnown = false, parked = false))
        assertEquals(FiPilotShortcut.Start.SKIP, check(gearKnown = false, parked = false, waited = ClimateAutoOnStart.GEAR_WAIT_MS))
    }

    @Test fun stopsAsSoonAsTheCarLeavesPark() {
        assertEquals(FiPilotShortcut.Tick.GO, FiPilotShortcut.tick(parked = true, timedOut = false))
        // shifted out of Park mid-run (or the gear became unknown): stop, before any tap or scroll
        assertEquals(FiPilotShortcut.Tick.STOP_NOT_PARKED, FiPilotShortcut.tick(parked = false, timedOut = false))
        assertEquals(FiPilotShortcut.Tick.STOP_NOT_PARKED, FiPilotShortcut.tick(parked = false, timedOut = true))
        assertEquals(FiPilotShortcut.Tick.STOP_TIMED_OUT, FiPilotShortcut.tick(parked = true, timedOut = true))
    }
}
