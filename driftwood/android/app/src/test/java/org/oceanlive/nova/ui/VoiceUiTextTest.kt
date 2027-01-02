package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.voice.VoiceState

class VoiceUiTextTest {
    @Test fun listeningShowsPartialOrPrompt() {
        val empty = VoiceUiText.lines(VoiceState.Listening(.2f, ""), null, null)
        assertEquals("Listening…", empty.title)
        assertEquals(VoiceUiText.Tone.LISTENING, empty.tone)
        val partial = VoiceUiText.lines(VoiceState.Listening(.2f, "open med"), null, null)
        assertEquals("Open med", partial.title)
        assertEquals("", partial.body)
    }

    @Test fun replyWinsOverState() {
        val l = VoiceUiText.lines(VoiceState.Idle, "what's my range", "You have 186 miles of range.")
        assertEquals("You have 186 miles of range.", l.title)
        assertEquals("“What's my range”", l.body)
        assertEquals(VoiceUiText.Tone.GOOD, l.tone)
    }

    @Test fun problems() {
        assertEquals(VoiceUiText.Tone.PROBLEM, VoiceUiText.lines(VoiceState.Error("I didn't hear anything."), null, null).tone)
        assertTrue(VoiceUiText.lines(VoiceState.NeedsModel(40), null, null).body.contains("40 MB"))
        assertTrue(VoiceUiText.lines(VoiceState.NeedsPermission, null, null).body.contains("Grant it"))
        assertFalse(VoiceUiText.lines(VoiceState.NeedsPermission, null, null).body.contains("pm grant"))
        assertEquals(VoiceUiText.Tone.PROBLEM, VoiceUiText.lines(VoiceState.Idle, null, null, problem = VoiceUiText.NOT_STARTED).tone)
        assertTrue(VoiceUiText.offersSettings(VoiceState.NeedsModel(40), null))
        assertFalse(VoiceUiText.offersSettings(VoiceState.Idle, null))
        assertTrue(VoiceUiText.closesBySelf(VoiceState.Error("x")))
        assertFalse(VoiceUiText.closesBySelf(VoiceState.Listening(0f, "")))
        assertFalse(VoiceUiText.closesBySelf(VoiceState.Thinking))
    }

    @Test fun startingAndIdle() {
        // the mic isn't open while starting: no "Listening" yet
        assertEquals("One moment…", VoiceUiText.lines(VoiceState.Idle, null, null, starting = true).title)
        assertEquals(VoiceUiText.TAP_TO_FINISH, VoiceUiText.hint(VoiceState.Listening(0f, ""), null))
        assertEquals(VoiceUiText.TAP_TO_CLOSE, VoiceUiText.hint(VoiceState.Idle, "Okay."))
        assertEquals("Tap the mic to talk", VoiceUiText.lines(VoiceState.Idle, null, null).title)
        assertEquals("One moment…", VoiceUiText.lines(VoiceState.Thinking, null, null).title)
    }

    @Test fun replyTimes() {
        assertEquals(2_000L, VoiceUiText.replyMs("Okay."))
        assertEquals(3_000L, VoiceUiText.replyMs("Opening Battery now."))
        val long = VoiceUiText.replyMs("You can say: open media or settings, open an app by name, play, pause, next, louder, find a fast charger, " +
            "navigate to the nearest charger, what's my battery, how much range, how's my 12 volt battery, or what's the outside temperature.")
        assertEquals(9_000L, long)
        val mid = VoiceUiText.replyMs("The nearest fast charger is 3 miles away. Opening directions.")
        assertTrue(mid in 3_001L..8_999L)
    }

    @Test fun modelButton() {
        assertEquals("Download voice model (40 MB)", VoiceUiText.modelButton(VoiceState.NeedsModel(40), 40, false))
        assertEquals("Resume download (12 of 40 MB)", VoiceUiText.modelButton(VoiceState.NeedsModel(40), 40, false, 12))
        assertEquals("Downloading… 55%", VoiceUiText.modelButton(VoiceState.Downloading(55), 40, false))
        assertEquals("Delete voice model", VoiceUiText.modelButton(VoiceState.Idle, 40, true))
    }

    @Test fun micLevelAndQuote() {
        assertEquals("No sound at all", VoiceUiText.micLevel(-120f))
        assertEquals("Loudest -18 dB", VoiceUiText.micLevel(-18.4f))
        assertEquals("“Play”", VoiceUiText.quote(" play "))
    }

    /** The note beside the copilot switch names what its tools send (CopilotCarAndroid.carStatus, battery12v, trips). */
    @Test fun copilotNoteNamesCarReadingsAndTrips() {
        for (w in listOf("battery", "range", "gear", "speed", "12 V", "trips and charging history", "start times", "distances", "charge levels", "charging cost"))
            assertTrue(w, CopilotText.PRIVACY.contains(w))
    }

    @Test fun copilotHintsAndPrivacy() {
        assertEquals(VoiceUiText.TAP_TO_CANCEL, VoiceUiText.hint(VoiceState.Idle, null, copilotThinking = true))
        assertEquals(VoiceUiText.TAP_TO_ANSWER, VoiceUiText.hint(VoiceState.Idle, "Which charger, the first or the second?", followUpOpen = true))
        assertEquals(VoiceUiText.TAP_TO_CLOSE, VoiceUiText.hint(VoiceState.Idle, "You'll arrive with 24 %.", followUpOpen = true))
        assertEquals(VoiceUiText.PRIVACY, VoiceUiText.privacy(false))
        assertTrue(VoiceUiText.privacy(true).contains("copilot"))
        // the natural voice sends reply text only: the line says so
        assertEquals(VoiceUiText.PRIVACY_SPOKEN, VoiceUiText.privacy(false, naturalVoice = true))
        assertTrue(VoiceUiText.privacy(true, naturalVoice = true).contains("copilot"))
        assertTrue(VoiceUiText.wakeStatus(voiceOn = true, modelReady = true, armed = true).contains("Hey Nova"))
        assertTrue(VoiceUiText.wakeStatus(voiceOn = true, modelReady = true, armed = false, phone = true).contains("CarPlay"))
        assertTrue(VoiceUiText.naturalVoiceSub(false).contains("copilot switched on and signed in"))
        assertTrue(VoiceUiText.replyMs("You can reach the Electrify America at Plaza in about 12 minutes; it has a cafe.", copilot = true) >=
            VoiceUiText.replyMs("You can reach the Electrify America at Plaza in about 12 minutes; it has a cafe."))
    }
    @Test fun saysWhatIsSent() {
        val both = VoiceUiText.privacy(true, naturalVoice = true)            // the copilot and spoken replies: both are named
        assertTrue(both.contains(VoiceUiText.PRIVACY_COPILOT)); assertTrue(both.contains(VoiceUiText.PRIVACY_REPLIES))
        assertTrue(VoiceUiText.wakeSub(copilotReady = false).contains("nothing it hears is sent"))
        assertFalse(VoiceUiText.wakeSub(copilotReady = true).contains("nothing it hears is sent"))
        assertTrue(VoiceUiText.wakeSub(copilotReady = true).contains("sent as audio"))
        assertTrue(VoiceUiText.commandsSub(wake = false).contains("Nothing listens until you tap"))
        assertFalse(VoiceUiText.commandsSub(wake = true).contains("Nothing listens"))
    }
    @Test fun wakePhraseTextSaysWhatHappensAfterIt() {
        for (ready in listOf(false, true)) assertFalse(VoiceUiText.wakeSub(ready).contains("Nothing is sent anywhere"))
        assertTrue(VoiceUiText.wakeSub(copilotReady = true).contains("Ocean Live"))
    }
}
