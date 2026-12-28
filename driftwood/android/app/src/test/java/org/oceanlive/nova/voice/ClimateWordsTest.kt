package org.oceanlive.nova.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.voice.ClimateAction.*
import org.oceanlive.nova.voice.VoiceIntent.Climate

/** What a driver may say to the climate, and what sounds like it and isn't. */
class ClimateWordsTest {
    private fun p(text: String) = VoiceCommands.parse(text, listOf("Spotify", "Waze"))
    private fun all(want: VoiceIntent, vararg texts: String) { for (t in texts) assertEquals("\"$t\"", want, p(t)) }

    @Test fun numbers() {
        fun n(s: String) = ClimateWords.number(s.split(' '))
        for (i in 0..99) assertEquals(ClimateWords.spoken(i), i.toDouble(), n("set it to " + ClimateWords.spoken(i))!!, 0.0)
        assertEquals(21.5, n("twenty one point five")!!, 0.0); assertEquals(21.5, n("21 and a half")!!, 0.0); assertEquals(22.0, n("22 point 0")!!, 0.0)
        // the ends of words that sound like numbers
        assertEquals(72.0, n("seventy to")!!, 0.0); assertEquals(2.0, n("fan to to")!!, 0.0); assertEquals(2.0, n("fan to")!!, 0.0); assertEquals(3.0, n("fan two three")!!, 0.0)
        assertEquals(64.0, n("sixty for")!!, 0.0)
        // it broke off, or there are two: nobody knows which
        assertNull(n("set the fan to")); assertNull(n("from seventy to seventy two")); assertNull(n("set it"))
    }

    @Test fun temperature() {
        all(Climate(TEMPERATURE, 70.0), "set it to 70", "set it to seventy", "make it 70", "set the temperature to 70", "temperature seventy", "70 degrees", "set the ac to 70", "set the heat to 70",
            "hey nova could you set it to 70 degrees please", "turn the heat up to 70", "set climate to 70 degrees", "turn it up to seventy")
        all(Climate(TEMPERATURE, 21.0), "set it to 21", "twenty one degrees", "set climate to 21 degrees", "set the temperature to twenty one")
        all(Climate(TEMPERATURE, 21.5), "set it to 21.5", "set it to twenty one point five", "make it twenty one and a half degrees")
        all(Climate(TEMPERATURE, 72.0, ClimateSide.PASSENGER), "set the passenger side to 72 degrees", "set the temperature to seventy two for the passenger")
        all(Climate(TEMPERATURE, 68.0, ClimateSide.BOTH), "set it to 68 on both sides", "set it to 68 for everyone")
        // a number the car can't take is still about the temperature: the answer says what it can (ClimatePlan)
        all(Climate(TEMPERATURE, 100.0), "set the temperature to 100")
        all(Climate(WARMER), "warmer", "make it warmer", "i'm cold", "it's too cold", "turn up the heat", "temperature up", "it's cold in here", "turn on the heat", "warm it up", "raise the temperature")
        all(Climate(COOLER), "cooler", "make it cooler", "i'm hot", "it's too hot in here", "turn down the heat", "temperature down", "lower the temperature", "it is warm in here")
        all(Climate(WARMER, 2.0), "two degrees warmer", "warmer by two", "make it 2 degrees warmer"); all(Climate(COOLER, 3.0), "three degrees cooler")
        all(Climate(WARMER, 1.0), "a bit warmer", "make it a little warmer")
        all(Climate(COOLER, null, ClimateSide.PASSENGER), "cooler for the passenger")
    }

