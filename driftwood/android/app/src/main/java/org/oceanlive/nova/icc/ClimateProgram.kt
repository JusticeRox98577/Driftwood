package org.oceanlive.nova.icc

import org.json.JSONObject
import org.oceanlive.nova.icc.ClimateControl.Control

/**
 * "Warm me up" and "Clear the windows": ten minutes each, from confirmed climate controls only (ClimateProgramTest). Like
 * MAX A/C (icc/MaxAc.kt) it remembers the climate, sends what differs and puts it back; these two end by themselves.
 *
 * What the driver changes meanwhile stays as they set it, and only the rest goes back. A key that switches back and forth is
 * pressed once at most, and only when its state was read. Nothing goes back while the climate is off, as each press
 * would switch it on: then it waits until the climate is on again.
 *
 * Pure: the rules are here, [ClimateProgramRun] carries them out, icc/ClimatePrograms.kt has the car, the clock and the store.
 */
object ClimateProgram {
    enum class Kind(val title: String) { WARM("Warm me up"), CLEAR("Clear the windows") }

    /** Pure: what [kind] does, in one line. */
    fun about(kind: Kind): String = when (kind) {
        Kind.WARM -> "Warm air, seat and wheel for 10 minutes"
        Kind.CLEAR -> "Both defrosts for 10 minutes"
    }

    const val LASTS_MS = 10 * 60_000L
    /** The car's readings may lag so long behind the last command. */
    const val LAG_MS = 4_000L

    /** What a program reads, sets and puts back. A climate is a map of these; one that isn't in it wasn't read, or is left alone. */
    enum class Part(val control: Control? = null, val temp: ClimateControl.Temp? = null) {
        AC(Control.AC), AUTO(Control.AUTO), RECIRC(Control.RECIRC), FRONT(Control.FRONT_DEFROST), REAR(Control.REAR_DEFROST), WHEEL(Control.WHEEL_HEAT),
        FAN(Control.FAN), AIR(Control.AIRFLOW), DRIVER(temp = ClimateControl.Temp.DRIVER), PASSENGER(temp = ClimateControl.Temp.PASSENGER),
        /** The driver's seat heat, 0 off to 3. */
        SEAT(Control.DRIVER_SEAT_HEAT),
        /** Only read: whether the climate is on at all. */
        POWER;

        val toggle: Boolean get() = control?.toggle == true
    }

    /** One press or value; for a key that switches back and forth [value] is where it should end up. */
    data class Step(val part: Part, val value: Double)

    private const val WARM_C = 28.0
    private const val WARM_FAN = 5
    private const val WARM_SEAT = 3
    private const val FACE_AND_FEET = 2
    private const val ON = 1.0
    private const val OFF = 0.0

    /** Pure: the same setting (a temperature: on the half degree, the car's LO and HI as the ends Driftwood sends). */
    fun same(p: Part, a: Double?, b: Double?): Boolean =
        if (p.temp == null) a != null && a == b else ClimateControl.sendableTemp(a).let { it != null && it == ClimateControl.sendableTemp(b) }

    /**
     * Pure: what [kind] sets, with the climate read as [now]; what wasn't read stays out. [seat]: with the seat heat. A warmer
     * temperature or a stronger fan than the program's own stays, and unless the windshield defrost is known to be off, AUTO,
     * the fan and the air stay with that.
     */
    fun target(kind: Kind, now: Map<Part, Double>, seat: Boolean = true): Map<Part, Double> = when (kind) {
        Kind.WARM -> buildMap {
            put(Part.WHEEL, ON)
            for (t in listOf(Part.DRIVER, Part.PASSENGER)) if ((now[t] ?: 99.0) < WARM_C) put(t, WARM_C)
            if (seat) put(Part.SEAT, WARM_SEAT.toDouble())
            if (now[Part.FRONT] == OFF) {
                put(Part.AUTO, OFF)
                if ((now[Part.FAN] ?: 99.0) < WARM_FAN) put(Part.FAN, WARM_FAN.toDouble())
                if (now[Part.AIR]?.toInt() in Control.AIRFLOW.values) put(Part.AIR, FACE_AND_FEET.toDouble())
            }
        }
        Kind.CLEAR -> mapOf(Part.FRONT to ON, Part.REAR to ON, Part.AC to ON, Part.RECIRC to OFF)
    }.filterKeys { it in now }

