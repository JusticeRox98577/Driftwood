package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ClimateControl.Control
import org.oceanlive.nova.icc.ClimatePages.Gesture
import org.oceanlive.nova.icc.ClimatePages.Slot
import org.oceanlive.nova.icc.ClimatePages.Tone
import org.oceanlive.nova.ui.BarSizes
import org.oceanlive.nova.ui.RailSizes

/** The climate display strip: exactly three pages, swipes only, the places on each page, looks, gestures, sizes. */
class ClimatePagesTest {

    @Test fun exactlyThreePagesAndNoSwapOrPageSwitch() {
        assertEquals(3, ClimatePages.PAGES)
        assertEquals(listOf("Climate", "Heat", "Air"), (0 until ClimatePages.PAGES).map { ClimatePages.title(it) })
        // nothing on any page swaps to Fisker's strip, switches the page, or presses anything underneath
        for (p in 0 until ClimatePages.PAGES) {
            val names = ClimatePages.page(p).map { it.toString().lowercase() }
            assertTrue(names.none { "swap" in it || "switch" in it || "fisker" in it || "shortcut" in it || "more" in it })
            assertEquals(ClimatePages.SLOTS, ClimatePages.page(p).size)
        }
    }

    @Test fun swipesChangeThePageWithinTheThree() {
        val t = ClimatePages.SWIPE_PX
        assertEquals(ClimatePages.HEAT, ClimatePages.afterSwipe(ClimatePages.CLIMATE, -t - 1))
        assertEquals(ClimatePages.AIR, ClimatePages.afterSwipe(ClimatePages.HEAT, -t - 1))
        assertEquals(ClimatePages.AIR, ClimatePages.afterSwipe(ClimatePages.AIR, -t - 1))            // never past the end
        assertEquals(ClimatePages.HEAT, ClimatePages.afterSwipe(ClimatePages.AIR, t + 1))
        assertEquals(ClimatePages.CLIMATE, ClimatePages.afterSwipe(ClimatePages.CLIMATE, 500f))
        assertEquals(ClimatePages.CLIMATE, ClimatePages.afterSwipe(ClimatePages.CLIMATE, -t + 1))   // too short
        for (dx in listOf(0f, 7f, -7f, 40f, -79f, 79f)) assertEquals(ClimatePages.HEAT, ClimatePages.afterSwipe(ClimatePages.HEAT, dx))
    }

    @Test fun gestures() {
        val t = ClimatePages.SWIPE_PX
        assertEquals(Gesture.NEXT_PAGE, ClimatePages.gesture(-t, 4f))
        assertEquals(Gesture.PREVIOUS_PAGE, ClimatePages.gesture(t + 20, 10f))
        assertEquals(Gesture.TAP, ClimatePages.gesture(3f, -2f))
        // up and down drags step nothing any more (the "−" and "+" do)
        assertEquals(Gesture.NONE, ClimatePages.gesture(2f, -40f))
        // a wobbling press in a moving car that went too far is neither a page change nor a tap
        assertEquals(Gesture.NONE, ClimatePages.gesture(40f, 10f))
        assertEquals(Gesture.NONE, ClimatePages.gesture(-60f, 15f))
        assertEquals(Gesture.NEXT_PAGE, ClimatePages.gesture(-100f, 60f))
    }

    @Test fun theClimatePage() {
        assertEquals(listOf(Slot.Temp(true), Slot.Fan, Slot.Toggle(Control.FRONT_DEFROST), Slot.OpenClimate,
            Slot.Toggle(Control.REAR_DEFROST), Slot.Volume, Slot.Temp(false)), ClimatePages.page(ClimatePages.CLIMATE))
    }

    @Test fun theHeatPage() {
        assertEquals(listOf(Slot.Seat(true), Slot.SeatCool(true), Slot.Toggle(Control.WHEEL_HEAT), Slot.OpenClimate,
            Slot.MaxAc, Slot.SeatCool(false), Slot.Seat(false)), ClimatePages.page(ClimatePages.HEAT))
        // seat cooling: greyed, and a tap only says so
        val cool = ClimatePages.look(Slot.SeatCool(true), ClimatePages.Readings(), false)
        assertEquals(Tone.UNAVAILABLE, cool.tone)
        assertEquals("Seat cooling isn't available yet", cool.description)
        assertFalse(ClimatePages.available(Slot.SeatCool(false)))
        assertNull(ClimatePages.control(Slot.SeatCool(true)))
    }

