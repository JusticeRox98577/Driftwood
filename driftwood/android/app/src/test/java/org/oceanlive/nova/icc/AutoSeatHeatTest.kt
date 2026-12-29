package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.AutoSeatHeat.Command
import org.oceanlive.nova.icc.AutoSeatHeat.Obs
import org.oceanlive.nova.icc.AutoSeatHeat.Passenger
import org.oceanlive.nova.icc.AutoSeatHeat.Phase
import org.oceanlive.nova.icc.AutoSeatHeat.Seat
import org.oceanlive.nova.icc.AutoSeatHeat.Settings
import org.oceanlive.nova.icc.AutoSeatHeat.State
import org.oceanlive.nova.icc.AutoSeatHeat.StepDown
import java.io.File

class AutoSeatHeatTest {
    private val a = AutoSeatHeat
    private val on = Settings(on = true)
    private val MIN = 60_000L

    /** Readings: seat statuses raw (4 off as LiveData assumes; compared raw only), wheel 0 off. */
    private fun obs(c: Double? = 3.0, valid: Boolean? = true, bridge: Boolean = true, occupied: Boolean? = null,
                    driver: Int? = 4, passenger: Int? = 4, wheel: Int? = 0) =
        Obs(bridge, c, valid, mapOf(Seat.DRIVER to driver, Seat.PASSENGER to passenger, Seat.WHEEL to wheel), occupied)

    /** Two agreeing looks at [t0] and [t0] + POLL: the decision. */
    private fun decide(s: Settings = on, o: Obs = obs(), f: Boolean = false, st: State = a.start(0), t0: Long = 1_000): AutoSeatHeat.Step {
        val first = a.tick(st, t0, o, s, f)
        assertEquals(Phase.WAITING, first.state.phase)
        assertTrue(first.commands.isEmpty())
        return a.tick(first.state, t0 + AutoSeatHeat.POLL_MS, o, s, f)
    }

    /** The seat status the car reads for a level we set (LiveData: 4 off, 3/2/1 level 1/2/3). */
    private fun reads(level: Int) = 4 - level

    /** Readings where the car follows the levels in [st] (and the wheel reads on while ours). */
    private fun following(st: State) = obs(driver = reads(st.seat(Seat.DRIVER).level), passenger = reads(st.seat(Seat.PASSENGER).level))

    private fun levels(cmds: List<Command>) = cmds.filterIsInstance<Command.Level>().map { it.seat to it.level }
    private fun note(cmds: List<Command>) = cmds.filterIsInstance<Command.Note>().singleOrNull()?.text

    // ---- defaults and settings ----

    @Test fun defaults() {
        val d = Settings()
        assertFalse(d.on)                                   // off until the owner switches it on
        assertEquals(10.0, d.belowC, 0.0)
        assertEquals(3, d.driverLevel)
        assertEquals(Passenger.OCCUPIED, d.passenger)       // a passenger-seat occupancy reading exists (BCM_SBRMATSTPASS)
        assertFalse(d.wheel)
        assertEquals(StepDown.STANDARD, d.stepDown)
        assertEquals(50, a.shown(d.belowC, true))           // 10 °C is 50 °F
    }

    @Test fun offDoesNothing() {
        val r = a.tick(a.start(0), 1_000, obs(), Settings(), false)
        assertEquals(Phase.DONE, r.state.phase)
        assertTrue(r.commands.none { it is Command.Level || it is Command.WheelPress })
    }

    @Test fun sanitizeKeepsRanges() {
        val s = a.sanitize(Settings(belowC = 99.0, driverLevel = 7))
        assertEquals(AutoSeatHeat.BELOW_MAX_C, s.belowC, 0.0)
        assertEquals(3, s.driverLevel)
        assertEquals(1, a.sanitize(Settings(driverLevel = 0)).driverLevel)
        assertEquals(AutoSeatHeat.DEFAULT_BELOW_C, a.sanitize(Settings(belowC = Double.NaN)).belowC, 0.0)
        assertEquals(AutoSeatHeat.BELOW_MIN_C, a.sanitize(Settings(belowC = -80.0)).belowC, 0.0)
    }

    @Test fun profileOverridesOnAndLevel() {
        assertTrue(a.effective(Settings(on = false), true, null).on)
        assertFalse(a.effective(on, false, 2).on)
        assertEquals(2, a.effective(on, null, 2).driverLevel)
        assertEquals(3, a.effective(on, null, 9).driverLevel)          // out of range: Settings' level
        assertEquals(on, a.effective(on, null, null))
        // the profile's level also goes to a "same as driver" passenger
        val r = decide(a.effective(on.copy(passenger = Passenger.SAME), true, 1))
        assertEquals(listOf(Seat.DRIVER to 1, Seat.PASSENGER to 1), levels(r.commands))
    }

