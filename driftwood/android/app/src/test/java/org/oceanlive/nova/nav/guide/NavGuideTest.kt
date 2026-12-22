package org.oceanlive.nova.nav.guide

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.nav.Turn
import org.oceanlive.nova.nav.guide.TestRoutes.fix

class Polyline6Test {
    @Test fun decodesGooglesExampleAtPrecision5() {
        val p = Polyline6.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@", precision = 5)
        assertEquals(3, p.size)
        assertEquals(38.5, p.lat[0], 1e-9); assertEquals(-120.2, p.lon[0], 1e-9)
        assertEquals(40.7, p.lat[1], 1e-9); assertEquals(-120.95, p.lon[1], 1e-9)
        assertEquals(43.252, p.lat[2], 1e-9); assertEquals(-126.453, p.lon[2], 1e-9)
    }

    @Test fun roundTripsPrecision6() {
        val lat = doubleArrayOf(52.123456, 52.123999, -33.9, 0.0)
        val lon = doubleArrayOf(4.654321, 4.655, 151.2, -0.000001)
        val p = Polyline6.decode(TestRoutes.encode(lat, lon))
        assertEquals(4, p.size)
        for (i in lat.indices) { assertEquals(lat[i], p.lat[i], 1e-7); assertEquals(lon[i], p.lon[i], 1e-7) }
    }

    @Test fun badInputStopsCleanly() {
        assertEquals(0, Polyline6.decode("").size)
        assertEquals(0, Polyline6.decode("_").size)   // a half point is dropped, not a crash
    }

    @Test fun cumulativeMetres() {
        val (lat, lon, _) = TestRoutes.shape(listOf(Triple(1.0, 0.0, 1000.0)))
        val c = Polyline6.cumulativeM(Polyline6.Points(lat, lon))
        assertEquals(0.0, c[0], 0.0)
        assertEquals(1000.0, c.last(), 1.0)
    }
}

class ManeuverMapTest {
    @Test fun typesToArrows() {
        assertEquals(Turn.RIGHT, ManeuverMap.turn("right"))
        assertEquals(Turn.SLIGHT_LEFT, ManeuverMap.turn("stay_left"))
        assertEquals(Turn.SHARP_RIGHT, ManeuverMap.turn("sharp_right"))
        assertEquals(Turn.U_TURN, ManeuverMap.turn("uturn_left"))
        assertEquals(Turn.EXIT_RIGHT, ManeuverMap.turn("exit_right"))
        assertEquals(Turn.EXIT_LEFT, ManeuverMap.turn("ramp_left"))
        assertEquals(Turn.MERGE, ManeuverMap.turn("merge_left"))
        assertEquals(Turn.ROUNDABOUT, ManeuverMap.turn("roundabout_enter"))
        assertEquals(Turn.ARRIVE, ManeuverMap.turn("destination_right"))
        assertEquals(Turn.ARRIVE, ManeuverMap.turn("waypoint"))
        assertEquals(Turn.STRAIGHT, ManeuverMap.turn("continue"))
        assertEquals(Turn.STRAIGHT, ManeuverMap.turn("something_new"))
    }

    @Test fun destinationIsNotAStop() {
        assertTrue(ManeuverMap.isDestination("destination_left"))
        assertFalse(ManeuverMap.isDestination("waypoint"))
        assertTrue(ManeuverMap.isArrival("waypoint_right"))
    }

    @Test fun laneArrows() {
        assertEquals(Turn.LEFT, ManeuverMap.laneArrow(NavLane(listOf("straight", "left"), true, true, "left")))
        assertEquals(Turn.STRAIGHT, ManeuverMap.laneArrow(NavLane(listOf("straight", "left"), false, false, null)))
        assertEquals(Turn.SLIGHT_RIGHT, ManeuverMap.laneTurn("slight right"))
        assertEquals(Turn.U_TURN, ManeuverMap.laneTurn("uturn"))
    }

    @Test fun lanesOnlyWhenSomeAreWrong() {
        val ok = NavLane(listOf("straight"), true, false, "straight")
        val wrong = NavLane(listOf("left"), false, false, null)
        assertFalse(ManeuverMap.lanesWorthShowing(listOf(ok, ok)))
        assertTrue(ManeuverMap.lanesWorthShowing(listOf(wrong, ok)))
        assertFalse(ManeuverMap.lanesWorthShowing(listOf(ok)))
    }
}

