package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ClimateProgram.Kind.CLEAR
import org.oceanlive.nova.icc.ClimateProgram.Kind.WARM
import org.oceanlive.nova.icc.ClimateProgram.Part
import org.oceanlive.nova.icc.ClimateProgram.Part.*
import org.oceanlive.nova.icc.ClimateProgram.State
import org.oceanlive.nova.icc.ClimateProgram.Step
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** "Warm me up" and "Clear the windows": what goes out, what goes back, and what stays as the driver set it. */
class ClimateProgramTest {
    /**
     * A car whose windshield defrost takes the fan, the air, the A/C and AUTO along and, when it [givesBack], returns them. Its
     * readings follow [lag] ms behind.
     */
    private class Car(start: Map<Part, Double>, val givesBack: Boolean = false, val lag: Long = 0) : ClimateProgramRun.Io {
        var at = HashMap(start)
        private var before: Map<Part, Double> = emptyMap()
        private val history = mutableListOf(-1_000_000L to HashMap(start).toMap())
        var time = 1_000L
        val sent = mutableListOf<Step>()
        var batteryLow = false
        /** Nothing gets through any more from this many steps on. */
        var breaksAfter = Int.MAX_VALUE
        var silent = false
        var stuckDefrost = false

        fun set(vararg p: Pair<Part, Double>) { at.putAll(p); history += time to at.toMap() }
        override fun read(): Map<Part, Double> = if (silent) emptyMap() else history.last { it.first <= time - lag }.second
        override fun seat() = !batteryLow
        var autoWarms = false
        override fun seatTaken() = autoWarms
        override fun now() = time
        override fun sleep(ms: Long) { time += ms }
        override fun send(s: Step): String? {
            if (sent.size >= breaksAfter) return "bridge not available"
            time += 50
            sent += s
            // a key flips whatever it was
            val v = if (s.part.toggle) 1.0 - at.getValue(s.part) else s.value
            if (s.part == FRONT && stuckDefrost) return null
            if (s.part == FRONT && v == 1.0) { before = at.filterKeys { it in setOf(FAN, AIR, AC, AUTO, RECIRC) }; at.putAll(mapOf(FAN to 7.0, AIR to 5.0, AC to 1.0, AUTO to 0.0, RECIRC to 0.0)) }
            if (s.part == FRONT && v == 0.0 && givesBack) at.putAll(before)
            if (s.part == FAN || s.part == AIR) at[AUTO] = 0.0
            at[s.part] = v
            history += time to at.toMap()
            return null
        }
        fun minutes(n: Int) { time += n * 60_000L }
    }

    private val winter = mapOf(AC to 0.0, AUTO to 1.0, RECIRC to 1.0, FRONT to 0.0, REAR to 0.0, WHEEL to 0.0, FAN to 2.0, AIR to 3.0, DRIVER to 21.0, PASSENGER to 20.5, SEAT to 0.0, POWER to 1.0)

    @Test fun warmSetsTheClimateAndPutsItBack() {
        val car = Car(winter); val run = ClimateProgramRun(car)
        assertEquals("Warming you up for 10 minutes", run.press(WARM)); assertTrue(run.worked)
        assertEquals(listOf(Step(AUTO, 0.0), Step(WHEEL, 1.0), Step(FAN, 5.0), Step(AIR, 2.0), Step(DRIVER, 28.0), Step(PASSENGER, 28.0), Step(SEAT, 3.0)), car.sent)
        car.minutes(10); car.sent.clear()
        assertTrue(run.state.over(car.time))
        assertEquals("Your climate is back", run.end(asked = false))
        assertEquals("AUTO last", listOf(Step(WHEEL, 0.0), Step(FAN, 2.0), Step(AIR, 3.0), Step(DRIVER, 21.0), Step(PASSENGER, 20.5), Step(SEAT, 0.0), Step(AUTO, 1.0)), car.sent)
        assertEquals(winter, car.at.toMap()); assertNull(run.state.kind)
    }

    /** The car changes more with its windshield defrost: read again before anything else is pressed, there and back. */
    @Test fun clearStartsWithTheWindshieldAndLooksAgain() {
        for (givesBack in listOf(false, true)) for (lag in listOf(0L, 1_500L)) {
            val car = Car(winter, givesBack, lag); val run = ClimateProgramRun(car)
            assertEquals("Clearing the windows for 10 minutes", run.press(CLEAR))
            // the A/C and the fresh air came with the defrost: pressing their keys too would have switched them back
            assertEquals(listOf(Step(FRONT, 1.0), Step(REAR, 1.0)), car.sent)
            assertEquals(1.0, car.at[AC]); assertEquals(0.0, car.at[RECIRC])
            car.minutes(1); run.observe(car.read()); car.minutes(9)
            run.end(asked = false)
            assertEquals("gives back $givesBack, lag $lag", winter, car.at.toMap())
        }
    }

