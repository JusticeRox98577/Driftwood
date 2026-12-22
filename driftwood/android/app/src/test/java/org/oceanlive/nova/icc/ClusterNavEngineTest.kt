package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ClusterEvent.Value
import org.oceanlive.nova.nav.guide.ClusterTurn

/** A transport that records what it was asked to send and answers from a script (Ok when the script is empty). */
private class FakeTransport : ClusterTransport {
    val sent = ArrayList<Pair<Long, Map<String, Value>>>()
    val answers = ArrayDeque<ClusterSendResult>()
    var always: ClusterSendResult? = null
    var clock: () -> Long = { 0L }
    override fun send(values: Map<String, Value>): ClusterSendResult {
        sent.add(clock() to LinkedHashMap(values))
        return answers.removeFirstOrNull() ?: always ?: ClusterSendResult.Ok
    }
    val clears get() = sent.count { it.second == ClusterEvent.clear() }
    val snapshots get() = sent.filter { it.second != ClusterEvent.clear() }
}

/** Runs the engine the way IccClusterNav's thread does: a pump after every input and whenever it asked for one. */
private class Sim {
    var now = 100_000L
    val t = FakeTransport().also { tr -> tr.clock = { now } }
    val logs = ArrayList<String>()
    val upChanges = ArrayList<Boolean>()
    val failMarks = ArrayList<Boolean>()
    val e = ClusterNavEngine(t, { logs.add(it) }, { upChanges.add(it) }, { failMarks.add(it) })
    private var nextAt: Long? = null

    private fun pump() { nextAt = e.pump(now)?.let { now + it } }
    fun input(block: ClusterNavEngine.() -> Unit) { e.block(); pump() }
    fun offer(turn: ClusterTurn?) { val t0 = now; input { offer(turn, t0) } }
    fun hold(on: Boolean) { val t0 = now; input { hold(on, t0) } }
    /** Moves time forward, running every pump that falls due on the way. */
    fun advance(ms: Long) {
        val end = now + ms
        while (true) {
            val n = nextAt ?: break
            if (n > end) break
            now = n
            pump()
        }
        now = end
    }
    /** Offers [turn] every [everyMs] for [totalMs] (one GPS fix per interval). */
    fun drive(turn: (Int) -> ClusterTurn?, everyMs: Long, totalMs: Long) {
        var k = 0
        var elapsed = 0L
        while (elapsed < totalMs) { offer(turn(k++)); advance(everyMs); elapsed += everyMs }
    }
}

private fun turn(code: Int = 19, d: String = "350", unit: Int = 4, road: String = "Oak Avenue", exit: String? = null) =
    ClusterTurn(code.toByte(), d, unit.toByte(), road, exit)

class ClusterEventTest {
    @Test fun snapshotHasTheFiveCoreKeysWithTheirTypes() {
        val m = ClusterEvent.snapshot(turn(23, "0.3", 1, "Main St"))
        assertEquals(listOf("navRouteState", "navTrunEvent", "navDistanceNextTurn", "navDistanceNextTurnUnit", "navRoadName"), m.keys.toList())
        assertEquals(Value.B(1), m["navRouteState"])
        assertEquals(Value.B(23), m["navTrunEvent"])
        assertEquals(Value.S("0.3"), m["navDistanceNextTurn"])
        assertEquals(Value.B(1), m["navDistanceNextTurnUnit"])
        assertEquals(Value.S("Main St"), m["navRoadName"])
    }

    @Test fun exitInfoOnlyWhenKnown() {
        assertEquals(Value.S("12B"), ClusterEvent.snapshot(turn(exit = "12B"))["navExitInfo"])
        assertFalse(ClusterEvent.snapshot(turn(exit = null)).containsKey("navExitInfo"))
        assertFalse(ClusterEvent.snapshot(turn(exit = "")).containsKey("navExitInfo"))
        // the empty road is still sent (the full snapshot)
        assertEquals(Value.S(""), ClusterEvent.snapshot(turn(road = ""))["navRoadName"])
    }

    @Test fun clearIsRouteStateZeroOnly() {
        assertEquals(mapOf("navRouteState" to Value.B(0)), ClusterEvent.clear())
    }

    @Test fun protocolConstants() {
        assertEquals("clusterproxyservice", ClusterEvent.SERVICE)
        assertEquals("com.harman.car.cluster.IClusterProxyInterface", ClusterEvent.INTERFACE)
        assertEquals(4, ClusterEvent.TX_SEND_EVENT)
        assertEquals(1026, ClusterEvent.EVENT_NAVIGATION)
    }
}

