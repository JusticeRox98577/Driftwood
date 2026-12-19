package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.oceanlive.nova.icc.ChargeStartStop.Action
import org.oceanlive.nova.icc.ChargeStartStop.Outcome
import org.oceanlive.nova.icc.ChargeStartStop.State
import org.oceanlive.nova.icc.VhalBridge.WriteRules

class ChargeStartStopEngineTest {
    private var clock = 0L
    private val writes = mutableListOf<Triple<Long, String, Int>>()
    private val logs = mutableListOf<String>()
    private var parked = true
    private var demo = false
    private var main = false
    /** The car: what it reads now; [react] runs after each write (the press taking effect, or not). */
    private var car = State(7.0, 1, 2, 3)
    private var reads = 0
    private var react: (String, Int) -> Unit = { _, _ -> }
    private var writeOk: (String, Int) -> Boolean = { _, _ -> true }
    private var onSleep: (Long) -> Unit = {}

    private val engine = ChargeStartStopEngine(
        read = { reads++; car },
        write = { n, v -> writes += Triple(clock, n, v); val ok = writeOk(n, v); if (ok) react(n, v); ok },
        parked = { parked }, demo = { demo }, mainThread = { main },
        now = { clock }, sleep = { onSleep(it); clock += it }, log = { logs += it },
    )

    private fun pairs() = writes.map { it.second to it.third }

    @Test fun stopPressesOnceReleasesAndIsConfirmedWhenPowerFalls() {
        react = { n, v -> if (n == WriteRules.CHARGE_STOP_BTN && v == 1) car = State(0.1, 1, 1, 2) }
        val o = engine.press(Action.STOP)
        assertEquals(Outcome.Sent(true, true, 2, listOf(1)), o)
        assertEquals(listOf(WriteRules.CHARGE_STOP_BTN to 1, WriteRules.CHARGE_STOP_BTN to 0), pairs())
        assertEquals(ChargeStartStop.PRESS_HOLD_MS, writes[1].first - writes[0].first)   // held 1 s
        assertTrue(clock <= ChargeStartStop.PRESS_HOLD_MS + ChargeStartStop.POLL_MS)      // stops watching once confirmed
        assertTrue(logs.any { "state code before 2, seen after [1]" in it })
        assertTrue(logs.any { "before: power 7.0 kW, cable 1, state code 2, lamp 3" in it })
    }

    @Test fun stopNotFollowedIsWatchedFifteenSecondsAndNeverRepeated() {
        val o = engine.press(Action.STOP)
        assertEquals(Outcome.Sent(false, true, 2, listOf(2)), o)
        assertEquals(listOf(1, 0), writes.map { it.third })      // one press, never again
        assertTrue(clock >= ChargeStartStop.PRESS_HOLD_MS + ChargeStartStop.WATCH_MS)
        assertTrue(clock <= ChargeStartStop.PRESS_HOLD_MS + ChargeStartStop.WATCH_MS + ChargeStartStop.POLL_MS)
        assertTrue(logs.any { "not confirmed" in it })
    }

    @Test fun startIsConfirmedWhenPowerRises() {
        car = State(0.0, 1, 1, 2)
        react = { n, v -> if (n == WriteRules.CHARGE_START_BTN && v == 1) car = State(-6.5, 1, 2, 3) }
        val o = engine.press(Action.START)
        assertEquals(Outcome.Sent(true, true, 1, listOf(2)), o)
        assertEquals(listOf(WriteRules.CHARGE_START_BTN to 1, WriteRules.CHARGE_START_BTN to 0), pairs())
    }

    @Test fun startCodesAreRecordedWhenNotConfirmed() {
        car = State(0.0, 1, 1, 2)
        var n = 0
        onSleep = { if (it == ChargeStartStop.POLL_MS) { n++; if (n == 3) car = State(0.2, 1, 5, 5) } }
        val o = engine.press(Action.START) as Outcome.Sent
        assertFalse(o.confirmed)
        assertEquals(listOf(1, 5), o.codesAfter)
        assertTrue(logs.any { "state code before 1, seen after [1, 5]" in it })
    }

    @Test fun refusedOutsideParkInDemoOnTheMainThreadAndWhenTheStateDoesntFit() {
        parked = false
        assertEquals(Outcome.Refused("Only in Park"), engine.press(Action.STOP))
        parked = true; demo = true
        assertEquals(Outcome.Refused("Not in Demo"), engine.press(Action.STOP))
        demo = false; main = true
        assertEquals(Outcome.Refused("Not on the main thread"), engine.press(Action.STOP))
        main = false
        car = State(0.0, 1, 1, 2)
        assertEquals(Outcome.Refused("The car isn't charging"), engine.press(Action.STOP))
        car = State(7.0, 1, 2, 3)
        assertEquals(Outcome.Refused("The car is already charging"), engine.press(Action.START))
        car = State(null, 1, 2, 3)
        assertEquals(Outcome.Refused("Charging power not read"), engine.press(Action.STOP))
        assertTrue(writes.isEmpty())
    }

    @Test fun aFailedPressIsStillReleased() {
        writeOk = { _, v -> v == 0 }
        val o = engine.press(Action.STOP)
        assertEquals(Outcome.WriteFailed("the car's bridge refused the press", released = true), o)
        assertEquals(listOf(1, 0), writes.map { it.third })
    }

    @Test fun aRefusedReleaseIsTriedAgainButNeverThePress() {
        writeOk = { _, v -> v == 1 }
        val o = engine.press(Action.STOP) as Outcome.Sent
        assertFalse(o.released)
        assertEquals(1, writes.count { it.third == 1 })
        assertEquals(ChargeStartStopEngine.RELEASE_TRIES, writes.count { it.third == 0 })
    }

    @Test fun anExceptionDuringTheHoldStillReleases() {
        onSleep = { if (it == ChargeStartStop.PRESS_HOLD_MS) throw InterruptedException("stop") }
        try {
            engine.press(Action.STOP)
            fail("the exception should come through")
        } catch (e: InterruptedException) { /* expected */ }
        assertEquals(listOf(1, 0), writes.map { it.third })
        // and the engine isn't left busy
        onSleep = {}
        writes.clear()
        engine.press(Action.STOP)
        assertEquals(listOf(1, 0), writes.map { it.third })
    }

    @Test fun anExceptionFromThePressWriteStillReleases() {
        writeOk = { _, v -> if (v == 1) throw RuntimeException("socket") else true }
        try { engine.press(Action.STOP); fail() } catch (e: RuntimeException) { /* expected */ }
        assertEquals(listOf(1, 0), writes.map { it.third })
    }
}