    @Test fun theAirPage() {
        assertEquals(listOf(Slot.Airflow(true), Slot.Toggle(Control.AC), Slot.Toggle(Control.RECIRC), Slot.OpenClimate,
            Slot.Toggle(Control.AUTO), Slot.Fan, Slot.Airflow(false)), ClimatePages.page(ClimatePages.AIR))
        // both airflow places send the driver's (confirmed) request: the sides are linked on this car
        assertEquals(Control.AIRFLOW, ClimatePages.control(Slot.Airflow(true)))
        assertEquals(Control.AIRFLOW, ClimatePages.control(Slot.Airflow(false)))
        assertEquals(3, ClimatePages.valueFor(Slot.Airflow(false), 2))
        assertEquals(1, ClimatePages.valueFor(Slot.Airflow(true), 5))
        assertEquals(1, ClimatePages.valueFor(Slot.Airflow(true), null))
        // both show the same reading
        val r = ClimatePages.Readings(airflow = 4)
        assertEquals(ClimatePages.look(Slot.Airflow(true), r, false).description, ClimatePages.look(Slot.Airflow(false), r, false).description)
    }

    @Test fun rightHandDriveMirrorsThePlaces() {
        for (p in 0 until ClimatePages.PAGES) {
            assertEquals(ClimatePages.page(p), ClimatePages.laidOut(p, rhd = false))
            if (p != ClimatePages.CLIMATE) assertEquals(ClimatePages.page(p).reversed(), ClimatePages.laidOut(p, rhd = true))
        }
        // the car's own keys under the first page are in the same order in every car: only the temperatures change ends
        val l = ClimatePages.laidOut(ClimatePages.CLIMATE, rhd = false); val r = ClimatePages.laidOut(ClimatePages.CLIMATE, rhd = true)
        assertEquals(listOf(Slot.Temp(false), Slot.Temp(true)), listOf(r.first(), r.last()))
        assertEquals(l.drop(1).dropLast(1), r.drop(1).dropLast(1))
        assertTrue(r.indexOf(Slot.Fan) < r.indexOf(Slot.Volume))
    }

    @Test fun everyValueSentIsOneClimateControlAllows() {
        for (p in 0 until ClimatePages.PAGES) for (s in ClimatePages.page(p)) {
            val c = ClimatePages.control(s) ?: continue
            if (s == Slot.Fan) continue                                       // the fan steps (ClimateControl.stepFan)
            for (level in listOf(null, 0, 1, 2, 3, 4, 5))
                assertNull("$s $level", ClimateControl.check(c, ClimatePages.valueFor(s, level), demo = false))
        }
        // Climate, temperatures, volume and MAX send no control of their own
        for (s in listOf(Slot.OpenClimate, Slot.Temp(true), Slot.Volume, Slot.MaxAc)) assertNull(ClimatePages.control(s))
    }

    @Test fun adjustablePlacesAreTemperatureFanAndVolume() {
        assertTrue(ClimatePages.adjustable(Slot.Temp(true)))
        assertTrue(ClimatePages.adjustable(Slot.Fan))
        assertTrue(ClimatePages.adjustable(Slot.Volume))
        assertFalse(ClimatePages.adjustable(Slot.Toggle(Control.AC)))
        assertFalse(ClimatePages.adjustable(Slot.OpenClimate))
    }

    @Test fun seatHeatGoesRoundItsLevels() {
        assertEquals(3, ClimatePages.seatNext(null))
        assertEquals(3, ClimatePages.seatNext(0))
        assertEquals(0, ClimatePages.seatNext(1))
        assertEquals(1, ClimatePages.seatNext(2))
        assertEquals(2, ClimatePages.seatNext(3))
        assertEquals(2, ClimatePages.seatNext(9))
        assertEquals(0, ClimatePages.valueFor(Slot.Seat(true), 1))
        assertEquals(1, ClimatePages.valueFor(Slot.Toggle(Control.RECIRC), 2))
        val r = ClimatePages.Readings(seats = mapOf(true to 2))
        assertEquals(2, ClimatePages.look(Slot.Seat(true), r, false).dots)
        assertEquals(Tone.ACTIVE, ClimatePages.look(Slot.Seat(true), r, false).tone)
        assertEquals(Tone.PLAIN, ClimatePages.look(Slot.Seat(false), r, false).tone)
        assertEquals(0, ClimatePages.look(Slot.Seat(false), r, false).dots)
    }

