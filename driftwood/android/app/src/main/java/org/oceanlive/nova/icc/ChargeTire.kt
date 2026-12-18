package org.oceanlive.nova.icc

import org.oceanlive.nova.icc.VhalBridge.WriteRules

/**
 * Settings, "Charging" and "Tires" (ICC only): the AC charge rate, the charge limit and the tire pressure reset
 * (indirect TPMS calibration). All three are head-unit commands from the public catalog, NOT yet tested in the car:
 * their encoding is unknown, so every change checks itself (docs/vhal-confirmed.md, "Candidates, untested").
 *
 * - A change moves ONE step from the value the car reports, writes the ICC request, then watches the car's status for
 *   [WATCH_MS]. If the status follows, the new value stays; if not, the previous value is written back and the screen
 *   says "<what> not confirmed on this car yet". A status that was never read disables the buttons ("not read").
 * - The tire reset is a momentary request ([pulsePlan]: 1, held [TPMS_PULSE_MS], then 0), sent once after a
 *   confirmation, never repeated by itself; the calibration status is watched for [TPMS_WATCH_MS].
 * - Park only (unknown gear is not Park), never in Demo, never on the main thread, every write logged
 *   (ChargeTireEngine, through VhalBridge.writeProp and WriteRules only).
 *
 * Status signals classified "forbidden" (powertrain / brakes modules) are NOT read by Driftwood: the AC current limit
 * status ([RATE_STATUS], VCU), the TPMS calibration status and warning lamps ([TPMS_CAL], [TPMS_CAL_PREV],
 * [TPMS_LAMPS], ESP). They aren't in VhalProps, so VhalBridge refuses them and they show "not read": the charge rate
 * buttons stay disabled and the tire reset can't be confirmed until the owner decides whether to allow a read-only
 * exception for them (like the Road view's). The charge limit status and the charging power limit are readable.
 *
 * Everything in this object is pure (ChargeTireTest).
 */
object ChargeTire {
    /** How long the status is watched after a charge change. */
    const val WATCH_MS = 3_000L
    /** How long the calibration status is watched after the tire reset. */
    const val TPMS_WATCH_MS = 5_000L
    /** How often a watched status is read. */
    const val POLL_MS = 500L
    /** How long the tire reset request is held at 1 before it goes back to 0 (a momentary request). */
    const val TPMS_PULSE_MS = 1_000L

    /** AC charge current upper limit status (557843206): forbidden-classified (VCU), not read. May be INT or FLOAT. */
    const val RATE_STATUS = "FISKER_BUS2_VCU_ACCHRGCRTUPPRLMT"
    /** The charge limit the car uses now, % (557847180). Readable. */
    const val LIMIT_STATUS = "FISKER_BUS2_VCU_VEHCRTCHRGENDSOC"
    /** Charging power limit (557847438), information only; unit unknown. Readable. */
    const val POWER_LIMIT = "FISKER_BUS2_VCU_CHRGPWRLIM"
    /** TPMS calibration status (557843118) and its previous status (557843123): forbidden-classified (ESP), not read. */
    const val TPMS_CAL = "FISKER_BUS1_ESP_TPMS_CALSTS"
    const val TPMS_CAL_PREV = "FISKER_BUS1_ESP_TPMS_CALPREVNSTS"
    /** The four TPMS warning lamps (557843119..557843122): forbidden-classified (ESP), not read. */
    val TPMS_LAMPS: List<Pair<String, String>> = listOf(
        "Front left" to "FISKER_BUS1_ESP_TPMS_WARNLAMPFL",
        "Front right" to "FISKER_BUS1_ESP_TPMS_WARNLAMPFR",
        "Rear left" to "FISKER_BUS1_ESP_TPMS_WARNLAMPRL",
        "Rear right" to "FISKER_BUS1_ESP_TPMS_WARNLAMPRR",
    )

    const val TPMS_CONFIRM_TEXT = "Set all four tires to the pressure on the door sticker first. The car relearns while you drive."
    const val TPMS_STARTED = "Calibration started"
    const val TPMS_NOT_CONFIRMED = "The car didn't confirm the reset (not confirmed on this car yet)"

    enum class Target(val label: String, val setProp: String, val statusProp: String, val range: IntRange,
                      val step: Int, val unit: String, val prefKey: String) {
        RATE("Charge rate", WriteRules.CHARGE_RATE_SET, RATE_STATUS, WriteRules.CHARGE_RATE_RANGE, 1, "A", "rateConfirmed"),
        LIMIT("Charge limit", WriteRules.CHARGE_LIMIT_SET, LIMIT_STATUS, 50..100, 5, "%", "limitConfirmed");

        fun shown(v: Int): String = if (unit == "%") "$v %" else "$v $unit"
        val notConfirmed: String get() = "$label not confirmed on this car yet"
    }