    @Test fun fanAirAndSwitches() {
        all(Climate(FAN, 3.0), "fan to three", "fan 3", "set the fan to 3", "fan speed three", "fan two three", "turn the fan down to three")
        all(Climate(FAN, 7.0), "fan to maximum", "full fan"); all(Climate(FAN, 1.0), "fan to minimum", "lowest fan"); all(Climate(FAN, 4.0), "fan to medium")
        all(Climate(FAN_UP), "fan up", "turn the fan up", "more air", "make the fan faster"); all(Climate(FAN_DOWN), "fan down", "turn the fan down", "less air", "quieter fan")
        all(Climate(FAN, 0.0), "turn the fan off", "fan off"); all(Climate(FAN), "turn the fan on")
        all(Climate(AC, 1.0), "a/c on", "ac on", "turn on the ac", "turn on the air conditioning", "turn the a c on"); all(Climate(AC, 0.0), "ac off", "turn off the air conditioning")
        all(Climate(AUTO, 1.0), "climate on auto", "auto on", "set the climate to auto"); all(Climate(AUTO, 0.0), "climate auto off", "turn off auto")
        all(Climate(RECIRC, 1.0), "recirculation on", "recirculate the air", "turn on recirculation"); all(Climate(RECIRC, 0.0), "recirculation off", "fresh air")
        all(Climate(FRONT_DEFROST, 1.0), "defrost", "defrost the front", "defrost the windshield", "front defrost on", "defog the windows", "clear the windshield"); all(Climate(FRONT_DEFROST, 0.0), "defrost off", "turn off the front defrost")
        all(Climate(REAR_DEFROST, 1.0), "defrost the back", "rear defrost on", "defrost the rear window"); all(Climate(REAR_DEFROST, 0.0), "rear defrost off")
        all(Climate(WARM_ME_UP, 1.0), "warm me up", "warm us up please", "start warming me up"); all(Climate(WARM_ME_UP, 0.0), "stop warming me up", "turn off warm me up"); all(Climate(WARMER, 1.0), "warm me up a bit")
        all(Climate(CLEAR_WINDOWS, 1.0), "clear the windows", "clear all the windows", "clear the glass"); all(Climate(CLEAR_WINDOWS, 0.0), "stop clearing the windows")
        all(Climate(REAR_DEFROST, 1.0), "clear the rear window", "clear the back windows")
        all(Climate(MAX_AC, 1.0), "max ac", "cool me down", "max a c on"); all(Climate(MAX_AC, 0.0), "max ac off")
        all(Climate(POWER, 0.0), "climate off", "turn off the climate", "turn the heat off"); all(Climate(POWER, 1.0), "turn on climate")
        all(Climate(AIR, 1.0), "air to my face"); all(Climate(AIR, 2.0), "air to my face and feet"); all(Climate(AIR, 3.0), "air to my feet", "warm my feet", "point the vents at my feet")
        all(Climate(AIR, 5.0), "air to the windshield"); all(Climate(AIR, 4.0), "air to the feet and windshield")
    }

    @Test fun seatsWheelAndVents() {
        all(Climate(SEAT, 3.0), "warm up my seat", "heat my seat", "turn on my seat heat", "seat heating on", "seat heat to high")
        all(Climate(SEAT, 1.0), "seat heat to low", "warm my seat a little", "seat heat one"); all(Climate(SEAT, 2.0), "seat heat to medium", "set my seat to two")
        all(Climate(SEAT, 0.0), "seat heat off", "turn off my seat heat", "stop heating my seat")
        all(Climate(SEAT, 3.0, ClimateSide.PASSENGER), "warm up the passenger seat", "heat her seat"); all(Climate(SEAT, 3.0, ClimateSide.BOTH), "heat both seats", "turn on the heated seats")
        all(Climate(WHEEL_HEAT, 1.0), "heat the steering wheel", "steering wheel heat on"); all(Climate(WHEEL_HEAT, 0.0), "steering wheel heat off")
        all(Climate(VENTS_AT), "point the vents at me", "aim the vents at my face", "blow the air at me", "point the middle vents at me")
        all(Climate(VENTS_AT, null, ClimateSide.PASSENGER), "point the vents at the passenger"); all(Climate(VENTS_AT, null, ClimateSide.BOTH), "point the vents at us")
        all(Climate(VENTS_AWAY), "point the vents away from me"); all(Climate(VENTS_CENTER, null, ClimateSide.BOTH), "center the vents", "open the vents")
        all(Climate(VENTS_CLOSE, null, ClimateSide.BOTH), "close the vents"); all(Climate(VENTS_CLOSE, null, ClimateSide.DRIVER), "close my vents")
    }

    /** What sounds like the climate and must not change it. */
    @Test fun nearMisses() {
        for (t in listOf("is it too hot for the battery", "how hot is it in here", "why is the ac so loud", "is the seat heat on", "what is the fan speed", "should i turn on the ac", "does the ac use a lot of battery",
                "don't turn on the ac", "do not make it warmer", "never mind the heat", "how cold is it outside", "it's cold outside", "what's the outside temperature", "is it warm in chicago"))
            assertFalse("\"$t\" -> ${p(t)}", p(t) is Climate)
        for (t in listOf("set it to 80 percent", "set the charge limit to 80", "set cruise to 70", "set the speed to seventy", "set it to 65 miles per hour", "set a timer for 20 minutes", "set the brightness to 70",
                "play hot in here", "play something cooler", "take me to cold spring", "take me to 70 main street", "turn to channel 70", "change it to 89.5 fm", "find a cooler", "cool", "hot", "seventy", "set it to twelve", "from seventy to seventy two degrees"))
            assertFalse("\"$t\" -> ${p(t)}", p(t) is Climate)
    }

