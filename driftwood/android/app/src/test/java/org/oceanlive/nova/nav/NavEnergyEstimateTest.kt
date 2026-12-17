package org.oceanlive.nova.nav

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.nav.energy.ReserveLevel
import org.oceanlive.nova.nav.guide.NavRoute
import org.oceanlive.nova.nav.guide.TestRoutes
import org.oceanlive.nova.route.EnergyModel
import org.oceanlive.nova.route.RouteTestData
import org.oceanlive.nova.route.RouteWeather
import org.oceanlive.nova.route.WeatherPoint

/** The Navigate card's arrival battery: shown as an estimate with its spread, judged on the cautious figure. */
class NavEnergyEstimateTest {
    private val fit = EnergyModel.priorFit()

    private fun navRoute(km: Double, min: Double): NavRoute {
        val (lat, lon, c) = TestRoutes.shape(listOf(Triple(1.0, 0.0, 1000.0)))
        val ms = JSONArray().put(TestRoutes.maneuver("start", c[0], km, min, "start")).put(TestRoutes.maneuver("destination", c[1], 0.0, 0.0, "end"))
        return NavRoute.fromGateway(JSONObject().put("polyline", TestRoutes.encode(lat, lon)).put("maneuvers", ms).put("km", km).put("min", min))
    }

    private fun cand(km: Int, kmh: Float = 110f) =
        NavEnergy.Candidate(navRoute(km.toDouble(), km / kmh * 60.0), RouteTestData.profile(km, kmh), NavApi.PROFILE_FASTEST)

    @Test fun theCardShowsTheSpreadAndWarnsOnTheCautiousFigure() {
        // a trip whose mean arrival clears the 15 % reserve but whose cautious arrival does not
        val inp = EnergyInputs(fit, 97.0, 6.0, 15.0, 10.0, 0.5)
        val km = (1..500).first { k ->
            val o = NavEnergy.options(listOf(cand(k)), inp).single()
            o.arrivalPct!! < 20 && o.arrivalPct!! >= 15.5
        }
        val o = NavEnergy.options(listOf(cand(km)), inp).single()
        assertTrue("mean ${o.arrivalPct}", o.arrivalPct!! >= 15.0)
        assertTrue(o.cautiousPct!! < o.arrivalPct!!)
        assertTrue(o.arrivalLowPct!! < o.arrivalPct!! && o.arrivalHighPct!! > o.arrivalPct!!)
        assertTrue(o.rangeText!!.startsWith("est. "))
        if (o.cautiousPct!! < 15.0) {
            assertEquals(ReserveLevel.BELOW_RESERVE, o.reserve)            // never a plain green while cautious is below
            assertTrue(o.warning!!, o.warning!!.startsWith("Could arrive with as little as"))
        }
        assertTrue(o.needsCharging)                                        // cautious arrival under reserve + 5
    }

    @Test fun noChargingPlanMeansAWarningNotAGreenEstimate() {
        val inp = EnergyInputs(fit, 97.0, 6.0, 15.0, 10.0, 0.5)
        val o = NavEnergy.options(listOf(cand(450)), inp).single()
        val failed = NavEnergy.noPlan(o, "Couldn't look up chargers along the route (the charger services didn't answer). Try again shortly.")
        assertEquals(NavEnergy.CHARGING_NEEDED, failed.warning)
        assertTrue(failed.reserve != ReserveLevel.OK)
        assertFalse(failed.needsCharging)
        assertTrue(failed.stopsNote!!.startsWith("Couldn't look up chargers"))
        val okBefore = o.copy(reserve = ReserveLevel.OK)
        assertEquals(ReserveLevel.BELOW_RESERVE, NavEnergy.noPlan(okBefore, null).reserve)
    }

    @Test fun theForecastAppliesToEachRoute() {
        // cold forecast along the route: more energy than the same route at a mild car temperature
        val p = RouteTestData.profile(200, 110f)
        val t0 = System.currentTimeMillis() / 1000
        fun wp(km: Double, temp: Float): WeatherPoint {
            val dLon = 1.0 / (111.195 * Math.cos(Math.toRadians(45.0)))
            return WeatherPoint(45.0, 5.0 + km * dLon, longArrayOf(t0 - 3600, t0, t0 + 3600, t0 + 7200, t0 + 10800),
                FloatArray(5) { temp }, FloatArray(5), FloatArray(5))
        }
        val cold = RouteWeather(listOf(wp(0.0, -10f), wp(100.0, -10f), wp(200.0, -10f)), 15.0)
        val mild = EnergyInputs(fit, 90.0, 15.0, 15.0, 10.0, 0.5)
        val withCold = mild.copy(weather = cold)
        val c = NavEnergy.Candidate(navRoute(200.0, 110.0), p, NavApi.PROFILE_FASTEST)
        val a = NavEnergy.options(listOf(c), mild, t0).single().kwh!!
        val b = NavEnergy.options(listOf(c), withCold, t0).single().kwh!!
        assertTrue("cold $b vs mild $a", b > a * 1.08)
        assertNotNull(withCold.condFor(p, t0).wxFor(p.size))
        assertEquals(-10.0, withCold.condFor(p, t0).wx!!.temp(100)!!, 1e-6)
    }

    @Test fun ecoProfilesAreCappedAtTheEcoTopSpeed() {
        assertEquals(NavApi.ECO_TOP_SPEED_KMH.toDouble(), NavEnergy.topSpeedOf(NavApi.PROFILE_ECO), 1e-9)
        assertEquals(0.0, NavEnergy.topSpeedOf(NavApi.PROFILE_FASTEST), 1e-9)
    }

    @Test fun rangeText() {
        assertEquals("est. 10–34%", NavEnergy.rangeText(10.2, 33.6))
        assertEquals(null, NavEnergy.rangeText(null, 3.0))
    }
}