    @Test fun everyStartStateComesBack() {
        for (n in 0 until 64) for (kind in ClimateProgram.Kind.entries) for (givesBack in listOf(false, true)) {
            fun bit(i: Int) = if (n shr i and 1 == 1) 1.0 else 0.0
            val start = winter + mapOf(AC to bit(0), AUTO to bit(1), RECIRC to bit(2), FRONT to bit(3), REAR to bit(4), WHEEL to bit(5))
            val car = Car(start, givesBack); val run = ClimateProgramRun(car)
            run.press(kind)
            if (run.state.kind == null) { assertTrue("$start", car.sent.isEmpty()); continue }
            car.minutes(1); run.observe(car.read()); car.minutes(9); run.end(asked = false)
            assertEquals("$kind from $start", start, car.at.toMap())
        }
    }

    @Test fun aSecondTapEndsIt() {
        // at once too, while the car still reads as before
        for (wait in listOf(200L, 30_000L)) for (kind in ClimateProgram.Kind.entries) {
            val car = Car(winter, lag = 1_500); val run = ClimateProgramRun(car)
            run.press(kind); car.time += wait
            assertEquals("Your climate is back", run.press(kind)); assertNull(run.state.kind)
            assertEquals("$kind after $wait ms", winter, car.at.toMap())
        }
    }

    @Test fun whatTheDriverChangedStays() {
        val car = Car(winter); val run = ClimateProgramRun(car)
        run.press(WARM); car.minutes(4)
        car.set(DRIVER to 23.0, SEAT to 1.0)
        car.minutes(6); run.end(asked = false)
        assertEquals(winter + mapOf(DRIVER to 23.0, SEAT to 1.0), car.at.toMap())
        // AUTO, switched on by the driver: the fan and the air are its own then, even when they stand where the program had them
        val c2 = Car(winter + (AUTO to 0.0)); val r2 = ClimateProgramRun(c2)
        r2.press(WARM); c2.minutes(3); c2.set(AUTO to 1.0); c2.minutes(7); c2.sent.clear(); r2.end(asked = false)
        assertFalse("${c2.sent}", c2.sent.any { it.part == FAN || it.part == AIR || it.part == AUTO })
        // the fan turned down while the windows clear
        val c3 = Car(winter); val r3 = ClimateProgramRun(c3)
        r3.press(CLEAR); c3.minutes(1); r3.observe(c3.read()); c3.set(FAN to 3.0); c3.minutes(9); r3.end(asked = false)
        assertFalse(c3.sent.any { it.part == FAN }); assertEquals(3.0, c3.at[FAN]); assertEquals(0.0, c3.at[FRONT])
    }

    /** All of it changed by the driver: it lets go, and nothing goes out at the end. */
    @Test fun letsGoWhenNothingOfItIsLeft() {
        val s = State(CLEAR, saved = winter, set = mapOf(FRONT to 1.0, REAR to 1.0, AC to 1.0, RECIRC to 0.0), since = 0, sentAt = 0)
        val cleared = winter + mapOf(FRONT to 1.0, REAR to 1.0, AC to 1.0, RECIRC to 0.0)
        assertEquals(CLEAR, ClimateProgram.observe(s, cleared, 60_000).kind)
        assertEquals("one of them", CLEAR, ClimateProgram.observe(s, cleared + (FRONT to 0.0), 60_000).kind)
        assertNull(ClimateProgram.observe(s, winter, 60_000).kind)
        assertEquals("the car may still lag", CLEAR, ClimateProgram.observe(s, winter, ClimateProgram.LAG_MS).kind)
        assertEquals("not read is not changed", CLEAR, ClimateProgram.observe(s, winter - REAR, 60_000).kind)
        // the first reading that counts is kept, one screen adds what another one doesn't read
        val one = ClimateProgram.observe(s, cleared - AIR, 60_000)
        assertEquals(cleared + (AIR to 5.0), ClimateProgram.observe(one, cleared + mapOf(FAN to 6.0, AIR to 5.0), 70_000).settled)
    }

