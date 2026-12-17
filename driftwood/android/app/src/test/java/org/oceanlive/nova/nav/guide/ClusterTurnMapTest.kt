package org.oceanlive.nova.nav.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.oceanlive.nova.nav.guide.ClusterTurnMap.RoundaboutExit

/** Builds small routes from points given in metres north/east of TestRoutes' origin. */
private object ClusterRoutes {
    fun step(type: String, shapeIndex: Int, street: String = "", exitNumber: String? = null, exitToward: String? = null,
             roundaboutExit: Int? = null) = NavStep(
        type = type, instruction = "Instruction sentence for $type", verbalPre = null, verbalPost = null, verbalAlert = null,
        street = street, km = 0.1, min = 0.1, shapeIndex = shapeIndex, leg = 0, lanes = emptyList(),
        exitNumber = exitNumber, exitToward = exitToward, roundaboutExit = roundaboutExit,
    )

    fun route(points: List<Pair<Double, Double>>, steps: List<NavStep>): NavRoute {
        val lat = DoubleArray(points.size) { TestRoutes.at(points[it].first, points[it].second)[0] }
        val lon = DoubleArray(points.size) { TestRoutes.at(points[it].first, points[it].second)[1] }
        val cum = DoubleArray(points.size)
        for (i in 1 until points.size) cum[i] = cum[i - 1] + NavGeo.distanceM(lat[i - 1], lon[i - 1], lat[i], lon[i])
        val stepM = DoubleArray(steps.size) { cum[steps[it].shapeIndex] }
        return NavRoute(lat, lon, cum, steps, stepM, emptyList(), cum.last() / 1000, 5.0, null, "", "")
    }

    fun state(nextIdx: Int, distM: Double, arrived: Boolean = false) = GuidanceState(
        matched = true, lat = 0.0, lon = 0.0, bearing = null, alongM = 0.0, remainingM = 1000.0, remainingS = 60.0,
        nextIdx = nextIdx, distToNextM = distM, offRoute = false, arrived = arrived, speedLimit = null, speedMps = 10.0,
    )

    /** North 100 m into a roundabout, round it, out at compass bearing [outDeg]; the exit count on the enter step. */
    fun roundabout(outDeg: Double, count: Int? = null, approachM: Double = 100.0): NavRoute {
        val r = Math.toRadians(outDeg)
        val exitPt = 115.0 to 5.0
        val pts = listOf(
            0.0 to 0.0, approachM to 0.0, 110.0 to 10.0, exitPt,
            (exitPt.first + 60 * Math.cos(r)) to (exitPt.second + 60 * Math.sin(r)),
        )
        return route(pts, listOf(
            step("start", 0, "Main Street"),
            step("roundabout_enter", 1, "Ring", roundaboutExit = count, exitNumber = "2"),
            step("roundabout_exit", 3, "Oak Avenue"),
            step("destination", 4),
        ))
    }
}

class ClusterTurnMapTest {
    private val none = ClusterTurnMap.Options()

    @Test fun everyTypeWord() {
        val expect = mapOf(
            "continue" to 0, "becomes" to 0, "stay_straight" to 0, "ramp_straight" to 0, "start" to 0, "start_right" to 0,
            "start_left" to 0, "merge" to 0, "merge_left" to 0, "merge_right" to 0, "something_new" to 0, "" to 0,
            "stay_right" to 17, "stay_left" to 21, "slight_right" to 18, "slight_left" to 22, "right" to 19, "left" to 23,
            "sharp_right" to 20, "sharp_left" to 24,
            "exit_right" to 18, "ramp_right" to 18, "exit_left" to 22, "ramp_left" to 22,
            "uturn_left" to 26, "uturn_right" to 25,
            "destination" to 32, "destination_left" to 30, "destination_right" to 31,
            "waypoint" to 35, "waypoint_left" to 33, "waypoint_right" to 34,
            "ferry" to 36, "ferry_enter" to 36, "ferry_exit" to 0,
        )
        for ((t, c) in expect) assertEquals("type $t", c.toByte(), ClusterTurnMap.code(t, none))
    }

    @Test fun carTestSwitchesFlipOnlyTheirCodes() {
        val swapped = ClusterTurnMap.Options(swapUTurn = true)
        assertEquals(25.toByte(), ClusterTurnMap.code("uturn_left", swapped))
        assertEquals(26.toByte(), ClusterTurnMap.code("uturn_right", swapped))
        assertEquals(19.toByte(), ClusterTurnMap.code("right", swapped))
        val ramps = ClusterTurnMap.Options(offRampCodes = true)
        assertEquals(28.toByte(), ClusterTurnMap.code("exit_right", ramps))
        assertEquals(28.toByte(), ClusterTurnMap.code("ramp_right", ramps))
        assertEquals(27.toByte(), ClusterTurnMap.code("exit_left", ramps))
        assertEquals(27.toByte(), ClusterTurnMap.code("ramp_left", ramps))
        assertEquals(18.toByte(), ClusterTurnMap.code("slight_right", ramps))
    }