    @Test fun looksFollowTheReadings() {
        val r = ClimatePages.Readings(driverT = 20.0, passengerT = 32.5, fan = 3, volume = 12, volumeMax = 30,
            toggles = mapOf(Control.AC to true, Control.RECIRC to false))
        assertEquals("68°", ClimatePages.look(Slot.Temp(true), r, fahrenheit = true).text)
        assertEquals("20°", ClimatePages.look(Slot.Temp(true), r, fahrenheit = false).text)
        assertEquals("HI", ClimatePages.look(Slot.Temp(false), r, fahrenheit = true).text)
        assertEquals("3", ClimatePages.look(Slot.Fan, r, false).text)
        assertEquals("12", ClimatePages.look(Slot.Volume, r, false).text)
        assertTrue("12 of 30" in ClimatePages.look(Slot.Volume, r, false).description)
        assertEquals(Tone.ACTIVE, ClimatePages.look(Slot.Toggle(Control.AC), r, false).tone)
        assertEquals(Tone.PLAIN, ClimatePages.look(Slot.Toggle(Control.RECIRC), r, false).tone)
        assertEquals(Tone.PLAIN, ClimatePages.look(Slot.Toggle(Control.AUTO), r, false).tone)     // not read: plain
        assertEquals(Tone.PLAIN, ClimatePages.look(Slot.Temp(true), r, false).tone)
        assertEquals(Tone.PLAIN, ClimatePages.look(Slot.MaxAc, r, false).tone)
        assertEquals(Tone.ACTIVE, ClimatePages.look(Slot.MaxAc, r.copy(maxAc = true), false).tone)
        assertEquals("--°", ClimatePages.look(Slot.Temp(true), ClimatePages.Readings(), false).text)
        assertTrue(Tone.ACTIVE.alpha > Tone.PLAIN.alpha && Tone.PLAIN.alpha > Tone.UNAVAILABLE.alpha)
        assertEquals(.7f, Tone.PLAIN.alpha, .01f); assertEquals(.3f, Tone.UNAVAILABLE.alpha, .01f)
    }

    @Test fun readingsFromABatch() {
        assertEquals(ClimatePages.STATUS_PROPS.size, ClimatePages.STATUS_PROPS.distinct().size)
        // every reading is an exact, global VhalProps entry, few enough for one batched request
        for (p in ClimatePages.STATUS_PROPS) assertTrue(p, VhalProps.byName[p]?.global == true)
        assertTrue(ClimatePages.STATUS_PROPS.size <= VhalBridge.MAX_BATCH)
        assertNotNull(VhalBridge.batchCommands(ClimatePages.STATUS_PROPS.map { VhalProps.byName.getValue(it) }))
        val raw = listOf("22.0", "32.5", "3", "4", "1", "0", "1", "0", "1", "ERR x")
        val old = ClimatePages.Readings(volume = 9, seats = mapOf(false to 1), maxAc = true)
        val r = ClimatePages.readings(raw, old)
        assertEquals(22.0, r.driverT!!, 0.0); assertEquals(32.5, r.passengerT!!, 0.0)
        assertEquals(3, r.fan); assertEquals(4, r.airflow)
        assertEquals(true, r.toggles[Control.AC]); assertEquals(false, r.toggles[Control.AUTO])
        assertEquals("1: outside air", false, r.toggles[Control.RECIRC]); assertEquals(null, r.toggles[Control.WHEEL_HEAT])
        assertEquals(9, r.volume); assertEquals(mapOf(false to 1), r.seats); assertTrue(r.maxAc)
        assertNull(ClimatePages.readings(listOf("x", null, "9", "7"), old).fan)
        assertNull(ClimatePages.readings(listOf("x", null, "9", "7"), old).airflow)
    }

