package org.oceanlive.nova.nav

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.nav.energy.ReserveLevel
import org.oceanlive.nova.nav.guide.NavRoute
import org.oceanlive.nova.nav.guide.TestRoutes
import org.oceanlive.nova.nav.phone.PhoneTripRules
import org.oceanlive.nova.route.ChargeCurve
import org.oceanlive.nova.route.EnergyModel
import org.oceanlive.nova.route.RouteTestData
import org.oceanlive.nova.route.StopPlanner

/** A trip from the phone: the owner's stops are kept, the car works out how far to charge at each. */
class NavEnergyFixedStopsTest {
    private val fit = EnergyModel.priorFit()
    private val curve = ChargeCurve.OCEAN_DEFAULT

    /** A 3 km route with two "break" via points at 1 km and 2 km (scaled onto the 300 km profile: 100 and 200 km). */
    private fun route(legs: Int): NavRoute {
        val (lat, lon, c) = TestRoutes.shape(listOf(Triple(1.0, 0.0, 1000.0), Triple(1.0, 0.0, 1000.0), Triple(1.0, 0.0, 1000.0)))
        val ms = JSONArray()
        fun m(type: String, idx: Int, leg: Int) = ms.put(TestRoutes.maneuver(type, idx, 1.0, 10.0, type).put("leg", leg))
        if (legs == 3) {
            m("start", c[0], 0); m("waypoint", c[1], 0)
            m("start", c[1], 1); m("waypoint", c[2], 1)
            m("start", c[2], 2); m("destination", c[3], 2)
        } else { m("start", c[0], 0); m("destination", c[3], 0) }
        return NavRoute.fromGateway(JSONObject().put("polyline", TestRoutes.encode(lat, lon)).put("maneuvers", ms).put("km", 3.0).put("min", 180.0))
    }

    private val via = listOf(NavEnergy.FixedVia("Ritzville", 45.0, 5.0, 150.0), NavEnergy.FixedVia("Moses Lake", 45.1, 5.1, null))

    @Test fun keepsTheOwnersStopsAndComputesChargeTargets() {
        val inp = EnergyInputs(fit, 40.0, 15.0, 15.0, 10.0, 0.5)
        val o = NavEnergy.fixedOption(OptionKind.FASTEST, NavApi.PROFILE_FASTEST, route(3), RouteTestData.profile(300), via, inp, curve)
        assertEquals(listOf("Ritzville", "Moses Lake"), o.stops.map { it.name })
        assertFalse(o.needsCharging)                                              // the car's own charger search never runs
        for (s in o.stops) {
            assertTrue(s.alongM.isFinite())
            assertEquals(Math.ceil(s.chargeToPct), s.chargeToPct, 1e-9)           // whole percent (or the arrival %)
            assertTrue(s.chargeToPct >= s.arrivePct!! - 1e-9)
            assertTrue(s.chargeToPct <= 100.0)
        }
        assertTrue(o.stops.any { it.minutes > 0 })
        assertEquals(o.stops.sumOf { it.minutes } + 2 * StopPlanner.STOP_OVERHEAD_MIN, o.chargeMinutes, 1e-9)
        // judged cautiously, so on the mean the car arrives with at least the reserve
        assertTrue("${o.arrivalPct}", o.arrivalPct!! >= 15.0 - 0.5)
        assertEquals(ReserveLevel.OK, o.reserve)
        assertNull(o.warning)
    }

    @Test fun warnsWhenTheFirstStopIsOutOfReach() {
        val inp = EnergyInputs(fit, 12.0, 15.0, 15.0, 10.0, 0.5)
        val o = NavEnergy.fixedOption(OptionKind.FASTEST, NavApi.PROFILE_FASTEST, route(3), RouteTestData.profile(300), via, inp, curve)
        assertNotNull(o.warning)
        assertTrue(o.warning!!, o.warning!!.startsWith("You may reach Ritzville with"))
        assertTrue(o.reserve != ReserveLevel.OK)
    }

    @Test fun withoutABatteryReadingEachStopChargesToTheFallback() {
        val inp = EnergyInputs(fit, null, 15.0, 15.0, 10.0, 0.5)
        val o = NavEnergy.fixedOption(OptionKind.ECO, NavApi.PROFILE_ECO, route(3), RouteTestData.profile(300), via, inp, curve)
        assertTrue(o.stops.all { it.chargeToPct == PhoneTripRules.FALLBACK_CHARGE_TO_PCT })
        assertNotNull(o.stopsNote)
        assertEquals(OptionKind.ECO, o.kind)
        // a route reply without the stops' legs: the same fallback (never a made-up figure)
        val noLegs = NavEnergy.fixedOption(OptionKind.FASTEST, NavApi.PROFILE_FASTEST, route(1), RouteTestData.profile(300), via,
            inp.copy(socPct = 60.0), curve)
        assertTrue(noLegs.stops.all { it.chargeToPct == PhoneTripRules.FALLBACK_CHARGE_TO_PCT && it.alongM.isNaN() })
    }

    @Test fun noStopsIsJustTheRoute() {
        val inp = EnergyInputs(fit, 90.0, 15.0, 15.0, 10.0, 0.5)
        val o = NavEnergy.fixedOption(OptionKind.FASTEST, NavApi.PROFILE_FASTEST, route(1), RouteTestData.profile(100), emptyList(), inp, curve)
        assertTrue(o.stops.isEmpty())
        assertEquals(0.0, o.chargeMinutes, 1e-9)
        assertTrue(o.arrivalPct!! < 90.0)
    }
}
