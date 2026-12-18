package org.oceanlive.nova.road

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot

/**
 * Smooth motion between the samples (pure, unit-tested: RoadSmootherTest). Positions arrive a few times a second; the
 * screen draws up to 30 times a second. LONGDIST and LATDIST are separate reads at different moments, so each axis
 * keeps its own sample time and speed (worked out only when that axis has a new sample), is extrapolated a little from
 * its own sample time ([EXTRAPOLATE_MS] at most) and eased toward without overshoot. A new object (another id, or a jump
 * of more than [SNAP_M] from where each axis was predicted) appears in place and fades in; one no longer in the scene
 * fades out (the poller decides freshness, from the read periods). Brake lights cross-fade and stay on at least
 * [BRAKE_HOLD_MS]: calm, never flashing.
 */
class RoadSmoother {
    /** One object as drawn now. [alpha] 0..1 (fades), [brake] 0..1 (the brake lights' glow). */
    data class Shown(
        val slot: Int, val id: Int?, val longM: Float, val latM: Float, val widthM: Float, val lengthM: Float,
        val heightM: Float, val cls: ObjClass, val headingRad: Float, val brake: Float, val alpha: Float,
    )

    private class Track(o: RoadObject, now: Long) {
        var id = o.id
        var cls = o.cls
        var targetLong = o.longM; var targetLat = o.latM
        var longAt = o.longAtMs; var latAt = o.latAtMs
        var vLong = 0f; var vLat = 0f
        var long = o.longM; var lat = o.latM
        var width = o.widthM; var length = o.lengthM; var height = o.heightM ?: RoadDecode.defaultHeight(o.cls)
        var targetWidth = o.widthM; var targetLength = o.lengthM; var targetHeight = height
        var heading = o.headingRad ?: 0f
        var alpha = 0f
        var present = true
        var lastSeen = o.lastSeenMs
        var brakeWanted = o.brake
        var brakeOnSince: Long? = if (o.brake) now else null
        var brake = 0f
    }

    private val tracks = HashMap<Int, Track>()
    private var lastFrame: Long? = null

    /** The latest objects (a scene's), at [nowMs]. Slots not in [objects] fade out. */
    fun update(objects: List<RoadObject>, nowMs: Long) {
        val seen = HashSet<Int>()
        for (o in objects) {
            seen += o.slot
            val t = tracks[o.slot]
            // where the track expected each axis to be at its new sample's time (its own speed, its own time)
            val jump = if (t == null) 0f else {
                val dl = ((o.longAtMs - t.longAt).coerceIn(0L, 3_000L)) / 1000f
                val dt = ((o.latAtMs - t.latAt).coerceIn(0L, 3_000L)) / 1000f
                hypot(o.longM - (t.targetLong + t.vLong * dl), o.latM - (t.targetLat + t.vLat * dt))
            }
            if (t == null || (o.id != null && t.id != null && o.id != t.id) || jump > SNAP_M) {
                // a new object (or a jump): in place at once, fading in
                tracks[o.slot] = Track(o, nowMs)
                continue
            }
            if (o.longAtMs > t.longAt) {
                val dt = (o.longAtMs - t.longAt) / 1000f
                t.vLong = if (dt < 3f) ((o.longM - t.targetLong) / dt).coerceIn(-MAX_V_LONG, MAX_V_LONG) else 0f
                t.targetLong = o.longM; t.longAt = o.longAtMs
            } else if (o.longAtMs == t.longAt) t.targetLong = o.longM
            if (o.latAtMs > t.latAt) {
                val dt = (o.latAtMs - t.latAt) / 1000f
                t.vLat = if (dt < 3f) ((o.latM - t.targetLat) / dt).coerceIn(-MAX_V_LAT, MAX_V_LAT) else 0f
                t.targetLat = o.latM; t.latAt = o.latAtMs
            } else if (o.latAtMs == t.latAt) t.targetLat = o.latM
            t.id = o.id ?: t.id
            t.cls = o.cls
            t.targetWidth = o.widthM; t.targetLength = o.lengthM; t.targetHeight = o.heightM ?: RoadDecode.defaultHeight(o.cls)
            t.heading = o.headingRad ?: 0f
            t.present = true
            t.lastSeen = maxOf(t.lastSeen, o.lastSeenMs)
            if (o.brake && !t.brakeWanted) t.brakeOnSince = nowMs
            t.brakeWanted = o.brake
        }
        for ((slot, t) in tracks) if (slot !in seen) t.present = false
    }

