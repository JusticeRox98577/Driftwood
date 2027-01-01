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
        // the climate's own switch says it where the fan isn't read
        assertEquals("Off", ClimatePages.look(Slot.Fan, ClimatePages.Readings(power = false), false).text)
        assertEquals("3", ClimatePages.look(Slot.Fan, ClimatePages.Readings(power = false, fan = 3), false).text)
    }

    @Test fun fanTurnedOffFromTheStripShowsOffAndPlusTurnsItBackOn() {
        // turned off from the strip, A/C reads off: Off, and plus presses A/C back on
        assertEquals("Off", ClimatePages.look(Slot.Fan, ClimatePages.Readings(fan = 1, fanOff = true), false).text)
        assertEquals(FanPlan.AcOn, ClimateControl.fanPlan(1, +1, false, offByStrip = true))
        // the A/C reading not settled yet, or minus again: nothing pressed
        assertEquals(FanPlan.Shown("Fan off"), ClimateControl.fanPlan(1, +1, null, offByStrip = true))
        assertEquals(FanPlan.Shown("Fan off"), ClimateControl.fanPlan(1, -1, false, offByStrip = true))
        // shown Off only while the A/C doesn't read on; the A/C simply off (heating in winter) is NOT Off
        assertTrue(fanOffShown(true, false)); assertTrue(fanOffShown(true, null))
        assertTrue(!fanOffShown(true, true)); assertTrue(!fanOffShown(false, false))
        assertEquals("1", ClimatePages.look(Slot.Fan, ClimatePages.Readings(fan = 1,
            toggles = mapOf(ClimateControl.Control.AC to false)), false).text)
        // the optimistic step: minus at 1 with the A/C on shows Off at once, plus from Off clears it
        val on = ClimatePages.Readings(fan = 1, toggles = mapOf(ClimateControl.Control.AC to true))
        assertTrue(ClimatePages.stepped(on, Slot.Fan, -1, true).fanOff)
        assertTrue(!ClimatePages.stepped(on.copy(fanOff = true), Slot.Fan, +1, true).fanOff)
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
