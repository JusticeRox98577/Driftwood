package org.oceanlive.nova.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationTest {
    private val parse = { t: String -> VoiceCommands.parse(t) }
    private fun sure(text: String, conf: Double = 0.95) = text.split(' ').map { Dictation.Word(it, conf) }

    @Test fun wordsFromVoskJson() {
        val json = """{"result":[{"conf":1.0,"end":1.2,"start":0.9,"word":"open"},{"conf":0.62,"end":1.5,"start":1.2,"word":"media"}],"text":"open media"}"""
        assertEquals(listOf(Dictation.Word("open", 1.0, 0.9, 1.2), Dictation.Word("media", 0.62, 1.2, 1.5)), Dictation.words(json))
        assertEquals(emptyList<Dictation.Word>(), Dictation.words("""{"text":""}"""))
        assertEquals(emptyList<Dictation.Word>(), Dictation.words(null))
    }

    @Test fun fastPathForAClearCommand() {
        assertTrue(Dictation.fastPath("open media", sure("open media"), "", parse))
        assertTrue(Dictation.fastPath("open media", sure("open media"), "open media", parse))
        assertTrue(Dictation.fastPath("whats my range", sure("whats my range"), "what's my", parse))  // B behind
    }

    @Test fun noFastPathWhenUnsure() {
        assertFalse(Dictation.fastPath("open media", sure("open media", 0.7), "", parse))       // low confidence
        assertFalse(Dictation.fastPath("find a fast charger [unk] [unk]", sure("find a fast charger"), "", parse))  // [unk]
        assertFalse(Dictation.fastPath("navigate to starbucks", sure("navigate to starbucks"), "", parse))  // NavigateElsewhere
        assertFalse(Dictation.fastPath("unlock the car", sure("unlock the car"), "", parse))      // car control
        assertFalse(Dictation.fastPath("banana", sure("banana"), "", parse))                     // Unknown
        assertFalse(Dictation.fastPath("open media", emptyList(), "", parse))                   // no word confidences
    }

    @Test fun noFastPathWhenDictationHeardAQuestion() {
        assertFalse(Dictation.fastPath("find a fast charger", sure("find a fast charger"),
            "find a fast charger on my way that has coffee", parse))
        assertFalse(Dictation.fastPath("open media", sure("open media"), "turn on the heated seats", parse))
        assertFalse(Dictation.fastPath("open media", sure("open media"), "unlock the doors", parse))
    }

    @Test fun routeAfterDictation() {
        assertEquals(Dictation.Route.Ask("find a fast charger on my way that has coffee"),
            Dictation.route("find a fast charger", "find a fast charger on my way that has coffee", parse))
        assertEquals(Dictation.Route.Ask("why is my range lower today"), Dictation.route("", "why is my range lower today", parse))
        assertEquals(Dictation.Route.Ask("will i make it to chicago with twenty percent left"),
            Dictation.route("", "will i make it to chicago with twenty percent left", parse))
        // car controls are refused locally, never asked
        val cc = Dictation.route("", "unlock the car and open the trunk", parse)
        assertTrue(cc is Dictation.Route.Command && parse((cc as Dictation.Route.Command).text) is VoiceIntent.CarControl)
        // a command only dictation caught runs locally
        assertEquals(Dictation.Route.Command("open media", Dictation.Source.DICTATION), Dictation.route("", "open media", parse))
        // noise and fragments never go to the copilot
        assertFalse(Dictation.route("", "the", parse) is Dictation.Route.Ask)
        assertFalse(Dictation.route("", "uh huh", parse) is Dictation.Route.Ask)
        assertFalse(Dictation.route("", "hey nova um the", parse) is Dictation.Route.Ask)
        assertEquals(4, Dictation.realWords("hey nova why is range low"))
        // dictation heard nothing: behave as without the copilot
        assertEquals(Dictation.Route.Command("open media", Dictation.Source.GRAMMAR), Dictation.route("open media", "", parse))
        assertEquals(Dictation.Route.Nothing, Dictation.route("", "", parse))
    }

    @Test fun questionShape() {
        assertFalse(Dictation.looksLikeQuestion("what's my range"))
        assertFalse(Dictation.looksLikeQuestion("find a fast charger"))
        assertTrue(Dictation.looksLikeQuestion("why is my range lower today"))
        assertTrue(Dictation.looksLikeQuestion("hey nova find a fast charger on my way that has coffee"))
    }

    @Test fun rtf() {
        assertEquals(0.5, Dictation.rtf(1000, 2000), 1e-9)
        assertFalse(Dictation.tooSlow(1500, 1000))       // too short to judge
        assertTrue(Dictation.tooSlow(4500, 4000))
        assertFalse(Dictation.tooSlow(2000, 4000))
    }

    @Test fun stateCarriesSourceAndAsk() {
        val s = VoiceMachine.next(VoiceState.Thinking, VoiceEvent.Recognized(" why ", Dictation.Source.DICTATION, ask = true))
        assertEquals(VoiceState.Result("why", Dictation.Source.DICTATION, true), s)
    }
}