    /** The car says 0 while the cabin air recirculates and 1 for outside air; every other key says 1 for on. */
    @Test fun recirculationReadsTheOtherWayRound() {
        assertEquals(true, ClimatePages.recirculates("0")); assertEquals(false, ClimatePages.recirculates("1")); assertNull(ClimatePages.recirculates(null)); assertNull(ClimatePages.recirculates("2"))
        for (c in Control.entries) for (raw in listOf("0", "1")) assertEquals("$c", (raw == "1") != (c == Control.RECIRC), ClimatePages.isOn(c, raw))
    }

    @Test fun volumeIsTheAmplifiers() {
        assertEquals(VhalBridge.WriteRules.VOLUME_STATUS, ClimatePages.STATUS_PROPS[ClimatePages.VOLUME_INDEX])
        val raw = listOf("22.0", "32.5", "3", "4", "1", "0", "1", "0", "1", "0", "11")
        val old = ClimatePages.Readings(volume = 49, volumeMax = 160)
        val r = ClimatePages.readings(raw, old)
        assertEquals(11, r.volume); assertEquals(40, r.volumeMax)
        assertEquals("11", ClimatePages.look(Slot.Volume, r, false).text)
        assertTrue(ClimatePages.look(Slot.Volume, r, false).description.startsWith("Volume 11 of 40"))
        // not read: the old value (Android's, without the bridge) stays
        val r2 = ClimatePages.readings(raw.dropLast(1) + "ERR x", old)
        assertEquals(49, r2.volume); assertEquals(160, r2.volumeMax)
    }

    @Test fun statusParsing() {
        assertEquals(true, ClimatePages.onOff("1")); assertEquals(false, ClimatePages.onOff(" 0 "))
        assertEquals(true, ClimatePages.onOff("1.0")); assertNull(ClimatePages.onOff(null)); assertNull(ClimatePages.onOff("2"))
        assertEquals(21.5, ClimatePages.tempOf(" 21.5 ")!!, 0.0)
        assertNull(ClimatePages.tempOf("327.67")); assertNull(ClimatePages.tempOf(null)); assertNull(ClimatePages.tempOf("x"))
        assertEquals(3, ClimatePages.intOf("3.0", 0..7)); assertNull(ClimatePages.intOf("3.5", 0..7)); assertNull(ClimatePages.intOf("8", 0..7))
    }

    @Test fun placesAreAtLeast48dpAndFindable() {
        val z = ClimatePages.Sizes
        val min = z.minTouchPx()
        assertEquals(39, min)
        assertTrue(z.slotW() >= min)
        assertTrue(z.barH() >= min)
        assertTrue(z.barH() <= z.STRIP_H)
        assertTrue(z.mm(z.TEXT_PX) >= 4.5f)
        assertEquals(0, ClimatePages.slotAt(z.INSET + 1f, z.INSET.toFloat(), (z.WIDTH - z.INSET).toFloat()))
        assertEquals(ClimatePages.SLOTS - 1, ClimatePages.slotAt(z.WIDTH - z.INSET - 1f, z.INSET.toFloat(), (z.WIDTH - z.INSET).toFloat()))
        assertEquals(ClimatePages.SLOTS / 2, ClimatePages.slotAt(z.WIDTH / 2f + 1, z.INSET.toFloat(), (z.WIDTH - z.INSET).toFloat()))
        assertEquals(-1, ClimatePages.slotAt(1f, z.INSET.toFloat(), (z.WIDTH - z.INSET).toFloat()))
    }

    @Test fun theDocksStripIsOnByDefaultNowThatTheStripHasNoShortcuts() {
        assertTrue(ClimatePages.dockStripOn(saved = null, climateDisplay = true))
        assertTrue(ClimatePages.dockStripOn(saved = null, climateDisplay = false))
        assertTrue(ClimatePages.dockStripOn(saved = true, climateDisplay = true))
        assertFalse(ClimatePages.dockStripOn(saved = false, climateDisplay = true))      // the owner's choice wins
        assertFalse(ClimatePages.dockStripOn(saved = false, climateDisplay = false))
    }

    @Test fun aDockWithoutTheStripGivesTheRoomToTheKeys() {
        val with = RailSizes.of(690f, 5)
        val without = RailSizes.of(690f, 5, strip = false)
        assertEquals(0, without.slots)
        assertEquals(0f, without.foot)
        assertTrue(without.key >= with.key)
        val bar = BarSizes.of(652f, 5, strip = false)
        assertEquals(0, bar.slots)
        assertEquals(0f, bar.strip)
    }
}
