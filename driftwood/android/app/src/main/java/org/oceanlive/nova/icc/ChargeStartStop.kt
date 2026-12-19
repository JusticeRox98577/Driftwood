package org.oceanlive.nova.icc

import org.oceanlive.nova.icc.VhalBridge.WriteRules

/**
 * Settings, "Charging" and the quick settings tile "Stop charging" (ICC only): the stock charging screen's Stop and
 * Start buttons, sent as head-unit commands. NOT yet tested in the car (docs/vhal-confirmed.md, "Candidates, untested"):
 *
 * - [WriteRules.CHARGE_STOP_BTN] (ICC_STOPCHRGBTN, 557843913) and [WriteRules.CHARGE_START_BTN] (ICC_STARTCHRGBTN,
 *   557843919), INT, write-only. Taken as a momentary button press ([pulsePlan]: 1, held [PRESS_HOLD_MS], then 0); the
 *   release 0 is always sent, even after an error (like the tire reset). Exact values 0 and 1 only (WriteRules.EXACT),
 *   Park only except the release 0, never in Demo, never on the main thread, never repeated by itself.
 * - What the buttons go by, all readable (VhalProps, not forbidden): the charging power [POWER]
 *   (VCU_HVBATTACTPWR, kW, FLOAT; its sign isn't known, so its size is used), the charge cable [CABLE]
 *   (VCU_CHRGGUNSTRT, non-zero = plugged in, as LiveData shows it), and, recorded in the log only so they can be mapped
 *   later, the charging state code [STATUS] (VCU_CHRGSTS) and the charge indicator lamp [LAMP] (VCU_CHRGINDCRLAMP).
 * - "Stop charging" shows while power flows (at least [CHARGING_KW]) and the cable doesn't read unplugged; "Start
 *   charging" while the cable reads plugged in and the power is read and below [CHARGING_KW]. Neither shows when the
 *   power isn't read. Both act only in Park (unknown gear is not Park).
 * - After the press the car is watched for up to [WATCH_MS]: Stop is confirmed when the power falls to about 0 (under
 *   [STOPPED_KW]) or, with the power under [CHARGING_KW], the state code moves away from the one before; Start when the
 *   power rises to [CHARGING_KW] or more.
 *
 * Everything in this object is pure (ChargeStartStopTest); the sequence is ChargeStartStopEngine.
 */
object ChargeStartStop {
    const val POWER = "FISKER_BUS1_VCU_HVBATTACTPWR"
    const val CABLE = "FISKER_BUS2_VCU_CHRGGUNSTRT"
    const val STATUS = "FISKER_BUS2_VCU_CHRGSTS"
    const val LAMP = "FISKER_BUS2_VCU_CHRGINDCRLAMP"

    /** How long the button is held at 1 before it goes back to 0 (unknown on the car: a guess at a finger's press). */
    const val PRESS_HOLD_MS = 1_000L
    /** How long the car is watched after a press. */
    const val WATCH_MS = 15_000L
    /** How often it is read while watched. */
    const val POLL_MS = 500L
    /** Power this big (either sign) is charging: the smallest AC charge (6 A at 230 V) is about 1.4 kW. */
    const val CHARGING_KW = 1.0
    /** Power this small is "about 0": charging has stopped. */
    const val STOPPED_KW = 0.5

    const val PRESS = 1
    const val RELEASE = 0

    enum class Action(val label: String, val setProp: String) {
        STOP("Stop charging", WriteRules.CHARGE_STOP_BTN),
        START("Start charging", WriteRules.CHARGE_START_BTN),
    }

    /** What the car reports; null: not read. */
    data class State(val powerKw: Double?, val cable: Int?, val status: Int?, val lamp: Int?)

    /** Pure: a reply as a number ("OK 7.25" -> 7.25); an error, a bare OK, a non-number or a non-finite value: null. */
    fun parseNumber(r: VhalBridge.Result?): Double? {
        val v = (r as? VhalBridge.Result.Ok)?.value?.trim() ?: return null
        return v.toDoubleOrNull()?.takeIf { it.isFinite() && kotlin.math.abs(it) < 1_000_000 }
    }

    /** Pure: power flows (charging), whatever its sign. */
    fun powerFlows(kw: Double?): Boolean = kw != null && kotlin.math.abs(kw) >= CHARGING_KW

    /** Pure: the cable reads plugged in (non-zero). Not read: false. */
    fun pluggedIn(s: State): Boolean = s.cable != null && s.cable != 0

    /** Pure: charging now: power flows and the cable doesn't read unplugged (not read is let through: Stop is the safe way). */
    fun charging(s: State): Boolean = powerFlows(s.powerKw) && s.cable != 0

    /** Pure: which button the state calls for (null: neither). */
    fun button(s: State): Action? = when {
        charging(s) -> Action.STOP
        pluggedIn(s) && s.powerKw != null && !powerFlows(s.powerKw) -> Action.START
        else -> null
    }

