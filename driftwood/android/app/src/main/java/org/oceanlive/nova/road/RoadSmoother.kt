package org.oceanlive.nova.road

import kotlin.math.abs
import kotlin.math.exp

/**
 * Smooth motion between the samples (pure, unit-tested: RoadSmootherTest). Positions arrive a few times a second; the
 * screen draws up to 30 times a second. LONGDIST and LATDIST are separate reads at different moments, so each axis
 * keeps its own sample time. Seen on the car 2026-12-18: positions drop to 0 between updates and lateral readings
 * scatter, so the drawing is deliberately calm:
 *
 * - Only a REAL sample moves an object: an axis whose read time is newer than the last one. A held object (the poller
 *   re-sending the last real position, [RoadObject.held]) or one with nothing new for longer than its reads usually take
 *   is frozen: it stays exactly where it is (no speed, no extrapolation), and fades out once no real sample has come for
 *   [STALE_MS] (or a few of its usual read gaps, at most [STALE_MAX_MS]).
 * - A new object (or another id in the slot) is shown only after [CONFIRM_SAMPLES] real samples that agree
 *   ([RoadTrack.consistent]); it then appears in place and fades in. A candidate waits for its second sample as long
 *   as the slot's reads take ([candidateAfterMs], from [RoadObject.posPeriodMs]), so rarely read objects appear too.
 * - A sample that implies impossible motion (a jump, [RoadTrack]) is ignored ([rejectedJumps] counts them); the same
 *   jumped sample re-sent (the poller re-sends its cached objects) counts once. After [JUMP_ACCEPT_SAMPLES] distinct
 *   jumped samples in a row that agree with each other, the slot holds a new object: the track starts again there
 *   (without blinking: it keeps its opacity).
 * - Sideways, an object is drawn at its lane's centre ([RoadTrack.LaneSnap], with hysteresis, in road coordinates:
 *   [RoadTrack.RoadFrame], so it follows the curve and our offset as the lane lines do), eased slowly ([TAU_LAT_MS], at
 *   most [MAX_V_LAT] m/s); along the road it follows its samples more closely ([TAU_LONG_MS]), extrapolated at most
 *   [EXTRAPOLATE_MS] from its last sample while fresh.
 *
 * Brake lights cross-fade and stay on at least [BRAKE_HOLD_MS]: calm, never flashing.
 */
class RoadSmoother {
    /** One object as drawn now. [alpha] 0..1 (fades), [brake] 0..1 (the brake lights' glow). */
    data class Shown(
        val slot: Int, val id: Int?, val longM: Float, val latM: Float, val widthM: Float, val lengthM: Float,
        val heightM: Float, val cls: ObjClass, val headingRad: Float, val brake: Float, val alpha: Float,
    )

    private class Track(o: RoadObject, now: Long, road: RoadTrack.RoadFrame, var confirmed: Boolean) {
        var id = o.id
        var cls = o.cls
        /** The last accepted real sample per axis, and when it was read. */
        var sampleLong = o.longM; var sampleLat = o.latM
        var longAt = o.longAtMs; var latAt = o.latAtMs
        var vLong = 0f
        var long = o.longM
        /** The read gap between lateral samples (null: one so far), and how often the poller reads the slot. */
        var latGapMs: Float? = null
        var posPeriod: Long? = o.posPeriodMs
        val lane = RoadTrack.LaneSnap().apply {
            sample(road.toRoad(o.latM, o.longM), road.laneWidthM, o.latAtMs, o.posPeriodMs?.toFloat() ?: 0f)
        }
        /** The eased lateral in road coordinates, and where it is drawn (car coordinates; only moves while not frozen). */
        var lat = lane.centre(road.laneWidthM) ?: road.toRoad(o.latM, o.longM)
        var drawLat = road.fromRoad(lat, o.longM)
        var width = o.widthM; var length = o.lengthM; var height = o.heightM ?: RoadDecode.defaultHeight(o.cls)
        var targetWidth = o.widthM; var targetLength = o.lengthM; var targetHeight = height
        var heading = o.headingRad ?: 0f
        var alpha = 0f
        var present = true
        var held = o.held
        /** When the last real sample was read, and the usual gap between real samples (null: one sample so far). */
        var lastRealAt = maxOf(o.longAtMs, o.latAtMs)
        var gapMs: Float? = null
        var samples = 1
        /** Jumped samples in a row (ignored), the latest of them, and the read times of the latest jumped axes. */
        var jump: RoadTrack.Sample? = null
        var jumpCount = 0
        var jumpLongAt = Long.MIN_VALUE
        var jumpLatAt = Long.MIN_VALUE
        var brakeWanted = o.brake
        var brakeOnSince: Long? = if (o.brake) now else null
        var brake = 0f
    }

