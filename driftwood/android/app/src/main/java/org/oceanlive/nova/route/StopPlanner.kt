package org.oceanlive.nova.route

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Picks charging stops and how far to charge at each, so the car reaches every stop with at least [Input.stopMinPct]
 * and the destination with at least [Input.reservePct], in the least time (charging + detours + a fixed overhead
 * per stop). Pure, so unit-tested.
 *
 * Dynamic programme over (candidate, battery % in whole percent). Charging time from a to s at charger i is
 * M_i[s] - M_i[a], with M_i the cumulative minutes from 0 % (one table per charger from the charge curve), so the best
 * departure for each s is a prefix minimum over arrivals: O(C^2 x 101) for C candidates, a few hundred thousand
 * steps for a long trip. Battery % is rounded down on arrival, so the plan errs on the safe side.
 */
object StopPlanner {
    const val STOP_OVERHEAD_MIN = 4.0
    private const val LEVELS = 101
    private const val INF = Double.MAX_VALUE / 4

    /** A charger the route can stop at. [detourPct]/[detourMin] are one way (route to charger), [minutesFrom0] has 101 entries. */
    class Candidate(val kmAlong: Double, val detourPct: Double, val detourMin: Double, val minutesFrom0: DoubleArray) {
        init { require(minutesFrom0.size == LEVELS) }
        fun minutes(from: Int, to: Int): Double = if (to <= from) 0.0 else minutesFrom0[to] - minutesFrom0[from]
    }

    class Input(
        /** Segment boundaries, km (n + 1), and battery % used from the start to each (n + 1), as planned for (cautious). */
        val boundKm: DoubleArray,
        val cumPct: DoubleArray,
        val startSoc: Double,
        val reservePct: Double,
        val stopMinPct: Double,
        val candidates: List<Candidate>,
        /** Don't plan to charge above this (the taper above 90 % is slow and rarely worth it; the DP decides below it). */
        val maxChargePct: Int = 100,
    )

    data class Stop(val candidate: Int, val arrivePct: Int, val departPct: Int, val minutes: Double)

    data class Output(
        val feasible: Boolean,
        val stops: List<Stop>,
        /** Planned (cautious) battery % at the destination. */
        val arrivalPct: Double,
        val chargeMinutes: Double,
        val detourMinutes: Double,
        /** When not feasible: the km where the battery would reach the reserve on the furthest-reaching plan. */
        val gapAtKm: Double? = null,
    )

    /** Battery % used from the start to [km] (linear inside a segment). */
    fun pctAt(boundKm: DoubleArray, cumPct: DoubleArray, km: Double): Double {
        if (km <= boundKm[0]) return cumPct[0]
        if (km >= boundKm.last()) return cumPct.last()
        var lo = 0; var hi = boundKm.size - 1
        while (hi - lo > 1) { val mid = (lo + hi) ushr 1; if (boundKm[mid] <= km) lo = mid else hi = mid }
        val f = (km - boundKm[lo]) / max(1e-9, boundKm[hi] - boundKm[lo])
        return cumPct[lo] + (cumPct[hi] - cumPct[lo]) * f
    }

    /** The km where the used % reaches [pct] (the end when it never does). */
    fun kmAtPct(boundKm: DoubleArray, cumPct: DoubleArray, pct: Double): Double {
        if (pct <= cumPct[0]) return boundKm[0]
        for (k in 1 until cumPct.size) if (cumPct[k] >= pct) {
            val f = (pct - cumPct[k - 1]) / max(1e-9, cumPct[k] - cumPct[k - 1])
            return boundKm[k - 1] + (boundKm[k] - boundKm[k - 1]) * f
        }
        return boundKm.last()
    }

