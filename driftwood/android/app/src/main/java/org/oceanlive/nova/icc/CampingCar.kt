package org.oceanlive.nova.icc

import org.oceanlive.nova.link.Gear
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** What the owner switched on for camping mode (Settings, "Camping mode"; remembered on the car). */
data class CampingOptions(
    /** Keep the car on with Workshop Mode (the owner's build, once it isn't locked, and confirmed at every start). */
    val keepOn: Boolean = false,
    /** The centre screen black at the lowest backlight; a touch wakes it. */
    val screenOff: Boolean = true,
    /** Ambient lighting off, interior lamps on their shortest timer. */
    val lightsOff: Boolean = false,
    /** Mute, and the chime and alert volumes at their lowest. */
    val quiet: Boolean = false,
    /** Keep the climate off recirculation. */
    val freshAir: Boolean = true,
    /** Dry mode: the A/C compressor on for this many minutes of every hour (0 off, [CampingCarLogic.DRY_ALWAYS] all the time). */
    val dryMinutes: Int = 0,
    val maxHours: Int = CampingCarLogic.DEFAULT_MAX_HOURS,
)

/** One part of camping mode, as the Camping screen lists it. */
enum class CampingPart(val label: String) {
    KEEP_ON("Car power"),
    AIR("Fresh air"),
    DRY("Dry mode"),
    SOUND("Sounds"),
    LIGHTS("Lights"),
    FOOTWELL("Footwell light"),
    PARKING_BRAKE("Parking brake"),
}

/** A part's state in words; [warn]: something the owner should look at. */
data class CampingLine(val text: String, val warn: Boolean = false)

/**
 * What the car read before camping mode changed it, kept until the car reads it again (saved on the car before each
 * write, so a restart of Driftwood still finds it). Empty: nothing to put back.
 */
data class CampingBefore(
    /** Driftwood asked for Workshop Mode: it must be turned off. */
    val workshop: Boolean = false,
    /** Driftwood muted the car (it wasn't muted before). */
    val mute: Boolean = false,
    val chime: Int? = null,
    val alert: Int? = null,
    /** The interior lamp timer, as the request that sets it (1..5). */
    val lampTimer: Int? = null,
    /** Ambient lighting was on, at this brightness (0..15). */
    val ambient: Int? = null,
    /** Driftwood turned the A/C on (dry mode). */
    val ac: Boolean = false,
    /** The climate was recirculating before Driftwood asked for fresh air. */
    val recirc: Boolean = false,
    /**
     * Driftwood asked the car not to power off (with Workshop Mode) and hasn't seen that request gone since. Driftwood
     * has nothing to send for it: Workshop Mode's off should end it, so this is only looked at and told to the owner.
     */
    val powerOff: Boolean = false,
    /**
     * What the car read right after a change where that isn't what was asked for (it has its own limits), by the record's
     * key ("chime", "alert", "lamp", "ambient"): so Driftwood's own value isn't taken for one that somebody set later.
     */
    val saw: Map<String, Int> = emptyMap(),
) {
    /** Nothing left to put back ([powerOff] isn't something Driftwood can put back). */
    val isEmpty: Boolean get() = copy(powerOff = false, saw = emptyMap()) == CampingBefore()

    fun encode(): String = buildList {
        if (workshop) add("workshop=1")
        if (mute) add("mute=1")
        chime?.let { add("chime=$it") }
        alert?.let { add("alert=$it") }
        lampTimer?.let { add("lamp=$it") }
        ambient?.let { add("ambient=$it") }
        if (ac) add("ac=1")
        if (recirc) add("recirc=1")
        if (powerOff) add("poweroff=1")
        for ((k, v) in saw) add("$k$SAW=$v")
    }.joinToString(";")

    companion object {
        private const val SAW = ".reads"

        /** Pure: a saved record; values outside what Driftwood may write back are dropped. */
        fun decode(s: String?): CampingBefore {
            val m = s.orEmpty().split(';').mapNotNull { e ->
                val i = e.indexOf('=')
                if (i <= 0) null else e.substring(i + 1).trim().toIntOrNull()?.let { e.substring(0, i).trim() to it }
            }.toMap()
            val w = VhalBridge.WriteRules
            return CampingBefore(
                workshop = m["workshop"] == 1, mute = m["mute"] == 1,
                chime = m["chime"]?.takeIf { it in w.VOLUME_RANGE }, alert = m["alert"]?.takeIf { it in w.VOLUME_RANGE },
                lampTimer = m["lamp"]?.takeIf { it in w.LAMP_TIMER_RANGE },
                ambient = m["ambient"]?.takeIf { it in w.AMBIENT_BRI_RANGE },
                ac = m["ac"] == 1, recirc = m["recirc"] == 1, powerOff = m["poweroff"] == 1,
                saw = m.filterKeys { it.endsWith(SAW) }.mapKeys { it.key.removeSuffix(SAW) },
            )
        }
    }
}

/** The pure decisions of camping mode's optional parts (CampingCarTest). */
object CampingCarLogic {
    const val DEFAULT_MAX_HOURS = 10
    val MAX_HOURS_RANGE = 1..24
    fun maxHours(v: Int): Int = v.coerceIn(MAX_HOURS_RANGE.first, MAX_HOURS_RANGE.last)

    const val NOT_CONFIRMED = "not confirmed on this car yet"

    // ---- the values that are written ----

    /** The quietest chime and alert volume, and the interior lamps' shortest timer (Fisker's "off"). */
    const val QUIETEST = 0
    const val LAMP_TIMER_SHORTEST = 1

    /**
     * Pure: the request that sets the interior lamp timer back to what the body computer reports ([status] 0 = off ..
     * 4 = 1 min; Fisker sends one more than it reads). Null: not a value Fisker's app knows, so it isn't changed.
     */
    fun lampRequest(status: Int?): Int? = status?.takeIf { it in 0..4 }?.plus(1)

    // ---- fresh air ----

    /** Fresh air is asked for at most this often in [AIR_WINDOW_MS]; then the owner is warned. */
    const val AIR_MAX = 3
    const val AIR_WINDOW_MS = 10 * 60_000L
    /**
     * ICC_ECCINTEXTCIRCREQ is a button press (Fisker sends 1 for on and for off): it is pressed only while the car reads
     * recirculating, and never again before the reading had time to follow.
     */
    const val AIR_GAP_MS = 10_000L

