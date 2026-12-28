package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ScreenAtStart.Gear
import org.oceanlive.nova.icc.ScreenAtStart.Mode
import org.oceanlive.nova.icc.ScreenAtStart.Obs
import org.oceanlive.nova.icc.ScreenAtStart.Phase
import org.oceanlive.nova.icc.ScreenAtStart.State
import org.oceanlive.nova.icc.ScreenAtStart.Step
import org.oceanlive.nova.icc.ScreenRotation.Orientation

/** "Screen orientation": target choice, settle detection, Park gating, the turn limit, the move-back retry. */
class ScreenAtStartTest {
    @Test fun looksSeldomWithNothingToDoButStillNoticesAWake() {
        assertEquals(ScreenAtStart.POLL_MS, ScreenAtStart.nextLookMs(true))
        assertEquals(ScreenAtStart.IDLE_MS, ScreenAtStart.nextLookMs(false))
        assertTrue(ScreenAtStart.IDLE_MS * 2 < AmbientLight.WAKE_GAP_MS)
    }

    private val L = Orientation.LANDSCAPE

    /** Runs [s] through readings [pos] every 500 ms from [from] (Park, bridge up unless given), collecting the steps. */
    private fun run(s: State, pos: List<Int?>, from: Long = 0, gear: Gear = Gear.PARK, bridge: Boolean = true): Pair<State, List<Step>> {
        var st = s; val steps = mutableListOf<Step>()
        pos.forEachIndexed { i, p ->
            val step = ScreenAtStart.step(st, Obs(from + i * 500L, bridge, gear, p)); steps += step; st = step.state
        }
        return st to steps
    }
    private fun start() = ScreenAtStart.begin(Mode.LANDSCAPE, null, 0)!!
    private fun sends(steps: List<Step>) = steps.mapNotNull { it.send }

    @Test fun targetChoice() {
        assertNull(ScreenAtStart.target(Mode.LEAVE, L))
        assertEquals(L, ScreenAtStart.target(Mode.LANDSCAPE, null))
        assertEquals(Orientation.PORTRAIT, ScreenAtStart.target(Mode.PORTRAIT, L))
        assertEquals(L, ScreenAtStart.target(Mode.LAST, L))
        assertEquals(Orientation.PORTRAIT, ScreenAtStart.target(Mode.LAST, Orientation.PORTRAIT))
        assertNull(ScreenAtStart.target(Mode.LAST, null))                  // nothing chosen with Home held yet
        assertNull(ScreenAtStart.begin(Mode.LEAVE, L, 0))
        assertNull(ScreenAtStart.begin(Mode.LAST, null, 0))
        assertEquals(Mode.LEAVE, Mode.DEFAULT)
        assertEquals(Mode.LEAVE, Mode.of(null)); assertEquals(Mode.LEAVE, Mode.of("junk"))
        for (m in Mode.entries) assertEquals(m, Mode.of(m.key))
        for (o in Orientation.entries) assertEquals(o, ScreenAtStart.orientationOf(o.label))
        assertNull(ScreenAtStart.orientationOf(null))
    }

    @Test fun settleNeedsTwoSecondsStillOrTwentyMoving() {
        // 2 (landscape-ish) read at 0, settled from 2 s on
        val (_, a) = run(ScreenAtStart.begin(Mode.PORTRAIT, null, 0)!!, List(6) { 2 })
        assertEquals(listOf(Orientation.PORTRAIT), sends(a))
        assertEquals(4, a.indexOfFirst { it.send != null })                // at 2000 ms
        // moving: nothing for 20 s, then taken as settled (stuck) and turned
        val (_, b) = run(start(), List(43) { 7 })
        assertEquals(listOf(L), sends(b))
        assertEquals(41, b.indexOfFirst { it.send != null })               // 20.5 s: more than 20 s
        // a changing reading never settles
        val (_, c) = run(start(), List(30) { if (it % 3 == 0) 7 else 1 })
        assertTrue(sends(c).isEmpty())
        // a failed read neither settles nor resets the time
        val s0 = ScreenAtStart.track(start(), 1, 0)
        assertFalse(ScreenAtStart.settled(s0, null, 5_000))
        assertEquals(s0, ScreenAtStart.track(s0, null, 1_000))
        assertTrue(ScreenAtStart.settled(s0, 1, 2_000))
        assertFalse(ScreenAtStart.settled(s0, 1, 1_999))
    }

