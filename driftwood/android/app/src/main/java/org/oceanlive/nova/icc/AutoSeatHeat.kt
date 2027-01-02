package org.oceanlive.nova.icc

import org.oceanlive.nova.ui.Lang
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Settings, "Automatic heated seats" (ICC only, off by default): the pure part, unit-tested in AutoSeatHeatTest. The
 * runner (icc/AutoSeatHeatRunner.kt) feeds it the time, the car's readings and the owner's own presses, and sends
 * the commands it gives back through the confirmed climate path only (VhalBridge.writeClimate: DRIVER_SEAT_HEAT /
 * PASSENGER_SEAT_HEAT 0..3, the WHEEL_HEAT toggle; any gear, never Demo, never on the main thread).
 *
 * Rules:
 * - Once per car start (wake): Driftwood waits up to [WAIT_MS] for a plausible outside temperature ([plausible]: the
 *   car's valid flag on, -40 < t < 60 °C, two readings in a row within [AGREE_C]). It decides ONCE: below the
 *   owner's threshold the seats are warmed, otherwise nothing happens for the rest of the drive (no second look, so
 *   a temperature that hovers around the threshold never switches anything on and off).
 * - No bridge, no plausible reading within [WAIT_MS], or a failed send: nothing (more) is done, it is only logged.
 * - The owner always wins: any seat or wheel heat change that isn't the automation's own (the strip, the climate
 *   screen, a profile, a button: [manual]; or the car's own status reading changing outside [GRACE_MS] after one of
 *   our sends) stops the automation for THAT seat for the rest of the drive. The status readings' encodings are not
 *   confirmed on the car, so they are only compared raw ("did it change"), never read as a level.
 * - Step-down (Tesla-like, [StepDown.STANDARD]): the starting level for the first 10 min, then at most 2, at most 1
 *   after 20 min, off after 30 min. The wheel (a toggle) is only pressed on when it reads exactly 0 (off) and, with
 *   step-down, pressed off at 30 min only when it reads exactly 1 (on).
 * - Passenger: Off, Same as driver, or only when the passenger seat's belt-reminder mat reports someone
 *   ([occupiedOf]; its encoding is unconfirmed: only exactly 1 counts as someone, anything else as nobody).
 */
object AutoSeatHeat {
    /** How long after the wake Driftwood waits for the bridge and a plausible outside temperature. */
    const val WAIT_MS = 120_000L
    /** Between two looks at the car while waiting or warming. */
    const val POLL_MS = 5_000L
    /**
     * After one of our own sends, the FIRST status change within this long is ours; any further change in that time,
     * or any change after it, is the owner's.
     */
    const val GRACE_MS = 30_000L
    /**
     * Just after a start the car can miss a press: a seat that read off before our send and still reads off this long
     * after it gets the same level again, up to [TRIES] sends in all. Not while the climate is off.
     */
    const val RETRY_MS = 15_000L
    const val TRIES = 3
    /**
     * While a driver profile linked to the key fob could still change on/off or the level, the decision waits for
     * the fob reading this long at most (then Settings decide alone).
     */
    const val PROFILE_WAIT_MS = 60_000L
    /** A seat status reading of "off" (as LiveData reads DSMC/PSM seat heat status: 4 off, 3/2/1 level 1/2/3). */
    const val SEAT_OFF = 4
    /** Step-down: one step every 10 minutes (3 -> 2 -> 1 -> off). */
    const val STEP_MS = 10 * 60_000L
    /** Two readings in a row must agree within this to count. */
    const val AGREE_C = 2.0
    /** Plausible outside temperatures (exclusive): -40 is the usual "no value" of a CAN temperature. */
    const val PLAUSIBLE_MIN_C = -40.0
    const val PLAUSIBLE_MAX_C = 60.0

    const val DEFAULT_BELOW_C = 10.0
    const val DEFAULT_LEVEL = 3
    val LEVELS = 1..3
    /** The threshold the owner can choose, in °C (shown in the car's unit: 14..68 °F). */
    const val BELOW_MIN_C = -10.0
    const val BELOW_MAX_C = 20.0

    enum class Passenger(val label: String) {
        OFF("Off"),
        SAME("Same as driver"),
        OCCUPIED("Only when someone is in the seat"),
    }

    enum class StepDown(val label: String) {
        OFF("Off (stay on)"),
        STANDARD("3 → 2 → 1 → off, every 10 min"),
    }

