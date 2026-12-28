package org.oceanlive.nova.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The calls on a phone that behaves as the car's own link does (FakePhone): nothing by itself, and never the wrong call. */
class CallsTest {
    private val A = "02:00:00:00:00:01"; private val B = "02:00:00:00:00:02"
    private val p = FakePhone().apply { phone(A) }
    private val env = FakeEnv(p)
    private val desk = CallDesk(p, env)
    private fun later(ms: Long): CallsUi { p.now += ms; return desk.read() }
    private val ui get() = desk.ui
    /** The call as it is on screen, or as it was for one that is gone. */
    private fun seen(id: String) = ui.calls.firstOrNull { it.id == id } ?: PhoneCall(id, A, "", CallState.RINGING, false)
    private fun CallDesk.answer(id: String) = answer(seen(id)); private fun CallDesk.decline(id: String) = decline(seen(id)); private fun CallDesk.hangUp(id: String) = hangUp(seen(id))
    private fun CallDesk.hold(id: String) = hold(seen(id)); private fun CallDesk.resume(id: String) = resume(seen(id))
    /** The wheel's button, pressed with what is on screen now. */
    private fun press() = desk.phoneKey(ui.front)

    // ---- nothing by itself ----

    /** Whatever rings, runs, waits or ends, for minutes: looking at it never sends anything. */
    @Test fun lookingNeverSendsAnything() {
        for (states in listOf(listOf(4), listOf(0, 5), listOf(1), listOf(0, 1), listOf(0, 1, 5), listOf(0, 0), listOf(2), listOf(6))) {
            p.phone(A).clear(); for (s in states) p.add(A, s)
            repeat(200) { later(1_000) }
            p.phone(A).clear(); later(1_000)
        }
        p.phone(B); p.add(A, 0); p.add(B, 4); repeat(60) { later(1_000) }; p.connected.remove(A); repeat(60) { later(1_000) }
        assertEquals(emptyList<String>(), p.sent)
    }

    // ---- never the wrong call ----

    @Test fun answersOnlyTheCallThatStillRings() {
        val r = p.add(A, 4); desk.read()
        assertTrue(desk.answer(r.id)); assertEquals(listOf("answer"), p.sent); assertEquals(CallState.ACTIVE, ui.front!!.state)
        // the caller gave up between the look and the tap, and there is a held call: "answer" would take that one up
        p.phone(A).clear(); p.sent.clear()
        val held = p.add(A, 1); val waits = p.add(A, 5); desk.read(); p.phone(A).remove(waits)
        assertFalse(desk.answer(waits.id)); assertEquals(1, held.state); assertEquals(emptyList<String>(), p.sent)
        // another one rings in its place
        val first = p.add(A, 5, "555-0101"); desk.read(); p.phone(A).remove(first); val second = p.add(A, 5, "555-0102")
        assertFalse(desk.answer(first.id)); assertFalse(desk.decline(first.id)); assertEquals(5, second.state); assertEquals(emptyList<String>(), p.sent)
    }

    @Test fun declinesOnlyWhatRings() {
        val held = p.add(A, 1); val r = p.add(A, 5); desk.read()
        assertTrue(desk.decline(r.id)); assertEquals(listOf(held), p.phone(A))
        p.now += 5_000; p.sent.clear()
        assertFalse(desk.decline(r.id)); assertFalse(desk.decline(held.id)); assertEquals(emptyList<String>(), p.sent); assertEquals(1, held.state)
        // "hang up" on a ringing call declines it
        val s = p.add(A, 5); desk.read(); assertTrue(desk.hangUp(s.id)); assertEquals(listOf("decline"), p.sent)
    }