    // ---- threshold, plausibility, waiting ----

    @Test fun coldTurnsOnWithANote() {
        val r = decide()
        assertEquals(Phase.ACTIVE, r.state.phase)
        assertEquals(listOf(Seat.DRIVER to 3), levels(r.commands))
        assertEquals("Seats warming (3°C outside)", note(r.commands))
        assertEquals(3.0, r.state.outsideC!!, 0.0)
    }

    @Test fun thresholdIsStrictlyBelow() {
        assertEquals(Phase.DONE, decide(o = obs(c = 10.0)).state.phase)
        assertEquals(Phase.ACTIVE, decide(o = obs(c = 9.9)).state.phase)
        val warm = decide(o = obs(c = 15.0))
        assertEquals(Phase.DONE, warm.state.phase)
        assertTrue(levels(warm.commands).isEmpty())
        assertTrue(warm.state.why!!.contains("15°C outside, not below 10°C"))
        assertTrue(a.cold(-5.0, 0.0)); assertFalse(a.cold(0.0, 0.0))
    }

    @Test fun implausibleReadingsAreIgnored() {
        assertNull(a.plausible(-40.0, true))       // the usual "no value"
        assertNull(a.plausible(60.0, true))
        assertNull(a.plausible(Double.NaN, true))
        assertNull(a.plausible(5.0, false))        // the car says it isn't valid
        assertNull(a.plausible(5.0, null))         // valid flag not read
        assertNull(a.plausible(null, true))
        assertEquals(-39.5, a.plausible(-39.5, true)!!, 0.0)
        var st = a.start(0)
        for (i in 1..5) st = a.tick(st, i * 5_000L, obs(c = -40.0), on, false).state
        assertEquals(Phase.WAITING, st.phase)
        assertNull(st.candidate)
    }

    @Test fun needsTwoAgreeingReadings() {
        var r = a.tick(a.start(0), 1_000, obs(c = 3.0), on, false)
        assertEquals(Phase.WAITING, r.state.phase)
        r = a.tick(r.state, 6_000, obs(c = 25.0), on, false)            // jumped: starts over from 25
        assertEquals(Phase.WAITING, r.state.phase)
        r = a.tick(r.state, 11_000, obs(c = 3.0), on, false)            // jumped back
        assertEquals(Phase.WAITING, r.state.phase)
        r = a.tick(r.state, 16_000, obs(c = 4.5), on, false)            // within 2 °C: agreed
        assertEquals(Phase.ACTIVE, r.state.phase)
        assertEquals(4.5, r.state.outsideC!!, 0.0)
        // an invalid reading in between starts the agreement over
        var s = a.tick(a.start(0), 1_000, obs(c = 3.0), on, false).state
        s = a.tick(s, 6_000, obs(c = 3.0, valid = false), on, false).state
        assertNull(s.candidate)
        assertEquals(Phase.WAITING, a.tick(s, 11_000, obs(c = 3.0), on, false).state.phase)
    }

    @Test fun waitsUpToTwoMinutesThenGivesUp() {
        var st = a.start(0)
        st = a.tick(st, 60_000, obs(c = null), on, false).state
        assertEquals(Phase.WAITING, st.phase)
        val r = a.tick(st, AutoSeatHeat.WAIT_MS + 1, obs(c = null), on, false)
        assertEquals(Phase.DONE, r.state.phase)
        assertTrue(r.commands.none { it is Command.Level })
        assertTrue(r.state.why!!.contains("no valid outside temperature"))
        // a reading arriving late is used while still within the window
        var w = a.tick(a.start(0), 100_000, obs(), on, false).state
        w = a.tick(w, 110_000, obs(), on, false).state
        assertEquals(Phase.ACTIVE, w.phase)
    }

    @Test fun noBridgeDoesNothingAndSaysSo() {
        var st = a.start(0)
        for (t in listOf(5_000L, 60_000L, 119_000L)) {
            val r = a.tick(st, t, obs(bridge = false), on, false)
            assertTrue(r.commands.isEmpty()); st = r.state
        }
        val r = a.tick(st, 121_000, obs(bridge = false), on, false)
        assertEquals(Phase.DONE, r.state.phase)
        assertTrue(r.state.why!!.contains("bridge isn't answering"))
        assertTrue(r.commands.all { it is Command.Log })
    }

    // ---- once per wake ----

