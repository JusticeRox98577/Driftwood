package org.oceanlive.nova.voice

import org.oceanlive.nova.icc.CarButtons
import org.oceanlive.nova.icc.ClimateActions
import org.oceanlive.nova.icc.ClimateControl
import org.oceanlive.nova.icc.ClimateControl.Control
import org.oceanlive.nova.icc.ClimatePages
import org.oceanlive.nova.icc.ClimateProgram
import org.oceanlive.nova.icc.ClimatePrograms
import org.oceanlive.nova.icc.LiveCatalog
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.icc.StockClimate.Vent
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.VhalProps
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * A climate command by voice: the climate is read once, right then, [ClimatePlan] says what goes out and what is
 * answered, and it goes out the way the climate page's own keys do (icc/ClimateActions.kt, icc/StockClimate.kt). Turning
 * the whole climate on or off is refused in a car that doesn't report it (StockClimate.offers), and only said to be done
 * once the car's reading shows it. Blocks: on VoiceActions' background thread.
 */
object ClimateByVoice {
    /** The longest the car may take for all of it; four vents need about two seconds. */
    private const val WAIT_MS = 6_000L
    /** The climate's switch is looked at afterwards, up to StockClimate.followMostMs, and what that showed is the answer. */
    private const val POWER_MS = 9_000L
    /** A program waits until the car shows its windshield defrost. */
    private const val PROGRAM_MS = 15_000L

    private val TOGGLES = listOf(Control.AC, Control.AUTO, Control.RECIRC, Control.FRONT_DEFROST, Control.REAR_DEFROST, Control.WHEEL_HEAT)
    private const val LINKED = "FISKER_BUS1_ECC_SYNCSTS"
    private val PROPS = TOGGLES.map { LiveCatalog.CLIMATE_STATUS.getValue(it) } +
        listOf(LiveCatalog.FAN, ClimateControl.Temp.DRIVER.status, ClimateControl.Temp.PASSENGER.status, LINKED, ClimateControl.AIRFLOW_DRIVER_STATUS)

    /** Does [c] and returns the answer. [fahrenheit]: the car's unit; [rhd]: the driver sits on the right. */
    fun run(c: VoiceIntent.Climate, fahrenheit: Boolean, rhd: Boolean): String {
        if (VhalBridge.demo()) return ClimatePlan.DEMO
        if (!VhalBridge.available()) return ClimatePlan.NO_CAR
        val plan = ClimatePlan.of(c, read(), fahrenheit, rhd, power = StockClimate.offers.value.power, maxOn = ClimateActions.maxAc.value.engaged,
            running = ClimatePrograms.running)
        for (step in plan.steps) {
            val r = send(step)
            if (step is ClimatePlan.Step.Program) return ClimatePlan.program(r, plan.say)
            if (r is VhalBridge.Result.Err) return ClimatePlan.failed(r.message)
        }
        if (plan.steps.isNotEmpty()) StockClimate.soon()
        return plan.say
    }

    private fun read(): ClimatePlan.Now {
        val got = VhalBridge.readBatch(PROPS.map { VhalProps.byName.getValue(it) }).map { (it as? VhalBridge.Result.Ok)?.value }
        fun at(i: Int) = got.getOrNull(TOGGLES.size + i)
        return ClimatePlan.Now(TOGGLES.withIndex().mapNotNull { (i, c) -> ClimatePages.isOn(c, got.getOrNull(i))?.let { c to it } }.toMap(),
            fan = ClimatePages.intOf(at(0), 0..7), driverC = ClimatePages.tempOf(at(1)), passengerC = ClimatePages.tempOf(at(2)),
            linked = ClimatePages.intOf(at(3), 0..255)?.let { it == 1 }, airflow = ClimatePages.intOf(at(4), 0..5))
    }

