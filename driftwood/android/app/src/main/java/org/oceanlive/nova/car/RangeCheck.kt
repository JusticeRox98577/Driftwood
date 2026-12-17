package org.oceanlive.nova.car

import kotlin.math.abs

/** The car's own range reading: [km], when it was read ([atMs], wall clock) and the battery % at that moment. */
data class CarRange(val km: Double, val atMs: Long, val soc: Double?)

/**
 * Plausibility rules for the range shown everywhere (Home, cluster, dashboard, voice, copilot, ABRP, CoastPlay).
 * A range that breaks them is dropped rather than shown: an absurd number is worse than "≈" or "--". Pure, so tested.
 *
 * - [validKm]: finite, above 0 (0 only at 1 % or less), at most [MAX_KM] (a full pack), and at most what the energy
 *   left could give at a very good [MAX_KM_PER_KWH] plus [SLACK].
 * - [validRaw]: the same, after rejecting "no value" codes a data source sends in place of a number. Only for raw
 *   CAN / OBD field values: an already scaled number (metres in a log line) can really be 65535.
 * - [fresh]: the car's reading is trusted for [STALE_MS], or until the battery % moves [STALE_SOC] points.
 * - [learn] / [estimateKm]: between readings, energy x km per kWh learned from the car's own range (smoothed, bounded).
 */
object RangeCheck {
    /** The Ocean's usable pack, kWh. */
    const val USABLE_KWH = 106.3
    /** A full pack's best case, km (about 380 mi): nothing above this is a real range. */
    const val MAX_KM = 610.0
    /** Learned km per kWh outside these is not believed (7 km/kWh is a slow summer drive). */
    const val MIN_KM_PER_KWH = 1.5
    const val MAX_KM_PER_KWH = 7.0
    /** Room above energy x [MAX_KM_PER_KWH] before a range is called impossible. */
    const val SLACK = 1.15
    /** The car's reading is stale after this long, or once the battery % moved this much. */
    const val STALE_MS = 15 * 60_000L
    const val STALE_SOC = 3.0
    /** A range and an energy reading pair up for learning only when this close in time. */
    const val PAIR_MS = 60_000L
    /** How much one new reading moves the learned km per kWh. */
    const val ALPHA = 0.2

    /** Raw values sources use for "no reading" (all bits set, or the top of a 10-12 bit field). */
    private val SENTINELS = setOf(0xFFFFL, 0x7FFFL, 1022L, 1023L, 2046L, 2047L, 4095L, 0xFFFFFFFFL, Int.MAX_VALUE.toLong())

    /** [raw] is one of the "no reading" codes (only whole numbers count). */
    fun isSentinel(raw: Double): Boolean =
        raw.isFinite() && raw == Math.floor(raw) && (raw.toLong() in SENTINELS || raw >= 0xFFFFFFFFL.toDouble())

    /** The energy left, kWh: the measured value, else from the battery %. */
    fun energyKwh(soc: Double?, kwh: Double?, usableKwh: Double = USABLE_KWH): Double? =
        kwh?.takeIf { it.isFinite() && it >= 0 } ?: soc?.takeIf { it.isFinite() && it in 0.0..100.0 }?.let { it / 100 * usableKwh }

    /** [km] if it is a believable range with this battery % / energy left, else null. */
    fun validKm(km: Double?, soc: Double? = null, kwh: Double? = null, usableKwh: Double = USABLE_KWH): Double? {
        if (km == null || !km.isFinite() || km < 0 || km > MAX_KM) return null
        if (km == 0.0 && (soc == null || soc > 1.0)) return null
        val energy = energyKwh(soc, kwh, usableKwh)
        if (energy != null && km > energy * MAX_KM_PER_KWH * SLACK) return null
        return km
    }

    /** A raw reading times [kmPerUnit] (0.001 for metres), checked: no sentinel, then [validKm]. */
    fun validRaw(raw: Double?, kmPerUnit: Double, soc: Double? = null, kwh: Double? = null): Double? {
        if (raw == null || isSentinel(raw)) return null
        return validKm(raw * kmPerUnit, soc, kwh)
    }

    /** The car's range if it is still current at [nowMs] with battery % [socNow], and still believable. */
    fun fresh(r: CarRange?, socNow: Double?, nowMs: Long, kwhNow: Double? = null): Double? {
        if (r == null) return null
        val age = nowMs - r.atMs
        if (age < -60_000L || age > STALE_MS) return null          // a clock step back of up to a minute is fine
        if (socNow != null && r.soc != null && abs(socNow - r.soc) >= STALE_SOC) return null
        return validKm(r.km, socNow ?: r.soc, kwhNow)
    }

    /**
     * The learned km per kWh after one more pairing of the car's range ([km] at [kmAtMs]) with the energy left
     * ([kwh] at [kwhAtMs]); [old] unchanged when the pair can't be used (too far apart in time, too little energy,
     * or a ratio outside [MIN_KM_PER_KWH]..[MAX_KM_PER_KWH]).
     */
    fun learn(old: Double?, km: Double, kmAtMs: Long, kwh: Double, kwhAtMs: Long): Double? {
        val prev = old?.takeIf { it in MIN_KM_PER_KWH..MAX_KM_PER_KWH }
        if (abs(kmAtMs - kwhAtMs) > PAIR_MS || kwh < 3 || km <= 0 || validKm(km, kwh = kwh) == null) return prev
        val k = km / kwh
        if (k !in MIN_KM_PER_KWH..MAX_KM_PER_KWH) return prev
        return if (prev == null) k else (prev + ALPHA * (k - prev)).coerceIn(MIN_KM_PER_KWH, MAX_KM_PER_KWH)
    }

    /** The estimate from the energy left and [kmPerKwh] (bounded; Ocean Live's 210 Wh/km when nothing is learned). */
    fun estimateKm(soc: Double?, kwh: Double?, kmPerKwh: Double?, usableKwh: Double = USABLE_KWH): Double? {
        val energy = energyKwh(soc, kwh, usableKwh) ?: return null
        val k = (kmPerKwh?.takeIf { it.isFinite() } ?: DEFAULT_KM_PER_KWH).coerceIn(MIN_KM_PER_KWH, MAX_KM_PER_KWH)
        val km = minOf(energy * k, MAX_KM)
        // At (near) zero energy validKm wants SOC <= 1: an estimate of 0 km is still an honest answer there.
        return if (km < 0.5) 0.0.takeIf { energy < 1.5 } else validKm(km, soc, kwh, usableKwh)
    }

    const val DEFAULT_KM_PER_KWH = 1000.0 / 210.0
}