    /** With one held and one waiting, ending the running call would answer the waiting one. */
    @Test fun hangingUpNeverAnswers() {
        val a = p.add(A, 0); p.add(A, 1); val w = p.add(A, 5); desk.read()
        assertFalse(desk.hangUp(a.id)); assertEquals(emptyList<String>(), p.sent); assertEquals(5, w.state); assertEquals(CallDesk.WAITS, ui.note)
        // joined calls, the same
        p.phone(A).clear(); val g = p.add(A, 0, group = true); p.add(A, 0, group = true); p.add(A, 5); desk.read()
        assertFalse(desk.hangUp(g.id)); assertEquals(emptyList<String>(), p.sent)
        // running and waiting alone: the running one ends, the other goes on ringing
        p.phone(A).clear(); val one = p.add(A, 0); val two = p.add(A, 5); desk.read()
        assertTrue(desk.hangUp(one.id)); assertEquals(5, two.state)
    }

    @Test fun holdNeverAnswersAndResumeNeverJoins() {
        val a = p.add(A, 0); val w = p.add(A, 5); desk.read()
        assertFalse(desk.hold(a.id)); assertEquals(5, w.state)
        p.phone(A).remove(w); desk.read(); assertTrue(desk.hold(a.id)); assertEquals(CallState.HELD, ui.front!!.state)
        assertTrue(desk.resume(a.id)); assertEquals(0, a.state)
        p.now += 5_000; val h = p.add(A, 1); desk.read(); p.sent.clear()
        assertFalse(desk.resume(h.id)); assertEquals(emptyList<String>(), p.sent)
        assertTrue("two calls change places", desk.hold(a.id)); assertEquals(1 to 0, a.state to h.state)
    }

    @Test fun joinedCallsEndTogether() {
        val a = p.add(A, 0, group = true); p.add(A, 0, "555-0101", group = true); desk.read()
        assertTrue(desk.hangUp(a.id)); assertEquals(listOf("hangUp all"), p.sent); assertTrue(p.phone(A).isEmpty())
    }

    /** A nervous finger: the phone is told once. */
    @Test fun theSameTapTwiceIsOne() {
        p.obeys = false; val r = p.add(A, 4); desk.read()
        assertTrue(desk.answer(r.id)); p.now += 300; assertFalse(desk.answer(r.id)); assertEquals(1, p.sent.size)
        p.now += 2_000; assertTrue(desk.answer(r.id))
    }

    @Test fun theWheel() {
        assertFalse(press())
        val r = p.add(A, 4); desk.read(); assertTrue(press()); assertEquals(0, r.state)
        // pressed twice to answer: the second one doesn't hang up what the first one took
        assertFalse(press()); p.now += CallDesk.KEY_MS - 1; assertFalse(press()); assertEquals(0, r.state)
        p.now += 1; assertTrue(press()); assertTrue(p.phone(A).isEmpty())
        p.now += 5_000; p.add(A, 0, "911", out = true); desk.read(); p.sent.clear(); assertFalse(press()); p.add(A, 5); desk.read(); assertFalse(press()); assertEquals(emptyList<String>(), p.sent)
    }

    /** The button is for the call in front as it goes down, whatever the list says a moment later. */
    @Test fun theWheelMeansTheCallOfThatMoment() {
        // to take the waiting one, which gives up just then: the running call isn't ended
        val a = p.add(A, 0); val b = p.add(A, 5); desk.read(); p.phone(A).remove(b); assertFalse(press()); assertEquals(listOf(a), p.phone(A))
        p.now += 5_000; desk.read()
        // to hang up, as another one begins to wait: that one isn't answered
        val c = p.add(A, 5); assertFalse(press()); assertEquals(5, c.state); assertEquals(0, a.state)
        // nor if it was on screen for just a moment; after that the button takes it
        desk.read(); assertFalse(press()); p.now += CallDesk.KEY_NEW_MS; assertTrue(press()); assertEquals(0, c.state); assertEquals(1, a.state); p.sent.clear()
        // the same call, but it rings no longer: answered on the phone meanwhile
        p.phone(A).clear(); val d = p.add(A, 4); desk.read(); d.state = 0; assertFalse(press()); assertEquals(0, d.state)
        // the phone takes its time with an answer: the button still doesn't hang up right after it
        p.phone(A).clear(); p.now += 5_000; p.obeys = false; val e = p.add(A, 4); desk.read(); assertTrue(press()); p.now += 3_000; e.state = 0; desk.read(); p.obeys = true; p.now += 500; assertFalse(press())
        assertFalse("nothing was on screen", desk.phoneKey(null)); assertEquals(listOf("answer"), p.sent)
        p.now += 5_000; assertTrue(press()); assertTrue(p.phone(A).isEmpty())
    }