    /** One step, waited for: the answer says what was done, so it has to be. */
    private fun send(s: ClimatePlan.Step): VhalBridge.Result {
        val q = ArrayBlockingQueue<VhalBridge.Result>(1)
        val done: (VhalBridge.Result) -> Unit = { q.offer(it) }
        when (s) {
            is ClimatePlan.Step.Press -> if (s.control == Control.FRONT_DEFROST) ClimateActions.frontDefrost(s.was, done) else ClimateActions.send(s.control, 1, done)
            is ClimatePlan.Step.Fan -> ClimateActions.send(Control.FAN, s.level, done)
            is ClimatePlan.Step.Temp -> ClimateActions.setTemp(s.t, s.celsius, done)
            is ClimatePlan.Step.Seat -> StockClimate.frontSeat(s.driver, s.level, done)
            is ClimatePlan.Step.Air -> StockClimate.airflow(s.mode, done)
            is ClimatePlan.Step.Point -> StockClimate.vent(s.vent, s.x, s.y, done)
            is ClimatePlan.Step.Close -> StockClimate.closeVent(s.vent, done)
            is ClimatePlan.Step.Power -> StockClimate.power(s.on, done)
            is ClimatePlan.Step.Program -> {
                ClimatePrograms.press(s.kind, s.on) { ok, words -> done(if (ok) VhalBridge.Result.Ok(words) else VhalBridge.Result.Err(words)) }
                return q.poll(PROGRAM_MS, TimeUnit.MILLISECONDS) ?: VhalBridge.Result.Err(VhalBridge.NO_REPLY)
            }
            ClimatePlan.Step.MaxAc -> {
                val was = ClimateActions.maxAc.value.engaged
                ClimateActions.pressMaxAc { note -> done(if (ClimateActions.maxAc.value.engaged != was) VhalBridge.Result.Ok(null) else VhalBridge.Result.Err(note)) }
            }
        }
        return q.poll(if (s is ClimatePlan.Step.Power) POWER_MS else WAIT_MS, TimeUnit.MILLISECONDS) ?: VhalBridge.Result.Err(VhalBridge.NO_REPLY)
    }
}

/**
 * What a climate command does and what is answered, from the climate as it was read just before. Pure (ClimatePlanTest).
 * Nothing that wasn't read is guessed: a key that switches back and forth is only pressed when its state is known and
 * the other one was asked for, and "warmer" needs a temperature to start from.
 */
object ClimatePlan {
    /** Read just before the command; what isn't in it wasn't read. */
    data class Now(val on: Map<Control, Boolean> = emptyMap(), val fan: Int? = null, val driverC: Double? = null, val passengerC: Double? = null,
        val linked: Boolean? = null, val airflow: Int? = null)

    sealed interface Step {
        /** A key that switches back and forth, pressed once; it was [was]. */
        data class Press(val control: Control, val was: Boolean) : Step
        data class Fan(val level: Int) : Step
        data class Temp(val t: ClimateControl.Temp, val celsius: Double) : Step
        data class Seat(val driver: Boolean, val level: Int) : Step
        data class Air(val mode: Int) : Step
        data class Point(val vent: Vent, val x: Int, val y: Int) : Step
        data class Close(val vent: Vent) : Step
        data class Power(val on: Boolean) : Step
        data object MaxAc : Step
        /** Starts it ([on]), or ends it. */
        data class Program(val kind: ClimateProgram.Kind, val on: Boolean) : Step
    }

    /** [steps], in order, then [say]; without steps only the words. */
    data class Plan(val steps: List<Step>, val say: String)

    const val NO_CAR = "I can't reach the car's climate right now."
    const val DEMO = "This is the demo car: nothing was changed."
    const val NOT_READ = "I couldn't read the climate, so I left it as it is."
    const val NO_POWER = "I can't switch the whole climate in this car. I can turn the A/C on or off."
    const val NOT_SHOWN = "I sent it, but the car doesn't show it. Look at the climate before you ask again."
    const val SWITCHED_OFF = "Climate by voice is off. Turn it on in Settings, Voice."