    /** Advances to [nowMs] and returns what to draw, far to near. */
    fun frame(nowMs: Long): List<Shown> {
        val dtMs = (lastFrame?.let { nowMs - it } ?: 0L).coerceIn(0L, MAX_FRAME_STEP_MS)
        lastFrame = nowMs
        val kPos = 1f - exp(-dtMs / TAU_POS_MS)
        val kSize = 1f - exp(-dtMs / TAU_SIZE_MS)
        val out = ArrayList<Shown>()
        val gone = ArrayList<Int>()
        for ((slot, t) in tracks) {
            val aheadLong = (nowMs - t.longAt).coerceIn(0L, EXTRAPOLATE_MS) / 1000f
            val aheadLat = (nowMs - t.latAt).coerceIn(0L, EXTRAPOLATE_MS) / 1000f
            val wantLong = t.targetLong + t.vLong * aheadLong
            val wantLat = t.targetLat + t.vLat * aheadLat
            t.long += (wantLong - t.long) * kPos
            t.lat += (wantLat - t.lat) * kPos
            t.width += (t.targetWidth - t.width) * kSize
            t.length += (t.targetLength - t.length) * kSize
            t.height += (t.targetHeight - t.height) * kSize
            // the poller drops positions that are too old (from the read periods); this is only a backstop for a
            // scene that stopped coming (paused), far longer than any read gap
            val stale = !t.present || nowMs - t.lastSeen > STALE_MS
            t.alpha = if (stale) (t.alpha - dtMs / FADE_OUT_MS).coerceAtLeast(0f) else (t.alpha + dtMs / FADE_IN_MS).coerceAtMost(1f)
            val hold = t.brakeOnSince?.let { nowMs - it < BRAKE_HOLD_MS } ?: false
            val brakeTarget = if (t.brakeWanted || hold) 1f else 0f
            val step = dtMs / BRAKE_FADE_MS
            t.brake = if (brakeTarget >= t.brake) (t.brake + step).coerceAtMost(brakeTarget) else (t.brake - step).coerceAtLeast(brakeTarget)
            if (stale && t.alpha <= 0f) { gone += slot; continue }
            out += Shown(slot, t.id, t.long, t.lat, t.width, t.length, t.height, t.cls, t.heading, t.brake, t.alpha)
        }
        gone.forEach { tracks.remove(it) }
        return out.sortedByDescending { it.longM }
    }

    /** Whether anything is still moving or fading (the screen keeps drawing frames while it is). */
    fun busy(): Boolean = tracks.isNotEmpty()

    fun clear() { tracks.clear(); lastFrame = null }

    companion object {
        const val TAU_POS_MS = 200f
        const val TAU_SIZE_MS = 500f
        const val EXTRAPOLATE_MS = 300L
        const val MAX_V_LONG = 60f
        const val MAX_V_LAT = 5f
        const val SNAP_M = 8f
        const val FADE_IN_MS = 300f
        const val FADE_OUT_MS = 500f
        /** A backstop only: the poller's freshness (RoadData.POSITION_TTL_MS, or 3 read periods) decides first. */
        const val STALE_MS = 20_000L
        const val BRAKE_FADE_MS = 250f
        const val BRAKE_HOLD_MS = 600L
        const val MAX_FRAME_STEP_MS = 200L

        /** Pure: whether [a] and [b] are close enough to count as the same place (tests). */
        fun near(a: Float, b: Float, eps: Float = 0.01f) = abs(a - b) <= eps
    }
}