class ClusterOwnersTest {
    @Test fun anyOtherSourceWins() {
        assertFalse(ClusterOwners.otherGuiding(false, null, false))
        assertFalse(ClusterOwners.otherGuiding(false, intArrayOf(), false))
        assertFalse(ClusterOwners.otherGuiding(false, intArrayOf(2), false))     // voice command focus is not guidance
        assertTrue(ClusterOwners.otherGuiding(false, intArrayOf(2, 1), false))
        assertTrue(ClusterOwners.otherGuiding(true, null, false))
        assertTrue(ClusterOwners.otherGuiding(false, null, true))
    }
}

class ClusterNavEngineTest {
    @Test fun firstOfferIsSentAtOnceInFull() {
        val s = Sim()
        s.offer(turn())
        assertEquals(1, s.t.sent.size)
        assertEquals(ClusterEvent.snapshot(turn()), s.t.sent[0].second)
        assertTrue(s.e.up)
        assertEquals(listOf(true), s.upChanges)
        assertEquals(ClusterNavStatus.SHOWING, s.e.status())
    }

    @Test fun unchangedSnapshotsAreNotResentBeforeTheRefresh() {
        val s = Sim()
        s.drive({ turn() }, 1000, 9_000)
        assertEquals(1, s.t.sent.size)
    }

    @Test fun changesWithinASecondWaitAndTheLatestWins() {
        val s = Sim()
        s.offer(turn(d = "400"))
        s.advance(200); s.offer(turn(d = "350"))
        s.advance(200); s.offer(turn(d = "300"))
        assertEquals(1, s.t.sent.size)
        s.advance(599)
        assertEquals(1, s.t.sent.size)
        s.advance(1)
        assertEquals(2, s.t.sent.size)
        assertEquals(Value.S("300"), s.t.sent[1].second["navDistanceNextTurn"])
        assertEquals(1000L, s.t.sent[1].first - s.t.sent[0].first)
    }

    @Test fun neverMoreThanOneTransactionPerSecond() {
        val s = Sim()
        // a new distance every 100 ms, with a clear and a restart in between
        s.drive({ turn(d = "${1000 - it}") }, 100, 20_000)
        s.input { tripEnded() }
        s.advance(300)
        s.drive({ turn(d = "${500 - it}") }, 100, 5_000)
        val times = s.t.sent.map { it.first }
        for (i in 1 until times.size) assertTrue("gap ${times[i] - times[i - 1]}", times[i] - times[i - 1] >= 1000)
        assertTrue(s.t.sent.size >= 24)
    }

    @Test fun refreshEveryTenSecondsWhileFixesComeIn() {
        val s = Sim()
        s.drive({ turn() }, 1000, 35_000)
        val times = s.t.sent.map { it.first - s.t.sent[0].first }
        assertEquals(listOf(0L, 10_000L, 20_000L, 30_000L), times)
        assertTrue(s.t.sent.all { it.second == ClusterEvent.snapshot(turn()) })
    }

    @Test fun noRefreshAfterThirtySecondsWithoutAFix() {
        val s = Sim()
        s.offer(turn())
        s.advance(120_000)
        // refreshes at 10 s and 20 s; the 30 s one finds the last fix 30 s old
        assertEquals(3, s.t.sent.size)
        assertEquals(0, s.t.clears)
        // the next fix updates it again
        s.offer(turn(d = "100"))
        assertEquals(4, s.t.sent.size)
    }

    @Test fun arrivalClears() {
        val s = Sim()
        s.offer(turn())
        s.advance(2_000)
        s.offer(null)
        assertEquals(ClusterEvent.clear(), s.t.sent.last().second)
        assertFalse(s.e.up)
        assertNull(s.e.lastSent)
        assertEquals(listOf(true, false), s.upChanges)
        // further arrived fixes and the trip's end send nothing more
        s.advance(2_000); s.offer(null); s.input { tripEnded() }; s.advance(60_000)
        assertEquals(2, s.t.sent.size)
    }

    @Test fun tripEndClearsOnlyWhatNovaPutThere() {
        val s = Sim()
        s.input { tripEnded() }
        s.advance(5_000)
        assertEquals(0, s.t.sent.size)
        s.offer(turn())
        s.input { tripEnded() }
        s.advance(5_000)
        assertEquals(2, s.t.sent.size)
        assertEquals(1, s.t.clears)
        assertEquals(1000L, s.t.sent[1].first - s.t.sent[0].first)   // the clear waits for the rate limit too
    }

