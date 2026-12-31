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

    @Test fun stopsAsSoonAsTheGearIsWrong() {
        assertEquals(FiPilotShortcut.Tick.GO, FiPilotShortcut.tick(gearOk = true, timedOut = false))
        // Reverse, or at the car's start any gear but Park: stop, before any tap or scroll
        assertEquals(FiPilotShortcut.Tick.STOP_GEAR, FiPilotShortcut.tick(gearOk = false, timedOut = false))
        assertEquals(FiPilotShortcut.Tick.STOP_GEAR, FiPilotShortcut.tick(gearOk = false, timedOut = true))
        assertEquals(FiPilotShortcut.Tick.STOP_TIMED_OUT, FiPilotShortcut.tick(gearOk = true, timedOut = true))
    }

    /** The driver's tap opens the page in any gear but Reverse; the run at the car's start keeps its Park rule. */
    @Test fun onlyTheRunAtTheStartAsksForPark() {
        fun code(f: String) = java.io.File("src/main/java/org/oceanlive/nova/icc/$f").readText()
        val own = code("FiPilotShortcut.kt")
        assertTrue("if (asked) !Driving.reversing(it) else Driving.parked(it)" in own)
        assertTrue("run(svc, asked = false, open)" in own.substringAfter("fun atStart(").substringBefore("fun run("))
        val tap = code("BackButtonService.kt").substringAfter("fun openFiPilot()").substringBefore("?: false")
        assertTrue("s.reversing()" in tap && "asked = true" in tap && "parked" !in tap)
    }
}