    /** The rest of the car stays out of reach, whatever stands beside it. */
    @Test fun refusedStaysRefused() {
        for (t in listOf("lock the car", "unlock the doors", "open the trunk", "open the frunk", "roll down the windows", "open the window", "close the windows", "open the sunroof", "turn on the lights", "turn off the headlights",
                "start the wipers", "honk the horn", "fold the mirrors", "turn on the hazards", "precondition the cabin", "unlock the car and turn on the ac",
                "cool my seat", "turn on seat cooling", "heat the rear seats", "move my seat back", "put my seat forward", "move the steering wheel up"))
            assertTrue("\"$t\" -> ${p(t)}", p(t) is VoiceIntent.CarControl || p(t) is VoiceIntent.Unknown)
        for (t in listOf("lock the car", "unlock the doors", "open the trunk", "roll down the windows", "honk the horn", "cool my seat", "heat the rear seats")) assertTrue(t, p(t) is VoiceIntent.CarControl)
    }

    @Test fun volume() {
        all(VoiceIntent.Media(MediaAction.VOLUME, 12), "volume 12", "volume twelve", "set the volume to 12", "turn the volume down to twelve", "turn it down to 12", "volume two twelve")
        all(VoiceIntent.Media(MediaAction.VOLUME, 20), "turn it up to 20", "volume to twenty")
        all(VoiceIntent.Media(MediaAction.VOLUME, 90), "volume 90")           // the answer says how far it goes
        all(VoiceIntent.Media(MediaAction.VOLUME_UP), "volume up", "turn it up", "turn the volume up two"); all(VoiceIntent.Media(MediaAction.VOLUME_DOWN), "volume down")
        all(VoiceIntent.Media(MediaAction.MUTE), "mute", "mute the sound", "speakers off"); all(VoiceIntent.Media(MediaAction.UNMUTE), "unmute", "speakers on", "turn the sound back on")
        assertTrue("an unfinished one does nothing", p("volume") is VoiceIntent.Unknown)
        assertEquals(VoiceIntent.Navigation(NavAction.MUTE), p("mute the directions"))
    }

    /** The microphone's small grammar has the words: every command, every number, and what they are put together from. */
    @Test fun whatTheMicrophoneListensFor() {
        val v = VoiceCommands.vocabulary(places = listOf("Mom's", "Gym")).toSet()
        for (ph in ClimateWords.COMMANDS) assertTrue(ph, VoiceCommands.parse(ph).let { it is Climate || it is VoiceIntent.Media })
        for (w in ClimateWords.STEMS + ClimateWords.NUMBERS + listOf("take me to gym", "go to mom's")) assertTrue(w, w in v)
        for (n in (1..32) + (64..90)) for (w in ClimateWords.spoken(n).split(' ')) assertTrue(w, w in ClimateWords.NUMBERS)
        for (n in listOf(64, 70, 72, 90)) for (stem in listOf("set it to", "set the temperature to")) assertEquals(Climate(TEMPERATURE, n.toDouble()), VoiceCommands.parse("$stem ${ClimateWords.spoken(n)}"))
        for (n in 1..25) assertEquals(VoiceIntent.Media(MediaAction.VOLUME, n), VoiceCommands.parse("volume ${ClimateWords.spoken(n)}"))
        for (n in 1..7) assertEquals(Climate(FAN, n.toDouble()), VoiceCommands.parse("fan to ${ClimateWords.spoken(n)}"))
    }

    /** Understood on the car: with the copilot on, a climate command is never asked there, however long it is. */
    @Test fun neverForTheCopilot() {
        val parse = { t: String -> VoiceCommands.parse(t) }
        for (t in listOf("set the temperature to seventy two for the passenger and me please now", "warm up my seat", "unlock the doors"))
            assertEquals(t, Dictation.Route.Command(VoiceGrammar.clean(t), Dictation.Source.DICTATION), Dictation.route("", t, parse))
        assertTrue(Dictation.fastPath("fan to three", "fan to three".split(' ').map { Dictation.Word(it, .95) }, "", parse))
    }
}
