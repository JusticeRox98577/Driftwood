package org.oceanlive.nova.nav

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.nav.energy.ChargeStop
import org.oceanlive.nova.nav.energy.ChargeStops
import org.oceanlive.nova.nav.energy.EnergyConditions
import org.oceanlive.nova.nav.energy.TripEnergy
import org.oceanlive.nova.nav.guide.NavRoute
import org.oceanlive.nova.nav.guide.TestRoutes
import org.oceanlive.nova.route.Confidence
import org.oceanlive.nova.route.EnergyModel
import org.oceanlive.nova.route.PlanResult
import org.oceanlive.nova.route.PlanStop
import org.oceanlive.nova.route.Place
import org.oceanlive.nova.route.RouteCharger
import org.oceanlive.nova.route.RouteTestData
import org.oceanlive.nova.route.StopPlanner

/** The Navigate battery feature's client/server mapping and the review fixes (pure parts). */
class NavEnergyMappingTest {
    private val fit = EnergyModel.priorFit()
    private val inp = EnergyInputs(fit, 50.0, null, 15.0, 10.0, 1.0)

    /** A straight 3 km route north; with [legs] = 3, two "waypoint" ends at 1 km and 2 km (Valhalla "break" via points). */
    private fun route(legs: Int, min: Double = 30.0): NavRoute {
        val (lat, lon, c) = TestRoutes.shape(listOf(Triple(1.0, 0.0, 1000.0), Triple(1.0, 0.0, 1000.0), Triple(1.0, 0.0, 1000.0)))
        val ms = JSONArray()
        fun m(type: String, idx: Int, leg: Int) = ms.put(TestRoutes.maneuver(type, idx, 1.0, 10.0, type).put("leg", leg))
        if (legs == 3) {
            m("start", c[0], 0); m("waypoint", c[1], 0)
            m("start", c[1], 1); m("waypoint", c[2], 1)
            m("start", c[2], 2); m("destination", c[3], 2)
        } else { m("start", c[0], 0); m("destination", c[3], 0) }
        return NavRoute.fromGateway(JSONObject().put("polyline", TestRoutes.encode(lat, lon)).put("maneuvers", ms).put("km", 3.0).put("min", min))
    }

    private fun plan(): PlanResult {
        val p = RouteTestData.profile(3)
        val s1 = PlanStop(RouteCharger(RouteTestData.chargerAt(1.0), 1.0, 0.3), 20.0, 80.0, 20.0)
        val s2 = PlanStop(RouteCharger(RouteTestData.chargerAt(2.0), 2.0, 0.3), 30.0, 70.0, 15.0)
        return PlanResult(LatLon(45.0, 5.0), Place("Dest", 45.0, 5.04), p, 50.0, 33.0, 25.0, listOf(s1, s2), true,
            10.0, 1.0, 30.0, 35.0, 6.0, Confidence.MEDIUM)
    }

    private fun option(r: NavRoute, kind: OptionKind = OptionKind.FASTEST) =
        RouteOption(kind, r, RouteTestData.profile(3), NavApi.PROFILE_FASTEST, 2.0, 40.0, needsCharging = true)

    @Test fun routeBodySendsViaAndProfileAndNoAlternatesWithVia() {
        val via = listOf(NavPlace("A", "", 45.1, 5.1), NavPlace("bad", "", Double.NaN, 5.0)) +
            (1..6).map { NavPlace("v$it", "", 45.0 + it, 5.0) }
        val b = NavApi.routeBody(45.0, 5.0, 90.0, NavPlace("D", "", 46.0, 6.0), null, false, via, NavApi.PROFILE_ECO, alternates = 2, locale = "en")
        assertEquals(NavApi.MAX_VIA, b.getJSONArray("via").length())       // NaN dropped, at most 5
        assertEquals(45.1, b.getJSONArray("via").getJSONObject(0).getDouble("lat"), 1e-9)
        assertEquals("eco", b.getString("profile"))
        assertFalse(b.has("alternates"))
        val f = NavApi.routeBody(45.0, 5.0, null, NavPlace("D", "", 46.0, 6.0), null, true, alternates = 5, locale = "en")
        assertFalse(f.has("profile")); assertFalse(f.has("via"))
        assertEquals(2, f.getInt("alternates"))
        assertEquals("mi", f.getString("units"))
    }

    @Test fun legEndsComeFromTheWaypointManeuvers() {
        val r = route(3)
        assertEquals(2, r.legEndM.size)
        assertEquals(1000.0, r.legEndM[0], 25.0)
        assertEquals(2000.0, r.legEndM[1], 25.0)
        assertEquals(0, route(1).legEndM.size)
    }

