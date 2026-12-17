package org.oceanlive.nova.icc

import org.junit.Assert.assertTrue
import org.junit.Test

class ClimateStripTest {
    @Test fun aTapIsAPressThenALift() {
        val c = ClimateStrip.tapCommands(340, 7)
        assertTrue(c.startsWith("sendevent /dev/input/event1 3 47 0; sendevent /dev/input/event1 3 57 7; sendevent /dev/input/event1 3 53 340"))
        assertTrue(c.contains("1 330 1; sendevent /dev/input/event1 0 0 0; sleep 0.08; sendevent /dev/input/event1 3 57 4294967295"))
        assertTrue(c.endsWith("sendevent /dev/input/event1 1 330 0; sendevent /dev/input/event1 0 0 0"))
        assertTrue(ClimateStrip.tapCommands(5000, 1).contains("3 53 1280"))
    }
}
