package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ClimatePages.Gesture
import org.oceanlive.nova.icc.ClimatePages.Held
import org.oceanlive.nova.icc.ClimatePages.Readings
import org.oceanlive.nova.icc.ClimatePages.Slot
import org.oceanlive.nova.icc.ClimatePages.TapAction
import org.oceanlive.nova.icc.ClimatePages.Zone

/** The strip's "−" / "+" tap targets: which tap lands where, what it does, tap vs swipe, and the value shown at once. */
class ClimateStripTapTest {
    private val z = ClimatePages.Sizes
    private val left = z.INSET.toFloat()
    private val right = (z.WIDTH - z.INSET).toFloat()
    private val w = (right - left) / ClimatePages.SLOTS

    private fun hit(x: Float, page: Int = ClimatePages.CLIMATE, rhd: Boolean = false) = ClimatePages.hitAt(x, left, right, page, rhd)!!
    private fun slotLeft(i: Int) = left + w * i

    @Test fun zonesAreMinusLeftMiddlePlusRight() {
        assertEquals(Zone.MINUS, ClimatePages.zoneAt(0f, 0f, 180f))
        assertEquals(Zone.MINUS, ClimatePages.zoneAt(55.9f, 0f, 180f))
        assertEquals(Zone.MIDDLE, ClimatePages.zoneAt(56f, 0f, 180f))
        assertEquals(Zone.MIDDLE, ClimatePages.zoneAt(90f, 0f, 180f))
        assertEquals(Zone.MIDDLE, ClimatePages.zoneAt(123.9f, 0f, 180f))
        assertEquals(Zone.PLUS, ClimatePages.zoneAt(124f, 0f, 180f))
        assertEquals(Zone.PLUS, ClimatePages.zoneAt(179f, 0f, 180f))
        // a narrow place: each end at most a third
        assertEquals(Zone.MIDDLE, ClimatePages.zoneAt(50f, 0f, 120f))
        assertEquals(Zone.MINUS, ClimatePages.zoneAt(39f, 0f, 120f))
    }

    @Test fun hitAreasAreBigEnoughToHitWhileDriving() {
        assertEquals(56f, ClimatePages.STEP_HIT_PX, 0f)
        assertTrue(ClimatePages.STEP_HIT_PX >= z.minTouchPx())                 // 48 dp
        assertTrue(w / 3f >= ClimatePages.STEP_HIT_PX)                         // the full 56 px on this bar
        assertTrue(w - 2 * ClimatePages.STEP_HIT_PX >= 60f)                    // room for the value between them
        assertTrue(z.mm(ClimatePages.STEP_HIT_PX) >= 10f)
    }

    @Test fun tapActions() {
        for (s in listOf(Slot.Temp(true), Slot.Temp(false), Slot.Fan, Slot.Volume)) {
            assertEquals(TapAction.STEP_DOWN, ClimatePages.tapAction(s, Zone.MINUS))
            assertEquals(TapAction.STEP_UP, ClimatePages.tapAction(s, Zone.PLUS))
        }
        assertEquals(TapAction.MUTE, ClimatePages.tapAction(Slot.Volume, Zone.MIDDLE))      // no need to select first
        assertEquals(TapAction.NONE, ClimatePages.tapAction(Slot.Temp(true), Zone.MIDDLE))
        assertEquals(TapAction.NONE, ClimatePages.tapAction(Slot.Fan, Zone.MIDDLE))
        for (zone in Zone.values()) {
            assertEquals(TapAction.PRESS, ClimatePages.tapAction(Slot.MaxAc, zone))
            assertEquals(TapAction.PRESS, ClimatePages.tapAction(Slot.OpenClimate, zone))
            assertEquals(TapAction.PRESS, ClimatePages.tapAction(Slot.Toggle(ClimateControl.Control.AC), zone))
        }
        assertEquals(-1, ClimatePages.stepDir(TapAction.STEP_DOWN))
        assertEquals(1, ClimatePages.stepDir(TapAction.STEP_UP))
        assertEquals(0, ClimatePages.stepDir(TapAction.MUTE))
        assertEquals(0, ClimatePages.stepDir(TapAction.PRESS))
    }

