package org.oceanlive.nova.road.radar

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/*
 * The owner's Road view (BuildConfig.OWNER_PREVIEW_FEATURES only; ui/RadarScreen.kt). Display only: everything in this
 * package works on the scene the Road view already has (road/RoadModel.kt, RoadSmoother.Shown). Nothing here reads the
 * car, and nothing here writes anything (RadarReadOnlyTest).
 */

/**
 * The camera of the owner's Road view (pure, unit-tested: RadarCameraTest): above and behind our car, tilted down by
 * [pitchDeg], so the road runs up to a horizon near the top and our car sits low in the middle. World: [lat] metres to
 * the LEFT of our car's centre line, [long] metres ahead of its centre, [up] metres above the road. Screen: pixels
 * from the top-left. Projection writes into a caller's array (no allocation per point: it runs for every point of
 * every frame on a slow head unit).
 */
class RadarCamera private constructor(
    val widthPx: Float,
    val heightPx: Float,
    val pitchDeg: Float,
    val camHeightM: Float,
    val camBackM: Float,
    val focalPx: Float,
    /** The principal point's y (where the optical axis meets the screen). */
    val centreY: Float,
    val minLongM: Float,
    val maxLongM: Float,
) {
    private val cosP = cos(Math.toRadians(pitchDeg.toDouble())).toFloat()
    private val sinP = sin(Math.toRadians(pitchDeg.toDouble())).toFloat()
    val centreX: Float get() = widthPx / 2f

    /** Where the road meets the sky. */
    val horizonY: Float = centreY - focalPx * tan(Math.toRadians(pitchDeg.toDouble())).toFloat()

    /** Depth along the optical axis of a point [long] ahead and [up] high (tiny or negative: behind the camera). */
    fun depth(longM: Float, upM: Float): Float = (longM + camBackM) * cosP - (upM - camHeightM) * sinP

    /**
     * Projects one point into [out] at [at] (x, then y). Returns false (and leaves [out] alone) for a point too close to,
     * or behind, the camera. No range check: the caller clips by [minLongM]..[maxLongM] where it matters.
     */
    fun project(latM: Float, longM: Float, upM: Float, out: FloatArray, at: Int = 0): Boolean {
        val f = longM + camBackM
        val u = upM - camHeightM
        val d = f * cosP - u * sinP
        if (d < MIN_DEPTH_M) return false
        val v = f * sinP + u * cosP
        out[at] = centreX - focalPx * latM / d
        out[at + 1] = centreY - focalPx * v / d
        return true
    }

    /** Screen x of a point (NaN: behind the camera). */
    fun x(latM: Float, longM: Float, upM: Float = 0f): Float {
        val d = depth(longM, upM); return if (d < MIN_DEPTH_M) Float.NaN else centreX - focalPx * latM / d
    }

    /** Screen y of a point (NaN: behind the camera). */
    fun y(latM: Float, longM: Float, upM: Float = 0f): Float {
        val d = depth(longM, upM)
        if (d < MIN_DEPTH_M) return Float.NaN
        return centreY - focalPx * ((longM + camBackM) * sinP + (upM - camHeightM) * cosP) / d
    }

    /** Pixels per metre (sideways) on the road [longM] ahead (0 behind the camera): object sizes and line widths. */
    fun scaleAt(longM: Float, upM: Float = 0f): Float = depth(longM, upM).let { if (it < MIN_DEPTH_M) 0f else focalPx / it }

    /**
     * How visible something [longM] ahead is (0..1): full in the middle of the range, fading over the last [RANGE_FADE]
     * of it toward [maxLongM] and over the metres behind our car toward [minLongM]. Calm: things never pop in or out.
     */
    fun rangeFade(longM: Float): Float {
        if (longM >= maxLongM || longM <= minLongM) return 0f
        val farStart = maxLongM * (1f - RANGE_FADE)
        val far = if (longM > farStart) ((maxLongM - longM) / (maxLongM - farStart)).coerceIn(0f, 1f) else 1f
        val nearStart = minLongM * 0.4f
        val near = if (longM < nearStart) ((longM - minLongM) / (nearStart - minLongM)).coerceIn(0f, 1f) else 1f
        return smooth(far) * smooth(near)
    }

    companion object {
        const val MIN_DEPTH_M = 0.5f
        /** The share of the range ahead over which objects fade out toward its end. */
        const val RANGE_FADE = 0.22f
        /** Where our car's rear sits ([egoRearFrac]) and the horizon ([horizonFrac]), as shares of the height. */
        private const val EGO_REAR_M = -2.6f
        /** The compact view's range ahead (m) and where its far end sits (share of the height from the top). */
        const val COMPACT_RANGE_M = 45f
        const val COMPACT_FAR_FRAC = 0.24f

        private fun smooth(t: Float) = t * t * (3f - 2f * t)

        /** 0 for a wide landscape view (1.6:1 and wider) .. 1 for a tall portrait one (0.6:1 and taller). */
        fun portraitness(w: Float, h: Float): Float = if (h <= 0f) 0f else ((1.6f - w / h) / 1.0f).coerceIn(0f, 1f)

        /**
         * The camera for a [w] x [h] view: a low, wide Tesla-like view in landscape, a steeper one in portrait (which has
         * more height to fill). Our car's rear at [egoRearFrac], the horizon near [horizonFrac]; at least [minHalfSpanM]
         * of road on either side of our car is in view. [compact]: the mini radar and Home card: a shorter range
         * ([COMPACT_RANGE_M]) zoomed in so that its far end sits at [COMPACT_FAR_FRAC] (little empty sky in a small window).
         */
        fun forView(w: Float, h: Float, compact: Boolean = false): RadarCamera {
            val k = portraitness(w, h)
            // the compact view stands farther back with a longer lens: the cars ahead are drawn larger beside ours
            val pitch = 14f + 16f * k + (if (compact) 3f else 0f)
            val camH = 5.5f + 3.5f * k + (if (compact) 2f else 0f)
            val back = 10.5f + 1.5f * k + (if (compact) 6f else 0f)
            val horizonFrac = (if (compact) 0.12f else 0.14f) + 0.04f * k
            val egoFrac = (if (compact) 0.92f else 0.90f) - 0.04f * k
            val minHalfSpanM = (if (compact) 4.2f else 5.5f) - 0.6f * k
            val maxLong = if (compact) COMPACT_RANGE_M else 140f
            val cosP = cos(Math.toRadians(pitch.toDouble())).toFloat()
            val sinP = sin(Math.toRadians(pitch.toDouble())).toFloat()
            val tanP = sinP / cosP
            // the ego rear's v/d (where it lands relative to the optical axis)
            val fe = EGO_REAR_M + back; val ue = -camH
            val vdEgo = (fe * sinP + ue * cosP) / (fe * cosP - ue * sinP)
            var focal = if (compact) {
                // the range's far end (not the horizon) placed near the top: zoomed in on the road that is drawn
                val ff = maxLong + back; val uf = -camH
                val vdFar = (ff * sinP + uf * cosP) / (ff * cosP - uf * sinP)
                (egoFrac - COMPACT_FAR_FRAC) * h / (vdFar - vdEgo)
            } else (egoFrac - horizonFrac) * h / (tanP - vdEgo)
            val d0 = back * cosP + camH * sinP
            focal = minOf(focal, (w / 2f) * d0 / minHalfSpanM).coerceAtLeast(1f)
            val cy = egoFrac * h + focal * vdEgo
            return RadarCamera(w, h, pitch, camH, back, focal, cy,
                minLongM = if (compact) -8f else -10f, maxLongM = maxLong)
        }

        /** Lane centre offset (to the left) at [longM] ahead on a road of curvature [c] (1/m, + = bending left). */
        fun bend(c: Float, longM: Float): Float = if (longM <= 0f) 0f else 0.5f * c * longM * longM

        /** The road's direction [longM] ahead (radians, + = to the left), from its curvature. */
        fun roadYaw(c: Float, longM: Float): Float = if (longM <= 0f) 0f else c * longM
    }
}
