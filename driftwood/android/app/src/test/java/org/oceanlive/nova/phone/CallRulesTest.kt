package org.oceanlive.nova.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.CallKeys
import org.oceanlive.nova.icc.CarKeys
import org.oceanlive.nova.icc.FiskerLauncher
import org.oceanlive.nova.media.BtDevices
import org.oceanlive.nova.phone.CallRules.Command
import org.oceanlive.nova.phone.CallRules.Key
import org.oceanlive.nova.phone.CallRules.Show
import org.oceanlive.nova.phone.CallState.ACTIVE
import org.oceanlive.nova.phone.CallState.ASKED
import org.oceanlive.nova.phone.CallState.DIALING
import org.oceanlive.nova.phone.CallState.HELD
import org.oceanlive.nova.phone.CallState.RINGING
import org.oceanlive.nova.phone.CallState.WAITING
import org.oceanlive.nova.ui.CallText
import org.oceanlive.nova.ui.CallWindow
import org.oceanlive.nova.ui.PhoneOpen
import org.oceanlive.nova.ui.Tab

/** What is sent for a call and what is on screen for it. */
class CallRulesTest {
    private var n = 0
    private fun call(s: CallState, phone: String = "A", number: String = "5550100", out: Boolean = false, group: Boolean = false) = PhoneCall("c${n++}", phone, number, s, out, group)
    private val sos = { x: String -> x == "911" }

    @Test fun theLinksStates() {
        assertEquals(listOf(ACTIVE, HELD, DIALING, DIALING, RINGING, WAITING, HELD, null, null), (0..8).map { CallRules.state(it, 1) })
        assertEquals(listOf(ASKED, ASKED), listOf(2, 3).map { CallRules.state(it, -1) }); assertNull(CallRules.state(-1, 1))
    }

    /** Every mix of up to three calls on one phone, against what the car's link would do with the command. */
    @Test fun everyMixOfCalls() {
        val all = CallState.entries
        val mixes = all.map { listOf(it) } + all.flatMap { a -> all.map { listOf(a, it) } } + all.flatMap { a -> all.flatMap { b -> all.map { listOf(a, b, it) } } }
        for (m in mixes) { val calls = m.map { call(it) }; for (c in calls) {
            fun may(x: Command) = CallRules.may(x, c, calls)
            val rings = calls.count { it.rings }; val what = "$m, the ${c.state} one"
            if (may(Command.ANSWER)) assertTrue(what, c.rings && rings == 1)
            if (may(Command.DECLINE)) assertTrue(what, c.rings && rings == 1)
            if (may(Command.HOLD)) assertTrue(what, c.state == ACTIVE && rings == 0 && m.count { it == ACTIVE } == 1)
            if (may(Command.RESUME)) assertTrue(what, m == listOf(HELD))
            if (may(Command.TONE)) assertEquals(what, ACTIVE, c.state)
            if (may(Command.HANG_UP)) assertTrue(what, !c.rings && !(rings > 0 && HELD in m) && !(rings > 0 && RINGING in m))
            if (rings == 0) assertTrue("$what can be ended", may(Command.HANG_UP))
        } }
        assertTrue(CallRules.may(Command.ANSWER, call(RINGING).also { n-- }, listOf(call(RINGING))))
        // a held call alone: nothing that would take it up by mistake
        val held = call(HELD); for (x in listOf(Command.ANSWER, Command.DECLINE, Command.HOLD)) assertFalse("$x", CallRules.may(x, held, listOf(held)))
        // one that isn't in the list any more, or has changed since
        val old = call(RINGING); for (x in Command.entries) { assertFalse(CallRules.may(x, old, emptyList())); assertFalse(CallRules.may(x, old, listOf(old.copy(state = ACTIVE)))) }
    }

    @Test fun theOtherPhone() {
        val a = call(ACTIVE); val b = call(RINGING, "B")
        assertFalse(CallRules.may(Command.ANSWER, b, listOf(a, b))); assertTrue(CallRules.may(Command.DECLINE, b, listOf(a, b))); assertTrue(CallRules.may(Command.HANG_UP, a, listOf(a, b)))
        assertEquals(Key.NONE, CallRules.phoneKey(listOf(a, b), sos)); assertTrue(CallRules.may(Command.ANSWER, b, listOf(b)))
        val u = CallsUi(calls = listOf(a, b)); assertEquals(CallText.OTHER_PHONE, CallText.noAnswer(u, b)); assertNull(CallText.noAnswer(CallsUi(calls = listOf(b)), b))
        val w = call(WAITING); assertEquals("Answer and hold", CallText.answer(CallsUi(calls = listOf(a, w)), w)); assertEquals("Answer", CallText.answer(CallsUi(calls = listOf(b)), b))
    }

    @Test fun joined() {
        val g = listOf(call(ACTIVE, group = true), call(ACTIVE, group = true)); assertTrue(CallRules.endsAll(g[0], g)); assertFalse(CallRules.endsAll(g[0], g.take(1)))
        val two = listOf(call(ACTIVE), call(HELD)); assertFalse(CallRules.endsAll(two[0], two))
    }

