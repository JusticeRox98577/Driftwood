package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle

/**
 * DriverWarnings' pure logic: which value turns a warning off, when the per-drive re-assert fires, and
 * that the features line up with the driver-warning tier and are warning-only (never braking or steering).
 */
class DriverWarningsTest {
    /** A warning Driftwood switched off in the car can always be switched on again: the on value goes out until the car took it. */
    @Test fun aWarningComesBack() {
        assertTrue(DriverWarnings.comesBack(wantedOff = false, sentOff = true))
        assertFalse(DriverWarnings.comesBack(wantedOff = true, sentOff = true)); assertFalse(DriverWarnings.comesBack(wantedOff = false, sentOff = false))
        val apply = java.io.File("src/main/java/org/oceanlive/nova/icc/DriverWarnings.kt").readText().substringAfter("fun applyNow(").substringBefore("private fun stamp()")
        assertTrue("toEnable(c)" in apply && "if (off) OFF else ON" in apply)
    }


    @Test fun zeroIsOffAndTheSwitchSendsAtOnce() {
        assertEquals(0, DriverWarnings.OFF); assertEquals(1, DriverWarnings.ON)
        val src = java.io.File("src/main/java/org/oceanlive/nova/icc/DriverWarnings.kt").readText()
        // on = the warning works: switched off, it is the one to turn off in the car
        assertTrue("SettingSwitch(w.label, w.detail, !off, { DriverWarnings.setOff(context, w, !it); tick++; DriverWarnings.applyNowAsync(context)" in src)
    }

    /** A switch flipped while another is being sent still goes out. */
    @Test fun aSecondSwitchIsNotLost() {
        val asked = java.util.concurrent.atomic.AtomicInteger(1); var busy = 3; var sent = 0
        DriverWarnings.sendAsked(asked, { busy > 0 }, { busy-- }) {
            sent++
            when (sent) { 1 -> DriverWarnings.Report(emptyList(), DriverWarnings.BUSY); 2 -> { asked.incrementAndGet(); DriverWarnings.Report(emptyList()) }; else -> DriverWarnings.Report(emptyList()) }
        }
        assertEquals(3, sent); assertEquals(0, asked.get())
    }

    /** Each has the car's own word on it, readable and never written. */
    @Test fun theCarsOwnWordIsRead() {
        for (w in DriverWarnings.Warn.entries) { val p = VhalProps.byName.getValue(w.status); assertTrue(w.name, p.id in VhalProps.READ_ONLY_IDS) }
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

    @Test fun theFiveFeaturesAreExactlyTheDriverWarningTier() {
        val ids = DriverWarnings.Warn.entries.map { it.id }.toSet()
        assertEquals(5, ids.size)
        assertEquals(VhalProps.DRIVER_WARNING_IDS, ids)
        // every feature has a label and an explanation
        for (w in DriverWarnings.Warn.entries) {
            assertTrue(w.name, w.label.isNotBlank())
            assertTrue(w.name, w.detail.isNotBlank())
        }
    }

    @Test fun noInterventionIsAmongTheFeatures() {
        // AEB sensitivity, lane-keep, emergency-lane-keep steering, adaptive-cruise switch: never warning-only features
        // front cross-traffic (557847554): the same setting holds its braking
        val interventions = setOf(557844374, 557844378, 557844380, 557847348, 557847554)
        val ids = DriverWarnings.Warn.entries.map { it.id }.toSet()
        assertTrue(interventions.none { it in ids })
    }

    @Test fun theRegionWithoutAChoice() {
        for (z in listOf("America/Los_Angeles", "America/Toronto", "US/Pacific", "Pacific/Honolulu")) assertEquals(z, DriverWarnings.Region.PERMANENT, DriverWarnings.regionFor(z))
        for (z in listOf("Europe/Berlin", "Europe/London", "Asia/Tokyo", "UTC", "")) assertEquals(z, DriverWarnings.Region.EU, DriverWarnings.regionFor(z))
    }
}