    private val tracks = HashMap<Int, Track>()
    private var lastFrame: Long? = null
    private var road = RoadTrack.RoadFrame()

    /** Samples ignored as impossible jumps so far (debug, tests). */
    var rejectedJumps = 0; private set

    /** [update] on a straight road, centred in our lane, with lanes [laneWidthM] wide. */
    fun update(objects: List<RoadObject>, nowMs: Long, laneWidthM: Float = RoadDecode.DEFAULT_LANE_WIDTH_M) =
        update(objects, nowMs, RoadTrack.RoadFrame(laneWidthM))

    /**
     * The latest objects (a scene's), at [nowMs], with the road to snap to ([RoadTrack.roadFrame] of the scene's lanes).
     * Slots not in [objects] fade out.
     */
    fun update(objects: List<RoadObject>, nowMs: Long, frame: RoadTrack.RoadFrame) {
        road = frame
        val laneW = frame.laneWidthM
        val seen = HashSet<Int>()
        for (o in objects) {
            seen += o.slot
            val t = tracks[o.slot]
            if (t == null || (o.id != null && t.id != null && o.id != t.id)) {
                // a new object: a candidate until a second real sample agrees (a held one is never a new object, nor
                // a sample already too old to be confirmed)
                if (!o.held && nowMs - maxOf(o.longAtMs, o.latAtMs) <= candidateAfterMs(o.posPeriodMs))
                    tracks[o.slot] = Track(o, nowMs, frame, confirmed = false)
                continue
            }
            t.present = true
            if (o.posPeriodMs != null) t.posPeriod = o.posPeriodMs
            t.held = o.held
            t.cls = o.cls
            t.targetWidth = o.widthM; t.targetLength = o.lengthM; t.targetHeight = o.heightM ?: RoadDecode.defaultHeight(o.cls)
            t.heading = o.headingRad ?: 0f
            if (o.brake && !t.brakeWanted) t.brakeOnSince = nowMs
            t.brakeWanted = o.brake
            if (o.held) continue
            // new: read after the last accepted sample AND after the last rejected one (a jumped sample re-sent with
            // the next scene is no new evidence)
            val newLong = o.longAtMs > maxOf(t.longAt, t.jumpLongAt)
            val newLat = o.latAtMs > maxOf(t.latAt, t.jumpLatAt)
            if (!newLong && !newLat) continue                       // the same sample again: nothing moves
            val s = RoadTrack.Sample(if (newLong) o.longM else null, o.longAtMs, if (newLat) o.latM else null, o.latAtMs)
            val last = RoadTrack.Sample(t.sampleLong, t.longAt, t.sampleLat, t.latAt)
            if (!RoadTrack.consistent(last, s)) {
                if (!t.confirmed) { tracks[o.slot] = Track(o, nowMs, frame, confirmed = false); continue }
                rejectedJumps++
                if (newLong) t.jumpLongAt = o.longAtMs
                if (newLat) t.jumpLatAt = o.latAtMs
                val prev = t.jump
                t.jumpCount = if (prev != null && RoadTrack.consistent(prev, s)) t.jumpCount + 1 else 1
                t.jump = s
                if (t.jumpCount >= JUMP_ACCEPT_SAMPLES) {
                    // the slot holds another object now: start again where it is (already seen twice: shown at once,
                    // keeping its opacity so a real object doesn't blink out and back)
                    tracks[o.slot] = Track(o, nowMs, frame, confirmed = true).also {
                        it.alpha = t.alpha; it.brake = t.brake; it.posPeriod = it.posPeriod ?: t.posPeriod
                    }
                }
                continue
            }
            t.jump = null; t.jumpCount = 0
            if (newLong) {
                val dt = (o.longAtMs - t.longAt) / 1000f
                t.vLong = if (dt < 3f) ((o.longM - t.sampleLong) / dt).coerceIn(-MAX_V_LONG, MAX_V_LONG) else 0f
                t.sampleLong = o.longM; t.longAt = o.longAtMs
            }
            if (newLat) {
                val g = (o.latAtMs - t.latAt).toFloat()
                if (g > 0f) t.latGapMs = t.latGapMs?.let { it + (g - it) * GAP_EMA } ?: g
                t.sampleLat = o.latM; t.latAt = o.latAtMs
                val gap = maxOf(t.latGapMs ?: 0f, t.posPeriod?.toFloat() ?: 0f)
                t.lane.sample(frame.toRoad(o.latM, t.sampleLong), laneW, o.latAtMs, gap)
            }
            val at = maxOf(t.longAt, t.latAt)
            val gap = (at - t.lastRealAt).toFloat()
            if (gap > 0f) t.gapMs = t.gapMs?.let { it + (gap - it) * GAP_EMA } ?: gap
            t.lastRealAt = at
            t.samples++
            t.id = o.id ?: t.id
            if (!t.confirmed && t.samples >= CONFIRM_SAMPLES) {
                // shown from now on: in place at its latest sample, fading in
                t.confirmed = true
                t.long = t.sampleLong
                t.lat = t.lane.centre(laneW) ?: frame.toRoad(t.sampleLat, t.sampleLong)
                t.drawLat = frame.fromRoad(t.lat, t.long)
            }
        }
        for ((slot, t) in tracks) if (slot !in seen) t.present = false
    }

