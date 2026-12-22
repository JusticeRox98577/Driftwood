package org.oceanlive.nova.nav.guide

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.nav.guide.TestRoutes.fix

/** Matching after gaps, bad fixes, looping starts and divided-road arrivals. */
class MatcherRecoveryTest {
    private fun route(legs: List<Triple<Double, Double, Double>>, types: List<String>): NavRoute {
        val (lat, lon, c) = TestRoutes.shape(legs)
        val m = JSONArray()
        for ((k, t) in types.withIndex()) m.put(TestRoutes.maneuver(t, c[k], 0.1, 0.1, "Step $k."))
        return NavRoute.fromGateway(JSONObject().put("polyline", TestRoutes.encode(lat, lon)).put("km", 1.0).put("min", 1).put("maneuvers", m))
    }

    /** North 5 km in a straight line. */
    private val long = route(listOf(Triple(1.0, 0.0, 5000.0)), listOf("start", "destination"))

    @Test fun recoversAfterAShortDropoutAtMotorwaySpeed() {
        val g = Guidance(long, 0)
        var t = 0.0
        for (n in 0..1000 step 36) { t += 1; g.update(fix(n.toDouble(), 0.0, t, 36.0, 0.0)) }
        // 9 s without fixes at 36 m/s: about 325 m, past the old 300 m window
        t += 9
        val s = g.update(fix(1332.0, 2.0, t, 36.0, 0.0))
        assertTrue(s.matched)
        assertEquals(1332.0, s.alongM, 5.0)
    }

    @Test fun recoversAfterALongTunnel() {
        val g = Guidance(long, 0)
        var t = 0.0
        for (n in 0..500 step 30) { t += 1; g.update(fix(n.toDouble(), 0.0, t, 30.0, 0.0)) }
        // 80 s in a tunnel at 30 m/s: 2.4 km on, more than the 1.5 km gap window; untrusted fixes in between
        t += 40; g.update(fix(1700.0, 300.0, t, 30.0, 0.0, acc = 400.0))
        t += 40
        val s = g.update(fix(2910.0, 1.0, t, 30.0, 0.0))
        assertTrue(s.matched)
        assertEquals(2910.0, s.alongM, 5.0)
        assertFalse(s.offRoute)
    }

    @Test fun aPoorFixDoesNotJumpProgressAhead() {
        val g = Guidance(long, 0)
        var t = 0.0
        for (n in 0..300 step 15) { t += 1; g.update(fix(n.toDouble(), 0.0, t, 15.0, 0.0)) }
        // a network fix on the road 700 m ahead, 400 m accuracy
        t += 1; val bad = g.update(fix(1000.0, 0.0, t, 15.0, null, acc = 400.0))
        assertEquals(300.0, bad.alongM, 5.0)
        assertFalse(bad.matched)
        // the next good fix carries on from the real place
        t += 1; val s = g.update(fix(330.0, 0.0, t, 15.0, 0.0))
        assertEquals(330.0, s.alongM, 5.0)
    }

    @Test fun firstFixPrefersTheStartOfALoopingRoute() {
        // north 200, east 30, back south 200 to 30 m east of the start, then on east: the way back passes the start
        val loop = route(listOf(Triple(1.0, 0.0, 200.0), Triple(0.0, 1.0, 30.0), Triple(-1.0, 0.0, 200.0), Triple(0.0, 1.0, 500.0)),
            listOf("start", "right", "right", "left", "destination"))
        val g = Guidance(loop, 0)
        // a cold fix 20 m east of the start: 10 m from the way back, 20 m from the way out
        val s = g.update(fix(0.0, 20.0, 1.0, 1.0, null, acc = 25.0))
        assertTrue("along ${s.alongM}", s.alongM < 50)
        assertEquals(1, s.nextIdx)
    }