    /** Pure: the words for a command the car, or its bridge, didn't take. */
    fun failed(message: String): String = when {
        message == VhalBridge.NOT_AVAILABLE || message == VhalBridge.NO_REPLY -> "The car didn't answer. Look at the climate before you ask again."
        "saving its battery" in message -> "Not now: the car is saving its battery."
        VhalBridge.FLASHING in message -> "Not now: the car is installing a software update."
        "not read" in message -> NOT_READ
        message == StockClimate.NOT_FOLLOWED || message == StockClimate.NOT_SAID -> NOT_SHOWN
        else -> "That didn't work. Look at the climate before you ask again."
    }

    /** Pure: the answer to a program that was started or ended: what it says itself when it had a reason not to. */
    fun program(r: VhalBridge.Result, say: String): String = when {
        r is VhalBridge.Result.Ok -> if (r.value.orEmpty().startsWith("The climate is off")) "${r.value}." else say
        r is VhalBridge.Result.Err && (r.message.endsWith("already") || r.message.startsWith("The climate is off")) -> "${r.message}."
        else -> failed((r as VhalBridge.Result.Err).message)
    }

    /** [running]: the one that runs now. While the climate is off (its fan stands) it does nothing, so asked for again it starts anew. */
    private fun program(k: ClimateProgram.Kind, c: VoiceIntent.Climate, now: Now, running: ClimateProgram.State?): Plan {
        val on = c.value != 0.0
        val runs = running?.kind == k
        return when {
            on && runs && now.fan != 0 -> said(if (k == ClimateProgram.Kind.WARM) "I'm warming you up already." else "I'm clearing the windows already.")
            !on && !runs -> said("That isn't running.")
            on -> Plan(listOf(Step.Program(k, true)), (if (k == ClimateProgram.Kind.WARM) "Warming you up" else "Clearing the windows") + " for ten minutes. Then your climate comes back.")
            else -> Plan(listOf(Step.Program(k, false)), "Your climate is back.")
        }
    }

    fun of(c: VoiceIntent.Climate, now: Now, fahrenheit: Boolean, rhd: Boolean, power: Boolean, maxOn: Boolean, running: ClimateProgram.State? = null): Plan = when (c.action) {
        ClimateAction.WARM_ME_UP -> program(ClimateProgram.Kind.WARM, c, now, running)
        ClimateAction.CLEAR_WINDOWS -> program(ClimateProgram.Kind.CLEAR, c, now, running)
        ClimateAction.TEMPERATURE -> temperature(c, now)
        ClimateAction.WARMER -> step(c, now, fahrenheit, +1)
        ClimateAction.COOLER -> step(c, now, fahrenheit, -1)
        ClimateAction.FAN -> fan(c.value, now)
        ClimateAction.FAN_UP -> fanStep(now, +1)
        ClimateAction.FAN_DOWN -> fanStep(now, -1)
        ClimateAction.AC -> toggle(Control.AC, c, now, "The A/C")
        ClimateAction.AUTO -> toggle(Control.AUTO, c, now, "Auto")
        ClimateAction.RECIRC -> toggle(Control.RECIRC, c, now, "Recirculation")
        ClimateAction.FRONT_DEFROST -> toggle(Control.FRONT_DEFROST, c, now, "The windshield defrost")
        ClimateAction.REAR_DEFROST -> toggle(Control.REAR_DEFROST, c, now, "The rear defrost")
        ClimateAction.WHEEL_HEAT -> toggle(Control.WHEEL_HEAT, c, now, "The steering wheel heat")
        ClimateAction.MAX_AC -> (c.value != 0.0).let { on -> if (on == maxOn) said("MAX A/C is ${word(on)} already.") else Plan(listOf(Step.MaxAc), if (on) "MAX A/C is on." else "MAX A/C is off, your climate is back.") }
        ClimateAction.POWER -> (c.value != 0.0).let { on -> if (!power) said(NO_POWER) else Plan(listOf(Step.Power(on)), "The climate is ${word(on)}.") }
        ClimateAction.SEAT -> seat(c)
        ClimateAction.AIR -> c.value?.toInt()?.takeIf { it in Control.AIRFLOW.values }?.let { m -> Plan(listOf(Step.Air(m)), "Air to the ${AIR.getValue(m)}.") } ?: said(NOT_READ)
        ClimateAction.VENTS_AT -> vents(c.side, rhd, ::at).let { Plan(it, "The vents are moved toward ${when (c.side) { ClimateSide.DRIVER -> "you"; ClimateSide.PASSENGER -> "the passenger"; ClimateSide.BOTH -> "you both" }}." + elsewhere(now)) }
        ClimateAction.VENTS_AWAY -> Plan(vents(c.side, rhd, ::away), "The vents are turned away from ${when (c.side) { ClimateSide.DRIVER -> "you"; ClimateSide.PASSENGER -> "the passenger"; ClimateSide.BOTH -> "you both" }}.")
        ClimateAction.VENTS_CENTER -> Plan(vents(c.side, rhd) { v, _ -> Step.Point(v, 0, 0) }, "The vents point straight ahead." + elsewhere(now))
        ClimateAction.VENTS_CLOSE -> Plan(vents(c.side, rhd) { v, _ -> Step.Close(v) }, "The vents are closed.")
    }

