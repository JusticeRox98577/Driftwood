package org.oceanlive.nova.icc

/**
 * MAX A/C: a macro of confirmed climate controls only (MaxAcTest). Engaging remembers the climate as it is (A/C,
 * recirculation, AUTO, fan, both set temperatures), then turns AUTO off, A/C on, recirculation on, fan 7 and both
 * temperatures to the coolest Driftwood sends (18.0: the car's LO end is only read, never sent, docs/vhal-confirmed.md).
 * Pressing again puts the remembered state back (AUTO last, so the car takes over again from the restored values).
 * While engaged it shows active; if the owner changes any of those meanwhile (the car's readings leave the MAX values),
 * the remembered state is dropped and nothing is restored.
 *
 * A/C, recirculation and AUTO are toggles (one press flips them), so they are pressed only when their state is read
 * and differs; an unread state is left alone. Engaging needs at least the fan and both temperatures read (otherwise
 * there would be nothing to put back).
 */
object MaxAc {
    /** The climate as read (null: not read). Temperatures in °C as the car reports them. */
    data class Snapshot(
        val ac: Boolean?, val recirc: Boolean?, val fan: Int?, val driverT: Double?, val passengerT: Double?,
        val auto: Boolean? = null,
    )

    /** The coolest set temperature MAX A/C sends (the lowest confirmed-range value). */
    const val COLD = ClimateControl.TEMP_MIN

    val TARGET = Snapshot(ac = true, recirc = true, fan = 7, driverT = COLD, passengerT = COLD, auto = false)

    /** After engaging or restoring, the car's readings may lag this long before a difference counts as the owner's. */
    const val GRACE_MS = 4_000L

    sealed interface Step {
        /** Press a toggle once (A/C, recirculation or AUTO). */
        data class Toggle(val control: ClimateControl.Control) : Step
        data class Fan(val level: Int) : Step
        data class Temp(val t: ClimateControl.Temp, val celsius: Double) : Step
    }

    private fun differs(a: Boolean?, b: Boolean?) = a != null && b != null && a != b

    /** The lowest fan level Driftwood can send: a remembered fan 0 (off) goes back as this. */
    const val LOWEST_FAN = 1

    /** Pure: the climate after [steps] went out from [from], whatever the car still reads (its readings lag a little). */
    fun after(from: Snapshot, steps: List<Step>): Snapshot = steps.fold(from) { s, step ->
        when (step) {
            is Step.Toggle -> when (step.control) {
                ClimateControl.Control.AC -> s.copy(ac = s.ac?.not())
                ClimateControl.Control.RECIRC -> s.copy(recirc = s.recirc?.not())
                ClimateControl.Control.AUTO -> s.copy(auto = s.auto?.not())
                else -> s
            }
            is Step.Fan -> s.copy(fan = step.level)
            is Step.Temp -> if (step.t == ClimateControl.Temp.DRIVER) s.copy(driverT = step.celsius) else s.copy(passengerT = step.celsius)
        }
    }

    /** Pure: a temperature reading at MAX's cold end (18.0 or below, LO included). */
    fun cold(c: Double): Boolean = c <= COLD

    private fun sameTemp(a: Double?, b: Double?): Boolean {
        val x = ClimateControl.sendableTemp(a) ?: return false
        return x == ClimateControl.sendableTemp(b)
    }

    /**
     * Pure: the steps from [now] to [to]: AUTO off first (when [to] wants it off), toggles that differ (both read),
     * fan and temperatures that differ, AUTO on last (when [to] wants it on). Temperatures are only ever sent within
     * ClimateControl's TEMP_MIN..TEMP_MAX (a remembered HI goes back as 32, LO as 18), a fan only as 1..7 (a remembered
     * 0 goes back as [LOWEST_FAN]).
     */
    fun plan(now: Snapshot, to: Snapshot): List<Step> = buildList {
        val autoStep = differs(now.auto, to.auto)
        if (autoStep && to.auto == false) add(Step.Toggle(ClimateControl.Control.AUTO))
        if (differs(now.ac, to.ac)) add(Step.Toggle(ClimateControl.Control.AC))
        if (differs(now.recirc, to.recirc)) add(Step.Toggle(ClimateControl.Control.RECIRC))
        val fan = to.fan?.let { if (it == 0 && now.fan != 0) LOWEST_FAN else it }?.takeIf { it in 1..7 }
        if (fan != null && now.fan != fan) add(Step.Fan(fan))
        if (!sameTemp(now.driverT, to.driverT)) ClimateControl.sendableTemp(to.driverT)?.let { add(Step.Temp(ClimateControl.Temp.DRIVER, it)) }
        if (!sameTemp(now.passengerT, to.passengerT)) ClimateControl.sendableTemp(to.passengerT)?.let { add(Step.Temp(ClimateControl.Temp.PASSENGER, it)) }
        if (autoStep && to.auto == true) add(Step.Toggle(ClimateControl.Control.AUTO))
    }

