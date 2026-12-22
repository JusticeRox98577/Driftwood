package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.road.AccState
import org.oceanlive.nova.road.Status

/** The Road view's raw-values panel is for a stopped car only; starting a recording needs Park (when known). */
class RoadTextTest {
    @Test fun thePanelOnlyOpensStopped() {
        assertFalse(RoadText.debugAllowed(null))
        assertTrue(RoadText.debugAllowed(Vehicle(Gear.P, 0, true)))
        assertTrue(RoadText.debugAllowed(Vehicle(Gear.UNKNOWN, 0, true)))
        assertFalse(RoadText.debugAllowed(Vehicle(Gear.D, 1500, true)))
        assertFalse(RoadText.debugAllowed(Vehicle(Gear.P, 300, true)))      // P with a speed isn't trusted
    }

    @Test fun recordingStartsOnlyInPark() {
        assertTrue(RoadText.recordAllowed(Vehicle(Gear.P, 0, true)))
        assertTrue(RoadText.recordAllowed(Vehicle(Gear.UNKNOWN, 0, true)))  // this head unit may never report P
        assertFalse(RoadText.recordAllowed(Vehicle(Gear.D, 0, true)))       // stopped at a light in D
        assertFalse(RoadText.recordAllowed(Vehicle(Gear.D, 2000, true)))
        assertFalse(RoadText.recordAllowed(null))
    }

    @Test fun anHonestStatusLine() {
        assertEquals("Vehicle data bridge not connected", RoadText.status(Status.NO_BRIDGE))
        assertEquals("Driver assist data unavailable", RoadText.status(Status.READS_FAILING))
        assertNull(RoadText.status(Status.OK))
        val none = RoadText.statusLine(Status.NO_OBJECTS, AccState.ON)!!
        // nothing reported is not an empty road: the car shares only a few vehicles (seen on the car)
        assertEquals("Driver assist isn't reporting any vehicles", none.text)
        assertEquals("The car only shares a few vehicles, mostly ahead of you in your direction", none.note)
        assertEquals("No vehicles reported", none.short)
        assertTrue(none.quiet)
        assertNull(none.hint)
        assertEquals(RoadText.SHARES_FEW, RoadText.statusLine(Status.NO_OBJECTS, AccState.OFF)!!.note)
        for (st in Status.entries) {
            val l = RoadText.statusLine(st) ?: continue
            // no line says or implies the road is empty
            for (t in listOfNotNull(l.text, l.short, l.note, l.hint)) {
                assertFalse(t, t.contains("No vehicles detected"))
                assertFalse(t, t.contains("detected", ignoreCase = true))
            }
        }
        assertNull(RoadText.statusLine(Status.NO_BRIDGE)!!.note)
        assertEquals("Vehicle data bridge not connected", RoadText.statusLine(Status.NO_BRIDGE)!!.short)
        assertEquals(RoadText.ACC_HINT, RoadText.statusLine(Status.NO_OBJECTS, AccState.OFF)!!.hint)
        assertEquals("Vehicles show best with adaptive cruise on", RoadText.ACC_HINT)
        assertNull(RoadText.statusLine(Status.NO_OBJECTS)!!.hint)                // state unknown: no hint
        assertFalse(RoadText.statusLine(Status.NO_BRIDGE)!!.quiet)
        assertFalse(RoadText.statusLine(Status.READS_FAILING)!!.quiet)
        assertNull(RoadText.statusLine(Status.READS_FAILING, AccState.OFF)!!.hint)
        // objects reported but all hidden beside the road: said so, never "none reported"
        val roadside = RoadText.statusLine(Status.ONLY_ROADSIDE)!!
        assertEquals(RoadText.ONLY_ROADSIDE, roadside.text)
        assertEquals("Roadside only", roadside.short)
        assertTrue(roadside.quiet)
        assertFalse(roadside.text.contains("isn't reporting"))
        // the old wording is gone
        for (st in Status.entries) assertFalse(RoadText.status(st).orEmpty().contains("isn't sending"))
    }

