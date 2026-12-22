package org.oceanlive.nova.cluster

import kotlin.math.roundToInt

/** Distance units for the driver display (Settings, Driver display). */
enum class Units(val id: String, val distance: String, val speed: String) {
    MI("mi", "mi", "mph"), KM("km", "km", "km/h");

    fun speed(kmh: Double): Double = if (this == MI) kmh / KM_PER_MI else kmh
    fun distance(km: Double): Double = if (this == MI) km / KM_PER_MI else km
    /** Wh per km to Wh per this unit's distance. */
    fun whPer(whPerKm: Double): Double = if (this == MI) whPerKm * KM_PER_MI else whPerKm
    val efficiency: String get() = "Wh/$distance"

    companion object {
        const val KM_PER_MI = 1.609344
        fun of(id: String?): Units = entries.firstOrNull { it.id == id } ?: MI
        /** Countries whose road signs are in miles (the US with its territories, the UK, Liberia, Myanmar). */
        private val MILE_COUNTRIES = setOf("US", "PR", "GU", "VI", "AS", "MP", "UM", "GB", "IM", "JE", "GG", "LR", "MM")
        /**
         * Pure: the units before the owner picks any, from the device's country (Locale country code): miles where
         * road signs are in miles, else kilometres. Unknown country: miles (the first cars were American).
         */
        fun defaultFor(country: String?): Units {
            val c = country?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
            return if (c.isEmpty() || c in MILE_COUNTRIES) MI else KM
        }

        /** Countries that read temperatures in °F. Not all of the miles countries: the UK reads °C. */
        private val FAHRENHEIT_COUNTRIES = setOf("US", "PR", "GU", "VI", "AS", "MP", "UM", "LR", "MM", "BS", "BZ", "KY", "PW")
        /**
         * Pure: whether temperatures show in °F, one rule for every screen: by the device's country, except that an
         * owner there who changed distances to kilometres reads °C. Unknown country: °F with miles, °C with kilometres.
         */
        fun fahrenheit(units: Units, country: String? = java.util.Locale.getDefault().country): Boolean {
            val c = country?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
            return (c.isEmpty() || c in FAHRENHEIT_COUNTRIES) && (units == MI || defaultFor(c) == KM)
        }
    }
}

/**
 * Power and efficiency, worked out from the battery power and the speed.
 *
 * Sign: [org.oceanlive.nova.car.CarKeys.POWER_KW] is positive INTO the pack (as the OBD path reports it).
 * The driver display shows drive power as positive and regen as negative, so it flips the sign.
 */
object Efficiency {
    /** Below this the instant figure is meaningless (Wh per almost no distance), so it is not shown. */
    const val MIN_SPEED_KMH = 5.0

    /** kW the driver sees: positive driving, negative regenerating. Null if not known. */
    fun driveKw(packPowerKw: Double?): Double? = packPowerKw?.let { -it }

    /** Whether the motors are putting energy back (regen). */
    fun regen(driveKw: Double?): Boolean = driveKw != null && driveKw < -0.5

    /** Wh per km right now; negative while regenerating. Null when stopped or power unknown. */
    fun instantWhPerKm(driveKw: Double?, speedKmh: Double?): Double? {
        if (driveKw == null || speedKmh == null || speedKmh < MIN_SPEED_KMH) return null
        return driveKw * 1000.0 / speedKmh
    }

    /** "312", "−140" (regen, with a real minus sign) or "–". Efficiency is shown as whole Wh. */
    fun format(whPerKm: Double?, units: Units): String = whPerKm?.let {
        val n = units.whPer(it).roundToInt()
        if (n < 0) "−${-n}" else "$n"
    } ?: "–"
}

/**
 * Energy and distance over the current drive (since Ready) and over a short recent window, from samples of
 * drive power and speed. Pure: feed it [add] with a clock in milliseconds.
 */
class TripMeter(private val windowMs: Long = WINDOW_MS) {
    private class Sample(val at: Long, val wh: Double, val km: Double)

    private val recent = ArrayDeque<Sample>()
    private var lastAt: Long? = null
    var tripWh = 0.0
        private set
    var tripKm = 0.0
        private set

    /** One reading. Gaps longer than [MAX_GAP_MS] (link down, app paused) are skipped, not guessed across. */
    fun add(nowMs: Long, driveKw: Double?, speedKmh: Double?) {
        val prev = lastAt
        lastAt = nowMs
        if (prev == null || driveKw == null || speedKmh == null) return
        val dt = nowMs - prev
        if (dt <= 0 || dt > MAX_GAP_MS) return
        val h = dt / 3_600_000.0
        val wh = driveKw * 1000.0 * h
        val km = speedKmh.coerceAtLeast(0.0) * h
        tripWh += wh
        tripKm += km
        recent.addLast(Sample(nowMs, wh, km))
        // a sample covers the time up to its stamp, so one stamped exactly windowMs ago is already outside
        while (recent.isNotEmpty() && nowMs - recent.first().at >= windowMs) recent.removeFirst()
    }

    /** Wh/km since the trip started; null until there's enough distance to mean something. */
    val tripWhPerKm: Double? get() = if (tripKm >= MIN_KM) tripWh / tripKm else null

    /** Wh/km over the last [windowMs] (5 minutes). */
    val recentWhPerKm: Double?
        get() {
            val km = recent.sumOf { it.km }
            return if (km >= MIN_KM) recent.sumOf { it.wh } / km else null
        }

    fun reset() {
        recent.clear(); lastAt = null; tripWh = 0.0; tripKm = 0.0
    }

    companion object {
        const val WINDOW_MS = 5 * 60_000L
        const val MAX_GAP_MS = 5_000L
        const val MIN_KM = 0.2
    }
}

/** What the efficiency meter shows. */
data class TripStats(val recentWhPerKm: Double? = null, val tripWhPerKm: Double? = null, val tripKm: Double = 0.0)
