package org.oceanlive.nova.cluster

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle

class EfficiencyTest {
    @Test fun driveKwFlipsThePackSign() {
        // POWER_KW is positive into the pack; the display shows driving positive, regen negative
        assertEquals(30.0, Efficiency.driveKw(-30.0)!!, 0.0)
        assertEquals(-12.0, Efficiency.driveKw(12.0)!!, 0.0)
        assertNull(Efficiency.driveKw(null))
        assertTrue(Efficiency.regen(-12.0))
        assertFalse(Efficiency.regen(30.0))
        assertFalse(Efficiency.regen(null))
    }

    @Test fun instantEfficiency() {
        // 18 kW at 100 km/h = 180 Wh/km = about 290 Wh/mi
        assertEquals(180.0, Efficiency.instantWhPerKm(18.0, 100.0)!!, 1e-9)
        assertEquals("290", Efficiency.format(180.0, Units.MI))
        assertEquals("180", Efficiency.format(180.0, Units.KM))
        // regen: negative
        assertEquals(-200.0, Efficiency.instantWhPerKm(-10.0, 50.0)!!, 1e-9)
        // stopped or unknown: none
        assertNull(Efficiency.instantWhPerKm(5.0, 2.0))
        assertNull(Efficiency.instantWhPerKm(null, 50.0))
        assertNull(Efficiency.instantWhPerKm(5.0, null))
        assertEquals("–", Efficiency.format(null, Units.MI))
    }

    @Test fun units() {
        assertEquals(62.137, Units.MI.speed(100.0), 1e-3)
        assertEquals(100.0, Units.KM.speed(100.0), 0.0)
        assertEquals(Units.MI, Units.of(null))
        assertEquals(Units.KM, Units.of("km"))
        assertEquals("Wh/mi", Units.MI.efficiency)
    }

    @Test fun tripAverage() {
        val m = TripMeter()
        // one hour at 100 km/h and 20 kW, sampled each second: 100 km, 20 kWh
        var t = 0L
        m.add(t, 20.0, 100.0)
        repeat(3600) { t += 1000; m.add(t, 20.0, 100.0) }
        assertEquals(100.0, m.tripKm, 1e-6)
        assertEquals(200.0, m.tripWhPerKm!!, 1e-6)
        // the recent window only remembers the last 5 minutes: change the pace and it follows quickly
        repeat(300) { t += 1000; m.add(t, 10.0, 100.0) }
        assertEquals(100.0, m.recentWhPerKm!!, 1e-6)
        assertTrue(m.tripWhPerKm!! > 180.0)
    }

    @Test fun regenLowersTheAverage() {
        val m = TripMeter()
        var t = 0L
        m.add(t, 30.0, 60.0)
        repeat(60) { t += 1000; m.add(t, 30.0, 60.0) }   // 1 km at 500 Wh/km
        repeat(60) { t += 1000; m.add(t, -30.0, 60.0) }  // 1 km giving 500 Wh back
        assertEquals(0.0, m.tripWhPerKm!!, 1e-6)
    }

    @Test fun gapsAreSkippedNotGuessed() {
        val m = TripMeter()
        m.add(0, 20.0, 100.0)
        m.add(60_000, 20.0, 100.0)   // a minute without readings: not counted
        assertEquals(0.0, m.tripKm, 0.0)
        assertNull(m.tripWhPerKm)    // and too short to say anything yet
    }

    @Test fun theScreenModelShowsPowerAndEfficiency() {
        val s = NovaState(linkUp = true, vehicle = Vehicle(Gear.D, 10_000, true))
        val v = ClusterModel.view(s, mapOf(CarKeys.POWER_KW to -18.0), null, ClusterSettings(Units.MI))
        assertEquals(18.0, v.driveKw!!, 0.0)
        assertEquals(180.0, v.instantWhPerKm!!, 1e-9)
        assertEquals("62.1 mph: never less than the true speed", 63, v.speed)
        val regen = ClusterModel.view(s, mapOf(CarKeys.POWER_KW to 25.0), null)
        assertTrue(regen.regen)
    }
}
