package org.oceanlive.nova.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.voice.WakeMachine.Decision
import org.oceanlive.nova.voice.WakeMachine.Why

class WakeWordTest {
    private fun w(word: String, conf: Double, start: Double, end: Double) = Dictation.Word(word, conf, start, end)

    @Test fun grammarHoldsOnlyTheTwoPhrasesAndUnk() {
        assertEquals("""["hey nova","okay nova","[unk]"]""", WakeWord.GRAMMAR)
    }

    @Test fun clearPhraseWakes() {
        assertTrue(WakeWord.detect(listOf(w("hey", 0.95, 0.30, 0.52), w("nova", 0.97, 0.55, 0.98))))
        assertTrue(WakeWord.detect(listOf(w("okay", 0.90, 1.0, 1.3), w("nova", 0.92, 1.35, 1.75))))
        // after other speech
        assertTrue(WakeWord.detect(listOf(w("[unk]", 0.5, 0.0, 0.3), w("hey", 0.9, 0.4, 0.6), w("nova", 0.9, 0.62, 1.0))))
    }

    @Test fun unsureOrClippedWordsDoNot() {
        // "nova" not confident enough
        assertFalse(WakeWord.detect(listOf(w("hey", 0.95, 0.3, 0.5), w("nova", 0.6, 0.55, 0.95))))
        // the first word mumbled
        assertFalse(WakeWord.detect(listOf(w("hey", 0.5, 0.3, 0.5), w("nova", 0.95, 0.55, 0.95))))
        // "nova" too short (a clipped sound)
        assertFalse(WakeWord.detect(listOf(w("hey", 0.95, 0.3, 0.5), w("nova", 0.95, 0.52, 0.62))))
        // a long gap between the words
        assertFalse(WakeWord.detect(listOf(w("hey", 0.95, 0.3, 0.5), w("nova", 0.95, 1.2, 1.6))))
        // dragged out over too long
        assertFalse(WakeWord.detect(listOf(w("hey", 0.95, 0.0, 1.0), w("nova", 0.95, 1.1, 2.2))))
        // wrong order, or "nova" alone
        assertFalse(WakeWord.detect(listOf(w("nova", 0.95, 0.3, 0.7), w("hey", 0.95, 0.75, 1.0))))
        assertFalse(WakeWord.detect(listOf(w("nova", 0.99, 0.3, 0.8))))
        // no times: not trusted
        assertFalse(WakeWord.detect(listOf(Dictation.Word("hey", 0.99), Dictation.Word("nova", 0.99))))
        assertFalse(WakeWord.detect(emptyList<Dictation.Word>()))
    }

    @Test fun readsVoskJson() {
        val json = """{"result":[{"conf":0.98,"end":0.52,"start":0.30,"word":"hey"},{"conf":0.96,"end":0.98,"start":0.55,"word":"nova"}],"text":"hey nova"}"""
        assertTrue(WakeWord.detect(json))
        assertFalse(WakeWord.detect("""{"text":"hey nova"}"""))      // no word details
        assertFalse(WakeWord.detect(null as String?))
    }

    @Test fun gateIdlesInSilenceAndKeepsTheStartOfSpeech() {
        val g = WakeGate(preRollChunks = 3, holdChunks = 2)
        repeat(20) { assertFalse(g.feed(0.002f)) }           // a quiet cabin
        assertTrue(g.feed(0.05f))                            // speech
        assertTrue(g.feed(0.002f)); assertTrue(g.feed(0.002f))   // held a little after it
        assertFalse(g.feed(0.002f))
        // a steady fan doesn't keep it open forever
        val fan = WakeGate(holdChunks = 0)
        var open = 0
        repeat(400) { if (fan.feed(0.02f)) open++ }
        assertTrue(open < 40)
    }

    @Test fun musicDoesNotKeepTheGateOpen() {
        // Music starts in a quiet cabin: within a few seconds it is the floor and the gate closes again.
        val g = WakeGate(holdChunks = 0)
        repeat(20) { g.feed(0.002f, music = false) }
        var open = 0
        repeat(300) { if (g.feed(0.05f, music = true)) open++ }       // 30 s of music
        assertTrue("open $open of 300", open < 120)
        // over the music, a voice clearly louder still opens it
        assertTrue(g.feed(0.5f, music = true))
        // while music plays the bar is higher: what opens it in a quiet cabin may not over music
        val quiet = WakeGate(holdChunks = 0); val loud = WakeGate(holdChunks = 0)
        repeat(20) { quiet.feed(0.01f); loud.feed(0.01f, music = true) }
        assertTrue(quiet.feed(0.03f))
        assertFalse(loud.feed(0.03f, music = true))
    }