    enum class Seat(val control: ClimateControl.Control, val label: String) {
        DRIVER(ClimateControl.Control.DRIVER_SEAT_HEAT, "Driver seat"),
        PASSENGER(ClimateControl.Control.PASSENGER_SEAT_HEAT, "Passenger seat"),
        WHEEL(ClimateControl.Control.WHEEL_HEAT, "Steering wheel"),
    }

    /** Pure: the seat a climate control heats, or null for any other control. */
    fun seatOf(c: ClimateControl.Control): Seat? = Seat.entries.firstOrNull { it.control == c }

    /** The owner's settings (persisted by the runner). */
    data class Settings(
        val on: Boolean = false,
        val belowC: Double = DEFAULT_BELOW_C,
        val driverLevel: Int = DEFAULT_LEVEL,
        val passenger: Passenger = Passenger.OCCUPIED,
        val wheel: Boolean = false,
        val stepDown: StepDown = StepDown.STANDARD,
    )

    /** Pure: [s] with anything out of range put back in range. */
    fun sanitize(s: Settings): Settings = s.copy(
        belowC = if (s.belowC.isFinite()) s.belowC.coerceIn(BELOW_MIN_C, BELOW_MAX_C) else DEFAULT_BELOW_C,
        driverLevel = s.driverLevel.coerceIn(LEVELS.first, LEVELS.last),
    )

    /**
     * Pure: the settings for this drive with a driver profile's override (icc/CarProfiles.kt): [profileOn] true or
     * false replaces the on/off switch, [profileLevel] (1..3) the driver level (and the passenger's with "Same as
     * driver"). Null: the Settings value.
     */
    fun effective(s: Settings, profileOn: Boolean?, profileLevel: Int?): Settings = sanitize(s.copy(
        on = profileOn ?: s.on,
        driverLevel = profileLevel?.takeIf { it in LEVELS } ?: s.driverLevel,
    ))

    // ---- readings ----

    /** Pure: an outside temperature that can be trusted ([valid]: the car's own valid flag), or null. */
    fun plausible(c: Double?, valid: Boolean?): Double? =
        c?.takeIf { valid == true && it.isFinite() && it > PLAUSIBLE_MIN_C && it < PLAUSIBLE_MAX_C }

    /** Pure: the passenger belt-reminder mat (BCM_SBRMATSTPASS, unconfirmed encoding): 1 someone, 0 nobody, else unknown. */
    fun occupiedOf(raw: Int?): Boolean? = when (raw) { 1 -> true; 0 -> false; else -> null }

    /** Pure: a wheel heat status reading (BCM_HEATEDSTEERWHLST): 1 on, 0 off, anything else unknown. */
    fun wheelOn(raw: Int?): Boolean? = when (raw) { 1 -> true; 0 -> false; else -> null }

    /**
     * What the runner read this time. [status]: each seat's raw status reading (null: not read). [profileKnown]:
     * false while a driver profile could still override on/off or the level but the key fob hasn't been read yet
     * (the decision then waits, up to [PROFILE_WAIT_MS]). [climateOff]: the climate reads off (a seat or wheel press would
     * switch it on, docs/vhal-confirmed.md): a step-down waits until it is on again.
     */
    data class Obs(
        val bridge: Boolean,
        val outsideC: Double? = null,
        val outsideValid: Boolean? = null,
        val status: Map<Seat, Int?> = emptyMap(),
        val occupied: Boolean? = null,
        val profileKnown: Boolean = true,
        val climateOff: Boolean = false,
    )

    // ---- state ----

    enum class Phase { WAITING, ACTIVE, DONE }

    /**
     * One seat this drive. [start]: the level the automation started it at (wheel: 1); [level]: what it set last;
     * [managed]: the automation set it; [overridden]: the owner changed it (never touched again this drive);
     * [sentAt]: the last send; [status]: the raw status reading taken as the baseline; [pending]: a send whose
     * status change hasn't been seen yet (the first change within [GRACE_MS] is ours); [confirmed]: the baseline has
     * been seen to settle (read the same twice, or right after our own send showed): step-down only sends on a
     * confirmed baseline; [blockedSince]: a step-down due but not sent because the status couldn't be checked;
     * [tries]: how often the start level went out ([RETRY_MS]).
     */
    data class SeatState(
        val start: Int = 0,
        val level: Int = 0,
        val managed: Boolean = false,
        val overridden: Boolean = false,
        val sentAt: Long? = null,
        val status: Int? = null,
        val pending: Boolean = false,
        val confirmed: Boolean = false,
        val blockedSince: Long? = null,
        val tries: Int = 1,
    )