    @Test fun oneCallNotTwo() {
        val asked = call(ASKED, out = true); val real = call(DIALING, number = "+15550100", out = true)
        fun clean(l: List<PhoneCall>, after: Boolean = true) = CallRules.clean(l) { _, _ -> after }
        assertEquals(listOf(real), clean(listOf(asked, real))); assertEquals(listOf(asked), clean(listOf(asked))); assertEquals("it was there before", listOf(asked, real), clean(listOf(asked, real), after = false))
        // one that comes in, one on the other phone: not the same
        for (o in listOf(call(RINGING), real.copy(phone = "B"))) assertEquals(listOf(asked, o), clean(listOf(asked, o)))
    }

    @Test fun theSameCaller() {
        for ((a, b) in listOf("555-0101" to "5550101", "" to "555-0101", "555-0101" to "", "+1 212 555 0101" to "(212) 555-0101")) assertTrue("$a $b", CallRules.sameCaller(a, b))
        for ((a, b) in listOf("555-0101" to "555-0102", "110" to "+12125550110", "0101" to "555-0101")) assertFalse("$a $b", CallRules.sameCaller(a, b))
    }

    /** While it rings the window wakes the screen; no kind of it ever takes the keys. */
    @Test fun aRingWakesTheScreen() {
        val on = android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON; val keys = android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        assertEquals(on, CallWindow.flags(true) and on); assertEquals(0, CallWindow.flags(false) and on); for (r in listOf(true, false)) assertEquals(keys, CallWindow.flags(r) and keys)
    }

    @Test fun theWheelsPhoneButton() {
        assertEquals(Key.NONE, CallRules.phoneKey(emptyList(), sos)); assertEquals(Key.ANSWER, CallRules.phoneKey(listOf(call(RINGING)), sos)); assertEquals(Key.ANSWER, CallRules.phoneKey(listOf(call(ACTIVE), call(WAITING)), sos))
        for (s in listOf(ASKED, DIALING, ACTIVE, HELD)) { assertEquals("$s", Key.HANG_UP, CallRules.phoneKey(listOf(call(s)), sos)); assertEquals("$s", Key.NONE, CallRules.phoneKey(listOf(call(s, number = "911")), sos)) }
        assertEquals("never the emergency call, not even by answering another", Key.NONE, CallRules.phoneKey(listOf(call(ACTIVE, number = "911"), call(WAITING)), sos))
        assertEquals(Key.NONE, CallRules.phoneKey(listOf(call(ACTIVE), call(HELD), call(WAITING)), sos))
    }

    /** A press is taken whole, and with Fisker's own app there Driftwood does nothing: the two would answer and hang up in one press. */
    @Test fun theWheelInACall() {
        val D = CallKeys.Does.entries.associateBy { it.name }
        assertEquals(D["PHONE"], CallKeys.does(284, wheel = true, gone = true, talking = false)); assertEquals(D["NOTHING"], CallKeys.does(284, true, gone = false, talking = true)); assertEquals(D["PASS"], CallKeys.does(284, false, true, true))
        assertEquals(D["MUTE"], CallKeys.does(289, false, true, true)); assertEquals(D["PASS"], CallKeys.does(289, true, gone = false, talking = true)); assertEquals(D["PASS"], CallKeys.does(289, true, true, talking = false))
        for (k in listOf(285, 286, 287, 288, 290, 85)) assertEquals("$k", D["PASS"], CallKeys.does(k, true, true, true))
        var now = CallKeys.Does.MUTE; val did = ArrayList<CallKeys.Does>(); val p = CallKeys.Presses({ now }) { did += it }
        assertTrue(p.on(289, true, 0)); now = CallKeys.Does.PASS; assertTrue(p.on(289, true, 1)); assertTrue(p.on(289, false, 0)); assertEquals(listOf(CallKeys.Does.MUTE), did)
        assertFalse(p.on(289, true, 0)); now = CallKeys.Does.MUTE; assertFalse(p.on(289, true, 1)); assertFalse(p.on(289, false, 0)); assertEquals(1, did.size)
        // before the driver's own map, after the steering column's
        val fired = ArrayList<Int>(); var steers = false
        val path = CarKeys.Path({ true }, { CarKeys.Config() }, { false }, {}, { c, _, _ -> fired += c }, steering = { _, _, _ -> steers }, call = { c, _, _ -> c == 284 })
        assertTrue(path.on("t", 284, true, 0)); assertTrue(path.on("t", 284, false, 0)); assertTrue(fired.isEmpty()); path.on("t", 286, true, 0); assertEquals(listOf(286), fired); steers = true; path.on("t", 286, true, 0); assertEquals(1, fired.size)
        for (s in FiskerLauncher.State.entries) assertEquals("$s", s == FiskerLauncher.State.REMOVED || s == FiskerLauncher.State.DISABLED || s == FiskerLauncher.State.UNINSTALLED, Calls.gone(s)); assertFalse(Calls.gone(null))
    }

