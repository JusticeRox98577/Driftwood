package org.oceanlive.nova.nav.guide

import kotlin.math.roundToInt

/**
 * Distances and times as the driver reads them, in coarse steps so the screen only redraws when the text changes:
 * 10 m steps under 1 km (50 m above 300 m), 0.1 km to 10 km, whole km above; feet under 0.1 mi, then 0.1 mi. Pure.
 */
object NavFormat {
    private const val M_PER_MI = 1609.344
    private const val FT_PER_M = 3.28084

    /** Unit codes of [distanceParts] (the ICC driver display's distance units: docs/icc-cluster-nav.md §1.4). */
    const val UNIT_MI: Byte = 1
    const val UNIT_FT: Byte = 2
    const val UNIT_KM: Byte = 3
    const val UNIT_M: Byte = 4

    fun distance(m: Double, imperial: Boolean): String {
        val (n, u) = distanceParts(m, imperial)
        return "$n ${unitName(u)}"
    }

    /**
     * The distance as a number (already rounded, "." as the decimal point) and its unit code ([UNIT_FT], [UNIT_MI],
     * [UNIT_M], [UNIT_KM]). [distance] is built from it, so the driver display and Nova's screen always agree. Pure.
     */
    fun distanceParts(m: Double, imperial: Boolean): Pair<String, Byte> {
        val x = maxOf(0.0, m)
        if (imperial) {
            val mi = x / M_PER_MI
            if (mi < 0.1) {
                val ft = x * FT_PER_M
                val step = if (ft < 300) 10 else 50
                return "${(ft / step).roundToInt() * step}" to UNIT_FT
            }
            return (if (mi < 10) "%.1f".format(java.util.Locale.US, mi) else "${mi.roundToInt()}") to UNIT_MI
        }
        if (x < 1000) {
            val step = if (x < 300) 10 else 50
            val r = (x / step).roundToInt() * step
            return if (r >= 1000) "1.0" to UNIT_KM else "$r" to UNIT_M
        }
        val km = x / 1000
        return (if (km < 10) "%.1f".format(java.util.Locale.US, km) else "${km.roundToInt()}") to UNIT_KM
    }

    private fun unitName(u: Byte): String = when (u) {
        UNIT_MI -> "mi"
        UNIT_FT -> "ft"
        UNIT_KM -> "km"
        else -> "m"
    }

    /**
     * A distance for the voice, in round words: "300 meters", "1 kilometer", "1.5 kilometers"; "500 feet",
     * "half a mile", "2 miles". Pure.
     */
    fun spokenDistance(m: Double, imperial: Boolean): String {
        val x = maxOf(0.0, m)
        if (imperial) {
            val mi = x / M_PER_MI
            if (mi < 0.2) return "${maxOf(100, ((x * FT_PER_M) / 100).roundToInt() * 100)} feet"
            if (mi < 0.375) return "a quarter mile"
            if (mi < 0.75) return "half a mile"
            return plural(mi, "mile")
        }
        if (x < 950) return "${maxOf(50, if (x < 200) (x / 50).roundToInt() * 50 else (x / 100).roundToInt() * 100)} meters"
        return plural(x / 1000, "kilometer")
    }

    /** "1 kilometer", "1.5 kilometers", "12 kilometers" (halves below 10). */
    private fun plural(v: Double, unit: String): String {
        val r = if (v < 10) (v * 2).roundToInt() / 2.0 else v.roundToInt().toDouble()
        val n = if (r % 1.0 == 0.0) r.toInt().toString() else r.toString()
        return if (r == 1.0) "1 $unit" else "$n ${unit}s"
    }

    /** "45 min", "1 h 05". */
    fun duration(seconds: Double): String {
        val min = maxOf(0, (seconds / 60).roundToInt())
        return if (min < 60) "$min min" else "${min / 60} h %02d".format(min % 60)
    }

    /** Arrival clock time "14:35" for [nowMs] plus [seconds] (local time zone). */
    fun arrival(nowMs: Long, seconds: Double, tz: java.util.TimeZone = java.util.TimeZone.getDefault()): String {
        val c = java.util.Calendar.getInstance(tz).apply { timeInMillis = nowMs + (seconds * 1000).toLong() }
        return "%02d:%02d".format(c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE))
    }

    /** The speed limit badge text in the car's units, or null when unknown; "—" for no limit. */
    fun speedLimit(kmh: Int?, imperial: Boolean): String? = when {
        kmh == null -> null
        kmh == 0 -> "—"
        imperial -> "${(kmh / 1.609344 / 5).roundToInt() * 5}"
        else -> "$kmh"
    }
}
