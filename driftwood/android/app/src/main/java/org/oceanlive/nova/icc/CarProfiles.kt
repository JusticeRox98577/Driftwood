package org.oceanlive.nova.icc

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.oceanlive.nova.icc.ClimateControl.Control
import org.oceanlive.nova.link.Gear
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Driver profiles for the car itself (the Climate screen's "Driver profiles", ui/CarProfilesPanel.kt): a driver's
 * preferred climate (A/C, AUTO, recirculation, fan, seat heat) and a snapshot of their seat position, optionally
 * linked to the key fob the car's keyless module reports. Not the same as Driftwood's look profiles (profile/).
 *
 * Rules (unit-tested in CarProfilesTest):
 * - The only writes are climate presses through [VhalBridge.writeClimate] (icc/ClimateControl.kt's recipe). No new
 *   write path, no raw bridge commands. Any gear (ordinary climate controls), never Demo, never on the main thread.
 * - Reads only [VhalProps] entries ([STATUS], [SEAT], [FOB]). The status values are stored and compared RAW: their
 *   encodings are not confirmed (on the car, 2026-12-16: ACSTS=1, AUTOSTS=0, CIRCSTS=1, seat track 9, height 100,
 *   back 78, PKC_USERPROFILEID=1), so they are never read as "on" or "off" here; [UNCONFIRMED] tags them in the UI.
 * - A toggle (A/C, AUTO, recirculation) is pressed at most ONCE per apply, and only when a reading taken just now
 *   differs from the target; after the press it is read again and reported, never pressed again ([CarProfilePlanner]).
 * - The seat is never moved: the snapshot is only shown next to the current position.
 *   TODO(seat-recall): seat memory recall via FISKER_BUS1_ICC_SEATLOCNMEMOPERCMD (557843746) is UNTESTED. It must NOT
 *   be added without an in-car test first, and then only in Park (known P at speed 0, never Demo).
 * - Key management is off limits: nothing PKC / user-slot is ever written (ADDNEWUSER 557847191, SELECTUSERID
 *   557847192, REMOVEUSERID 557847193, SAVEUSERPROFILEID 557846533 …). PKC_USERPROFILEID is only read.
 * - Auto-apply on fob ([FobTrigger]): off by default per profile; Park only, never Demo, only when the reported fob
 *   CHANGES (stable for 2 polls), once.
 * - Stored on this head unit only (SharedPreferences, JSON), at most [CarProfileModel.MAX] profiles.
 */
object CarProfileModel {
    const val MAX = 6
    const val NAME_MAX = 24
    val FAN_RANGE = 1..7
    val SEAT_HEAT_RANGE = 0..3
    /** A profile's automatic heated seats level (AutoSeatHeat.LEVELS). */
    val AUTO_SEATS_LEVELS = 1..3

    /** Climate targets; null means "leave alone". The three statuses are raw values captured from the car. */
    data class Climate(
        val acStatus: Int? = null,
        val autoStatus: Int? = null,
        val recircStatus: Int? = null,
        val fanLevel: Int? = null,
        val driverSeatHeat: Int? = null,
        val passengerSeatHeat: Int? = null,
    ) {
        val isEmpty: Boolean get() = listOf(acStatus, autoStatus, recircStatus, fanLevel, driverSeatHeat, passengerSeatHeat).all { it == null }
    }

    /** The driver's seat position when the profile was saved (raw values, display only: the seat is never moved). */
    data class Seat(val track: Int? = null, val height: Int? = null, val back: Int? = null) {
        val isEmpty: Boolean get() = track == null && height == null && back == null
    }

    data class Profile(
        val id: String,
        val name: String,
        /** The key fob / profile slot (PKC_USERPROFILEID) this profile belongs to; null: not linked. */
        val fobSlot: Int? = null,
        /** Apply when that fob is reported (Park only). Off by default. */
        val autoApply: Boolean = false,
        val climate: Climate = Climate(),
        val seat: Seat = Seat(),
        /**
         * Automatic heated seats (icc/AutoSeatHeat.kt) when this driver's key fob is reported at the car start:
         * true / false replaces Settings' on/off, [autoSeatsLevel] (1..3) the driver level; null: as in Settings.
         */
        val autoSeatsOn: Boolean? = null,
        val autoSeatsLevel: Int? = null,
    )

    /** Pure: [name] tidied (trimmed, one line, at most [NAME_MAX]); "Driver" when empty. */
    fun cleanName(name: String): String =
        name.replace(Regex("\\s+"), " ").trim().take(NAME_MAX).trim().ifEmpty { "Driver" }

    /** Pure: [p] with out-of-range levels dropped (left alone) and auto-apply off without a fob. */
    fun sanitize(p: Profile): Profile = p.copy(
        name = cleanName(p.name),
        autoApply = p.autoApply && p.fobSlot != null,
        autoSeatsLevel = p.autoSeatsLevel?.takeIf { it in AUTO_SEATS_LEVELS },
        climate = p.climate.copy(
            fanLevel = p.climate.fanLevel?.takeIf { it in FAN_RANGE },
            driverSeatHeat = p.climate.driverSeatHeat?.takeIf { it in SEAT_HEAT_RANGE },
            passengerSeatHeat = p.climate.passengerSeatHeat?.takeIf { it in SEAT_HEAT_RANGE },
        ),
    )

    // ---- the list (pure) ----

    /** Pure: [list] with [p] in place of the profile with its id, or added at the end; null when full. */
    fun upsert(list: List<Profile>, p: Profile): List<Profile>? {
        val clean = sanitize(p)
        val i = list.indexOfFirst { it.id == clean.id }
        if (i >= 0) return list.toMutableList().also { it[i] = clean }
        if (list.size >= MAX) return null
        return list + clean
    }

    fun delete(list: List<Profile>, id: String): List<Profile> = list.filterNot { it.id == id }

    fun canAdd(list: List<Profile>): Boolean = list.size < MAX

    /** Pure: the profile that auto-applies for [slot] (the first linked one with auto-apply on), or null. */
    fun forFob(list: List<Profile>, slot: Int): Profile? = list.firstOrNull { it.autoApply && it.fobSlot == slot }

    /** Pure: the fob slots with an auto-apply profile. */
    fun autoSlots(list: List<Profile>): Set<Int> = list.filter { it.autoApply }.mapNotNull { it.fobSlot }.toSet()

    // ---- JSON ----

    private fun JSONObject.putOpt(key: String, v: Int?) { if (v != null) put(key, v) }
    private fun JSONObject.intOrNull(key: String): Int? =
        if (has(key) && !isNull(key)) (opt(key) as? Number)?.let { n -> n.toInt().takeIf { it.toDouble() == n.toDouble() } } else null

    fun toJson(p: Profile): JSONObject = JSONObject().apply {
        put("id", p.id); put("name", p.name); putOpt("fob", p.fobSlot); put("auto", p.autoApply)
        put("climate", JSONObject().apply {
            putOpt("ac", p.climate.acStatus); putOpt("autoSts", p.climate.autoStatus); putOpt("recirc", p.climate.recircStatus)
            putOpt("fan", p.climate.fanLevel); putOpt("dSeat", p.climate.driverSeatHeat); putOpt("pSeat", p.climate.passengerSeatHeat)
        })
        put("seat", JSONObject().apply { putOpt("track", p.seat.track); putOpt("height", p.seat.height); putOpt("back", p.seat.back) })
        p.autoSeatsOn?.let { put("aSeats", it) }
        putOpt("aSeatsLvl", p.autoSeatsLevel)
    }

    /** Pure: one profile from JSON; null when it has no id. */
    fun fromJson(o: JSONObject): Profile? {
        val id = o.optString("id", "").takeIf { it.isNotBlank() } ?: return null
        val c = o.optJSONObject("climate") ?: JSONObject()
        val s = o.optJSONObject("seat") ?: JSONObject()
        return sanitize(Profile(
            id = id, name = o.optString("name", ""), fobSlot = o.intOrNull("fob"), autoApply = o.optBoolean("auto", false),
            climate = Climate(c.intOrNull("ac"), c.intOrNull("autoSts"), c.intOrNull("recirc"), c.intOrNull("fan"),
                c.intOrNull("dSeat"), c.intOrNull("pSeat")),
            seat = Seat(s.intOrNull("track"), s.intOrNull("height"), s.intOrNull("back")),
            autoSeatsOn = if (o.has("aSeats") && !o.isNull("aSeats")) o.opt("aSeats") as? Boolean else null,
            autoSeatsLevel = o.intOrNull("aSeatsLvl"),
        ))
    }

    fun encode(list: List<Profile>): String = JSONArray().apply { list.take(MAX).forEach { put(toJson(it)) } }.toString()

    /** Pure: the stored list; empty for nothing or bad JSON, at most [MAX], ids unique. */
    fun decode(text: String?): List<Profile> {
        if (text.isNullOrBlank()) return emptyList()
        val arr = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
        val out = ArrayList<Profile>()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i)?.let(::fromJson) ?: continue
            if (out.none { it.id == p.id }) out += p
            if (out.size >= MAX) break
        }
        return out
    }

    // ---- seat comparison ----

    const val SEAT_TOLERANCE = 2

    enum class SeatMatch(val text: String) { MATCHES("matches"), DIFFERS("differs"), UNKNOWN("—") }

    /** Pure: the saved seat value against the current one (within ±[SEAT_TOLERANCE]). */
    fun seatMatch(saved: Int?, now: Int?): SeatMatch = when {
        saved == null || now == null -> SeatMatch.UNKNOWN
        abs(saved - now) <= SEAT_TOLERANCE -> SeatMatch.MATCHES
        else -> SeatMatch.DIFFERS
    }

    /** Pure: a raw bridge value as a whole number (null for a failed, missing or non-integer reading). */
    fun parseRaw(raw: String?): Int? {
        val t = raw?.trim() ?: return null
        t.toIntOrNull()?.let { return it }
        val d = t.toDoubleOrNull() ?: return null
        return if (d.isFinite() && d == Math.rint(d) && abs(d) < Int.MAX_VALUE) d.toInt() else null
    }
}

