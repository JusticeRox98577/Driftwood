package org.oceanlive.nova.voice

import android.content.Context
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.AmbientLight
import org.oceanlive.nova.icc.AmbientLightRunner
import org.oceanlive.nova.icc.CampingMode
import org.oceanlive.nova.icc.VhalBridge

/**
 * "Car commands by voice", for a button of the car (CarButtons.Action.CAR_VOICE): the climate, the seats' heat, the vents and
 * the ambient lights, and nothing else. No app, page, music, route or copilot, whatever is heard. It listens for these words
 * only, on the car: the sound never leaves it, and its answers are spoken by the car's own voice.
 */
object CarVoice {
    /** What a car command is about. */
    sealed interface Command {
        data class Climate(val intent: VoiceIntent.Climate) : Command
        data class Ambient(val on: Boolean) : Command
        /** The lamps in the roof: they have switches of their own, and the head unit has no command for them. */
        data object Overhead : Command
        /** Another part of the car (locks, windows, headlights): not by voice. */
        data object Refused : Command
        data object Cancel : Command
        data object Other : Command
    }

    const val ONLY_CAR = "Car commands only: the climate, seats, vents and ambient lights."
    const val OVERHEAD = "I can't reach the overhead lights. They only work from their own buttons."
    const val PARK = "I can only turn the ambient lights off in Park."
    const val CAMPING = "Camping mode has the lights right now."
    const val LIGHTS_ON = "Ambient lights on."
    const val LIGHTS_OFF = "Ambient lights off."
    const val LIGHTS_NOT_SEEN = "I sent it, but the car doesn't show it."

    private val AMBIENT = listOf("ambient", "interior", "cabin", "inside", "mood")
    private val OVERHEAD_WORDS = listOf("overhead", "dome", "reading", "ceiling", "roof")
    private val LIGHT = setOf("light", "lights", "lighting", "lamp", "lamps")

    /** What the recogniser listens for: nothing but these. */
    fun vocabulary(): List<String> {
        val out = LinkedHashSet<String>()
        out += ClimateWords.COMMANDS; out += ClimateWords.STEMS; out += ClimateWords.NUMBERS
        for (w in AMBIENT + OVERHEAD_WORDS) for (l in listOf("light", "lights")) for (s in listOf("on", "off")) { out += "$w $l $s"; out += "turn $s the $w $l"; out += "turn the $w $l $s" }
        out += listOf("cancel", "never mind")
        return out.toList()
    }

    /** Pure: the car command in [text]. */
    fun parse(text: String): Command {
        val s = VoiceCommands.clean(text)
        val ws = s.split(' ').filter { it.isNotEmpty() }
        lights(ws)?.let { return it }
        ClimateWords.parse(s)?.let { return Command.Climate(it) }
        return when (VoiceCommands.parse(text)) {
            is VoiceIntent.Cancel -> Command.Cancel
            is VoiceIntent.CarControl -> Command.Refused
            else -> Command.Other
        }
    }

    /** One of the lamps by its name, with exactly one of on and off, and no "don't". */
    private fun lights(ws: List<String>): Command? {
        if (ws.none { it in LIGHT } || ws.any { it == "not" || it == "never" }) return null
        val on = "on" in ws; val off = "off" in ws
        if (on == off) return null
        return when {
            ws.any { it in OVERHEAD_WORDS } -> Command.Overhead
            ws.any { it in AMBIENT } -> Command.Ambient(on)
            else -> null
        }
    }

    /** Does it and returns the answer. Blocking. */
    fun run(context: Context, text: String): String = when (val c = parse(text)) {
        is Command.Climate -> VoiceActions.run(context, c.intent, speak = false)
        is Command.Ambient -> ambient(context, c.on)
        Command.Overhead -> OVERHEAD
        Command.Refused, Command.Other -> ONLY_CAR
        Command.Cancel -> VoiceReplies.CANCEL
    }

    private fun ambient(context: Context, on: Boolean): String {
        if (VhalBridge.demo()) return ClimatePlan.DEMO
        if (CampingMode.holdsAmbient) return CAMPING
        if (!on && !Driving.parked(Hub.state.value.vehicle)) return PARK
        if (!VhalBridge.available()) return ClimatePlan.NO_CAR
        val was = AmbientLightRunner.load(context)
        // saved first: left on, its keep-alive would switch the lights on again
        AmbientLightRunner.save(context, was.copy(on = on))
        val sent = if (on) VhalBridge.writeAmbient(was.brightness) else VhalBridge.writeAmbientOff()
        if (sent is VhalBridge.Result.Err) { AmbientLightRunner.save(context, was); return ClimatePlan.failed(sent.message) }
        Thread.sleep(AmbientLight.CONFIRM_DELAY_MS)
        val now = (VhalBridge.read(VhalBridge.WriteRules.AMBIENT_STATUS) as? VhalBridge.Result.Ok)?.value?.trim()?.toDoubleOrNull()?.toInt()
        AmbientLightRunner.refresh()
        return if (now == (if (on) 1 else 0)) { if (on) LIGHTS_ON else LIGHTS_OFF } else LIGHTS_NOT_SEEN
    }
}