class NavRouteTest {
    @Test fun parsesGatewayAnswer() {
        val r = TestRoutes.lShape()
        assertEquals(3, r.steps.size)
        assertEquals(1800.0, r.totalM, 2.0)
        assertEquals(1.8, r.totalKm, 1e-9)
        assertEquals(0.0, r.stepM[0], 0.0)
        assertEquals(1000.0, r.stepM[1], 1.0)
        assertEquals("Oak Avenue", r.steps[1].street)
        assertEquals(Turn.RIGHT, r.steps[1].turn)
        assertNull(r.steps[0].verbalAlert)
        assertEquals("You have arrived at your destination.", r.steps[2].verbalPre)
    }

    @Test fun speedLimits() {
        val r = TestRoutes.lShape()
        assertEquals(50, r.speedLimitAt(10.0)?.kmh)
        assertNull(r.speedLimitAt(1200.0)?.kmh)   // unknown after 1 km
    }

    @Test fun lanesExitAndNoLimit() {
        val (lat, lon, c) = TestRoutes.shape(listOf(Triple(1.0, 0.0, 400.0)))
        val lanes = JSONArray()
            .put(JSONObject().put("indications", JSONArray().put("left")).put("valid", false).put("active", false).put("valid_indication", JSONObject.NULL))
            .put(JSONObject().put("indications", JSONArray().put("straight").put("right")).put("valid", true).put("active", true).put("valid_indication", "right"))
        val o = JSONObject().put("polyline", TestRoutes.encode(lat, lon)).put("km", 0.4).put("min", 1)
            .put("maneuvers", JSONArray()
                .put(TestRoutes.maneuver("start", 0, 0.4, 1.0, "Drive north."))
                .put(TestRoutes.maneuver("exit_right", c[1], 0.0, 0.0, "Take exit 12.", lanes = lanes)
                    .put("exit", JSONObject().put("number", "12").put("toward", "Airport"))))
            .put("speed_limits", JSONArray().put(JSONObject().put("km_from_start", 0).put("kmh", "none")))
        val r = NavRoute.fromGateway(o)
        val s = r.steps[1]
        assertEquals("12", s.exitNumber); assertEquals("Airport", s.exitToward)
        assertEquals(2, s.lanes.size)
        assertFalse(s.lanes[0].valid)
        assertEquals("right", s.lanes[1].validIndication)
        assertEquals(0, r.speedLimitAt(0.0)?.kmh)
    }

    @Test(expected = IllegalArgumentException::class)
    fun emptyShapeRefused() { NavRoute.fromGateway(JSONObject().put("polyline", "")) }
}

class GuidanceTest {
    @Test fun progressesThroughManeuversAndArrives() {
        val r = TestRoutes.lShape()
        val g = Guidance(r, 0)
        var t = 0.0
        // north along Main Street
        var s = g.update(fix(0.0, 0.0, t, bearing = 0.0))
        assertEquals(1, s.nextIdx)
        assertEquals(1000.0, s.distToNextM, 3.0)
        var prev = s.distToNextM
        for (n in 50..950 step 50) {
            t += 3.3
            s = g.update(fix(n.toDouble(), 3.0, t, bearing = 0.0))   // 3 m to the side: snapped onto the road
            assertTrue(s.matched)
            assertEquals(1, s.nextIdx)
            assertTrue(s.distToNextM < prev); prev = s.distToNextM
            assertFalse(s.offRoute)
        }
        assertEquals(50.0, s.distToNextM, 3.0)
        // round the corner: next is the destination
        t += 4; s = g.update(fix(1000.0, 20.0, t, bearing = 90.0))
        assertEquals(2, s.nextIdx)
        assertEquals(780.0, s.distToNextM, 5.0)
        for (e in 100..760 step 60) { t += 4; s = g.update(fix(1000.0, e.toDouble(), t, bearing = 90.0)) }
        assertFalse(s.arrived)
        t += 3; s = g.update(fix(1000.0, 790.0, t, speed = 3.0, bearing = 90.0))
        assertTrue(s.arrived)
        assertEquals(0.0, s.remainingM, 15.0)
    }

    @Test fun remainingTimeShrinks() {
        val r = TestRoutes.lShape()
        val g = Guidance(r, 0)
        val a = g.update(fix(0.0, 0.0, 0.0)).remainingS
        val b = g.update(fix(500.0, 0.0, 30.0, bearing = 0.0)).remainingS
        assertEquals(180.0, a, 1.0)      // 1.5 + 1.5 min
        assertEquals(135.0, b, 2.0)      // half of the first step left
    }