    @Test fun roundaboutCodesBothTrafficSides() {
        val ccw = mapOf(RoundaboutExit.SHARP_RIGHT to 1, RoundaboutExit.RIGHT to 3, RoundaboutExit.BEAR_RIGHT to 5,
            RoundaboutExit.STRAIGHT to 7, RoundaboutExit.BEAR_LEFT to 9, RoundaboutExit.LEFT to 11,
            RoundaboutExit.SHARP_LEFT to 13, RoundaboutExit.BACK to 15)
        for ((e, c) in ccw) {
            assertEquals(c.toByte(), ClusterTurnMap.roundaboutCode(e, rightHandTraffic = true))
            assertEquals((c + 1).toByte(), ClusterTurnMap.roundaboutCode(e, rightHandTraffic = false))
            // the car-test switch uses the other rotation's codes
            assertEquals((c + 1).toByte(), ClusterTurnMap.roundaboutCode(e, true, ClusterTurnMap.Options(swapRoundabout = true)))
            assertEquals(c.toByte(), ClusterTurnMap.roundaboutCode(e, false, ClusterTurnMap.Options(swapRoundabout = true)))
        }
    }

    @Test fun angleBuckets() {
        assertEquals(RoundaboutExit.STRAIGHT, ClusterTurnMap.exitForAngle(0.0))
        assertEquals(RoundaboutExit.STRAIGHT, ClusterTurnMap.exitForAngle(24.9))
        assertEquals(RoundaboutExit.STRAIGHT, ClusterTurnMap.exitForAngle(-24.9))
        assertEquals(RoundaboutExit.BEAR_RIGHT, ClusterTurnMap.exitForAngle(25.0))
        assertEquals(RoundaboutExit.BEAR_LEFT, ClusterTurnMap.exitForAngle(-64.9))
        assertEquals(RoundaboutExit.RIGHT, ClusterTurnMap.exitForAngle(65.0))
        assertEquals(RoundaboutExit.LEFT, ClusterTurnMap.exitForAngle(-119.9))
        assertEquals(RoundaboutExit.SHARP_RIGHT, ClusterTurnMap.exitForAngle(120.0))
        assertEquals(RoundaboutExit.SHARP_LEFT, ClusterTurnMap.exitForAngle(-164.9))
        assertEquals(RoundaboutExit.BACK, ClusterTurnMap.exitForAngle(165.0))
        assertEquals(RoundaboutExit.BACK, ClusterTurnMap.exitForAngle(-180.0))
        assertEquals(RoundaboutExit.BACK, ClusterTurnMap.exitForAngle(180.0))
    }

    @Test fun normalise() {
        assertEquals(-90.0, ClusterTurnMap.normalise(270.0), 1e-9)
        assertEquals(90.0, ClusterTurnMap.normalise(-270.0), 1e-9)
        assertEquals(10.0, ClusterTurnMap.normalise(370.0), 1e-9)
        assertEquals(180.0, ClusterTurnMap.normalise(180.0), 1e-9)
        assertEquals(180.0, ClusterTurnMap.normalise(-180.0), 1e-9)
    }

    @Test fun roundaboutFromGeometryRightHandTraffic() {
        val cases = mapOf(90.0 to 3, 270.0 to 11, 0.0 to 7, 45.0 to 5, 315.0 to 9, 135.0 to 1, 225.0 to 13, 180.0 to 15)
        for ((deg, code) in cases) {
            val r = ClusterRoutes.roundabout(deg)
            assertEquals("out at $deg", code.toByte(), ClusterTurnMap.codeAt(r, 1, rightHandTraffic = true))
            // inside the roundabout (next is the exit) the enter's code stays
            assertEquals("inside, out at $deg", code.toByte(), ClusterTurnMap.codeAt(r, 2, rightHandTraffic = true))
        }
    }

    @Test fun roundaboutFromGeometryLeftHandTraffic() {
        val cases = mapOf(90.0 to 4, 270.0 to 12, 0.0 to 8, 180.0 to 16, 45.0 to 6, 315.0 to 10)
        for ((deg, code) in cases) {
            val r = ClusterRoutes.roundabout(deg)
            assertEquals("out at $deg", code.toByte(), ClusterTurnMap.codeAt(r, 1, rightHandTraffic = false))
        }
    }

