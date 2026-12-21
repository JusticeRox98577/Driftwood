package org.oceanlive.nova.road

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The Road view's tracking rules (pure, unit-tested: RoadTrackTest), used by [RoadSmoother]: which new position samples
 * are believable, and which lane an object is drawn in.
 *
 * Seen on the car 2026-12-18: positions drop to 0 between updates and lateral readings scattered (2..8 m) for one
 * object (then partly because one slot's fields were read seconds apart and could belong to different objects; now
 * they come from one snapshot, RoadSnapshot), so a drawn object (a) moves only on believable samples, (b) is drawn at
 * a lane centre, changing lanes only when the readings agree for a while.
 */
object RoadTrack {
    // ---- plausible motion between two real samples of one object ----

    /** Faster than this sideways (relative to us) is not one object moving: a jump. */
    const val MAX_LAT_SPEED_MPS = 3f
    /**
     * Faster than this along the road (relative to us: 252 km/h) is not one object moving: a jump. Oncoming traffic
     * closes at our speed plus its own (two cars at 110 km/h: 61 m/s), so this must be well above 40 m/s.
     */
    const val MAX_LONG_SPEED_MPS = 70f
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
        /**
         * The road's right edge in road coordinates (negative: to the right of our lane's centre), when the camera
         * reports a solid right line (null: not known). Used only to tell roadside clutter ([roadside]).
         */
        val rightEdgeM: Float? = null,
    ) {
        fun toRoad(latM: Float, longM: Float): Float = latM - laneCentreM - RoadProjection.bend(curvature1pm, longM)
        /**
         * The car's frame with the road's bend taken out but not our offset in the lane ([laneCentreM]): the lateral
         * filter runs in this frame, because our offset jumps by a whole lane width when we cross a line (the reference
         * lane changes) while objects don't move. Road = straight - [laneCentreM].
         */
        fun toStraight(latM: Float, longM: Float): Float = latM - RoadProjection.bend(curvature1pm, longM)
        fun fromRoad(roadLatM: Float, longM: Float): Float = roadLatM + laneCentreM + RoadProjection.bend(curvature1pm, longM)
    }

    /** The road frame of [lanes] (the lane width as [laneWidth]; our offset only when the camera sees lines). */
    fun roadFrame(lanes: Lanes?, rightSolidIsEdge: Boolean = RIGHT_SOLID_IS_EDGE): RoadFrame {
        if (lanes == null) return RoadFrame()
        val centre = if (lanes.valid) (lanes.leftOffsetM - lanes.rightOffsetM) / 2f else 0f
        val c = lanes.curvature1pm.takeIf { it.isFinite() } ?: 0f
        // a solid right line is the road's edge (right-hand traffic); in road coordinates it is half our lane's width
        // to the right of our lane's centre
        val edge = if (rightSolidIsEdge && lanes.valid && lanes.rightType == LineType.SOLID)
            (-(lanes.leftOffsetM + lanes.rightOffsetM) / 2f).takeIf { it.isFinite() && it < 0f } else null
        return RoadFrame(laneWidth(lanes), c, centre.takeIf { it.isFinite() } ?: 0f, edge)
    }

    /**
     * Whether a solid right lane line is taken as the road's edge (right-hand traffic: beyond it the kerb or shoulder).
     * Off: in town a solid line often separates driving lanes (a turn lane, a lane by a solid divider, before a stop
     * line), and a queue of stopped cars in the lane to our right would then be hidden as roadside clutter. Without
     * it, roadside is only beyond [ROADSIDE_LANES] lane widths. Turn on only once checked on the car.
     */
    const val RIGHT_SOLID_IS_EDGE = false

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

        /**
         * Our own lane changed by [k] lanes (+ = we moved left): every lane index is [k] lower now. The hysteresis state
         * moves with it, so the object stays in the lane it really is in, without waiting for new samples.
         */
        fun shift(k: Int) {
            if (k == 0) return
            lane = lane?.let { (it - k).coerceIn(-MAX_LANE_INDEX, MAX_LANE_INDEX) }
            candidate = candidate?.let { (it - k).coerceIn(-MAX_LANE_INDEX, MAX_LANE_INDEX) }
            if (candidate == lane) { candidate = null; candidateCount = 0 }
        }

        /** The drawn lateral position: the lane's centre (null before any sample). */
        fun centre(widthM: Float): Float? = lane?.let { laneCentre(it, widthM) }
    }

    // ---- roadside clutter (stationary objects off the road) ----
    //
    // Seen on the car 2026-12-18 (in town, at night, cruise off): driver assist forwarded a fire hydrant at the roadside
    // and it was drawn as a car, while oncoming traffic was not seen at all (then read one property at a time, every
    // few seconds: an oncoming car may simply never have been read twice; with snapshots this needs checking again). An object standing still on the ground
    // (our speed plus its filtered relative speed is about 0) while we drive, and off the road (beyond the next lanes,
    // or beyond a solid right edge line), is roadside clutter: it is not drawn. A stopped car in a lane still is.

    /** We must be moving at least this fast (m/s) to tell a standing object from one driving along with us. */
    const val EGO_MOVING_MPS = 3f
    /** Standing: ground speed under this (m/s) ... */
    const val STILL_ON_MPS = 2f
    /** ... and no longer standing once over this (hysteresis). */
    const val STILL_OFF_MPS = 3.5f
    /** Only once the filter knows the relative speed this well (sigma, m/s) from at least this many distance samples. */
    const val STILL_MAX_V_STD_MPS = 2f
    const val STILL_MIN_UPDATES = 3
    /** Distance samples in a row that must say "standing" (while we move) before it counts. */
    const val STILL_CONFIRM = 2
    /** Off the road: further sideways than this many lane widths from our lane's centre (beyond the next lanes) ... */
    const val ROADSIDE_LANES = 1.5f
    /** ... or this far beyond the road's right edge ([RoadFrame.rightEdgeM]). */
    const val EDGE_MARGIN_M = 0.8f

    /** An object's ground speed along the road: our speed [egoMps] plus its relative speed [vRelMps] (null: ours unknown). */
    fun groundSpeedMps(egoMps: Float?, vRelMps: Float): Float? =
        if (egoMps == null || !egoMps.isFinite() || !vRelMps.isFinite()) null else egoMps + vRelMps

    /** Whether lateral [latRoadM] (road coordinates, + = left) is off the road: beyond the next lanes or the right edge. */
    fun roadside(latRoadM: Float, frame: RoadFrame): Boolean {
        if (!latRoadM.isFinite()) return false
        if (abs(latRoadM) > ROADSIDE_LANES * frame.laneWidthM) return true
        val edge = frame.rightEdgeM ?: return false
        return latRoadM < edge - EDGE_MARGIN_M
    }

    /**
     * Whether one object stands still on the ground (pure, no allocation): fed each distance sample's filter state with
     * our speed. [on] after [STILL_CONFIRM] well-known samples in a row with ground speed under [STILL_ON_MPS] while we
     * move at least [EGO_MOVING_MPS]; off again over [STILL_OFF_MPS]. [decided]: it has had [STILL_CONFIRM] well-known
     * samples while we moved, so it can say either way. Our speed unknown: it forgets everything (the view falls back
     * to drawing every object).
     */
    class Still {
        var on = false; private set
        var decided = false; private set
        private var count = 0
        private var known = 0

        fun update(egoMps: Float?, vRelMps: Float, vStdMps: Float, updates: Int): Boolean {
            val g = groundSpeedMps(egoMps, vRelMps)
            if (g == null) { reset(); return on }
            if (updates < STILL_MIN_UPDATES || !(vStdMps <= STILL_MAX_V_STD_MPS)) return on
            val moving = egoMps!! >= EGO_MOVING_MPS
            if (moving && known < STILL_CONFIRM) { known++; if (known >= STILL_CONFIRM) decided = true }
            if (on) {
                if (abs(g) > STILL_OFF_MPS) { on = false; count = 0 }
            } else if (moving && abs(g) < STILL_ON_MPS) {
                if (++count >= STILL_CONFIRM) on = true
            } else if (moving || abs(g) >= STILL_ON_MPS) count = 0
            return on
        }

        fun reset() { on = false; decided = false; count = 0; known = 0 }
    }

    /**
     * An object off the road whose standing/moving isn't [Still.decided] yet is hidden at most this long after its track
     * started (so a hydrant doesn't flash up as a car first); after that it is drawn until it is known to stand. Before,
     * it stayed hidden until decided, which with slow reads took the whole short life of a car two lanes over or
     * oncoming, and the screen then said no vehicles were reported at all.
     */
    const val UNDECIDED_HIDE_MS = 2_000L

    /**
     * Whether an object is drawn as roadside clutter and so hidden: our speed known, off the road ([roadside]), and
     * standing ([Still.on]), or not yet [Still.decided] while we drive and its track is younger than
     * [UNDECIDED_HIDE_MS] ([trackAgeMs]).
     */
    fun hideAsClutter(egoMps: Float?, isRoadside: Boolean, still: Still, trackAgeMs: Long = 0L): Boolean {
        if (egoMps == null || !egoMps.isFinite() || !isRoadside) return false
        return still.on || (egoMps >= EGO_MOVING_MPS && !still.decided && trackAgeMs < UNDECIDED_HIDE_MS)
    }

    /**
     * The class drawn: a standing object off the road ([roadside]) whose class code never said what it is
     * ([ClassVote.codeSeen] false) stays UNKNOWN, so the length fallback ([RoadDecode.sizeClass]) never turns a
     * kerbside post into a car (it is normally hidden anyway; this covers it while shown, e.g. debug). In a driving
     * lane (ours or the next ones: a stopped car ahead or a queue beside us) the class stays as voted.
     * Trade-off: a standing roadside object inside the next lane's range (a hydrant read 4 m to the side with no
     * known edge) is drawn by its length, as a car; it can't be told from a stopped car there.
     */
    fun drawnClass(voted: ObjClass, codeSeen: Boolean, standing: Boolean, isRoadside: Boolean): ObjClass =
        if (standing && !codeSeen && isRoadside) ObjClass.UNKNOWN else voted

    // ---- object ids that are not unique ----

    /**
     * Seen on the car 2026-12-18: slots 1 and 2 both held ID 8 at the same time (different positions), so OBJn_ID is
     * not always a unique per-object identity. The known ids ([RoadDecode.knownId]) that two of [objects] carry in one
     * scene while being clearly two objects: both [fresh] (by default: not held, [RoadObject.held]) and further apart
     * than one object's read scatter ([DUP_SAME_LONG_M], [DUP_SAME_LAT_M]). Empty: none (allocates only when there is
     * one). Not counted: a slot whose object just moved to another slot re-sends its last id for a while (the id is
     * read rarely) with its old, held or not newer position, and that move is what the id is for.
     */
    fun duplicateIds(objects: List<RoadObject>, fresh: (RoadObject) -> Boolean = { !it.held }): Set<Int> {
        var out: HashSet<Int>? = null
        for (i in objects.indices) {
            val a = objects[i]
            val id = a.id
            if (!RoadDecode.knownId(id) || out?.contains(id) == true || !fresh(a)) continue
            for (j in i + 1 until objects.size) {
                val b = objects[j]
                if (b.id != id || !fresh(b)) continue
                if (abs(a.longM - b.longM) <= DUP_SAME_LONG_M && abs(a.latM - b.latM) <= DUP_SAME_LAT_M) continue
                (out ?: HashSet<Int>().also { out = it }) += id!!
                break
            }
        }
        return out ?: emptySet()
    }

    /** Two objects with one id this close may be one object seen in two slots (a move): not a duplicate. */
    const val DUP_SAME_LONG_M = 2f
    const val DUP_SAME_LAT_M = 1.5f

    /** An id seen duplicated is not used for identity for this long afterwards (ms). */
    const val NON_UNIQUE_ID_MS = 30_000L

    // ---- what the filter says about each object ----

    /** A relative speed is shown once the filter's speed sigma is at most this (m/s, ~9 km/h) ... */
    const val REL_SPEED_MAX_STD_MPS = 2.5f
    /** ... and it has had this many distance samples. */
    const val REL_SPEED_MIN_UPDATES = 2

    /** The relative speed in km/h (+ pulling away, - closing in), or null while the filter doesn't know it well enough. */
    fun relSpeedKmh(vLongMps: Float, vStdMps: Float, updates: Int): Float? =
        if (updates >= REL_SPEED_MIN_UPDATES && vStdMps <= REL_SPEED_MAX_STD_MPS && vLongMps.isFinite()) vLongMps * 3.6f else null

    // ---- when the road view may show an object's speed ----
    //
    // The owner saw a wrong speed on the car ahead: the filter's own sigma is a model figure (it settles near 1.2 m/s
    // whatever the readings do), so a speed is shown only once the estimate has steadied over several REAL distance
    // samples, and hidden again as soon as the real samples stop coming.

    /** A speed is shown only after this many real distance samples ... */
    const val SPEED_SHOW_MIN_SAMPLES = 5
    /** ... with the filter's speed sigma at most this (m/s) ... */
    const val SPEED_SHOW_MAX_STD_MPS = 1.5f
    /** ... and the speed estimates after the last [SPEED_WINDOW] samples spread at most this (standard deviation, m/s) ... */
    const val SPEED_SHOW_MAX_SPREAD_MPS = 1.2f
    /** ... and the last real sample at most this old (ms): stale, the speed goes at once. */
    const val SPEED_SHOW_MAX_AGE_MS = 1_500L
    /** How many of the latest speed estimates the spread is taken over. */
    const val SPEED_WINDOW = 4

    /**
     * Pure: whether an object's speed may be shown: [samples] real distance samples (at least [SPEED_SHOW_MIN_SAMPLES]),
     * the filter's sigma [vStdMps] and the recent estimates' [spreadMps] low enough (null spread: not enough estimates
     * yet), and the last real sample [sinceSampleMs] ago at most [SPEED_SHOW_MAX_AGE_MS] (negative: a clock oddity, not
     * shown).
     */
    fun speedShown(samples: Int, vStdMps: Float, spreadMps: Float?, sinceSampleMs: Long): Boolean =
        samples >= SPEED_SHOW_MIN_SAMPLES &&
            vStdMps.isFinite() && vStdMps <= SPEED_SHOW_MAX_STD_MPS &&
            spreadMps != null && spreadMps.isFinite() && spreadMps <= SPEED_SHOW_MAX_SPREAD_MPS &&
            sinceSampleMs in 0..SPEED_SHOW_MAX_AGE_MS

    /**
     * The filter's speed after each real distance sample (the latest [SPEED_WINDOW], the first sample's own 0 left out),
     * for [speedShown]'s spread. [note] is called every frame; only a new sample (a higher count) adds an estimate, and a
     * lower count (the filter started over) forgets them all. No allocation per frame.
     */
    class SpeedSpread {
        private val v = FloatArray(SPEED_WINDOW)
        private var n = 0
        private var next = 0
        private var lastCount = 0

        fun note(updates: Int, vMps: Float) {
            if (updates < lastCount) { n = 0; next = 0 }
            if (updates > lastCount && updates >= 2 && vMps.isFinite()) {
                v[next] = vMps; next = (next + 1) % SPEED_WINDOW; if (n < SPEED_WINDOW) n++
            }
            lastCount = updates
        }

        /** The estimates' standard deviation over a full window, or null while there are fewer than [SPEED_WINDOW]. */
        fun spreadMps(): Float? {
            if (n < SPEED_WINDOW) return null
            var mean = 0f
            for (i in 0 until n) mean += v[i]
            mean /= n
            var ss = 0f
            for (i in 0 until n) { val d = v[i] - mean; ss += d * d }
            return kotlin.math.sqrt(ss / (n - 1))
        }
    }

    /** Time to reach: only when closing at least this fast (m/s) ... */
    const val TTR_MIN_CLOSING_MPS = 1.0f
    /** ... at most this many seconds away ... */
    const val TTR_MAX_S = 15f
    /** ... with the speed known this well (sigma, m/s) from at least this many distance samples. */
    const val TTR_MAX_V_STD_MPS = 1.5f
    const val TTR_MIN_UPDATES = 3

    /**
     * Seconds until we reach an object [gapM] ahead closing at -[vLongMps], or null when that isn't plausible: not
     * ahead, not closing (or barely), too far off in time, or the speed not known well enough.
     */
    fun timeToReach(gapM: Float, vLongMps: Float, vStdMps: Float, updates: Int): Float? {
        val closing = -vLongMps
        if (gapM <= 0f || !gapM.isFinite() || closing < TTR_MIN_CLOSING_MPS) return null
        if (updates < TTR_MIN_UPDATES || vStdMps > TTR_MAX_V_STD_MPS) return null
        val t = gapM / closing
        return if (t <= TTR_MAX_S) t else null
    }

    /** Cutting in: an object in the next lane within this range along the road (m) ... */
    val CUT_IN_LONG_RANGE_M = -3f..40f
    /**
     * ... moving toward our lane's centre (filtered, at least [CUT_IN_ON_MPS]) and already moved off its own lane's
     * centre toward ours (at least [CUT_IN_MOVED_M]), both together significant against the filter's own uncertainty
     * ([cutInD2] at least [CUT_IN_D2]), for [CUT_IN_CONFIRM] lateral samples in a row ...
     *
     * Why the joint test: the lateral readings scatter ~1 m (R_LAT), so a filtered lateral speed alone is under one
     * sigma at 0.5 m/s and two filtered speeds in a row are strongly correlated (a steady car in the next lane tripped a
     * speed-only rule tens of times an hour). The squared Mahalanobis distance of (moved, speed) from "steady at its
     * lane's centre" under the filter's covariance: with 1 m noise a steady car stays far below 16 (RoadTrackInfoTest
     * feeds thousands of noisy samples), a real cut-in passes it once it has moved about a metre toward us.
     */
    const val CUT_IN_ON_MPS = 0.4f
    const val CUT_IN_MOVED_M = 0.5f
    const val CUT_IN_D2 = 16f
    const val CUT_IN_CONFIRM = 2
    /** ... and no longer once slower than this (hysteresis) or within this of our lane's centre (it is in). */
    const val CUT_IN_OFF_MPS = 0.25f
    const val CUT_IN_CENTRED_M = 0.6f
    /** At least this many lateral samples first. */
    const val CUT_IN_MIN_UPDATES = 3
    /** An object the lane snap has just moved into our lane still counts as coming from its lane for this many samples. */
    const val CUT_IN_LATE_SAMPLES = 4

    /**
     * The joint significance (squared Mahalanobis distance from 0) of having moved [movedM] toward our lane and moving
     * toward it at [towardMps], for the filter's lateral covariance ([xVar], [xvCov], [vVar]; the signs of moved and
     * toward flip together, so the covariance is the filter's as it is). 0 when the covariance is degenerate.
     */
    fun cutInD2(movedM: Float, towardMps: Float, xVar: Float, xvCov: Float, vVar: Float): Float {
        val det = xVar * vVar - xvCov * xvCov
        if (!(det > 0f)) return 0f
        return (movedM * movedM * vVar - 2f * movedM * towardMps * xvCov + towardMps * towardMps * xVar) / det
    }

    /**
     * Whether an object is cutting into our lane, with hysteresis: in an adjacent lane ([lane] +-1, the drawn one; or
     * just drawn into ours from one, [CUT_IN_LATE_SAMPLES]), within [CUT_IN_LONG_RANGE_M], moving toward our lane and
     * already off its lane's centre toward ours, significantly ([cutInD2]), for [CUT_IN_CONFIRM] lateral samples in a
     * row. Once on it stays on (also after its drawn lane becomes ours: the lane snap lags on purpose) while it keeps
     * moving toward the centre at least [CUT_IN_OFF_MPS], is in range and not yet within [CUT_IN_CENTRED_M] of our
     * lane's centre. No allocation.
     */
    class CutIn {
        var on = false; private set
        private var count = 0
        /** The side it comes from (+1 left, -1 right) while on or counting. */
        private var side = 0
        /** The adjacent lane it was last drawn in (0: none), and lateral samples since it was drawn in ours. */
        private var from = 0
        private var inOurs = 0

        /**
         * One lateral sample's filter state, road frame (+ = left): [latRoadM], [vLatMps] and their covariance
         * ([xVar], [xvCov], [vVar]); lanes [widthM] wide.
         */
        fun update(lane: Int?, longM: Float, latRoadM: Float, vLatMps: Float, xVar: Float, xvCov: Float, vVar: Float,
                   latUpdates: Int, widthM: Float = RoadDecode.DEFAULT_LANE_WIDTH_M): Boolean {
            when (lane) {
                1, -1 -> { from = lane; inOurs = 0 }
                0 -> if (from != 0) inOurs++
                else -> from = 0
            }
            val known = latUpdates >= CUT_IN_MIN_UPDATES && longM in CUT_IN_LONG_RANGE_M
            if (on) {
                val toward = -side * vLatMps
                val stillOutside = side * latRoadM > CUT_IN_CENTRED_M
                if (!known || toward < CUT_IN_OFF_MPS || !stillOutside || (lane != null && lane * side < 0)) off()
                return on
            }
            val s = when {
                lane == 1 || lane == -1 -> lane
                lane == 0 && from != 0 && inOurs <= CUT_IN_LATE_SAMPLES -> from
                else -> 0
            }
            if (!known || s == 0) { off(); return on }
            if (s != side) { side = s; count = 0 }
            val toward = -s * vLatMps
            val moved = widthM - s * latRoadM
            val ok = toward >= CUT_IN_ON_MPS && moved >= CUT_IN_MOVED_M && s * latRoadM > CUT_IN_CENTRED_M &&
                cutInD2(moved, toward, xVar, xvCov, vVar) >= CUT_IN_D2
            count = if (ok) count + 1 else 0
            if (count >= CUT_IN_CONFIRM) on = true
            return on
        }

        /** Between lateral samples: out of range along the road is off at once. */
        fun check(longM: Float) { if (longM !in CUT_IN_LONG_RANGE_M) off() }

        /** Forget everything (our own lane changed under it: what was "the next lane" is no longer). */
        fun reset() { off(); side = 0; from = 0; inOurs = 0 }

        private fun off() { on = false; count = 0 }
    }

    /**
     * A steadier class from an object's history: each real sample votes (its class code's class, or when that is
     * UNKNOWN the class its average length and width say, [RoadDecode.sizeClass]); votes fade (x[CLASS_DECAY] per
     * sample). Another known class takes over only once its votes lead by [CLASS_MARGIN]; a known class replaces
     * UNKNOWN as soon as it leads. No allocation per sample.
     */
    class ClassVote {
        private val score = FloatArray(CLASS_COUNT)
        var cls: ObjClass = ObjClass.UNKNOWN; private set
        /** The average real length and width (null: none sent yet). */
        var lengthM: Float? = null; private set
        var widthM: Float? = null; private set
        /** A real class code (not UNKNOWN) has come at least once: the class isn't only guessed from the size. */
        var codeSeen = false; private set
        private var first = true

        /** One real sample: the class [code] decoded and the size, [sizeKnown] when the car sent the length. */
        fun add(code: ObjClass, lengthM: Float, widthM: Float, sizeKnown: Boolean) {
            if (sizeKnown && lengthM > 0f && lengthM.isFinite()) {
                this.lengthM = this.lengthM?.let { it + (lengthM - it) * SIZE_EMA } ?: lengthM
                if (widthM > 0f && widthM.isFinite()) this.widthM = this.widthM?.let { it + (widthM - it) * SIZE_EMA } ?: widthM
            }
            if (code != ObjClass.UNKNOWN) codeSeen = true
            val c = if (code != ObjClass.UNKNOWN) code else RoadDecode.sizeClass(this.lengthM, this.widthM)
            for (i in score.indices) score[i] *= CLASS_DECAY
            score[c.ordinal] += if (c == ObjClass.UNKNOWN) UNKNOWN_VOTE else 1f
            if (first) { cls = c; first = false; return }
            var best = 0
            for (i in 1 until CLASS_COUNT) if (score[i] > score[best]) best = i
            val b = ObjClass.entries[best]
            if (b == cls) return
            val cur = score[cls.ordinal]
            if (cls == ObjClass.UNKNOWN || score[best] >= cur + CLASS_MARGIN) cls = b
        }
    }

    private val CLASS_COUNT = ObjClass.entries.size
    const val CLASS_DECAY = 0.85f
    const val CLASS_MARGIN = 1.0f
    const val UNKNOWN_VOTE = 0.5f
    const val SIZE_EMA = 0.25f

    /**
     * The lead car among [shown] (drawn objects): the one whose id is the cruise's primary target [accTargetId]
     * ([RoadDecode.knownId]) and ahead; else the nearest one ahead in our lane (lane 0). Null: none. Its index.
     *
     * Several drawn objects can carry the target's id for a while (each slot's id is read only every few seconds and
     * the poller re-sends the last one, so a car that moved to another slot can leave a frozen ghost with its id in the
     * old one): a fresh match beats a frozen one ([RoadSmoother.Shown.frozen]), then the one in [prevSlot] (the lead
     * so far), then the nearest.
     */
    fun pickLead(shown: List<RoadSmoother.Shown>, accTargetId: Int?, prevSlot: Int? = null): Int? {
        if (RoadDecode.ACC_TARGET_IS_OBJECT_ID && RoadDecode.knownId(accTargetId)) {
            var best = -1
            for (i in shown.indices) {
                val o = shown[i]
                if (o.id != accTargetId || o.longM <= 0f || o.alpha <= 0f) continue
                if (best < 0 || better(o, shown[best], prevSlot)) best = i
            }
            if (best >= 0) return best
        }
        var best = -1
        for (i in shown.indices) {
            val o = shown[i]
            if (o.lane == 0 && o.longM > 0f && o.alpha > 0f && (best < 0 || o.longM < shown[best].longM)) best = i
        }
        return best.takeIf { it >= 0 }
    }

    /** Of two objects matching the cruise's target id: fresh over frozen, then the lead so far, then the nearer. */
    private fun better(a: RoadSmoother.Shown, b: RoadSmoother.Shown, prevSlot: Int?): Boolean {
        if (a.frozen != b.frozen) return !a.frozen
        if ((a.slot == prevSlot) != (b.slot == prevSlot)) return a.slot == prevSlot
        return a.longM < b.longM
    }

    /** Another lead (not the cruise's target by id) takes over only after being the pick this long (ms) ... */
    const val LEAD_SWITCH_MS = 2_000L

    /**
     * The lead car with hysteresis, so the highlight doesn't hop: the cruise's target read at ~1 Hz can toggle between
     * its id and 0 (none), and two cars in our lane can be about equally near. The lead so far stays while it is still
     * drawn ahead, until another pick has stood for [LEAD_SWITCH_MS]; the cruise's target by id takes over at once, and
     * so does any pick when the lead so far is gone. Allocates nothing.
     */
    class LeadHold {
        /** The lead's slot (null: none). */
        var slot: Int? = null; private set
        private var pending: Int? = null
        private var pendingSet = false
        private var pendingSince = 0L

        /** The lead's index in [shown] at [nowMs] (null: none). */
        fun update(shown: List<RoadSmoother.Shown>, accTargetId: Int?, nowMs: Long): Int? {
            val pick = pickLead(shown, accTargetId, slot)
            val pickSlot = pick?.let { shown[it].slot }
            if (pickSlot == slot) { pendingSet = false; return pick }
            var cur = -1
            val s = slot
            if (s != null) for (i in shown.indices) {
                val o = shown[i]
                if (o.slot == s && o.longM > 0f && o.alpha > 0f) { cur = i; break }
            }
            val byId = pick != null && RoadDecode.ACC_TARGET_IS_OBJECT_ID && RoadDecode.knownId(accTargetId) &&
                shown[pick].id == accTargetId
            if (cur < 0 || byId) return take(pickSlot, pick)
            if (!pendingSet || pending != pickSlot) { pending = pickSlot; pendingSet = true; pendingSince = nowMs }
            return if (nowMs - pendingSince >= LEAD_SWITCH_MS) take(pickSlot, pick) else cur
        }

        private fun take(s: Int?, idx: Int?): Int? { slot = s; pendingSet = false; return idx }

        fun clear() { slot = null; pendingSet = false }
    }
}
