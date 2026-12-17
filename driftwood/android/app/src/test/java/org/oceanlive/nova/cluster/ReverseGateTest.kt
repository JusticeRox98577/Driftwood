package org.oceanlive.nova.cluster

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.Gear

class ReverseGateTest {
    @Test fun showsAtOnceInReverse() {
        val g = ReverseGate()
        assertFalse(g.update(Gear.D, 0))
        assertTrue(g.update(Gear.R, 10))
        assertNull(g.msUntilChange(10))
    }

    @Test fun hidesAboutASecondAfterLeavingReverse() {
        val g = ReverseGate()
        g.update(Gear.R, 0)
        assertTrue(g.update(Gear.D, 1000))          // just left R: still shown
        assertEquals(1000L, g.msUntilChange(1000))
        assertTrue(g.update(Gear.D, 1999))
        assertFalse(g.update(Gear.D, 2000))         // 1 s later: gone
        assertNull(g.msUntilChange(2000))
        assertEquals(1000L, ReverseGate.HOLD_MS)
    }

    @Test fun aQuickTripThroughNeutralDoesNotFlicker() {
        val g = ReverseGate()
        g.update(Gear.R, 0)
        assertTrue(g.update(Gear.N, 100))
        assertTrue(g.update(Gear.R, 600))           // back in R before the hold ran out
        assertTrue(g.update(Gear.N, 700))
        assertTrue(g.update(Gear.N, 1500))          // the hold restarted at 700
        assertFalse(g.update(Gear.N, 1700))
    }

    @Test fun neverShownOutsideReverse() {
        val g = ReverseGate()
        var t = 0L
        for (gear in listOf(Gear.P, Gear.D, Gear.N, Gear.UNKNOWN, null, Gear.D, Gear.P)) {
            t += 500
            assertFalse("$gear", g.update(gear, t))
        }
    }

    @Test fun losingTheGearSignalAlsoHidesAfterTheHold() {
        val g = ReverseGate()
        g.update(Gear.R, 0)
        assertTrue(g.update(null, 10))
        assertFalse(g.update(null, 1010))
    }
}
