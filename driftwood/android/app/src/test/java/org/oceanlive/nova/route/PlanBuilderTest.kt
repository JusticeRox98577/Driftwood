package org.oceanlive.nova.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.charge.LatLon
import java.io.File
import java.nio.file.Files

class PlanBuilderTest {
    private val fit = EnergyModel.priorFit()
    private val dest = Place("Far away", 45.0, 12.0, "Far away, Somewhere, Country")
    private fun near(p: RouteProfile, kms: List<Double>) = CorridorChargers.project(kms.map { RouteTestData.chargerAt(it) }, p)

    @Test fun shortTripNeedsNoStop() {
        val p = RouteTestData.profile(120, 100f)
        val r = PlanBuilder.build(LatLon(45.0, 5.0), dest, p, SegmentWeather.none(p.size), fit, ChargeCurve.OCEAN_DEFAULT, emptyList(), 80.0, PlanOptions())
        assertTrue(r.feasible); assertTrue(r.stops.isEmpty())
        // ~22-23 kWh/100 km at 100 km/h on the priors: 120 km is ~25-30 kWh, ~25 % of 106.5 kWh
        assertTrue("energy ${r.energyKwh}", r.energyKwh in 20.0..35.0)
        assertEquals(80.0 - r.energyKwh / r.usableKwh * 100, r.arrivalSocPct, 0.01)
        assertTrue(r.cautiousArrivalPct < r.arrivalSocPct)          // planned with a margin
        assertEquals(72.0, r.driveMinutes, 0.5)
        assertTrue(r.notes.any { "typical Ocean" in it })
        assertTrue(r.socTrace.first().second == 80.0 && r.socTrace.last().first == p.totalKm)
    }

    @Test fun longTripGetsStopsAndArrivesAboveTheReserve() {
        val p = RouteTestData.profile(800, 115f, climbM = 300f)
        val r = PlanBuilder.build(LatLon(45.0, 5.0), dest, p, SegmentWeather.none(p.size), fit, ChargeCurve.OCEAN_DEFAULT,
            near(p, (1..15).map { it * 50.0 }), 90.0, PlanOptions(reservePct = 15.0, stopMinPct = 10.0))
        assertTrue(r.feasible)
        assertTrue(r.stops.size in 1..3)
        assertTrue("arrival ${r.cautiousArrivalPct}", r.cautiousArrivalPct >= 15.0)
        assertTrue(r.arrivalSocPct >= r.cautiousArrivalPct)
        for (s in r.stops) { assertTrue(s.departSocPct > s.arriveSocPct); assertTrue(s.chargeMinutes > 0) }
        assertTrue(r.chargeMinutes > 0)
        assertEquals(r.driveMinutes + r.chargeMinutes + r.detourMinutes + r.stops.size * StopPlanner.STOP_OVERHEAD_MIN, r.totalMinutes, 1e-9)
        val plan = PlanBuilder.toRoutePlan(r, "Far away")
        assertEquals(r.stops.size, plan.stops.size)
        assertEquals("low", plan.confidence)
        assertTrue(plan.feasible)
        assertEquals(p.totalKm, plan.distanceKm, 1e-9)
    }

    @Test fun headwindAndColdCostMore() {
        val p = RouteTestData.profile(200, 110f)
        val calm = PlanBuilder.build(LatLon(45.0, 5.0), dest, p, SegmentWeather.none(p.size), fit, ChargeCurve.OCEAN_DEFAULT, emptyList(), 90.0, PlanOptions())
        // Wind from the east (the road heads east): a headwind; and -5 C.
        val wp = WeatherPoint(45.0, 5.0, longArrayOf(0L), floatArrayOf(-5f), floatArrayOf(40f), floatArrayOf(90f))
        val wx = RouteEnergy.assign(p, listOf(wp), listOf(0.0), 0L, null)
        assertEquals(24.0, wx.headwindKmh[10].toDouble(), 0.5)               // 40 x 0.6
        val windy = PlanBuilder.build(LatLon(45.0, 5.0), dest, p, wx, fit, ChargeCurve.OCEAN_DEFAULT, emptyList(), 90.0, PlanOptions(metric = true))
        assertTrue(windy.energyKwh > calm.energyKwh * 1.2)
        assertTrue(windy.notes.any { "headwind" in it && "cold" in it })
    }

    /** Miles don't mean °F: the notes follow the one rule for temperatures (Units.fahrenheit). */
    @Test fun notesTakeTheTemperatureUnitByItself() {
        val p = RouteTestData.profile(200, 110f)
        val cold = RouteEnergy.assign(p, listOf(WeatherPoint(45.0, 5.0, longArrayOf(0L), floatArrayOf(-5f), floatArrayOf(40f), floatArrayOf(90f))), listOf(0.0), 0L, null)
        fun notes(o: PlanOptions, wx: SegmentWeather = cold, weather: Boolean = true) = PlanBuilder.build(LatLon(45.0, 5.0), dest, p, wx, fit,
            ChargeCurve.OCEAN_DEFAULT, emptyList(), 90.0, o, hasWeather = weather, seasonalTempC = 3.0).notes.joinToString(" ")
        val uk = PlanOptions(metric = false, fahrenheit = false)
        assertTrue(notes(uk), "cold (-5 °C)" in notes(uk) && "mph" in notes(uk))
        assertTrue("cold (23 °F)" in notes(PlanOptions(metric = false)))
        assertTrue("cold (-5 °C)" in notes(PlanOptions(metric = true)))
        val none = SegmentWeather.none(p.size)
        assertTrue("typical 3 °C" in notes(uk, none, weather = false))
        assertTrue("typical 37 °F" in notes(PlanOptions(), none, weather = false))
    }

    @Test fun infeasibleSaysWhere() {
        val p = RouteTestData.profile(900, 110f)
        val r = PlanBuilder.build(LatLon(45.0, 5.0), dest, p, SegmentWeather.none(p.size), fit, ChargeCurve.OCEAN_DEFAULT,
            near(p, listOf(100.0)), 60.0, PlanOptions(metric = true))
        assertFalse(r.feasible)
        assertTrue(r.stops.isEmpty())
        assertTrue(r.gapAtKm!! in 300.0..600.0)
        assertTrue(r.notes.first().startsWith("No fast charger within reach after about"))
        assertFalse(PlanBuilder.toRoutePlan(r, "x").feasible)
    }

    @Test fun cacheStoresAndExpires() {
        val dir = Files.createTempDirectory("route").toFile()
        try {
            val c = RouteCache(dir)
            assertTrue(c.put(RouteCache.Kind.WEATHER, "k", "hello", now = 1_000))
            assertEquals("hello", c.get(RouteCache.Kind.WEATHER, "k", now = 2_000))
            assertEquals(null, c.get(RouteCache.Kind.WEATHER, "k", now = 1_000 + 3_600_001))
            assertEquals("hello", c.get(RouteCache.Kind.WEATHER, "k", now = 1_000 + 3_600_001, allowStale = true))
            c.put(RouteCache.Kind.GEOCODE, "big", "x".repeat(5000))
            c.prune(maxBytes = 1000)
            assertEquals(null, c.get(RouteCache.Kind.GEOCODE, "big", allowStale = true))
            assertTrue(File(dir, "weather").exists())
        } finally { dir.deleteRecursively() }
    }
}