    @Test fun waitsForBridgeAndKnownPark() {
        val (s1, a) = run(start(), List(20) { 1 }, bridge = false)
        assertTrue(sends(a).isEmpty()); assertEquals(Phase.WAITING, s1.phase)
        val (s2, b) = run(start(), List(20) { 1 }, gear = Gear.UNKNOWN)
        assertTrue(sends(b).isEmpty()); assertEquals(Phase.WAITING, s2.phase)
        // unknown for more than 3 minutes: given up, logged
        val g = ScreenAtStart.step(s2, Obs(ScreenAtStart.GIVE_UP_MS + 1, true, Gear.UNKNOWN, 1))
        assertEquals(Phase.FINISHED, g.state.phase); assertNull(g.send)
        assertTrue(g.log!!.contains("Park"))
        // then Park: turned
        val (_, c) = run(s2, List(6) { 1 }, from = 10_000)
        assertEquals(listOf(L), sends(c))
    }

    @Test fun drivenAwayStopsInEveryPhase() {
        val d = ScreenAtStart.step(start(), Obs(0, true, Gear.DRIVING, 1))
        assertEquals(Phase.FINISHED, d.state.phase); assertNull(d.send); assertNull(d.android)
        // driven away while a turn runs: nothing more sent, the turn's reading still sets Android
        val turning = start().copy(phase = Phase.TURNING, attempts = 1, phaseAt = 0)
        val (tEnd, tSteps) = run(turning, listOf(7, 7, 1, 7, 2, 2), from = 1000, gear = Gear.DRIVING)
        assertTrue(sends(tSteps).isEmpty())
        assertEquals(listOf(L), tSteps.mapNotNull { it.android })
        assertEquals(Phase.FINISHED, tEnd.phase)
        // driven away, turn never reads the target: Android follows the settled reading after the timeout
        val (tEnd2, tSteps2) = run(turning, List(30) { 7 } + List(10) { 1 }, from = 500, gear = Gear.DRIVING)
        assertTrue(sends(tSteps2).isEmpty())
        assertEquals(listOf(Orientation.PORTRAIT), tSteps2.mapNotNull { it.android })
        assertEquals(Phase.FINISHED, tEnd2.phase)
        // even back in Park after that: no second turn once driven away during the first
        val (_, tSteps3) = run(turning, List(30) { 1 }, from = 500, gear = Gear.DRIVING)
        assertTrue(sends(tSteps3).isEmpty())
        val watching = start().copy(phase = Phase.WATCHING, attempts = 1)
        val w = ScreenAtStart.step(watching, Obs(1000, true, Gear.DRIVING, 1))
        assertEquals(Phase.FINISHED, w.state.phase); assertNull(w.send)
        // finished stays finished
        assertEquals(Step(d.state), ScreenAtStart.step(d.state, Obs(5000, true, Gear.PARK, 1)))
        // the gear as seen: known not P or moving is driving, P is Park, unknown is unknown
        assertEquals(Gear.DRIVING, ScreenAtStart.gearOf(org.oceanlive.nova.link.Gear.D, 0))
        assertEquals(Gear.DRIVING, ScreenAtStart.gearOf(org.oceanlive.nova.link.Gear.UNKNOWN, 500))
        assertEquals(Gear.PARK, ScreenAtStart.gearOf(org.oceanlive.nova.link.Gear.P, 0))
        assertEquals(Gear.UNKNOWN, ScreenAtStart.gearOf(org.oceanlive.nova.link.Gear.UNKNOWN, 0))
        assertEquals(Gear.UNKNOWN, ScreenAtStart.gearOf(null, null))
    }