    @Test fun theLeadCarsLabel() {
        assertEquals("24 m \u00b7 closing 10 km/h", RoadText.leadLabel(24.3f, -10))
        assertEquals("9 m \u00b7 pulling away 5 km/h", RoadText.leadLabel(9.4f, 5))
        assertEquals("24 m", RoadText.leadLabel(24.3f, 0))                        // about the same speed: just the distance
    }

    @Test fun theLeadSpeedIsSteadied() {
        val s = RoadText.LeadSpeed()
        // unknown, then small: nothing
        assertEquals(0, s.update(1, null, 0))
        assertEquals(0, s.update(1, -2.5f, 100))
        // from 3 km/h: shown, in 5 km/h steps
        assertEquals(-5, s.update(1, -3.2f, 200))
        // following at about its speed, the filtered speed hovering around 0 +- a few km/h at sample rate: the text
        // goes quiet once and stays quiet: no flicker, never flipping between closing and pulling away
        val hover = floatArrayOf(-2.6f, 1.2f, -2.4f, 2.8f, -0.4f, 2.6f, -1.9f, 2.2f, -2.9f, 0.6f)
        var changes = 0; var flips = 0; var last = s.shown
        for (k in 0 until 100) {
            val v = s.update(1, hover[k % hover.size], 300L + k * 100L)
            if (v != last) { changes++; if (v != 0 && last != 0 && (v > 0) != (last > 0)) flips++ }
            last = v
        }
        assertTrue("changes $changes", changes <= 1)
        assertEquals(0, flips)
        // the hysteresis itself: shown at 3, kept down to 1.5, gone under it, back only at 3 again
        val h = RoadText.LeadSpeed()
        assertEquals(-5, h.update(2, -3f, 0))
        assertEquals(-5, h.update(2, -1.6f, 2_000))
        assertEquals(0, h.update(2, -1.4f, 4_000))
        assertEquals(0, h.update(2, -2.9f, 6_000))
        assertEquals(-5, h.update(2, -3f, 8_000))
        // rounding to steps: 12 -> 10, 13 -> 15 (at most one change a second)
        assertEquals(-10, h.update(2, -12f, 10_000))
        assertEquals(-10, h.update(2, -13f, 10_500))
        assertEquals(-15, h.update(2, -13f, 11_000))
        // briefly unknown: kept; unknown for long: gone
        assertEquals(-15, h.update(2, null, 12_000))
        assertEquals(0, h.update(2, null, 13_000))
        // a new lead starts afresh, at once
        assertEquals(20, h.update(3, 19f, 13_100))
    }

    @Test fun theDebugPanelsTrackingLines() {
        val scene = org.oceanlive.nova.road.RoadScene(Status.OK, accPrimaryId = 17, accState = AccState.ON)
        val sum = RoadText.trackingSummary(scene, 2, 3, 1, 0)
        assertTrue(sum, sum.contains("target id 17") && sum.contains("lead slot 2") && sum.contains("acc on"))
        val line = RoadText.trackLine(org.oceanlive.nova.road.RoadSmoother.TrackDebug(2, 17, true, 24.1f, -2f, .4f, .2f, 0f,
            .7f, 0, org.oceanlive.nova.road.ObjClass.CAR, false, 6, 6))
        assertTrue(line, line.startsWith("slot 2 id 17: long 24.1 m") && line.contains("lane 0"))
        assertFalse(line, line.contains("ground") || line.contains("roadside"))
        val clutter = RoadText.trackLine(org.oceanlive.nova.road.RoadSmoother.TrackDebug(3, 8, true, 51f, -13.9f, .4f, -6f, 0f,
            .7f, -2, org.oceanlive.nova.road.ObjClass.UNKNOWN, false, 6, 6, groundMps = 0.1f, clutter = true))
        assertTrue(clutter, clutter.contains("ground 0.1 m/s") && clutter.contains("roadside, hidden"))
    }

    @Test fun leadLabelInMiles() {
        val mi = org.oceanlive.nova.cluster.Units.MI
        assertEquals("80 ft \u00b7 closing 6 mph", RoadText.leadLabel(24.3f, -10, mi))
        assertEquals("30 ft \u00b7 pulling away 3 mph", RoadText.leadLabel(9.4f, 5, mi))
        assertEquals("80 ft", RoadText.leadLabel(24.3f, 0, mi))
    }
}