    enum class Air { FRESH, UNKNOWN, REQUEST, WAIT, WARN }

    /** Pure: the presses still inside [AIR_WINDOW_MS]. */
    fun airRecent(presses: List<Long>, now: Long): List<Long> = presses.filter { now - it in 0 until AIR_WINDOW_MS }

    /** Pure: one check of ECC_CIRCSTS ([recirc]: true recirculating, null not read). */
    fun air(recirc: Boolean?, presses: List<Long>, now: Long): Air {
        val recent = airRecent(presses, now)
        return when {
            recirc == null -> Air.UNKNOWN
            !recirc -> Air.FRESH
            recent.isNotEmpty() && now - recent.max() < AIR_GAP_MS -> Air.WAIT
            recent.size >= AIR_MAX -> Air.WARN
            else -> Air.REQUEST
        }
    }

    const val AIR_CLIMATE_OFF = "The climate is off and set to recirculate, so no fresh air comes in. Keep a window slightly open."
    const val AIR_WARNING = "The car keeps recirculating the cabin air. Open a window a little, or press the recirculation button."

    // ---- dry mode ----

    const val DRY_ALWAYS = 60
    val DRY_CHOICES = listOf(0, 10, 20, 30, DRY_ALWAYS)
    const val DRY_GAP_MS = 10_000L
    /** A/C presses in one on or off phase: one, and one more if the car didn't follow. */
    const val DRY_PRESSES = 2

    fun dryMinutes(v: Int): Int = v.takeIf { it in DRY_CHOICES } ?: 0

    fun dryLabel(minutes: Int): String = when (minutes) {
        0 -> "Off"; DRY_ALWAYS -> "All the time"; else -> "$minutes min each hour"
    }

    /** Pure: whether the A/C should run now, [sinceMs] after the start. */
    fun dryWanted(sinceMs: Long, minutes: Int): Boolean =
        minutes >= DRY_ALWAYS || (minutes > 0 && (sinceMs.coerceAtLeast(0) / 60_000) % 60 < minutes)

    /**
     * Dry mode's memory. [want]: the phase (null before the first check); [settled]: the car reached it once (from then
     * on the owner's own A/C presses are left alone until the next phase); [presses], [pressedAt]: this phase's presses.
     */
    data class Dry(val want: Boolean? = null, val settled: Boolean = false, val presses: Int = 0, val pressedAt: Long? = null)

    /**
     * Pure: one check: the new memory and whether to press A/C (ICC_ACSWTREQ is a toggle: pressed only when ECC_ACSTS
     * reads the opposite of what is wanted). [ours]: Driftwood turned the A/C on; an A/C the owner had on is never
     * turned off. [climateOn] false: the climate is off, nothing is pressed (the press would turn it on).
     */
    fun dry(s: Dry, wanted: Boolean, ac: Boolean?, climateOn: Boolean?, ours: Boolean, now: Long): Pair<Dry, Boolean> {
        val d = if (s.want == wanted) s else Dry(want = wanted)
        if (ac == null) return d to false
        if (ac == wanted) return d.copy(settled = true) to false
        if (d.settled || climateOn == false || (!wanted && !ours)) return d to false
        if (d.presses >= DRY_PRESSES || (d.pressedAt != null && now - d.pressedAt < DRY_GAP_MS)) return d to false
        return d.copy(presses = d.presses + 1, pressedAt = now) to true
    }

    // ---- words ----

    /** Pure: the footwell light's reading before and after the lights were switched off. */
    fun footwellText(before: Int?, after: Int?): String = when {
        before == null || after == null -> "The car doesn't report it"
        after < before -> "Dropped from $before to $after ($NOT_CONFIRMED)"
        else -> "Didn't drop: $before before, $after now ($NOT_CONFIRMED)"
    }

    /**
     * Pure: the parking brake's own code (read-only, never written). [applied]: what it reads with the brake on; not
     * known yet on this car (null), so the number is shown as it is.
     */
    fun parkingBrakeText(code: Int?, applied: Int? = GatedWrites.epbApplied): String = when {
        code == null -> "The car doesn't report it. Check the parking brake lamp"
        applied == null -> "The car reports code $code (its meaning is $NOT_CONFIRMED). Check the parking brake lamp"
        code == applied -> "The car reads it on. Check its lamp too"
        else -> "The car doesn't read it on (code $code). Set it before you rest"
    }

    /** Pure: one changed value in words: "12 to 0", or that the reading didn't follow. */
    fun changeText(name: String, before: Int, want: Int, reads: Int?): String = when (reads) {
        want -> "$name $before to $want"
        null -> "$name set to $want (no reading back; $NOT_CONFIRMED)"
        else -> "$name reads $reads, asked for $want ($NOT_CONFIRMED)"
    }

    const val SOUND_NOTE = "The car's own safety warnings may still sound"

    /** Pure: what [b] still has to put back, in words; null when nothing is left. [late]: see [CampingCar.putBack]. */
    fun notBack(b: CampingBefore, late: Boolean = false): String? {
        val parts = buildList {
            if (b.mute) add("mute")
            if (b.chime != null) add("chimes")
            if (b.alert != null) add("alerts")
            if (b.workshop) add("Workshop Mode")
            if (b.lampTimer != null) add("interior lamps")
            if (b.ambient != null) add("ambient lighting")
            if (b.ac) add("A/C")
            if (b.recirc) add("recirculation")
        }
        if (parts.isEmpty()) return null
        return "Not back to normal yet: ${parts.joinToString(", ")}. Driftwood keeps trying. Check them before you drive." +
            if (late && b.mute) " $LATE_MUTE" else ""
    }

    /** The mute of a camping mode that ended this long ago (or before the car's last start) is only undone in Park. */
    const val LATE_MS = 10 * 60_000L
    /** Pure: whether that end is long ago. [endedAt]: on this start's clock; null: before the car's last start, or not known. */
    fun late(endedAt: Long?, now: Long): Boolean = endedAt == null || now - endedAt !in 0..LATE_MS
    const val LATE_MUTE = "The car is still muted from camping mode; Driftwood turns the sound back on in Park."
    const val LATE_MUTE_OFF = "The car was still muted from camping mode. Its sound is on again."

