package org.oceanlive.nova.nav.guide

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Small geometry for guidance: metres and degrees on a sphere. Pure, no Android. */
object NavGeo {
    const val EARTH_M = 6_371_008.8
    private const val RAD = PI / 180.0

    /** Great-circle distance, metres. */
    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = (lat2 - lat1) * RAD
        val dLon = (lon2 - lon1) * RAD
        val a = sin(dLat / 2).let { it * it } + cos(lat1 * RAD) * cos(lat2 * RAD) * sin(dLon / 2).let { it * it }
        return 2 * EARTH_M * atan2(sqrt(a), sqrt(1 - a))
    }

    /** Initial bearing from point 1 to point 2, degrees 0..360 (0 = north). */
    fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = lat1 * RAD; val p2 = lat2 * RAD; val dl = (lon2 - lon1) * RAD
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return norm(atan2(y, x) / RAD)
    }

    fun norm(deg: Double): Double = ((deg % 360.0) + 360.0) % 360.0

    /** The smaller angle between two bearings, 0..180. */
    fun angleDiff(a: Double, b: Double): Double = abs(((a - b) % 360.0 + 540.0) % 360.0 - 180.0)

    /** Bearing [t] (0..1) of the way from [a] to [b], turning the short way round; 0..360. */
    fun lerpBearing(a: Double, b: Double, t: Double): Double {
        val d = ((b - a) % 360.0 + 540.0) % 360.0 - 180.0
        return norm(a + d * t)
    }

    /** Metres east and north of (lat0, lon0): flat enough over a few km. */
    fun toXY(lat0: Double, lon0: Double, lat: Double, lon: Double, out: DoubleArray) {
        out[0] = (lon - lon0) * RAD * EARTH_M * cos(lat0 * RAD)
        out[1] = (lat - lat0) * RAD * EARTH_M
    }

    /**
     * Speed from two fixes [dM] metres and [dtMs] apart, or null when the gap is too short or too long to say
     * (under 0.5 s or over 10 s) or the answer is impossible for a car (over 70 m/s: a jumpy fix).
     */
    fun speedFrom(dM: Double, dtMs: Long): Double? {
        if (dtMs < 500 || dtMs > 10_000) return null
        val v = dM / (dtMs / 1000.0)
        return if (v > 70.0) null else v
    }
}