    /** A phone that doesn't answer just now: what is on screen is its last list, and nothing is sent on that. */
    @Test fun nothingIsSentOnAnOldList() {
        val gone = p.add(A, 5, "555-0101"); val held = p.add(A, 1, "555-0102"); desk.read()
        p.phone(A).remove(gone); p.silent += A
        assertFalse(desk.answer(gone.id)); assertEquals(CallDesk.DIDNT_DO, ui.note); assertFalse(desk.decline(gone.id)); assertFalse(desk.hangUp(gone.id)); assertFalse(press()); assertEquals(1, held.state)
        for (state in listOf(0, 1)) {
            p.silent.clear(); p.phone(A).clear(); p.now += 20_000; desk.read(); val c = p.add(A, state, "555-0103"); desk.read(); assertNull(ui.note); p.silent += A
            assertFalse(desk.hangUp(c.id)); assertFalse(desk.hold(c.id)); assertFalse(desk.resume(c.id)); assertFalse(desk.tone('1'))
            p.silent.clear(); desk.read(); p.silent += A; assertFalse(desk.useCar(true)); assertFalse(desk.useCar(false))
        }
        assertEquals(emptyList<String>(), p.sent)
        // no new call either: nobody knows whether one is on. An emergency is asked for all the same
        p.phone(A).clear(); p.silent.clear(); p.now += 20_000; desk.read(); p.silent += A; desk.dial("555-0100"); assertEquals(CallDesk.NOT_READ, ui.note); assertEquals(emptyList<String>(), p.sent)
        desk.dial("911"); assertTrue(desk.askPhoneForEmergency("911")); assertEquals(listOf("dial 911"), p.sent)
        // it answers again: so do the keys
        p.silent.clear(); p.phone(A).clear(); p.now += 20_000; desk.read(); val c = p.add(A, 0); desk.read(); assertTrue(desk.hangUp(c.id))
    }

    /** The link gives a new caller the mark of the one who just gave up. */
    @Test fun anotherCallerUnderTheSameMark() {
        val r = p.add(A, 4, "555-0101"); desk.read(); val tapped = ui.front!!
        r.number = "555-0102"; assertFalse(desk.answer(tapped)); assertFalse(desk.decline(tapped)); assertFalse(desk.hangUp(tapped)); desk.read(); assertFalse(desk.answer(tapped)); assertFalse(desk.phoneKey(tapped)); assertEquals(emptyList<String>(), p.sent)
        assertTrue("the one on screen now", desk.answer(ui.front!!))
        // the number comes a moment after the first ring, or in another form
        p.phone(A).clear(); p.now += 5_000; val s = p.add(A, 4, ""); desk.read(); val first = ui.front!!; s.number = "555-0103"; assertTrue(desk.answer(first))
        p.phone(A).clear(); p.now += 5_000; val t = p.add(A, 4, "(212) 555-0104"); desk.read(); val short = ui.front!!; t.number = "+12125550104"; assertTrue(desk.answer(short))
    }

    /** Joined on the phone, one key ends them all: with an emergency call among them that takes two taps, whichever is in front. */
    @Test fun anEmergencyCallAmongJoinedOnes() {
        val friend = p.add(A, 0, "555-0101", group = true); val sos = p.add(A, 0, "911", out = true, group = true); desk.read()
        assertEquals(setOf(friend.id, sos.id), ui.emergencies); assertEquals(friend.id, ui.front!!.id)
        assertFalse(desk.hangUp(friend.id)); assertEquals(friend.id, ui.sure); assertEquals(emptyList<String>(), p.sent); assertFalse(press()); assertFalse(desk.useCar(true))
        p.now += 1_000; assertTrue(desk.hangUp(friend.id)); assertEquals(listOf("hangUp all"), p.sent)
        // joined between the last look and the tap
        p.phone(A).clear(); p.sent.clear(); p.now += 5_000; val x = p.add(A, 0, "555-0101"); desk.read(); x.group = true; p.add(A, 0, "911", out = true, group = true)
        assertFalse(desk.hangUp(x.id)); assertEquals(x.id, ui.sure); assertEquals(emptyList<String>(), p.sent)
    }