    @Test fun decidesOncePerWake() {
        // warm at the start: a later cold reading changes nothing (no second decision, no flapping)
        var st = decide(o = obs(c = 12.0)).state
        assertEquals(Phase.DONE, st.phase)
        for (t in listOf(20_000L, 60_000L, 30 * MIN)) {
            val r = a.tick(st, t, obs(c = -5.0), on, false)
            assertTrue(r.commands.isEmpty()); st = r.state
        }
        // cold at the start: the turn-on is sent once, never again
        var s2 = decide().state
        var sends = 0
        for (t in 1..20) {
            val r = a.tick(s2, 6_000L + t * 5_000L, obs(driver = 1), on, false)
            sends += r.commands.count { it is Command.Level && it.level == 3 }
            assertTrue(r.commands.none { it is Command.Note })
            s2 = r.state
        }
        assertEquals(0, sends)
    }

    @Test fun persistedStateRoundTrips() {
        val st = a.manual(decide(on.copy(passenger = Passenger.SAME, wheel = true)).state, Seat.PASSENGER)
        val back = a.decode(a.encode(st))!!
        assertEquals(st.phase, back.phase)
        assertEquals(st.activeAt, back.activeAt)
        assertEquals(st.outsideC, back.outsideC)
        for (s in Seat.entries) {
            assertEquals(st.seat(s).start, back.seat(s).start)
            assertEquals(st.seat(s).level, back.seat(s).level)
            assertEquals(st.seat(s).managed, back.seat(s).managed)
            assertEquals(st.seat(s).overridden, back.seat(s).overridden)
        }
        val done = State(phase = Phase.DONE, wokeAt = 5, why = "15°C outside | not cold")
        assertEquals(Phase.DONE, a.decode(a.encode(done))!!.phase)
        assertNull(a.decode(null)); assertNull(a.decode("")); assertNull(a.decode("NOPE|1|2|3|4|5")); assertNull(a.decode("ACTIVE|x"))
    }

    // ---- step-down ----

    @Test fun stepDownTimeline() {
        assertEquals(3, a.levelAt(3, 0, StepDown.STANDARD))
        assertEquals(3, a.levelAt(3, 10 * MIN - 1, StepDown.STANDARD))
        assertEquals(2, a.levelAt(3, 10 * MIN, StepDown.STANDARD))
        assertEquals(1, a.levelAt(3, 20 * MIN, StepDown.STANDARD))
        assertEquals(0, a.levelAt(3, 30 * MIN, StepDown.STANDARD))
        assertEquals(2, a.levelAt(2, 10 * MIN, StepDown.STANDARD))     // a lower start keeps its level until it's above the curve
        assertEquals(1, a.levelAt(1, 20 * MIN, StepDown.STANDARD))
        assertEquals(3, a.levelAt(3, 120 * MIN, StepDown.OFF))
    }

    @Test fun stepDownSendsEachStepOnceThenFinishes() {
        var st = decide(on.copy(passenger = Passenger.SAME)).state
        val t0 = st.activeAt!!
        val sent = ArrayList<Pair<Long, Pair<Seat, Int>>>()
        var t = t0
        while (t < t0 + 35 * MIN && st.phase != Phase.DONE) {
            t += AutoSeatHeat.POLL_MS
            val r = a.tick(st, t, following(st), on.copy(passenger = Passenger.SAME), false)
            levels(r.commands).forEach { sent += (t - t0) to it }
            st = r.state
        }
        assertEquals(listOf(Seat.DRIVER to 2, Seat.PASSENGER to 2, Seat.DRIVER to 1, Seat.PASSENGER to 1,
            Seat.DRIVER to 0, Seat.PASSENGER to 0), sent.map { it.second })
        assertTrue(sent.take(2).all { it.first in 10 * MIN until 10 * MIN + AutoSeatHeat.POLL_MS })
        assertTrue(sent.drop(4).all { it.first in 30 * MIN until 30 * MIN + AutoSeatHeat.POLL_MS })
        assertEquals(Phase.DONE, st.phase)
        assertTrue(st.why!!.contains("stepped down"))
    }

    /** An update while it still waited for the temperature: that belonged to the car start, so nothing is switched on any more. */
    @Test fun anUpdateDuringTheWaitEndsIt() {
        val waits = a.decode(a.encode(a.tick(a.start(20_000), 25_000, obs(), on, false).state))!!
        assertEquals(Phase.WAITING, waits.phase)
        val taken = a.takenUp(waits, carStart = false)
        assertEquals(Phase.DONE, taken.phase)
        for (t in listOf(60_000L, 65_000L, 70_000L)) assertTrue(a.tick(taken, t, obs(), on, false).commands.isEmpty())
        // a crash right at the car start: it goes on
        assertEquals(waits, a.takenUp(waits, carStart = true))
        // what warms already is stepped down all the same
        val warms = decide().state
        for (start in listOf(true, false)) assertEquals(warms, a.takenUp(warms, start))
    }