    @Test fun refusedOrLeftAloneWhenNotRead() {
        for (p in listOf(FAN, DRIVER, PASSENGER)) for (k in ClimateProgram.Kind.entries) {
            val car = Car(winter - p); val run = ClimateProgramRun(car)
            assertEquals(ClimateProgram.NOT_READ, run.press(k)); assertFalse(run.worked); assertTrue(car.sent.isEmpty()); assertNull(run.state.kind)
        }
        assertEquals(ClimateProgram.NOT_READ, ClimateProgram.refuse(CLEAR, winter - FRONT))
        for (p in listOf(AUTO, WHEEL, SEAT, AIR)) assertFalse("$p", p in ClimateProgram.target(WARM, winter - p))
        for (p in listOf(REAR, AC, RECIRC)) assertFalse("$p", p in ClimateProgram.target(CLEAR, winter - p))
        assertFalse(SEAT in ClimateProgram.target(WARM, winter, seat = false))
        // not read counts as maybe on: the glass keeps its air
        assertTrue(ClimateProgram.target(WARM, winter - FRONT).keys.none { it == AUTO || it == FAN || it == AIR })
        // everything is on already
        val on = winter + mapOf(FRONT to 1.0, REAR to 1.0, AC to 1.0, RECIRC to 0.0)
        assertEquals("Both defrosts are on already", ClimateProgram.refuse(CLEAR, on))
        // warmer than the program already, and a defrost that keeps its air
        val hot = ClimateProgram.target(WARM, winter + mapOf(DRIVER to 32.5, FAN to 7.0, FRONT to 1.0))
        assertFalse(hot.keys.any { it == DRIVER || it == FAN || it == AIR || it == AUTO }); assertEquals(28.0, hot[PASSENGER])
    }

    @Test fun onlyValuesDriftwoodSends() {
        val from = winter + mapOf(DRIVER to 32.5, PASSENGER to 17.5, FAN to 0.0, AIR to 0.0)
        val steps = ClimateProgram.rest(winter + mapOf(AUTO to 0.0, FAN to 5.0, AIR to 2.0, DRIVER to 28.0, PASSENGER to 28.0), from)
        assertTrue(Step(DRIVER, 32.0) in steps); assertTrue(Step(PASSENGER, 18.0) in steps); assertTrue(Step(FAN, 1.0) in steps); assertFalse(steps.any { it.part == AIR })
        for (s in steps) if (s.part.temp != null) assertNull(ClimateControl.checkTemp(s.part.temp!!, s.value, false)) else if (!s.part.toggle) assertNull(ClimateControl.check(s.part.control!!, s.value.toInt(), false))
        // the fan was off: said so
        val car = Car(winter + mapOf(FAN to 0.0, POWER to 0.0)); val run = ClimateProgramRun(car)
        run.press(WARM); car.set(POWER to 1.0); car.minutes(10)
        assertEquals("Your climate is back. The fan was off, it is at 1 now", run.end(asked = false))
    }

    /** Each press would switch the climate on again, in a car that was left: it waits for the next time it is on. */
    @Test fun nothingWhileTheClimateIsOff() {
        val car = Car(winter); val run = ClimateProgramRun(car)
        run.press(WARM); car.set(POWER to 0.0, FAN to 0.0); car.minutes(10); car.sent.clear()
        run.end(asked = false)
        assertTrue(car.sent.isEmpty()); assertTrue(run.state.due); assertEquals("Your climate comes back when it is on again", ClimateProgram.line(WARM, run.state, car.time))
        car.set(POWER to 1.0, FAN to 5.0); run.end(asked = false)
        assertEquals(winter, car.at.toMap()); assertNull(run.state.kind)
        // something else that is started switches the climate on anyway: the first one goes back, and makes room
        val c3 = Car(winter); val r3 = ClimateProgramRun(c3)
        r3.press(WARM); c3.set(POWER to 0.0, FAN to 0.0); c3.minutes(10); r3.end(asked = false); assertTrue(r3.state.due)
        r3.press(CLEAR); assertEquals(CLEAR, r3.state.kind); assertEquals(21.0, c3.at[DRIVER]); assertEquals(0.0, c3.at[WHEEL])
        // the power isn't read on every car: a fan that stands
        assertTrue(ClimateProgram.off(mapOf(FAN to 0.0))); assertFalse(ClimateProgram.off(mapOf(FAN to 3.0))); assertFalse(ClimateProgram.off(mapOf(POWER to 0.0, FAN to 3.0)))
        // and a car that doesn't answer
        val c2 = Car(winter); val r2 = ClimateProgramRun(c2)
        r2.press(WARM); c2.minutes(10); c2.silent = true; r2.end(asked = false)
        assertTrue(r2.state.due); c2.silent = false; r2.end(asked = false); assertEquals(winter, c2.at.toMap())
    }