/**
 * Pure: how a profile is applied. [steps] gives the order (AUTO first, since it changes the fan; then A/C and
 * recirculation; then fan and seat heat levels); [run] carries it out through an [Io] (the bridge at runtime, fakes in
 * tests). A toggle is pressed once at most, and never without a fresh reading.
 */
object CarProfilePlanner {
    /** How long after a toggle press the status is read again. */
    const val SETTLE_MS = 1_500L

    data class Step(val control: Control, val target: Int) {
        val toggle: Boolean get() = control.toggle
    }

    enum class Outcome(val text: String) {
        DONE("done"),
        ALREADY("already set"),
        SKIPPED_NO_READING("skipped (no reading)"),
        DIDNT_CHANGE("didn't change"),
        /** AUTO was right, but the fan level sent afterwards turned it off (a manual fan level usually ends AUTO). */
        CHANGED_BY_FAN("changed by fan level"),
        FAILED("couldn't send"),
    }

    data class ItemResult(val control: Control, val outcome: Outcome, val detail: String? = null) {
        val text: String get() = "${control.label}: ${outcome.text}" + (detail?.let { " ($it)" } ?: "")
    }

    /** What apply touches. [readStatus] reads the control's status straight from the car (null: no reading). */
    interface Io {
        fun readStatus(c: Control): Int?
        /** One press through VhalBridge.writeClimate; null when sent, otherwise why not. */
        fun write(c: Control, value: Int): String?
        fun sleep(ms: Long)
    }

