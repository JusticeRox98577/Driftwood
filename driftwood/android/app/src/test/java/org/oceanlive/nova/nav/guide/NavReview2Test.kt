package org.oceanlive.nova.nav.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.nav.NavApi
import org.oceanlive.nova.route.GatewayParse
import org.oceanlive.nova.voice.SpeechQueue

/** The second navigation review: prompts that survive the mic and copilot replies, the "Then" chip, gateway errors. */
class NavReview2Test {
    private fun state(next: Int, dist: Double, speed: Double = 15.0, off: Boolean = false, arrived: Boolean = false) =
        GuidanceState(true, 0.0, 0.0, 0.0, 0.0, 1000.0, 60.0, next, dist, offRoute = off, arrived = arrived, speedLimit = null, speedMps = speed)

    @Test fun aNavPromptCutsOffAReplyAndTheReplyIsSaidAgain() {
        assertEquals(SpeechQueue.Plan(flush = true, replayReply = true), SpeechQueue.plan(nav = true, navSpeaking = false, replySpeaking = true))
        assertEquals(SpeechQueue.Plan(flush = true, replayReply = false), SpeechQueue.plan(nav = true, navSpeaking = false, replySpeaking = false))
    }

    @Test fun aReplyWaitsForANavPromptAndPromptsQueue() {
        assertFalse(SpeechQueue.plan(nav = false, navSpeaking = true, replySpeaking = false).flush)
        assertFalse(SpeechQueue.plan(nav = true, navSpeaking = true, replySpeaking = false).flush)
        // reply after reply: the newer one replaces the older (as before)
        assertTrue(SpeechQueue.plan(nav = false, navSpeaking = false, replySpeaking = true).flush)
    }

    @Test fun theLastPrePromptIsRememberedForARepeat() {
        val r = TestRoutes.lShape()
        val g = Guidance(r, 0); val p = PromptScheduler(r)
        var t = 0.0
        var said: String? = null
        for (n in 0..990 step 15) { p.next(g.update(TestRoutes.fix(n.toDouble(), 0.0, t, 15.0, 0.0)))?.let { said = it }; t += 1 }
        val (idx, text) = p.lastPre!!
        assertEquals(1, idx)
        assertTrue(text, text.startsWith("Turn right onto Oak Avenue"))
        assertTrue(said != null)
    }

    @Test fun aCutPrePromptIsRepeatedOnlyWhileTheTurnIsAhead() {
        assertTrue(PromptScheduler.worthRepeating(1, state(1, 120.0)))
        assertFalse(PromptScheduler.worthRepeating(1, state(1, 30.0)))          // too close: just make the turn
        assertFalse(PromptScheduler.worthRepeating(1, state(2, 500.0)))         // already past it
        assertFalse(PromptScheduler.worthRepeating(1, state(1, 120.0, off = true)))
        assertFalse(PromptScheduler.worthRepeating(1, state(1, 120.0, arrived = true)))
    }

    @Test fun thenChipOnlyForCloseManeuvers() {
        val r = TestRoutes.lShape()   // the right turn is 800 m before the destination
        assertNull(PromptScheduler.thenIndex(r, 1, 15.0))
        assertNull(PromptScheduler.thenIndex(r, 2, 15.0))   // the last one
        assertNull(PromptScheduler.thenIndex(r, -1, 15.0))
    }

    @Test fun bearingGlidesTheShortWayRound() {
        assertEquals(5.0, NavGeo.lerpBearing(350.0, 20.0, 0.5), 1e-9)
        assertEquals(340.0, NavGeo.lerpBearing(20.0, 300.0, 0.5), 1e-9)
        assertEquals(90.0, NavGeo.lerpBearing(90.0, 180.0, 0.0), 1e-9)
        assertEquals(180.0, NavGeo.lerpBearing(90.0, 180.0, 1.0), 1e-9)
    }

    @Test fun gatewayFailuresInWords() {
        assertTrue(NavApi.navError(GatewayParse.Failure(401, "signin_required", null, "not signed in", null)).signIn)
        assertEquals("No route found to there.", NavApi.navError(GatewayParse.Failure(422, "no_route", null, "x", null)).message)
        assertEquals("Couldn't find that place.", NavApi.navError(GatewayParse.Failure(404, "not_found", null, null, null)).message)
        assertEquals("Daily limit reached.", NavApi.navError(GatewayParse.Failure(429, "limit", "daily", "Daily limit reached.", null)).message)
        assertEquals("The map service didn't answer (HTTP 503).", NavApi.navError(GatewayParse.Failure(503, null, null, null, null)).message)
    }

    @Test fun theTokenGoesOnlyToTheGatewayHost() {
        assertTrue(NavApi.sameHost("https://hardware.oceanlive.org/api/maps/tiles/styles/dark", "https://hardware.oceanlive.org"))
        assertTrue(NavApi.sameHost("https://HARDWARE.oceanlive.org/x", "https://hardware.oceanlive.org"))
        assertFalse(NavApi.sameHost("https://tiles.openfreemap.org/styles/dark", "https://hardware.oceanlive.org"))
        assertFalse(NavApi.sameHost("https://hardware.oceanlive.org.evil.example/x", "https://hardware.oceanlive.org"))
        assertFalse(NavApi.sameHost("http://hardware.oceanlive.org/x", "https://hardware.oceanlive.org"))
    }

    @Test fun aReplyIsKeptUntilNoPromptIsLeft() {
        assertTrue(SpeechQueue.plan(nav = false, navSpeaking = true, replySpeaking = false).wait)
        assertFalse(SpeechQueue.plan(nav = false, navSpeaking = false, replySpeaking = true).wait)
        assertFalse(SpeechQueue.plan(nav = true, navSpeaking = true, replySpeaking = false).wait)
    }
}