    // ---- calling ----

    @Test fun aCallIsOnlyCallingOnceThePhoneSaysSo() {
        desk.read(); assertEquals(DialCheck.Go("5550100", null), desk.dial("555-0100"))
        assertEquals(CallState.ASKED, ui.front!!.state)
        later(1_000); assertEquals(CallState.ASKED, ui.front!!.state)
        p.phone(A)[0].nr = 1; later(1_000); assertEquals(CallState.DIALING, ui.front!!.state)
        p.phone(A)[0].state = 0; later(1_000); assertEquals(p.now, ui.activeSinceMs); later(60_000); assertEquals(p.now - 60_000, ui.activeSinceMs); assertNull(ui.note)
    }

    @Test fun thePhoneNeverStartedIt() {
        desk.read(); desk.dial("555-0100"); later(9_000); assertNull(ui.note)
        p.phone(A).clear(); later(1_000); assertEquals(CallDesk.DIDNT_START, ui.note); assertTrue(ui.calls.isEmpty())
        later(CallDesk.NOTE_MS); assertNull(ui.note)
        // the link lists nothing at all
        p.takesDial = false; desk.dial("555-0100"); assertNull(ui.note); later(4_000); assertEquals(CallDesk.DIDNT_START, ui.note)
    }

    /** The phone writes the number another way: the car then lists the call twice for a while. */
    @Test fun oneCallUnderTwoMarks() {
        desk.read(); desk.dial("555-0100"); p.now += 1_000; val real = p.add(A, 3, "+15550100", out = true)
        desk.read(); assertEquals(listOf(real.id), ui.calls.map { it.id }); assertNull(ui.note)
        // the leftover stays hidden also when the call is over before it goes
        repeat(3) { later(1_000); assertEquals(CallState.DIALING, ui.front!!.state) }; p.phone(A).remove(real); later(1_000); assertTrue(ui.calls.isEmpty())
        p.phone(A).removeAll { it.nr == -1 }; later(1_000); assertNull(ui.note)
    }

    /** An older outgoing call isn't the one the phone was just asked for, wherever it stands in the list. */
    @Test fun anOlderCallIsNotTheNewOne() {
        val old = p.add(A, 0, out = true); desk.read(); desk.dial("911"); assertTrue(desk.askPhoneForEmergency("911"))
        repeat(3) { assertEquals(listOf(CallState.ASKED, CallState.ACTIVE), ui.calls.map { it.state }.sorted()); p.phone(A).reverse(); later(1_000) }
        assertEquals("911", ui.front!!.number); assertTrue(old.id in ui.calls.map { it.id })
    }

    @Test fun hangingUpWhileItIsOnlyAsked() {
        desk.read(); desk.dial("555-0100"); val id = ui.front!!.id; p.obeys = false
        assertTrue(desk.hangUp(id)); assertTrue(ui.calls.isEmpty()); later(12_000); assertTrue(ui.calls.isEmpty()); assertNull(ui.note)
        // the phone starts it after all: it is there again, and can be ended
        p.phone(A)[0].nr = 1; later(1_000); assertEquals(CallState.DIALING, ui.front!!.state)
        p.obeys = true; assertTrue(desk.hangUp(id)); assertTrue(p.phone(A).isEmpty())
        // under another mark at the very moment of the tap: still that call
        p.now += 5_000; desk.dial("555-0100"); val asked = ui.front!!.id; p.now += 500; val real = p.add(A, 3, "+15550100", out = true)
        assertTrue(desk.hangUp(asked)); assertFalse(real in p.phone(A))
    }