    data class State(
        val phase: Phase = Phase.WAITING,
        val wokeAt: Long = 0,
        /** The last plausible outside reading (the next must agree with it). */
        val candidate: Double? = null,
        val activeAt: Long? = null,
        /** The outside temperature the decision was made on. */
        val outsideC: Double? = null,
        val seats: Map<Seat, SeatState> = emptyMap(),
        /** Why it is DONE (for Settings' status line and the log). */
        val why: String? = null,
    ) {
        fun seat(s: Seat): SeatState = seats[s] ?: SeatState()
        fun with(s: Seat, st: SeatState): State = copy(seats = seats + (s to st))
    }

    sealed interface Command {
        /** Send a seat level (0..3) through VhalBridge.writeClimate. */
        data class Level(val seat: Seat, val level: Int) : Command
        /** Press the wheel heat toggle once (to turn it [on] or off: sent only with a reading that says it is the other way). */
        data class WheelPress(val on: Boolean) : Command
        /** The one-time note on the climate strip (or a toast). */
        data class Note(val text: String) : Command
        /** The seat never came on: its level is shown as off again. */
        data class Missed(val seat: Seat) : Command
        data class Log(val text: String) : Command
    }

    data class Step(val state: State, val commands: List<Command> = emptyList())

    /** Pure: a new wake at [now]. */
    fun start(now: Long): State = State(wokeAt = now)

    /**
     * Pure: the drive's run as Driftwood takes it up after it started again. What warms already is still stepped down; one
     * that hadn't decided yet belongs to the car start alone, so after an update ([carStart] false) nothing is switched on.
     */
    fun takenUp(saved: State, carStart: Boolean): State =
        if (saved.phase == Phase.WAITING && !carStart) saved.copy(phase = Phase.DONE, why = "Driftwood was updated or started again: seats left alone") else saved

    /** Pure: the owner changed [seat]'s heat (any thread, any phase): the automation leaves that seat alone from now on. */
    fun manual(state: State, seat: Seat): State {
        val st = state.seat(seat)
        return if (st.overridden) state else state.with(seat, st.copy(overridden = true))
    }

    /** Pure: a send failed: nothing more this drive. */
    fun failed(state: State, why: String): State = state.copy(phase = Phase.DONE, why = "couldn't send: $why")

    /** Pure: the level [start] steps down to after [elapsedMs] ([StepDown.STANDARD]); [start] while step-down is off. */
    fun levelAt(start: Int, elapsedMs: Long, stepDown: StepDown): Int {
        if (stepDown == StepDown.OFF) return start
        return when {
            elapsedMs < STEP_MS -> start
            elapsedMs < 2 * STEP_MS -> minOf(start, 2)
            elapsedMs < 3 * STEP_MS -> minOf(start, 1)
            else -> 0
        }
    }

    // ---- units ----

    /** Pure: [c] in the car's unit, whole degrees. */
    fun shown(c: Double, fahrenheit: Boolean): Int = if (fahrenheit) (c * 9 / 5 + 32).roundToInt() else c.roundToInt()

    /** Pure: a whole degree in the car's unit back to °C. */
    fun fromShown(v: Int, fahrenheit: Boolean): Double = if (fahrenheit) (v - 32) * 5 / 9.0 else v.toDouble()

    /** Pure: "10 °C" / "50 °F". */
    fun shownText(c: Double, fahrenheit: Boolean): String = "${shown(c, fahrenheit)}°${if (fahrenheit) "F" else "C"}"

    /** Pure: the threshold one whole degree up or down in the car's unit, kept in [BELOW_MIN_C]..[BELOW_MAX_C]. */
    fun stepBelow(c: Double, dir: Int, fahrenheit: Boolean): Double {
        val lo = shown(BELOW_MIN_C, fahrenheit); val hi = shown(BELOW_MAX_C, fahrenheit)
        val next = (shown(c, fahrenheit) + Integer.signum(dir)).coerceIn(lo, hi)
        return fromShown(next, fahrenheit)
    }

    /** Pure: whether [c] is below the threshold as the owner sees it (in whole degrees of the car's unit, as chosen). */
    fun cold(c: Double, belowC: Double): Boolean = c < belowC - 1e-9