    @Test fun snapsToTheRoadNotAParallelOneTheOtherWay() {
        // a U-shaped route: up 500 m, across 40 m, back down 500 m. Driving back down must not snap to the way up.
        val (lat, lon, c) = TestRoutes.shape(listOf(Triple(1.0, 0.0, 500.0), Triple(0.0, 1.0, 40.0), Triple(-1.0, 0.0, 500.0)))
        val o = JSONObject().put("polyline", TestRoutes.encode(lat, lon)).put("km", 1.04).put("min", 2)
            .put("maneuvers", JSONArray()
                .put(TestRoutes.maneuver("start", 0, 0.5, 1.0, "Drive north."))
                .put(TestRoutes.maneuver("right", c[1], 0.04, 0.1, "Turn right."))
                .put(TestRoutes.maneuver("right", c[2], 0.5, 1.0, "Turn right."))
                .put(TestRoutes.maneuver("destination", c[3], 0.0, 0.0, "Arrived.")))
        val g = Guidance(NavRoute.fromGateway(o), 0)
        var t = 0.0
        for (n in 0..500 step 50) { t += 3; g.update(fix(n.toDouble(), 0.0, t, bearing = 0.0)) }
        t += 3; g.update(fix(500.0, 20.0, t, bearing = 90.0))
        t += 3; val s = g.update(fix(400.0, 22.0, t, bearing = 180.0))   // halfway between the two legs, heading south
        assertTrue("along ${s.alongM}", s.alongM > 600)                     // on the way down, not back on the way up
        assertEquals(3, s.nextIdx)
    }

    @Test fun nextStepAndRemainingHelpers() {
        val r = TestRoutes.lShape()
        assertEquals(1, Guidance.nextStep(r, 0.0))
        assertEquals(1, Guidance.nextStep(r, 990.0))
        assertEquals(2, Guidance.nextStep(r, 996.0))   // within 5 m of the turn counts as passed
        assertEquals(-1, Guidance.nextStep(r, 1799.0))
    }
}

class OffRouteTest {
    private val r = TestRoutes.lShape()

    @Test fun offAfterFiveSecondsFarAndHeadingAway() {
        val g = Guidance(r, 0)
        var t = 20.0
        for (n in 0..300 step 30) { t += 2; assertFalse(g.update(fix(n.toDouble(), 0.0, t, bearing = 0.0)).offRoute) }
        // a wrong turn west at 300 m: drifting away at 15 m/s
        var s: GuidanceState? = null
        var offAt = -1.0
        for (k in 1..10) {
            t += 1; s = g.update(fix(300.0, -15.0 * k, t, bearing = 270.0))
            if (s.offRoute && offAt < 0) offAt = t
        }
        assertTrue(s!!.offRoute)
        // the wrong turn starts at t = 42; more than 50 m away from k=4 (60 m), held for 5 s -> t = 51
        assertTrue("off at $offAt", offAt in 49.0..53.0)
    }

    @Test fun notOffWhenParallelAndClose() {
        val o = OffRoute(0)
        val near = Match(0, 100.0, 70.0, 0.0, 0.0, 0.0)   // 70 m beside the road, same direction
        var off = false
        for (k in 0..10) off = o.update(Fix(0.0, 0.0, 5.0, 2.0, 15.0, 20_000L + k * 1000L), near)
        assertFalse(off)
    }

    @Test fun farAwayIsOffWhateverTheHeading() {
        val o = OffRoute(0)
        val far = Match(0, 100.0, 140.0, 0.0, 0.0, 0.0)
        var off = false
        for (k in 0..6) off = o.update(Fix(0.0, 0.0, 5.0, 0.0, 15.0, 20_000L + k * 1000L), far)
        assertTrue(off)
    }

    @Test fun graceSlowAndBadFixesIgnored() {
        val far = Match(0, 100.0, 300.0, 0.0, 0.0, 0.0)
        val grace = OffRoute(0)
        for (k in 0..8) assertFalse(grace.update(Fix(0.0, 0.0, 5.0, 90.0, 15.0, k * 1000L), far))   // first 10 s of a route
        val slow = OffRoute(0)
        for (k in 0..10) assertFalse(slow.update(Fix(0.0, 0.0, 5.0, 90.0, 1.5, 20_000L + k * 1000L), far))   // car park speed
        val bad = OffRoute(0)
        for (k in 0..10) assertFalse(bad.update(Fix(0.0, 0.0, 80.0, 90.0, 15.0, 20_000L + k * 1000L), far))   // 80 m accuracy
    }