    /** Said when Workshop Mode reads off but the request that came with it (don't power off) still stands. */
    const val POWER_OFF_NOTE = "Workshop Mode is off, but the car may still be told not to power down. Check that it powers " +
        "down by itself, usually after about 10 minutes, before you leave it."
}

/**
 * Camping mode's optional parts on a car with the vehicle-data bridge (icc/CampingMode.kt runs it): Workshop Mode to
 * keep the car on, fresh air, dry mode, quiet sounds, lights off, and the parking brake's status.
 *
 * Rules, tested in CampingCarTest:
 * - Only existing, checked writers: GatedWrites.workshopOn / workshopOff (its single writer), VhalBridge.writeProp
 *   (WriteRules' values), writeAmbientOff / writeAmbient, writeClimate. Fisker's own encodings (see each constant).
 * - Everything that changes the car needs known Park at that moment (VhalBridge.gear) and Workshop Mode a fresh tap.
 *   Putting the old value back and turning Workshop Mode off go out in any gear; the climate's two toggles (Driftwood's
 *   own A/C and recirculation) only in Park, with front defrost off. A value somebody else set meanwhile stays.
 * - A value is changed only when the car reports what it is now (else there'd be nothing to put back). That is saved
 *   first ([save]; not saved: not written), then written, then read back. Every write is logged.
 * - Something counts as put back only once the car reads the old value again; until then the record stays and
 *   [putBack] is called again.
 * - The toggles (A/C, recirculation) are pressed only while the car reads the opposite, never blind, and never while
 *   the climate reads off (a press can switch it on).
 * - The parking brake is only read.
 */
