package org.oceanlive.nova.road.radar

import org.oceanlive.nova.road.RoadDecode
import org.oceanlive.nova.road.RoadSmoother

/**
 * The owner's Road view's per-object drawing state (pure, unit-tested: RadarTracksTest), kept frame to frame on top of
 * what [RoadSmoother] gives (which already moves objects smoothly between samples, extrapolates a little and fades them
 * in and out). Each frame's objects are matched to the tracks here by their object id when driver assist sends one
 * and the object is within [ID_GATE] gates of that track (ids get reused), else to the nearest track within
 * [GATE_LONG_M] x [GATE_LAT_M] (a slot can change hands; a missing id is common), else start a new track. A track keeps the eased closing-speed tint ([RadarTint]) and the shape, which changes only after
 * the new one held [SHAPE_HOLD_MS] (a car never flips between saloon and SUV as its size readings scatter).
 *
 * Fixed arrays, no allocation per frame (the head unit is slow). After [update], [tintOf] and [shapeOf] answer for the
 * same index in the list given.
 */
class RadarTracks(private val capacity: Int = CAPACITY) {
    private val used = BooleanArray(capacity)
    private val id = IntArray(capacity)
    private val long = FloatArray(capacity)
    private val lat = FloatArray(capacity)
    private val level = IntArray(capacity)
    private val drawn = FloatArray(capacity)
    private val shape = arrayOfNulls<RadarShape>(capacity)
    private val pending = arrayOfNulls<RadarShape>(capacity)
    private val pendingSince = LongArray(capacity)
    private val lastSeen = LongArray(capacity)
    private val matched = BooleanArray(capacity)

    private val outTint = FloatArray(capacity)
    private val outShape = arrayOfNulls<RadarShape>(capacity)
    private val outTrack = IntArray(capacity)
    private var outCount = 0
    private var lastNow = Long.MIN_VALUE

    /** Tracks started so far (tests: a track kept by id or nearest neighbour isn't a new one). */
    var started = 0; private set

    /** Matches [shown] (this frame's objects) to the tracks at [nowMs]; our speed [egoMps] (null: unknown) for the shapes. */
    fun update(shown: List<RoadSmoother.Shown>, egoMps: Float?, nowMs: Long) {
        val dt = if (lastNow == Long.MIN_VALUE) 0L else (nowMs - lastNow).coerceAtLeast(0L)
        lastNow = nowMs
        for (t in 0 until capacity) matched[t] = false
        outCount = minOf(shown.size, capacity)
        for (i in 0 until outCount) {
            val o = shown[i]
            var t = -1
            // 1. the same object id, near where that track was (driver assist reuses ids: a lorry's id given to a
            //    pedestrian 40 m away is a new object, not the lorry moved; ID_GATE x the nearest-neighbour gate)
            var idTaken = false
            if (RoadDecode.knownId(o.id)) {
                val want = o.id!!
                for (k in 0 until capacity) if (used[k] && !matched[k] && id[k] == want) {
                    val dl = (o.longM - long[k]) / (ID_GATE * GATE_LONG_M)
                    val da = (o.latM - lat[k]) / (ID_GATE * GATE_LAT_M)
                    if (dl * dl + da * da < 1f) t = k else { idTaken = true; used[k] = false }
                    break
                }
            }
            // 2. the nearest track (without an id of its own that says otherwise) within the gate
            if (t < 0 && !idTaken) {
                var best = 1f
                for (k in 0 until capacity) {
                    if (!used[k] || matched[k]) continue
                    if (RoadDecode.knownId(o.id) && id[k] != NO_ID && id[k] != o.id) continue
                    val dl = (o.longM - long[k]) / GATE_LONG_M
                    val da = (o.latM - lat[k]) / GATE_LAT_M
                    val d2 = dl * dl + da * da
                    if (d2 < best) { best = d2; t = k }
                }
            }
            val ground = o.relSpeedKmh?.let { rel -> egoMps?.takeIf { it.isFinite() }?.let { it + rel / 3.6f } }
            val pick = RadarShapes.pick(o.cls, o.lengthM, o.widthM, o.heightM, ground)
            val ttc = o.timeToReachS
            // 3. a new track
            if (t < 0) {
                t = freeSlot(nowMs)
                used[t] = true; started++
                level[t] = RadarTint.target(ttc, o.relSpeedKmh, 0)
                drawn[t] = level[t].toFloat()   // a new object closing fast appears already tinted
                shape[t] = pick; pending[t] = null
            } else {
                level[t] = RadarTint.target(ttc, o.relSpeedKmh, level[t])
                if (pick == shape[t]) pending[t] = null
                else if (pending[t] != pick) { pending[t] = pick; pendingSince[t] = nowMs }
                else if (nowMs - pendingSince[t] >= SHAPE_HOLD_MS) { shape[t] = pick; pending[t] = null }
            }
            matched[t] = true
            id[t] = if (RoadDecode.knownId(o.id)) o.id!! else NO_ID
            long[t] = o.longM; lat[t] = o.latM
            lastSeen[t] = nowMs
            drawn[t] = RadarTint.ease(drawn[t], level[t], dt)
            outTint[i] = drawn[t]
            outShape[i] = shape[t]
            outTrack[i] = t
        }
        for (k in 0 until capacity) if (used[k] && !matched[k] && nowMs - lastSeen[k] > DROP_MS) used[k] = false
    }

    /** The eased tint level (0 neutral .. 1 amber .. 2 red) of the [i]th object of the last [update]. */
    fun tintOf(i: Int): Float = if (i in 0 until outCount) outTint[i] else 0f

    /** The shape of the [i]th object of the last [update] (null: beyond the capacity: the caller picks one itself). */
    fun shapeOf(i: Int): RadarShape? = if (i in 0 until outCount) outShape[i] else null

    /** The track index the [i]th object was matched to (tests), -1 when none. */
    fun trackOf(i: Int): Int = if (i in 0 until outCount) outTrack[i] else -1

    /** Live tracks (tests). */
    val size: Int get() = used.count { it }

    fun clear() {
        for (k in 0 until capacity) used[k] = false
        outCount = 0; lastNow = Long.MIN_VALUE
    }

    /** A free track, else the one unseen longest. */
    private fun freeSlot(nowMs: Long): Int {
        for (k in 0 until capacity) if (!used[k]) return k
        var oldest = 0
        for (k in 0 until capacity) if (!matched[k] && (matched[oldest] || lastSeen[k] < lastSeen[oldest])) oldest = k
        return oldest
    }

    companion object {
        const val CAPACITY = 24
        const val NO_ID = Int.MIN_VALUE
        /** The nearest-neighbour gate (m): along the road, and sideways. */
        const val GATE_LONG_M = 6f
        const val GATE_LAT_M = 1.8f
        /** A track's own id is only believed within this many nearest-neighbour gates of where it was. */
        const val ID_GATE = 3f
        /** A new shape must hold this long before it is drawn. */
        const val SHAPE_HOLD_MS = 700L
        /** A track unseen this long is let go of. */
        const val DROP_MS = 1_500L
    }
}