    fun plan(input: Input): Output {
        val b = input.boundKm; val u = input.cumPct
        val total = u.last()
        val direct = input.startSoc - total
        if (direct >= input.reservePct) return Output(true, emptyList(), direct, 0.0, 0.0)

        val cs = input.candidates
        val c = cs.size
        val at = DoubleArray(c) { pctAt(b, u, cs[it].kmAlong) }
        val maxS = input.maxChargePct.coerceIn(1, 100)
        // arr[i][a]: least time to arrive at i with a %; dep[i][s]: least time to leave i with s %.
        val arr = Array(c) { DoubleArray(LEVELS) { INF } }
        val arrFrom = Array(c) { IntArray(LEVELS) { -2 } }        // -1 origin, else j * LEVELS + s'
        val dep = Array(c) { DoubleArray(LEVELS) { INF } }
        val depFrom = Array(c) { IntArray(LEVELS) { -1 } }        // the arrival % it charged from
        val minArrive = input.stopMinPct

        for (i in 0 until c) {
            val a = floor(input.startSoc - at[i] - cs[i].detourPct).toInt()
            if (a >= minArrive && a >= 0) { val ai = min(a, 100); arr[i][ai] = cs[i].detourMin; arrFrom[i][ai] = -1 }
        }
        for (i in 0 until c) {
            // Arrivals at i from earlier candidates (their departures are final: they come before i on the route).
            for (j in 0 until i) {
                if (cs[j].kmAlong > cs[i].kmAlong) continue
                val used = at[i] - at[j] + cs[j].detourPct + cs[i].detourPct
                if (used > 100) continue
                val dj = dep[j]
                for (s in 0..100) {
                    val t = dj[s]; if (t >= INF) continue
                    val a = min(100, floor(s - used).toInt())        // a long descent can charge: never over 100
                    if (a < minArrive || a < 0) continue
                    val tt = t + cs[j].detourMin + cs[i].detourMin
                    if (tt < arr[i][a]) { arr[i][a] = tt; arrFrom[i][a] = j * LEVELS + s }
                }
            }
            // Departures: dep[i][s] = min over a <= s of arr[i][a] - M[a], plus M[s] and the stop's overhead.
            val m = cs[i].minutesFrom0
            var best = INF; var bestA = -1
            for (s in 0..maxS) {
                if (arr[i][s] < INF && arr[i][s] - m[s] < best) { best = arr[i][s] - m[s]; bestA = s }
                if (bestA >= 0) { dep[i][s] = best + m[s] + STOP_OVERHEAD_MIN; depFrom[i][s] = bestA }
            }
        }
        // Finish: the cheapest departure that reaches the destination with the reserve.
        var bestT = INF; var bestI = -1; var bestS = -1; var bestArr = 0.0
        for (i in 0 until c) {
            val rest = total - at[i] + cs[i].detourPct
            for (s in 0..maxS) {
                val t = dep[i][s]; if (t >= INF) continue
                val fin = s - rest
                if (fin < input.reservePct) continue
                val tt = t + cs[i].detourMin
                if (tt < bestT - 1e-9) { bestT = tt; bestI = i; bestS = s; bestArr = fin }
            }
        }
        if (bestI < 0) {
            // Not feasible: how far the best-reaching plan gets before the reserve.
            var reachKm = kmAtPct(b, u, input.startSoc - input.reservePct)
            for (i in 0 until c) {
                val s = (maxS downTo 0).firstOrNull { dep[i][it] < INF } ?: continue
                val km = kmAtPct(b, u, at[i] + s - cs[i].detourPct - input.reservePct)
                reachKm = max(reachKm, km)
            }
            return Output(false, emptyList(), direct, 0.0, 0.0, reachKm)
        }
        // Walk back.
        val stops = ArrayList<Stop>()
        var i = bestI; var s = bestS
        while (true) {
            val a = depFrom[i][s]
            stops.add(Stop(i, a, s, cs[i].minutes(a, s)))
            val from = arrFrom[i][a]
            if (from < 0) break
            i = from / LEVELS; s = from % LEVELS
        }
        stops.reverse()
        // Each stop costs its detour twice: off the route to the charger and back.
        val detourMin = stops.sumOf { 2 * cs[it.candidate].detourMin }
        return Output(true, stops, bestArr, stops.sumOf { it.minutes }, detourMin)
    }

    /** The cumulative-minutes table of a charger for [ChargeCurve.minutesToCharge]: 101 entries from 0 %. */
    fun minutesTable(curve: ChargeCurve, chargerKw: Double, tempC: Double?, usableKwh: Double): DoubleArray {
        val m = DoubleArray(LEVELS)
        for (x in 1 until LEVELS) m[x] = m[x - 1] + curve.minutesToCharge((x - 1).toDouble(), x.toDouble(), chargerKw, tempC, usableKwh)
        return m
    }
}