    /** Pure: why [kind] can't start with the climate read as [now], or null. Without a fan and both temperatures nothing could go back. */
    fun refuse(kind: Kind, now: Map<Part, Double>): String? = when {
        listOf(Part.FAN, Part.DRIVER, Part.PASSENGER).any { it !in now } || kind == Kind.CLEAR && Part.FRONT !in now -> NOT_READ
        target(kind, now).all { (p, v) -> same(p, now[p], v) } -> if (kind == Kind.WARM) "It is warm already" else "Both defrosts are on already"
        else -> null
    }
    const val NOT_READ = "Climate not read. Nothing was changed"

    /** Pure: the windshield defrost's press alone, when [to] wants it the other way: it goes first, as the car changes more with it. */
    fun first(now: Map<Part, Double>, to: Map<Part, Double>): Step? = to[Part.FRONT]?.takeIf { now[Part.FRONT] != null && now[Part.FRONT] != it }?.let { Step(Part.FRONT, it) }

    /**
     * Pure: the other steps from [now] to [to]: AUTO off first or on last, the keys that were read and stand the other way, then
     * what has a value. Only values Driftwood sends: 18 to 32 degrees, and a fan that was off goes back as [MaxAc.LOWEST_FAN].
     * While AUTO is on and stays on, the fan and the air are its own: sending one would end it.
     */
    fun rest(now: Map<Part, Double>, to: Map<Part, Double>): List<Step> = buildList {
        fun key(p: Part) { val v = to[p] ?: return; if (now[p] != null && now[p] != v) add(Step(p, v)) }
        if (to[Part.AUTO] == OFF) key(Part.AUTO)
        for (p in listOf(Part.AC, Part.RECIRC, Part.REAR, Part.WHEEL)) key(p)
        val auto = now[Part.AUTO] == ON && to[Part.AUTO] != OFF
        if (!auto) to[Part.FAN]?.toInt()?.let { if (it == 0 && now[Part.FAN] != OFF) MaxAc.LOWEST_FAN else it }?.takeIf { it in Control.FAN.values && now[Part.FAN] != it.toDouble() }?.let { add(Step(Part.FAN, it.toDouble())) }
        if (!auto) to[Part.AIR]?.takeIf { it.toInt() in Control.AIRFLOW.values && now[Part.AIR] != it }?.let { add(Step(Part.AIR, it)) }
        for (p in listOf(Part.DRIVER, Part.PASSENGER)) if (!same(p, now[p], to[p])) ClimateControl.sendableTemp(to[p])?.let { add(Step(p, it)) }
        to[Part.SEAT]?.takeIf { it.toInt() in Control.DRIVER_SEAT_HEAT.values && now[Part.SEAT] != it }?.let { add(Step(Part.SEAT, it)) }
        if (to[Part.AUTO] == ON) key(Part.AUTO)
    }

    /** Pure: [now] after [steps] went out, whatever the car still reads. */
    fun after(now: Map<Part, Double>, steps: List<Step>): Map<Part, Double> = now + steps.associate { it.part to it.value }

    /**
     * What runs. [saved]: the climate from before; [set]: what the program set; [since]: when it began, [sentAt]: its last
     * command (time since boot); [sent]: the climate as that left it, which counts while the readings may lag; [settled]: the
     * climate as the car read once it had followed, so that what the car changed by itself can be told from what the
     * driver did. [hold]: putting it back broke off, the next tap goes on. [due]: its time is up, but it couldn't go back yet.
     */
    data class State(val kind: Kind? = null, val saved: Map<Part, Double> = emptyMap(), val set: Map<Part, Double> = emptyMap(), val since: Long = 0L,
        val sentAt: Long = Long.MIN_VALUE / 2, val sent: Map<Part, Double> = emptyMap(), val settled: Map<Part, Double>? = null,
        val hold: Boolean = false, val due: Boolean = false) {
        /** The climate to plan from. */
        fun base(now: Map<Part, Double>, at: Long): Map<Part, Double> = if (at - sentAt in 0..LAG_MS) now + sent else now
        fun over(at: Long): Boolean = kind != null && (due || at - since >= LASTS_MS)
        /** It does something now: a tap ends it. One whose time is up and that only waits for the climate doesn't. */
        fun runs(at: Long): Boolean = kind != null && (hold || !over(at))
    }