    @Test fun passingTheDestinationOnTheOtherSideIsNotArriving() {
        // up 500 m, a U-turn 20 m across, back down: the end is 20 m from the start
        val u = route(listOf(Triple(1.0, 0.0, 500.0), Triple(0.0, 1.0, 20.0), Triple(-1.0, 0.0, 500.0)),
            listOf("start", "uturn_right", "left", "destination"))
        val g = Guidance(u, 0)
        assertFalse(g.update(fix(0.0, 0.0, 1.0, 10.0, 0.0)).arrived)
        assertFalse(g.update(fix(10.0, 0.0, 2.0, 10.0, 0.0)).arrived)
    }

    @Test fun lookAheadGrowsWithTime() {
        val m = Matcher(long)
        assertEquals(300.0, m.aheadM(1000, 15.0), 0.0)
        assertEquals(36.0 * 9 * 1.5 + 200, m.aheadM(9000, 36.0), 1e-9)
        assertEquals(1500.0, m.aheadM(11_000, 0.0), 0.0)
        assertEquals(80 * 40.0, m.aheadM(80_000, 0.0), 1e-9)
    }
}

class PromptReviewFixesTest {
    @Test fun noEarlyArrivalSentenceWithoutAnAlert() {
        val (lat, lon, c) = TestRoutes.shape(listOf(Triple(1.0, 0.0, 1000.0)))
        val r = NavRoute.fromGateway(JSONObject().put("polyline", TestRoutes.encode(lat, lon)).put("km", 1.0).put("min", 1)
            .put("maneuvers", JSONArray()
                .put(TestRoutes.maneuver("start", 0, 1.0, 1.0, "Drive north."))
                .put(TestRoutes.maneuver("destination", c[1], 0.0, 0.0, "You have arrived."))))
        val g = Guidance(r, 0); val p = PromptScheduler(r)
        val said = ArrayList<Pair<Int, String>>()
        var t = 0.0
        for (n in 0..1000 step 15) { p.next(g.update(fix(n.toDouble(), 0.0, t, 15.0, 0.0)))?.let { said.add(n to it) }; t += 1 }
        val arrived = said.filter { it.second == "You have arrived." }
        assertEquals(said.toString(), 1, arrived.size)
        assertTrue(said.toString(), arrived[0].first > 960)
    }

    @Test fun aChargingStopIsAnnouncedAheadNotAsArrived() {
        // north 1000 m to a charging stop, then the next leg: on north 600 m to the destination
        val (lat, lon, c) = TestRoutes.shape(listOf(Triple(1.0, 0.0, 1000.0), Triple(1.0, 0.0, 600.0)))
        val r = NavRoute.fromGateway(JSONObject().put("polyline", TestRoutes.encode(lat, lon)).put("km", 1.6).put("min", 2)
            .put("maneuvers", JSONArray()
                .put(TestRoutes.maneuver("start", 0, 1.0, 1.0, "Drive north."))
                .put(TestRoutes.maneuver("waypoint", c[1], 0.0, 0.0, "You have arrived at your destination.", alert = "You will arrive at your destination."))
                .put(TestRoutes.maneuver("start", c[1], 0.6, 1.0, "Drive north on Main Street."))
                .put(TestRoutes.maneuver("destination", c[2], 0.0, 0.0, "You have arrived at your destination.", alert = "You will arrive at your destination."))))
        fun said(english: Boolean): List<Pair<Int, String>> {
            val g = Guidance(r, 0); val p = PromptScheduler(r, english = english)
            val out = ArrayList<Pair<Int, String>>()
            var t = 0.0
            for (n in 0..1600 step 10) { p.next(g.update(fix(n.toDouble(), 0.0, t, 10.0, 0.0)))?.let { out.add(n to it) }; t += 1 }
            return out
        }
        val en = said(true)
        val ahead = en.filter { it.first in 1..999 }.map { it.second }
        assertEquals(en.toString(), listOf("In 300 meters, you will arrive at your charging stop."), ahead)
        // "arrived" only at the destination, and the stop never chains the next leg's start
        assertEquals(en.toString(), 1, en.count { it.second == "You have arrived at your destination." })
        assertTrue(en.toString(), en.last().first > 1560 && en.last().second == "You have arrived at your destination.")
        assertFalse(en.toString(), en.any { "Then" in it.second })
        assertEquals("You will arrive at your destination.", said(false).first { it.first in 1..999 }.second)      // the gateway's language
        assertNull(PromptScheduler.thenIndex(r, 1, 10.0))
    }