    @Test fun oneCallAtATime() {
        desk.read(); desk.dial("555-0100"); assertEquals(DialCheck.No(DialRules.CALL_ON), desk.dial("555-0101")); assertEquals(1, p.sent.size)
        p.phone(A).clear(); p.takesDial = false; later(20_000); p.sent.clear()
        desk.dial("555-0100"); assertEquals("the link hasn't listed it yet", DialCheck.No(DialRules.CALL_ON), desk.dial("555-0100")); assertEquals(1, p.sent.size)
        // the other phone is busy: no second call with this one
        later(20_000); p.phone(B); p.add(B, 0); env.pick = A; desk.read(); p.sent.clear(); assertEquals(DialCheck.No(DialRules.CALL_ON), desk.dial("555-0100")); assertTrue(p.sent.isEmpty())
    }

    @Test fun aCallThatDoesntEnd() {
        val a = p.add(A, 0); desk.read(); p.obeys = false; desk.hangUp(a.id); assertNull(ui.note); later(3_000); assertEquals(CallDesk.DIDNT_END, ui.note)
        assertEquals("told once, never again by itself", listOf("hangUp ${a.id}"), p.sent)
    }

    @Test fun tones() {
        desk.read(); desk.dial("555-0100,12"); assertEquals("12", ui.rest); assertFalse(desk.tone('1'))
        p.phone(A)[0].apply { nr = 1; state = 0 }; desk.read(); for (c in "1*#") assertTrue(desk.tone(c)); assertFalse(desk.tone('A'))
        assertEquals(listOf("tone 1", "tone *", "tone #"), p.sent.drop(1)); p.phone(A).clear(); later(1_000); assertNull(ui.rest)
    }

    // ---- two phones ----

    @Test fun theOtherPhoneRingsInACall() {
        val a = p.add(A, 0); p.phone(B); val b = p.add(B, 4); desk.read()
        val ring = ui.front!!; assertEquals(b.id, ring.id); assertFalse(ui.may(CallRules.Command.ANSWER, ring)); assertTrue(ui.may(CallRules.Command.DECLINE, ring))
        assertFalse(desk.answer(b.id)); assertFalse(press()); assertEquals(emptyList<String>(), p.sent)
        desk.hangUp(a.id); assertTrue("the first one is over", ui.may(CallRules.Command.ANSWER, ui.front!!)); assertTrue(desk.answer(b.id)); assertEquals(0, b.state)
    }

    @Test fun thePhoneIsGoneInMidCall() {
        p.add(A, 0); desk.read(); p.connected.remove(A); later(1_000); assertEquals(CallDesk.LOST, ui.note); assertTrue(ui.calls.isEmpty())
        // one that only rang: nothing to say
        p.phone(A); later(20_000); p.add(A, 4); desk.read(); p.connected.remove(A); later(1_000); assertNull(ui.note)
    }

    /** A reading that fails isn't the end of a call; nothing is sent on it. */
    @Test fun aFailedReading() {
        val a = p.add(A, 0); desk.read(); p.silent += A; later(1_000); assertEquals(1, ui.calls.size)
        repeat(6) { later(1_000) }; assertTrue(ui.calls.isEmpty()); p.silent.clear(); later(1_000); assertEquals(a.id, ui.front!!.id)
    }

    // ---- after a start, and the sound ----

    @Test fun aCallThatRanBeforeDriftwoodHasNoClock() {
        p.add(A, 0); desk.read(); assertNotNull(ui.front); assertNull(ui.activeSinceMs); later(5_000); assertNull(ui.activeSinceMs)
        p.phone(A)[0].state = 1; later(1_000); p.phone(A)[0].state = 0; later(1_000); assertNull("held in between doesn't make one", ui.activeSinceMs)
        p.phone(A).clear(); later(1_000); p.add(A, 0); later(1_000); assertEquals("this one began while Driftwood looked", p.now, ui.activeSinceMs)
    }

    @Test fun noSoundAfterAStart() {
        p.add(A, 0); env.knows = false; desk.read(); assertNull(ui.sound); later(4_000); assertNull(ui.sound); later(1_000); assertEquals(CallRules.NO_SOUND, ui.sound)
        env.knows = true; later(1_000); assertNull(ui.sound); env.knows = null; later(9_000); assertNull("not known", ui.sound)
    }

