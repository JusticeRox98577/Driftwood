package org.oceanlive.nova.ui

import org.junit.Assert.*
import org.junit.Test
import org.oceanlive.nova.icc.*

class WheelGuideTest {
    @Test fun onlyOfferForACompleteTargetInParkAndWithValidLiveReadings() {
        val wheel = wheelTarget(50,60)
        val readings = mapOf(PositionAxis.TILT to 50, PositionAxis.REACH to 63)
        fun allowed(preview: Boolean = true, icc: Boolean = true, up: Boolean = true, parked: Boolean = true,
                    demo: Boolean = false, busy: Boolean = false, target: WheelTarget? = wheel, live: PositionValues = readings) =
            mayRecallWheel(preview, icc, up, parked, demo, busy, target, live)
        assertTrue(allowed())
        assertFalse(allowed(preview = false))
        assertFalse(allowed(icc = false))
        assertFalse(allowed(up = false))
        assertFalse(allowed(parked = false))
        assertFalse(allowed(demo = true))
        assertFalse(allowed(busy = true))
        assertFalse(allowed(target = null))
        assertFalse(allowed(live = readings - PositionAxis.TILT))
        assertFalse(allowed(live = readings + (PositionAxis.REACH to 101)))
        assertFalse(allowed(live = readings + (PositionAxis.REACH to 58)))
        assertTrue(allowed(live = mapOf(PositionAxis.TILT to 47, PositionAxis.REACH to 61)))
    }

    @Test fun resultsAreDistinctAndReadable() {
        assertEquals(6, RecallResult.entries.map { it.line }.distinct().size)
        assertTrue(RecallResult.entries.all { it.line.endsWith('.') && it.line.length <= 65 })
    }
}