    @Test fun aFailureHalfWay() {
        for (kind in ClimateProgram.Kind.entries) for (n in 0..6) {
            val car = Car(winter, lag = 1_500); val run = ClimateProgramRun(car)
            car.breaksAfter = n
            run.press(kind)
            if (run.state.kind == kind && run.worked) continue                     // all of it went through
            assertFalse(run.worked)
            // the car answers again: the next tap, or the end of the time, finishes it
            car.breaksAfter = Int.MAX_VALUE; car.minutes(1)
            if (run.state.kind != null) run.end(asked = true)
            assertEquals("$kind, $n went out", winter, car.at.toMap()); assertNull(run.state.kind)
        }
        // on the way back
        val car = Car(winter); val run = ClimateProgramRun(car)
        run.press(WARM); car.minutes(10); car.breaksAfter = car.sent.size + 3
        assertTrue(run.end(asked = false).endsWith("Tap again to put your climate back")); assertTrue(run.state.hold)
        assertEquals("Tap to put your climate back", ClimateProgram.line(WARM, run.state, car.time))
        car.breaksAfter = Int.MAX_VALUE; car.minutes(1); run.press(WARM)
        assertEquals(winter, car.at.toMap())
    }

    /** The defrost was pressed but never showed: nothing else is, as nobody knows what the car did with it. */
    @Test fun aDefrostThatDoesntShow() {
        val car = Car(winter).apply { stuckDefrost = true }; val run = ClimateProgramRun(car)
        assertTrue(run.press(CLEAR).startsWith("The car didn't show")); assertEquals(listOf(Step(FRONT, 1.0)), car.sent); assertNull(run.state.kind)
    }

    @Test fun oneAtATime() {
        val car = Car(winter); val run = ClimateProgramRun(car)
        run.press(WARM); car.minutes(2); run.press(CLEAR)
        assertEquals(CLEAR, run.state.kind); assertEquals("the climate from before the first", winter - POWER, run.state.saved.filterKeys { it in winter })
        assertEquals(21.0, car.at[DRIVER]); assertEquals(0.0, car.at[WHEEL])
        car.minutes(10); run.end(asked = false); assertEquals(winter, car.at.toMap())
    }

    @Test fun timeAndWords() {
        val s = State(WARM, since = 1_000)
        assertEquals(10, ClimateProgram.minutesLeft(s, 1_000)); assertEquals(10, ClimateProgram.minutesLeft(s, 61_000 - 1)); assertEquals(9, ClimateProgram.minutesLeft(s, 61_000)); assertEquals(1, ClimateProgram.minutesLeft(s, 600_999))
        assertEquals("7 min left, then your climate comes back", ClimateProgram.line(WARM, s, 1_000 + 3 * 60_000L))
        assertEquals("Both defrosts for 10 minutes", ClimateProgram.line(CLEAR, s, 1_000))
        assertTrue("seat" in ClimateProgram.line(WARM, State(), 0))
        assertFalse(s.over(600_999)); assertTrue(s.over(601_000)); assertFalse(State().over(Long.MAX_VALUE / 2))
        assertTrue(ClimatePrograms.shows(WARM, State(), WARM to true, 2_000)); assertFalse(ClimatePrograms.shows(WARM, s, WARM to false, 2_000)); assertTrue(ClimatePrograms.shows(WARM, s, CLEAR to true, 2_000))
        // its time is up: the key isn't lit while it only waits for the climate, unless a tap has something to finish
        assertFalse(ClimatePrograms.shows(WARM, s, null, 601_000)); assertFalse(s.copy(due = true).runs(2_000)); assertTrue(s.copy(hold = true).runs(601_000))
    }