    /** What the windshield defrost may take along in the car. */
    private val WITH_DEFROST = listOf(Part.FAN, Part.AIR, Part.AUTO, Part.DRIVER, Part.PASSENGER)

    /** Pure: the climate is off: a press now would switch it on. Not read: a standing fan says so. */
    fun off(now: Map<Part, Double>): Boolean =
        if (now[Part.POWER] == null) now[Part.FAN] == OFF else now[Part.POWER] == OFF && (now[Part.FAN] ?: OFF) == OFF && now[Part.AC] != ON

    /**
     * Pure: what goes back to how it was, with the climate read as [now]: only what still stands where the program, or the car
     * with it, put it. A seat that can't be read goes back all the same, or it would stay hot; not when somebody else has it
     * now ([seatTaken]).
     */
    fun back(s: State, now: Map<Part, Double>, seatTaken: Boolean = false): Map<Part, Double> = buildMap {
        for ((p, v) in s.set) if (same(p, now[p], v) || p == Part.SEAT && p !in now && !seatTaken) s.saved[p]?.let { put(p, it) }
        if (Part.FRONT in s.set) for (p in WITH_DEFROST)
            if (p !in s.set && now[p] != null && (s.settled?.get(p) == null || same(p, now[p], s.settled[p]))) s.saved[p]?.let { put(p, it) }
        // the driver switched the windshield defrost on meanwhile: the fan and the air are that one's now
        if (now[Part.FRONT] != OFF && Part.FRONT !in s.set) { remove(Part.FAN); remove(Part.AIR); remove(Part.AUTO) }
    }

    /** Pure: whether [now] says enough to put [s] back: the fan, and the windshield defrost where the fan or the air are to change. */
    fun readable(s: State, now: Map<Part, Double>): Boolean =
        Part.FAN in now && (Part.FRONT in now || listOf(Part.FAN, Part.AIR, Part.AUTO).none { it in s.set })

    /**
     * Pure: the climate to come back to when [s], whose time is up, starts anew: as it was remembered the first time, but for what
     * the driver changed since. While the climate is off nobody can tell, so all of it stays as remembered.
     */
    fun before(s: State, now: Map<Part, Double>): Map<Part, Double> = now + if (off(now)) s.saved else back(s, now)

    /** Pure: the state after the car read [now] at [at]: it keeps how the climate settled, and lets go when the driver changed all that the program did. */
    fun observe(s: State, now: Map<Part, Double>, at: Long): State {
        if (s.kind == null || s.hold || at - s.sentAt in 0..LAG_MS) return s
        val changed = s.set.filter { (p, v) -> !same(p, s.saved[p], v) }
        if (changed.isNotEmpty() && changed.all { (p, v) -> now[p] != null && !same(p, now[p], v) }) return State()
        // what a screen doesn't read is added by one that does
        val settled = now + s.settled.orEmpty()
        return if (settled == s.settled) s else s.copy(settled = settled)
    }

    /** Pure: whole minutes left, 10 to 1. */
    fun minutesLeft(s: State, at: Long): Int = ((LASTS_MS - (at - s.since) + 59_999) / 60_000).toInt().coerceIn(1, 10)

    /** Pure: the line under a program's name while it runs. */
    fun line(kind: Kind, s: State, at: Long): String = when {
        s.kind != kind -> about(kind)
        s.hold -> "Tap to put your climate back"
        s.over(at) -> "Your climate comes back when it is on again"
        else -> "${minutesLeft(s, at)} min left, then your climate comes back"
    }

    // ---- kept over a restart of Driftwood or the screen ----