    // ---- the decision ----

    /**
     * Pure: one look at the car at [now]. WAITING: waits for the bridge and two agreeing plausible readings, then
     * decides once. ACTIVE: notices the owner's changes in the status readings, steps down, finishes. DONE: nothing.
     */
    fun tick(state: State, now: Long, obs: Obs, settings: Settings, fahrenheit: Boolean): Step = when (state.phase) {
        Phase.DONE -> Step(state)
        Phase.WAITING -> waiting(state, now, obs, sanitize(settings), fahrenheit)
        Phase.ACTIVE -> active(state, now, obs, sanitize(settings))
    }

    private fun done(state: State, why: String) = Step(state.copy(phase = Phase.DONE, why = why), listOf(Command.Log(why)))

    private fun waiting(state: State, now: Long, obs: Obs, s: Settings, f: Boolean): Step {
        // a driver profile could still switch it on (or off, or change the level): no decision until the fob is read
        val profilePending = !obs.profileKnown && now - state.wokeAt < PROFILE_WAIT_MS
        if (!s.on && !profilePending) return done(state, "switched off")
        if (now - state.wokeAt > WAIT_MS) {
            return done(state, if (!obs.bridge) "the car's climate bridge isn't answering: nothing done"
                else "no valid outside temperature within ${WAIT_MS / 60_000} min: nothing done")
        }
        if (!obs.bridge) return Step(state)
        val c = plausible(obs.outsideC, obs.outsideValid) ?: return Step(state.copy(candidate = null))
        val prev = state.candidate
        if (prev == null || abs(c - prev) > AGREE_C) return Step(state.copy(candidate = c))
        if (profilePending) return Step(state.copy(candidate = c))
        if (!cold(c, s.belowC)) {
            return done(state.copy(outsideC = c), "${shownText(c, f)} outside, not below ${shownText(s.belowC, f)}: seats left alone")
        }
        return activate(state.copy(outsideC = c), now, obs, s, f)
    }

    private fun activate(state: State, now: Long, obs: Obs, s: Settings, f: Boolean): Step {
        var st = state.copy(phase = Phase.ACTIVE, activeAt = now)
        val cmds = ArrayList<Command>()
        val skipped = ArrayList<String>()
        fun seatOn(seat: Seat, level: Int) {
            val cur = st.seat(seat)
            if (cur.overridden) { skipped += "${seat.label.lowercase(Locale.ROOT)} (you changed it)"; return }
            st = st.with(seat, cur.copy(start = level, level = level, managed = true, sentAt = now, status = obs.status[seat],
                pending = true, confirmed = false, tries = 1))
            cmds += Command.Level(seat, level)
        }
        seatOn(Seat.DRIVER, s.driverLevel)
        when (s.passenger) {
            Passenger.OFF -> {}
            Passenger.SAME -> seatOn(Seat.PASSENGER, s.driverLevel)
            Passenger.OCCUPIED ->
                if (obs.occupied == true) seatOn(Seat.PASSENGER, s.driverLevel) else skipped += "passenger seat (nobody detected)"
        }
        if (s.wheel) {
            val w = st.seat(Seat.WHEEL)
            when {
                w.overridden -> skipped += "wheel (you changed it)"
                wheelOn(obs.status[Seat.WHEEL]) != false -> skipped += "wheel (not read as off)"
                else -> {
                    st = st.with(Seat.WHEEL, w.copy(start = 1, level = 1, managed = true, sentAt = now, status = obs.status[Seat.WHEEL],
                        pending = true, confirmed = false))
                    cmds += Command.WheelPress(true)
                }
            }
        }
        val out = shownText(state.outsideC ?: 0.0, f)
        val warmed = cmds.filter { it is Command.Level }.map { (it as Command.Level).seat.label.lowercase(Locale.ROOT) } +
            (if (cmds.any { it is Command.WheelPress }) listOf("wheel") else emptyList())
        if (cmds.isEmpty()) {
            return done(st, "$out outside, but nothing to warm" + skipped.joinToString(prefix = ": ").takeIf { skipped.isNotEmpty() }.orEmpty())
        }
        val anySeat = cmds.any { it is Command.Level }
        cmds += Command.Note(if (anySeat) "Seats warming ($out outside)" else "Steering wheel warming ($out outside)")
        cmds += Command.Log("$out outside, below ${shownText(s.belowC, f)}: warming ${warmed.joinToString()}" +
            (if (skipped.isEmpty()) "" else "; skipped ${skipped.joinToString()}"))
        return Step(st, cmds)
    }

