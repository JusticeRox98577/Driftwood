package org.oceanlive.nova.icc

import org.junit.Assert.*
import org.junit.Test
import org.oceanlive.nova.icc.ClimateControl.Control
import org.oceanlive.nova.icc.ClimatePages.Readings
import org.oceanlive.nova.icc.ClimatePages.Slot
import org.oceanlive.nova.icc.StockStripPages.Act
import org.oceanlive.nova.ui.StripPic

class StripFeedbackTest {
    private val feedback = StripFeedback()
    private val running = Readings(driverT = 20.5, passengerT = 22.0, power = true, sync = false,
        fan = 3, toggles = mapOf(Control.AC to true, Control.FRONT_DEFROST to true))
    private val pages = StockStripPages

    private fun pictures(r: Readings) = pages.marks(pages.STOCK, r, false, false, StockClimate.Offers.FIRST) {
        text, px -> text.length * px * .5f
    }.filterIsInstance<StockStripPages.Pic>().map { it.pic }

    @Test fun syncShowsBothLinksBeforeConfirmationButNeverChangesTheReading() {
        feedback.begin(Act.Sync, 1, 100)
        assertEquals(2, pictures(feedback.shown(running)).count { it == StripPic.LINK })
        assertEquals(false, running.sync)
        assertFalse(feedback.observe(running.copy(sync = true), 99))
        assertFalse(feedback.observe(running, 120))
        assertTrue(feedback.shown(running).sync == true)
        assertTrue(feedback.observe(running.copy(sync = true), 310))
        assertSame(running, feedback.shown(running))
    }

    @Test fun powerOffLooksImmediateAndRejectRestoresActualFanAndAc() {
        val change = feedback.begin(Act.Power, 0, 120)
        val shown = feedback.shown(running)
        assertTrue(StripPic.FAN_OFF in pictures(shown))
        assertEquals(true, shown.toggles[Control.FRONT_DEFROST])
        assertFalse(feedback.observe(running.copy(power = false), 250))
        assertTrue(feedback.finish(change))
        assertSame(running, feedback.shown(running))
    }

    @Test fun pendingPowerOnDoesNotInventAFanSpeed() {
        val off = Readings(power = false, fan = 0)
        feedback.begin(Act.Power, 1, 120)
        val shown = feedback.shown(off)
        assertNull(shown.fan)
        assertTrue(StripPic.FAN in pictures(shown))
        assertTrue(feedback.observe(running, 500))
    }

    @Test fun oldTimeoutOrErrorCannotCancelAnotherTap() {
        val seat = Act.Press(Slot.Seat(true))
        val older = feedback.begin(seat, 3, 100)
        val newer = feedback.begin(seat, 2, 110)
        val air = feedback.begin(Act.Press(Slot.Airflow(true)), 4, 140)
        assertFalse(feedback.finish(older))
        assertEquals(2, feedback.shown(running).seats[true])
        assertTrue(feedback.finish(newer))
        assertEquals(4, feedback.shown(running).airflow)
        feedback.clear()
        assertFalse(feedback.finish(air))
        assertSame(running, feedback.shown(running))
    }

    @Test fun onlyKnownComfortTogglesPreview() {
        for (c in listOf(Control.FRONT_DEFROST, Control.REAR_DEFROST)) {
            assertNull(feedback.previewValue(Slot.Toggle(c), 1, running.copy(toggles = mapOf(c to true))))
        }
        for (c in listOf(Control.AC, Control.AUTO, Control.WHEEL_HEAT, Control.RECIRC)) {
            val s = Slot.Toggle(c)
            val on = running.copy(toggles = mapOf(c to true))
            assertNull(feedback.previewValue(s, 1, Readings()))
            assertEquals(0, feedback.previewValue(s, 1, on))
            feedback.begin(Act.Press(s), 0, 100)
            assertEquals(1, feedback.previewValue(s, 1, on))
            feedback.clear()
        }
    }

    @Test fun temperatureFlashHugsTheTextAndLeavesTheLinkAndTapTargetAlone() {
        val has = StockClimate.Offers.FIRST
        for (rhd in listOf(false, true)) for (width in listOf(48f, 80f, 134f)) {
            val targets = pages.targets(pages.STOCK, rhd, has)
            val left = pages.lit(targets.first(), pages.STOCK, rhd, has, width)
            val right = pages.lit(targets.last(), pages.STOCK, rhd, has, width)
            val end = pages.EDGE + width + 5f
            assertEquals(end, left.second, .01f)
            assertEquals(pages.W - end, right.first, .01f)
            assertEquals(Act.Sync, pages.hit(end + 10f, pages.STOCK, rhd, has))
            assertEquals(Act.Sync, pages.hit(pages.W - end - 10f, pages.STOCK, rhd, has))
        }
    }
}
