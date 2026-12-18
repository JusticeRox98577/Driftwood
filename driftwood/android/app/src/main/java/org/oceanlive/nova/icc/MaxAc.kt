package org.oceanlive.nova.icc

/**
 * MAX A/C: a macro of confirmed climate controls only (MaxAcTest). Engaging remembers the climate as it is (A/C,
 * recirculation, fan, both set temperatures), then sets A/C on, recirculation on, fan 7 and both temperatures to LO.
 * Pressing again puts the remembered state back. While engaged it shows active; if the owner changes any of those
 * meanwhile (the car's readings leave the MAX values), the remembered state is dropped and nothing is restored.
 *
 * A/C and recirculation are toggles (one press flips them), so they are pressed only when their state is read and
 * differs; an unread state is left alone.
 */
object MaxAc {
    /** The climate as read (null: not read). Temperatures in °C as the car reports them. */
    data class Snapshot(val ac: Boolean?, val recirc: Boolean?, val fan: Int?, val driverT: Double?, val passengerT: Double?)

    val TARGET = Snapshot(ac = true, recirc = true, fan = 7, driverT = ClimateControl.TEMP_LO, passengerT = ClimateControl.TEMP_LO)

    /** After engaging or restoring, the car's readings may lag this long before a difference counts as the owner's. */
    const val GRACE_MS = 4_000L

    sealed interface Step {
        /** Press a toggle once (A/C or recirculation). */
        data class Toggle(val control: ClimateControl.Control) : Step
        data class Fan(val level: Int) : Step
        data class Temp(val t: ClimateControl.Temp, val celsius: Double) : Step
    }

    private fun toggles(from: Snapshot, to: Snapshot): List<Step> = buildList {
        if (from.ac != null && to.ac != null && from.ac != to.ac) add(Step.Toggle(ClimateControl.Control.AC))
        if (from.recirc != null && to.recirc != null && from.recirc != to.recirc) add(Step.Toggle(ClimateControl.Control.RECIRC))
    }

    private fun sameTemp(a: Double?, b: Double?): Boolean = when {
        a == null || b == null -> false
        ClimateControl.isLo(a) && ClimateControl.isLo(b) -> true
        ClimateControl.isHi(a) && ClimateControl.isHi(b) -> true
        else -> ClimateControl.halfDegree(a) == ClimateControl.halfDegree(b)
    }

    /** Pure: a temperature to send to get back to [c] (on the half degree, LO / HI at the ends), or null. */
    private fun sendable(c: Double?): Double? = when {
        c == null || !c.isFinite() -> null
        ClimateControl.isLo(c) -> ClimateControl.TEMP_LO
        ClimateControl.isHi(c) -> ClimateControl.TEMP_HI
        else -> ClimateControl.halfDegree(c)
    }

    /** Pure: the steps from [now] to [to]: toggles that differ (both read), fan and temperatures that differ. */
    fun plan(now: Snapshot, to: Snapshot): List<Step> = buildList {
        addAll(toggles(now, to))
        val fan = to.fan?.takeIf { it in 1..7 }
        if (fan != null && now.fan != fan) add(Step.Fan(fan))
        if (!sameTemp(now.driverT, to.driverT)) sendable(to.driverT)?.let { add(Step.Temp(ClimateControl.Temp.DRIVER, it)) }
        if (!sameTemp(now.passengerT, to.passengerT)) sendable(to.passengerT)?.let { add(Step.Temp(ClimateControl.Temp.PASSENGER, it)) }
    }

    /** Pure: whether [now] is at the MAX values (only what was read counts; nothing read is not MAX). */
    fun atMax(now: Snapshot): Boolean {
        val checks = listOfNotNull(
            now.ac?.let { it == true }, now.recirc?.let { it == true }, now.fan?.let { it == 7 },
            now.driverT?.let { ClimateControl.isLo(it) }, now.passengerT?.let { ClimateControl.isLo(it) })
        return checks.isNotEmpty() && checks.all { it }
    }

    /** The macro's state: [saved] what to restore (null: not engaged), [since] when it was engaged (elapsed ms). */
    data class State(val saved: Snapshot? = null, val since: Long = 0L) {
        val engaged: Boolean get() = saved != null
    }

    sealed interface Press {
        /** Engage: run [steps], keep [state]. */
        data class Engage(val steps: List<Step>, val state: State) : Press
        /** Restore: run [steps] back to what was remembered; the state is cleared. */
        data class Restore(val steps: List<Step>, val state: State) : Press
    }

    /** Pure: a press of MAX A/C with the climate read as [now] at [nowMs]. */
    fun press(state: State, now: Snapshot, nowMs: Long): Press {
        val saved = state.saved
        return if (saved == null) Press.Engage(plan(now, TARGET), State(now, nowMs))
        else Press.Restore(plan(now, saved), State())
    }

    /**
     * Pure: the state after a reading [now] at [nowMs]: still engaged while the readings stay at MAX (or within
     * [GRACE_MS] of engaging, while the car catches up); the owner changed something: dropped (nothing restored).
     */
    fun observe(state: State, now: Snapshot, nowMs: Long): State {
        if (!state.engaged) return state
        if (nowMs - state.since in 0..GRACE_MS) return state
        val left = (now.ac == false) || (now.recirc == false) || (now.fan != null && now.fan != 7) ||
            (now.driverT != null && !ClimateControl.isLo(now.driverT)) ||
            (now.passengerT != null && !ClimateControl.isLo(now.passengerT))
        return if (left) State() else state
    }
}