    /** Answered in Reverse: the car moves the sound to the phone, and only the driver's tap fetches it. */
    @Test fun theSoundStaysOnThePhoneUntilTheDriverFetchesIt() {
        val r = p.add(A, 4); desk.read(); p.audio = false; desk.answer(r.id); later(3_000); assertEquals(CallRules.ON_PHONE, ui.sound); repeat(30) { later(1_000) }
        assertEquals(listOf("answer"), p.sent); assertTrue(desk.useCar(true)); assertEquals(true, ui.soundInCar); assertNull(ui.sound)
        assertTrue(desk.useCar(false)); assertEquals(false, ui.soundInCar)
    }

    // ---- emergency numbers ----

    @Test fun anEmergencyNumberIsNeverJustCalled() {
        for (n in listOf("911", " 9-1-1 ", "911#", "112")) { desk.dial(n); assertEquals(EmergencyAsk.Step.TOLD, ui.emergency!!.step); later(60_000); assertEquals(EmergencyAsk.Step.TOLD, ui.emergency!!.step) }
        assertEquals(emptyList<String>(), p.sent)
        desk.closeEmergency(); assertNull(ui.emergency); assertFalse("not on screen", desk.askPhoneForEmergency("112")); assertEquals(emptyList<String>(), p.sent)
    }

    @Test fun askingThePhoneAlsoInACall() {
        p.add(A, 0, out = true); desk.read(); desk.dial("911"); assertFalse(desk.askPhoneForEmergency("555-0100"))
        assertTrue(desk.askPhoneForEmergency("911")); assertEquals(listOf("dial 911"), p.sent); assertEquals("the old call isn't the new one", EmergencyAsk.Step.ASKING, ui.emergency!!.step)
        later(7_000); assertEquals(EmergencyAsk.Step.ASKING, ui.emergency!!.step); later(1_000); assertEquals(EmergencyAsk.Step.FAILED, ui.emergency!!.step)
        p.phone(A).last().nr = 2; later(1_000); assertEquals(EmergencyAsk.Step.CALLING, ui.emergency!!.step)
        assertEquals("asked once", 1, p.sent.size); p.phone(A).clear(); later(1_000); assertNull(ui.emergency)
    }

    @Test fun withoutAPhoneThereIsNobodyToAsk() { p.connected.clear(); desk.dial("911"); assertEquals(EmergencyAsk.Step.TOLD, ui.emergency!!.step); assertFalse(desk.askPhoneForEmergency("911")); assertTrue(p.sent.isEmpty()) }

    @Test fun anEmergencyCallEndsOnTheSecondTapAlone() {
        val e = p.add(A, 0, "911", out = true); desk.read(); assertEquals(setOf(e.id), ui.emergencies)
        assertFalse(desk.hangUp(e.id)); assertEquals(e.id, ui.sure); assertTrue(p.sent.isEmpty()); later(CallDesk.SURE_MS); assertNull(ui.sure)
        assertFalse("too late for the first", desk.hangUp(e.id)); assertFalse(desk.hold(e.id)); assertFalse("the car would refuse it", desk.useCar(true))
        // somebody else rings: that one can't push it aside
        val w = p.add(A, 5); assertFalse(desk.answer(w.id)); p.phone(A).remove(w); assertTrue(p.sent.isEmpty())
        p.now += 1_000; assertTrue(desk.hangUp(e.id)); assertTrue(p.phone(A).isEmpty())
    }

    // ---- the link itself ----

    @Test fun aCarWithoutTheLink() {
        env.there = false; p.able = false; desk.read(); assertNull(ui.able); assertNull("not known yet", ui.note)
        env.there = true; desk.read(); assertEquals(false, ui.able); assertEquals(CallDesk.UNABLE, ui.note); assertNull(ui.phone)
        desk.dial("555-0100"); assertTrue(p.sent.isEmpty())
        p.able = true; desk.read(); assertEquals(true, ui.able); assertEquals(A, ui.phone)
    }

    @Test fun whichPhone() {
        assertNull(Calls.pick(emptyList(), A, A)); assertEquals(A, Calls.pick(listOf(A), B, B)); assertEquals(B, Calls.pick(listOf(A, B), B, A)); assertEquals(B, Calls.pick(listOf(A, B), null, B)); assertEquals(A, Calls.pick(listOf(A, B), "gone", null))
    }