    @Test fun backOnRouteClears() {
        val o = OffRoute(0)
        val far = Match(0, 100.0, 140.0, 0.0, 0.0, 0.0)
        for (k in 0..6) o.update(Fix(0.0, 0.0, 5.0, 0.0, 15.0, 20_000L + k * 1000L), far)
        assertTrue(o.off)
        assertFalse(o.update(Fix(0.0, 0.0, 5.0, 0.0, 15.0, 28_000L), Match(0, 100.0, 4.0, 0.0, 0.0, 0.0)))
    }

    @Test fun deviationVerdict() {
        val f = Fix(0.0, 0.0, 5.0, 90.0, 15.0, 0)
        assertFalse(OffRoute.deviating(f, Match(0, 0.0, 30.0, 0.0, 0.0, 0.0)))
        assertTrue(OffRoute.deviating(f, Match(0, 0.0, 60.0, 0.0, 0.0, 0.0)))     // 60 m and 90° off the road's direction
        assertFalse(OffRoute.deviating(f.copy(bearing = 10.0), Match(0, 0.0, 60.0, 0.0, 0.0, 0.0)))
        assertFalse(OffRoute.deviating(f.copy(accuracyM = 40.0), Match(0, 0.0, 70.0, 0.0, 0.0, 0.0)))   // within 2 × accuracy
        assertTrue(OffRoute.deviating(f, null))
    }
}

class RerouteGateTest {
    @Test fun throttlesAndBacksOff() {
        val g = RerouteGate()
        assertTrue(g.mayAsk(0)); g.asked(0)
        assertFalse(g.mayAsk(5_000))
        assertTrue(g.mayAsk(10_000)); g.asked(10_000)
        assertFalse(g.failed()); assertFalse(g.failed())
        assertTrue(g.failed())                  // the third failure: tell the driver once
        assertFalse(g.mayAsk(30_000))           // cool-down of 60 s after 3 failures
        assertTrue(g.mayAsk(70_000))
        g.succeeded()
        assertEquals(0, g.fails)
    }

    @Test fun reroutesThatDontHelpComeFurtherApart() {
        val g = RerouteGate()
        fun gapAfter(now: Long): Long { g.asked(now); g.succeeded(); return (0L..300L).first { g.mayAsk(now + it * 1000) } }
        assertEquals(10L, gapAfter(0))
        assertEquals(30L, gapAfter(1_000_000))
        assertEquals(60L, gapAfter(2_000_000))
        assertEquals(120L, gapAfter(3_000_000))
        assertEquals(120L, gapAfter(4_000_000))
        // a moment on the route isn't enough; 10 s in a row are
        assertFalse(g.seen(5_000_000, true)); assertFalse(g.seen(5_005_000, true)); assertFalse(g.seen(5_006_000, false))
        assertFalse(g.seen(5_007_000, true)); assertEquals(5, g.lost)
        assertTrue(g.seen(5_017_000, true)); assertEquals(0, g.lost)
        assertEquals(10L, gapAfter(6_000_000))
        g.succeeded(); g.reset()
        assertEquals(0, g.lost)
    }

    @Test fun anHourOnARoadTheMapDoesntHave() {
        // each new route starts on the known road 400 m to the west; the car goes on north, away from it
        val (lat, lon, c) = TestRoutes.shape(listOf(Triple(1.0, 0.0, 1000.0), Triple(-1.0, 0.0, 1000.0)))
        val route = NavRoute.fromGateway(JSONObject().put("polyline", TestRoutes.encode(lat, lon)).put("km", 2.0).put("min", 2)
            .put("maneuvers", JSONArray().put(TestRoutes.maneuver("start", 0, 2.0, 2.0, "Drive north.")).put(TestRoutes.maneuver("destination", c[2], 0.0, 0.0, "Arrived."))))
        val gate = RerouteGate()
        var g = Guidance(route, 0)
        var asked = 0
        for (t in 0..3600) {
            val s = g.update(fix(t * 15.0, 400.0, t.toDouble(), 15.0, 0.0))
            val now = t * 1000L
            gate.seen(now, s.matched && !s.offRoute)
            if (s.offRoute && gate.mayAsk(now)) { gate.asked(now); gate.succeeded(); g = Guidance(route, now); asked++ }
        }
        assertTrue("asked $asked", asked in 5..40)            // was about 240
    }
}

