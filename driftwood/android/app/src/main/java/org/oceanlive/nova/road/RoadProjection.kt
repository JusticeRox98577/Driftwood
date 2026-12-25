package org.oceanlive.nova.road

/**
 * The Road view's camera (pure, unit-tested: RoadProjectionTest): a pinhole [camBackM] metres behind our car and
 * [camHeightM] up, looking ahead, with the horizon at [horizonFrac] of the height. World: [lat] metres to the left,
 * [long] metres ahead of our car. Screen: pixels from the top-left.
 */
class RoadProjection(
    val widthPx: Float,
    val heightPx: Float,
    val horizonFrac: Float = 0.38f,
    val camHeightM: Float = 6f,
    val camBackM: Float = 12f,
    val focalPx: Float = 0.9f * heightPx,
    val minLongM: Float = -8f,
    val maxLongM: Float = 90f,
) {
    val horizonY: Float get() = heightPx * horizonFrac
    val centreX: Float get() = widthPx / 2f

    /** Depth from the camera; tiny or negative depths aren't drawn. */
    private fun depth(longM: Float): Float? = (longM + camBackM).takeIf { it > MIN_DEPTH_M }

    /** Screen x, y for a point on the road; null outside [minLongM]..[maxLongM]. */
    fun toScreen(latM: Float, longM: Float): Pair<Float, Float>? {
        if (longM < minLongM || longM > maxLongM) return null
        val z = depth(longM) ?: return null
        return (centreX + focalPx * (-latM) / z) to (horizonY + focalPx * camHeightM / z)
    }

    /** Screen x, y for a point [upM] metres above the road (box tops). */
    fun toScreenUp(latM: Float, longM: Float, upM: Float): Pair<Float, Float>? {
        if (longM < minLongM || longM > maxLongM) return null
        val z = depth(longM) ?: return null
        return (centreX + focalPx * (-latM) / z) to (horizonY + focalPx * (camHeightM - upM) / z)
    }

    /** [toScreenUp] into [out] at [at] (x, then y); false outside the range. For what is drawn anew in every frame: it makes nothing. */
    fun project(latM: Float, longM: Float, upM: Float, out: FloatArray, at: Int): Boolean {
        val z = longM + camBackM
        if (longM < minLongM || longM > maxLongM || z <= MIN_DEPTH_M) return false
        out[at] = centreX - focalPx * latM / z
        out[at + 1] = horizonY + focalPx * (camHeightM - upM) / z
        return true
    }

    /** Pixels per metre (sideways) at [longM] ahead. */
    fun scaleAt(longM: Float): Float = depth(longM)?.let { focalPx / it } ?: 0f

    companion object {
        const val MIN_DEPTH_M = 0.5f

        /** The full page: horizon high, ~150 m ahead, our car in the lower third. */
        fun page(w: Float, h: Float) = RoadProjection(w, h, horizonFrac = 0.12f, camHeightM = 8f, camBackM = 15f,
            focalPx = minOf(1.1f * h, 1.6f * w), minLongM = -8f, maxLongM = 150f)

        /** The Home card (wide and low): objects within 60 m. */
        fun compact(w: Float, h: Float) = RoadProjection(w, h, horizonFrac = 0.05f, camHeightM = 7f, camBackM = 15f,
            focalPx = 1.6f * h, minLongM = -6f, maxLongM = 60f)

        /** Lane centre offset (to the left) at [longM] ahead on a road of curvature [c] (1/m, + = bending left). */
        fun bend(c: Float, longM: Float): Float = if (longM <= 0f) 0f else 0.5f * c * longM * longM
    }
}