    @Test fun ownerTurningStops() {
        val o = ScreenAtStart.step(start().copy(phase = Phase.WATCHING, attempts = 1), Obs(0, true, Gear.PARK, 1, ownerTurned = true))
        assertEquals(Phase.FINISHED, o.state.phase); assertNull(o.send)
    }

    @Test fun alreadyThereSetsAndroidOnlyAndFinishesAfterWatching() {
        val (s, a) = run(start(), List(6) { 2 })
        assertTrue(sends(a).isEmpty())
        assertEquals(listOf(L), a.mapNotNull { it.android })
        assertEquals(Phase.WATCHING, s.phase)
        val done = ScreenAtStart.step(s, Obs(s.phaseAt + ScreenAtStart.WATCH_MS, true, Gear.PARK, 2))
        assertEquals(Phase.FINISHED, done.state.phase)
    }

    @Test fun theOwnersCarToday() {
        // 7 (moving) at start, settles at 1 (portrait); turn; 7,1,7,2 then 2: Android set, watched, done; one turn
        val (s1, a) = run(start(), List(4) { 7 } + List(5) { 1 })
        assertEquals(listOf(L), sends(a)); assertEquals(Phase.TURNING, s1.phase)
        val (s2, b) = run(s1, listOf(7, 1, 7, 2), from = 5_000)
        assertEquals(L, b.last().android); assertEquals(Phase.WATCHING, s2.phase)
        val (s3, c) = run(s2, List(62) { 2 }, from = 7_000)
        assertTrue(sends(c).isEmpty()); assertEquals(Phase.FINISHED, s3.phase); assertEquals(1, s3.attempts)
    }

    @Test fun movedBackLateIsTurnedOnceMoreNeverThrice() {
        val (s1, _) = run(start(), List(5) { 1 })                          // turn 1
        val (s2, _) = run(s1, listOf(2), from = 3_000)                      // got there
        assertEquals(Phase.WATCHING, s2.phase)
        // the car's own move finishing late: 7 within 30 s -> waiting again, then settled at 1 -> turn 2
        val (s3, a) = run(s2, listOf(7) + List(6) { 1 }, from = 10_000)
        assertEquals(listOf(L), sends(a)); assertEquals(2, s3.attempts); assertEquals(Phase.TURNING, s3.phase)
        val (s4, _) = run(s3, listOf(2), from = 20_000)
        assertEquals(Phase.WATCHING, s4.phase)
        // moved again: no third turn; Android follows where the screen settles (portrait), then stopped
        val (s5, b) = run(s4, listOf(7) + List(60) { 1 }, from = 25_000)
        assertTrue(sends(b).isEmpty()); assertEquals(Phase.FINISHED, s5.phase)
        assertEquals(ScreenAtStart.MAX_ATTEMPTS, s5.attempts)
        assertEquals(listOf(Orientation.PORTRAIT), b.mapNotNull { it.android })
        assertNull(b[0].android)                                            // not while it reads 7
    }

    @Test fun turnTimeoutRetriesOnceThenStops() {
        val (s1, _) = run(start(), List(5) { 1 })
        assertEquals(Phase.TURNING, s1.phase)
        val t = ScreenAtStart.step(s1, Obs(s1.phaseAt + ScreenAtStart.TURN_TIMEOUT_MS, true, Gear.PARK, 1))
        assertEquals(Phase.WAITING, t.state.phase); assertEquals(Orientation.PORTRAIT, t.android)   // Android follows the reading
        val (s2, a) = run(t.state, List(6) { 1 }, from = t.state.waitSince)
        assertEquals(listOf(L), sends(a)); assertEquals(2, s2.attempts)
        val t2 = ScreenAtStart.step(s2, Obs(s2.phaseAt + ScreenAtStart.TURN_TIMEOUT_MS, true, Gear.PARK, 7))
        assertEquals(Phase.SYNCING, t2.state.phase); assertNull(t2.send); assertNull(t2.android)
        // still moving: no third turn, Android follows once it settles
        val (s3, b) = run(t2.state, List(4) { 7 } + List(6) { 2 }, from = t2.state.phaseAt + 500)
        assertTrue(sends(b).isEmpty()); assertEquals(Phase.FINISHED, s3.phase)
        assertEquals(listOf(L), b.mapNotNull { it.android })
    }