class PromptSchedulerTest {
    private val r = TestRoutes.lShape()

    /** Drives the L route at [speed] m/s, one fix per second, and returns (metres along, sentence) for each prompt. */
    private fun drive(speed: Double): List<Pair<Double, String>> {
        val g = Guidance(r, 0)
        val p = PromptScheduler(r)
        val out = ArrayList<Pair<Double, String>>()
        var along = 0.0; var t = 0.0
        while (along <= 1800.0) {
            val f = if (along <= 1000) fix(along, 0.0, t, speed, 0.0) else fix(1000.0, along - 1000, t, speed, 90.0)
            val s = g.update(f)
            p.next(s)?.let { out.add(along to it) }
            if (s.arrived) break
            along += speed; t += 1
        }
        return out
    }

    @Test fun townTiming() {
        val said = drive(15.0)   // 54 km/h: alert at 1 km (here: at the start), pre ~150 m (10 s) before the turn
        val texts = said.map { it.second }
        assertEquals("Drive north on Main Street.", texts.first())
        val pre = said.first { it.second == "Turn right onto Oak Avenue." && it.first > 700 }
        assertTrue("pre at ${pre.first}", 1000 - pre.first in 135.0..165.0)
        // arrival said once, at the end
        assertEquals(1, texts.count { it == "You have arrived at your destination." })
        assertTrue(said.last().first > 1760)
        // the destination's alert comes before the arrival
        assertTrue(texts.indexOfFirst { it.endsWith("you will arrive at your destination.") } in 1 until texts.size - 1)
        // the early alert says how far: "In 1 kilometer, turn right …"
        assertTrue(texts.toString(), texts.contains("In 1 kilometer, turn right onto Oak Avenue."))
        // nothing said twice
        assertEquals(texts.size, said.map { it.first to it.second }.distinct().size)
    }

    @Test fun slowTownAlertAt300m() {
        val said = drive(10.0)   // 36 km/h: alert at 300 m, pre at 100 m
        val turns = said.filter { it.second.endsWith("urn right onto Oak Avenue.") }
        assertEquals(2, turns.size)
        assertEquals("In 300 meters, turn right onto Oak Avenue.", turns[0].second)
        assertEquals("Turn right onto Oak Avenue.", turns[1].second)
        assertEquals(700.0, turns[0].first, 10.0)
        assertEquals(900.0, turns[1].first, 10.0)
    }

    @Test fun preDistanceAndAlertDistance() {
        assertEquals(40.0, PromptScheduler.preDistance(2.0), 0.0)
        assertEquals(250.0, PromptScheduler.preDistance(25.0), 0.0)
        assertEquals(2000.0, PromptScheduler.alertDistance(30.0, "right"), 0.0)
        assertEquals(1000.0, PromptScheduler.alertDistance(20.0, "right"), 0.0)
        assertEquals(300.0, PromptScheduler.alertDistance(10.0, "right"), 0.0)
        assertEquals(1000.0, PromptScheduler.alertDistance(10.0, "exit_right"), 0.0)
    }

    @Test fun postOnlyWhenTheNextTurnIsFar() {
        // 3 km north then a turn: "Continue for 3 kilometers" just after starting; the L route's 800 m leg gets none
        val (lat, lon, c) = TestRoutes.shape(listOf(Triple(1.0, 0.0, 3000.0), Triple(0.0, 1.0, 200.0)))
        val o = JSONObject().put("polyline", TestRoutes.encode(lat, lon)).put("km", 3.2).put("min", 4)
            .put("maneuvers", JSONArray()
                .put(TestRoutes.maneuver("start", 0, 3.0, 3.0, "Drive north.", post = "Continue for 3 kilometers."))
                .put(TestRoutes.maneuver("left", c[1], 0.2, 1.0, "Turn left.", post = "Continue for 200 meters."))
                .put(TestRoutes.maneuver("destination", c[2], 0.0, 0.0, "You have arrived.")))
        val route = NavRoute.fromGateway(o)
        val g = Guidance(route, 0); val p = PromptScheduler(route)
        val said = ArrayList<String>()
        var t = 0.0
        for (n in 0..3000 step 20) { p.next(g.update(fix(n.toDouble(), 0.0, t, 20.0, 0.0)))?.let { said.add(it) }; t += 1 }
        assertEquals("Drive north.", said[0])
        assertEquals("Continue for 3 kilometers.", said[1])
        for (e in 20..200 step 20) { p.next(g.update(fix(3000.0, -e.toDouble(), t, 20.0, 270.0)))?.let { said.add(it) }; t += 1 }
        assertFalse(said.contains("Continue for 200 meters."))
    }

