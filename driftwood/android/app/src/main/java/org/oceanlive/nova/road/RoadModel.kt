package org.oceanlive.nova.road

/*
 * The Road view (beta): the driver-assist system's view of the road, drawn like a Tesla's driving visualisation.
 * Read-only: it only ever reads the status signals in VhalProps.ADAS_VIEW through VhalBridge.readAdasView (RoadReadOnlyTest).
 * Pure data types here; how the raw values are understood is in RoadDecode (every assumption in one place).
 */

/**
 * One raw read as the bridge answered it: the value text ([raw]) or the error ([err]), at [atMs] (the engine's clock).
 * [okAtMs]: on an error, when the property last read well (null: not yet).
 */
data class RawSample(val propName: String, val raw: String?, val err: String?, val atMs: Long, val okAtMs: Long? = null)

enum class ObjClass { CAR, TRUCK, MOTO, PED, UNKNOWN }

enum class LineType { NONE, SOLID, DASHED, DOUBLE, UNKNOWN }

/**
 * One object driver assist tracks, in the car's own frame: [longM] metres ahead of the car (negative: behind), [latM]
 * metres to the LEFT of the car's centre line (negative: right; ISO 8855). [lastSeenMs]: when its position was read
 * (the later of the two). Both distances come from one snapshot (RoadSnapshot), so [longAtMs] and [latAtMs] are
 * normally the same; an axis that read 0 between updates keeps its last value with its older read time, so the
 * smoother sees nothing new on it. [held]: no new position right now (the
 * car's position reads 0 between updates while the slot is still occupied): this is the last real one, re-sent so the
 * object stays on screen; the smoother keeps it still and fades it out if no real position follows. [posPeriodMs]:
 * how often the poller currently reads this slot's position (null: unknown), so the smoother knows how long a second
 * sample can take to come.
 */
data class RoadObject(
    val slot: Int,
    val id: Int?,
    val longM: Float,
    val latM: Float,
    val widthM: Float,
    val lengthM: Float,
    val heightM: Float?,
    val cls: ObjClass,
    val brake: Boolean,
    val headingRad: Float?,
    val conf: Int?,
    val lastSeenMs: Long,
    val longAtMs: Long = lastSeenMs,
    val latAtMs: Long = lastSeenMs,
    val held: Boolean = false,
    val posPeriodMs: Long? = null,
    /** The car sent a length (not 0): [lengthM] is real, not a default (the smoother's class from size uses only these). */
    val sizeKnown: Boolean = true,
)

/**
 * The lane lines: the type of each, and how far each is from the car's centre ([leftOffsetM] to the left,
 * [rightOffsetM] to the right, both positive), [laneWidthM] the lane's width, [curvature1pm] in 1/m (+ = bending left).
 * [valid]: the camera reports lines at all (false: draw only a faint road band).
 */
data class Lanes(
    val leftType: LineType,
    val rightType: LineType,
    val leftOffsetM: Float,
    val rightOffsetM: Float,
    val laneWidthM: Float,
    val curvature1pm: Float,
    val valid: Boolean,
) {
    companion object {
        val NONE = Lanes(LineType.NONE, LineType.NONE, 1.8f, 1.8f, 3.6f, 0f, false)
    }
}

/** Road works ahead: [type] as words ("cones"), [distM] metres ahead (null: not given). */
data class Construction(val type: String, val distM: Float?)

/** The adaptive cruise gap setting ([level] 1..4) and the length of the band drawn ahead ([lengthM]). */
data class AccGap(val level: Int, val lengthM: Float)

enum class Status {
    /** No vehicle-data bridge on this car (or it stopped answering). */
    NO_BRIDGE,
    /** Started, nothing read yet. */
    WAITING,
    /** The bridge is there but the Road view's reads keep failing ([RoadDecode.readsFailing]). */
    READS_FAILING,
    /** The bridge answers but driver assist reports no valid object (for [RoadDecode.EMPTY_AFTER_MS]). */
    NO_OBJECTS,
    /** Objects are reported, but every one is a standing object off the road (hidden as roadside clutter). */
    ONLY_ROADSIDE,
    OK,
    /** Not polling: the car is off, or the view left the screen. */
    PAUSED,
}

/** The adaptive cruise's state as read ([RoadDecode.accState]): [UNKNOWN] not read (or not understood). */
enum class AccState { UNKNOWN, OFF, ON }

/** Everything the Road view draws at one moment. */
data class RoadScene(
    val status: Status,
    val objects: List<RoadObject> = emptyList(),
    val lanes: Lanes = Lanes.NONE,
    val construction: Construction? = null,
    val gap: AccGap? = null,
    val atMs: Long = 0L,
    /** Reads per second the engine made over the last few seconds (debug panel). */
    val readsPerSec: Float = 0f,
    /** The adaptive cruise's primary target (the object id of the car it follows) and the next one (null: none). */
    val accPrimaryId: Int? = null,
    val accSecondaryId: Int? = null,
    val accState: AccState = AccState.UNKNOWN,
    /**
     * Our own speed (m/s; null: unknown), from the value Driftwood already has (the head unit's vehicle speed: no
     * extra read). Refreshed with the scene, about once a second; it tells standing roadside objects from road users.
     */
    val egoSpeedMps: Float? = null,
    /** How many road users there are (in [forPage] too, which leaves out where). */
    val around: Int = objects.size,
) {
    /**
     * What the page around the drawing needs of it: without what moves or counts on by itself. The page is composed again
     * only when this changes (now and then) instead of with every snapshot; the drawing gets the whole scene by itself.
     * The cruise gap's length follows our speed: in whole metres here, or the road would be drawn anew all the time.
     */
    fun forPage(): RoadScene = copy(objects = emptyList(), atMs = 0L, readsPerSec = 0f, accPrimaryId = null, accSecondaryId = null, egoSpeedMps = null,
        gap = gap?.let { it.copy(lengthM = kotlin.math.round(it.lengthM)) })

    companion object {
        val EMPTY = RoadScene(Status.WAITING)
    }
}