    /** Pure: the steps for [t], in order; items left alone (null) are not there. */
    fun steps(t: CarProfileModel.Climate): List<Step> = buildList {
        t.autoStatus?.let { add(Step(Control.AUTO, it)) }
        t.acStatus?.let { add(Step(Control.AC, it)) }
        t.recircStatus?.let { add(Step(Control.RECIRC, it)) }
        t.fanLevel?.takeIf { it in Control.FAN.values }?.let { add(Step(Control.FAN, it)) }
        t.driverSeatHeat?.takeIf { it in Control.DRIVER_SEAT_HEAT.values }?.let { add(Step(Control.DRIVER_SEAT_HEAT, it)) }
        t.passengerSeatHeat?.takeIf { it in Control.PASSENGER_SEAT_HEAT.values }?.let { add(Step(Control.PASSENGER_SEAT_HEAT, it)) }
    }

    /** Pure: the value sent for [s]: a toggle is pressed with 1, a level is sent as it is. */
    fun sendValue(s: Step): Int = if (s.toggle) 1 else s.target

    /** Pure: every bridge command applying [t] could send at most (each step once), in order. */
    fun commands(t: CarProfileModel.Climate): List<String> = steps(t).flatMap { ClimateControl.commands(it.control, sendValue(it)) }

    /**
     * Applies [t] through [io], one step at a time; never presses a toggle twice. When AUTO ended up right and a fan
     * level was then sent, AUTO is read once more (no press): a manual fan level usually turns AUTO off, so an AUTO
     * that no longer reads the target is reported as [Outcome.CHANGED_BY_FAN] rather than "done".
     */
    fun run(t: CarProfileModel.Climate, io: Io): List<ItemResult> {
        val results = runSteps(t, io).toMutableList()
        val autoAt = results.indexOfFirst { it.control == Control.AUTO }
        val autoTarget = t.autoStatus
        val fanSent = results.any { it.control == Control.FAN && it.outcome == Outcome.DONE }
        if (autoAt >= 0 && autoTarget != null && fanSent &&
            results[autoAt].outcome.let { it == Outcome.DONE || it == Outcome.ALREADY }) {
            val after = io.readStatus(Control.AUTO)
            if (after != null && after != autoTarget) {
                results[autoAt] = ItemResult(Control.AUTO, Outcome.CHANGED_BY_FAN, "reads $after, wanted $autoTarget")
            }
        }
        return results
    }