    @Test fun leftHandDriveHits() {
        // driver temperature first: its "−" at the bar's left end, its "+" at the place's right end
        assertEquals(ClimatePages.Hit(0, Slot.Temp(true), Zone.MINUS), hit(left + 10f))
        assertEquals(ClimatePages.Hit(0, Slot.Temp(true), Zone.PLUS), hit(slotLeft(1) - 10f))
        assertEquals(ClimatePages.Hit(0, Slot.Temp(true), Zone.MIDDLE), hit(slotLeft(0) + w / 2))
        // the finger on the inset outside the bar still counts as the end place
        assertEquals(ClimatePages.Hit(0, Slot.Temp(true), Zone.MINUS), hit(1f))
        assertEquals(ClimatePages.Hit(6, Slot.Temp(false), Zone.PLUS), hit(z.WIDTH - 1f))
        // fan "−" and "+", volume speaker in the middle
        assertEquals(Slot.Fan, hit(slotLeft(1) + 20f).slot); assertEquals(Zone.MINUS, hit(slotLeft(1) + 20f).zone)
        assertEquals(ClimatePages.Hit(5, Slot.Volume, Zone.MIDDLE), hit(slotLeft(5) + w / 2))
        assertEquals(ClimatePages.Hit(5, Slot.Volume, Zone.PLUS), hit(slotLeft(6) - 5f))
        assertEquals(ClimatePages.Hit(3, Slot.OpenClimate, Zone.MIDDLE), hit(z.WIDTH / 2f))
    }

    @Test fun rightHandDriveSwapsOnlyTheTemperatures() {
        // the driver's temperature is on the right, its "−" still on its left and "+" on its right
        assertEquals(ClimatePages.Hit(6, Slot.Temp(true), Zone.PLUS), hit(right - 10f, rhd = true))
        assertEquals(ClimatePages.Hit(6, Slot.Temp(true), Zone.MINUS), hit(slotLeft(6) + 10f, rhd = true))
        assertEquals(ClimatePages.Hit(0, Slot.Temp(false), Zone.MINUS), hit(left + 10f, rhd = true))
        // the fan and the volume are where they are in every car: over the car's own keys for them
        assertEquals(ClimatePages.Hit(1, Slot.Fan, Zone.MIDDLE), hit(slotLeft(1) + w / 2, rhd = true))
        assertEquals(ClimatePages.Hit(5, Slot.Volume, Zone.PLUS), hit(slotLeft(6) - 3f, rhd = true))
    }

    @Test fun everyPageAndSideHasMinusAndPlusOnEachAdjustablePlace() {
        for (page in 0 until ClimatePages.PAGES) for (rhd in listOf(false, true)) {
            val slots = ClimatePages.laidOut(page, rhd)
            val w = (right - left) / slots.size
            fun slotLeft(i: Int) = left + w * i
            assertEquals(Slot.OpenClimate, slots[slots.size / 2])       // the climate screen from every page
            for ((i, s) in slots.withIndex()) {
                assertEquals(s, hit(slotLeft(i) + w / 2, page, rhd).slot)
                if (!ClimatePages.adjustable(s)) continue
                assertEquals(TapAction.STEP_DOWN, hit(slotLeft(i) + 5f, page, rhd).let { ClimatePages.tapAction(it.slot, it.zone) })
                assertEquals(TapAction.STEP_UP, hit(slotLeft(i + 1) - 5f, page, rhd).let { ClimatePages.tapAction(it.slot, it.zone) })
            }
        }
        // the fan alone is held, for AUTO, and not where it has its "−" and "+"
        for (p in 0 until ClimatePages.PAGES) assertEquals(if (p == ClimatePages.CLIMATE) listOf<Slot>(Slot.Fan) else emptyList(), ClimatePages.page(p).filter { ClimatePages.holds(p, it) })
    }

    /** On the first page a temperature and the fan have no "−" and "+": the whole place is SYNC, or the climate on and off, the volume the speakers. */
    @Test fun theStepsAreOnTheThirdPageOnly() {
        fun does(page: Int, s: Slot, zone: Zone) = ClimatePages.tapAction(s, zone, ClimatePages.steps(page, s))
        for (zone in Zone.entries) {
            assertEquals(TapAction.SYNC, does(ClimatePages.CLIMATE, Slot.Temp(true), zone))
            assertEquals(TapAction.SYNC, does(ClimatePages.CLIMATE, Slot.Temp(false), zone))
            assertEquals(TapAction.POWER, does(ClimatePages.CLIMATE, Slot.Fan, zone))
            assertEquals(TapAction.MUTE, does(ClimatePages.CLIMATE, Slot.Volume, zone))
        }
        for (s in listOf(Slot.Temp(true), Slot.Temp(false), Slot.Fan, Slot.Volume)) {
            assertTrue(s in ClimatePages.page(ClimatePages.ADJUST))
            assertEquals(TapAction.STEP_DOWN, does(ClimatePages.ADJUST, s, Zone.MINUS)); assertEquals(TapAction.STEP_UP, does(ClimatePages.ADJUST, s, Zone.PLUS))
        }
    }