    @Test fun applyPlanCountsChargingAndOverheadNotTheDetourTwice() {
        val r = route(3, min = 40.0)
        val o = NavEnergy.applyPlan(option(route(1)), plan(), r, RouteTestData.profile(3), inp, more = false)
        assertEquals(20.0 + 15.0 + 2 * StopPlanner.STOP_OVERHEAD_MIN, o.chargeMinutes, 1e-9)
        assertEquals(40.0 + o.chargeMinutes, o.minutes, 1e-9)                // the route's time already drives the detours
        assertEquals(2, o.stops.size)
        assertTrue(o.stops.all { it.alongM.isFinite() })
        assertNull(o.stopsNote)
        assertFalse(o.needsCharging)
        // the car reaches the second stop above its 70 % target (it left the first at 80 %): from there, minus 2 km
        assertTrue("${o.arrivalPct}", o.arrivalPct!! in 78.0..80.0)
        assertTrue(o.stops[1].arrivePct!! > 70.0)
    }

    @Test fun applyPlanWithFewerLegsThanStopsFallsBackToThePlanner() {
        val o = NavEnergy.applyPlan(option(route(1)), plan(), route(1), RouteTestData.profile(3), inp, more = false)
        assertEquals(33.0, o.arrivalPct!!, 1e-9)                             // the planner's, not the last stop's 70 %
        assertEquals(20.0, o.stops[0].arrivePct!!, 1e-9)
        assertNotNull(o.stopsNote)
        val more = NavEnergy.applyPlan(option(route(1)), plan(), route(3), RouteTestData.profile(3), inp, more = true)
        assertTrue(more.stopsNote!!.contains("more than ${NavApi.MAX_VIA} stops"))
    }

    @Test fun aPlanWithoutStopsMeansNoChargingIsNeeded() {
        val o = option(route(1)).copy(reserve = org.oceanlive.nova.nav.energy.ReserveLevel.OK)
        assertNull(NavEnergy.withoutStops(o, plan()))
        // arriving between the reserve and 5 % above it: the planner needs no stop, so no "charging needed"
        val fine = NavEnergy.withoutStops(o, plan().copy(stops = emptyList()))!!
        assertFalse(fine.needsCharging)
        assertNull(fine.warning); assertEquals(NavEnergy.NO_STOP_NEEDED, fine.stopsNote)
        assertNull("the reserve warning says it already", NavEnergy.withoutStops(o.copy(warning = "Could arrive low"), plan().copy(stops = emptyList()))!!.stopsNote)
        assertEquals(org.oceanlive.nova.nav.energy.ReserveLevel.OK, fine.reserve)
        val none = NavEnergy.withoutStops(o, plan().copy(stops = emptyList(), feasible = false, notes = listOf("No charger found.")))!!
        assertEquals(NavEnergy.CHARGING_NEEDED, none.warning)
        assertEquals("No charger found.", none.stopsNote)
    }

    @Test fun anAlternatePickedAsEcoIsAskedForAsEcoFromThenOn() {
        fun cand(kmh: Float) = NavEnergy.Candidate(
            NavRoute.fromGateway(JSONObject().put("polyline", TestRoutes.encode(doubleArrayOf(45.0, 45.0), doubleArrayOf(5.0, 5.01)))
                .put("maneuvers", JSONArray().put(TestRoutes.maneuver("start", 0, 200.0, 200 / kmh * 60.0, "start"))
                    .put(TestRoutes.maneuver("destination", 1, 0.0, 0.0, "end")))
                .put("km", 200.0).put("min", 200 / kmh * 60.0)),
            RouteTestData.profile(200, kmh), NavApi.PROFILE_FASTEST)      // both from the fastest reply
        val opts = NavEnergy.options(listOf(cand(125f), cand(106f)), inp.copy(socPct = 90.0))
        assertEquals(2, opts.size)
        assertEquals(NavApi.PROFILE_FASTEST, opts[0].apiProfile)
        assertEquals(OptionKind.ECO, opts[1].kind)
        assertEquals(NavApi.PROFILE_ECO, opts[1].apiProfile)
        assertFalse(opts[1].capped)                                           // its own estimate has no top speed
        assertTrue(NavEnergy.applyPlan(opts[1], plan(), route(3), RouteTestData.profile(3), inp, more = false).capped)
    }

