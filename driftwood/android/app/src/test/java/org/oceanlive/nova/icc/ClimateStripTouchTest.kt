package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ClimateControl.FanPlan
import org.oceanlive.nova.icc.ClimatePages.Slot

/** The strip's fan off by lowering past 1, and the speakers-off look. */
class ClimateStripTouchTest {
    @Test fun fanOneToOffToOne() {
        assertEquals(FanPlan.Send(1), ClimateControl.fanPlan(2, -1, null))
        // past 1 with the A/C on: the A/C press (no fan-off write is confirmed on this car)
        assertEquals(FanPlan.AcOff, ClimateControl.fanPlan(1, -1, true))
        // up from Off goes to 1
        assertEquals(FanPlan.Send(1), ClimateControl.fanPlan(0, +1, null))
        assertEquals(FanPlan.Send(2), ClimateControl.fanPlan(1, +1, null))
    }

    @Test fun fanPastOneNeverTurnsTheAcOn() {
        assertTrue(ClimateControl.fanPlan(1, -1, false) is FanPlan.Shown)
        assertTrue(ClimateControl.fanPlan(1, -1, null) is FanPlan.Shown)
        assertEquals(FanPlan.Shown("Fan off"), ClimateControl.fanPlan(0, -1, true))
    }

    @Test fun fanEndsAndUnread() {
        assertEquals(FanPlan.Shown("Fan 7 (the highest)"), ClimateControl.fanPlan(7, +1, null))
        assertEquals(FanPlan.Shown("Fan speed not read: nothing sent"), ClimateControl.fanPlan(null, -1, true))
        assertEquals(FanPlan.Send(7), ClimateControl.fanPlan(9, -1, null))
    }

    @Test fun fanOffShownAsOff() {
        val l = ClimatePages.look(Slot.Fan, ClimatePages.Readings(fan = 0), false)
        assertEquals("Off", l.text)
    }

    @Test fun mutedVolumeLooksOff() {
        val l = ClimatePages.look(Slot.Volume, ClimatePages.Readings(volume = 0, muted = true), false)
        assertEquals("Off", l.text)
        assertTrue(l.description.startsWith("Speakers off"))
        assertEquals("12", ClimatePages.look(Slot.Volume, ClimatePages.Readings(volume = 12), false).text)
    }

    @Test fun swipeBackToTheStartIsNoTap() {
        // slid 40 px sideways (the page followed), back to within the tap slop: the net movement reads as a tap...
        assertEquals(ClimatePages.Gesture.TAP, ClimatePages.gesture(5f, 2f))
        assertTrue(ClimatePages.swiping(40f, 2f))
        // ...but it was a swipe, so nothing is stepped
        assertEquals(false, ClimatePages.tapAfter(swiped = true))
        assertEquals(true, ClimatePages.tapAfter(swiped = false))
    }
}