    /** A step-down would switch a climate on that the driver turned off: it waits until it is on again. */
    @Test fun noStepDownWhileTheClimateIsOff() {
        val s = on.copy(wheel = true, passenger = Passenger.OFF)
        var st = decide(s, obs(wheel = 0)).state
        val t0 = st.activeAt!!
        st = a.tick(st, t0 + 5_000, obs(wheel = 1, driver = 1), s, false).state
        st = a.tick(st, t0 + 10_000, obs(wheel = 1, driver = 1), s, false).state
        for (min in listOf(10L, 15, 20, 30, 40)) {
            val r = a.tick(st, t0 + min * MIN, obs(wheel = 1, driver = 1).copy(climateOff = true), s, false)
            assertTrue("$min min: ${r.commands}", r.commands.isEmpty()); assertEquals(Phase.ACTIVE, r.state.phase); st = r.state
        }
        val r = a.tick(st, t0 + 41 * MIN, obs(wheel = 1, driver = 1), s, false)
        assertEquals(listOf(Seat.DRIVER to 0), levels(r.commands)); assertTrue(Command.WheelPress(false) in r.commands)
    }

    @Test fun noStepDownLeavesTheSeatsOnAndStops() {
        val off = on.copy(stepDown = StepDown.OFF)
        val r = decide(off)
        assertEquals(listOf(Seat.DRIVER to 3), levels(r.commands))
        val t0 = r.state.activeAt!!
        // until the car has taken it; then nothing more to do: no more polling
        assertEquals(Phase.ACTIVE, a.tick(r.state, t0 + 5_000, obs(driver = 4), off, false).state.phase)
        val x = a.tick(r.state, t0 + 5_000, obs(driver = 1), off, false)
        assertEquals(Phase.DONE, x.state.phase); assertTrue(levels(x.commands).isEmpty())
        assertTrue(a.tick(x.state, 60 * MIN, obs(), off, false).commands.isEmpty())
        // a status that can't be read ends it too
        assertEquals(Phase.DONE, a.tick(decide(off, obs(driver = null)).state, t0 + AutoSeatHeat.WAIT_MS, obs(driver = null), off, false).state.phase)
    }

    @Test fun switchedOffInSettingsMidDriveStopsWithoutTouchingSeats() {
        val st = decide().state
        val r = a.tick(st, 11 * MIN, obs(), on.copy(on = false), false)
        assertEquals(Phase.DONE, r.state.phase)
        assertTrue(levels(r.commands).isEmpty())
    }

    // ---- the owner always wins ----

    @Test fun manualChangeStopsThatSeatOnly() {
        val s = on.copy(passenger = Passenger.SAME)
        var st = decide(s).state
        st = a.manual(st, Seat.DRIVER)                          // the owner pressed the driver seat (strip, screen, profile…)
        st = a.tick(st, st.activeAt!! + 5_000, obs(driver = 1, passenger = 1), s, false).state
        val r = a.tick(st, st.activeAt!! + 10 * MIN, obs(driver = 1, passenger = 1), s, false)
        assertEquals(listOf(Seat.PASSENGER to 2), levels(r.commands))   // the driver seat is never touched again
        var x = r.state
        var t = st.activeAt!! + 10 * MIN
        while (x.phase != Phase.DONE) { t += AutoSeatHeat.POLL_MS; val y = a.tick(x, t, following(x).copy(
            status = following(x).status + (Seat.DRIVER to 1)), s, false)
            assertTrue(levels(y.commands).none { it.first == Seat.DRIVER }); x = y.state }
        assertTrue(x.why!!.contains("you took over"))
    }

    @Test fun manualChangeBeforeTheDecisionSkipsThatSeat() {
        val st = a.manual(a.start(0), Seat.DRIVER)
        val r = decide(on.copy(passenger = Passenger.SAME), st = st)
        assertEquals(listOf(Seat.PASSENGER to 3), levels(r.commands))
        // both taken over: nothing to do, no note
        val both = a.manual(st, Seat.PASSENGER)
        val r2 = decide(on.copy(passenger = Passenger.SAME), st = both)
        assertEquals(Phase.DONE, r2.state.phase)
        assertNull(note(r2.commands))
        assertTrue(levels(r2.commands).isEmpty())
    }

    @Test fun carStatusChangingAwayIsTheOwners() {
        var st = decide().state                                    // driver read 4 when it started
        val t0 = st.activeAt!!
        // our own send: the status changes within the grace period: that's ours
        st = a.tick(st, t0 + 5_000, obs(driver = 1), on, false).state
        assertFalse(st.seat(Seat.DRIVER).overridden)
        st = a.tick(st, t0 + AutoSeatHeat.GRACE_MS + 5_000, obs(driver = 1), on, false).state
        assertFalse(st.seat(Seat.DRIVER).overridden)
        // later it changes without us: the owner's (the car's own screen, a button)
        val r = a.tick(st, t0 + 3 * MIN, obs(driver = 2), on, false)
        assertTrue(r.state.seat(Seat.DRIVER).overridden)
        assertEquals(Phase.DONE, r.state.phase)                    // nothing left to look after
        assertTrue(levels(r.commands).isEmpty())
    }

