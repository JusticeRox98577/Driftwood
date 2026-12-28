package org.oceanlive.nova.cluster

import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.car.Signals
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Msg
import org.oceanlive.nova.link.Session
import org.oceanlive.nova.link.Vehicle

/**
 * Whether Driftwood may be the driver display right now (docs/driver-display.md). While it is, the car's own warning lights
 * are not on screen, so it may only be there on the road when it can read every one of them, and speed and gear too, and when
 * the box can put the car's own display back by itself. Until then it shows as the preview on this screen, in the Demo, and in
 * Park.
 */
object RoadUse {
    /** What has to be read besides the lights. */
    enum class Reading(val label: String) { SPEED("Speed"), GEAR("Gear"), BATTERY("Battery percent") }

    /** [parts]: signals of a light that has others. [box]: the box can't switch back to the car's own display yet. */
    data class Missing(val readings: List<Reading>, val lights: List<Telltale>, val parts: List<LampPart> = emptyList(), val box: Boolean = false) {
        val none: Boolean get() = readings.isEmpty() && lights.isEmpty() && parts.isEmpty() && !box
        /** For Settings, each by the name it has on the display. */
        val numbers: List<String> get() = readings.map { it.label }
        val lamps: List<String> get() = lights.map { it.label } + parts.map { it.label }
    }

    /**
     * Pure: what has no known source on this car: neither a signal of the car ([names]: those of [Signals.ocean]) nor
     * something the box measures itself (the 12 V, the gear); and whether the box, by its firmware's [version], can switch back.
     */
    fun missing(names: Set<String> = Signals.ocean.mapTo(HashSet()) { it.name }, speedSent: Boolean = Vehicle.SPEED_SENT, version: Int? = null,
        since: Int? = Msg.CLUSTER_SINCE): Missing = Missing(
        listOfNotNull(Reading.SPEED.takeUnless { speedSent || CarKeys.SPEED_KMH in names }, Reading.BATTERY.takeUnless { CarKeys.SOC in names }),
        Telltale.entries.filter { it.mandatory && !Telltales.own(it, names, v12 = true) },
        LampPart.entries.filter { it.key !in names },
        box = !canSwitchBack(version, since),
    )

    /** Pure: whether a box with this firmware ([version]: from its HELLO; null: not heard) knows the driver display's heartbeat. */
    fun canSwitchBack(version: Int?, since: Int? = Msg.CLUSTER_SINCE): Boolean = since != null && version != null && version >= since

    /** Pure: what isn't read at this moment, whatever the reason (a source that went quiet, a link that is gone). */
    fun unread(v: ClusterView): Missing = Missing(
        listOfNotNull(Reading.SPEED.takeIf { v.speed == null }, Reading.GEAR.takeIf { v.gear == null }, Reading.BATTERY.takeIf { v.socPct == null }), v.unread)

    /** What stands in the place of the map or the song while the display is the car's own again. */
    const val BACK_TITLE = "The car's own display takes over"
    const val BACK_LINE = "Driftwood can't read every warning light now. If you still see this while driving, stop when it is safe."
}

/**
 * Decides it over time. Taken over in Park only, and given back for the rest of the drive: a display that comes and goes on
 * the road would be worse than either. Pure: ask it ten times a second, with what is known and a clock.
 *
 * [box]: this computer has a box controller of ours, so a car may be there although nothing is heard from it.
 */
class RoadGate(private val box: Boolean, private val graceMs: Long = GRACE_MS, private val windowMs: Long = WINDOW_MS) {
    private var ours = false
    private var askedAt: Long? = null
    /** A car was heard once: from then on silence is a car that says nothing, not a table without one. */
    private var heard = false
    /** The last while's moments in which something wasn't read: when, and for how long. */
    private val quiet = ArrayDeque<Pair<Long, Long>>()

    /**
     * [car]: what the box itself reads, also while the Demo car is on the screens (null: nothing is heard). [missing]: what
     * has no source at all; [unread]: what isn't read at this moment.
     */
    fun may(nowMs: Long, demo: Boolean, car: Vehicle?, missing: RoadUse.Missing, unread: RoadUse.Missing): Boolean {
        val since = askedAt?.let { nowMs - it } ?: 0
        askedAt = nowMs
        if (car != null) heard = true
        if (car != null && car.gear == Gear.P && car.speedCentiKmh == 0) { ours = true; quiet.clear(); return true }
        // the Demo's numbers are nobody's: on a table without a car, never behind the wheel of one that may move
        if (demo) { ours = false; return car == null && !box && !heard }
        // this screen stood still: the box has switched to the car's own display meanwhile, and it stays that until Park
        if (since >= LATE_MS) ours = false
        if (!missing.none) ours = false
        if (!ours) return false
        // one reading may skip a beat, but not again and again: what is missing adds up over the last few seconds
        if (!unread.none) quiet.addLast(nowMs to since)
        while (quiet.isNotEmpty() && nowMs - quiet.first().first >= windowMs) quiet.removeFirst()
        if (quiet.sumOf { it.second } >= graceMs) { ours = false; quiet.clear() }
        return ours
    }

    companion object {
        /** So much of the last [WINDOW_MS] may something not be read. */
        const val GRACE_MS = 1_000L
        const val WINDOW_MS = 5_000L
        /** Not asked for this long: a little before the link tells the box that this screen hangs, so the two never disagree. */
        const val LATE_MS = Session.CLUSTER_STALE_MS - 50
    }
}
