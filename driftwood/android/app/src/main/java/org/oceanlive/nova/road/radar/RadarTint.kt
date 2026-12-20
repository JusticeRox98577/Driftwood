package org.oceanlive.nova.road.radar

/**
 * Closing-speed colours (pure, unit-tested: RadarTintTest). Display only: a tint on the drawing, never a sound, a
 * warning or anything the car does. An object we close in on fast enough that we would reach it within
 * [AMBER_TTC_S] seconds turns amber, within [RED_TTC_S] red; otherwise it stays neutral. The level is 0 (neutral) ..
 * 1 (amber) .. 2 (red), with hysteresis (it goes back only past [RELEASE_FACTOR] x the threshold) so a car at the edge
 * doesn't flicker, and the drawn level eases toward it ([TAU_MS]).
 */
object RadarTint {
    /** Time to reach (s) under which an object is drawn amber, and red. */
    const val AMBER_TTC_S = 4.0f
    const val RED_TTC_S = 2.0f
    /** A level is let go of only once the time to reach is this many times its threshold. */
    const val RELEASE_FACTOR = 1.25f
    /** Closing slower than this (km/h) never tints: following a car at nearly its speed is calm. */
    const val MIN_CLOSING_KMH = 5f
    /** How fast the drawn tint follows its target (ms; a first-order ease). */
    const val TAU_MS = 250f

    /**
     * The target level for an object we reach in [ttcS] seconds (null: not closing, or not known), closing at
     * [relKmh] (negative: closing; null: unknown), its level now [current] (for the hysteresis).
     */
    fun target(ttcS: Float?, relKmh: Float?, current: Int = 0): Int {
        if (ttcS == null || !ttcS.isFinite() || ttcS <= 0f) return 0
        if (relKmh != null && relKmh.isFinite() && -relKmh < MIN_CLOSING_KMH) return 0
        val redOut = RED_TTC_S * if (current >= 2) RELEASE_FACTOR else 1f
        val amberOut = AMBER_TTC_S * if (current >= 1) RELEASE_FACTOR else 1f
        return when {
            ttcS < redOut -> 2
            ttcS < amberOut -> 1
            else -> 0
        }
    }

    /** The drawn level [drawn] eased toward [target] over [dtMs] (never overshoots). */
    fun ease(drawn: Float, target: Int, dtMs: Long): Float = RadarMotion.ease(drawn, target.toFloat(), dtMs, TAU_MS)

    /**
     * The body colour for a drawn level (0..2) from [neutral], [amber] and [red] (ARGB), keeping [neutral]'s alpha.
     * No allocation.
     */
    fun colour(level: Float, neutral: Int, amber: Int, red: Int): Int {
        val l = level.coerceIn(0f, 2f)
        val c = if (l <= 1f) RadarColour.lerp(neutral, amber, l) else RadarColour.lerp(amber, red, l - 1f)
        return RadarColour.withAlpha(c, neutral ushr 24)
    }
}

/** Small colour sums on ARGB ints (pure; no android.graphics so the JVM tests can use them). */
object RadarColour {
    fun a(c: Int) = c ushr 24
    fun r(c: Int) = (c shr 16) and 0xFF
    fun g(c: Int) = (c shr 8) and 0xFF
    fun b(c: Int) = c and 0xFF
    fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        (a.coerceIn(0, 255) shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    fun lerp(x: Int, y: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun m(p: Int, q: Int) = Math.round(p + (q - p) * k)
        return argb(m(a(x), a(y)), m(r(x), r(y)), m(g(x), g(y)), m(b(x), b(y)))
    }

    fun withAlpha(c: Int, alpha: Int): Int = (c and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    /** [c] with its alpha multiplied by [f] (0..1). */
    fun fade(c: Int, f: Float): Int = withAlpha(c, Math.round(a(c) * f.coerceIn(0f, 1f)))

    /** [c] darkened (negative [k]) or lightened (positive [k]) by a share 0..1, alpha kept. */
    fun shade(c: Int, k: Float): Int =
        if (k >= 0f) withAlpha(lerp(c, 0xFFFFFFFF.toInt(), k), a(c)) else withAlpha(lerp(c, 0xFF000000.toInt(), -k), a(c))
}

/** Easing and extrapolation for the drawing (pure, unit-tested). */
object RadarMotion {
    /**
     * [current] moved toward [target] over [dtMs] with a first-order ease of time constant [tauMs] (a step longer
     * than [MAX_STEP_MS], e.g. after the screen was off, counts as that long, so nothing jumps).
     */
    fun ease(current: Float, target: Float, dtMs: Long, tauMs: Float): Float {
        if (dtMs <= 0L) return current
        if (tauMs <= 0f) return target
        val dt = dtMs.coerceAtMost(MAX_STEP_MS).toFloat()
        val k = 1f - kotlin.math.exp(-dt / tauMs)
        return current + (target - current) * k
    }

    /**
     * Where something last at [pos] moving at [velPerS] is [ageMs] later, extrapolated at most [maxMs] (a late sample
     * holds still rather than drifting off).
     */
    fun extrapolate(pos: Float, velPerS: Float, ageMs: Long, maxMs: Long): Float =
        if (!velPerS.isFinite()) pos else pos + velPerS * ageMs.coerceIn(0L, maxMs) / 1000f

    const val MAX_STEP_MS = 200L
}
