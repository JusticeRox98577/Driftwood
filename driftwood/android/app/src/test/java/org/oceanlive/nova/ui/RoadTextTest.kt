package org.oceanlive.nova.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle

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
}