    @Test fun yieldsToAnotherSourceWithoutClearingAndComesBack() {
        val s = Sim()
        s.offer(turn())
        s.advance(1_000)
        s.input { setOtherGuiding(true) }
        assertFalse(s.e.up)
        assertEquals(ClusterNavStatus.WAITING_OTHER, s.e.status())
        s.drive({ turn(d = "${300 - it}") }, 1000, 30_000)
        assertEquals(1, s.t.sent.size)                      // nothing sent, nothing cleared, no refresh
        s.input { tripEnded() }
        s.advance(5_000)
        assertEquals(1, s.t.sent.size)                      // their turn is on screen: no clear at the end either
        assertTrue(s.logs.any { "yielding" in it })
    }

    @Test fun sendsAtOnceWhenTheOtherSourceEnds() {
        val s = Sim()
        s.offer(turn())
        s.advance(5_000)
        s.input { setOtherGuiding(true) }
        s.offer(turn())
        s.advance(3_000)
        s.input { setOtherGuiding(false) }
        assertEquals(2, s.t.sent.size)
        assertEquals(ClusterEvent.snapshot(turn()), s.t.sent[1].second)   // the same turn, sent again in full
        assertTrue(s.e.up)
    }

    @Test fun reroutingHoldsThenClearsAfterFifteenSeconds() {
        val s = Sim()
        s.offer(turn())
        s.advance(1_000)
        s.hold(true)
        s.drive({ turn(d = "${900 - it}") }, 1000, 14_000)   // the old route's fixes keep coming
        assertEquals(1, s.t.sent.size)
        s.advance(1_000)
        assertEquals(2, s.t.sent.size)
        assertEquals(ClusterEvent.clear(), s.t.sent[1].second)
        // the new route: the next fix goes out in full
        s.hold(false)
        s.advance(1_000)
        assertEquals(2, s.t.sent.size)                      // not the old route's last snapshot
        s.offer(turn(code = 23, d = "200"))
        assertEquals(3, s.t.sent.size)
        assertEquals(Value.B(23), s.t.sent[2].second["navTrunEvent"])
    }

    @Test fun shortRerouteResumesWithAFullSnapshotEvenIfUnchanged() {
        val s = Sim()
        s.offer(turn())
        s.advance(1_000)
        s.hold(true)
        s.advance(4_000)
        s.hold(false)
        s.offer(turn())                                     // the same turn on the new route
        assertEquals(2, s.t.sent.size)
        assertEquals(0, s.t.clears)
    }

    @Test fun offRouteKeepsTheLastSnapshot() {
        val s = Sim()
        s.offer(turn())
        s.drive({ turn() }, 1000, 25_000)                   // off-route fixes map to the same turn: refreshes only
        assertEquals(0, s.t.clears)
        assertEquals(3, s.t.sent.size)
    }

    @Test fun switchingOffClearsAndOnSendsAgain() {
        val s = Sim()
        s.offer(turn())
        s.advance(1_000)
        s.input { setEnabled(false) }
        assertEquals(1, s.t.clears)
        assertEquals(ClusterNavStatus.OFF, s.e.status())
        s.drive({ turn() }, 1000, 20_000)
        assertEquals(2, s.t.sent.size)
        s.input { setEnabled(true) }
        s.offer(turn())
        assertEquals(3, s.t.sent.size)
        assertTrue(s.e.up)
    }

    @Test fun offWhileAnotherSourceGuidesDoesNotClear() {
        val s = Sim()
        s.offer(turn())
        s.input { setOtherGuiding(true) }
        s.advance(2_000)
        s.input { setEnabled(false) }
        s.advance(2_000)
        assertEquals(0, s.t.clears)
    }

    @Test fun noServiceIsLookedUpAgainEveryThirtySecondsOnlyWhileGuiding() {
        val s = Sim()
        s.t.always = ClusterSendResult.NoService
        s.drive({ turn(d = "${900 - it}") }, 1000, 95_000)
        val times = s.t.sent.map { it.first - s.t.sent[0].first }
        assertEquals(listOf(0L, 30_000L, 60_000L, 90_000L), times)
        assertEquals(1, s.logs.count { it == "no cluster service" })
        assertEquals(ClusterNavStatus.LOOKING, s.e.status())   // during the trip: still looking
        s.input { tripEnded() }
        assertEquals(ClusterNavStatus.NOT_AVAILABLE, s.e.status())
        s.advance(300_000)
        assertEquals(4, s.t.sent.size)                      // never when no trip runs
        // it appears later: the next trip shows the turn
        s.t.always = null
        s.offer(turn())
        assertEquals(5, s.t.sent.size)
        assertEquals(ClusterNavStatus.SHOWING, s.e.status())
    }

