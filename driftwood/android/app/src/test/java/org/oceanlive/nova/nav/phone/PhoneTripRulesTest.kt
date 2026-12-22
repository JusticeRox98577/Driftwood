package org.oceanlive.nova.nav.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.nav.phone.PhoneTripRules.Action
import org.oceanlive.nova.nav.phone.PhoneTripRules.Last
import org.oceanlive.nova.nav.phone.PhoneTripRules.PollState

class PhoneTripRulesTest {
    private fun st(last: Last = Last.OK, fails: Int = 0, since: Long = 10 * 60_000L, signedIn: Boolean = true, online: Boolean = true,
                   awake: Boolean = true, navigating: Boolean = false) = PollState(signedIn, online, awake, since, last, fails, navigating)

    @Test fun pollCadence() {
        assertEquals(10_000L, PhoneTripRules.nextPollMs(st(since = 0)))
        assertEquals(10_000L, PhoneTripRules.nextPollMs(st(since = 179_000)))
        assertEquals(30_000L, PhoneTripRules.nextPollMs(st(since = 181_000)))
        assertEquals(10_000L, PhoneTripRules.nextPollMs(st(navigating = true)))
    }

    @Test fun quietWhenSignedOutOfflineOrAsleep() {
        for (s in listOf(st(signedIn = false), st(online = false), st(awake = false))) {
            assertFalse(PhoneTripRules.shouldAsk(s))
            assertEquals(PhoneTripRules.IDLE_MS, PhoneTripRules.nextPollMs(s))
        }
        assertTrue(PhoneTripRules.shouldAsk(st()))
    }

    @Test fun claimSettledOnlyWhenTheServerAnswered() {
        assertTrue(PhoneTripRules.claimSettled(200)); assertTrue(PhoneTripRules.claimSettled(409))
        for (code in listOf(429, 500, 503, -1, 401)) assertFalse(PhoneTripRules.claimSettled(code))
        assertTrue(PhoneTripRules.claimSettled(404))                             // deleted on the phone meanwhile
    }

    /** A server error says nothing about the claim: the trip is asked for, like after a lost answer. */
    @Test fun aServerErrorLeavesTheClaimOpen() {
        for (code in listOf(500, 502, 503, 524)) assertTrue(PhoneTripRules.claimUnsure(code))
        for (code in listOf(200, 401, 403, 404, 409, 429)) assertFalse(PhoneTripRules.claimUnsure(code))
    }

    /** The claim's answer was lost on the way: the trip on the server says whether it went through. */
    @Test fun aLostClaimIsRecognised() {
        fun now(version: Int, status: String, id: String = trip().id) = trip(version).copy(id = id, status = status)
        val claimed = trip(3)
        assertTrue(PhoneTripRules.claimWentThrough(claimed, now(4, "picked_up"), "car"))
        assertFalse(PhoneTripRules.claimWentThrough(claimed, now(3, "ready"), null))           // it never got there
        assertFalse(PhoneTripRules.claimWentThrough(claimed, now(5, "started"), "car"))        // another car runs it
        assertFalse(PhoneTripRules.claimWentThrough(claimed, now(4, "dismissed"), null))
        assertFalse(PhoneTripRules.claimWentThrough(claimed, now(4, "picked_up"), "phone"))
        assertFalse(PhoneTripRules.claimWentThrough(claimed, now(4, "picked_up", "ZbCdEfGhIjKlMnOpQrStUv"), "car"))
    }

    @Test fun newestEtagWins() {
        assertEquals("t1.4", PhoneTripRules.newerEtag("t1.2", "t1.4"))
        assertEquals("t1.4", PhoneTripRules.newerEtag("t1.4", "t1.3"))
        assertEquals("t1.2", PhoneTripRules.newerEtag("t1.2", null))
        assertEquals(12, PhoneTripRules.etagVersion("a.b.12"))
        assertTrue(PhoneTripRules.finalStatus("dismissed")); assertFalse(PhoneTripRules.finalStatus("started"))
    }