    /** The car was left while it ran: the next wish for clear windows starts it, and the climate from before the first one stays the one to come back to. */
    @Test fun oneThatOnlyWaitsStartsAnew() {
        for (want in listOf(null, true)) {
            val car = Car(winter); val run = ClimateProgramRun(car)
            run.press(CLEAR); car.set(POWER to 0.0, FAN to 0.0, AC to 0.0, FRONT to 0.0, REAR to 0.0); car.minutes(11); run.end(asked = false)
            assertTrue(run.state.due); assertFalse(run.state.runs(car.time)); car.sent.clear()
            assertEquals("Clearing the windows for 10 minutes", run.press(CLEAR, want)); assertTrue(run.worked)
            assertEquals(1.0, car.at[FRONT]); assertEquals(1.0, car.at[REAR]); assertTrue(run.state.runs(car.time)); assertEquals(10, ClimateProgram.minutesLeft(run.state, car.time))
            car.set(POWER to 1.0); car.minutes(1); run.observe(car.read()); car.minutes(9); assertTrue(run.state.over(car.time)); run.end(asked = false)
            assertEquals("the climate from before the first one", winter, car.at.toMap()); assertNull(run.state.kind)
        }
    }

    @Test fun aWordStartsItAlsoWhileItRunsWithTheClimateOff() {
        // four minutes in, the car was left and somebody is back: a tap on the lit key ends it, "clear the windows" clears them
        val car = Car(winter); val run = ClimateProgramRun(car)
        run.press(CLEAR); car.set(POWER to 0.0, FAN to 0.0, AC to 0.0, FRONT to 0.0, REAR to 0.0); car.minutes(4); car.sent.clear()
        run.press(CLEAR, want = true); assertEquals(1.0, car.at[FRONT]); assertEquals(10, ClimateProgram.minutesLeft(run.state, car.time))
        // all of it stands still: ten minutes more, and nothing is sent
        val c2 = Car(winter); val r2 = ClimateProgramRun(c2)
        r2.press(WARM); c2.minutes(10); c2.sent.clear(); assertTrue(r2.press(WARM).startsWith("Warming")); assertTrue(c2.sent.isEmpty()); assertFalse(r2.state.over(c2.time))
        c2.minutes(10); r2.end(asked = false); assertEquals(winter, c2.at.toMap())
        // what the driver set in between is what comes back
        val c3 = Car(winter); val r3 = ClimateProgramRun(c3)
        r3.press(WARM); c3.minutes(5); c3.set(DRIVER to 23.0); c3.minutes(6); r3.press(WARM); c3.minutes(10); r3.end(asked = false); assertEquals(winter + (DRIVER to 23.0), c3.at.toMap())
        // asked to end what doesn't run
        assertEquals("", r3.press(CLEAR, want = false)); assertNull(r3.state.kind)
    }

    /** Nobody can read the seat any more (Driftwood started again): it must not stay hot. */
    @Test fun theSeatGoesBackUnread() {
        val car = Car(winter); val run = ClimateProgramRun(car)
        run.press(WARM); run.state = ClimateProgram.decode(ClimateProgram.encode(run.state, "a"), "a", car.time)
        assertEquals("kept with the program", 3.0, run.state.set[SEAT])
        car.at.remove(SEAT); car.set(); car.minutes(10); car.sent.clear()
        assertEquals("Your climate is back. The seat heat can't be read: check it", run.end(asked = false)); assertTrue(Step(SEAT, 0.0) in car.sent)
        // automatic seat heat has taken it over: left to that one
        val c2 = Car(winter); val r2 = ClimateProgramRun(c2)
        r2.press(WARM); c2.autoWarms = true; c2.at.remove(SEAT); c2.set(); c2.minutes(10); c2.sent.clear()
        assertEquals("Your climate is back", r2.end(asked = false)); assertTrue(c2.sent.none { it.part == SEAT })
    }

    /** The windshield defrost isn't read at the end: it may be on, so the way back waits for an answer. */
    @Test fun waitsForTheDefrostsReading() {
        val car = Car(winter); val run = ClimateProgramRun(car)
        run.press(WARM); val front = car.at.remove(FRONT)!!; car.set(); car.minutes(10); car.sent.clear()
        run.end(asked = false); assertTrue(car.sent.isEmpty()); assertTrue(run.state.due)
        car.set(FRONT to front); run.end(asked = false); assertEquals(winter, car.at.toMap())
    }