    @Test fun androidNeverLeftOutOfStepWhenNoMoreTurns() {
        // turn 2 made it, Android landscape; then the car moves the screen to portrait and it settles there: sync only
        val two = start().copy(phase = Phase.WATCHING, attempts = 2, phaseAt = 0, lastPos = 2, posSince = 0)
        val (e, a) = run(two, listOf(7, 7, 7, 1, 1, 1, 1, 1, 1), from = 1_000)
        assertTrue(sends(a).isEmpty()); assertEquals(Phase.FINISHED, e.phase)
        assertEquals(listOf(Orientation.PORTRAIT), a.mapNotNull { it.android })
        // driven away during that sync: still only Android set, nothing sent
        val (e2, a2) = run(two, listOf(7, 7, 1, 1, 1, 1, 1, 1), from = 1_000, gear = Gear.DRIVING)
        assertTrue(sends(a2).isEmpty())
        // (driving during WATCHING ends it: the screen was at the target and Android matched)
        assertEquals(Phase.FINISHED, e2.phase)
        // WAITING after 2 turns, settled at a known other reading: Android set to it
        val waiting = start().copy(attempts = 2, waitSince = 0)
        val (e3, a3) = run(waiting, List(6) { 1 })
        assertTrue(sends(a3).isEmpty()); assertEquals(Phase.FINISHED, e3.phase)
        assertEquals(listOf(Orientation.PORTRAIT), a3.mapNotNull { it.android })
        // give-up after a move-back: sync instead of leaving Android
        val g = ScreenAtStart.step(start().copy(attempts = 1, waitSince = 0, lastPos = 7, posSince = 0),
            Obs(ScreenAtStart.GIVE_UP_MS + 1, true, Gear.UNKNOWN, 7))
        assertEquals(Phase.SYNCING, g.state.phase); assertNull(g.send)
        val (e4, a4) = run(g.state, List(6) { 1 }, from = g.state.phaseAt + 500, gear = Gear.UNKNOWN)
        assertTrue(sends(a4).isEmpty()); assertEquals(Phase.FINISHED, e4.phase)
        assertEquals(listOf(Orientation.PORTRAIT), a4.mapNotNull { it.android })
        // driven away while waiting to turn back after a move-back: sync, no turn
        val d = ScreenAtStart.step(start().copy(attempts = 1, waitSince = 0), Obs(0, true, Gear.DRIVING, 7))
        assertEquals(Phase.SYNCING, d.state.phase); assertNull(d.send)
        // sync never settling: bounded, Android set to the last known reading
        val sync = start().copy(phase = Phase.SYNCING, attempts = 2, phaseAt = 0)
        val (e5, a5) = run(sync, List(70) { if (it % 2 == 0) 2 else 7 })
        assertEquals(Phase.FINISHED, e5.phase); assertTrue(sends(a5).isEmpty())
        assertEquals(listOf(L), a5.mapNotNull { it.android })
    }

    @Test fun atMostTwoTurnsWhateverTheReadings() {
        // any long run of mixed readings in Park never sends more than MAX_ATTEMPTS turns, and only the target
        val r = java.util.Random(7)
        repeat(50) {
            val (_, steps) = run(start(), List(2_000) { listOf(1, 2, 7, null)[r.nextInt(4)].takeIf { r.nextInt(10) > 0 } ?: 1 })
            assertTrue(sends(steps).size <= ScreenAtStart.MAX_ATTEMPTS)
            assertTrue(sends(steps).all { it == L })
        }
    }

    @Test fun turnsUseOnlyTheTestedWrites() {
        for (o in Orientation.entries) for ((p, v) in ScreenRotation.writes(o)) {
            assertTrue(ScreenRotation.allowed(p, v))
            assertFalse("POS_LEARN" in p); assertFalse("ROT_SPEED" in p)
        }
    }
}