    /** Advances to [nowMs] and returns what to draw, far to near. */
    fun frame(nowMs: Long): List<Shown> {
        val dtMs = (lastFrame?.let { nowMs - it } ?: 0L).coerceIn(0L, MAX_FRAME_STEP_MS)
        lastFrame = nowMs
        val kLong = 1f - exp(-dtMs / TAU_LONG_MS)
        val kLat = 1f - exp(-dtMs / TAU_LAT_MS)
        val kSize = 1f - exp(-dtMs / TAU_SIZE_MS)
        val laneW = road.laneWidthM
        val out = ArrayList<Shown>()
        val gone = ArrayList<Int>()
        for ((slot, t) in tracks) {
            val sinceReal = nowMs - t.lastRealAt
            if (!t.confirmed) {
                // a candidate nobody confirmed: forgotten once it would have faded
                // (waiting as long as the slot's reads take: a far, rarely read object must get its second sample)
                if (!t.present || sinceReal > candidateAfterMs(t.posPeriod)) gone += slot
                continue
            }
            if (!frozen(t, nowMs)) {
                t.lane.tick(nowMs)
                val ahead = (nowMs - t.longAt).coerceIn(0L, EXTRAPOLATE_MS) / 1000f
                val wantLong = t.sampleLong + t.vLong * ahead
                t.long += (wantLong - t.long) * kLong
                val wantLat = t.lane.centre(laneW) ?: road.toRoad(t.sampleLat, t.sampleLong)
                val maxStep = MAX_V_LAT * dtMs / 1000f
                t.lat += ((wantLat - t.lat) * kLat).coerceIn(-maxStep, maxStep)
                t.drawLat = road.fromRoad(t.lat, t.long)
            }
            t.width += (t.targetWidth - t.width) * kSize
            t.length += (t.targetLength - t.length) * kSize
            t.height += (t.targetHeight - t.height) * kSize
            val stale = !t.present || sinceReal > staleAfter(t)
            t.alpha = if (stale) (t.alpha - dtMs / FADE_OUT_MS).coerceAtLeast(0f) else (t.alpha + dtMs / FADE_IN_MS).coerceAtMost(1f)
            val hold = t.brakeOnSince?.let { nowMs - it < BRAKE_HOLD_MS } ?: false
            val brakeTarget = if (t.brakeWanted || hold) 1f else 0f
            val step = dtMs / BRAKE_FADE_MS
            t.brake = if (brakeTarget >= t.brake) (t.brake + step).coerceAtMost(brakeTarget) else (t.brake - step).coerceAtLeast(brakeTarget)
            if (stale && t.alpha <= 0f) { gone += slot; continue }
            out += Shown(slot, t.id, t.long, t.drawLat, t.width, t.length, t.height, t.cls, t.heading, t.brake, t.alpha)
        }
        gone.forEach { tracks.remove(it) }
        return out.sortedByDescending { it.longM }
    }