    private fun said(words: String) = Plan(emptyList(), words)
    private fun word(on: Boolean) = if (on) "on" else "off"

    // ---- keys that switch back and forth ----

    private fun toggle(k: Control, c: VoiceIntent.Climate, now: Now, name: String): Plan {
        val want = c.value != 0.0
        val was = now.on[k] ?: return said(NOT_READ)
        return if (was == want) said("$name is ${word(want)} already.") else Plan(listOf(Step.Press(k, was)), "$name is ${word(want)}.")
    }

    // ---- the temperature ----

    /** From here up a number is Fahrenheit: the car's own range is 18 to 32 °C, 64 to 90 °F. */
    private const val FAHRENHEIT_FROM = 40.0

    /** Pure: the degrees said as what the car takes: °C on the half degree; null outside its range. */
    internal fun celsius(said: Double): Double? {
        val f = said >= FAHRENHEIT_FROM
        // judged as it was said: 64 °F is a little under 18 °C, and the car's 18 shows as 64
        if (if (f) said !in 64.0..90.0 else said !in ClimateControl.TEMP_MIN..ClimateControl.TEMP_MAX) return null
        return ClimateControl.halfDegree(if (f) (said - 32) / 1.8 else said).coerceIn(ClimateControl.TEMP_MIN, ClimateControl.TEMP_MAX)
    }

    private fun number(n: Double) = if (n % 1.0 == 0.0) "${n.toInt()}" else "$n"

    private fun targets(side: ClimateSide, linked: Boolean?): List<ClimateControl.Temp> =
        if (side == ClimateSide.BOTH) ClimateControl.Temp.entries else CarButtons.tempTargets(side == ClimateSide.DRIVER, linked)

    private fun whose(side: ClimateSide, targets: List<ClimateControl.Temp>) = if (side == ClimateSide.PASSENGER && targets.size == 1) " for the passenger" else ""

    private fun temperature(c: VoiceIntent.Climate, now: Now): Plan {
        val said = c.value ?: return said(NOT_READ)
        val to = celsius(said) ?: return said(if (said >= FAHRENHEIT_FROM) "I can set 64 to 90 degrees." else "I can set 18 to 32 degrees.")
        val t = targets(c.side, now.linked)
        return Plan(t.map { Step.Temp(it, to) }, "${number(said)} degrees${whose(c.side, t)}." + still(now))
    }

    private fun step(c: VoiceIntent.Climate, now: Now, fahrenheit: Boolean, dir: Int): Plan {
        val t = targets(c.side, now.linked)
        val base = (if (t.first() == ClimateControl.Temp.DRIVER) now.driverC else now.passengerC) ?: return said(NOT_READ)
        // so many degrees as the car shows them; a little warmer is two. A step is one °F, or half a °C
        val steps = ((c.value ?: (if (fahrenheit) 2.0 else 1.0)) * if (fahrenheit) 1 else 2).toInt()
        var to = base
        repeat(steps) { to = ClimateControl.stepTempShown(to, dir, fahrenheit) ?: to }
        if (to == base) return said("That's the ${if (dir > 0) "warmest" else "coolest"} I can set.")
        return Plan(t.map { Step.Temp(it, to) }, shown(to, fahrenheit) + whose(c.side, t) + "." + still(now))
    }