    @Test fun aShortPhraseDoesNotBecomeTheFloor() {
        val g = WakeGate(holdChunks = 0)
        repeat(20) { g.feed(0.002f) }
        // 2 s of speech: every chunk still opens the gate
        repeat(20) { assertTrue(g.feed(0.05f)) }
    }

    private val ok = WakeMachine.Inputs(switchOn = true, screenOn = true, modelReady = true, permission = true,
        inCall = false, otherRecording = false, session = false)

    @Test fun blockersInOrder() {
        assertNull(WakeMachine.blocker(ok, 0))
        assertEquals(Why.OFF, WakeMachine.blocker(ok.copy(switchOn = false, screenOn = false), 0))
        assertEquals(Why.SCREEN_OFF, WakeMachine.blocker(ok.copy(screenOn = false, inCall = true), 0))
        assertEquals(Why.NO_MODEL, WakeMachine.blocker(ok.copy(modelReady = false), 0))
        assertEquals(Why.NO_PERMISSION, WakeMachine.blocker(ok.copy(permission = false), 0))
        assertEquals(Why.CALL, WakeMachine.blocker(ok.copy(inCall = true, session = true), 0))
        assertEquals(Why.CALL, WakeMachine.blocker(ok.copy(inCall = true, phoneSession = true), 0))
        assertEquals(Why.PHONE_SESSION, WakeMachine.blocker(ok.copy(phoneSession = true, session = true, otherRecording = true), 0))
        assertEquals(Why.SESSION, WakeMachine.blocker(ok.copy(session = true, otherRecording = true), 0))
        assertEquals(Why.OTHER_APP_RECORDING, WakeMachine.blocker(ok.copy(otherRecording = true), 0))
        assertEquals(Why.BUSY_CPU, WakeMachine.blocker(ok.copy(backOffUntil = 100), 50))
        assertNull(WakeMachine.blocker(ok.copy(backOffUntil = 100), 100))
    }

    @Test fun yieldsAtOnceAndResumesAfterSettling() {
        val t = WakeMachine.Tracker(resumeMs = 1_000)
        assertEquals(Decision.Wait(Why.SETTLING), t.decide(ok, 0))
        assertEquals(Decision.Wait(Why.SETTLING), t.decide(ok, 999))
        assertEquals(Decision.Listen, t.decide(ok, 1_000))
        assertEquals(Decision.Listen, t.decide(ok, 1_100))
        // a call: yield at once
        assertEquals(Decision.Wait(Why.CALL), t.decide(ok.copy(inCall = true), 1_200))
        // the call ends: wait to settle again
        assertEquals(Decision.Wait(Why.SETTLING), t.decide(ok, 5_000))
        assertEquals(Decision.Listen, t.decide(ok, 6_000))
        // screen off, then another app records, then Nova's own session, then the switch: each yields
        assertEquals(Decision.Wait(Why.SCREEN_OFF), t.decide(ok.copy(screenOn = false), 7_000))
        assertEquals(Decision.Wait(Why.OTHER_APP_RECORDING), t.decide(ok.copy(otherRecording = true), 7_100))
        assertEquals(Decision.Wait(Why.SESSION), t.decide(ok.copy(session = true), 7_200))
        assertEquals(Decision.Wait(Why.OFF), t.decide(ok.copy(switchOn = false), 7_300))
        // a blocker coming back mid-settle restarts the wait
        assertEquals(Decision.Wait(Why.SETTLING), t.decide(ok, 8_000))
        assertEquals(Decision.Wait(Why.SESSION), t.decide(ok.copy(session = true), 8_500))
        assertEquals(Decision.Wait(Why.SETTLING), t.decide(ok, 8_600))
        assertEquals(Decision.Wait(Why.SETTLING), t.decide(ok, 9_500))
        assertEquals(Decision.Listen, t.decide(ok, 9_600))
    }