    @Test fun ownStepDownSendsAreNotMistakenForTheOwner() {
        var st = decide().state
        val t0 = st.activeAt!!
        st = a.tick(st, t0 + 5_000, obs(driver = 1), on, false).state      // our send shows within the grace period
        st = a.tick(st, t0 + 2 * MIN, obs(driver = 1), on, false).state   // settled at 1 (raw)
        val r = a.tick(st, t0 + 10 * MIN, obs(driver = 1), on, false)      // step to 2
        assertEquals(listOf(Seat.DRIVER to 2), levels(r.commands))
        st = a.tick(r.state, t0 + 10 * MIN + 10_000, obs(driver = 2), on, false).state   // within grace after our send
        assertFalse(st.seat(Seat.DRIVER).overridden)
        st = a.tick(st, t0 + 12 * MIN, obs(driver = 2), on, false).state
        assertFalse(st.seat(Seat.DRIVER).overridden)
    }

    @Test fun ownerTurningTheSeatOffWithinTheGraceWindowIsTheOwners() {
        // our turn-on shows (first change: ours), then the driver switches it off on the car's own screen 10 s later
        var st = decide().state
        val t0 = st.activeAt!!
        st = a.tick(st, t0 + 5_000, obs(driver = 1), on, false).state
        assertFalse(st.seat(Seat.DRIVER).overridden)
        val r = a.tick(st, t0 + 15_000, obs(driver = 4), on, false)
        assertTrue(r.state.seat(Seat.DRIVER).overridden)
        assertEquals(Phase.DONE, r.state.phase)
        // and never a step-down send for it, whatever it reads later
        var x = r.state
        var sends = 0
        var t = t0 + 15_000
        while (t < t0 + 35 * MIN) { t += AutoSeatHeat.POLL_MS; val y = a.tick(x, t, obs(driver = 4), on, false); sends += levels(y.commands).size; x = y.state }
        assertEquals(0, sends)
        // a second change to another level within the window is the owner's too
        var st2 = decide().state
        st2 = a.tick(st2, t0 + 5_000, obs(driver = 1), on, false).state
        assertTrue(a.tick(st2, t0 + 10_000, obs(driver = 3), on, false).state.seat(Seat.DRIVER).overridden)
    }

    @Test fun seatReadingOffWhileOnIsTheOwners() {
        // no reading before our send; the first one already says off: the owner's, nothing re-heats it
        var st = decide(o = obs(driver = null)).state
        val t0 = st.activeAt!!
        st = a.tick(st, t0 + 5_000, obs(driver = 4), on, false).state
        assertTrue(st.seat(Seat.DRIVER).overridden)
    }

    /** The car misses a press just after its start: the same level goes out again, at most twice, and then the seat isn't shown as on. */
    @Test fun aPressTheCarMissedGoesOutAgain() {
        for (s in listOf(on, on.copy(stepDown = StepDown.OFF))) {
            // it never comes on
            var st = decide(s).state
            val t0 = st.activeAt!!
            val sent = ArrayList<Pair<Seat, Int>>(); val missed = ArrayList<Seat>(); val at = ArrayList<Long>()
            var t = t0
            while (t < t0 + 35 * MIN) {
                t += AutoSeatHeat.POLL_MS
                val y = a.tick(st, t, obs(driver = 4), s, false); st = y.state
                levels(y.commands).let { if (it.isNotEmpty()) at += t - t0; sent += it }
                missed += y.commands.filterIsInstance<Command.Missed>().map { it.seat }
            }
            assertEquals(listOf(Seat.DRIVER to 3, Seat.DRIVER to 3), sent); assertEquals(listOf(15_000L, 30_000L), at)
            assertEquals(listOf(Seat.DRIVER), missed); assertEquals(Phase.DONE, st.phase)
            // it takes the second one: ours, and nothing goes out again
            var ok = decide(s).state
            ok = a.tick(ok, t0 + 15_000, obs(driver = 4), s, false).also { assertEquals(1, levels(it.commands).size) }.state
            val r = a.tick(ok, t0 + 20_000, obs(driver = 1), s, false)
            assertTrue(r.commands.none { it is Command.Level || it is Command.Missed }); assertFalse(r.state.seat(Seat.DRIVER).overridden)
        }
        // not while the climate is off, and the owner's own press ends it
        val st = decide().state; val t0 = st.activeAt!!
        assertTrue(levels(a.tick(st, t0 + 20_000, obs(driver = 4).copy(climateOff = true), on, false).commands).isEmpty())
        assertTrue(levels(a.tick(a.manual(st, Seat.DRIVER), t0 + 20_000, obs(driver = 4), on, false).commands).isEmpty())
    }