    private fun runSteps(t: CarProfileModel.Climate, io: Io): List<ItemResult> = steps(t).map { s ->
        if (!s.toggle) {
            val err = io.write(s.control, s.target)
            if (err == null) ItemResult(s.control, Outcome.DONE) else ItemResult(s.control, Outcome.FAILED, err)
        } else {
            val now = io.readStatus(s.control)
            when {
                now == null -> ItemResult(s.control, Outcome.SKIPPED_NO_READING)
                now == s.target -> ItemResult(s.control, Outcome.ALREADY)
                else -> {
                    val err = io.write(s.control, 1)
                    if (err != null) ItemResult(s.control, Outcome.FAILED, err) else {
                        io.sleep(SETTLE_MS)
                        val after = io.readStatus(s.control)
                        if (after == s.target) ItemResult(s.control, Outcome.DONE)
                        else ItemResult(s.control, Outcome.DIDNT_CHANGE, "reads ${after ?: "nothing"}, wanted ${s.target}")
                    }
                }
            }
        }
    }
}

/**
 * Pure: when to auto-apply a profile from the key fob the car reports (PKC_USERPROFILEID, polled every
 * [CarProfiles.POLL_MS]). A value counts once it is the same for [STABLE_POLLS] polls in a row. Only a CHANGE of the
 * stable value counts (the first one after [State.baseline] was forgotten is only learned), and only for a slot with an
 * auto-apply profile. It fires in Park only (an unknown gear isn't Park) and never in Demo: a change seen while not
 * parked waits up to [PENDING_POLLS] polls for Park, then is dropped; in Demo it is dropped at once.
 */
object FobTrigger {
    const val STABLE_POLLS = 2
    const val PENDING_POLLS = 20

    data class State(
        /** The last stable fob value (null: none yet; the next stable value is learned without applying). */
        val baseline: Int? = null,
        val candidate: Int? = null,
        val count: Int = 0,
        val pending: Int? = null,
        val pendingAge: Int = 0,
    )

    data class Step(val state: State, val apply: Int?)

    fun step(s: State, reading: Int?, parked: Boolean, demo: Boolean, autoSlots: Set<Int>): Step {
        var st = if (reading == null) s.copy(candidate = null, count = 0)
            else if (reading == s.candidate) s.copy(count = s.count + 1) else s.copy(candidate = reading, count = 1)
        if (reading != null && st.count >= STABLE_POLLS && reading != st.baseline) {
            val learnOnly = st.baseline == null
            st = st.copy(baseline = reading, pending = if (!learnOnly && reading in autoSlots) reading else null, pendingAge = 0)
        }
        val p = st.pending ?: return Step(st, null)
        return when {
            demo -> Step(st.copy(pending = null, pendingAge = 0), null)
            p !in autoSlots -> Step(st.copy(pending = null, pendingAge = 0), null)
            parked -> Step(st.copy(pending = null, pendingAge = 0), p)
            st.pendingAge + 1 >= PENDING_POLLS -> Step(st.copy(pending = null, pendingAge = 0), null)
            else -> Step(st.copy(pendingAge = st.pendingAge + 1), null)
        }
    }