    /** Held by the poller, gone from the scene, or nothing new for longer than its reads usually take: stays still. */
    private fun frozen(t: Track, nowMs: Long): Boolean =
        t.held || !t.present || nowMs - t.lastRealAt > freezeAfter(t)

    private fun freezeAfter(t: Track): Long =
        ((t.gapMs ?: DEFAULT_GAP_MS) * FREEZE_GAPS).toLong().coerceIn(FREEZE_MIN_MS, FREEZE_MAX_MS)

    private fun staleAfter(t: Track): Long =
        ((t.gapMs ?: 0f) * STALE_GAPS).toLong().coerceIn(STALE_MS, STALE_MAX_MS)

    /**
     * How long a candidate (one real sample) waits for its second: [CANDIDATE_GAPS] of the slot's position read period
     * [posPeriodMs] (at least [STALE_MS], at most [CANDIDATE_MAX_MS]; unknown period: [STALE_MAX_MS]).
     */
    fun candidateAfterMs(posPeriodMs: Long?): Long =
        posPeriodMs?.let { (it * CANDIDATE_GAPS).toLong().coerceIn(STALE_MS, CANDIDATE_MAX_MS) } ?: STALE_MAX_MS

    /** Whether anything is still moving or fading (the screen keeps drawing frames while it is). */
    fun busy(): Boolean = tracks.isNotEmpty()

    fun clear() { tracks.clear(); lastFrame = null }

    companion object {
        const val TAU_LONG_MS = 200f
        /** Sideways is eased more slowly: the lateral readings scatter more and a lane change is slow anyway. */
        const val TAU_LAT_MS = 600f
        const val TAU_SIZE_MS = 500f
        const val EXTRAPOLATE_MS = 300L
        const val MAX_V_LONG = RoadTrack.MAX_LONG_SPEED_MPS
        /** The drawn lateral position never moves faster than this (m/s). */
        const val MAX_V_LAT = 2f
        const val FADE_IN_MS = 300f
        const val FADE_OUT_MS = 500f
        /** Real samples that must agree before a new object is shown. */
        const val CONFIRM_SAMPLES = 2
        /** Jumped samples in a row (agreeing with each other) after which the slot is taken to hold a new object. */
        const val JUMP_ACCEPT_SAMPLES = 2
        /** No real sample for this long: the object fades out (longer only for objects read that rarely). */
        const val STALE_MS = 2_000L
        const val STALE_MAX_MS = 4_500L
        const val STALE_GAPS = 1.5f
        /** A candidate waits for its second sample this many of its slot's position read periods (bounded). */
        const val CANDIDATE_GAPS = 2.5f
        const val CANDIDATE_MAX_MS = 15_000L
        /** No real sample for this many usual gaps (within the bounds): the object stays still. */
        const val FREEZE_GAPS = 1.5f
        const val FREEZE_MIN_MS = 400L
        const val FREEZE_MAX_MS = 2_000L
        const val DEFAULT_GAP_MS = 1_000f
        const val GAP_EMA = 0.3f
        const val BRAKE_FADE_MS = 250f
        const val BRAKE_HOLD_MS = 600L
        const val MAX_FRAME_STEP_MS = 200L

        /** Pure: whether [a] and [b] are close enough to count as the same place (tests). */
        fun near(a: Float, b: Float, eps: Float = 0.01f) = abs(a - b) <= eps
    }
}
