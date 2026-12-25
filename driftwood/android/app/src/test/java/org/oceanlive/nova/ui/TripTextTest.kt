package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.oceanlive.nova.car.ChargeSession
import org.oceanlive.nova.car.Trip
import org.oceanlive.nova.cluster.Units
import java.util.Calendar
import java.util.Locale

class TripTextTest {
    @Test fun efficiencyInBothUnits() {
        assertEquals("200", TripText.efficiency(200.0, Units.KM))
        // 200 Wh/km = 321.9 Wh/mi = 3.1 mi/kWh
        assertEquals("%.1f".format(3.1), TripText.efficiency(200.0, Units.MI))
        assertEquals("∞", TripText.efficiency(-50.0, Units.MI))   // net regen downhill
        assertEquals("–", TripText.efficiency(null, Units.KM))
        assertEquals("Wh/km", TripText.effUnit(Units.KM))
        assertEquals("mi/kWh", TripText.effUnit(Units.MI))
        assertEquals("%.1f".format(6.2), TripText.distance(10.0, Units.MI))
    }

    @Test fun weekAverageIsEnergyOverDistance() {
        val a = Trip(0, 1, 10.0, true, 2.0, 0.0)
        val b = Trip(0, 1, 30.0, true, 5.0, 1.0)
        val noPower = Trip(0, 1, 100.0, true, 0.0, 0.0)
        assertEquals(150.0, TripText.avgWhPerKm(listOf(a, b, noPower))!!, 1e-9)
        assertNull(TripText.avgWhPerKm(emptyList()))
    }

    @Test fun theOneThatUsedMostAndWhy() {
        val hour = 3_600_000L
        fun t(km: Double, kwh: Double, c: Double? = null, at: Long = 0) = Trip(at, at + hour, km, true, kwh, 0.0, outsideC = c)
        val cold = t(100.0, 26.0, -5.0, 3); val all = listOf(t(50.0, 8.0, 20.0), t(80.0, 13.0), cold, t(1.0, 1.5), t(60.0, 0.0))
        assertEquals("a short hop says little, and one nobody measured nothing", cold, TripText.hungriest(all)); assertNull("nothing to compare with", TripText.hungriest(all.take(1) + cold))
        assertEquals("100 km/h on average, -5 °C outside", TripText.why(cold, org.oceanlive.nova.cluster.Units.KM)); assertEquals("62 mph on average, 23 °F outside", TripText.why(cold, org.oceanlive.nova.cluster.Units.MI))
        assertNull(TripText.why(Trip(0, 1, 1.0, true, 0.0, 0.0), org.oceanlive.nova.cluster.Units.KM))
        val cal = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 13, 15, 30) }
        Calendar.getInstance().apply { timeInMillis = TripText.monthStart(cal.timeInMillis) }.let { assertEquals(1, it.get(Calendar.DAY_OF_MONTH)); assertEquals(Calendar.DECEMBER, it.get(Calendar.MONTH)); assertEquals(0, it.get(Calendar.HOUR_OF_DAY)) }
    }

    @Test fun priceAndCost() {
        assertEquals(0.32, TripText.parsePrice("0,32")!!, 1e-9)
        assertNull(TripText.parsePrice("abc"))
        assertNull(TripText.parsePrice("-1"))
        val c = ChargeSession(0, 1, 10.0)
        assertEquals(3.0, TripText.cost(c, 0.3)!!, 1e-9)
        assertEquals(1.0, TripText.cost(c.copy(cost = 1.0), 0.3)!!, 1e-9)   // the price when it charged
        assertNull(TripText.cost(c, null))
    }

    @Test fun weekStartsOnTheLocalesFirstDay() {
        val cal = Calendar.getInstance(Locale.UK).apply { set(2026, Calendar.DECEMBER, 13, 15, 30) } // a Sunday
        val start = Calendar.getInstance(Locale.UK).apply { timeInMillis = TripText.weekStart(cal.timeInMillis, Locale.UK) }
        assertEquals(Calendar.MONDAY, start.get(Calendar.DAY_OF_WEEK))
        assertEquals(7, start.get(Calendar.DAY_OF_MONTH))
        assertEquals(0, start.get(Calendar.HOUR_OF_DAY))
        val us = Calendar.getInstance(Locale.US).apply { timeInMillis = TripText.weekStart(cal.timeInMillis, Locale.US) }
        assertEquals(13, us.get(Calendar.DAY_OF_MONTH))
        assertEquals("1 h 5 min", TripText.duration(65 * 60_000L))
    }

    /** A trip on which no power was read used an unknown energy, not none. */
    @Test fun anEnergyNobodyMeasuredIsADash() {
        val t = org.oceanlive.nova.car.Trip(0, 1, 12.0, true, 0.0, 0.0)
        assertEquals(false, t.hasPower); assertEquals(true, t.copy(usedKwh = 2.1).hasPower)
        assertEquals("–", TripText.kwh(null, 2, " kWh")); assertEquals("2.10 kWh", TripText.kwh(2.1, 2, " kWh")); assertEquals("0.0", TripText.kwh(0.0, 1))
    }
}