class CampingCar(
    loaded: CampingBefore = CampingBefore(),
    /** Saves the record on the car; false: it couldn't be saved. */
    private val save: (CampingBefore) -> Boolean,
    private val now: () -> Long,
    private val sleep: (Long) -> Unit,
    private val log: (String) -> Unit,
    private val publish: (Map<CampingPart, CampingLine>) -> Unit = {},
) {
    private val L = CampingCarLogic
    private val W = VhalBridge.WriteRules
    private val lock = ReentrantLock()

    /** What still has to be put back. */
    @Volatile var before: CampingBefore = loaded
        private set
    /** Something still has to be put back. */
    val pending: Boolean get() = !before.isEmpty

    /** Camping mode keeps the ambient lighting off: AmbientLightRunner must not switch it on again. */
    @Volatile var holdsAmbient: Boolean = loaded.ambient != null
        private set

    private val lines = LinkedHashMap<CampingPart, CampingLine>()
    private var presses: List<Long> = emptyList()
    private var airSeen = false
    /** The warning given since the air last read fresh. */
    private var airWarned: String? = null
    private var airReading: Boolean? = null
    private var dry = CampingCarLogic.Dry()
    private var footwellBefore: Int? = null
    /** Workshop Mode came up and camping mode counts on it. */
    private var kept = false
    private var workshopMisses = 0
    private var workshopUnread = 0
    /** When Workshop Mode's off was last taken by the bridge, until the car reads it off (null: not sent). */
    private var workshopOffAt: Long? = null
    private var ambientRetries = 0
    /** Driftwood's last A/C "on" press that the car hasn't followed yet. */
    private var acOnAt: Long? = null
    /** [climateBack]'s presses for this end. */
    private var acBack = Presses()
    private var recircBack = Presses()
    /** What the last [putBack] left unfinished: whether its write went out, and what the car read then. */
    private val tried = HashMap<String, Tried>()

    private data class Presses(val count: Int = 0, val at: Long? = null)
    private data class Tried(val sent: Boolean, val saw: Int?)

    private fun line(p: CampingPart, text: String, warn: Boolean = false) {
        val n = CampingLine(text, warn)
        val changed = synchronized(lines) { if (lines[p] == n) false else { lines[p] = n; true } }
        if (changed) publish(snapshot())
    }

    fun snapshot(): Map<CampingPart, CampingLine> = synchronized(lines) { lines.toSortedMap().toMap() }

    /** Remembers [b] before the write it is for; false (and nothing kept): it couldn't be saved, so nothing may be sent. */
    private fun keep(b: CampingBefore): Boolean {
        val old = before
        before = b
        if (save(b)) return true
        before = old
        log("couldn't save what to put back: nothing is changed")
        return false
    }

    private fun forget(b: CampingBefore) { before = b; if (!save(b)) log("couldn't save what is left to put back") }

    private fun readInt(name: String): Int? = VhalProps.byName[name]?.let { num(VhalBridge.read(it)) }?.toInt()
    private fun num(r: VhalBridge.Result?): Double? = (r as? VhalBridge.Result.Ok)?.value?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }

    private fun parked(): Boolean = VhalBridge.gear() == Gear.P && !VhalBridge.demo()

    private fun short(name: String) = name.removePrefix("FISKER_BUS1_")

    /** Reads [status] until it says [want] (up to 2 s); its last reading. */
    private fun readBack(status: String, want: (Int) -> Boolean): Int? {
        var v: Int? = null
        for (i in 0 until READBACK_TRIES) {
            sleep(READBACK_MS)
            v = readInt(status)
            if (v != null && want(v)) return v
        }
        return v
    }

    private sealed interface Change {
        /** Sent; [reads]: what the car reported afterwards (null: not read). */
        data class Sent(val reads: Int?) : Change
        data class NotSent(val why: String) : Change
    }

    /** Pure: a refusal, before anything went out ("sent, no answer" may have been carried out). */
    private fun refused(r: VhalBridge.Result.Err): Boolean = r.message.startsWith("refused") || r.message == "not on the main thread"

    /**
     * One head-unit setting, Park only: [old] is saved and may be written back in any gear, then [value] is sent and
     * [status] read back until it says [reads]; [saw] keeps a reading that says something else.
     */
    private fun change(prop: String, value: Int, old: Int, status: String, reads: (Int) -> Boolean,
                       with: (CampingBefore) -> CampingBefore, without: (CampingBefore) -> CampingBefore,
                       saw: (CampingBefore, Int) -> CampingBefore = { b, _ -> b }): Change {
        if (!parked()) { log("${short(prop)} not changed: only in Park"); return Change.NotSent("only in Park") }
        if (!keep(with(before))) return Change.NotSent(NOT_SAVED)
        VhalBridge.armRestore(prop, old.toString())
        val r = VhalBridge.writeProp(VhalProps.byName.getValue(prop), value.toString())
        if (r is VhalBridge.Result.Err) {
            log("${short(prop)} $old to $value -> ${r.text()}")
            if (refused(r)) { VhalBridge.armRestore(prop, null); forget(without(before)) }
            return Change.NotSent(r.message)
        }
        val got = readBack(status, reads)
        log("${short(prop)} $old to $value -> ${r.text()}, ${short(status)} reads ${got ?: "nothing"}")
        if (got != null && !reads(got)) forget(saw(before, got))
        return Change.Sent(got)
    }

    // ---- the start ----

    /** A new run: its counters start afresh (before its first [tick], which may come before [apply]). */
    fun begin() = lock.withLock {
        synchronized(lines) { lines.clear() }
        presses = emptyList(); airSeen = false; airWarned = null; airReading = null; dry = CampingCarLogic.Dry()
        footwellBefore = null; kept = false; workshopMisses = 0; workshopUnread = 0; workshopOffAt = null; ambientRetries = 0
        acOnAt = null; acBack = Presses(); recircBack = Presses(); tried.clear()
    }

    /**
     * Applies what [o] asks for, once, right after camping mode started (off the main thread; Workshop Mode may take
     * 10 s to answer). [v12Known]: the 12 V battery can be watched. Stops between two steps when [active] turns false;
     * [putBack] then waits for this and undoes it.
     */
    fun apply(o: CampingOptions, agreed: Boolean, token: GatedWrites.Token?, v12Known: Boolean, active: () -> Boolean) = lock.withLock {
        if (o.keepOn && active()) keepOn(agreed, token, v12Known, active)
        if (o.quiet && active()) quiet(active)
        if (o.lightsOff && active()) lights(active)
    }

    private fun keepOn(agreed: Boolean, token: GatedWrites.Token?, v12Known: Boolean, active: () -> Boolean) {
        if (!v12Known) {
            log("not kept on: the 12 V battery can't be read")
            line(CampingPart.KEEP_ON, "Not kept on: Driftwood can't read the 12 V battery, so it can't watch it. $CAN_POWER_DOWN", warn = true)
            return
        }
        line(CampingPart.KEEP_ON, "Asking for Workshop Mode…")
        val powerOffWas = before.powerOff
        // saved first: whatever happens next, it gets turned off
        if (!keep(before.copy(workshop = true, powerOff = true))) {
            line(CampingPart.KEEP_ON, "Not kept on: $NOT_SAVED. $CAN_POWER_DOWN", warn = true)
            return
        }
        val o = GatedWrites.workshopOn(agreed, token, active)
        if (!GatedWrites.powerOffAsked && !powerOffWas) forget(before.copy(powerOff = false))
        if (o is GatedWrites.Outcome.Done) {
            kept = true
            log("Workshop Mode on (${GatedWrites.feedbackText(readInt(GatedWrites.WORKSHOP_FEEDBACK))})")
            line(CampingPart.KEEP_ON, KEPT_ON)
            return
        }
        val why = when (o) { is GatedWrites.Outcome.Refused -> o.why; is GatedWrites.Outcome.Failed -> o.why; else -> "" }
        log("not kept on: $why")
        // refused before anything went out: nothing to undo; anything else is turned off (again) until the car reads it off
        val off = if (o is GatedWrites.Outcome.Refused && !GatedWrites.workshopAsked) { forget(before.copy(workshop = false)); true }
            else workshopOff("camping mode: Workshop Mode didn't come up")
        line(CampingPart.KEEP_ON, "Not kept on: $why. ${if (off) CAN_POWER_DOWN else MAY_BE_ON}", warn = true)
    }

    private fun quiet(active: () -> Boolean) {
        val said = ArrayList<String>()
        when (val m = readInt(W.MUTE_STATUS)) {
            null -> said += "Mute can't be read, left alone"
            0 -> {
                val c = change(W.MUTE_SET, 1, 0, W.MUTE_STATUS, { it != 0 }, { it.copy(mute = true) }, { it.copy(mute = false) })
                said += when {
                    c is Change.NotSent -> "Not muted (${c.why})"
                    c is Change.Sent && c.reads != null && c.reads != 0 -> "Muted"
                    else -> "Mute sent (${L.NOT_CONFIRMED})"
                }
            }
            else -> { log("already muted (${short(W.MUTE_STATUS)} $m)"); said += "Already muted" }
        }
        if (active()) said += volume("Chimes", W.CHIME_VOLUME_SET, W.CHIME_VOLUME_STATUS, "chime") { b, v -> b.copy(chime = v) }
        if (active()) said += volume("Alerts", W.ALERT_VOLUME_SET, W.ALERT_VOLUME_STATUS, "alert") { b, v -> b.copy(alert = v) }
        line(CampingPart.SOUND, said.joinToString(". ") + ". ${L.SOUND_NOTE}.")
    }

    private fun volume(name: String, set: String, status: String, key: String, keep: (CampingBefore, Int?) -> CampingBefore): String {
        val old = readInt(status)
        if (old == null || old !in W.VOLUME_RANGE) { log("$name volume reads ${old ?: "nothing"}: left alone"); return "$name volume can't be read, left alone" }
        if (old == L.QUIETEST) return "$name already at the lowest"
        return when (val c = change(set, L.QUIETEST, old, status, { it == L.QUIETEST }, { keep(it, old) }, { keep(it, null) },
            { b, v -> b.copy(saw = b.saw + (key to v)) })) {
            is Change.NotSent -> "$name not changed (${c.why})"
            is Change.Sent -> L.changeText(name, old, L.QUIETEST, c.reads)
        }
    }

    private fun lights(active: () -> Boolean) {
        val said = ArrayList<String>()
        footwellBefore = readInt(FOOTWELL)
        holdsAmbient = true                                          // Driftwood's own ambient lighting stays quiet meanwhile
        said += ambientOff()
        if (active()) {
            val status = readInt(W.LAMP_TIMER_STATUS)
            val old = L.lampRequest(status)
            said += when (old) {
                null -> { log("interior lamp timer reads ${status ?: "nothing"}: left alone"); "Interior lamp timer can't be read, left alone" }
                L.LAMP_TIMER_SHORTEST -> "Interior lamps already on the shortest timer"
                else -> {
                    val c = change(W.LAMP_TIMER_SET, L.LAMP_TIMER_SHORTEST, old, W.LAMP_TIMER_STATUS, { L.lampRequest(it) == L.LAMP_TIMER_SHORTEST },
                        { it.copy(lampTimer = old) }, { it.copy(lampTimer = null) },
                        { b, v -> L.lampRequest(v)?.let { b.copy(saw = b.saw + ("lamp" to it)) } ?: b })
                    when {
                        c is Change.NotSent -> "Interior lamp timer not changed (${c.why})"
                        c is Change.Sent && L.lampRequest(c.reads) == L.LAMP_TIMER_SHORTEST -> "Interior lamps on the shortest timer"
                        else -> "Interior lamp timer sent (${L.NOT_CONFIRMED})"
                    }
                }
            }
        }
        val after = readInt(FOOTWELL)
        log("footwell light ${footwellBefore ?: "unread"} to ${after ?: "unread"}")
        line(CampingPart.LIGHTS, said.joinToString(". ") + ".")
        line(CampingPart.FOOTWELL, L.footwellText(footwellBefore, after))
    }

    private fun ambientOff(): String {
        val status = readInt(W.AMBIENT_STATUS)
        val bri = readInt(W.AMBIENT_BRI_STATUS)
        if (status == null) { log("ambient lighting can't be read: left alone"); return "Ambient lighting can't be read, left alone" }
        if (status != 1) return "Ambient lighting already off"
        if (bri == null || bri !in W.AMBIENT_BRI_RANGE) {
            log("ambient lighting is on but its brightness reads ${bri ?: "nothing"}: left alone")
            return "Ambient lighting's brightness can't be read, left alone"
        }
        if (!keep(before.copy(ambient = bri))) return "Ambient lighting not changed ($NOT_SAVED)"
        val r = VhalBridge.writeAmbientOff()
        if (r is VhalBridge.Result.Err) {
            log("ambient lighting off -> ${r.text()}")
            if (refused(r)) forget(before.copy(ambient = null))
            return "Ambient lighting not changed (${r.message})"
        }
        var after = readBack(W.AMBIENT_STATUS) { it != 1 }
        log("ambient lighting off (was $bri) -> ${r.text()}, ${short(W.AMBIENT_STATUS)} reads ${after ?: "nothing"}")
        if (after == null) return "Ambient lighting off sent (${L.NOT_CONFIRMED})"
        if (after != 1) return "Ambient lighting off"
        // the car kept it on: the lowest brightness instead (0..15 read back exactly on the owner's car)
        val d = VhalBridge.writeProp(VhalProps.byName.getValue(W.AMBIENT_BRI_SET), "0")
        after = readBack(W.AMBIENT_BRI_STATUS) { it == 0 }
        log("ambient brightness 0 -> ${d.text()}, ${short(W.AMBIENT_BRI_STATUS)} reads ${after ?: "nothing"}")
        if (after != null && after != 0) forget(before.copy(saw = before.saw + ("ambient" to after)))
        return if (after == 0) "Ambient lighting at its lowest" else "Ambient lighting didn't go off (${L.NOT_CONFIRMED})"
    }

    // ---- every guard check ----

    /**
     * One guard check (icc/CampingMode.kt, every 5 s while it runs and in Park): reads the parts, keeps fresh air and
     * dry mode going, notices Workshop Mode ending. Skipped while [apply] or [putBack] runs. Returns a new warning for
     * the owner (the screen wakes for it), or null. [active] is asked again once the lock is held: nothing is pressed
     * after [putBack].
     */
    fun tick(o: CampingOptions, sinceMs: Long, active: () -> Boolean = { true }): String? {
        if (!lock.tryLock()) return null
        try {
            if (!active()) return null
            val res = VhalBridge.readBatch(TICK_PROPS)
            fun int(name: String): Int? = num(res.getOrNull(TICK_NAMES.indexOf(name)))?.toInt()
            fun onOff(name: String): Boolean? = when (int(name)) { 1 -> true; 0 -> false; else -> null }
            var warning: String? = null
            if (o.freshAir) warning = airTick(onOff(CIRCULATION)?.not(), onOff(DogModeLogic.CLIMATE_ON))
            if (o.dryMinutes > 0) dryTick(o, sinceMs, onOff(AC), onOff(DogModeLogic.CLIMATE_ON))
            if (before.workshop) workshopTick(int(GatedWrites.WORKSHOP_FEEDBACK))?.let { warning = it }
            if (o.lightsOff) {
                if (footwellBefore != null) line(CampingPart.FOOTWELL, L.footwellText(footwellBefore, int(FOOTWELL)))
                if (before.ambient != null && int(W.AMBIENT_STATUS) == 1 && int(W.AMBIENT_BRI_STATUS) != 0 && ambientRetries < AMBIENT_RETRIES) {
                    ambientRetries++
                    log("ambient lighting is on again: off -> ${VhalBridge.writeAmbientOff().text()}")
                }
            }
            line(CampingPart.PARKING_BRAKE, L.parkingBrakeText(int(PARKING_BRAKE)))
            return warning
        } finally {
            lock.unlock()
        }
    }

    private fun airTick(recirc: Boolean?, climateOn: Boolean?): String? {
        val t = now()
        presses = L.airRecent(presses, t)
        if (recirc != airReading) { log("air: ${if (recirc == null) "can't be read" else if (recirc) "recirculating" else "fresh air"}"); airReading = recirc }
        // what it was before Driftwood's first press (not saved: asked again at the next check, and nothing is pressed)
        if (recirc != null && !airSeen) {
            if (recirc && !keep(before.copy(recirc = true))) { line(CampingPart.AIR, L.AIR_WARNING, warn = true); return airWarning(L.AIR_WARNING) }
            airSeen = true
        }
        // the press can switch the climate on: not while it reads off (it blows no air then either)
        if (recirc == true && climateOn == false) { line(CampingPart.AIR, L.AIR_CLIMATE_OFF, warn = true); return airWarning(L.AIR_CLIMATE_OFF) }
        when (L.air(recirc, presses, t)) {
            CampingCarLogic.Air.FRESH -> { airWarned = null; line(CampingPart.AIR, "The car reads fresh air from outside") }
            CampingCarLogic.Air.UNKNOWN ->
                line(CampingPart.AIR, "Driftwood can't read the air setting. Keep a window slightly open.", warn = true)
            CampingCarLogic.Air.WAIT -> {}
            CampingCarLogic.Air.REQUEST -> {
                if (!parked()) return null
                presses = presses + t
                val r = VhalBridge.writeClimate(ClimateControl.Control.RECIRC, 1)
                log("recirculating: asked for fresh air (${presses.size} of ${L.AIR_MAX}) -> ${r.text()}")
                line(CampingPart.AIR, "The car was recirculating: asked for fresh air (${presses.size} of ${L.AIR_MAX})")
            }
            CampingCarLogic.Air.WARN -> {
                line(CampingPart.AIR, L.AIR_WARNING, warn = true)
                return airWarning(L.AIR_WARNING)
            }
        }
        return null
    }

    /** [text] for the owner, once until the air reads fresh again. */
    private fun airWarning(text: String): String? {
        if (airWarned == text) return null
        airWarned = text
        log("still recirculating (${presses.size} tries): owner warned")
        return text
    }

    private fun dryTick(o: CampingOptions, sinceMs: Long, ac: Boolean?, climateOn: Boolean?) {
        val wanted = L.dryWanted(sinceMs, o.dryMinutes)
        if (ac == true) acOnAt = null                                // it followed the "on" press
        val (next, press) = L.dry(dry, wanted, ac, climateOn, before.ac, now())
        if (press && parked()) {
            val had = before.ac
            if (wanted && !had && !keep(before.copy(ac = true))) { line(CampingPart.DRY, "A/C not changed: $NOT_SAVED"); return }
            dry = next
            val r = VhalBridge.writeClimate(ClimateControl.Control.AC, 1)
            log("dry mode: A/C ${if (wanted) "on" else "off"} -> ${r.text()}")
            if (wanted && r is VhalBridge.Result.Err && refused(r)) { if (!had) forget(before.copy(ac = false)) }      // nothing went out
            else if (wanted) acOnAt = now()
        } else if (!press) {
            if (next.settled && !dry.settled) log("dry mode: the A/C reads ${if (wanted) "on" else "off"}")
            dry = next
            if (!wanted && ac == false && before.ac && !acComing()) forget(before.copy(ac = false))     // off again: nothing left to undo
        }
        line(CampingPart.DRY, when {
            ac == null -> "Driftwood can't read the A/C, so nothing is changed"
            climateOn == false -> "The climate is off, so nothing is changed"
            wanted && ac -> "A/C on to dry the air (${L.dryLabel(o.dryMinutes).lowercase()})"
            wanted && dry.presses > 0 -> "Asked for A/C; the car reads off"
            wanted -> "The A/C reads off"
            ac -> "The A/C reads on"
            else -> "A/C off until its next ${o.dryMinutes} min"
        })
    }

    /** An A/C "on" press of Driftwood's may still arrive: an "off" reading isn't the last word yet. */
    private fun acComing(): Boolean = recent(acOnAt, CampingCarLogic.DRY_GAP_MS)

    private fun recent(at: Long?, ms: Long): Boolean = at != null && now() - at < ms

    private fun workshopTick(feedback: Int?): String? {
        if (!kept) {                                                 // it was to be off already: tried again until the car reads it off
            val off = workshopOff("camping mode: Workshop Mode isn't in use")
            line(CampingPart.KEEP_ON, if (off) "Not kept on. $CAN_POWER_DOWN" else "Not kept on. $MAY_BE_ON", warn = true)
            return null
        }
        if (feedback == null) {                                      // one missed read is nothing; the bridge itself is the guard's check
            if (++workshopUnread != UNREAD_CHECKS) return null
            log("Workshop Mode can't be read any more")
            line(CampingPart.KEEP_ON, CANT_TELL, warn = true)
            return CANT_TELL
        }
        workshopUnread = 0
        if (feedback == GatedWrites.FEEDBACK_ACTIVE) { workshopMisses = 0; line(CampingPart.KEEP_ON, KEPT_ON); return null }
        if (++workshopMisses < 2) return null
        kept = false
        val why = GatedWrites.feedbackText(feedback)
        log("the car left Workshop Mode ($why)")
        val off = workshopOff("camping mode: the car left Workshop Mode")
        val text = "The car left Workshop Mode ($why). ${if (off) CAN_POWER_DOWN else MAY_BE_ON}"
        line(CampingPart.KEEP_ON, text, warn = true)
        return text
    }

    // ---- the end ----

    /**
     * Puts everything back, in any gear and in Demo too: the sounds first (the driver needs the car's chimes and
     * alerts), then Workshop Mode off, then the lights and the climate; then the car's readings are checked. True when
     * the car reads everything back; false: call it again (the bridge was gone, a read failed, the car didn't follow).
     * Safe to call at any time.
     *
     * [ownerAwake]: the owner ended camping mode; only then is recirculation switched back on (whoever still sleeps in the
     * car keeps fresh air). [climate] false: too long ago or after a restart, so the climate's toggles are left as they
     * are. [workshop] false: Workshop Mode is dealt with by its own prompt. [late]: camping mode ended long ago
     * ([CampingCarLogic.late]), so by now the driver may have muted the car himself: its sound only comes back in Park.
     */
    fun putBack(reason: String, ownerAwake: Boolean, climate: Boolean = true, workshop: Boolean = true, late: Boolean = false): Boolean = lock.withLock {
        kept = false
        if (before.isEmpty) { holdsAmbient = false; return true }
        if (!VhalBridge.available()) return false                    // nothing to send to: tried again later
        val b = before
        val sent = ArrayList<Back>()
        if (b.mute) {
            if (!late || parked()) sent += setting(W.MUTE_SET, 0, setOf(1), { readInt(W.MUTE_STATUS)?.let { if (it == 0) 0 else 1 } }) { it.copy(mute = false) }
            else if (readInt(W.MUTE_STATUS) == 0) { log("the car isn't muted any more"); VhalBridge.armRestore(W.MUTE_SET, null); forget(before.copy(mute = false)) }
        }
        fun ours(key: String, quiet: Int) = setOfNotNull(quiet, b.saw[key])
        b.alert?.let { v -> sent += setting(W.ALERT_VOLUME_SET, v, ours("alert", L.QUIETEST), { readInt(W.ALERT_VOLUME_STATUS) }) { it.copy(alert = null, saw = it.saw - "alert") } }
        b.chime?.let { v -> sent += setting(W.CHIME_VOLUME_SET, v, ours("chime", L.QUIETEST), { readInt(W.CHIME_VOLUME_STATUS) }) { it.copy(chime = null, saw = it.saw - "chime") } }
        sent.retainAll { sendBack(it) }
        val workshopSent = workshop && b.workshop && workshopSendOff("camping mode ended: $reason")
        val lights = ArrayList<Back>()
        b.lampTimer?.let { v -> lights += setting(W.LAMP_TIMER_SET, v, ours("lamp", L.LAMP_TIMER_SHORTEST), { L.lampRequest(readInt(W.LAMP_TIMER_STATUS)) }) { it.copy(lampTimer = null, saw = it.saw - "lamp") } }
        b.ambient?.let { v ->
            VhalBridge.ambientRestore = v
            // off, or on at brightness 0 (the way out where the car keeps it on)
            lights += Back("ambient lighting", v, ours("ambient", 0) + AMBIENT_IS_OFF, { ambientNow() }, { VhalBridge.writeAmbient(v) },
                { VhalBridge.ambientRestore = null }) { it.copy(ambient = null, saw = it.saw - "ambient") }
        }
        lights.retainAll { sendBack(it) }
        settle(sent + lights)
        if (before.ambient == null) holdsAmbient = false
        if (before.ac || before.recirc) climateBack(ownerAwake, climate)
        if (workshopSent) workshopSeenOff()
        before.isEmpty || (!workshop && before.copy(powerOff = false) == CampingBefore(workshop = true))
    }

    /** One old value on its way back. [ours]: what camping mode set it to, or left it at; [read]: what the car reports now. */
    private class Back(val name: String, val want: Int, val ours: Set<Int>, val read: () -> Int?, val send: () -> VhalBridge.Result,
                       val disarm: () -> Unit, val done: (CampingBefore) -> CampingBefore)

    private fun setting(prop: String, want: Int, ours: Set<Int>, read: () -> Int?, done: (CampingBefore) -> CampingBefore): Back {
        VhalBridge.armRestore(prop, want.toString())                 // stays armed until the car reads it back
        val p = VhalProps.byName.getValue(prop)
        return Back(short(prop), want, ours, read, { VhalBridge.writeProp(p, want.toString()) }, { VhalBridge.armRestore(prop, null) }, done)
    }

    /** Ambient lighting as one number: its brightness while on, [AMBIENT_IS_OFF], or null when it can't be read. */
    private fun ambientNow(): Int? = readInt(W.AMBIENT_STATUS)?.let { if (it == 1) readInt(W.AMBIENT_BRI_STATUS) else AMBIENT_IS_OFF }

    private fun finish(b: Back, why: String) {
        log("${b.name}: $why")
        b.disarm(); tried.remove(b.name)
        forget(b.done(before))
    }

    /** Sends an old value; true: its reading is to be checked ([settle]). */
    private fun sendBack(b: Back): Boolean {
        val last = tried[b.name]
        val got = b.read()
        if (last != null) {
            if (got == b.want) { finish(b, "reads ${b.want} again"); return false }
            // sent, and only its reading is missing: don't set it again and again over what the owner may have chosen since
            if (got == null && last.sent) return true
        }
        // before the first try too (after a restart, or with the bridge away for hours); a reading that already says the old
        // value is no reason not to send it: camping mode's own change may still be on its way
        if (got != null && got != b.want && got !in b.ours && (last?.sent != true || (last?.saw != null && got != last?.saw))) {
            finish(b, "reads $got now: changed by someone else, left alone")
            return false
        }
        val r = b.send()
        log("${b.name} back to ${b.want} -> ${r.text()}")
        tried[b.name] = Tried(r is VhalBridge.Result.Ok, null)
        return r is VhalBridge.Result.Ok
    }

    /** Waits (up to 2 s) until the car reads the old values; the ones it doesn't follow are sent once more and stay on the record. */
    private fun settle(backs: List<Back>) {
        val left = backs.toMutableList()
        for (i in 1..READBACK_TRIES) {
            if (left.isEmpty()) return
            sleep(READBACK_MS)
            left.removeAll { b -> (b.read() == b.want).also { if (it) finish(b, "reads ${b.want} again") } }
            if (i == READBACK_TRIES / 2) for (b in left) if (b.read() != null) log("${b.name} ${b.want} again -> ${b.send().text()}")
        }
        for (b in left) {
            val got = b.read()
            tried[b.name] = Tried(true, got)
            log("${b.name} reads ${got ?: "nothing"}, not ${b.want}: not back yet")
        }
    }

    private fun climateBack(ownerAwake: Boolean, climate: Boolean) {
        if (!climate) {
            log("the climate is left as it is (the A/C and the air setting aren't put back any more)")
            forget(before.copy(ac = false, recirc = false))
            return
        }
        if (before.recirc && !ownerAwake) {
            log("fresh air is kept (it was recirculating before)")
            forget(before.copy(recirc = false))
        }
        if (!before.ac && !before.recirc) return
        // a driver needs clear windows more than the old setting: these two are pressed in Park only, with front defrost off
        val leave = if (!parked()) "the car isn't known to be in Park" else when (readInt(FRONT_DEFROST)) {
            0 -> null
            null -> "front defrost can't be read"
            else -> "front defrost is on"
        }
        if (leave != null) {
            log("$leave: the A/C and the air setting are left as they are")
            forget(before.copy(ac = false, recirc = false))
            return
        }
        if (readInt(DogModeLogic.CLIMATE_ON) == 0) {                 // a press could switch it on
            log("the climate is off: the A/C and the air setting are left as they are")
            forget(before.copy(ac = false, recirc = false))
            return
        }
        if (before.ac) when (readInt(AC)) {
            // the last hour's own "off" press may still arrive: a second one would switch it on again
            1 -> if (!(dry.want == false && !dry.settled && recent(dry.pressedAt, CampingCarLogic.DRY_GAP_MS))) acBack = pressBack(AC, 0, acBack, { VhalBridge.writeClimate(ClimateControl.Control.AC, 1) }) { it.copy(ac = false) }
            0 -> if (!acComing()) forget(before.copy(ac = false))
        }
        if (before.recirc) when (readInt(CIRCULATION)) {
            1 -> recircBack = pressBack(CIRCULATION, 0, recircBack, { VhalBridge.writeClimate(ClimateControl.Control.RECIRC, 1) }) { it.copy(recirc = false) }
            0 -> if (!recent(presses.maxOrNull(), CampingCarLogic.AIR_GAP_MS) || recircBack.at != null) forget(before.copy(recirc = false))
        }
    }

    /** One toggle press ([press]) that brings [status] back to [want], at most [CampingCarLogic.DRY_PRESSES] and [CampingCarLogic.DRY_GAP_MS] apart. */
    private fun pressBack(status: String, want: Int, p: Presses, press: () -> VhalBridge.Result, done: (CampingBefore) -> CampingBefore): Presses {
        val t = now()
        if (p.count >= CampingCarLogic.DRY_PRESSES || (p.at != null && t - p.at < CampingCarLogic.DRY_GAP_MS)) return p
        val r = press()
        val got = if (r is VhalBridge.Result.Ok) readBack(status) { it == want } else null
        log("${short(status)} back to $want: pressed -> ${r.text()}, reads ${got ?: "nothing"}")
        if (got == want) forget(done(before))
        return if (r is VhalBridge.Result.Err && refused(r)) p else Presses(p.count + 1, t)
    }

    /** Sends Workshop Mode's off (not again while only its reading is missing). True: [workshopSeenOff] can look. */
    private fun workshopSendOff(reason: String): Boolean {
        if (workshopOffAt != null && readInt(GatedWrites.WORKSHOP_FEEDBACK) != GatedWrites.FEEDBACK_ACTIVE) return true
        val o = GatedWrites.workshopOff(reason)
        if (o !is GatedWrites.Outcome.Done) { log("Workshop Mode couldn't be turned off: $o"); return false }
        workshopOffAt = now()
        return true
    }

    /**
     * After Workshop Mode's off was sent: waits as long as Fisker ignores the feedback, then needs two readings in a row
     * that aren't Active (Fisker takes every other value as inactive, 0 too). True: it's off, and off the record.
     */
    private fun workshopSeenOff(): Boolean {
        val at = workshopOffAt ?: return false
        (at + GatedWrites.FEEDBACK_IGNORE_MS - now()).let { if (it > 0) sleep(it) }
        var offs = 0
        var fb: Int? = null
        for (i in 0..READBACK_TRIES) {
            if (i > 0) sleep(READBACK_MS)
            fb = readInt(GatedWrites.WORKSHOP_FEEDBACK)
            offs = if (fb != null && fb != GatedWrites.FEEDBACK_ACTIVE) offs + 1 else 0
            if (offs == 2) break
        }
        log("Workshop Mode off: the car reads ${GatedWrites.feedbackText(fb)}")
        if (offs < 2) return false
        workshopOffAt = null
        if (before.workshop) forget(before.copy(workshop = false))
        powerOffCheck()
        return true
    }

    private fun workshopOff(reason: String): Boolean = workshopSendOff(reason) && workshopSeenOff()

    /** Whether the car still holds the request not to power off, now that Workshop Mode is off ([CampingBefore.powerOff]). */
    fun powerOffCheck(): Unit = lock.withLock {
        if (!before.powerOff || before.workshop) return
        var v: Int? = null
        for (i in 0 until READBACK_TRIES) {
            v = GatedWrites.powerOffPrevent()
            if (v != null && v != 2) break
            sleep(READBACK_MS)
        }
        log("the power-off prevention reads ${v ?: "nothing"} after Workshop Mode")
        if (v != null && v != 2) forget(before.copy(powerOff = false))
    }

    /** Turns Workshop Mode off now (the prompt and Settings; also when Driftwood didn't turn it on). True: it reads off. */
    fun workshopOffNow(reason: String): Boolean = lock.withLock {
        workshopOffAt = null                                         // the owner asked: send it again
        kept = false
        workshopOff(reason)
    }

    companion object {
        const val READBACK_MS = 500L
        const val READBACK_TRIES = 4
        /** How often ambient lighting that comes back on is switched off again, per camping session. */
        const val AMBIENT_RETRIES = 3

        /** 0: recirculating, 1: outside air. */
        const val CIRCULATION = "FISKER_BUS1_ECC_CIRCSTS"
        const val AC = "FISKER_BUS1_ECC_ACSTS"
        /** Max front defrost (0 off); read only here. */
        const val FRONT_DEFROST = "FISKER_BUS1_ECC_MAXFRNTDEFRST"
        const val FOOTWELL = "FISKER_BUS1_OHC_CRTGROUP2FOOTWELL"
        const val PARKING_BRAKE = GatedWrites.PARKING_BRAKE
        /** [ambientNow] while the ambient lighting is off. */
        private const val AMBIENT_IS_OFF = -1
        /** Workshop Mode's feedback missing this many guard checks in a row (15 s): the owner is told. */
        const val UNREAD_CHECKS = 3

        const val KEPT_ON = "Kept on by Workshop Mode, until camping mode ends"
        const val MAY_BE_ON = "Workshop Mode may still be on; Driftwood keeps turning it off"
        const val CANT_TELL = "Driftwood can't read whether Workshop Mode still keeps the car on"
        private const val NOT_SAVED = "Driftwood couldn't save what to put back"
        const val CAN_POWER_DOWN = "The car can power down by itself, usually after about 10 minutes"

        internal val TICK_NAMES = listOf(CIRCULATION, AC, DogModeLogic.CLIMATE_ON, GatedWrites.WORKSHOP_FEEDBACK, PARKING_BRAKE,
            FOOTWELL, VhalBridge.WriteRules.AMBIENT_STATUS, VhalBridge.WriteRules.AMBIENT_BRI_STATUS)
        private val TICK_PROPS = TICK_NAMES.map { VhalProps.byName.getValue(it) }
    }
}
