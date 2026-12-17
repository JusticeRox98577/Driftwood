package org.oceanlive.nova.nav.guide

/**
 * Decodes the gateway's encoded polyline (Google's format, precision 6) straight into primitive arrays, so a long
 * route costs a few hundred KB and no objects per point. Navigation's own copy, so it doesn't depend on route/.
 */
object Polyline6 {
    class Points(val lat: DoubleArray, val lon: DoubleArray) {
        val size get() = lat.size
    }

    fun decode(s: String, precision: Int = 6): Points {
        val factor = Math.pow(10.0, precision.toDouble())
        // at most one point per 2 characters: grow as needed, trim at the end
        var lat = DoubleArray(maxOf(16, s.length / 6)); var lon = DoubleArray(lat.size)
        var n = 0
        var i = 0; var la = 0L; var lo = 0L
        fun next(): Long? {
            var result = 0L; var shift = 0
            while (true) {
                if (i >= s.length) return null
                val b = s[i++].code - 63
                if (b < 0 || b > 63) return null
                result = result or ((b and 0x1f).toLong() shl shift)
                shift += 5
                if (b < 0x20) break
                if (shift > 60) return null
            }
            return if (result and 1L != 0L) (result shr 1).inv() else result shr 1
        }
        while (i < s.length) {
            val dLat = next() ?: break
            val dLon = next() ?: break
            la += dLat; lo += dLon
            if (n == lat.size) { lat = lat.copyOf(n * 2); lon = lon.copyOf(n * 2) }
            lat[n] = la / factor; lon[n] = lo / factor; n++
        }
        return Points(lat.copyOf(n), lon.copyOf(n))
    }

    /** Cumulative distance along the points, metres (first is 0). */
    fun cumulativeM(p: Points): DoubleArray {
        val out = DoubleArray(p.size)
        for (k in 1 until p.size) out[k] = out[k - 1] + NavGeo.distanceM(p.lat[k - 1], p.lon[k - 1], p.lat[k], p.lon[k])
        return out
    }
}
