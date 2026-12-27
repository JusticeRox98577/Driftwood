package org.oceanlive.nova.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.CarButtons
import org.oceanlive.nova.voice.CarVoice.Command
import java.io.File

/** The button for car commands does car commands, and nothing else. */
class CarVoiceTest {
    @Test fun lights() {
        for (t in listOf("ambient lights off", "turn off the ambient lights", "turn the interior lights off", "please turn off the cabin lights")) assertEquals(t, Command.Ambient(false), CarVoice.parse(t))
        for (t in listOf("ambient lights on", "turn on the ambient light", "turn the mood lights on")) assertEquals(t, Command.Ambient(true), CarVoice.parse(t))
        for (t in listOf("overhead lights off", "turn off the overhead lights", "turn the reading light on", "dome light off")) assertEquals(t, Command.Overhead, CarVoice.parse(t))
        // the headlights, and nothing said clearly, are never the ambient lights
        for (t in listOf("turn off the headlights", "turn off the lights", "lights off", "don't turn off the ambient lights", "ambient lights", "ambient lights on off"))
            assertFalse(t, CarVoice.parse(t).let { it is Command.Ambient || it is Command.Climate })
    }

    @Test fun theClimate() {
        assertEquals(ClimateAction.TEMPERATURE, (CarVoice.parse("set the temperature to seventy") as Command.Climate).intent.action)
        assertEquals(ClimateAction.WARMER, (CarVoice.parse("warmer") as Command.Climate).intent.action)
        assertEquals(Command.Cancel, CarVoice.parse("never mind"))
    }

    @Test fun nothingElse() {
        for (t in listOf("open spotify", "go home", "play music", "next song", "find a charger", "take me to work", "volume up", "help", "battery", "what is the weather", "", "open the map"))
            assertEquals(t, Command.Other, CarVoice.parse(t))
        for (t in listOf("unlock the doors", "roll down the windows", "open the trunk")) assertEquals(t, Command.Refused, CarVoice.parse(t))
    }

    /** All it listens for is a car command (or part of one): no app, page, place or question. */
    @Test fun itListensForNothingElse() {
        val words = CarVoice.vocabulary()
        assertTrue("overhead lights off" in words && "turn off the ambient lights" in words)
        for (no in listOf("spotify", "map", "charger", "music", "navigate", "copilot", "weather")) assertTrue(no, words.none { no in it })
        for (w in words) assertTrue(w, VoiceCommands.parse(w).let { it !is VoiceIntent.OpenTab && it !is VoiceIntent.OpenApp && it !is VoiceIntent.GoTo && it !is VoiceIntent.AskCopilot })
    }

    @Test fun theSoundStaysInTheCar() {
        val src = File("src/main/java/org/oceanlive/nova")
        val engine = File(src, "voice/VoiceEngine.kt").readText()
        assertTrue("val copilot = !carOnly && runCatching {" in engine)                 // no copy of the sound, so nothing to send
        val panel = File(src, "ui/VoiceOverlay.kt").readText()
        assertTrue("VoiceEngine.start(c, phrases, carOnly)" in panel)
        val branch = panel.substringAfter("if (p.carOnly) {").substringBefore("return@launch")
        assertTrue("CarVoice.run(" in branch && "VoiceTts.sayNav(" in branch); assertFalse("VoiceActions" in branch); assertFalse("VoiceTts.say(" in branch)
        assertFalse(CarButtons.Action.CAR_VOICE.repeats); assertTrue(CarButtons.Action.CAR_VOICE in CarButtons.PUSH_CHOICES)
    }
}
