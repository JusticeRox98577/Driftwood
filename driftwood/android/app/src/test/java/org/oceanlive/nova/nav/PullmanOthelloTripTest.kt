package org.oceanlive.nova.nav

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.nav.guide.Fix
import org.oceanlive.nova.nav.guide.Guidance
import org.oceanlive.nova.nav.guide.NavFormat
import org.oceanlive.nova.route.ChargeCurve
import org.oceanlive.nova.route.EnergyModel
import org.oceanlive.nova.route.GatewayParse
import org.oceanlive.nova.route.Place
import org.oceanlive.nova.route.PlanBuilder
import org.oceanlive.nova.route.PlanOptions
import org.oceanlive.nova.route.ProfileBuilder
import org.oceanlive.nova.route.SegmentWeather
import org.oceanlive.nova.ui.RouteText

/**
 * The owner's trip, Pullman to Othello, WA, with real data: the public Valhalla's /route (auto; and with the gateway's
 * eco costing_options) and /trace_attributes, shaped by hardware/src/maps.ts compactTrip as the car receives them
 * (resources/route/pullman_othello_*.json; "_mi": asked in miles, as an imperial car does). Valhalla: 177.4 km,
 * 144.0 min; its alternates 233.9 km / 182.8 min and 191.8 km / 187.9 min. Every time Driftwood shows for the drive
 * must be the router's 144 min ("2 h 24"), never one of the slow alternates (~3 h).
 */
class PullmanOthelloTripTest {
    private fun res(n: String) = JSONObject(javaClass.classLoader!!.getResource("route/$n")!!.readText())
    private val fit = EnergyModel.priorFit()
    private fun inputs(soc: Double? = 80.0) = EnergyInputs(fit, soc, 2.0, 15.0, 10.0, 0.5, seasonalTemp = true)

    @Test fun navigatePreviewAndGuidanceShowTheRoutersTime() {
        for (u in listOf("", "_mi")) {
            val o = res("pullman_othello_fastest$u.json")
            val r = NavApi.parseRoute(o)
            assertEquals(144.0, r.totalMin, 0.5)
            assertEquals(177.45, r.totalKm, 0.1)                       // km whatever units were asked
            val g = Guidance(r, 0).update(Fix(r.lat[0], r.lon[0], 5.0, null, 0.0, 0L))
            assertEquals(144.0 * 60, g.remainingS, 60.0)
            assertEquals("2 h 24", NavFormat.duration(g.remainingS))
            val p = NavEnergy.profileOf(o)!!
            assertEquals(144.0, p.totalS / 60, 1.0)
            assertEquals(177.45, p.totalKm, 0.5)
        }
    }

    @Test fun ecoCostingRouteKeepsTheRoutersTime() {
        for (u in listOf("", "_mi")) {
            val o = res("pullman_othello_eco$u.json")
            val r = NavApi.parseRoute(o)
            assertEquals(144.1, r.totalMin, 0.5)
            val p = NavEnergy.profileOf(o, topSpeedKmh = NavEnergy.topSpeedOf(NavApi.PROFILE_ECO))!!
            assertEquals(144.1, p.totalS / 60, 1.0)                    // the 105 km/h cap is on the drag speed, not the ETA
        }
    }

    @Test fun fastestAndEcoCardsBothShowAbout144Minutes() {
        for (u in listOf("", "_mi")) for (soc in listOf(80.0, null)) {
            val inp = inputs(soc)
            val cands = NavEnergy.candidatesOf(res("pullman_othello_fastest$u.json"), NavApi.PROFILE_FASTEST, inp) +
                NavEnergy.candidatesOf(res("pullman_othello_eco$u.json"), NavApi.PROFILE_ECO, inp)
            assertEquals(4, cands.size)                               // fastest, its 2 alternates, eco
            assertEquals(187.9, cands[2].route.totalMin, 0.5)         // the 192 km alternate: less energy, 44 min slower
            val opts = NavEnergy.options(cands, inp)
            val fast = opts.first { it.kind == OptionKind.FASTEST }
            assertEquals(NavApi.PROFILE_FASTEST, fast.apiProfile)
            assertEquals(144.0, fast.minutes, 0.5)
            assertEquals("2 h 24", NavFormat.duration(fast.minutes * 60))
            for (o in opts) assertTrue("${o.kind} ${o.minutes}", o.minutes < 144.0 * (1 + org.oceanlive.nova.nav.energy.EcoRule.MAX_EXTRA_FRACTION))
            opts.firstOrNull { it.kind == OptionKind.ECO }?.let { eco ->
                assertEquals(NavApi.PROFILE_ECO, eco.apiProfile)       // the eco costing's own route, same time
                assertEquals(144.1, eco.minutes, 0.5)
            }
        }
    }

    @Test fun anUnscoredFastestRouteStillOwnsTheFastestCard() {
        val inp = inputs()
        val c = NavEnergy.candidatesOf(res("pullman_othello_fastest_mi.json"), NavApi.PROFILE_FASTEST, inp)
        val cands = listOf(NavEnergy.Candidate(c[0].route, null, c[0].apiProfile)) + c.drop(1)
        val opts = NavEnergy.options(cands, inp)
        assertEquals(1, opts.size)
        assertEquals(144.0, opts[0].minutes, 0.5)                     // not the 182.8 min alternate
    }

    @Test fun routeTabDrivingTimeIsTheRoutersTime() {
        for (u in listOf("", "_mi")) {
            val (raw, nav) = GatewayParse.route(res("pullman_othello_fastest$u.json").toString())
            assertEquals(144.0 * 60, raw.timeS, 30.0)
            assertEquals(177.45, raw.distanceKm, 0.1)
            assertTrue(nav.complete)
            val to = LatLon(46.8257, -119.1753)
            val p = ProfileBuilder.build(raw, to)
            val r = PlanBuilder.build(LatLon(46.7313, -117.1796), Place("Othello", to.lat, to.lon), p, SegmentWeather.none(p.size),
                fit, ChargeCurve.OCEAN_DEFAULT, emptyList(), 80.0, PlanOptions())
            assertEquals(144.0, r.driveMinutes, 1.0)
            assertEquals("2 h 24", RouteText.duration(r.driveMinutes + r.detourMinutes))
            assertEquals(144, PlanBuilder.toRoutePlan(r, "Othello").driveMinutes)
        }
    }
}