    private fun active(state: State, now: Long, obs: Obs, s: Settings): Step {
        if (!s.on) return done(state, "switched off in Settings: seats left as they are")
        var st = state
        val cmds = ArrayList<Command>()
        // 1. the owner's changes, seen in the car's own status readings (raw: changed or not; seats also "reads off")
        for (seat in Seat.entries) {
            val cur = st.seat(seat)
            if (!cur.managed || cur.overridden) continue
            val raw = obs.status[seat] ?: continue
            if (seat != Seat.WHEEL && cur.pending && cur.level > 0 && cur.status == SEAT_OFF && raw == SEAT_OFF) {
                // the car didn't take the press
                if (now - (cur.sentAt ?: now) < RETRY_MS) continue
                if (cur.tries < TRIES && !obs.climateOff) {
                    st = st.with(seat, cur.copy(sentAt = now, tries = cur.tries + 1))
                    cmds += Command.Level(seat, cur.level)
                    cmds += Command.Log("${seat.label} still reads off: sent again")
                } else if (cur.tries >= TRIES || now - (st.activeAt ?: now) >= WAIT_MS) {
                    st = st.with(seat, cur.copy(overridden = true, pending = false))
                    cmds += Command.Missed(seat)
                    cmds += Command.Note("${seat.label} didn't turn on")
                    cmds += Command.Log("${seat.label} didn't turn on: left alone for this drive")
                }
                continue
            }
            val (next, why) = observe(seat, cur, raw, now)
            st = st.with(seat, next)
            if (why != null) cmds += Command.Log("${seat.label} $why: left to you for this drive")
        }
        // 2. step-down: only on a baseline seen to settle, re-checked against this very reading; none while the climate is off
        val elapsed = now - (st.activeAt ?: now)
        for (seat in listOf(Seat.DRIVER, Seat.PASSENGER)) {
            val cur = st.seat(seat)
            if (!cur.managed || cur.overridden || cur.level == 0 || obs.climateOff) continue
            val target = levelAt(cur.start, elapsed, s.stepDown)
            if (target == cur.level) continue
            val raw = obs.status[seat]
            if (!cur.pending && cur.confirmed && raw != null && raw == cur.status) {
                cmds += Command.Level(seat, target)
                st = st.with(seat, cur.copy(level = target, sentAt = now, pending = true, blockedSince = null))
            } else {
                val since = cur.blockedSince ?: now
                st = if (now - since >= WAIT_MS) {
                    cmds += Command.Log("${seat.label}: its status couldn't be checked for the step-down: left as it is for this drive")
                    st.with(seat, cur.copy(overridden = true, blockedSince = since))
                } else st.with(seat, cur.copy(blockedSince = since))
            }
        }
        val w = st.seat(Seat.WHEEL)
        if (!obs.climateOff && w.managed && !w.overridden && w.level == 1 && levelAt(1, elapsed, s.stepDown) == 0) {
            // a toggle: pressed off only when it reads on (on a settled baseline); otherwise left as it is
            st = if (!w.pending && w.confirmed && wheelOn(obs.status[Seat.WHEEL]) == true && obs.status[Seat.WHEEL] == w.status) {
                cmds += Command.WheelPress(false)
                st.with(Seat.WHEEL, w.copy(level = 0, sentAt = now, pending = true))
            } else {
                cmds += Command.Log("Steering wheel not read as on at the end of the step-down: left as it is")
                st.with(Seat.WHEEL, w.copy(level = 0))
            }
        }
        // without step-down there is nothing more to do once the seats have come on, or can't be read
        if (s.stepDown == StepDown.OFF) {
            val ours = Seat.entries.filter { st.seat(it).let { x -> x.managed && !x.overridden } }
            if (ours.isNotEmpty() && (ours.none { st.seat(it).pending } || elapsed >= WAIT_MS)) {
                return Step(st.copy(phase = Phase.DONE, why = "warming ${ours.joinToString { it.label.lowercase(Locale.ROOT) }}, no step-down"), cmds)
            }
        }
        // 3. finished: nothing the automation still looks after
        val left = Seat.entries.any { val x = st.seat(it); x.managed && !x.overridden && x.level > 0 }
        if (!left) {
            val why = if (Seat.entries.any { st.seat(it).overridden }) "finished (you took over)" else "finished: stepped down to off"
            st = st.copy(phase = Phase.DONE, why = why)
            cmds += Command.Log(why)
        }
        return Step(st, cmds)
    }

