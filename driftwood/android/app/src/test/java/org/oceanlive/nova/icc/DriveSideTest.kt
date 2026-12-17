package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Test
import org.oceanlive.nova.icc.ClimateStrip.Button

class DriveSideTest {
    @Test fun leftHandDriveTapsAsBefore() {
        Button.entries.forEach { assertEquals(it.x, DriveSide.tapX(it, false)) }
    }

    @Test fun rightHandDriveSwapsOnlyTheSeatButtons() {
        assertEquals(Button.PASSENGER_UNLINK.x, DriveSide.tapX(Button.LINK, true))
        assertEquals(Button.LINK.x, DriveSide.tapX(Button.PASSENGER_UNLINK, true))
        listOf(Button.AC, Button.FRONT_DEFROST, Button.REAR_DEFROST, Button.MUTE).forEach { assertEquals(it.x, DriveSide.tapX(it, true)) }
    }

    @Test fun mirrorsButtonsAcrossTheScreen() {
        assertEquals(1080 - 168 - 24, DriveSide.mirrorX(24, 168, 1080))
        assertEquals(24, DriveSide.mirrorX(1080 - 168 - 24, 168, 1080))
        assertEquals(0, DriveSide.mirrorX(2000, 168, 1080))
    }
}