    /** Pure: parked for auto-apply: a known P, never Demo (null/unknown gear is not parked). */
    fun parked(gear: Gear?, demo: Boolean): Boolean = !demo && gear == Gear.P
}

/** The runtime: storage, reading the car, applying, and the fob watcher. */
object CarProfiles {
    private const val TAG = "CarProfiles"
    private const val PREFS = "car_profiles"
    private const val KEY_LIST = "profiles"
    private const val KEY_FOB = "fob_baseline"
    const val POLL_MS = 3_000L
    private const val IDLE_MS = 15_000L

    /** The status reading for each toggle (raw values; encodings unconfirmed). */
    val STATUS: Map<Control, String> = mapOf(
        Control.AC to "FISKER_BUS1_ECC_ACSTS",
        Control.AUTO to "FISKER_BUS1_ECC_AUTOSTS",
        Control.RECIRC to "FISKER_BUS1_ECC_CIRCSTS",
    )
    const val SEAT_TRACK = "FISKER_BUS1_DSMC_DRVRSEATTRACKPOSN"
    const val SEAT_HEIGHT = "FISKER_BUS1_DSMC_DRVRSEATHEIPOSN"
    const val SEAT_BACK = "FISKER_BUS1_DSMC_DRVRSEATBACKPOSN"
    val SEAT = listOf(SEAT_TRACK, SEAT_HEIGHT, SEAT_BACK)
    /** Which key fob / profile slot the keyless module reports. Read only: never written. */
    const val FOB = "FISKER_BUS2_PKC_USERPROFILEID"

    /** Everything this feature reads; all of it is shown "unconfirmed" (meaning not checked on the car yet). */
    val READS: List<String> = STATUS.values.toList() + SEAT + FOB
    val UNCONFIRMED: Set<String> = READS.toSet()

    private val _profiles = MutableStateFlow<List<CarProfileModel.Profile>>(emptyList())
    val profiles: StateFlow<List<CarProfileModel.Profile>> = _profiles.asStateFlow()
    @Volatile private var loaded = false

    /** The last auto-apply ("Anna · A/C: done …"), for the panel. */
    private val _lastAuto = MutableStateFlow<String?>(null)
    val lastAuto: StateFlow<String?> = _lastAuto.asStateFlow()

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun log(m: String) {
        runCatching { Log.i(TAG, m) }
        runCatching { DriveLog.add("Profiles: $m") }
    }

    fun load(c: Context): List<CarProfileModel.Profile> {
        if (!loaded) synchronized(this) {
            if (!loaded) { _profiles.value = CarProfileModel.decode(prefs(c).getString(KEY_LIST, null)); loaded = true }
        }
        return _profiles.value
    }

    private fun store(c: Context, list: List<CarProfileModel.Profile>) {
        _profiles.value = list
        prefs(c).edit().putString(KEY_LIST, CarProfileModel.encode(list)).apply()
    }

    /** Saves [p] (new or edited). Null when saved, otherwise why not. */
    fun save(c: Context, p: CarProfileModel.Profile): String? = synchronized(this) {
        val before = load(c).firstOrNull { it.id == p.id }
        val list = CarProfileModel.upsert(load(c), p) ?: return "At most ${CarProfileModel.MAX} profiles"
        // turning auto-apply on (or relinking) starts from the fob reported now: it won't fire for the fob already in
        if (p.autoApply && (before == null || !before.autoApply || before.fobSlot != p.fobSlot)) forgetFob(c)
        store(c, list)
        null
    }

    fun delete(c: Context, id: String) = synchronized(this) { store(c, CarProfileModel.delete(load(c), id)) }

    fun newId(): String = java.util.UUID.randomUUID().toString().take(8)

    // ---- reading the car (off the main thread) ----

    private fun readInt(name: String): Int? = runCatching {
        val p = VhalProps.byName[name] ?: return@runCatching null
        (VhalBridge.read(p) as? VhalBridge.Result.Ok)?.let { CarProfileModel.parseRaw(it.value) }
    }.getOrNull()

    /** What "Save current" captures: the three statuses (raw), the seat and the fob reported now. */
    data class Captured(val climate: CarProfileModel.Climate, val seat: CarProfileModel.Seat, val fob: Int?)