    @Test fun motorwayManeuversAreNotMergedFromFarAway() {
        assertEquals(60.0, PromptScheduler.mergeWindow(2.0), 0.0)
        assertEquals(100.0, PromptScheduler.mergeWindow(10.0), 0.0)
        assertEquals(150.0, PromptScheduler.mergeWindow(33.0), 0.0)   // not 330 m
    }

    @Test fun motorwayPreHasAFloorWhenSpeedIsUnknown() {
        assertEquals(300.0, PromptScheduler.preDistance(0.0, "exit_right"), 0.0)
        assertEquals(330.0, PromptScheduler.preDistance(33.0, "exit_right"), 0.0)
        assertEquals(40.0, PromptScheduler.preDistance(0.0, "right"), 0.0)
    }

    @Test fun alertKeepsValhallasSentenceInOtherLanguages() {
        val (lat, lon, c) = TestRoutes.shape(listOf(Triple(1.0, 0.0, 1000.0), Triple(0.0, 1.0, 300.0)))
        val r = NavRoute.fromGateway(JSONObject().put("polyline", TestRoutes.encode(lat, lon)).put("km", 1.3).put("min", 2)
            .put("maneuvers", JSONArray()
                .put(TestRoutes.maneuver("start", 0, 1.0, 1.0, "Rijd naar het noorden."))
                .put(TestRoutes.maneuver("right", c[1], 0.3, 1.0, "Sla rechtsaf.", alert = "Sla rechtsaf."))
                .put(TestRoutes.maneuver("destination", c[2], 0.0, 0.0, "U bent er."))))
        val g = Guidance(r, 0); val p = PromptScheduler(r, english = false)
        val said = ArrayList<String>()
        var t = 0.0
        for (n in 0..800 step 10) { p.next(g.update(fix(n.toDouble(), 0.0, t, 10.0, 0.0)))?.let { said.add(it) }; t += 1 }
        assertTrue(said.toString(), said.contains("Sla rechtsaf."))
        assertFalse(said.toString(), said.any { it.startsWith("In ") })
    }
}

class NavHelpersTest {
    @Test fun spokenDistances() {
        assertEquals("300 meters", NavFormat.spokenDistance(296.0, false))
        assertEquals("150 meters", NavFormat.spokenDistance(160.0, false))
        assertEquals("1 kilometer", NavFormat.spokenDistance(985.0, false))
        assertEquals("1.5 kilometers", NavFormat.spokenDistance(1480.0, false))
        assertEquals("2 kilometers", NavFormat.spokenDistance(1990.0, false))
        assertEquals("12 kilometers", NavFormat.spokenDistance(12_300.0, false))
        assertEquals("500 feet", NavFormat.spokenDistance(150.0, true))
        assertEquals("a quarter mile", NavFormat.spokenDistance(450.0, true))
        assertEquals("half a mile", NavFormat.spokenDistance(800.0, true))
        assertEquals("1 mile", NavFormat.spokenDistance(1600.0, true))
        assertEquals("1.5 miles", NavFormat.spokenDistance(2500.0, true))
    }

    @Test fun speedFromTwoFixes() {
        assertEquals(15.0, NavGeo.speedFrom(15.0, 1000)!!, 1e-9)
        assertNull(NavGeo.speedFrom(15.0, 200))       // too close together to say
        assertNull(NavGeo.speedFrom(500.0, 20_000))   // too far apart
        assertNull(NavGeo.speedFrom(300.0, 1000))     // 300 m/s: a jumpy fix
    }
}