    @Test fun roundaboutFallsBackToTheExitCount() {
        // the way in is a 1 m segment and no point within 5 before it is 3 m away: geometry unusable
        fun short(count: Int?) = ClusterRoutes.roundabout(90.0, count, approachM = 0.5)
        assertNull(ClusterTurnMap.exitAngle(short(1), 1, 3))
        assertEquals(3.toByte(), ClusterTurnMap.codeAt(short(1), 1, true))
        assertEquals(7.toByte(), ClusterTurnMap.codeAt(short(2), 1, true))
        assertEquals(11.toByte(), ClusterTurnMap.codeAt(short(3), 1, true))
        assertEquals(13.toByte(), ClusterTurnMap.codeAt(short(4), 1, true))
        assertEquals(13.toByte(), ClusterTurnMap.codeAt(short(6), 1, true))
        assertEquals(7.toByte(), ClusterTurnMap.codeAt(short(null), 1, true))
        // mirrored for left-hand traffic: first exit left, third right, fourth sharp right
        assertEquals(12.toByte(), ClusterTurnMap.codeAt(short(1), 1, false))
        assertEquals(8.toByte(), ClusterTurnMap.codeAt(short(2), 1, false))
        assertEquals(4.toByte(), ClusterTurnMap.codeAt(short(3), 1, false))
        assertEquals(2.toByte(), ClusterTurnMap.codeAt(short(4), 1, false))
        assertEquals(8.toByte(), ClusterTurnMap.codeAt(short(null), 1, false))
        // inside, the enter's count still decides
        assertEquals(11.toByte(), ClusterTurnMap.codeAt(short(3), 2, true))
    }

    @Test fun roundaboutWithoutItsExitStep() {
        val r = ClusterRoutes.route(listOf(0.0 to 0.0, 100.0 to 0.0, 110.0 to 10.0, 200.0 to 10.0), listOf(
            ClusterRoutes.step("start", 0), ClusterRoutes.step("roundabout_enter", 1, roundaboutExit = 1),
            ClusterRoutes.step("destination", 3)))
        assertEquals(3.toByte(), ClusterTurnMap.codeAt(r, 1, true))
        val noCount = ClusterRoutes.route(listOf(0.0 to 0.0, 100.0 to 0.0, 200.0 to 0.0), listOf(
            ClusterRoutes.step("start", 0), ClusterRoutes.step("roundabout_enter", 1), ClusterRoutes.step("destination", 2)))
        assertEquals(7.toByte(), ClusterTurnMap.codeAt(noCount, 1, true))
        assertEquals(8.toByte(), ClusterTurnMap.codeAt(noCount, 1, false))
    }

    @Test fun snapshotOfTheNextStep() {
        val r = ClusterRoutes.route(listOf(0.0 to 0.0, 500.0 to 0.0, 500.0 to 500.0, 500.0 to 900.0), listOf(
            ClusterRoutes.step("start", 0, "Main Street"),
            ClusterRoutes.step("right", 1, "  Oak Avenue  "),
            ClusterRoutes.step("exit_left", 2, "", exitNumber = " 12B ", exitToward = "Amsterdam"),
            ClusterRoutes.step("destination_right", 3),
        ))
        assertEquals(ClusterTurn(19, "350", 4, "Oak Avenue", null), ClusterTurnMap.of(r, ClusterRoutes.state(1, 352.0), false, true))
        assertEquals(ClusterTurn(19, "0.3", 1, "Oak Avenue", null), ClusterTurnMap.of(r, ClusterRoutes.state(1, 500.0), true, true))
        assertEquals(ClusterTurn(22, "1.2", 3, "Amsterdam", "12B"), ClusterTurnMap.of(r, ClusterRoutes.state(2, 1240.0), false, true))
        assertEquals(ClusterTurn(27, "1.2", 3, "Amsterdam", "12B"),
            ClusterTurnMap.of(r, ClusterRoutes.state(2, 1240.0), false, true, ClusterTurnMap.Options(offRampCodes = true)))
        assertEquals(ClusterTurn(31, "40", 4, "", null), ClusterTurnMap.of(r, ClusterRoutes.state(3, 42.0), false, true))
        // after the last maneuver index: the destination step
        assertEquals(ClusterTurn(31, "20", 4, "", null), ClusterTurnMap.of(r, ClusterRoutes.state(-1, 18.0), false, true))
        // arrived: nothing
        assertNull(ClusterTurnMap.of(r, ClusterRoutes.state(-1, 0.0, arrived = true), false, true))
    }

    @Test fun emptyRouteShowsNothing() {
        val r = ClusterRoutes.route(listOf(0.0 to 0.0, 10.0 to 0.0), emptyList())
        assertNull(ClusterTurnMap.of(r, ClusterRoutes.state(-1, 5.0), false, true))
    }