    @Test fun closeManeuversMerged() {
        // right, then left 40 m later: "Turn right. Then turn left." and no separate alert for the left
        val (lat, lon, c) = TestRoutes.shape(listOf(Triple(1.0, 0.0, 600.0), Triple(0.0, 1.0, 40.0), Triple(1.0, 0.0, 400.0)))
        val o = JSONObject().put("polyline", TestRoutes.encode(lat, lon)).put("km", 1.04).put("min", 2)
            .put("maneuvers", JSONArray()
                .put(TestRoutes.maneuver("start", 0, 0.6, 1.0, "Drive north."))
                .put(TestRoutes.maneuver("right", c[1], 0.04, 0.1, "Turn right.", alert = "Turn right."))
                .put(TestRoutes.maneuver("left", c[2], 0.4, 1.0, "Turn left.", alert = "Turn left."))
                .put(TestRoutes.maneuver("destination", c[3], 0.0, 0.0, "You have arrived.")))
        val route = NavRoute.fromGateway(o)
        val g = Guidance(route, 0); val p = PromptScheduler(route)
        val said = ArrayList<String>()
        var t = 0.0
        for (n in 0..600 step 10) { p.next(g.update(fix(n.toDouble(), 0.0, t, 10.0, 0.0)))?.let { said.add(it) }; t += 1 }
        for (e in 10..40 step 10) { p.next(g.update(fix(600.0, e.toDouble(), t, 10.0, 90.0)))?.let { said.add(it) }; t += 1 }
        for (n in 610..700 step 10) { p.next(g.update(fix(n.toDouble(), 40.0, t, 10.0, 0.0)))?.let { said.add(it) }; t += 1 }
        assertTrue(said.toString(), said.contains("Turn right. Then turn left."))
        assertFalse(said.toString(), said.contains("Turn left."))
    }

    @Test fun silentWhileOffRoute() {
        val p = PromptScheduler(r, announceStart = false)
        val s = GuidanceState(true, 0.0, 0.0, 0.0, 900.0, 900.0, 60.0, 1, 100.0, offRoute = true, arrived = false, speedLimit = null, speedMps = 10.0)
        assertNull(p.next(s))
        assertNotNull(p.next(s.copy(offRoute = false)))
    }
}

class NavFormatTest {
    @Test fun metric() {
        assertEquals("0 m", NavFormat.distance(2.0, false))
        assertEquals("120 m", NavFormat.distance(118.0, false))
        assertEquals("450 m", NavFormat.distance(437.0, false))
        assertEquals("1.0 km", NavFormat.distance(990.0, false))
        assertEquals("2.4 km", NavFormat.distance(2449.0, false))
        assertEquals("13 km", NavFormat.distance(12_600.0, false))
    }

    @Test fun imperial() {
        assertEquals("100 ft", NavFormat.distance(30.0, true))
        assertEquals("350 ft", NavFormat.distance(105.0, true))
        assertEquals("0.5 mi", NavFormat.distance(800.0, true))
        assertEquals("25 mi", NavFormat.distance(40_000.0, true))
    }

    @Test fun durationAndArrival() {
        assertEquals("12 min", NavFormat.duration(12 * 60.0))
        assertEquals("1 h 05", NavFormat.duration(65 * 60.0))
        val utc = java.util.TimeZone.getTimeZone("UTC")
        assertEquals("01:30", NavFormat.arrival(3_600_000L, 1800.0, utc))
    }

    @Test fun speedLimitBadge() {
        assertNull(NavFormat.speedLimit(null, false))
        assertEquals("—", NavFormat.speedLimit(0, false))
        assertEquals("50", NavFormat.speedLimit(50, false))
        assertEquals("30", NavFormat.speedLimit(48, true))    // 48 km/h is a 30 mph sign
    }
}