    private fun json(m: Map<Part, Double>) = JSONObject().apply { for ((p, v) in m) put(p.name, v) }
    private fun map(o: JSONObject?): Map<Part, Double> = if (o == null) emptyMap() else Part.entries.mapNotNull { p -> o.optDouble(p.name).takeIf { it.isFinite() }?.let { p to it } }.toMap()

    /** Pure: [s] as text, with the start of Android it belongs to ([boot]); null: nothing runs. */
    fun encode(s: State, boot: String): String? = s.kind?.let { k ->
        JSONObject().put("kind", k.name).put("saved", json(s.saved)).put("set", json(s.set)).put("since", s.since).put("boot", boot).toString()
    }

    /** Pure: the saved run at [now]; after a restart of the car's screen its time is up. Anything unreadable: nothing. */
    fun decode(text: String?, boot: String, now: Long): State = runCatching {
        val o = JSONObject(text ?: return State())
        val kind = Kind.valueOf(o.getString("kind"))
        val same = o.getString("boot") == boot
        State(kind, map(o.optJSONObject("saved")), map(o.optJSONObject("set")), since = if (same) o.getLong("since") else now, due = !same)
    }.getOrDefault(State())
}

/**
 * Starts and ends a program through [io] (the bridge on the car, a pretend car in the tests). Blocks for the few seconds the
 * car needs with the windshield defrost. Every call returns the words for the driver.
 */
class ClimateProgramRun(private val io: Io) {
    interface Io {
        fun read(): Map<ClimateProgram.Part, Double>
        /** Whether the driver's seat heat may be part of it now. */
        fun seat(): Boolean
        /** Automatic seat heat warms the driver's seat: it is left to that. */
        fun seatTaken(): Boolean = false
        /** Sends one step; null, or why it didn't go. */
        fun send(s: ClimateProgram.Step): String?
        fun sleep(ms: Long)
        fun now(): Long
    }

    @Volatile var state = ClimateProgram.State()
        internal set

    /** Whether the last [press] or [end] did what was asked. */
    var worked = false
        private set

    private fun said(ok: Boolean, words: String): String { worked = ok; return words }

    /** Runs [steps]: how many went out, and why the next one didn't. */
    private fun run(steps: List<ClimateProgram.Step>): Pair<Int, String?> {
        for ((i, s) in steps.withIndex()) io.send(s)?.let { return i to it }
        return steps.size to null
    }

    /**
     * The climate once the car reads the windshield defrost as [on] after its press, with a moment more for what the car
     * changes along with it; null: it never did.
     */
    private fun follow(on: Double): Map<ClimateProgram.Part, Double>? {
        repeat(FOLLOW_TRIES) {
            io.sleep(FOLLOW_MS)
            if (io.read()[ClimateProgram.Part.FRONT] == on) { io.sleep(FOLLOW_MS); return io.read() }
        }
        return null
    }

    /**
     * A tap on [kind]: starts it, or ends it when it runs. The other one ends first. [want]: true, it is to run now, false, it
     * is to end (a word says which; a tap doesn't).
     */
    fun press(kind: ClimateProgram.Kind, want: Boolean? = null): String {
        val s = state
        if (s.kind == kind) return if (want?.not() ?: s.runs(io.now())) end(asked = true) else start(kind, s)
        if (want == false) return said(true, "")
        if (s.kind != null) { val words = end(asked = true, starts = true); if (state.kind != null) return said(false, words) }
        return start(kind)
    }