    @Test fun backOffByStatus() {
        assertEquals(Last.OK, PhoneTripRules.outcome(304)); assertEquals(Last.OK, PhoneTripRules.outcome(204)); assertEquals(Last.OK, PhoneTripRules.outcome(200))
        assertEquals(600_000L, PhoneTripRules.nextPollMs(st(PhoneTripRules.outcome(401), 1)))
        assertEquals(3_600_000L, PhoneTripRules.nextPollMs(st(PhoneTripRules.outcome(403), 1)))
        assertEquals(6 * 3_600_000L, PhoneTripRules.nextPollMs(st(PhoneTripRules.outcome(404), 1)))
        assertEquals(300_000L, PhoneTripRules.nextPollMs(st(PhoneTripRules.outcome(429), 1)))
        assertEquals(Last.FAILED, PhoneTripRules.outcome(-1))
        assertEquals(20_000L, PhoneTripRules.nextPollMs(st(Last.FAILED, 1)))
        assertEquals(60_000L, PhoneTripRules.nextPollMs(st(Last.FAILED, 2)))
        assertEquals(300_000L, PhoneTripRules.nextPollMs(st(Last.FAILED, 5)))
    }

    private fun trip(version: Int = 1, stops: List<PhoneStop> = emptyList()) = PhoneTrip("AbCdEfGhIjKlMnOpQrStUv", version, "ready", "T", null,
        PhonePlace("Othello", 46.83, -119.17), false, stops, null, null, null, null)

    @Test fun autoAlwaysStartsOrReplaces() {
        assertEquals(Action.START, PhoneTripRules.decide(trip(), busy = false, runningEtag = null, seenEtag = null))
        assertEquals(Action.REPLACE, PhoneTripRules.decide(trip(), busy = true, runningEtag = "other.1", seenEtag = null))
        // the version already running or already taken: nothing
        assertEquals(Action.IGNORE, PhoneTripRules.decide(trip(2), busy = true, runningEtag = trip(2).etag, seenEtag = null))
        assertEquals(Action.IGNORE, PhoneTripRules.decide(trip(2), busy = false, runningEtag = null, seenEtag = trip(2).etag))
        // edited on the phone (same trip, newer version): the new version replaces the running one
        assertEquals(Action.REPLACE, PhoneTripRules.decide(trip(3), busy = true, runningEtag = trip(2).etag, seenEtag = trip(2).etag))
    }

    @Test fun dropsOnlyStopsBehindTheCar() {
        // Pullman -> Ritzville -> Moses Lake -> Othello-ish, west along ~46.9-47.1 N
        val dest = PhonePlace("Othello", 46.83, -119.17)
        val stops = listOf(PhonePlace("Colfax", 46.88, -117.36), PhonePlace("Ritzville", 47.12, -118.38))
        fun drop(lat: Double, lon: Double) = PhoneTripRules.dropPassedStops(lat, lon, stops, dest) { it.lat to it.lon }.map { it.name }
        assertEquals(listOf("Colfax", "Ritzville"), drop(46.73, -117.18))        // at Pullman: both ahead
        assertEquals(listOf("Colfax", "Ritzville"), drop(46.88, -117.37))        // at Colfax: still there (may charge)
        assertEquals(listOf("Ritzville"), drop(47.0, -117.9))                    // past Colfax
        assertEquals(emptyList<String>(), drop(46.95, -118.9))                   // past both
        // the same with the trip's start known
        val pullman = PhonePlace("Pullman", 46.73, -117.18)
        fun dropFrom(lat: Double, lon: Double) = PhoneTripRules.dropPassedStops(lat, lon, stops, dest, pullman) { it.lat to it.lon }.map { it.name }
        assertEquals(listOf("Colfax", "Ritzville"), dropFrom(46.73, -117.18))
        assertEquals(listOf("Colfax", "Ritzville"), dropFrom(46.88, -117.37))
        assertEquals(listOf("Ritzville"), dropFrom(47.0, -117.9))
        assertEquals(emptyList<String>(), dropFrom(46.95, -118.9))
    }

