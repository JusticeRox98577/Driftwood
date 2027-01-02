package org.oceanlive.nova.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectPolicyTest {
    private val s = 1_000L

    @Test fun ladderThenEveryMinuteForever() {
        assertEquals(listOf(2 * s, 5 * s, 15 * s, 30 * s, 60 * s, 60 * s), (1..6).map { ReconnectPolicy.delayMs(it) })
        assertEquals(ReconnectPolicy.STEADY_MS, ReconnectPolicy.delayMs(1_000))
        assertEquals(ReconnectPolicy.STEADY_MS, ReconnectPolicy.delayMs(Int.MAX_VALUE))
        assertEquals(2 * s, ReconnectPolicy.delayMs(0))
        assertEquals(2 * s, ReconnectPolicy.delayMs(-3))
        // never shorter than the one before
        assertTrue((1..20).map { ReconnectPolicy.delayMs(it) }.zipWithNext().all { (a, b) -> b >= a })
    }

    @Test fun neverGivesUpWhileTheCarIsAwake() {
        for (attempt in 1..500) {
            val n = ReconnectPolicy.next(attempt, carAwake = true, bluetoothOn = true, permitted = true, userStopped = false, notObd = false)
            assertEquals(ReconnectPolicy.Next.Retry(ReconnectPolicy.delayMs(attempt)), n)
        }
    }

    @Test fun stopsWhenTheCarSleeps() {
        val n = ReconnectPolicy.next(3, carAwake = false, bluetoothOn = true, permitted = true, userStopped = false, notObd = false)
        assertEquals(ReconnectPolicy.Next.Wait(ReconnectPolicy.WAITING_FOR_CAR, asleep = true), n)
    }

    @Test fun waitsForBluetooth() {
        // Bluetooth off wins over the car being asleep: it is the thing the driver can fix.
        for (awake in listOf(true, false)) {
            val n = ReconnectPolicy.next(1, carAwake = awake, bluetoothOn = false, permitted = true, userStopped = false, notObd = false)
            assertEquals(ReconnectPolicy.Next.Wait(ReconnectPolicy.WAITING_FOR_BLUETOOTH, asleep = false), n)
        }
    }

    @Test fun givesUpOnlyWhenTryingAgainCantHelp() {
        fun next(userStopped: Boolean = false, notObd: Boolean = false, permitted: Boolean = true) =
            ReconnectPolicy.next(1, carAwake = true, bluetoothOn = true, permitted = permitted, userStopped = userStopped, notObd = notObd)
        assertTrue(next(userStopped = true) is ReconnectPolicy.Next.GiveUp)   // the driver tapped Disconnect
        assertTrue(next(notObd = true) is ReconnectPolicy.Next.GiveUp)        // not an OBD adapter
        assertTrue(next(permitted = false) is ReconnectPolicy.Next.GiveUp)    // no Bluetooth permission
        assertTrue(next() is ReconnectPolicy.Next.Retry)
    }

    @Test fun carAwakeOnTheIccIsItsScreen() {
        assertTrue(ReconnectPolicy.carAwake(icc = true, screenOn = true, inForeground = false, sinceLastAnswerMs = null))
        assertFalse(ReconnectPolicy.carAwake(icc = true, screenOn = false, inForeground = true, sinceLastAnswerMs = 0))
    }

    @Test fun carAwakeElsewhereIsDriftwoodOnScreenOrARecentAnswer() {
        assertTrue(ReconnectPolicy.carAwake(icc = false, screenOn = false, inForeground = true, sinceLastAnswerMs = null))
        assertTrue(ReconnectPolicy.carAwake(icc = false, screenOn = true, inForeground = false, sinceLastAnswerMs = 30 * s))
        assertFalse(ReconnectPolicy.carAwake(icc = false, screenOn = true, inForeground = false, sinceLastAnswerMs = ReconnectPolicy.RECENT_ANSWER_MS))
        assertFalse(ReconnectPolicy.carAwake(icc = false, screenOn = true, inForeground = false, sinceLastAnswerMs = null))
        assertFalse(ReconnectPolicy.carAwake(icc = false, screenOn = true, inForeground = false, sinceLastAnswerMs = -1))
    }

    @Test fun afterRestOnlyTheIccWithItsScreenOnLooksAgain() {
        assertEquals(ReconnectPolicy.AWAKE_RECHECK_MS, ReconnectPolicy.afterRest(asleep = true, icc = true, screenOn = true))
        assertNull(ReconnectPolicy.afterRest(asleep = true, icc = true, screenOn = false))
        assertNull(ReconnectPolicy.afterRest(asleep = true, icc = false, screenOn = true))
        // the 10 minutes parked in the background: wait for a wake event, never a timer
        assertNull(ReconnectPolicy.afterRest(asleep = false, icc = true, screenOn = true))
    }

    @Test fun wakeStartsASessionOnlyWhenNothingRunsAndTheCarIsAwake() {
        fun wake(status: ObdStatus = ObdStatus.Idle, hasAdapter: Boolean = true, active: Boolean = true, userStopped: Boolean = false,
                 carAwake: Boolean = true, bluetoothOn: Boolean = true) =
            ReconnectPolicy.onWake(status, hasAdapter, active, userStopped, carAwake, bluetoothOn)
        assertTrue(wake())
        assertTrue(wake(status = ObdStatus.Error))                // after a failure, or waiting for Bluetooth
        for (st in listOf(ObdStatus.Live, ObdStatus.Connecting, ObdStatus.Reconnecting, ObdStatus.Scanning)) assertFalse(st.name, wake(status = st))
        assertFalse(wake(hasAdapter = false))
        assertFalse(wake(active = false))                         // another car data source is chosen
        assertFalse(wake(userStopped = true))                     // the driver tapped Disconnect
        assertFalse(wake(carAwake = false))
        assertFalse(wake(bluetoothOn = false))
    }

    @Test fun drivingOffIsAWakeSign() {
        fun v(gear: org.oceanlive.nova.link.Gear, kmh: Int = 0) = org.oceanlive.nova.link.Vehicle(gear, kmh * 100, true)
        assertTrue(ReconnectPolicy.drivenOff(v(org.oceanlive.nova.link.Gear.D)))
        assertTrue(ReconnectPolicy.drivenOff(v(org.oceanlive.nova.link.Gear.R)))
        assertTrue(ReconnectPolicy.drivenOff(v(org.oceanlive.nova.link.Gear.UNKNOWN, 20)))
        assertFalse(ReconnectPolicy.drivenOff(v(org.oceanlive.nova.link.Gear.P)))
        assertFalse(ReconnectPolicy.drivenOff(null))
    }

    @Test fun theLastBatteryReadingOutlivesTheSessionForPlanning() {
        val h = 60 * 60_000L
        assertNull(ObdState().recentSoc(5 * h))
        // the car sleeps, the adapter let go: the snapshot is gone, the battery isn't
        val parked = ObdState(lastSoc = 64.0, lastSocAt = h)
        assertEquals(64.0, parked.recentSoc(h)!!, 0.0)
        assertEquals(64.0, parked.recentSoc(13 * h)!!, 0.0)
        assertNull(parked.recentSoc(13 * h + 1))
        // lost while driving: soon wrong
        val driving = parked.copy(lastSocDriving = true)
        assertEquals(64.0, driving.recentSoc(h + 10 * 60_000L)!!, 0.0)
        assertNull(driving.recentSoc(2 * h))
        // a live reading always wins
        assertEquals(50.0, parked.copy(snapshot = Snapshot(soc = 50.0)).recentSoc(2 * h)!!, 0.0)
    }

    @Test fun aLateAnswerIsWaitedForUntilItCantComeAnyMore() {
        // the survey gives up after 0.6 s: a slow module's answer must not be taken for the next question's
        assertEquals(4_400L, ElmTransport.lateWaitMs(DidSurvey.TIMEOUT_MS))
        assertEquals(1_000L, ElmTransport.lateWaitMs(4_000))          // a normal reading: as before
        assertEquals(1_000L, ElmTransport.lateWaitMs(6_000))
    }

    @Test fun aWholeDriveWithAnAdapterThatWakesLate() {
        // The ICC starts with the car; the vLinker answers only on the fifth try. Every try is retried, the waits follow
        // the ladder, and nothing gives up while the screen is on.
        var waited = 0L
        for (attempt in 1..4) {
            val n = ReconnectPolicy.next(attempt, ReconnectPolicy.carAwake(true, true, false, null), true, true, false, false)
            waited += (n as ReconnectPolicy.Next.Retry).ms
        }
        assertEquals(52 * s, waited)
        // The car goes to sleep (screen off): the next failure stops trying.
        val asleep = ReconnectPolicy.next(5, ReconnectPolicy.carAwake(true, false, false, null), true, true, false, false)
        assertTrue(asleep is ReconnectPolicy.Next.Wait)
    }

    /** An adapter Android hasn't heard is paged in vain, however awake it is: after such a try it is listened for first. */
    @Test fun listensBeforeTheNextTry() {
        assertTrue(ReconnectPolicy.listensFirst(unreached = true, canScan = true, inCall = false))
        assertFalse("the first try pages at once", ReconnectPolicy.listensFirst(unreached = false, canScan = true, inCall = false))
        assertFalse("a search needs its permission", ReconnectPolicy.listensFirst(unreached = true, canScan = false, inCall = false))
        assertFalse("never into a call", ReconnectPolicy.listensFirst(unreached = true, canScan = true, inCall = true))
        // the session asks it before it pages, and goes by how the last try ended
        val run = java.io.File("src/main/java/org/oceanlive/nova/obd/Obd.kt").readText().substringAfter("private suspend fun runSession(").substringBefore("private suspend fun retryOrStop(")
        assertTrue(run.indexOf("ReconnectPolicy.listensFirst(unreached") in 0 until run.indexOf("transport.connect(address"))
        assertTrue("unreached = failure == ConnectFailure.Unreachable" in run)
    }
}
