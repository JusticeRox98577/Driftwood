package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ScreenPower.Action
import org.oceanlive.nova.link.Gear

/** Quick settings, "Restart screen": when it is offered, and that it goes out once, only in Park. */
class ScreenPowerTest {
    private fun offered(a: Action = Action.RESTART, icc: Boolean = true, gear: Gear? = Gear.P, adb: Boolean = true, demo: Boolean = false) =
        ScreenPower.offered(a, icc, gear, adb, demo)

    @Test fun onlyInParkOnTheCarsScreenWithItsAdb() {
        assertTrue(offered())
        for (g in Gear.entries) assertEquals("$g", g == Gear.P, offered(gear = g))
        assertFalse("gear not read", offered(gear = null))
        assertFalse(offered(adb = false)); assertFalse(offered(icc = false)); assertFalse(offered(demo = true))
    }

    @Test fun poweringOffIsNotOffered() { assertFalse(ScreenPower.POWER_OFF_PROVEN); assertFalse(offered(Action.POWER_OFF)) }

    private val sent = ArrayList<String>()
    private var slept = 0L
    private var clock = 0L
    /** [waits]: behind another command first. */
    private fun send(gear: () -> Gear? = { Gear.P }, waits: Long = 0, a: Action = Action.RESTART, answer: () -> String = { "rc=0\n" }) =
        ScreenPower.send(a, gear, { clock }, { slept += it }, {}) { c, before -> clock += waits; before(); sent += c; answer() }

    @Test fun sentOnceAndSaysWhenTheScreenStaysOn() {
        assertEquals("The screen didn't restart", send())
        assertEquals(listOf("reboot 2>&1; echo rc=$?"), sent)
        assertEquals("the screen gets its time to go dark", ScreenPower.WATCH_MS, slept)
    }

    @Test fun theGearIsAskedAgainRightBefore() {
        for (g in listOf(null, Gear.D, Gear.R, Gear.N)) assertEquals(ScreenPower.PARK_FIRST, send({ g }))
        assertEquals("waited too long behind another command", Action.RESTART.failed, send(waits = ScreenPower.STALE_MS + 1))
        assertTrue(sent.isEmpty())
    }

    @Test fun failuresAreSaid() {
        assertEquals("refused: at once", Action.RESTART.failed, send { "reboot: Operation not permitted\nrc=1" }); assertEquals(0L, slept)
        assertEquals(ScreenPower.NO_ADB, send { throw java.net.ConnectException("refused") })
        assertEquals(ScreenPower.NO_ADB, send { throw IllegalStateException("adbd wants a key") })
        assertEquals(Action.RESTART.failed, send { throw LocalAdb.StreamTimeout("no answer") }); assertEquals(0L, slept)
        assertEquals("no hello", ScreenPower.NO_ADB, send { throw java.net.SocketTimeoutException() })
    }

    /** The screen going down takes the car's ADB with it: the link drops without an answer. */
    @Test fun theLinkDroppingIsTheRestart() {
        assertEquals(Action.RESTART.working, send { throw java.io.EOFException("adbd closed the connection") })
        assertEquals(1, sent.size); assertEquals(ScreenPower.WATCH_MS, slept)
    }
}
