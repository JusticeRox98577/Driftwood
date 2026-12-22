package org.oceanlive.nova.route

import org.oceanlive.nova.car.ChargeSession
import kotlin.math.max
import kotlin.math.min

// How fast the Ocean charges at each battery %, for the stop planner: a default DC curve (from public 10-80 % tests of
// the Ocean One/Extreme: ~180 kW peak in the low 20s, ~33 min 10-80 % on a 350 kW charger) that is corrected, bin by
// bin, from the car's own DC sessions in TripLog. Pure Kotlin, so unit-tested.
//
// Power here is at the pack (what TripLog's curve records), so charger losses are not in it: the charger's rating is
// capped at [CHARGER_EFFECTIVE] of its nameplate, since stations rarely give their full rating to one car.

/** A charging curve: pack kW at each battery % (piecewise linear between [socPts]). */
class ChargeCurve(val socPts: DoubleArray, val kw: DoubleArray, val learnedSessions: Int = 0) {
    init {
        require(socPts.size == kw.size && socPts.size >= 2) { "socPts and kw must match" }
    }

    /** The car's own limit at [socPct], kW (no charger limit, no temperature). */
    fun kwAt(socPct: Double): Double {
        val s = socPct.coerceIn(socPts.first(), socPts.last())
        var i = 1
        while (i < socPts.size - 1 && socPts[i] < s) i++
        val f = (s - socPts[i - 1]) / (socPts[i] - socPts[i - 1])
        return kw[i - 1] + (kw[i] - kw[i - 1]) * f
    }

    val peakKw: Double get() = kw.max()

    /** Power at [socPct] on a [chargerKw] station with the pack at about [tempC] (null: warm), kW. */
    fun kwAt(socPct: Double, chargerKw: Double, tempC: Double? = null): Double {
        val car = min(kwAt(socPct), peakKw * tempFactor(tempC))
        val station = if (chargerKw <= AC_MAX_KW) min(chargerKw, ONBOARD_AC_KW) * AC_EFF else chargerKw * CHARGER_EFFECTIVE
        return max(0.5, min(car, station))
    }

    /** Minutes to go from [fromPct] to [toPct] on a [chargerKw] station; 0 when [toPct] <= [fromPct]. */
    fun minutesToCharge(fromPct: Double, toPct: Double, chargerKw: Double, tempC: Double? = null, usableKwh: Double = 106.5): Double {
        val a = fromPct.coerceIn(0.0, 100.0); val b = toPct.coerceIn(0.0, 100.0)
        if (b <= a) return 0.0
        var s = a; var hours = 0.0
        while (s < b - 1e-9) {
            val step = min(STEP_PCT, b - s)
            val k = kwAt(s + step / 2, chargerKw, tempC)
            hours += usableKwh * step / 100 / k
            s += step
        }
        return hours * 60
    }

    /** Battery % after [minutes] on a [chargerKw] station from [fromPct]. */
    fun socAfter(fromPct: Double, minutes: Double, chargerKw: Double, tempC: Double? = null, usableKwh: Double = 106.5): Double {
        var s = fromPct.coerceIn(0.0, 100.0); var left = minutes / 60
        while (left > 0 && s < 100) {
            val step = min(STEP_PCT, 100 - s)
            val h = usableKwh * step / 100 / kwAt(s + step / 2, chargerKw, tempC)
            if (h >= left) { s += step * left / h; break }
            left -= h; s += step
        }
        return min(100.0, s)
    }

    companion object {
        const val STEP_PCT = 0.5
        /** At or below this, a station is AC and the Ocean's 11 kW on-board charger is the limit. */
        const val AC_MAX_KW = 22.0
        const val ONBOARD_AC_KW = 11.0
        const val AC_EFF = 0.9
        const val CHARGER_EFFECTIVE = 0.92
        /** Learned bins blend with the default as n / (n + K). */
        const val BLEND_K = 2.0

        /** The default Ocean One/Extreme DC curve, pack kW by battery %. */
        val OCEAN_DEFAULT = ChargeCurve(
            doubleArrayOf(0.0, 5.0, 10.0, 20.0, 30.0, 40.0, 50.0, 60.0, 70.0, 80.0, 90.0, 95.0, 100.0),
            doubleArrayOf(120.0, 150.0, 175.0, 182.0, 175.0, 160.0, 145.0, 125.0, 105.0, 80.0, 45.0, 28.0, 8.0),
        )

        /**
         * A cold pack takes less power: full rate from 20 C, about half at -10 C (the Ocean has no manual battery
         * preconditioning, so the outside temperature stands in for the pack's). Caps the peak, not the taper.
         */
        fun tempFactor(tempC: Double?): Double = when {
            tempC == null || tempC >= 20 -> 1.0
            else -> (1.0 - (20 - tempC) * 0.016).coerceIn(0.35, 1.0)
        }

        /**
         * [base] corrected by the car's DC [sessions]. Each session's curve (evenly spaced in time) is mapped to battery %
         * by the energy put in so far; a point counts only where the car, not the station, was the limit (well below the
         * session's own peak and after it, i.e. the taper, not the ramp at the start), or above the default (the car did
         * better than assumed).
         */
        fun learn(sessions: List<ChargeSession>, base: ChargeCurve = OCEAN_DEFAULT): ChargeCurve {
            val sums = DoubleArray(base.socPts.size); val counts = DoubleArray(base.socPts.size)
            var used = 0
            for (s in sessions) {
                if (!s.dc || s.curveKw.size < 4) continue
                val a = s.socStart ?: continue; val b = s.socEnd ?: continue
                if (b - a < 10) continue
                val total = s.curveKw.sumOf { it.toDouble() }
                if (total <= 0) continue
                var cum = 0.0; var any = false
                // Best observation per bin in this session, so a long session does not outvote many short ones.
                val best = DoubleArray(base.socPts.size) { -1.0 }
                val peakAt = s.curveKw.indices.maxByOrNull { s.curveKw[it] } ?: 0
                for ((n, k) in s.curveKw.withIndex()) {
                    val kwv = k.toDouble()
                    cum += kwv / 2
                    val soc = a + (b - a) * cum / total
                    cum += kwv / 2
                    if (kwv <= ChargeCurve.AC_MAX_KW) continue
                    val i = nearestBin(base.socPts, soc) ?: continue
                    val carLimited = (n > peakAt && kwv < 0.9 * s.peakKw) || kwv > base.kw[i]
                    if (carLimited) best[i] = max(best[i], kwv)
                }
                for (i in best.indices) if (best[i] > 0) { sums[i] += best[i]; counts[i]++; any = true }
                if (any) used++
            }
            if (used == 0) return base
            val kw = DoubleArray(base.kw.size) { i ->
                if (counts[i] == 0.0) base.kw[i]
                else (sums[i] + BLEND_K * base.kw[i]) / (counts[i] + BLEND_K)
            }
            return ChargeCurve(base.socPts.copyOf(), kw, used)
        }

        /** The bin nearest [soc]. */
        private fun nearestBin(pts: DoubleArray, soc: Double): Int? {
            var bestI = -1; var bestD = Double.MAX_VALUE
            for (i in pts.indices) { val d = kotlin.math.abs(pts[i] - soc); if (d < bestD) { bestD = d; bestI = i } }
            return bestI.takeIf { it >= 0 }
        }
    }
}