    @Test fun failuresBackOffAndASuccessResets() {
        val s = Sim()
        s.t.always = ClusterSendResult.Failed("transact returned false")
        s.drive({ turn(d = "${2000 - it}") }, 500, 200_000)
        val gaps = s.t.sent.map { it.first }.zipWithNext { a, b -> b - a }
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L), gaps.take(8))
        assertEquals(ClusterNavStatus.NOT_TAKEN, s.e.status())
        assertEquals(listOf(true), s.failMarks)
        assertFalse(s.e.disabledForTrip)                    // failures (not refusals) never stop it
        s.t.always = null
        s.advance(60_000)
        s.offer(turn(d = "1"))
        val n = s.t.sent.size
        s.advance(1_000); s.offer(turn(d = "2"))
        assertEquals(n + 1, s.t.sent.size)                  // back to the 1 s rate
        assertEquals(ClusterNavStatus.SHOWING, s.e.status())
        assertEquals(listOf(true, false), s.failMarks)
        assertEquals(1, s.logs.count { it.startsWith("cluster update failed") })
        assertTrue(s.logs.any { "again" in it })
    }

    @Test fun backoffValues() {
        assertEquals(0L, ClusterNavEngine.backoffMs(0))
        assertEquals(1_000L, ClusterNavEngine.backoffMs(1))
        assertEquals(2_000L, ClusterNavEngine.backoffMs(2))
        assertEquals(32_000L, ClusterNavEngine.backoffMs(6))
        assertEquals(60_000L, ClusterNavEngine.backoffMs(7))
        assertEquals(60_000L, ClusterNavEngine.backoffMs(1000))
    }

    @Test fun fiveRefusalsStopItForTheTripAndTheNextTripTriesAgain() {
        val s = Sim()
        s.t.always = ClusterSendResult.Refused("java.lang.SecurityException")
        s.drive({ turn(d = "${900 - it}") }, 1000, 200_000)
        assertEquals(5, s.t.sent.size)
        assertTrue(s.e.disabledForTrip)
        assertEquals(ClusterNavStatus.NOT_TAKEN, s.e.status())
        assertEquals(1, s.logs.count { "stopped for this trip" in it && "SecurityException" in it })
        s.input { tripEnded() }
        s.advance(5_000)
        assertEquals(5, s.t.sent.size)                      // nothing of Nova's was ever shown: no clear
        s.t.always = null
        s.offer(turn())
        assertEquals(6, s.t.sent.size)
        assertFalse(s.e.disabledForTrip)
    }

    @Test fun aFailureBetweenRefusalsBreaksTheRun() {
        val s = Sim()
        repeat(4) { s.t.answers.add(ClusterSendResult.Refused("java.lang.IllegalArgumentException")) }
        s.t.answers.add(ClusterSendResult.Failed("DeadObjectException"))
        repeat(4) { s.t.answers.add(ClusterSendResult.Refused("java.lang.IllegalArgumentException")) }
        s.t.always = ClusterSendResult.Ok
        s.drive({ turn(d = "${900 - it}") }, 1000, 400_000)
        assertFalse(s.e.disabledForTrip)
        assertTrue(s.e.up)
    }

    @Test fun aThrowingTransportCountsAsAFailure() {
        val s = Sim()
        val e = ClusterNavEngine({ throw IllegalStateException("boom") })
        assertNull(e.pump(0))
        e.offer(turn(), 0)
        val next = e.pump(0)
        assertEquals(1_000L, next)
        assertEquals(1, e.transactions)
        assertEquals(ClusterNavStatus.NOT_TAKEN, e.status())
        assertFalse(s.e.up)
    }

    @Test fun startupClearsATurnLeftByADeadProcess() {
        val s = Sim()
        s.input { restore(persistedUp = true, failedBefore = false) }
        assertEquals(1, s.t.clears)
        assertFalse(s.e.up)
        assertEquals(listOf(false), s.upChanges)
    }

    @Test fun startupDoesNotClearWhileAnotherSourceGuides() {
        val s = Sim()
        s.input { setOtherGuiding(true) }
        s.input { restore(persistedUp = true, failedBefore = false) }
        s.advance(10_000)
        assertEquals(0, s.t.sent.size)
        assertEquals(listOf(false), s.upChanges)            // the persisted flag goes down: their turn is on screen
    }

    @Test fun startupFailureMarkShowsInTheStatus() {
        val s = Sim()
        s.input { restore(persistedUp = false, failedBefore = true) }
        assertEquals(ClusterNavStatus.NOT_TAKEN, s.e.status())
        s.offer(turn())
        assertEquals(ClusterNavStatus.SHOWING, s.e.status())
        assertEquals(listOf(false), s.failMarks)
    }

    @Test fun aClearThatKeepsFailingGivesUp() {
        val s = Sim()
        s.offer(turn())
        s.t.always = ClusterSendResult.Failed("RemoteException")
        s.input { tripEnded() }
        s.advance(600_000)
        assertEquals(1 + 5, s.t.sent.size)
        assertTrue(s.e.up)                                  // still believed up: the next start tries again
        assertTrue(s.logs.any { "couldn't clear" in it })
    }

    @Test fun clearWithoutServiceForgetsTheTurn() {
        val s = Sim()
        s.offer(turn())
        s.t.always = ClusterSendResult.NoService            // the renderer restarted: nothing of Nova's is shown
        s.advance(1_000)
        s.input { tripEnded() }
        s.advance(5_000)
        assertFalse(s.e.up)
        assertEquals(2, s.t.sent.size)
    }

    @Test fun aNewTripTakingOverSendsItsTurnWithoutAClear() {
        val s = Sim()
        s.offer(turn())
        s.advance(3_000)
        s.input { routeChanged() }
        s.offer(turn(code = 23))
        assertEquals(0, s.t.clears)
        assertEquals(2, s.t.sent.size)
    }

    @Test fun idleWhenNothingIsDue() {
        val s = Sim()
        assertNull(s.e.pump(0))
        assertEquals(ClusterNavEngine.Decision.Idle, s.e.decide(0))
        assertEquals(ClusterNavStatus.READY, s.e.status())
    }

    // ---------------------------------------------------------------- review fixes

    @Test fun mapsOrWazeGuidingClearsNovasTurnInsteadOfLeavingItFrozen() {
        val s = Sim()
        s.offer(turn())
        s.advance(3_000)
        s.input { setOthers(writing = false, notWriting = true) }   // Maps / Waze: they never write to the cluster
        s.advance(1_000)
        assertEquals(2, s.t.sent.size)
        assertEquals(ClusterEvent.clear(), s.t.sent[1].second)
        assertFalse(s.e.up)
        assertEquals(listOf(true, false), s.upChanges)
        assertEquals(ClusterNavStatus.WAITING_OTHER, s.e.status())
        // while they guide: nothing more, no refresh, nothing at the trip's end
        s.drive({ turn(d = "${300 - it}") }, 1000, 30_000)
        assertEquals(2, s.t.sent.size)
        // they stop: Nova's turn comes back in full at once
        s.input { setOthers(writing = false, notWriting = false) }
        assertEquals(3, s.t.sent.size)
        assertTrue(s.e.up)
        s.advance(1_000)
        s.input { tripEnded() }
        s.advance(2_000)
        assertEquals(4, s.t.sent.size)
        assertEquals(ClusterEvent.clear(), s.t.sent[3].second)
    }

    @Test fun mapsOrWazeThenTheTripEndsStillLeavesTheClusterClear() {
        val s = Sim()
        s.offer(turn())
        s.advance(500)                                       // the clear waits for the 1 s gap
        s.input { setOthers(writing = false, notWriting = true) }
        s.input { tripEnded() }
        s.advance(5_000)
        assertEquals(1, s.t.clears)
        assertFalse(s.e.up)
    }

    @Test fun aSourceThatWritesStillYieldsWithoutAClear() {
        val s = Sim()
        s.offer(turn())
        s.advance(2_000)
        s.input { setOthers(writing = true, notWriting = true) }     // CarPlay and Maps at once: CarPlay's turn is up
        s.advance(5_000)
        assertEquals(0, s.t.clears)
        assertFalse(s.e.up)
    }

    @Test fun startupClearsWhileOnlyMapsOrWazeGuides() {
        val s = Sim()
        s.input { setOthers(writing = false, notWriting = true) }
        s.input { restore(persistedUp = true, failedBefore = false) }
        assertEquals(1, s.t.clears)
    }

    @Test fun aLateFixAfterTheTripEndedIsIgnored() {
        val s = Sim()
        s.input { offer(turn(), s.now, trip = 7) }
        s.advance(2_000)
        s.input { tripEnded(7) }
        s.advance(1_000)
        assertEquals(1, s.t.clears)
        // a fix of trip 7 that was already queued arrives after the end: it must not show the old turn again
        s.input { offer(turn(d = "300"), s.now, trip = 7) }
        s.input { offer(null, s.now, trip = 7) }
        s.advance(60_000)
        assertEquals(2, s.t.sent.size)
        assertFalse(s.e.guiding)
        assertFalse(s.e.up)
        // the next trip shows its turn
        s.input { offer(turn(code = 23), s.now, trip = 8) }
        assertEquals(3, s.t.sent.size)
        assertTrue(s.e.up)
    }

    @Test fun anOlderTripsEndDoesNotStopANewerTrip() {
        val s = Sim()
        s.input { offer(turn(), s.now, trip = 1) }
        s.advance(2_000)
        s.input { offer(turn(code = 23), s.now, trip = 2) }      // a new trip took over without a gap
        s.input { tripEnded(1) }
        s.advance(5_000)
        assertEquals(0, s.t.clears)
        assertTrue(s.e.guiding)
        assertTrue(s.e.up)
    }

    @Test fun aClearGetsItsOwnFiveTriesAfterFailuresDuringTheTrip() {
        val s = Sim()
        s.offer(turn())
        s.t.always = ClusterSendResult.Failed("RemoteException")
        s.drive({ turn(d = "${900 - it}") }, 1000, 20_000)         // four failed updates (1 + 2 + 4 + 8 s)
        val failedSends = s.t.sent.size - 1
        assertTrue(failedSends >= 4)
        s.input { tripEnded() }
        s.advance(600_000)
        assertEquals(1 + failedSends + 5, s.t.sent.size)
        assertTrue(s.logs.any { "couldn't clear" in it })
    }

    @Test fun aGivenUpClearDuringARerouteWaitsQuietlyAndIsTriedAgainOnceItAnswers() {
        val s = Sim()
        s.offer(turn())
        s.advance(1_000)
        s.hold(true)
        s.t.always = ClusterSendResult.Failed("RemoteException")
        s.advance(600_000)                                          // the hold ran out; five clears failed: given up
        assertTrue(s.logs.any { "couldn't clear" in it })
        assertTrue(s.e.up)
        val sent = s.t.sent.size
        assertNull(s.e.pump(s.now))                                 // nothing due: no run every millisecond
        s.advance(600_000)
        assertEquals(sent, s.t.sent.size)
        // the display answers again (the new route's turn), then the next clear is tried and works
        s.t.always = null
        s.hold(false)
        s.offer(turn(code = 23))
        s.advance(2_000)
        assertTrue(s.t.sent.size > sent)
        s.hold(true)
        s.advance(60_000)
        assertEquals(ClusterEvent.clear(), s.t.sent.last().second)
        assertFalse(s.e.up)
    }

    @Test fun coastPlaysUpRunsOut() {
        assertFalse(IccClusterNav.coastUpNow(0, 5_000))
        assertTrue(IccClusterNav.coastUpNow(1_000, 1_000))
        assertTrue(IccClusterNav.coastUpNow(1_000, 1_000 + IccClusterNav.COASTPLAY_UP_MS - 1))
        assertFalse(IccClusterNav.coastUpNow(1_000, 1_000 + IccClusterNav.COASTPLAY_UP_MS))
    }

    @Test fun lookingWhileTheServiceIsMissingDuringATrip() {
        val s = Sim()
        s.t.always = ClusterSendResult.NoService
        s.offer(turn())
        assertEquals(ClusterNavStatus.LOOKING, s.e.status())
        s.input { tripEnded() }
        assertEquals(ClusterNavStatus.NOT_AVAILABLE, s.e.status())
    }

    @Test fun ownersTellWritersFromHeadUnitApps() {
        assertFalse(ClusterOwners.otherWriting(null, false))
        assertTrue(ClusterOwners.otherWriting(intArrayOf(1), false))
        assertTrue(ClusterOwners.otherWriting(null, true))
        assertFalse(ClusterOwners.otherWriting(intArrayOf(2), false))
    }
}