    /** Nothing of a call may reach a log by accident. */
    @Test fun wordsForLogsHoldNoNumber() {
        p.add(A, 0, "555-0142"); desk.read(); desk.dial("911")
        for (o in listOf(ui, ui.front!!, ui.emergency!!, DialCheck.Go("5550142", "12"), DialCheck.Emergency("911"), Person("Jo Example", listOf("Mobile" to "555-0142"), true), Recent("Jo", "555-0142", Recent.Kind.IN, 1, 1),
            PhoneBook.Book(people = listOf(Person("Jo Example", emptyList(), false))))) for (secret in listOf("0142", "911", "Jo", A)) assertFalse("$o", secret in "$o")
    }

    // ---- the car's real link, by the names of its methods ----

    class Dev(val a: String)
    class HfCall(private val u: java.util.UUID, private val s: Int, private val n: Int) { fun getUUID() = u; fun getState() = s; fun getId() = n; fun getNumber(): String? = null; fun isOutgoing() = false; fun isMultiParty() = false; fun getCreationElapsedMilli() = 7L }
    class OldCall { fun getId() = 1; fun getState() = 0; fun getNumber() = ""; fun isOutgoing() = false; fun isMultiParty() = false }
    open class Link { val did = ArrayList<String>(); val u: java.util.UUID = java.util.UUID.randomUUID()
        fun getConnectedDevices() = listOf(Dev("a")); fun getCurrentCalls(d: Dev) = listOf(HfCall(u, 4, 1), HfCall(java.util.UUID.randomUUID(), 7, 2)); open fun dial(d: Dev, n: String): Any = HfCall(u, 2, -1).also { did += "dial" }
        fun acceptCall(d: Dev, f: Int) = true.also { did += "accept $f" }; fun rejectCall(d: Dev) = true; fun holdCall(d: Dev) = true; fun terminateCall(d: Dev, c: HfCall?) = true.also { did += "end ${c?.getUUID()}" }
        fun sendDTMF(d: Dev, b: Byte) = true.also { did += "tone $b" }; fun getAudioState(d: Dev) = 2; fun connectAudio(d: Dev) = true; fun disconnectAudio(d: Dev) = true }

    class RealLink : Link() { override fun dial(d: Dev, n: String): HfCall = HfCall(u, 2, -1).also { did += "dial" } }
    class OlderLink : Link() { override fun dial(d: Dev, n: String): OldCall = OldCall() }

    /** A call whose mark can't be read could be started here, but neither shown nor ended: then the car can't do it. */
    @Test fun aCallThatCantBeRead() {
        assertTrue(CarHandsFree({ RealLink() }, { Dev(it) }, { null }).ready()); assertFalse(CarHandsFree({ OlderLink() }, { Dev(it) }, { null }).ready())
    }

    @Test fun theLinkByItsNames() {
        val l = RealLink(); val hf = CarHandsFree({ l }, { Dev(it) }, { (it as Dev).a })
        assertTrue(hf.ready()); assertEquals(listOf("a"), hf.phones()); assertEquals(listOf(PhoneCall(l.u.toString(), "a", "", CallState.RINGING, false)), hf.calls("a"))
        assertTrue(hf.answer("a") && hf.resume("a") && hf.dial("a", "5550100") && hf.tone("a", '5') && hf.hangUp("a", l.u.toString()) && hf.hangUp("a", null)); assertFalse(hf.hangUp("a", "other")); assertFalse(hf.tone("a", 'x'))
        assertEquals(listOf("accept 0", "accept 1", "dial", "tone 53", "end ${l.u}", "end null"), l.did); assertEquals(true, hf.soundInCar("a"))
        val none = CarHandsFree({ Any() }, { Dev(it) }, { null }); assertFalse(none.ready()); assertNull(none.calls("a")); assertFalse(none.answer("a")); assertFalse(CarHandsFree({ null }, { null }, { null }).ready())
    }
}