    @Test fun tapVersusSwipe() {
        val slop = ClimatePages.TAP_SLOP_PX
        assertEquals(Gesture.TAP, ClimatePages.gesture(0f, 0f))
        assertEquals(Gesture.TAP, ClimatePages.gesture(slop - 1, slop - 1))         // a wobbly tap is still a tap
        assertEquals(Gesture.TAP, ClimatePages.gesture(-(slop - 1), 3f))
        assertFalse(ClimatePages.swiping(slop - 1, 0f))                              // and the page doesn't move for it
        assertTrue(ClimatePages.swiping(slop, 2f))
        assertFalse(ClimatePages.swiping(slop + 5, slop + 10))                       // mostly down: not a swipe
        assertEquals(Gesture.NONE, ClimatePages.gesture(slop + 5, 0f))                // too short for a page, too far for a tap
        assertEquals(Gesture.NEXT_PAGE, ClimatePages.gesture(-ClimatePages.SWIPE_PX, 0f))
        assertEquals(Gesture.PREVIOUS_PAGE, ClimatePages.gesture(ClimatePages.SWIPE_PX + 30, 20f))
        assertEquals(Gesture.NONE, ClimatePages.gesture(0f, 40f))                     // up/down drags do nothing now
        assertTrue(slop <= 24f)                                                       // small: swipes start early
    }

    @Test fun valueShownAtOnce() {
        val r = Readings(driverT = 21.0, passengerT = 22.0, fan = 3, volume = 12, volumeMax = 40)
        assertEquals(21.5, ClimatePages.stepped(r, Slot.Temp(true), +1, false).driverT!!, 0.0)
        assertEquals(22.0, ClimatePages.stepped(r, Slot.Temp(true), +1, false).passengerT!!, 0.0)
        assertEquals(21.5, ClimatePages.stepped(r, Slot.Temp(false), -1, false).passengerT!!, 0.0)
        // °F: one shown degree
        val f = ClimatePages.stepped(r, Slot.Temp(true), +1, true).driverT!!
        assertEquals("71°", ClimateControl.tempDisplay(f, true))
        assertEquals(4, ClimatePages.stepped(r, Slot.Fan, +1, false).fan)
        assertEquals(2, ClimatePages.stepped(r, Slot.Fan, -1, false).fan)
        // fan "−" at 1: left as it is (the runner's fan-off behaviour decides: A/C off, or nothing)
        assertEquals(1, ClimatePages.stepped(r.copy(fan = 1), Slot.Fan, -1, false).fan)
        assertEquals(7, ClimatePages.stepped(r.copy(fan = 7), Slot.Fan, +1, false).fan)
        assertEquals(13, ClimatePages.stepped(r, Slot.Volume, +1, false).volume)
        assertEquals(0, ClimatePages.stepped(r.copy(volume = 0), Slot.Volume, -1, false).volume)
        assertEquals(40, ClimatePages.stepped(r.copy(volume = 40), Slot.Volume, +1, false).volume)
        // "+" while the speakers are off: the runner puts the remembered level back and reports it
        assertEquals(r.copy(muted = true), ClimatePages.stepped(r.copy(muted = true), Slot.Volume, +1, false))
        // unknown stays unknown
        assertNull(ClimatePages.stepped(Readings(), Slot.Temp(true), +1, false).driverT)
        assertNull(ClimatePages.stepped(Readings(), Slot.Fan, +1, false).fan)
        assertNull(ClimatePages.stepped(Readings(), Slot.Volume, +1, false).volume)
        assertEquals(r, ClimatePages.stepped(r, Slot.MaxAc, +1, false))
    }

    @Test fun steppedValuesAreHeldOverALaggingReading() {
        val shown = Readings(driverT = 22.0, passengerT = 20.0, fan = 4, volume = 13, volumeMax = 40)
        val read = Readings(driverT = 21.5, passengerT = 20.5, fan = 3, volume = 12, volumeMax = 40, airflow = 2)
        val kept = ClimatePages.held(read, shown, setOf(Held.DRIVER_T, Held.FAN))
        assertEquals(22.0, kept.driverT!!, 0.0); assertEquals(4, kept.fan)
        assertEquals(20.5, kept.passengerT!!, 0.0); assertEquals(12, kept.volume); assertEquals(2, kept.airflow)
        assertEquals(read, ClimatePages.held(read, shown, emptySet()))
        assertEquals(13, ClimatePages.held(read, shown, setOf(Held.VOLUME)).volume)
        assertEquals(Held.DRIVER_T, ClimatePages.heldFor(Slot.Temp(true)))
        assertEquals(Held.PASSENGER_T, ClimatePages.heldFor(Slot.Temp(false)))
        assertEquals(Held.FAN, ClimatePages.heldFor(Slot.Fan))
        assertEquals(Held.VOLUME, ClimatePages.heldFor(Slot.Volume))
        assertNull(ClimatePages.heldFor(Slot.OpenClimate))
    }

    @Test fun noChevronsOrDragNoteLeft() {
        for (p in 0 until ClimatePages.PAGES) for (s in ClimatePages.page(p))
            assertFalse(s.toString(), s.toString().lowercase().contains("chevron"))
        assertEquals("Climate", ClimatePages.look(Slot.OpenClimate, Readings(), false).text)
        assertTrue(ClimatePages.look(Slot.Volume, Readings(volume = 5), false).description.contains("plus"))
    }
}