    /** Pure: whether [now] is at the MAX values (only what was read counts; nothing read is not MAX). */
    fun atMax(now: Snapshot): Boolean {
        val checks = listOfNotNull(
            now.ac?.let { it }, now.recirc?.let { it }, now.auto?.let { !it }, now.fan?.let { it == 7 },
            now.driverT?.let { cold(it) }, now.passengerT?.let { cold(it) })
        return checks.isNotEmpty() && checks.all { it }
    }

    /** Pure: whether enough was read to engage (and later put it back): the fan and both temperatures. */
    fun canEngage(now: Snapshot): Boolean = now.fan != null && now.driverT != null && now.passengerT != null

    /**
     * The macro's state: [saved] what to restore (null: not engaged), [since] when it was engaged (elapsed ms), [hold]
     * a run failed partway: the remembered climate is kept (not dropped by [observe]) so the next press puts it back.
     * [sent]: what the last run left the climate at; within [GRACE_MS] of [since] the car may still read the old values.
     */
    data class State(val saved: Snapshot? = null, val since: Long = 0L, val hold: Boolean = false, val sent: Snapshot? = null) {
        val engaged: Boolean get() = saved != null
        /** The climate to plan from: [sent] while the readings may lag, then the reading [now]. */
        fun base(now: Snapshot, nowMs: Long): Snapshot = sent?.takeIf { nowMs - since in 0..GRACE_MS } ?: now
    }

    sealed interface Press {
        /** Engage: run [steps], keep [state]. */
        data class Engage(val steps: List<Step>, val state: State) : Press
        /** Restore: run [steps] back to what was remembered; the state is cleared. */
        data class Restore(val steps: List<Step>, val state: State) : Press
        /** Nothing sent: [why]. */
        data class Refuse(val why: String) : Press
    }

    /** Pure: a press of MAX A/C with the climate read as [now] at [nowMs]. */
    fun press(state: State, now: Snapshot, nowMs: Long): Press {
        val saved = state.saved
        val base = state.base(now, nowMs)
        return when {
            saved != null -> plan(base, saved).let { Press.Restore(it, State(null, nowMs, sent = after(base, it))) }
            !canEngage(base) -> Press.Refuse("MAX A/C: climate not read")
            else -> plan(base, TARGET).let { Press.Engage(it, State(base, nowMs, sent = after(base, it))) }
        }
    }

    /**
     * Pure: where a run that failed after [done] of its [steps] left the climate, from [from]. The failed step counts
     * when it sets a value (a reply that never came may still have reached the car, and setting it back is harmless); a
     * toggle doesn't (pressing it once more would flip it).
     */
    fun reached(from: Snapshot, steps: List<Step>, done: Int): Snapshot =
        after(from, steps.take(done) + listOfNotNull(steps.getOrNull(done)?.takeIf { it !is Step.Toggle }))

    /**
     * Pure: the state after a run of [p] failed partway at [nowMs]: the remembered climate is kept and held, so a
     * second press puts it back (an engage that failed is rolled back first by the caller; this is what remains if
     * that also failed). [sent]: where that run left the climate ([reached]).
     */
    fun failed(p: Press, prior: State, nowMs: Long, sent: Snapshot? = null): State = when (p) {
        is Press.Engage -> State(p.state.saved, nowMs, hold = true, sent = sent)
        is Press.Restore -> if (sent == null) prior.copy(hold = true) else prior.copy(since = nowMs, hold = true, sent = sent)
        is Press.Refuse -> prior
    }

    /** Pure: what the note adds when the remembered climate can't go back exactly: a fan that was off. */
    fun restoredNote(saved: Snapshot?): String = if (saved?.fan == 0) " (the fan was off: now at $LOWEST_FAN)" else ""

    /**
     * Pure: the state after a reading [now] at [nowMs]: still engaged while the readings stay at MAX (or within
     * [GRACE_MS] of engaging, while the car catches up, or while [State.hold]); the owner changed something: dropped
     * (nothing restored).
     */
    fun observe(state: State, now: Snapshot, nowMs: Long): State {
        if (!state.engaged || state.hold) return state
        if (nowMs - state.since in 0..GRACE_MS) return state
        val left = (now.ac == false) || (now.recirc == false) || (now.auto == true) ||
            (now.fan != null && now.fan != 7) ||
            (now.driverT != null && !cold(now.driverT)) ||
            (now.passengerT != null && !cold(now.passengerT))
        return if (left) State() else state
    }
}