    /** Kept over a restart of Driftwood; after one of the car's screen the time is up. */
    @Test fun survivesARestart() {
        val s = State(CLEAR, winter - POWER, mapOf(FRONT to 1.0), since = 5_000, sentAt = 6_000)
        val text = ClimateProgram.encode(s, "a")
        val again = ClimateProgram.decode(text, "a", 100_000)
        assertEquals(s.copy(sentAt = again.sentAt), again); assertFalse(again.over(100_000))
        ClimateProgram.decode(text, "b", 7_000).let { assertTrue(it.due && it.over(7_000)); assertEquals(s.saved, it.saved) }
        assertNull(ClimateProgram.encode(State(), "a"))
        for (bad in listOf(null, "", "{}", "{\"kind\":\"HOT\",\"boot\":\"a\"}")) assertEquals(State(), ClimateProgram.decode(bad, "a", 0))
    }

    @Test fun readFromTheCar() {
        assertTrue(ClimatePrograms.READS.size <= VhalBridge.MAX_BATCH); assertEquals(ClimatePrograms.READS.distinct(), ClimatePrograms.READS); assertTrue(ClimatePrograms.READS.all { it in VhalProps.byName })
        fun raw(vararg p: Pair<Part, String>) = Part.entries.map { e -> p.firstOrNull { it.first == e }?.second } + null
        // the car's code 1 is the warmest seat; what was sent last from here counts first
        assertEquals(mapOf(SEAT to 3.0, FAN to 0.0, DRIVER to 21.5, POWER to 0.0, AC to 1.0), ClimatePrograms.climate(raw(SEAT to "1", FAN to "0", DRIVER to "21.5", POWER to "2", AC to "1"), null))
        assertEquals(1.0, ClimatePrograms.climate(raw(SEAT to "1"), 1)[SEAT])
        assertTrue(ClimatePrograms.climate(raw(SEAT to "0", FAN to "x", AC to "7", AIR to "9"), null).isEmpty())
    }

    // ---- the whole way to a pretend car ----

    private val was = ClimatePrograms.clock
    private val napped = ClimatePrograms.nap
    @After fun over() { ClimatePrograms.setForPreview(State()); ClimatePrograms.clock = was; ClimatePrograms.nap = napped; VhalBridge.resetForTest(); ClimateActions.resetSeatsForTest() }

    @Test fun onlyTheClimatesOwnCommandsGoOut() {
        val values = HashMap<String, String>()
        val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
        fun id(n: String) = VhalProps.byName.getValue("FISKER_BUS1_$n").id
        for ((n, v) in mapOf("ECC_ACSTS" to "0", "ECC_AUTOSTS" to "0", "ECC_CIRCSTS" to "0", "ECC_MAXFRNTDEFRST" to "0", "BCM_REDEFRSTHEATGCMD" to "0", "BCM_HEATEDSTEERWHLST" to "0", "ECC_WINDSPDSTS" to "3",
            "ECC_DRVRTSETSTS" to "21.0", "ECC_PASSTSETSTS" to "28.0", "ECC_DRVRAIROUTLMOD" to "2", "ECC_ICCSYSSWTCMDFB" to "1")) values["FISKER_BUS1_$n"] = v
        ClimateActions.resetSeatsForTest(); VhalBridge.resetForTest()
        var clock = 0L
        VhalBridge.now = { clock }; VhalBridge.sleep = { clock += it }; ClimatePrograms.clock = { clock }; ClimatePrograms.nap = { clock += it }
        VhalBridge.transport = VhalBridge.Transport { l ->
            val p = l.split(' ')
            if (p[0].startsWith("GET")) VhalProps.byId[p[1].toInt()]?.name?.let { values[it] }?.let { "OK $it" } ?: "ERR not available" else { sent += l; "OK" }
        }
        fun tap(): Pair<Boolean, String> { val l = CountDownLatch(1); var r = false to ""; ClimatePrograms.press(WARM) { ok, w -> r = ok to w; l.countDown() }; assertTrue(l.await(10, TimeUnit.SECONDS)); return r }
        VhalBridge.demo = { true }
        assertFalse(tap().first); assertTrue(sent.isEmpty())
        VhalBridge.demo = { false }
        assertEquals(true to "Warming you up for 10 minutes", tap())
        val marker = "SETI ${id("ICC_ECCSYSSWTCMD")} 1"
        // no seat: its heat isn't read, and nothing was sent for it before
        assertEquals(listOf(marker, "SETI ${id("ICC_SWH_REQ")} 1", marker, "SETI ${id("ICC_AIRVOLSET")} 5", "SETF ${id("ICC_DRVRTSET")} 28.0"), sent.toList())
        assertEquals(WARM, ClimatePrograms.state.value.kind)
    }
}