    /**
     * Pure: one status reading [raw] of a managed [seat] against its baseline: the new seat state, and why it is now
     * the owner's (null: still ours). After our send ([SeatState.pending]) only the first change within [GRACE_MS] is
     * ours; any other change is the owner's, and so is a seat that reads off ([SEAT_OFF]) while we have it on.
     */
    private fun observe(seat: Seat, cur: SeatState, raw: Int, now: Long): Pair<SeatState, String?> {
        val offWhileOn = seat != Seat.WHEEL && raw == SEAT_OFF && cur.level > 0
        fun owner(what: String) = cur.copy(overridden = true, pending = false) to what
        val inWindow = cur.sentAt != null && now - cur.sentAt < GRACE_MS
        if (cur.pending && inWindow) {
            return when {
                // couldn't read before our send: this is what it settled to, seen once (confirmed on the next same reading)
                cur.status == null -> if (offWhileOn) owner("reads off") else cur.copy(status = raw, pending = false) to null
                raw == cur.status -> cur to null
                offWhileOn -> owner("reads off right after Driftwood turned it on")
                else -> cur.copy(status = raw, pending = false, confirmed = true) to null
            }
        }
        val base = if (cur.pending) cur.copy(pending = false) else cur
        return when {
            base.status == null -> if (offWhileOn) owner("reads off") else base.copy(status = raw, confirmed = false) to null
            raw != base.status -> owner("changed in the car (reads $raw, was ${base.status})")
            offWhileOn -> owner("reads off")
            else -> base.copy(confirmed = true) to null
        }
    }

    // ---- persistence (the runner keeps the drive's state over a Driftwood restart within the same car start) ----

    /** Pure: the state as one line. */
    fun encode(s: State): String = buildString {
        append(s.phase.name).append('|').append(s.wokeAt).append('|').append(s.activeAt ?: "").append('|')
        append(s.outsideC ?: "").append('|')
        append(Seat.entries.joinToString(";") { seat ->
            val x = s.seat(seat)
            "${seat.name},${x.start},${x.level},${if (x.managed) 1 else 0},${if (x.overridden) 1 else 0}"
        })
        append('|').append(s.why.orEmpty().replace('|', '/'))
    }

    /**
     * Pure: [encode] read back; null for anything broken. Status baselines and send times start fresh and unconfirmed:
     * after a restart step-down only sends once the status has been read the same twice (and not off).
     */
    fun decode(text: String?): State? = runCatching {
        val p = text?.split('|') ?: return null
        if (p.size < 6) return null
        val seats = p[4].split(';').filter { it.isNotBlank() }.associate { e ->
            val f = e.split(',')
            Seat.valueOf(f[0]) to SeatState(start = f[1].toInt().coerceIn(0, 3), level = f[2].toInt().coerceIn(0, 3),
                managed = f[3] == "1", overridden = f[4] == "1")
        }
        State(phase = Phase.valueOf(p[0]), wokeAt = p[1].toLong(), activeAt = p[2].toLongOrNull(), outsideC = p[3].toDoubleOrNull(),
            seats = seats, why = p.subList(5, p.size).joinToString("|").ifEmpty { null })
    }.getOrNull()

    /** Pure: the Settings status line for [s] ("Waiting for the outside temperature", "Warming: driver seat 2", ...). */
    fun statusText(s: State?): String? = when (s?.phase) {
        null -> null
        Phase.WAITING -> "This drive: waiting for the outside temperature"
        Phase.ACTIVE -> "This drive: " + Seat.entries.mapNotNull { seat ->
            val x = s.seat(seat)
            when {
                !x.managed -> null
                x.overridden -> Lang.fill("{0} left to you", Lang.t(seat.label.lowercase(Locale.ROOT)))
                seat == Seat.WHEEL -> if (x.level > 0) Lang.t("wheel on") else null
                else -> Lang.t(seat.label.lowercase(Locale.ROOT)).let { if (x.level == 0) "$it ${Lang.t("off")}" else Lang.fill("{0} level {1}", it, "${x.level}") }
            }
        }.joinToString(", ").ifEmpty { "warming" }
        Phase.DONE -> "This drive: ${s.why ?: "done"}"
    }
}