    /** A charge picked first the other way (Moscow, 13 km east of Pullman; the trip goes west) isn't behind the car. */
    @Test fun aFirstStopTheOtherWayIsKept() {
        val dest = PhonePlace("Othello", 46.83, -119.17)
        val home = PhonePlace("Pullman", 46.73, -117.18)
        val stops = listOf(PhonePlace("Moscow", 46.73, -117.0), PhonePlace("Ritzville", 47.12, -118.38))
        fun drop(lat: Double, lon: Double) = PhoneTripRules.dropPassedStops(lat, lon, stops, dest, home) { it.lat to it.lon }.map { it.name }
        assertEquals(listOf("Moscow", "Ritzville"), drop(46.73, -117.18))        // at home
        assertEquals(listOf("Moscow", "Ritzville"), drop(46.735, -117.2))        // a street or two away
        assertEquals(listOf("Moscow", "Ritzville"), drop(46.73, -117.1))         // on the way to it
        assertEquals(listOf("Ritzville"), drop(46.88, -117.7))                   // well on the way west without it
    }

    @Test fun farFromStart() {
        val pullman = PhonePlace("Pullman", 46.73, -117.18)
        assertFalse(PhoneTripRules.farFromStart(46.731, -117.181, pullman))
        assertTrue(PhoneTripRules.farFromStart(46.80, -117.18, pullman))
        assertFalse(PhoneTripRules.farFromStart(10.0, 10.0, null))
        assertEquals("Starting from where you are, not Pullman.", PhoneTripRules.farNote(pullman))
    }

    @Test fun ecoOnlyWithinTheAllowance() {
        // Pullman to Othello: the slow 188 min "eco" detour against the fastest 144 min is refused (the route-time fix)
        assertFalse(PhoneTripRules.useEco(188.0, 144.0))
        assertTrue(PhoneTripRules.useEco(150.0, 144.0))
        assertTrue(PhoneTripRules.useEco(39.0, 30.0))                            // short trips: 10 min allowance
        assertFalse(PhoneTripRules.useEco(41.0, 30.0))
    }

    /** 0.2 % of the pack per km (0.2 kWh/km on a 100 kWh pack). */
    private val linear = { a: Double, b: Double -> (b - a) * 0.2 }

    @Test fun chargeTargetsReachEachStopAndTheDestination() {
        val t = PhoneTripRules.chargeTargets(50.0, listOf(100.0, 200.0), 300.0, 100.0, 1.0, 10.0, 15.0, linear)
        assertEquals(30.0, t[0].arrivePct, 1e-9); assertEquals(30.0, t[0].chargeToPct, 1e-9)   // already enough for the next stop
        assertEquals(10.0, t[1].arrivePct, 1e-9); assertEquals(35.0, t[1].chargeToPct, 1e-9)   // the reserve at the destination
        assertFalse(t.any { it.short })
    }

    @Test fun chargeTargetsAreCautiousAndWhole() {
        val t = PhoneTripRules.chargeTargets(50.0, listOf(100.0, 200.0), 300.0, 100.0, 1.5, 10.0, 15.0, linear)
        assertEquals(40.0, t[0].chargeToPct, 1e-9)
        assertEquals(20.0, t[1].arrivePct, 1e-9)
        assertEquals(45.0, t[1].chargeToPct, 1e-9)
        val odd = PhoneTripRules.chargeTargets(20.0, listOf(10.0), 123.4, 100.0, 1.0, 10.0, 15.0, linear)
        assertEquals(38.0, odd[0].chargeToPct, 1e-9)                         // 15 + 22.68, rounded up
    }

    @Test fun chargeTargetsNeverOverAFullBattery() {
        val t = PhoneTripRules.chargeTargets(80.0, listOf(100.0), 1000.0, 100.0, 1.0, 10.0, 15.0, linear)
        assertEquals(100.0, t[0].chargeToPct, 1e-9)
        assertTrue(t[0].short)
        assertTrue(PhoneTripRules.chargeTargets(80.0, emptyList(), 100.0, 100.0, 1.0, 10.0, 15.0, linear).isEmpty())
    }
}