    /** Pure: why the button can't be pressed now (null: it can). */
    fun disabledWhy(parked: Boolean, demo: Boolean): String? = when {
        demo -> "Not in Demo"
        !parked -> "Park to use"
        else -> null
    }

    /** Pure: the quick settings tile "Stop charging" shows only while charging, in Park, not in Demo. */
    fun showStopTile(s: State?, parked: Boolean, demo: Boolean): Boolean =
        s != null && button(s) == Action.STOP && disabledWhy(parked, demo) == null

    /** Pure: why [a] doesn't fit the car's state right before the press (null: it does). */
    fun notApplicable(a: Action, s: State): String? = when {
        s.powerKw == null -> "Charging power not read"
        button(s) == a -> null
        a == Action.STOP -> "The car isn't charging"
        !pluggedIn(s) -> "The car isn't plugged in"
        else -> "The car is already charging"
    }

    data class Pulse(val value: Int, val holdMs: Long)

    /** Pure: the momentary press: 1, held [PRESS_HOLD_MS], then 0. Sent once per press of the screen's button. */
    fun pulsePlan(): List<Pulse> = listOf(Pulse(PRESS, PRESS_HOLD_MS), Pulse(RELEASE, 0))

    /** Pure: whether one sample, read after the press, shows [a] took effect ([before]: read right before the press). */
    fun followed(a: Action, before: State, sample: State): Boolean = when (a) {
        Action.STOP -> {
            val p = sample.powerKw
            when {
                p == null -> false
                kotlin.math.abs(p) < STOPPED_KW -> true
                // the state code moved away from charging, and the power isn't charging any more
                !powerFlows(p) && before.status != null && sample.status != null && sample.status != before.status -> true
                else -> false
            }
        }
        Action.START -> powerFlows(sample.powerKw)
    }

    /** Pure: confirmed when any sample read while watching shows it. */
    fun confirmed(a: Action, before: State, samples: List<State>): Boolean = samples.any { followed(a, before, it) }

    /** Pure: the state codes in the order they were seen (repeats dropped), for the log, so the codes can be mapped. */
    fun codesSeen(samples: List<State>): List<Int?> {
        val out = ArrayList<Int?>()
        for (s in samples) if (out.isEmpty() || out.last() != s.status) out += s.status
        return out
    }

    /** Pure: one log line for a state. */
    fun describe(s: State): String =
        "power ${s.powerKw?.let { "%.1f kW".format(java.util.Locale.US, it) } ?: "not read"}, " +
            "cable ${s.cable ?: "not read"}, state code ${s.status ?: "not read"}, lamp ${s.lamp ?: "not read"}"

    sealed class Outcome {
        data class Refused(val why: String) : Outcome()
        /** The press couldn't be sent; [released]: the 0 went out afterwards all the same. */
        data class WriteFailed(val why: String, val released: Boolean) : Outcome()
        /** Sent; [confirmed]: the car followed. [released]: the button went back to 0. */
        data class Sent(val confirmed: Boolean, val released: Boolean, val codesBefore: Int?, val codesAfter: List<Int?>) : Outcome()
    }

    const val STOPPED = "Charging stopped"
    const val STARTED = "Charging started"
    const val NOT_STOPPED = "The car didn't stop charging (not confirmed on this car yet)"
    const val NOT_STARTED = "The car didn't start charging (not confirmed on this car yet)"
    const val NOT_RELEASED = ". The button press couldn't be ended: check the car"
    const val START_QUESTION = "Start charging now?"
    /** Shown while a press is being sent and watched (up to ~17 s: the hold, the watch and the release). */
    const val STOPPING_NOTE = "Stopping, checking with the car…"
    const val STARTING_NOTE = "Starting, checking with the car…"
    /** The quick-settings tile's own line while its press runs. */
    const val STOPPING_TILE = "Stopping…"
    /** How long a press's result stays on the quick settings sheet (longer than its other passing hints). */
    const val OUTCOME_SHOW_MS = 10_000L

    /** Pure: the line shown after a press. */
    fun outcomeText(a: Action, o: Outcome): String = when (o) {
        is Outcome.Refused -> o.why
        is Outcome.WriteFailed -> "Couldn't send: ${o.why}" + (if (o.released) "" else NOT_RELEASED)
        is Outcome.Sent -> (if (o.confirmed) { if (a == Action.STOP) STOPPED else STARTED }
            else { if (a == Action.STOP) NOT_STOPPED else NOT_STARTED }) + (if (o.released) "" else NOT_RELEASED)
    }

    /** Pure: a short status line for the screen. */
    fun stateText(s: State?): String = when {
        s == null -> "…"
        s.powerKw == null -> "Charging power not read"
        charging(s) -> "Charging, %.1f kW".format(java.util.Locale.US, kotlin.math.abs(s.powerKw))
        pluggedIn(s) -> "Plugged in, not charging"
        s.cable == null -> "Not charging (cable not read)"
        else -> "Not plugged in"
    }
}