    @Test fun aListenThatStopsSettlesAgainBeforeReopening() {
        val t = WakeMachine.Tracker(resumeMs = 1_000)
        t.decide(ok, 0); assertEquals(Decision.Listen, t.decide(ok, 1_000))
        // the listener stopped on its own (it yielded, the mic state changed): no blocker is seen any more
        t.reset(1_200)
        assertEquals(Decision.Wait(Why.SETTLING), t.decide(ok, 1_300))
        assertEquals(Decision.Wait(Why.SETTLING), t.decide(ok, 2_199))
        assertEquals(Decision.Listen, t.decide(ok, 2_200))
    }

    /** CarPlay or Android Auto: the microphone is the phone's from the first moment to the end, also of a session that ended without a word. */
    @Test fun aPhoneSessionHasTheMicrophone() {
        val t = WakeMachine.Tracker(resumeMs = 1_000)
        t.decide(ok, 0); assertEquals(Decision.Listen, t.decide(ok, 1_000))
        assertEquals(Decision.Wait(Why.PHONE_SESSION), t.decide(ok.copy(phoneSession = true), 1_100))
        assertEquals(Decision.Wait(Why.SETTLING), t.decide(ok, 50_000))
        assertEquals(Decision.Listen, t.decide(ok, 51_000))
        assertEquals(2_000L, WakeListener.pauseMs(Why.PHONE_SESSION, mutePending = false))

        assertFalse(WakeMachine.phoneSession(running = false, answeredAt = 1_000, now = 1_000))
        assertTrue(WakeMachine.phoneSession(running = true, answeredAt = 1_000, now = 1_000 + WakeMachine.ASK_MS * 2))
        // CoastPlay doesn't answer any more: it doesn't count for good
        assertFalse(WakeMachine.phoneSession(running = true, answeredAt = 1_000, now = 1_000 + WakeMachine.ANSWER_MS))

        assertTrue(WakeMachine.askDue(running = null, askedAt = 0, now = 5_000))
        assertFalse(WakeMachine.askDue(running = null, askedAt = 5_000, now = 6_000))
        assertTrue(WakeMachine.askDue(running = null, askedAt = 5_000, now = 5_000 + WakeMachine.ASK_MS))
        assertTrue(WakeMachine.askDue(running = true, askedAt = 5_000, now = 5_000 + WakeMachine.ASK_MS))
        // no session: CoastPlay tells of the next one, and isn't asked over and over
        assertFalse(WakeMachine.askDue(running = false, askedAt = 5_000, now = 5_000_000))
    }

    @Test fun otherRecordersAndCpuBackOff() {
        assertFalse(WakeMachine.othersRecording(emptyList(), setOf(7)))
        assertFalse(WakeMachine.othersRecording(listOf(7), setOf(7)))
        assertTrue(WakeMachine.othersRecording(listOf(7, 12), setOf(7)))
        assertTrue(WakeMachine.othersRecording(listOf(12), setOf(-1)))
        assertEquals(0L, WakeMachine.backOffMs(busyMs = 400, audioMs = 2_000))
        // more than a quarter of one core: back off
        assertEquals(10_000L, WakeMachine.backOffMs(busyMs = 600, audioMs = 2_000))
        assertEquals(10_000L, WakeMachine.backOffMs(busyMs = 1_200, audioMs = 2_000))
        assertEquals(0L, WakeMachine.backOffMs(busyMs = 900, audioMs = 1_000))     // too little audio to judge
    }

    @Test fun nothingPollsWhileOffOrTheScreenIsOff() {
        assertNull(WakeListener.pauseMs(Why.OFF, mutePending = false))
        assertNull(WakeListener.pauseMs(Why.SCREEN_OFF, mutePending = false))
        // a mute left off for another app still has to come back
        assertEquals(2_000L, WakeListener.pauseMs(Why.SCREEN_OFF, mutePending = true))
        assertEquals(2_000L, WakeListener.pauseMs(Why.CALL, mutePending = false))
        assertEquals(300L, WakeListener.pauseMs(Why.SETTLING, mutePending = false))
        // the mute is looked at often at first, seldom once armed for a while
        assertEquals(MicMute.POLL_MS, MicMute.pollMs(0))
        assertTrue(MicMute.pollMs(60_000) >= 1_000)
    }
}