    @Test fun afterARestartStepDownWaitsForASettledBaseline() {
        var st = decide().state
        val t0 = st.activeAt!!
        st = a.tick(st, t0 + 5_000, obs(driver = 1), on, false).state
        st = a.tick(st, t0 + 2 * MIN, obs(driver = 1), on, false).state
        val back = a.decode(a.encode(st))!!
        assertNull(back.seat(Seat.DRIVER).status); assertFalse(back.seat(Seat.DRIVER).confirmed)
        // the driver switched the seat off while Driftwood restarted: it reads off, nothing is sent
        var x = back
        var sends = 0
        var t = t0 + 9 * MIN
        while (t < t0 + 35 * MIN) { t += AutoSeatHeat.POLL_MS; val y = a.tick(x, t, obs(driver = 4), on, false); sends += levels(y.commands).size; x = y.state }
        assertEquals(0, sends)
        assertTrue(x.seat(Seat.DRIVER).overridden)
        // still on as we left it: the first reading after the restart isn't enough, the second (same) one is
        val r1 = a.tick(back, t0 + 10 * MIN, obs(driver = 1), on, false)
        assertTrue(levels(r1.commands).isEmpty())
        val r2 = a.tick(r1.state, t0 + 10 * MIN + 5_000, obs(driver = 1), on, false)
        assertEquals(listOf(Seat.DRIVER to 2), levels(r2.commands))
        // the driver changed the level while Driftwood restarted, and again after: the second change is the owner's
        val r3 = a.tick(back, t0 + 10 * MIN, obs(driver = 2), on, false)
        val r4 = a.tick(r3.state, t0 + 10 * MIN + 5_000, obs(driver = 3), on, false)
        assertTrue(levels(r3.commands + r4.commands).isEmpty())
        assertTrue(r4.state.seat(Seat.DRIVER).overridden)
    }

    @Test fun unreadableStatusNeverStepsDownBlind() {
        var st = decide(o = obs(driver = null)).state
        val t0 = st.activeAt!!
        var sends = 0
        var t = t0
        while (t < t0 + 45 * MIN && st.phase != Phase.DONE) {
            t += AutoSeatHeat.POLL_MS; val y = a.tick(st, t, obs(driver = null), on, false); sends += levels(y.commands).size; st = y.state
        }
        assertEquals(0, sends)
        assertEquals(Phase.DONE, st.phase)              // given up after WAIT_MS of not being able to check: no endless polling
    }

    @Test fun profileOnWaitsForTheFobWhileSettingsAreOff() {
        // Settings off; a profile says On, but the fob isn't read on the first looks: the run must not end
        val off = Settings(on = false)
        var st = a.start(0)
        for (t in listOf(3_000L, 8_000L, 13_000L)) {
            val r = a.tick(st, t, obs().copy(profileKnown = false), off, false)
            assertEquals(Phase.WAITING, r.state.phase); assertTrue(r.commands.isEmpty()); st = r.state
        }
        // the fob is read and matches: the profile's On applies, the seats warm
        val r = a.tick(st, 18_000, obs(), a.effective(off, true, null), false)
        assertEquals(listOf(Seat.DRIVER to 3), levels(r.commands))
        // the reverse: Settings on, profile Off, fob not read yet: nothing is warmed before it's known
        var s2 = a.start(0)
        for (t in listOf(3_000L, 8_000L, 13_000L)) {
            val y = a.tick(s2, t, obs().copy(profileKnown = false), on, false)
            assertTrue(levels(y.commands).isEmpty()); assertEquals(Phase.WAITING, y.state.phase); s2 = y.state
        }
        assertEquals(Phase.DONE, a.tick(s2, 18_000, obs(), a.effective(on, false, null), false).state.phase)
        // the fob never read: after PROFILE_WAIT_MS Settings decide alone
        var s3 = a.start(0)
        var cmds = emptyList<Command>()
        var t = 0L
        while (s3.phase == Phase.WAITING && t < AutoSeatHeat.WAIT_MS) {
            t += AutoSeatHeat.POLL_MS; val y = a.tick(s3, t, obs().copy(profileKnown = false), on, false); cmds = y.commands; s3 = y.state
        }
        assertTrue(t >= AutoSeatHeat.PROFILE_WAIT_MS)
        assertEquals(listOf(Seat.DRIVER to 3), levels(cmds))
    }

    @Test fun missingStatusReadingsNeverCountAsAChange() {
        var st = decide(o = obs(driver = null)).state
        val t0 = st.activeAt!!
        st = a.tick(st, t0 + 2 * MIN, obs(driver = null), on, false).state
        st = a.tick(st, t0 + 3 * MIN, obs(driver = 1), on, false).state    // first reading after none: taken as settled
        assertFalse(st.seat(Seat.DRIVER).overridden)
        st = a.tick(st, t0 + 4 * MIN, obs(driver = null), on, false).state
        assertFalse(st.seat(Seat.DRIVER).overridden)
    }