    /** Never anything over the reversing camera, whatever else there is. */
    @Test fun cardAndPill() {
        val b = listOf(false, true)
        for (calls in listOf(emptyList(), listOf(call(RINGING)), listOf(call(ACTIVE), call(WAITING)), listOf(call(ACTIVE)), listOf(call(ASKED)), listOf(call(HELD))))
            for (reverse in b) for (gear in b) for (projection in b) for (fisker in b) for (page in b) {
                val s = CallRules.show(calls, reverse, gear, projection, fisker, page); val rings = calls.any { it.rings }
                when {
                    calls.isEmpty() || reverse || fisker || page -> assertEquals(Show.NOTHING, s)
                    rings && gear && !projection -> assertEquals(Show.RING_CARD, s)
                    else -> assertEquals("a call can always be ended", Show.PILL, s)
                }
            }
    }

    @Test fun thePageIsOnlySeenWhenItIs() {
        fun seen(tab: Tab? = Tab.PHONE, resumed: Boolean = true, own: Boolean = false, lock: Boolean = false, camera: Boolean = false, drawn: Boolean = true) = CallWindow.pageSeen(tab, resumed, own, lock, camera, drawn)
        assertTrue(seen()); assertFalse(seen(lock = true)); assertTrue(seen(lock = true, own = true)); assertTrue(seen(resumed = false, own = true)); assertFalse(seen(resumed = false)); assertFalse(seen(tab = Tab.HOME)); assertFalse(seen(tab = null)); assertFalse(seen(camera = true, own = true)); assertFalse("its tab is hidden: Home is there instead", seen(drawn = false)); assertFalse(seen(drawn = false, own = true))
    }

    @Test fun whatIsOpenWhileDriving() {
        assertTrue(CallRules.open(true, true, 0.0)); assertFalse(CallRules.open(false, true, 0.0)); assertTrue(CallRules.open(false, false, 0.0)); assertTrue(CallRules.open(false, false, 2.9)); assertFalse(CallRules.open(false, false, 3.0)); assertFalse(CallRules.open(false, false, null))
        assertEquals(3, CallRules.rows(30, false)); assertEquals(2, CallRules.rows(2, false)); assertEquals(30, CallRules.rows(30, true))
        fun of(g: org.oceanlive.nova.link.Gear, speed: Double?) = PhoneOpen.of(org.oceanlive.nova.link.Vehicle(g, 0, true), speed)
        assertEquals(PhoneOpen(true, null), of(org.oceanlive.nova.link.Gear.P, null)); assertEquals("In Park", of(org.oceanlive.nova.link.Gear.D, 0.0).why); assertTrue(of(org.oceanlive.nova.link.Gear.UNKNOWN, 0.0).open)
        assertEquals(org.oceanlive.nova.car.Driving.NO_GEAR, of(org.oceanlive.nova.link.Gear.UNKNOWN, 40.0).why); assertFalse("a speed nobody read isn't 0", of(org.oceanlive.nova.link.Gear.UNKNOWN, null).open); assertFalse(PhoneOpen.of(null, null).open)
    }

    @Test fun theSoundsLine() {
        val a = call(ACTIVE)
        assertNull(CallRules.soundLine(a, false, true, 2_999)); assertEquals(CallRules.ON_PHONE, CallRules.soundLine(a, false, true, 3_000)); assertNull(CallRules.soundLine(a, true, false, 4_999)); assertEquals(CallRules.NO_SOUND, CallRules.soundLine(a, true, false, 5_000))
        assertNull(CallRules.soundLine(a, null, null, 99_000)); assertNull(CallRules.soundLine(a, true, true, 99_000)); assertNull(CallRules.soundLine(call(DIALING), false, true, 99_000)); assertNull(CallRules.soundLine(null, false, false, 99_000))
        assertEquals(listOf("0:07", "12:30", "1:02:03"), listOf(7_000L, 750_000L, 3_723_000L).map(CallText::time)); assertEquals("In a call", CallText.state(a, null, 5)); assertEquals("0:05", CallText.state(a, 1_000, 6_000))
    }

    /** Another phone paired or chosen in a call: the hands-free link of none of them is touched. */
    @Test fun connectingAPhoneInACall() {
        val calls = BtDevices.HEADSET_CLIENT
        assertTrue(BtDevices.connectSteps("B", listOf("A", "B"), inCall = true).none { it.profile == calls }); assertEquals(2, BtDevices.connectSteps("B", listOf("A"), true).size)
        val free = BtDevices.connectSteps("B", listOf("A"), inCall = false); assertEquals(listOf(false, false, true, true), free.map { it.on }); assertEquals(listOf("A", "A", "B", "B"), free.map { it.address })
        assertTrue(BtDevices.cuts("A", false, 0)); assertFalse(BtDevices.cuts("A", true, 1_000)); assertFalse("another one", BtDevices.cuts("B", true, 1_500)); assertFalse(BtDevices.cuts("A", true, 2_000)); assertFalse("too late", BtDevices.cuts("A", true, 8_000)); assertTrue(BtDevices.cuts("A", true, 9_000))
    }
}
