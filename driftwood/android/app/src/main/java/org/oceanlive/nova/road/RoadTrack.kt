package org.oceanlive.nova.road

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The Road view's tracking rules (pure, unit-tested: RoadTrackTest), used by [RoadSmoother]: which new position samples
 * are believable, and which lane an object is drawn in.
 *
 * Seen on the car 2026-12-18: positions drop to 0 between updates and real lateral readings scatter (2..8 m) for one
 * object, so a drawn object (a) moves only on believable samples, (b) is drawn at a lane centre, changing lanes only
 * when the readings agree for a while.
 */
object RoadTrack {
    // ---- plausible motion between two real samples of one object ----

    /** Faster than this sideways (relative to us) is not one object moving: a jump. */
    const val MAX_LAT_SPEED_MPS = 3f
    /** Faster than this along the road (relative to us: 144 km/h) is not one object moving: a jump. */
    const val MAX_LONG_SPEED_MPS = 40f
    /** Read noise allowed on top of the motion (so two reads close together don't count as a jump). */
    const val LAT_NOISE_M = 0.5f
    const val LONG_NOISE_M = 2f

    /** Whether a lateral move from [fromM] to [toM] in [dtMs] is one object's motion. */
    fun plausibleLat(fromM: Float, toM: Float, dtMs: Long): Boolean =
        abs(toM - fromM) <= MAX_LAT_SPEED_MPS * dtMs.coerceAtLeast(0L) / 1000f + LAT_NOISE_M

    /** Whether a longitudinal move from [fromM] to [toM] in [dtMs] is one object's motion. */
    fun plausibleLong(fromM: Float, toM: Float, dtMs: Long): Boolean =
        abs(toM - fromM) <= MAX_LONG_SPEED_MPS * dtMs.coerceAtLeast(0L) / 1000f + LONG_NOISE_M

    /** One real position sample of one axis or both (null: that axis has nothing new). */
    data class Sample(val longM: Float?, val longAtMs: Long, val latM: Float?, val latAtMs: Long)

    /** Whether [b] follows from [a] by believable motion (only the axes both have are compared). */
    fun consistent(a: Sample, b: Sample): Boolean {
        val longOk = a.longM == null || b.longM == null || plausibleLong(a.longM, b.longM, abs(b.longAtMs - a.longAtMs))
        val latOk = a.latM == null || b.latM == null || plausibleLat(a.latM, b.latM, abs(b.latAtMs - a.latAtMs))
        return longOk && latOk
    }

    // ---- lanes ----

    /** Lane centres are drawn at 0, +-w, ... +-[MAX_LANE_INDEX] w (0: our lane). */
    const val MAX_LANE_INDEX = 2
    /** Another lane only once this many real samples in a row are closer to its centre ... */
    const val LANE_SWITCH_SAMPLES = 2
    /**
     * ... or the latest one has stood this long without a sample saying otherwise, and at least [LANE_SWITCH_GAPS] of
     * the object's lateral read gap (so a second sample has had its chance to come: on a 1 s or 2 s tier one scattered
     * reading never switches the lane on its own).
     */
    const val LANE_SWITCH_MS = 800L
    const val LANE_SWITCH_GAPS = 1.5f

    /**
     * The road's frame for snapping: lanes [laneWidthM] wide, bending with [curvature1pm] (as the lane lines are drawn,
     * [RoadProjection.bend]), our lane's centre [laneCentreM] to the left of our car (we are rarely exactly centred).
     * Snapping happens in road coordinates ([toRoad]: lane k's centre is k*w at every distance), drawing in the car's
     * ([fromRoad]), so a car in our lane on a curve or with us off-centre is drawn on the drawn lane, not beside it.
     */
    data class RoadFrame(
        val laneWidthM: Float = RoadDecode.DEFAULT_LANE_WIDTH_M,
        val curvature1pm: Float = 0f,
        val laneCentreM: Float = 0f,
    ) {
        fun toRoad(latM: Float, longM: Float): Float = latM - laneCentreM - RoadProjection.bend(curvature1pm, longM)
        fun fromRoad(roadLatM: Float, longM: Float): Float = roadLatM + laneCentreM + RoadProjection.bend(curvature1pm, longM)
    }

    /** The road frame of [lanes] (the lane width as [laneWidth]; our offset only when the camera sees lines). */
    fun roadFrame(lanes: Lanes?): RoadFrame {
        if (lanes == null) return RoadFrame()
        val centre = if (lanes.valid) (lanes.leftOffsetM - lanes.rightOffsetM) / 2f else 0f
        val c = lanes.curvature1pm.takeIf { it.isFinite() } ?: 0f
        return RoadFrame(laneWidth(lanes), c, centre.takeIf { it.isFinite() } ?: 0f)
    }

    /** The lane width to snap to: the camera's when it sees lanes, else [RoadDecode.DEFAULT_LANE_WIDTH_M]. */
    fun laneWidth(lanes: Lanes?): Float =
        lanes?.takeIf { it.valid && it.laneWidthM in RoadDecode.LANE_WIDTH_RANGE }?.laneWidthM ?: RoadDecode.DEFAULT_LANE_WIDTH_M

    /** The lane whose centre is nearest [latM] (+ = left), for lanes [widthM] wide. */
    fun laneIndex(latM: Float, widthM: Float): Int =
        (latM / widthM).roundToInt().coerceIn(-MAX_LANE_INDEX, MAX_LANE_INDEX)

    fun laneCentre(index: Int, widthM: Float): Float = index * widthM

    /** How long a lone sample for another lane must stand unanswered, for lateral reads [readGapMs] apart. */
    fun laneSwitchAfterMs(readGapMs: Float): Long =
        maxOf(LANE_SWITCH_MS, (LANE_SWITCH_GAPS * readGapMs.coerceAtLeast(0f)).toLong())

    /**
     * Which lane one object is drawn in (lateral in road coordinates, [RoadFrame.toRoad]), with hysteresis: the first
     * sample puts it in its nearest lane; it moves to another only after [LANE_SWITCH_SAMPLES] real samples in a row
     * closer to that lane's centre, or one that stays unanswered for [laneSwitchAfterMs] ([tick]).
     */
    class LaneSnap {
        var lane: Int? = null; private set
        private var candidate: Int? = null
        private var candidateCount = 0
        private var candidateSince = 0L
        private var readGapMs = 0f

        /** A real lateral sample [latM] read at [atMs]; [readGapMs]: the usual time between the object's lateral reads. */
        fun sample(latM: Float, widthM: Float, atMs: Long, readGapMs: Float = 0f) {
            this.readGapMs = readGapMs
            val idx = laneIndex(latM, widthM)
            val cur = lane
            when {
                cur == null || idx == cur -> { lane = idx; candidate = null; candidateCount = 0 }
                idx == candidate -> candidateCount++
                else -> { candidate = idx; candidateCount = 1; candidateSince = atMs }
            }
            if (candidate != null && candidateCount >= LANE_SWITCH_SAMPLES) switch()
        }

        /** Time passing at [nowMs]: a lone sample for another lane counts once it has stood for [laneSwitchAfterMs]. */
        fun tick(nowMs: Long) {
            if (candidate != null && nowMs - candidateSince >= laneSwitchAfterMs(readGapMs)) switch()
        }

        private fun switch() { lane = candidate; candidate = null; candidateCount = 0 }

        /** The drawn lateral position: the lane's centre (null before any sample). */
        fun centre(widthM: Float): Float? = lane?.let { laneCentre(it, widthM) }
    }
}