    // ---- passenger rules ----

    @Test fun passengerRules() {
        assertEquals(listOf(Seat.DRIVER to 3), levels(decide(on.copy(passenger = Passenger.OFF), obs(occupied = true)).commands))
        assertEquals(listOf(Seat.DRIVER to 2, Seat.PASSENGER to 2),
            levels(decide(on.copy(driverLevel = 2, passenger = Passenger.SAME), obs(occupied = false)).commands))
        assertEquals(listOf(Seat.DRIVER to 3, Seat.PASSENGER to 3), levels(decide(on, obs(occupied = true)).commands))
        assertEquals(listOf(Seat.DRIVER to 3), levels(decide(on, obs(occupied = false)).commands))
        assertEquals(listOf(Seat.DRIVER to 3), levels(decide(on, obs(occupied = null)).commands))    // unknown: nobody
    }

    @Test fun occupancyEncodingIsConservative() {
        assertEquals(true, a.occupiedOf(1))
        assertEquals(false, a.occupiedOf(0))
        assertNull(a.occupiedOf(2)); assertNull(a.occupiedOf(null)); assertNull(a.occupiedOf(-1))
    }

    // ---- the wheel ----

    @Test fun wheelOnlyWhenReadOff() {
        val s = on.copy(wheel = true)
        val r = decide(s, obs(wheel = 0))
        assertEquals(listOf(Command.WheelPress(true)), r.commands.filterIsInstance<Command.WheelPress>())
        assertTrue(decide(s, obs(wheel = 1)).commands.none { it is Command.WheelPress })      // already on: a press would turn it off
        assertTrue(decide(s, obs(wheel = null)).commands.none { it is Command.WheelPress })   // unknown: never pressed blind
        assertTrue(decide(s, obs(wheel = 7)).commands.none { it is Command.WheelPress })
        assertTrue(decide(on, obs(wheel = 0)).commands.none { it is Command.WheelPress })     // not chosen
        val taken = a.manual(a.start(0), Seat.WHEEL)
        assertTrue(decide(s, obs(wheel = 0), st = taken).commands.none { it is Command.WheelPress })
    }

    @Test fun wheelOnlyNoteWhenNoSeat() {
        val st = a.manual(a.start(0), Seat.DRIVER)
        val r = decide(on.copy(wheel = true, passenger = Passenger.OFF), obs(wheel = 0), st = st)
        assertEquals("Steering wheel warming (3°C outside)", note(r.commands))
    }

    @Test fun wheelPressedOffAtTheEndOnlyWhenReadOn() {
        val s = on.copy(wheel = true, passenger = Passenger.OFF)
        var st = decide(s, obs(wheel = 0)).state
        val t0 = st.activeAt!!
        st = a.tick(st, t0 + 5_000, obs(wheel = 1, driver = 1), s, false).state
        st = a.tick(st, t0 + 10 * MIN, obs(wheel = 1, driver = 1), s, false).state                 // driver to 2
        st = a.tick(st, t0 + 10 * MIN + 5_000, obs(wheel = 1, driver = 2), s, false).state
        st = a.tick(st, t0 + 20 * MIN, obs(wheel = 1, driver = 2), s, false).state                 // driver to 1
        st = a.tick(st, t0 + 20 * MIN + 5_000, obs(wheel = 1, driver = 3), s, false).state
        assertFalse(st.seat(Seat.DRIVER).overridden); assertFalse(st.seat(Seat.WHEEL).overridden)
        val r = a.tick(st, t0 + 30 * MIN, obs(wheel = 1, driver = 3), s, false)
        assertEquals(listOf(Command.WheelPress(false)), r.commands.filterIsInstance<Command.WheelPress>())
        assertEquals(Phase.DONE, r.state.phase)
        // not read as on at the end: left alone
        var s2 = decide(s, obs(wheel = 0)).state
        s2 = a.tick(s2, t0 + 5_000, obs(wheel = null, driver = 1), s, false).state
        val r2 = a.tick(s2, t0 + 30 * MIN, obs(wheel = null, driver = 1), s, false)
        assertTrue(r2.commands.none { it is Command.WheelPress })
    }

    // ---- units ----

