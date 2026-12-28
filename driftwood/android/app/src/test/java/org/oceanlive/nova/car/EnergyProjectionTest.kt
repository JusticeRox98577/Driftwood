package org.oceanlive.nova.car

import org.junit.Assert.*
import org.junit.Test
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.nav.energy.ChargeStop
import org.oceanlive.nova.route.EnergyParams
import org.oceanlive.nova.route.EnergySegment

internal fun exampleOutlook(metric: Boolean = false): OutlookState {
    val trip = OutlookTrip()
    val segments = (0..19).map {
        val height = listOf(0.0, 300.0, 100.0, 500.0, 800.0)
        EnergySegment(10.0, 105.0, height[it%5], height[(it+1)%5], 4.0, 12.0)
    }
    val profile = OutlookProfile(DoubleArray(21) { it*10.0 }, segments, EnergyParams.PRIOR, 106.0, true, true, true)
    val source = if (metric) "Approximate Driftwood route" else "Driftwood navigation"
    var chart: ArrivalOutlook? = null
    for (i in 0..10) chart = trip.update(200-i*5.0, 83-i*1.2, 31+i*.7, source, profile, i/40.0, 31.0)
    return OutlookState(chart)
}

class EnergyProjectionTest {
    @Test fun stablePlanAndSharedMarker() {
        val chart = exampleOutlook().chart!!
        assertEquals(31.0, chart.original.last().percent, .001)
        assertEquals(38.0, chart.future.last().percent, .001)
        assertEquals(chart.actual.last(), chart.future.first())
        assertEquals(50.0, chart.actual.last().km, .001)
        assertEquals(200.0, chart.future.last().km, .001)
        assertTrue(chart.effects!!.rows.first { it.name == "Wind" }.km < 0)
        assertTrue(chart.effects.rows.first { it.name == "Heating and cooling" }.km < 0)
    }

    @Test fun distanceFallbackAndRerouting() {
        val trip = OutlookTrip()
        assertNull(trip.update(100.0, 55.0, null, ""))
        val first = trip.update(95.0, 54.0, 24.0, "")!!
        assertEquals(2, first.future.size)
        val next = trip.update(75.0, 54.0, 30.0, "", resetDistance = true)!!
        assertEquals(first.original, next.original)
        assertEquals(5.0, next.actual.last().km, .001)
        assertNull(trip.update(0.0, 10.0, 10.0, ""))
        assertNull(trip.update(10.0, 10.0, Double.NaN, ""))
        assertTrue(compatibleRoute(121.0, 100.0))
        assertFalse(compatibleRoute(210.0, 100.0))
    }

    @Test fun chargeStopAndBoundedTrace() {
        val trip = OutlookTrip()
        val stop = ChargeStop("Stop", 0.0, 0.0, 50000.0, 15.0, 80.0, 20.0)
        val chart = trip.update(100.0, 30.0, 65.0, "", stops = listOf(stop))!!
        assertEquals(listOf(30.0, 15.0, 80.0, 65.0), chart.future.map { it.percent })
        for (i in 1..300) trip.update(100.0 - i*.3, 70.0, 65.0, "")
        assertTrue(trip.update(8.0, 69.0, 65.0, "")!!.actual.size <= 121)
    }

    @Test fun explainMissingForecastAndOmitUnknownFactors() {
        assertTrue(forecastReason(true, false, null, null, true).contains("CoastPlay"))
        assertTrue(forecastReason(true, false, 20.0, null, false).contains("battery"))
        assertTrue(forecastReason(true, true, 20.0, null, false).contains("recalculating"))
        assertNull(drivingEffects(null, null, null, Units.MI, EnergyParams.PRIOR))
        val effects = drivingEffects(70.0, 310.0, null, Units.KM, EnergyParams.PRIOR)!!
        assertEquals(1, effects.rows.size)
        assertTrue(effects.reference.contains("110 km/h"))
    }
}