    @Test fun aSlowOptionalRouteIsNotWaitedFor() = kotlinx.coroutines.runBlocking {
        val slow = kotlinx.coroutines.CompletableDeferred<String?>()
        assertNull(NavEnergy.optional(slow, waitMs = 20))
        assertTrue(slow.isCancelled)
        assertEquals("eco", NavEnergy.optional(kotlinx.coroutines.CompletableDeferred<String?>("eco"), waitMs = 20))
        assertNull(NavEnergy.optional(kotlinx.coroutines.CompletableDeferred<String?>(null as String?), waitMs = 20))
    }

    @Test fun ecoLineIsRecomputedAfterCharging() {
        val fast = option(route(1, 30.0)).copy(arrivalPct = 20.0, chargeMinutes = 0.0, stops = emptyList())
        val eco = option(route(1, 36.0), OptionKind.ECO).copy(arrivalPct = 29.0, delta = "stale")
        assertEquals("+6 min, +9% battery", NavEnergy.withDelta(listOf(fast, eco))[1].delta)
        // with stops: charging time is what differs, not the arrival %
        val stop = ChargeStop("C", 45.0, 5.0, 1000.0, 10.0, 80.0, 25.0)
        val f2 = fast.copy(stops = listOf(stop), chargeMinutes = 29.0, arrivalPct = 60.0)
        val e2 = eco.copy(stops = listOf(stop), chargeMinutes = 19.0, arrivalPct = 55.0)
        assertEquals("−4 min, 10 min less charging", NavEnergy.compare(f2, e2))
    }

    @Test fun stopCardClearsWhenChargedParkedJustShortOfTheStop() {
        val stop = ChargeStop("C", 45.0, 5.0, 10_000.0, 12.0, 80.0, 25.0)
        assertEquals(stop to true, ChargeStops.cardFor(listOf(stop), 9_950.0, 50.0))
        assertNull(ChargeStops.cardFor(listOf(stop), 9_950.0, 79.6))
    }

    @Test fun rerouteKeepsOnlyStopsNotVisited() {
        val a = ChargeStop("A", 45.0, 5.0, 10_000.0, 12.0, 80.0, 25.0)
        val b = ChargeStop("B", 45.5, 5.5, 50_000.0, 20.0, 70.0, 15.0)
        val n = ChargeStop("N", 46.0, 6.0, Double.NaN, null, 60.0, 10.0)
        // left the charger's car park still 150 m short of its leg end: not routed back through it
        assertEquals(listOf(b, n), ChargeStops.ahead(listOf(a, b, n), 9_850.0, setOf(a.key)))
        assertEquals(listOf(a, b, n), ChargeStops.ahead(listOf(a, b, n), 9_850.0, emptySet()))
        assertEquals(a.key, a.copy(alongM = 123.0).key)                      // same stop after a reroute
    }

    @Test fun chargingMinutesLeft() {
        val a = ChargeStop("A", 45.0, 5.0, 10_000.0, 20.0, 80.0, 30.0)
        val b = ChargeStop("B", 45.5, 5.5, 50_000.0, 20.0, 70.0, 15.0)
        assertEquals(30.0 + 4 + 15.0 + 4, ChargeStops.minutesLeft(listOf(a, b), null, 50.0, 4.0), 1e-9)
        assertEquals(15.0 + 4 + 15.0, ChargeStops.minutesLeft(listOf(b), a, 50.0, 4.0), 1e-9)   // half charged at A
    }

    @Test fun socSourceStaysPutAndUnknownKmIsNotFree() {
        assertEquals(60.0 to TripEnergy.SOC_HEAD, TripEnergy.pickSoc(60.0, 58.0, 0))
        assertEquals(58.0 to TripEnergy.SOC_OBD, TripEnergy.pickSoc(60.0, 58.0, TripEnergy.SOC_OBD))
        assertEquals(58.0 to TripEnergy.SOC_OBD, TripEnergy.pickSoc(Double.NaN, 58.0, TripEnergy.SOC_HEAD))
        assertNull(TripEnergy.pickSoc(null, 0.0, 0))
        val p = RouteTestData.profile(10)
        val c = EnergyConditions.of(fit, null)
        assertTrue(TripEnergy.energyKwh(p, c, Double.NaN, 5.0).isNaN())
        val (at, _) = ChargeStops.arrivals(80.0, listOf(ChargeStop("A", 0.0, 0.0, Double.NaN, null, 70.0, 10.0)), listOf(Double.NaN),
            p.totalKm, c.usableKwh) { x, y -> TripEnergy.energyKwh(p, c, x, y) }
        assertTrue(at.isEmpty())                                              // skipped, not "arrives with 80 %"
    }
}
