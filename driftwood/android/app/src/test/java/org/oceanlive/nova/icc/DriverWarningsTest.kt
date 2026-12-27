package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle

/**
 * DriverWarnings' pure logic: which value turns a warning off (with the swap), when the per-drive re-assert fires, and
 * that the eight features line up with the driver-warning tier and are warning-only (never braking or steering).
 */
class DriverWarningsTest {
    /** A warning Driftwood switched off in the car can always be switched on again: the on value goes out until the car took it. */
    @Test fun aWarningComesBack() {
        assertTrue(DriverWarnings.comesBack(wantedOff = false, sentOff = true))
        assertFalse(DriverWarnings.comesBack(wantedOff = true, sentOff = true)); assertFalse(DriverWarnings.comesBack(wantedOff = false, sentOff = false))
        val apply = java.io.File("src/main/java/org/oceanlive/nova/icc/DriverWarnings.kt").readText().substringAfter("fun applyNow(").substringBefore("private fun stamp()")
        assertTrue("toEnable(c)" in apply && "onValue(swapped(c, w))" in apply)
    }


    @Test fun offValueFollowsTheSwap() {
        assertEquals(0, DriverWarnings.offValue(swap = false))
        assertEquals(1, DriverWarnings.onValue(swap = false))
        // swapped: the other of 0/1, for a car whose setting reads the opposite way
        assertEquals(1, DriverWarnings.offValue(swap = true))
        assertEquals(0, DriverWarnings.onValue(swap = true))
    }

    @Test fun reassertOnlyOnTheReadyEdgeInPermanentMode() {
        // EU: never re-applied by the watcher (warnings come back each drive, as required)
        assertFalse(DriverWarnings.reassertOnEdge(DriverWarnings.Region.EU, wasReady = false, nowReady = true))
        // Permanent: only on the rising edge (not ready -> ready), once per drive
        assertTrue(DriverWarnings.reassertOnEdge(DriverWarnings.Region.PERMANENT, wasReady = false, nowReady = true))
        assertFalse(DriverWarnings.reassertOnEdge(DriverWarnings.Region.PERMANENT, wasReady = true, nowReady = true))
        assertFalse(DriverWarnings.reassertOnEdge(DriverWarnings.Region.PERMANENT, wasReady = false, nowReady = false))
        assertFalse(DriverWarnings.reassertOnEdge(DriverWarnings.Region.PERMANENT, wasReady = true, nowReady = false))
    }

    @Test fun readyMeansAReadingWithIgnitionOn() {
        assertFalse(DriverWarnings.ready(null))
        assertFalse(DriverWarnings.ready(Vehicle(Gear.P, 0, false)))
        assertTrue(DriverWarnings.ready(Vehicle(Gear.P, 0, true)))
        assertTrue(DriverWarnings.ready(Vehicle(Gear.D, 2000, true)))
    }

    @Test fun theEightFeaturesAreExactlyTheDriverWarningTier() {
        val ids = DriverWarnings.Warn.entries.map { it.id }.toSet()
        assertEquals(8, ids.size)
        assertEquals(VhalProps.DRIVER_WARNING_IDS, ids)
        // every feature has a label and an explanation
        for (w in DriverWarnings.Warn.entries) {
            assertTrue(w.name, w.label.isNotBlank())
            assertTrue(w.name, w.detail.isNotBlank())
        }
    }

    @Test fun noInterventionIsAmongTheFeatures() {
        // AEB sensitivity, lane-keep, emergency-lane-keep steering, adaptive-cruise switch: never warning-only features
        val interventions = setOf(557844374, 557844378, 557844380, 557847348)
        val ids = DriverWarnings.Warn.entries.map { it.id }.toSet()
        assertTrue(interventions.none { it in ids })
    }

    @Test fun euIsTheDefaultRegion() {
        // the ids round-trip to the enum, EU first so the compliant behaviour is the default without a stored choice
        assertEquals(DriverWarnings.Region.EU, DriverWarnings.Region.entries.first())
    }
}