    @Test fun roadAndExitText() {
        val long = "A".repeat(60)
        assertEquals(48, ClusterTurnMap.road(ClusterRoutes.step("right", 0, long)).length)
        assertEquals("Toward Town", ClusterTurnMap.road(ClusterRoutes.step("right", 0, "   ", exitToward = " Toward Town ")))
        assertEquals("", ClusterTurnMap.road(ClusterRoutes.step("right", 0, "")))          // never the instruction
        assertEquals("12345678", ClusterTurnMap.exit(ClusterRoutes.step("exit_right", 0, exitNumber = "123456789")))
        assertEquals("4", ClusterTurnMap.exit(ClusterRoutes.step("ramp_left", 0, exitNumber = "4")))
        assertEquals("2", ClusterTurnMap.exit(ClusterRoutes.step("roundabout_enter", 0, exitNumber = "2")))
        assertNull(ClusterTurnMap.exit(ClusterRoutes.step("right", 0, exitNumber = "4")))   // only exits, ramps, roundabouts
        assertNull(ClusterTurnMap.exit(ClusterRoutes.step("exit_right", 0, exitNumber = "  ")))
        assertNull(ClusterTurnMap.exit(ClusterRoutes.step("exit_right", 0)))
    }

    @Test fun roundaboutSnapshotCarriesItsExitNumber() {
        val t = ClusterTurnMap.of(ClusterRoutes.roundabout(90.0), ClusterRoutes.state(1, 80.0), false, true)
        assertNotNull(t)
        assertEquals(3.toByte(), t!!.code)
        assertEquals("2", t.exit)
        assertEquals("Ring", t.road)
    }
}

class DistancePartsTest {
    private fun p(m: Double, imperial: Boolean) = NavFormat.distanceParts(m, imperial)

    @Test fun feetAndMiles() {
        val ft = NavFormat.UNIT_FT; val mi = NavFormat.UNIT_MI
        assertEquals("100" to ft, p(99 / 3.28084, true))       // 99 ft
        assertEquals("100" to ft, p(100 / 3.28084, true))      // 100 ft
        assertEquals("290" to ft, p(290 / 3.28084, true))      // 10 ft steps under 300
        assertEquals("350" to ft, p(105.0, true))              // 50 ft steps from 300
        assertEquals("550" to ft, p(0.0999 * 1609.344, true))  // just under 0.1 mi (527 ft, 50 ft steps)
        assertEquals("0.1" to mi, p(0.1 * 1609.344, true))
        assertEquals("9.9" to mi, p(9.94 * 1609.344, true))
        assertEquals("10.0" to mi, p(9.96 * 1609.344, true))   // under 10 mi keeps its decimal, as on Nova's screen
        assertEquals("10" to mi, p(10.0 * 1609.344, true))
        assertEquals("25" to mi, p(40_000.0, true))
    }

    @Test fun metresAndKilometres() {
        val m = NavFormat.UNIT_M; val km = NavFormat.UNIT_KM
        assertEquals("0" to m, p(-5.0, false))
        assertEquals("120" to m, p(118.0, false))
        assertEquals("300" to m, p(299.0, false))
        assertEquals("450" to m, p(437.0, false))
        assertEquals("950" to m, p(949.0, false))
        assertEquals("1.0" to km, p(975.0, false))             // 950 m and up: rounding reaches 1000
        assertEquals("1.0" to km, p(999.0, false))
        assertEquals("1.0" to km, p(1000.0, false))
        assertEquals("2.4" to km, p(2449.0, false))
        assertEquals("10" to km, p(10_000.0, false))
        assertEquals("13" to km, p(12_600.0, false))
    }

    @Test fun numbersAlwaysUseADot() {
        val old = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals("2.4" to NavFormat.UNIT_KM, p(2449.0, false))
            assertEquals("0.3" to NavFormat.UNIT_MI, p(500.0, true))
            assertEquals("2.4 km", NavFormat.distance(2449.0, false))
        } finally { java.util.Locale.setDefault(old) }
    }

    @Test fun screenTextIsBuiltFromTheParts() {
        for (x in listOf(0.0, 9.0, 155.0, 299.0, 301.0, 975.0, 1500.0, 9_999.0, 25_000.0)) for (imp in listOf(true, false)) {
            val (n, u) = p(x, imp)
            val unit = when (u) { NavFormat.UNIT_FT -> "ft"; NavFormat.UNIT_MI -> "mi"; NavFormat.UNIT_KM -> "km"; else -> "m" }
            assertEquals("$n $unit", NavFormat.distance(x, imp))
        }
        assertEquals("350 ft", NavFormat.distance(105.0, true))
        assertEquals("0.5 mi", NavFormat.distance(800.0, true))
        assertEquals("1.0 km", NavFormat.distance(990.0, false))
    }
}