    private fun shown(celsius: Double, fahrenheit: Boolean) = ClimateControl.tempDisplay(celsius, fahrenheit).removeSuffix("°") + " degrees"

    /** A temperature changes nothing while no air comes. */
    private fun still(now: Now) = if (now.fan == 0) " The fan is off." else ""

    // ---- the fan ----

    private fun fan(level: Double?, now: Now): Plan = when {
        level == null -> when (now.fan) {
            null -> said(NOT_READ)
            0 -> Plan(listOf(Step.Fan(FAN_ON)), "Fan $FAN_ON.")
            else -> said("The fan is on already, at ${now.fan}.")
        }
        level == 0.0 -> said("I can't turn the fan off. One is the lowest.")
        level % 1.0 != 0.0 || level.toInt() !in Control.FAN.values -> said("The fan goes from 1 to 7.")
        else -> Plan(listOf(Step.Fan(level.toInt())), "Fan ${level.toInt()}.")
    }
    private const val FAN_ON = 2

    private fun fanStep(now: Now, dir: Int): Plan {
        val f = now.fan ?: return said(NOT_READ)
        val to = ClimateControl.stepFan(f, dir) ?: return said(if (dir > 0) "The fan is at 7, the highest." else if (f == 0) "The fan is off." else "The fan is at 1, the lowest.")
        return Plan(listOf(Step.Fan(to)), "Fan $to.")
    }

    // ---- seats, air, vents ----

    private fun seat(c: VoiceIntent.Climate): Plan {
        val level = (c.value ?: 3.0).toInt().coerceIn(0, 3)
        val steps = buildList {
            if (c.side != ClimateSide.PASSENGER) add(Step.Seat(true, level))
            if (c.side != ClimateSide.DRIVER) add(Step.Seat(false, level))
        }
        val who = when (c.side) { ClimateSide.DRIVER -> "Your seat heat is"; ClimateSide.PASSENGER -> "The passenger's seat heat is"; ClimateSide.BOTH -> "Both seats' heat is" }
        return Plan(steps, "$who ${listOf("off", "on low", "on medium", "on high")[level]}.")
    }

    private val AIR = mapOf(1 to "face", 2 to "face and feet", 3 to "feet", 4 to "feet and windshield", 5 to "windshield")

    /** The vents are pointed, but no air comes out of them now. */
    private fun elsewhere(now: Now) = if (now.airflow != null && now.airflow in 3..5) " The air goes elsewhere now: say \"air to my face\"." else ""

    /** The two vents in front of [side] (all four for both), window side first, each with whether it is the left one of its two. */
    private fun vents(side: ClimateSide, rhd: Boolean, to: (Vent, Boolean) -> Step): List<Step> {
        val left = listOf(Vent.LEFT to true, Vent.MID_LEFT to false)
        val right = listOf(Vent.RIGHT to false, Vent.MID_RIGHT to true)
        val driver = if (rhd) right else left
        val passenger = if (rhd) left else right
        return (when (side) { ClimateSide.DRIVER -> driver; ClimateSide.PASSENGER -> passenger; ClimateSide.BOTH -> driver + passenger }).map { (v, isLeft) -> to(v, isLeft) }
    }

    /** How far a vent turns to the one who sits between the two of them, and up to the face: worked out from where they are in the dash, not tried yet. */
    const val AT_X = 60
    const val AT_Y = -40
    private fun at(v: Vent, left: Boolean) = Step.Point(v, if (left) AT_X else -AT_X, AT_Y)
    /** Up and past the one who sits there: to the window, and between the seats. */
    private fun away(v: Vent, left: Boolean): Step {
        val x = if (v == Vent.LEFT || v == Vent.RIGHT) 80 else 20
        return Step.Point(v, if (left) -x else x, -80)
    }
}