    @Test fun units() {
        assertEquals(10, a.shown(10.0, false)); assertEquals(50, a.shown(10.0, true))
        assertEquals(37, a.shown(3.0, true))
        assertEquals(10.0, a.fromShown(50, true), 1e-9)
        assertEquals(5.0, a.fromShown(41, true), 1e-9)
        assertEquals("10°C", a.shownText(10.0, false)); assertEquals("50°F", a.shownText(10.0, true))
        // one step is one whole degree of the car's unit
        assertEquals(11.0, a.stepBelow(10.0, 1, false), 1e-9)
        assertEquals(51, a.shown(a.stepBelow(10.0, 1, true), true))
        assertEquals(49, a.shown(a.stepBelow(10.0, -1, true), true))
        // never past the ends, in either unit
        assertEquals(AutoSeatHeat.BELOW_MAX_C, a.stepBelow(AutoSeatHeat.BELOW_MAX_C, 1, false), 1e-9)
        assertEquals(68, a.shown(a.stepBelow(AutoSeatHeat.BELOW_MAX_C, 1, true), true))
        assertEquals(14, a.shown(a.stepBelow(AutoSeatHeat.BELOW_MIN_C, -1, true), true))
        // the note and the decision in Fahrenheit
        val r = decide(f = true)
        assertEquals("Seats warming (37°F outside)", note(r.commands))
        // 41 °F chosen: 5 °C; 5.0 is not below, 4.9 is
        val s = on.copy(belowC = a.fromShown(41, true))
        assertEquals(Phase.DONE, decide(s, obs(c = 5.0), f = true).state.phase)
        assertEquals(Phase.ACTIVE, decide(s, obs(c = 4.9), f = true).state.phase)
    }

    // ---- status and wiring ----

    @Test fun statusText() {
        assertNull(a.statusText(null))
        assertTrue(a.statusText(a.start(0))!!.contains("waiting"))
        assertEquals("This drive: driver seat level 3", a.statusText(decide().state))
        assertTrue(a.statusText(a.manual(decide().state, Seat.DRIVER))!!.contains("left to you"))
    }

    @Test fun seatsMapToTheConfirmedClimateControls() {
        assertEquals(ClimateControl.Control.DRIVER_SEAT_HEAT, Seat.DRIVER.control)
        assertEquals(ClimateControl.Control.PASSENGER_SEAT_HEAT, Seat.PASSENGER.control)
        assertEquals(ClimateControl.Control.WHEEL_HEAT, Seat.WHEEL.control)
        assertEquals(Seat.DRIVER, a.seatOf(ClimateControl.Control.DRIVER_SEAT_HEAT))
        assertNull(a.seatOf(ClimateControl.Control.FAN))
        // every level the automation can send is one writeClimate allows (0..3), and Demo is refused there
        for (l in 0..3) assertNull(ClimateControl.check(ClimateControl.Control.DRIVER_SEAT_HEAT, l, demo = false))
        assertTrue(ClimateControl.check(ClimateControl.Control.DRIVER_SEAT_HEAT, 3, demo = true) != null)
    }

    @Test fun readsAreKnownReadableProps() {
        val names = listOf(AutoSeatHeatRunner.OUTSIDE, AutoSeatHeatRunner.OUTSIDE_VALID, AutoSeatHeatRunner.PASSENGER_MAT, CarProfiles.FOB) +
            AutoSeatHeatRunner.STATUS.values
        val props = names.map { VhalProps.byName[it] }
        assertTrue(props.all { it != null })
        assertEquals(559939863, VhalProps.byName.getValue("FISKER_BUS1_ECC_OUTDT").id)
        assertTrue(VhalBridge.batchCommands(props.map { it!! }) != null)       // one read-only batch
    }

    @Test fun runnerWritesOnlyThroughWriteClimate() {
        val src = File("src/main/java/org/oceanlive/nova/icc/AutoSeatHeatRunner.kt").readText()
        assertTrue(src.contains("VhalBridge.writeClimate("))
        for (bad in listOf("writeProp(", "writeTemp(", "SETI", "SETF", "sendRaw", "AdbBridge")) assertFalse(bad, src.contains(bad))
    }

    @Test fun profileJsonKeepsTheOverride() {
        val p = CarProfileModel.Profile("abc", "Anna", fobSlot = 1, autoSeatsOn = true, autoSeatsLevel = 2)
        val back = CarProfileModel.fromJson(CarProfileModel.toJson(p))!!
        assertEquals(true, back.autoSeatsOn); assertEquals(2, back.autoSeatsLevel)
        val none = CarProfileModel.fromJson(CarProfileModel.toJson(p.copy(autoSeatsOn = null, autoSeatsLevel = null)))!!
        assertNull(none.autoSeatsOn); assertNull(none.autoSeatsLevel)
        assertEquals(false, CarProfileModel.fromJson(CarProfileModel.toJson(p.copy(autoSeatsOn = false)))!!.autoSeatsOn)
        assertNull(CarProfileModel.sanitize(p.copy(autoSeatsLevel = 5)).autoSeatsLevel)
    }
}