    /**
     * Pure: a status reply as a whole number: "OK 16", "OK 16.0" and "OK 15.6" (an INT or a FLOAT reading) give 16;
     * an error, a bare OK, a non-number or a non-finite value give null (not read).
     */
    fun parseStatus(r: VhalBridge.Result?): Int? {
        val v = (r as? VhalBridge.Result.Ok)?.value?.trim() ?: return null
        val d = v.toDoubleOrNull()?.takeIf { it.isFinite() && kotlin.math.abs(it) < 1_000_000 } ?: return null
        return kotlin.math.round(d).toInt()
    }

    /** Pure: whether [v] is a value Driftwood may send for [t] (in its range, on its step grid). */
    fun allowed(t: Target, v: Int): Boolean = v in t.range && (v - t.range.first) % t.step == 0

    sealed class Step {
        /** The status was never read: the buttons are disabled. */
        object NotRead : Step()
        /** Already at the end of the range in that direction. */
        data class AtEnd(val value: Int) : Step()
        /** The car reports a value Driftwood couldn't write back (outside the range or off the step grid). */
        data class Unsupported(val value: Int) : Step()
        data class Go(val from: Int, val to: Int) : Step()
    }

    /**
     * Pure: the next value for one press ([dir] < 0: down, > 0: up) from [current], what the car reports. One step,
     * never outside [Target.range]; a reported value Driftwood couldn't put back is not changed at all.
     */
    fun plan(t: Target, current: Int?, dir: Int): Step {
        val c = current ?: return Step.NotRead
        if (!allowed(t, c)) return Step.Unsupported(c)
        val to = (c + Integer.signum(dir) * t.step).coerceIn(t.range)
        if (dir == 0 || to == c) return Step.AtEnd(c)
        return Step.Go(c, to)
    }

    /** Pure: the status followed the write when any sample read while watching equals [sent]. */
    fun followed(sent: Int, samples: List<Int?>): Boolean = samples.any { it == sent }

    /** Pure: why the buttons for [t] are off now (null: they can be used). */
    fun disabledWhy(current: Int?, parked: Boolean, demo: Boolean): String? = when {
        demo -> "Not in Demo"
        current == null -> "not read"
        !parked -> "Park to change"
        else -> null
    }

    sealed class Outcome {
        data class Refused(val why: String) : Outcome()
        data class Confirmed(val value: Int) : Outcome()
        /** The status didn't follow; [restored]: the previous value was written back. */
        data class NotConfirmed(val from: Int, val to: Int, val restored: Boolean) : Outcome()
        data class WriteFailed(val why: String) : Outcome()
    }

    /** Pure: the line shown under the buttons after a press. */
    fun outcomeText(t: Target, o: Outcome): String = when (o) {
        is Outcome.Refused -> o.why
        is Outcome.Confirmed -> "${t.label} set to ${t.shown(o.value)}"
        is Outcome.NotConfirmed -> if (o.restored) t.notConfirmed
            else "${t.notConfirmed}. Couldn't put back ${t.shown(o.from)}: check it in the car"
        is Outcome.WriteFailed -> "Couldn't send: ${o.why}"
    }

    /** Pure: the line for a press that can't go ahead (null: it can). */
    fun stepText(t: Target, s: Step): String? = when (s) {
        Step.NotRead -> "not read"
        is Step.AtEnd -> "${t.label} is already at ${t.shown(s.value)}"
        is Step.Unsupported -> "The car reports ${t.shown(s.value)}: Driftwood only changes it from " +
            "${t.shown(t.range.first)}..${t.shown(t.range.last)}" + (if (t.step > 1) " in ${t.step} ${t.unit} steps" else "")
        is Step.Go -> null
    }

    /** Pure: a status for the screen. */
    fun statusText(t: Target, v: Int?): String = v?.let { t.shown(it) } ?: "not read"

    // ---- the tire pressure reset ----

    data class Pulse(val value: Int, val holdMs: Long)

    /** Pure: the momentary request: 1, held [TPMS_PULSE_MS], then 0. Sent once per confirmed press. */
    fun pulsePlan(): List<Pulse> = listOf(Pulse(1, TPMS_PULSE_MS), Pulse(0, 0))

    /**
     * Pure: whether the calibration started: any status in [samples] (each [TPMS_CAL], [TPMS_CAL_PREV]) differs from
     * what it was [before] the reset. Only values that were read count (a status never read can't confirm anything).
     */
    fun calibrationStarted(before: List<Int?>, samples: List<List<Int?>>): Boolean =
        samples.any { s -> s.indices.any { i -> val b = before.getOrNull(i); val v = s[i]; b != null && v != null && v != b } }

    fun tpmsText(started: Boolean): String = if (started) TPMS_STARTED else TPMS_NOT_CONFIRMED

    /** Pure: a warning lamp's reading (encoding not confirmed: 0 is taken as off). */
    fun lampText(v: Int?): String = when (v) { null -> "not read"; 0 -> "Off"; else -> "On ($v)" }

    /** Pure: the calibration status (its codes aren't known yet: shown as the number). */
    fun calText(v: Int?): String = v?.let { "code $it" } ?: "not read"
}
