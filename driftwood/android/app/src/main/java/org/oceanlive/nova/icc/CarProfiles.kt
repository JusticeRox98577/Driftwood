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
import org.oceanlive.nova.ui.Lang
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Driver profiles for the car itself (the Climate screen's "Driver profiles", ui/CarProfilesPanel.kt): a driver's
 * preferred climate (A/C, AUTO, recirculation, both temperatures, fan, air direction, the vents, seat heat) and a snapshot
 * of their seat position, optionally linked to the key fob the car's keyless module reports. Driftwood's own drivers, with
 * their look and places, are in profile/; each of them may have one of these as theirs (Profile.climate there).
 *
 * Rules (unit-tested in CarProfilesTest):
 * - The only writes are climate presses through [VhalBridge.writeClimate] (icc/ClimateControl.kt's recipe), the set
 *   temperatures (ClimateControl.setTemp) and the vents (StockClimate.vent, once each, up-down then left-right). No new
 *   write path, no raw bridge commands. Any gear (ordinary climate controls), never Demo, never on the main thread.
 * - Temperatures, air and vents go out only when the car reads another value. AUTO, A/C, recirculation, fan and air stay as
 *   they are unless the windshield defrost is known to be off: the glass comes first.
 * - Never beside MAX A/C or a program of ten minutes (icc/ClimatePrograms.kt): that one ends first, one after the other
 *   ([ClimateActions.gate]). By itself, as a driver gets in, only when nobody in the car wanted another climate ([OwnClimate]).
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
        /** Both sides' set temperature in °C, on the half degree, as Driftwood sends it. */
        val driverC: Double? = null,
        val passengerC: Double? = null,
        /** The air direction, 1..5 (ClimateControl.Control.AIRFLOW). */
        val airflow: Int? = null,
        /** Where each vent pointed; one that wasn't read isn't there. */
        val vents: Map<StockClimate.Vent, Vent> = emptyMap(),
    ) {
        val isEmpty: Boolean get() = listOf(acStatus, autoStatus, recircStatus, fanLevel, driverSeatHeat, passengerSeatHeat, driverC, passengerC, airflow).all { it == null } && vents.isEmpty()
    }

    /** A vent's place in the car's own codes ([ClimateControl.VENT_CODES]); closed: [ClimateControl.VENT_CLOSED] left-right, nothing up-down. */
    data class Vent(val upDown: Int?, val leftRight: Int) {
        val closed: Boolean get() = leftRight == ClimateControl.VENT_CLOSED
        val valid: Boolean get() = if (closed) upDown == null else upDown != null && upDown in ClimateControl.VENT_CODES && leftRight in ClimateControl.VENT_CODES

        companion object {
            /** Pure: a vent from its two readings; null: not known, so it is left alone. */
            fun of(upDown: Int?, leftRight: Int?): Vent? = leftRight?.let { Vent(upDown.takeIf { leftRight != ClimateControl.VENT_CLOSED }, it) }?.takeIf { it.valid }
        }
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
        val mirrorAndWheel: PositionValues = emptyMap(),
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
            driverC = temp(p.climate.driverC), passengerC = temp(p.climate.passengerC),
            airflow = p.climate.airflow?.takeIf { it in Control.AIRFLOW.values },
            vents = p.climate.vents.filterValues { it.valid },
        ),
    )

    /**
     * Pure: the entry of [list] that is a driver's: their own ([own]), else one that no other driver has ([taken]) with their [key],
     * or with their [name]: saved before the drivers had one each.
     */
    fun of(list: List<Profile>, own: String?, taken: Set<String>, name: String, key: Int? = null): Profile? {
        val free = list.filter { it.id !in taken }
        return list.firstOrNull { it.id == own } ?: free.firstOrNull { key != null && it.fobSlot == key } ?: free.firstOrNull { it.name.equals(cleanName(name), ignoreCase = true) }
    }

    /**
     * Pure: [list] with [key] given to a driver (null: taken away): the driver's entry ([of], else a new one with [newId]), which
     * it is kept with, and the others changed, as one key is one driver's. Null: nothing to change.
     */
    fun giveKey(list: List<Profile>, own: String?, taken: Set<String>, name: String, key: Int?, newId: String): Pair<Profile, List<Profile>>? {
        val p = of(list, own, taken, name, key) ?: if (key == null) return null else Profile(newId, cleanName(name))
        return p.copy(fobSlot = key) to if (key == null) emptyList() else list.filter { it.fobSlot == key && it.id != p.id }.map { it.copy(fobSlot = null) }
    }

    /**
     * Pure: what a driver's "Save now" makes of [list]: their entry ([of]), else a new one, with the climate as it was [got]. Its
     * name, key and seat heat stay.
     */
    fun mine(list: List<Profile>, own: String?, taken: Set<String>, name: String, newId: String, got: CarProfiles.Captured): Profile {
        val p = of(list, own, taken, name) ?: Profile(newId, cleanName(name))
        return p.copy(climate = got.climate.copy(fanLevel = got.fan, driverSeatHeat = p.climate.driverSeatHeat, passengerSeatHeat = p.climate.passengerSeatHeat),
            seat = if (!p.seat.isEmpty || got.seat.isEmpty) p.seat else got.seat)
    }

    /** Pure: a set temperature as it may be sent; one the car can't have is left out. */
    fun temp(celsius: Double?): Double? = celsius?.takeIf { it in 15.0..35.0 }?.let { ClimateControl.sendableTemp(it) }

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
            p.climate.driverC?.let { put("dT", it) }; p.climate.passengerC?.let { put("pT", it) }; putOpt("air", p.climate.airflow)
            if (p.climate.vents.isNotEmpty()) put("vents", JSONObject().apply { for ((v, at) in p.climate.vents) put(v.name, "${at.upDown ?: 0},${at.leftRight}") })
        })
        put("seat", JSONObject().apply { putOpt("track", p.seat.track); putOpt("height", p.seat.height); putOpt("back", p.seat.back) })
        if (p.mirrorAndWheel.isNotEmpty()) put("positions", JSONObject().apply {
            p.mirrorAndWheel.forEach { (axis, value) -> put(axis.storageKey, value) }
        })
        p.autoSeatsOn?.let { put("aSeats", it) }
        putOpt("aSeatsLvl", p.autoSeatsLevel)
    }

    /** Pure: one profile from JSON; null when it has no id. */
    fun fromJson(o: JSONObject): Profile? {
        val id = o.optString("id", "").takeIf { it.isNotBlank() } ?: return null
        val c = o.optJSONObject("climate") ?: JSONObject()
        val s = o.optJSONObject("seat") ?: JSONObject()
        val vents = c.optJSONObject("vents")?.let { j ->
            StockClimate.Vent.entries.mapNotNull { v ->
                val (y, x) = j.optString(v.name).split(',').map { it.toIntOrNull() }.takeIf { it.size == 2 } ?: return@mapNotNull null
                Vent.of(y?.takeIf { it != 0 }, x)?.let { v to it }
            }.toMap()
        }.orEmpty()
        return sanitize(Profile(
            id = id, name = o.optString("name", ""), fobSlot = o.intOrNull("fob"), autoApply = o.optBoolean("auto", false),
            climate = Climate(c.intOrNull("ac"), c.intOrNull("autoSts"), c.intOrNull("recirc"), c.intOrNull("fan"),
                c.intOrNull("dSeat"), c.intOrNull("pSeat"),
                c.optDouble("dT").takeIf { it.isFinite() }, c.optDouble("pT").takeIf { it.isFinite() }, c.intOrNull("air"), vents),
            mirrorAndWheel = buildMap {
                val pos = o.optJSONObject("positions") ?: return@buildMap
                for (axis in DriverPositions.axes) if (axis.group != PositionGroup.SEAT)
                    pos.intOrNull(axis.storageKey)?.takeIf { it >= 0 }?.let { put(axis, it) }
            },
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
        abs(saved.toLong() - now) <= SEAT_TOLERANCE -> SeatMatch.MATCHES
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
 * recirculation; then fan, air and seat heat levels); [run] carries it out through an [Io] (the bridge at runtime, fakes in
 * tests), with both temperatures before the levels and the vents at the end. A toggle is pressed once at most, and never
 * without a fresh reading.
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
        /** The same with an air direction sent afterwards. */
        CHANGED_BY_AIR("changed by the air direction"),
        /** The windshield defrost is on: the air is what and where the driver needs it. */
        LEFT_TO_DEFROST("left alone, the windshield defrost is on"),
        /** It couldn't be read: it may be on. */
        LEFT_UNREAD("left alone, the windshield defrost can't be read"),
        FAILED("couldn't send"),
    }

    /** [control]: null for a temperature or a vent, which [name] names. */
    data class ItemResult(val control: Control?, val outcome: Outcome, val detail: String? = null, val name: String = control?.label.orEmpty()) {
        val text: String get() = "$name: ${outcome.text}" + (detail?.let { " ($it)" } ?: "")
        /** The same for the screen. */
        val said: String get() = Lang.t("$name: ${outcome.text}") + (detail?.let { " (${Lang.t(it)})" } ?: "")
    }

    /** What apply touches. [readStatus] reads the control's status straight from the car (null: no reading). */
    interface Io {
        fun readStatus(c: Control): Int?
        /** One press through VhalBridge.writeClimate; null when sent, otherwise why not. */
        fun write(c: Control, value: Int): String?
        fun sleep(ms: Long)
        /** Whether the windshield defrost is on; null: not read. */
        fun frontDefrost(): Boolean? = false
        /** The set temperature the car reads, and setting it (null when sent, otherwise why not). */
        fun readTemp(t: ClimateControl.Temp): Double? = null
        fun writeTemp(t: ClimateControl.Temp, celsius: Double): String? = "not here"
        /** The same for a vent. */
        fun readVent(v: StockClimate.Vent): CarProfileModel.Vent? = null
        fun writeVent(v: StockClimate.Vent, at: CarProfileModel.Vent): String? = "not here"
    }

    /** Pure: the steps for [t], in order; items left alone (null) are not there. */
    fun steps(t: CarProfileModel.Climate): List<Step> = buildList {
        t.autoStatus?.let { add(Step(Control.AUTO, it)) }
        t.acStatus?.let { add(Step(Control.AC, it)) }
        t.recircStatus?.let { add(Step(Control.RECIRC, it)) }
        t.fanLevel?.takeIf { it in Control.FAN.values }?.let { add(Step(Control.FAN, it)) }
        t.airflow?.takeIf { it in Control.AIRFLOW.values }?.let { add(Step(Control.AIRFLOW, it)) }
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
    fun run(t: CarProfileModel.Climate, io: Io): List<ItemResult> = air(t, io) + vents(t, io)

    /** All of it but the vents. */
    fun air(t: CarProfileModel.Climate, io: Io): List<ItemResult> {
        val results = runSteps(t, io).toMutableList()
        val autoAt = results.indexOfFirst { it.control == Control.AUTO }
        val autoTarget = t.autoStatus
        val fanSent = results.any { it.control == Control.FAN && it.outcome == Outcome.DONE }
        val airSent = results.any { it.control == Control.AIRFLOW && it.outcome == Outcome.DONE }
        if (autoAt >= 0 && autoTarget != null && (fanSent || airSent) &&
            results[autoAt].outcome.let { it == Outcome.DONE || it == Outcome.ALREADY }) {
            val after = io.readStatus(Control.AUTO)
            if (after != null && after != autoTarget) {
                results[autoAt] = ItemResult(Control.AUTO, if (fanSent) Outcome.CHANGED_BY_FAN else Outcome.CHANGED_BY_AIR, "reads $after, wanted $autoTarget")
            }
        }
        return results
    }

    private fun sent(name: String, err: String?) = if (err == null) ItemResult(null, Outcome.DONE, name = name) else ItemResult(null, Outcome.FAILED, err, name)

    /** Both temperatures. Linked, the passenger's follows the driver's: then it is sent whatever it read before. */
    private fun temps(t: CarProfileModel.Climate, io: Io): List<ItemResult> = buildList {
        var driverSent = false
        for ((side, to) in listOf(ClimateControl.Temp.DRIVER to t.driverC, ClimateControl.Temp.PASSENGER to t.passengerC)) {
            val c = CarProfileModel.temp(to) ?: continue
            val name = "${side.label} temperature"
            if (!driverSent && io.readTemp(side)?.let { ClimateControl.sendableTemp(it) } == c) { add(ItemResult(null, Outcome.ALREADY, name = name)); continue }
            add(sent(name, io.writeTemp(side, c)).also { if (side == ClimateControl.Temp.DRIVER) driverSent = it.outcome == Outcome.DONE })
        }
    }

    fun vents(t: CarProfileModel.Climate, io: Io): List<ItemResult> = t.vents.filterValues { it.valid }.map { (v, at) ->
        if (io.readVent(v) == at) ItemResult(null, Outcome.ALREADY, name = v.label) else sent(v.label, io.writeVent(v, at))
    }

    private fun runSteps(t: CarProfileModel.Climate, io: Io): List<ItemResult> {
        val (keys, levels) = steps(t).partition { it.toggle }
        // the seats have nothing to do with the glass
        val glass = if (steps(t).all { it.control in SEATS }) false else io.frontDefrost()
        fun step(s: Step) = if (glass == false || s.control in SEATS) runStep(s, io) else ItemResult(s.control, if (glass == null) Outcome.LEFT_UNREAD else Outcome.LEFT_TO_DEFROST)
        return keys.map(::step) + temps(t, io) + levels.map(::step)
    }
    private val SEATS = setOf(Control.DRIVER_SEAT_HEAT, Control.PASSENGER_SEAT_HEAT)

    private fun runStep(s: Step, io: Io): ItemResult =
        if (s.control == Control.AIRFLOW && io.readStatus(Control.AIRFLOW) == s.target) ItemResult(s.control, Outcome.ALREADY)
        else if (!s.toggle) {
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
    /** So long a changed key's climate may wait for the climate to come on. */
    private const val WAIT_MS = 60_000L
    /** And so long after the start's runs in Fisker's app ([StartRuns]): the readings settle, then one more look. */
    const val AFTER_RUNS_MS = OwnClimate.SETTLE_MS + 6_000L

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
    /** Whether two keys were seen to read differently in a car: so far only a 1 was read (docs/vhal-confirmed.md, A driver's own climate). Until then a key says who drives only for the driver it was chosen for, and is marked there. */
    const val KEY_CONFIRMED = false

    /** The temperatures, the air and the vents: read together, in one request. */
    private val AIR: List<String> = ClimateControl.Temp.entries.map { it.status } + ClimateControl.AIRFLOW_DRIVER_STATUS + LiveCatalog.FAN +
        LiveCatalog.CLIMATE_STATUS.getValue(Control.FRONT_DEFROST) + ClimateControl.VentControl.entries.flatMap { listOf(it.upDownStatus, it.leftRightStatus) }

    /** What is shown "unconfirmed" (meaning not checked on the car yet). */
    val UNCONFIRMED: Set<String> = (STATUS.values.toList() + SEAT + FOB).toSet()
    /** Everything this feature reads. */
    val READS: List<String> = UNCONFIRMED.toList() + AIR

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

    /**
     * What "Save current" captures: the climate as it reads, the seat and the fob reported now. [fan]: the fan's level, null
     * while AUTO sets it.
     */
    data class Captured(val climate: CarProfileModel.Climate, val seat: CarProfileModel.Seat, val fob: Int?, val fan: Int? = null)

    fun capture(): Captured {
        val props = AIR.mapNotNull { VhalProps.byName[it] }
        val raw = runCatching { VhalBridge.readBatch(props) }.getOrDefault(emptyList()).map { (it as? VhalBridge.Result.Ok)?.value }
        return captured(CarProfileModel.Climate(acStatus = readInt(STATUS.getValue(Control.AC)), autoStatus = readInt(STATUS.getValue(Control.AUTO)),
            recircStatus = readInt(STATUS.getValue(Control.RECIRC))), { n -> raw.getOrNull(AIR.indexOf(n)) }, readSeat(), readInt(FOB))
    }

    /**
     * Pure: [keys] with the temperatures, the air and the vents from the raw text of each reading ([at]). While AUTO is on or the
     * windshield defrost has the air, the air direction and the fan are the car's choice, not the driver's: left out.
     */
    internal fun captured(keys: CarProfileModel.Climate, at: (String) -> String?, seat: CarProfileModel.Seat, fob: Int?): Captured {
        val own = keys.autoStatus == 0 && ClimatePages.onOff(at(LiveCatalog.CLIMATE_STATUS.getValue(Control.FRONT_DEFROST))) != true
        fun code(name: String) = ClimatePages.intOf(at(name), 1..ClimateControl.VENT_CLOSED)
        return Captured(keys.copy(driverC = CarProfileModel.temp(ClimatePages.tempOf(at(ClimateControl.Temp.DRIVER.status))), passengerC = CarProfileModel.temp(ClimatePages.tempOf(at(ClimateControl.Temp.PASSENGER.status))),
            airflow = ClimatePages.intOf(at(ClimateControl.AIRFLOW_DRIVER_STATUS), Control.AIRFLOW.values).takeIf { own },
            vents = StockClimate.Vent.entries.mapNotNull { v -> CarProfileModel.Vent.of(code(v.control.upDownStatus), code(v.control.leftRightStatus))?.let { v to it } }.toMap()),
            seat, fob, ClimatePages.intOf(at(LiveCatalog.FAN), CarProfileModel.FAN_RANGE).takeIf { own })
    }

    fun readSeat(): CarProfileModel.Seat = CarProfileModel.Seat(readInt(SEAT_TRACK), readInt(SEAT_HEIGHT), readInt(SEAT_BACK))

    fun readFob(): Int? = readInt(FOB)

    private fun demo(): Boolean = runCatching { org.oceanlive.nova.Demo.on.value }.getOrDefault(false)

    // ---- applying ----

    private val applying = AtomicBoolean(false)

    private val bridgeIo = object : CarProfilePlanner.Io {
        override fun readStatus(c: Control): Int? = (STATUS[c] ?: LiveCatalog.CLIMATE_STATUS[c]?.takeIf { it in READS })?.let(::readInt)
        override fun write(c: Control, value: Int): String? =
            (VhalBridge.writeClimate(c, value) as? VhalBridge.Result.Err)?.message
        override fun sleep(ms: Long) = nap(ms)
        override fun frontDefrost(): Boolean? = ClimatePages.onOff((VhalBridge.read(LiveCatalog.CLIMATE_STATUS.getValue(Control.FRONT_DEFROST)) as? VhalBridge.Result.Ok)?.value)
        override fun readTemp(t: ClimateControl.Temp): Double? = ClimatePages.tempOf((VhalBridge.read(t.status) as? VhalBridge.Result.Ok)?.value)
        override fun writeTemp(t: ClimateControl.Temp, celsius: Double): String? = (ClimateControl.setTemp(t, celsius) as? VhalBridge.Result.Err)?.message
        override fun readVent(v: StockClimate.Vent): CarProfileModel.Vent? = CarProfileModel.Vent.of(readInt(v.control.upDownStatus), readInt(v.control.leftRightStatus))
        /** In line with the climate page's own presses: never two vents at once, and a finger on that page comes after this one. */
        override fun writeVent(v: StockClimate.Vent, at: CarProfileModel.Vent): String? {
            val q = java.util.concurrent.ArrayBlockingQueue<VhalBridge.Result>(1)
            if (at.closed) StockClimate.closeVent(v) { q.offer(it) }
            else StockClimate.vent(v, ClimateControl.ventPercent(at.leftRight)!!, ClimateControl.ventPercent(at.upDown)!!) { q.offer(it) }
            // no answer: the driver moved that one meanwhile, and theirs went out instead
            return (q.poll(VENT_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) as? VhalBridge.Result.Err)?.message
        }
    }
    private const val VENT_WAIT_MS = 3_000L

    /** The profile applied last, and when (time since boot): the same one isn't sent twice for one start. */
    @Volatile private var last: Pair<String, Long>? = null
    fun justApplied(id: String): Boolean = last?.let { it.first == id } == true && justApplied()
    /** Anybody's. */
    private fun justApplied(): Boolean = last?.let { clock() - it.second < 2 * 60_000L } == true

    data class Report(val profile: String, val items: List<CarProfilePlanner.ItemResult>, val refused: String? = null)

    @Volatile internal var nap: (Long) -> Unit = { Thread.sleep(it) }

    /**
     * A driver gets in, or a key does: watches from now on whether their saved climate may go out by itself ([OwnClimate]), one
     * request a look. [woke]: the screen came on again, which had gone dark at [darkSince] (time since boot).
     */
    class GetsIn(private val c: Context? = null, woke: Boolean = false, private val darkSince: Long? = null, byHand: Int = VhalBridge.byHand, done: Boolean = false) {
        private val rules = OwnClimate(byHand, woke, done)
        val next: OwnClimate.Next get() = rules.next
        val why: String get() = rules.why

        fun look(): OwnClimate.Next = rules.look(OwnClimate.Look(clock(), if (VhalBridge.available()) ClimatePrograms.read() else emptyMap(),
            runs = ClimatePrograms.running != null || ClimateActions.maxAc.value.engaged, byHand = VhalBridge.byHand, alone = VhalBridge.alone, starts = waits,
            door = darkSince != null && OpenWatch.engine.doorSince(darkSince))).also { if (it == OwnClimate.Next.LEAVE) goesOut() }

        /** A run in Fisker's app that is set for the start comes first ([StartRuns]). */
        val waits: Boolean get() = StartRuns.wait(c)

        /** It goes out now, or never at this start: kept before the first command. */
        internal fun goesOut() { c?.let(::settle) }

        companion object {
            /** The car started: what somebody set since this process began counts, and so does what went before if Driftwood itself had to start again. */
            fun atStart(c: Context): GetsIn = GetsIn(c, byHand = 0, done = settled(c))
        }
    }

    private const val KEY_SETTLED = "climate_settled_boot"
    @Volatile private var settledHere = false
    /** Whether the climate of this car start is settled: a driver's own went out, or somebody set it. */
    internal fun settled(c: Context): Boolean = prefs(c).getString(KEY_SETTLED, null) == BootId.now
    /** Written down at once, off the main thread: Driftwood may end the next moment. */
    internal fun settle(c: Context) {
        if (settledHere) return
        settledHere = settled(c) || prefs(c).edit().putString(KEY_SETTLED, BootId.now).commit()
    }
    /** As after a restart of Driftwood: only what was written down is left. */
    internal fun forgetForTest() { settledHere = false; last = null }
    private const val BUSY = "Already applying a profile"
    @Volatile internal var clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    /** [p]'s climate by itself, as [first] has watched since: once, or not at all, or not yet ([OwnClimate.Next.WAIT]). */
    fun byItself(p: CarProfileModel.Profile, first: GetsIn, why: String): Pair<OwnClimate.Next, Report?> {
        if (p.climate.isEmpty || demo() || justApplied(p.id)) return OwnClimate.Next.LEAVE to null
        val r = if (first.look() == OwnClimate.Next.SEND) VhalBridge.byItself { apply(p, why, first) } else null
        if (r?.refused == BUSY) return OwnClimate.Next.WAIT to null          // somebody else's goes out just now
        if (first.next == OwnClimate.Next.LEAVE) log("climate left alone ($why): ${first.why}")
        return first.next to r
    }

    /**
     * Applies [p]'s climate (off the main thread; any gear, never Demo). One apply at a time. MAX A/C or a program that runs, or
     * that still has to give the climate back, ends first, and the car gets the time to follow it; not while the windshield
     * defrost is on, or may be. [first]: it goes out by itself, and only if that still may be.
     */
    fun apply(p: CarProfileModel.Profile, why: String = "button", first: GetsIn? = null): Report {
        if (demo()) return Report(p.name, emptyList(), "Not in Demo: there's no real car")
        if (p.climate.isEmpty) return Report(p.name, emptyList())
        if (!applying.compareAndSet(false, true)) return Report(p.name, emptyList(), BUSY)
        try {
            if (!VhalBridge.available()) return Report(p.name, emptyList(), "The car's climate isn't reachable")
            // the vents go out where the climate page's do, which may wait for the gate: after it
            val items = synchronized(ClimateActions.gate) {
                if (first != null && first.look() != OwnClimate.Next.SEND) return Report(p.name, emptyList(), "Left alone: ${first.why}")
                if (bridgeIo.frontDefrost() == false) alone()?.let { return Report(p.name, emptyList(), it) }
                last = p.id to clock()
                first?.goesOut()
                CarProfilePlanner.air(p.climate, bridgeIo)
            } + CarProfilePlanner.vents(p.climate, bridgeIo)
            // its place in the list, not its name: the owner may have typed a person's, and the Drive log can be sent in
            log("applied profile ${_profiles.value.indexOfFirst { it.name == p.name } + 1} ($why): " + items.joinToString { it.text }.ifEmpty { "nothing to do" })
            return Report(p.name, items)
        } finally {
            applying.set(false)
        }
    }

    /** With the gate held: MAX A/C and the programs end and give the climate back; null, or why one of them couldn't. */
    private fun alone(): String? {
        val (program, why) = ClimatePrograms.makeWay(Long.MIN_VALUE)
        if (why != null) return why
        val (max, not) = ClimateActions.endMaxAc(Long.MIN_VALUE)
        if (not != null) return not
        // a key read before the car has followed would be pressed the wrong way
        if (program != null || max != null) nap(ClimateProgram.LAG_MS)
        return null
    }

    // ---- auto-apply on fob ----

    /** A key was changed, and its climate waits to go out: whose, what watches for it, and until when. */
    private class Waits(val slot: Int, val id: String, val first: GetsIn, var until: Long)
    private var waits: Waits? = null
    /** How often the climate had been set by hand when the key that was in before was last read. */
    private var byHandBefore = 0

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
            // only Driftwood started again (an update, a crash: CarStart.kt), or its first window comes long after the car's
            // start: the key is the one that was in already, so what it reads first is learned, and no profile is applied for it
            fobState = FobTrigger.State(baseline = if (CarStart.justNow(app) && p.contains(KEY_FOB)) p.getInt(KEY_FOB, 0) else null)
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
        if (before.pending == null && step.state.candidate.let { it == null || it == before.baseline }) byHandBefore = VhalBridge.byHand
        step.apply?.let { slot -> waits = CarProfileModel.forFob(list, slot)?.let { Waits(slot, it.id, GetsIn(c, byHand = byHandBefore), clock() + WAIT_MS) } }
        val w = waits ?: return POLL_MS
        if (w.first.waits) w.until = maxOf(w.until, clock() + AFTER_RUNS_MS)
        val p = CarProfileModel.forFob(list, w.slot)?.takeIf { it.id == w.id }
        // the driver was known already, by this key or by their phone (profile/WhoDrives.kt), or it has become too late
        if (p == null || justApplied() || clock() > w.until || !FobTrigger.parked(DogMode.gear(), demo())) { waits = null; return POLL_MS }
        val (next, r) = byItself(p, w.first, "key fob ${w.slot}, in Park")
        if (next == OwnClimate.Next.WAIT) return POLL_MS
        waits = null
        _lastAuto.value = if (r != null && r.refused == null) "Applied \"${p.name}\" for key fob ${w.slot}: " + r.items.joinToString(" · ") { it.said }.ifEmpty { "nothing to do" }
            else "\"${p.name}\" not applied for key fob ${w.slot}: ${r?.refused ?: w.first.why}"
        return POLL_MS
    }
}