    /** [again]: the same one, whose time is up but which still waits: it starts anew, and the climate remembered then stays the one to come back to. */
    private fun start(kind: ClimateProgram.Kind, again: ClimateProgram.State? = null): String {
        val now = state.base(io.read(), io.now())
        val words = if (kind == ClimateProgram.Kind.WARM) "Warming you up for 10 minutes" else "Clearing the windows for 10 minutes"
        ClimateProgram.refuse(kind, now)?.let {
            if (again == null || it == ClimateProgram.NOT_READ) return said(false, it)
            // all of it stands as the first time
            if (ClimateProgram.off(now)) return said(false, "The climate is off. Switch it on first")
            state = again.copy(since = io.now(), due = false, hold = false)
            return said(true, words)
        }
        val to = ClimateProgram.target(kind, now, io.seat())
        val saved = if (again == null) now else ClimateProgram.before(again, now)
        val began = io.now()
        var at = now
        fun left(set: Map<ClimateProgram.Part, Double>) = ClimateProgram.State(kind, saved - ClimateProgram.Part.POWER, again?.set.orEmpty() + set, began, io.now(), at)
        ClimateProgram.first(now, to)?.let { s ->
            io.send(s)?.let { return said(false, "${kind.title}: $it") }
            at = ClimateProgram.after(now, listOf(s))
            // without its answer nobody knows what else it changed: nothing more is pressed
            at = follow(s.value) ?: run { state = again?.copy(due = true) ?: ClimateProgram.State(); return said(false, "The car didn't show the windshield defrost. Look at the climate page") }
        }
        val steps = ClimateProgram.rest(at, to - ClimateProgram.Part.FRONT)
        val (done, err) = run(steps)
        if (err == null) {
            at = ClimateProgram.after(at, steps)
            state = left(to)
            return said(true, words)
        }
        // a value that got no answer may still have arrived; a key counts only when it did
        val went = steps.take(done) + listOfNotNull(steps.getOrNull(done)?.takeIf { !it.part.toggle })
        at = ClimateProgram.after(at, went)
        // what the car changed along with the windshield defrost counts too
        state = left(to.filter { (p, v) -> ClimateProgram.same(p, at[p], v) })
        end(asked = true)
        return said(false, "${kind.title}: $err. " + if (state.kind == null) "Your climate is as it was" else "Tap again to put your climate back")
    }

    /**
     * Puts the climate back. [asked]: by a tap; else its time is up. While the climate is off or can't be read, it stays and
     * waits ([ClimateProgram.State.due]); [starts]: not when the driver starts something else, which switches it on anyway.
     */
    fun end(asked: Boolean, starts: Boolean = false): String {
        val s = state
        val kind = s.kind ?: return said(true, "")
        val read = io.read()
        if (!ClimateProgram.readable(s, read)) { state = s.copy(due = s.due || !asked); return said(false, "Climate not read. Tap again to put your climate back") }
        val now = s.base(read, io.now())
        if (!starts && ClimateProgram.off(now)) { state = s.copy(due = true); return said(true, "The climate is off. Yours comes back when it is on again") }
        val back = ClimateProgram.back(s, now, io.seatTaken())
        val seatBlind = ClimateProgram.Part.SEAT in back && ClimateProgram.Part.SEAT !in now
        var at = now
        var followed = true
        ClimateProgram.first(now, back)?.let { f ->
            io.send(f)?.let { state = s.copy(hold = true); return said(false, "${kind.title}: $it. Tap again to put your climate back") }
            // no answer: only what has a value goes back, a key could go the wrong way
            at = follow(f.value) ?: ClimateProgram.after(now, listOf(f)).filterKeys { !it.toggle }.also { followed = false }
        }
        val steps = ClimateProgram.rest(at, back - ClimateProgram.Part.FRONT)
        val (done, err) = run(steps)
        at = ClimateProgram.after(at, steps.take(done))
        if (err != null) { state = s.copy(sentAt = io.now(), sent = at, hold = true); return said(false, "${kind.title}: $err. Tap again to put your climate back") }
        state = ClimateProgram.State(sentAt = io.now(), sent = at - ClimateProgram.Part.POWER)
        if (!followed) return said(false, "The car didn't show the windshield defrost. Look at the climate page")
        val fanWasOff = s.saved[ClimateProgram.Part.FAN] == 0.0 && at[ClimateProgram.Part.FAN] != 0.0
        return said(true, "Your climate is back" + (if (fanWasOff) ". The fan was off, it is at ${MaxAc.LOWEST_FAN} now" else "") +
            if (seatBlind) ". The seat heat can't be read: check it" else "")
    }

    /** What the car reads now, from whichever screen looks at it. */
    fun observe(now: Map<ClimateProgram.Part, Double>) { state = ClimateProgram.observe(state, now, io.now()) }

    companion object {
        /** The car follows the windshield defrost within about three seconds. */
        const val FOLLOW_MS = 1_000L
        const val FOLLOW_TRIES = 5
    }
}