    fun capture(): Captured = Captured(
        CarProfileModel.Climate(acStatus = readInt(STATUS.getValue(Control.AC)), autoStatus = readInt(STATUS.getValue(Control.AUTO)),
            recircStatus = readInt(STATUS.getValue(Control.RECIRC))),
        readSeat(),
        readInt(FOB),
    )

    fun readSeat(): CarProfileModel.Seat = CarProfileModel.Seat(readInt(SEAT_TRACK), readInt(SEAT_HEIGHT), readInt(SEAT_BACK))

    fun readFob(): Int? = readInt(FOB)

    private fun demo(): Boolean = runCatching { org.oceanlive.nova.Demo.on.value }.getOrDefault(false)

    // ---- applying ----

    private val applying = AtomicBoolean(false)

    private val bridgeIo = object : CarProfilePlanner.Io {
        override fun readStatus(c: Control): Int? = STATUS[c]?.let(::readInt)
        override fun write(c: Control, value: Int): String? =
            (VhalBridge.writeClimate(c, value) as? VhalBridge.Result.Err)?.message
        override fun sleep(ms: Long) = Thread.sleep(ms)
    }

    data class Report(val profile: String, val items: List<CarProfilePlanner.ItemResult>, val refused: String? = null)

    /** Applies [p]'s climate (off the main thread; any gear, never Demo). One apply at a time. */
    fun apply(p: CarProfileModel.Profile, why: String = "button"): Report {
        if (demo()) return Report(p.name, emptyList(), "Not in Demo: there's no real car")
        if (!applying.compareAndSet(false, true)) return Report(p.name, emptyList(), "Already applying a profile")
        try {
            if (!VhalBridge.available()) return Report(p.name, emptyList(), "The car's climate isn't reachable")
            val items = CarProfilePlanner.run(p.climate, bridgeIo)
            // its place in the list, not its name: the owner may have typed a person's, and the Drive log can be sent in
            log("applied profile ${_profiles.value.indexOfFirst { it.name == p.name } + 1} ($why): " + items.joinToString { it.text }.ifEmpty { "nothing to do" })
            return Report(p.name, items)
        } finally {
            applying.set(false)
        }
    }

    // ---- auto-apply on fob ----

    @Volatile private var watcher: Thread? = null
    @Volatile private var fobState = FobTrigger.State()

    private fun forgetFob(c: Context) {
        fobState = FobTrigger.State()
        prefs(c).edit().remove(KEY_FOB).apply()
    }

    /** Starts the fob watcher once per process (ICC only). It reads the car only while a profile has auto-apply on. */
    fun startWatch(c: Context) {
        val app = c.applicationContext
        synchronized(this) {
            if (watcher != null) return
            val p = prefs(app)
            fobState = FobTrigger.State(baseline = if (p.contains(KEY_FOB)) p.getInt(KEY_FOB, 0) else null)
            watcher = Thread({ watchLoop(app) }, "CarProfiles").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
        }
    }

    private fun watchLoop(c: Context) {
        while (true) {
            val wait = runCatching { watchOnce(c) }.getOrDefault(IDLE_MS)
            try { Thread.sleep(wait) } catch (e: InterruptedException) { return }
        }
    }

    /** One poll; returns how long to wait before the next. */
    private fun watchOnce(c: Context): Long {
        val list = load(c)
        val slots = CarProfileModel.autoSlots(list)
        if (slots.isEmpty() || !VhalBridge.available()) return IDLE_MS
        val before = fobState
        val step = FobTrigger.step(before, readFob(), FobTrigger.parked(DogMode.gear(), demo()), demo(), slots)
        fobState = step.state
        if (step.state.baseline != before.baseline && step.state.baseline != null) {
            prefs(c).edit().putInt(KEY_FOB, step.state.baseline).apply()
            log("key fob reported: ${step.state.baseline}")
        }
        val slot = step.apply ?: return POLL_MS
        val p = CarProfileModel.forFob(list, slot) ?: return POLL_MS
        val r = apply(p, "key fob $slot, in Park")
        _lastAuto.value = "Applied \"${p.name}\" for key fob $slot: " +
            (r.refused ?: r.items.joinToString(" · ") { it.text }.ifEmpty { "nothing to do" })
        return POLL_MS
    }
}
