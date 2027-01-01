package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ClimateControl.Control
import org.oceanlive.nova.icc.ClimatePages.Readings
import org.oceanlive.nova.icc.ClimatePages.Slot
import org.oceanlive.nova.icc.StockClimate

/** What the climate page shows right after a tap (ui/ClimateTaps.kt). */
class ClimateTapsTest {
    private val taps = ClimateTaps()
    private val read = Readings(driverT = 20.0, passengerT = 22.0, fan = 3, airflow = 1, seats = mapOf(true to 0), sync = false,
        toggles = mapOf(Control.AC to true, Control.AUTO to false, Control.RECIRC to false, Control.FRONT_DEFROST to false, Control.REAR_DEFROST to false))

    @Test fun aTapShowsAtOnceAndTheCarTakesOver() {
        val tap = taps.press(Slot.Toggle(Control.AUTO), 1, read, 0)!!
        assertEquals(true, taps.shown(read).toggles[Control.AUTO])
        assertEquals("the reading itself stays", false, read.toggles[Control.AUTO])
        taps.drop(tap)
        assertEquals(read, taps.shown(read))
    }

    @Test fun bothDefrostsShowOnlyWhatTheCarSays() {
        for (c in listOf(Control.FRONT_DEFROST, Control.REAR_DEFROST)) assertNull(taps.press(Slot.Toggle(c), 1, read, 0))
        assertNull("not read yet", taps.press(Slot.Toggle(Control.WHEEL_HEAT), 1, read, 0))
        assertEquals(read, taps.shown(read))
    }

    @Test fun quickStepsAddUp() {
        val first = taps.step(Slot.Fan, 1, read, false)!!
        val second = taps.step(Slot.Fan, 1, read, false)!!
        assertEquals(5, taps.shown(read).fan)
        taps.drop(first)
        assertEquals("the older tap's end leaves the newer one", 5, taps.shown(read).fan)
        taps.drop(second)
        assertEquals(3, taps.shown(read).fan)
    }

    @Test fun loweringTheFanPastOneShowsOff() {
        val one = read.copy(fan = 1)
        val tap = taps.step(Slot.Fan, -1, one, false)!!
        assertTrue(taps.shown(one).fanOff)
        taps.drop(tap)
        assertFalse(taps.shown(one).fanOff)
    }

    @Test fun linkedTemperaturesMoveTogether() {
        taps.step(Slot.Temp(true), 1, read, false)
        assertTrue(taps.shown(read).driverT!! > 20.0)
        assertEquals(22.0, taps.shown(read).passengerT!!, 0.0)
        // linked, the driver's is what both get, also where the two still read differently and the passenger's was tapped
        val linked = read.copy(sync = true); val both = ClimateTaps()
        both.step(Slot.Temp(false), 1, linked, false)
        assertEquals(20.5, both.shown(linked).driverT!!, 0.0); assertEquals(20.5, both.shown(linked).passengerT!!, 0.0)
    }

    @Test fun seatsAndAirShowTheLastTap() {
        taps.press(Slot.Seat(true), 3, read, 0); taps.press(Slot.Seat(true), 2, read, 1); taps.press(Slot.Airflow(true), 5, read, 2)
        val r = taps.shown(read)
        assertEquals(2, r.seats[true]); assertEquals(5, r.airflow)
    }

    /** The car's own value for it is the other way round: 1 is outside air. The page took it as it came and lit the key for fresh air. */
    @Test fun recirculateIsLitWhileTheAirRecirculates() {
        assertEquals(true, StockClimate.Readings(recirc = true).forPages().toggles[Control.RECIRC])
        assertEquals(true, org.oceanlive.nova.icc.StockClimateReader.decode { if (it == org.oceanlive.nova.icc.LiveCatalog.CLIMATE_STATUS[Control.RECIRC]) "0" else null }.recirc)
    }
}
