package org.oceanlive.nova.route

import org.oceanlive.nova.car.ChargeSession
import org.oceanlive.nova.car.Trip
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// The energy model for the route planner: how many Wh the pack gives up on a stretch of road, by speed, outside
// temperature, climb and wind, learnt from the owner's own trips (car/TripLog). Pure Kotlin (no android.*), so it is
// unit-tested on the JVM, and cheap: a fit is a 5x5 solve over at most a few hundred trips, a segment is a few
// multiplications, so a 1000 km route costs well under a millisecond on the ICC's Atom.
//
// The model, per segment, at the pack (all energies in Wh):
//   wheel = (roll + aero x airDensity x wind) x eta x km + m g dh / 3600
//   pack  = wheel / eta            when wheel >= 0   (motoring)
//         = wheel x etaRegen       when wheel <  0   (a long descent: regen gives some back)
//   pack += (aux + heat x max(0, HEAT_BASE - T) + cool x max(0, T - COOL_BASE)) kW x hours
// roll grows a little in the cold (x (1 + 0.004 x max(0, 15 - T)): stiffer tyres, thicker grease). The drag speed of a
// segment (what the car really cruises at) is kept apart from the speed its time comes from (the router's ETA, which
// counts junctions and traffic): drag scales with v^2, the base load and climate with time. Whatever a fit says, the
// flat-road losses of a segment stay within [MIN_PRIOR_FRACTION] of the Ocean's physics and [MAX_WH_KM] (a learnt
// model can't promise a highway trip on half the energy), and a route's total within 0.85..1.40 of the prior's.
// roll (Wh/km), aero (Wh/km at 100 km/h and 15 C, scales with v^2), aux, heat, cool (kW, kW per C) are the five
// parameters fitted from trips; mass and the two efficiencies are fixed (they cannot be told apart from roll with the
// data the car logs). Fitting is Bayesian ridge regression: weighted least squares pulled toward physical priors for
// the Ocean, so a car with three trips gets sensible numbers and a car with three hundred gets its own.

/** The five fitted numbers, plus the fixed physical ones. */
data class EnergyParams(
    /** Speed-independent losses (tyres, drivetrain, stop-start), Wh/km at the pack. */
    val rollWhKm: Double = 80.0,
    /** Air drag at 100 km/h in still air at 15 C, Wh/km at the pack; scales with speed squared. */
    val aeroWhKm100: Double = 127.0,
    /** Always-on load (computers, pumps, fans, lights), kW. */
    val auxKw: Double = 0.35,
    /** Heating (cabin and battery) per degree below [EnergyModel.HEAT_BASE_C], kW/C. */
    val heatKwPerC: Double = 0.15,
    /** Air conditioning per degree above [EnergyModel.COOL_BASE_C], kW/C. */
    val coolKwPerC: Double = 0.08,
    /** Car plus people, kg (Ocean One/Extreme kerb weight is about 2434 kg). */
    val massKg: Double = 2434.0 + 90.0,
    /** Pack to wheels when driving. */
    val etaDrive: Double = 0.88,
    /** Wheels back to the pack when regenerating (motor, inverter and battery both ways). */
    val etaRegen: Double = 0.65,
) {
    fun vector(): DoubleArray = doubleArrayOf(rollWhKm, aeroWhKm100, auxKw, heatKwPerC, coolKwPerC)

    fun withVector(v: DoubleArray) = copy(rollWhKm = v[0], aeroWhKm100 = v[1], auxKw = v[2], heatKwPerC = v[3], coolKwPerC = v[4])

    companion object {
        /** Priors for the Ocean: Crr ~0.009 plus stop-start, CdA ~0.85 m2, ~0.35 kW base load, 0.15 kW/C heating. */
        val PRIOR = EnergyParams()
        /** How far each prior may plausibly be off (1 sd), in the same units as [vector]. */
        val PRIOR_SD = doubleArrayOf(12.0, 12.0, 0.25, 0.08, 0.06)
    }
}

/**
 * One stretch of road for the model. [speedKmh] is the speed the car cruises at (drag); [timeKmh], when given, the
 * speed its time comes from (the router's ETA: base load and climate), else [speedKmh]. [headwindKmh] is the wind
 * component against the direction of travel (negative = tailwind).
 */
data class EnergySegment(
    val lenKm: Double,
    val speedKmh: Double,
    val elevStartM: Double = 0.0,
    val elevEndM: Double = 0.0,
    val tempC: Double? = null,
    val headwindKmh: Double = 0.0,
    val timeKmh: Double? = null,
)

/** Where the energy of a stretch (or a whole route) goes, Wh at the pack. [regenWh] is negative (given back). */
data class EnergyBreakdown(
    val rollWh: Double = 0.0,
    val aeroWh: Double = 0.0,
    val climbWh: Double = 0.0,
    val regenWh: Double = 0.0,
    val auxWh: Double = 0.0,
    val climateWh: Double = 0.0,
    val km: Double = 0.0,
    val hours: Double = 0.0,
) {
    val totalWh: Double get() = rollWh + aeroWh + climbWh + regenWh + auxWh + climateWh
    val whPerKm: Double? get() = if (km > 0) totalWh / km else null

    operator fun plus(o: EnergyBreakdown) = EnergyBreakdown(rollWh + o.rollWh, aeroWh + o.aeroWh, climbWh + o.climbWh,
        regenWh + o.regenWh, auxWh + o.auxWh, climateWh + o.climateWh, km + o.km, hours + o.hours)

    /** Every energy times [f] (km and hours stay). */
    fun scaled(f: Double) = if (f == 1.0) this else
        EnergyBreakdown(rollWh * f, aeroWh * f, climbWh * f, regenWh * f, auxWh * f, climateWh * f, km, hours)
}

/** A finished trip as the fitter sees it; [from] builds one from a TripLog [Trip]. */
data class TripObservation(
    val distanceKm: Double,
    /** Out of the pack minus regen back in, kWh. */
    val netKwh: Double,
    /** Wall time of the trip, s (the base load and climate run while stopped too). */
    val durationS: Double,
    /** Time actually moving, s, when known. */
    val movingS: Double? = null,
    /** Distance-weighted mean of v^2, (km/h)^2, when known (else estimated from the average speed). */
    val v2Mean: Double? = null,
    val outsideC: Double? = null,
    /** End elevation minus start elevation, m, when known. */
    val netElevM: Double? = null,
    val socStart: Double? = null,
    val socEnd: Double? = null,
    /** Wall clock of the end, ms, for down-weighting old trips. */
    val endMs: Long = 0,
) {
    val whPerKm: Double get() = netKwh * 1000 / distanceKm

    companion object {
        fun from(t: Trip, netElevM: Double? = null, v2Mean: Double? = null, movingS: Double? = null) = TripObservation(
            distanceKm = t.distanceKm, netKwh = t.netKwh, durationS = t.durationMs / 1000.0, movingS = movingS,
            v2Mean = v2Mean, outsideC = t.outsideC, netElevM = netElevM, socStart = t.socStart, socEnd = t.socEnd,
            endMs = t.end,
        )
    }
}

/** How much to trust a prediction. */
enum class FitLevel { PRIOR, LOW, MEDIUM, HIGH }

/** An energy prediction: the expected kWh and its standard deviation. */
data class EnergyEstimate(val kwh: Double, val sdKwh: Double, val breakdown: EnergyBreakdown) {
    /** The cautious figure the planner should plan with: mean plus [z] sd. */
    fun cautious(z: Double) = kwh + z * sdKwh
}

/** The result of fitting the model to a car's trips. */
data class EnergyFit(
    val params: EnergyParams,
    /** Posterior covariance of [EnergyParams.vector] (5x5, row-major). */
    val cov: DoubleArray,
    /** Residual sd of a typical ([EnergyModel.REF_KM] km) trip's Wh/km around the model. */
    val sigmaWhKm: Double,
    /** Trips used and their kilometres. */
    val trips: Int,
    val km: Double,
    /** Learned usable capacity of the pack in kWh (as the car's battery % sees it). */
    val usableKwh: Double,
    val level: FitLevel,
) {
    /** Parameter sd, in [EnergyParams.vector] order. */
    fun paramSd(): DoubleArray = DoubleArray(EnergyModel.P) { sqrt(max(0.0, cov[it * EnergyModel.P + it])) }

    override fun equals(other: Any?) = other is EnergyFit && params == other.params && cov.contentEquals(other.cov) &&
        sigmaWhKm == other.sigmaWhKm && trips == other.trips && km == other.km && usableKwh == other.usableKwh && level == other.level

    override fun hashCode() = params.hashCode() * 31 + trips
}

object EnergyModel {
    const val P = 5
    const val HEAT_BASE_C = 16.0
    const val COOL_BASE_C = 24.0
    /** Used when the outside temperature is unknown: between the two, so no climate load. */
    const val NEUTRAL_C = 18.0
    /** Trip length the residual sd refers to, km. */
    const val REF_KM = 30.0
    const val G = 9.81
    /** Trips shorter than this say more about the heater warming up than about the car. */
    const val MIN_TRIP_KM = 3.0
    const val MAX_TRIPS = 400
    /** Old trips count half after this long (tyres, software, seasons change). */
    const val HALF_LIFE_DAYS = 365.0
    /** Prior trip-level sd, Wh/km, and how many trips it is worth. */
    const val SIGMA0 = 25.0
    const val SIGMA0_WEIGHT = 3.0
    /** Route-level error the model cannot see (wind forecast, traffic, the driver's mood), as a fraction. */
    const val FLOOR_FRACTION = 0.04
    /** Without v2Mean, mean(v^2) ~ 1.12 x mean(v)^2 for ordinary driving. */
    const val V2_FACTOR = 1.12
    /** Rolling resistance grows this much per degree below [COLD_ROLL_BASE_C]. */
    const val COLD_ROLL_PER_C = 0.004
    const val COLD_ROLL_BASE_C = 15.0
    /** A segment's flat-road losses (roll + still-air drag, Wh/km at the pack) never go below this share of the prior's... */
    const val MIN_PRIOR_FRACTION = 0.85
    /** ...nor above this. */
    const val MAX_WH_KM = 450.0
    /** A route's total with a fitted model stays within these shares of the prior's at the same speeds and weather. */
    const val ROUTE_MIN_FRACTION = 0.85
    const val ROUTE_MAX_FRACTION = 1.40
    /** A trip slower than this on average (moving) says little about drag: it doesn't inform the aero term. */
    const val AERO_MIN_KMH = 60.0

    /** Rolling resistance in the cold, relative to 15 C and above. Unknown temperature: [NEUTRAL_C]. */
    fun coldRollFactor(tempC: Double?) = 1.0 + COLD_ROLL_PER_C * max(0.0, COLD_ROLL_BASE_C - (tempC ?: NEUTRAL_C))

    /** The prior's flat-road losses at [v] km/h in still air at 15 C, Wh/km at the pack. */
    fun priorFlatWhKm(v: Double) = EnergyParams.PRIOR.rollWhKm + EnergyParams.PRIOR.aeroWhKm100 * v * v / 10_000.0

    /**
     * The factor a segment's roll and drag are scaled by so its still-air flat losses [stillWhKm] at [v] km/h stay
     * within [MIN_PRIOR_FRACTION] x the prior and [MAX_WH_KM]. 1 for any sane model.
     */
    fun saneFactor(stillWhKm: Double, v: Double): Double {
        if (!(stillWhKm > 0)) return 1.0
        val lo = MIN_PRIOR_FRACTION * priorFlatWhKm(v)
        return stillWhKm.coerceIn(min(lo, MAX_WH_KM), MAX_WH_KM) / stillWhKm
    }

    /** [p] with the prior's five fitted numbers (mass and efficiencies kept): what a route is bounded against. */
    fun priorOf(p: EnergyParams): EnergyParams = p.withVector(EnergyParams.PRIOR.vector())

    /** Whether [p]'s fitted numbers are the prior's (no route-level bound needed). */
    fun isPrior(p: EnergyParams) = p.vector().contentEquals(EnergyParams.PRIOR.vector())

    /** The factor a fitted route total [fitWh] is scaled by to stay within 0.85..1.40 of the prior's [priorWh]. */
    fun boundFactor(fitWh: Double, priorWh: Double): Double {
        if (!(fitWh > 0) || !(priorWh > 0)) return 1.0
        return fitWh.coerceIn(ROUTE_MIN_FRACTION * priorWh, ROUTE_MAX_FRACTION * priorWh) / fitWh
    }

    /**
     * A cautious outside temperature when there is neither a forecast nor a car sensor (instead of the neutral 18 C,
     * which would plan a winter trip with no heating): Dec-Feb 0 C, Mar/Nov 5, Apr/Oct 10, May/Sep 15, Jun-Aug 20, with
     * the seasons swapped south of the equator. [month] is 1..12.
     */
    fun seasonalC(month: Int, lat: Double?): Double {
        val m = if ((lat ?: 45.0) < 0) ((month - 1 + 6) % 12) + 1 else month
        return when (m) {
            12, 1, 2 -> 0.0
            3, 11 -> 5.0
            4, 10 -> 10.0
            5, 9 -> 15.0
            else -> 20.0
        }
    }

    /** Air density relative to 15 C at the same pressure. */
    fun airDensityRatio(tempC: Double?) = 288.15 / (273.15 + (tempC ?: 15.0)).coerceIn(223.15, 333.15)

    /** Wind component along the road against travel, km/h. [windFromDeg] is where the wind blows FROM (meteorological). */
    fun headwindKmh(bearingDeg: Double, windKmh: Double, windFromDeg: Double): Double =
        windKmh * cos(Math.toRadians(windFromDeg - bearingDeg))

    private fun climateKw(p: EnergyParams, tempC: Double?): Double {
        val t = tempC ?: NEUTRAL_C
        return p.heatKwPerC * max(0.0, HEAT_BASE_C - t) + p.coolKwPerC * max(0.0, t - COOL_BASE_C)
    }

    /** Where the energy of one segment goes. */
    fun breakdown(s: EnergySegment, p: EnergyParams = EnergyParams.PRIOR): EnergyBreakdown {
        val km = max(0.0, s.lenKm)
        val v = s.speedKmh.coerceIn(5.0, 200.0)
        val hours = km / (s.timeKmh ?: v).coerceIn(3.0, 200.0)
        val vAir = v + s.headwindKmh
        val windFactor = vAir * abs(vAir) / (v * v)
        val roll = p.rollWhKm * coldRollFactor(s.tempC)
        val aero100 = p.aeroWhKm100 * airDensityRatio(s.tempC)
        val k = saneFactor(roll + aero100 * v * v / 10_000.0, v)
        val rollPack = roll * k * km
        val aeroPack = aero100 * k * (v * v / 10_000.0) * windFactor * km
        val climbWheel = p.massKg * G * (s.elevEndM - s.elevStartM) / 3600.0
        val resistWheel = (rollPack + aeroPack) * p.etaDrive
        val wheel = resistWheel + climbWheel
        val auxWh = p.auxKw * hours * 1000
        val climateWh = climateKw(p, s.tempC) * hours * 1000
        return if (wheel >= 0) {
            // Motoring: roll and aero at their pack cost, the climb (or the part of a descent the resistance ate) on top.
            EnergyBreakdown(rollPack, aeroPack, climbWheel / p.etaDrive, 0.0, auxWh, climateWh, km, hours)
        } else {
            // Steep enough descent that the car regenerates: resistance is paid by gravity, the rest comes back.
            EnergyBreakdown(rollPack, aeroPack, -(rollPack + aeroPack), wheel * p.etaRegen, auxWh, climateWh, km, hours)
        }
    }

    /** Wh at the pack for one segment. */
    fun segmentWh(s: EnergySegment, p: EnergyParams = EnergyParams.PRIOR): Double = breakdown(s, p).totalWh

    /**
     * The same, from primitives (no allocation), for the planner's inner loops over FloatArrays. [speedKmh] is the
     * drag speed, [timeKmh] the speed the segment's time (base load, climate) comes from.
     */
    fun segmentWh(lenKm: Double, speedKmh: Double, dElevM: Double, tempC: Double?, headwindKmh: Double, p: EnergyParams,
                  timeKmh: Double = speedKmh): Double {
        val v = speedKmh.coerceIn(5.0, 200.0)
        val hours = lenKm / timeKmh.coerceIn(3.0, 200.0)
        val vAir = v + headwindKmh
        val roll = p.rollWhKm * coldRollFactor(tempC)
        val aero100 = p.aeroWhKm100 * airDensityRatio(tempC)
        val k = saneFactor(roll + aero100 * v * v / 10_000.0, v)
        val resistPack = (roll + aero100 * vAir * abs(vAir) / 10_000.0) * k * lenKm
        val wheel = resistPack * p.etaDrive + p.massKg * G * dElevM / 3600.0
        val drive = if (wheel >= 0) wheel / p.etaDrive else wheel * p.etaRegen
        return drive + (p.auxKw + climateKw(p, tempC)) * hours * 1000
    }

    /** The features of a route (sum over segments of d totalWh / d param), for its uncertainty. Ignores the regen branch. */
    private fun routeGradient(segs: List<EnergySegment>, p: EnergyParams): DoubleArray {
        val g = DoubleArray(P)
        for (s in segs) {
            val v = s.speedKmh.coerceIn(5.0, 200.0)
            val h = s.lenKm / (s.timeKmh ?: v).coerceIn(3.0, 200.0)
            val vAir = v + s.headwindKmh
            val t = s.tempC ?: NEUTRAL_C
            g[0] += s.lenKm * coldRollFactor(s.tempC)
            g[1] += vAir * abs(vAir) / 10_000.0 * airDensityRatio(s.tempC) * s.lenKm
            g[2] += h * 1000
            g[3] += max(0.0, HEAT_BASE_C - t) * h * 1000
            g[4] += max(0.0, t - COOL_BASE_C) * h * 1000
        }
        return g
    }

    /** Expected energy for a route and how sure the model is. */
    fun predict(segs: List<EnergySegment>, fit: EnergyFit): EnergyEstimate {
        var b = EnergyBreakdown()
        for (s in segs) b += breakdown(s, fit.params)
        if (!isPrior(fit.params)) {
            // a fitted model stays within 0.85..1.40 of the Ocean's physics at the same speeds and weather
            val pp = priorOf(fit.params)
            var prior = 0.0
            for (s in segs) prior += breakdown(s, pp).totalWh
            b = b.scaled(boundFactor(b.totalWh, prior))
        }
        val km = b.km
        if (km <= 0) return EnergyEstimate(0.0, 0.0, b)
        val g = routeGradient(segs, fit.params)
        var paramVar = 0.0
        for (i in 0 until P) for (j in 0 until P) paramVar += g[i] * fit.cov[i * P + j] * g[j]
        // Trip-to-trip noise averages down over a long drive; part of it (wind, the driver) does not.
        val noiseWhKm = fit.sigmaWhKm * sqrt(REF_KM / (REF_KM + km))
        val noiseVar = (noiseWhKm * km).let { it * it }
        val floorVar = (FLOOR_FRACTION * b.totalWh).let { it * it }
        val sdWh = sqrt(max(0.0, paramVar) + noiseVar + floorVar)
        return EnergyEstimate(b.totalWh / 1000, sdWh / 1000, b)
    }

    /** The model before any trips: priors, wide uncertainty. */
    fun priorFit(usableKwh: Double = 106.5): EnergyFit {
        val sd = EnergyParams.PRIOR_SD
        val cov = DoubleArray(P * P).also { for (i in 0 until P) it[i * P + i] = sd[i] * sd[i] }
        return EnergyFit(EnergyParams.PRIOR, cov, SIGMA0, 0, 0.0, usableKwh, FitLevel.PRIOR)
    }

    /** The regression row and target for one trip, or null when the trip is not usable. Target has the climb removed. */
    internal fun features(t: TripObservation, p: EnergyParams = EnergyParams.PRIOR): Pair<DoubleArray, Double>? {
        if (!(t.distanceKm >= MIN_TRIP_KM) || !(t.durationS > 60) || !t.netKwh.isFinite()) return null
        val wh = t.whPerKm
        if (wh < 40 || wh > 700) return null                         // a glitch (lost power readings, a ferry...)
        val avgKmh = t.distanceKm / (t.durationS / 3600)
        if (avgKmh !in 3.0..200.0) return null
        val movingKmh = t.movingS?.takeIf { it > 30 }?.let { t.distanceKm / (it / 3600) }?.coerceIn(avgKmh, 200.0) ?: avgKmh
        val v2 = t.v2Mean?.takeIf { it > 0 } ?: (movingKmh * movingKmh * V2_FACTOR)
        val temp = t.outsideC ?: NEUTRAL_C
        val hPerKm1000 = t.durationS / 3600 / t.distanceKm * 1000
        val x = doubleArrayOf(
            coldRollFactor(t.outsideC),
            v2 / 10_000.0 * airDensityRatio(t.outsideC),
            hPerKm1000,
            max(0.0, HEAT_BASE_C - temp) * hPerKm1000,
            max(0.0, temp - COOL_BASE_C) * hPerKm1000,
        )
        // Remove the known climb (net elevation only: a hilly loop's ups and downs stay in the noise).
        val climbWh = t.netElevM?.let { dh ->
            val e = p.massKg * G * dh / 3600.0
            if (e >= 0) e / p.etaDrive else e * p.etaRegen
        } ?: 0.0
        var y = wh - climbWh / t.distanceKm
        // town driving can't tell drag from rolling losses: a slow trip's drag is taken as the prior's and it informs
        // the other terms only (otherwise a car with only short trips would plan the highway on half the energy)
        if (movingKmh < AERO_MIN_KMH) { y -= p.aeroWhKm100 * x[1]; x[1] = 0.0 }
        return x to y
    }

    /**
     * Fits the model to [trips] (newest last or any order). [sessions] and [nominalKwh] feed the usable-capacity
     * estimate. [nowMs] ages old trips. Robust: two Huber reweighting passes so a glitchy trip does not drag the fit.
     */
    fun fit(
        trips: List<TripObservation>,
        sessions: List<ChargeSession> = emptyList(),
        nominalKwh: Double = 106.5,
        nowMs: Long = System.currentTimeMillis(),
        prior: EnergyParams = EnergyParams.PRIOR,
        priorSd: DoubleArray = EnergyParams.PRIOR_SD,
    ): EnergyFit {
        val usable = estimateUsableKwh(trips, sessions, nominalKwh)
        val rows = ArrayList<DoubleArray>(); val ys = ArrayList<Double>(); val base = ArrayList<Double>(); var km = 0.0
        for (t in trips.sortedBy { it.endMs }.takeLast(MAX_TRIPS)) {
            val (x, y) = features(t, prior) ?: continue
            val ageDays = if (t.endMs > 0) max(0.0, (nowMs - t.endMs) / 86_400_000.0) else 0.0
            val w = min(t.distanceKm, 150.0) / REF_KM * exp(-ln(2.0) * ageDays / HALF_LIFE_DAYS)
            rows.add(x); ys.add(y); base.add(w); km += t.distanceKm
        }
        if (rows.isEmpty()) return priorFit(usable)
        val mu = prior.vector()
        val prec = DoubleArray(P) { 1.0 / (priorSd[it] * priorSd[it]) }
        var sigma = SIGMA0
        var theta = mu.copyOf()
        var cov = DoubleArray(P * P)
        val robust = DoubleArray(rows.size) { 1.0 }
        repeat(3) { pass ->
            val s2 = sigma * sigma
            val a = DoubleArray(P * P); val b = DoubleArray(P)
            for (i in 0 until P) { a[i * P + i] = prec[i]; b[i] = prec[i] * mu[i] }
            for (k in rows.indices) {
                val x = rows[k]; val w = base[k] * robust[k] / s2
                for (i in 0 until P) {
                    b[i] += w * x[i] * ys[k]
                    for (j in 0 until P) a[i * P + j] += w * x[i] * x[j]
                }
            }
            cov = invertSpd(a) ?: return priorFit(usable)
            theta = DoubleArray(P) { i -> (0 until P).sumOf { j -> cov[i * P + j] * b[j] } }
            // Residual sd, shrunk toward the prior sd; then Huber weights for the next pass.
            var ss = 0.0; var ws = 0.0
            for (k in rows.indices) {
                val r = ys[k] - dot(rows[k], theta)
                ss += base[k] * robust[k] * r * r; ws += base[k] * robust[k]
            }
            sigma = sqrt((SIGMA0_WEIGHT * SIGMA0 * SIGMA0 + ss) / (SIGMA0_WEIGHT + ws)).coerceIn(5.0, 80.0)
            if (pass < 2) for (k in rows.indices) {
                val r = abs(ys[k] - dot(rows[k], theta)) / (sigma * sqrt(1.0 / max(base[k], 0.05)))
                robust[k] = if (r <= HUBER_K) 1.0 else HUBER_K / r
            }
        }
        // Keep the parameters physical (a negative heater would plan nonsense in a forecast colder than any trip).
        val clamped = theta.copyOf().also {
            it[0] = it[0].coerceIn(ROLL_RANGE.start, ROLL_RANGE.endInclusive)
            it[1] = it[1].coerceIn(AERO_RANGE.start, AERO_RANGE.endInclusive)
            it[2] = it[2].coerceIn(0.2, 1.5); it[3] = it[3].coerceIn(0.06, 0.35); it[4] = it[4].coerceIn(0.0, 0.3)
        }
        val level = when {
            rows.size >= 30 && km >= 1500 && sigma <= 30 -> FitLevel.HIGH
            rows.size >= 10 && km >= 300 -> FitLevel.MEDIUM
            else -> FitLevel.LOW
        }
        return EnergyFit(prior.withVector(clamped), cov, sigma, rows.size, km, usable, level)
    }

    private const val HUBER_K = 2.0
    /** Where a fit's rolling (Wh/km) and drag (Wh/km at 100 km/h) may land: an Ocean is never far from its physics. */
    val ROLL_RANGE = 60.0..120.0
    val AERO_RANGE = 100.0..170.0

    /**
     * Usable capacity as the battery % sees it: kWh per 100 % from trips and charging sessions that moved the battery
     * by at least 15 %; weighted median, pulled toward [nominalKwh] when there are few, kept within 75..105 % of it.
     */
    fun estimateUsableKwh(trips: List<TripObservation>, sessions: List<ChargeSession>, nominalKwh: Double): Double {
        val samples = ArrayList<Pair<Double, Double>>()                 // kWh per 100 %, weight
        for (t in trips) {
            val a = t.socStart ?: continue; val b = t.socEnd ?: continue
            val d = a - b
            if (d >= 15 && t.netKwh > 0) samples.add(t.netKwh / d * 100 to d)
        }
        for (s in sessions) {
            if (s.estimated) continue
            val a = s.socStart ?: continue; val b = s.socEnd ?: continue
            val d = b - a
            if (d >= 15 && s.addedKwh > 0) samples.add(s.addedKwh / d * 100 to d)
        }
        val lo = nominalKwh * 0.75; val hi = nominalKwh * 1.05
        val ok = samples.filter { it.first in lo * 0.8..hi * 1.2 }
        if (ok.isEmpty()) return nominalKwh
        val med = weightedMedian(ok).coerceIn(lo, hi)
        val n = ok.size.toDouble()
        return (med * n + nominalKwh * 3) / (n + 3)
    }

    internal fun weightedMedian(xs: List<Pair<Double, Double>>): Double {
        val s = xs.sortedBy { it.first }
        val half = s.sumOf { it.second } / 2
        var acc = 0.0
        for ((v, w) in s) { acc += w; if (acc >= half) return v }
        return s.last().first
    }

    private fun dot(a: DoubleArray, b: DoubleArray): Double { var s = 0.0; for (i in a.indices) s += a[i] * b[i]; return s }

    /** Inverse of a symmetric positive-definite n x n matrix (row-major) by Cholesky; null if not positive definite. */
    internal fun invertSpd(m: DoubleArray): DoubleArray? {
        val n = sqrt(m.size.toDouble()).toInt()
        val l = DoubleArray(n * n)
        for (i in 0 until n) for (j in 0..i) {
            var s = m[i * n + j]
            for (k in 0 until j) s -= l[i * n + k] * l[j * n + k]
            if (i == j) { if (s <= 0) return null; l[i * n + i] = sqrt(s) } else l[i * n + j] = s / l[j * n + j]
        }
        // Invert L, then inv = L^-T L^-1.
        val li = DoubleArray(n * n)
        for (i in 0 until n) {
            li[i * n + i] = 1 / l[i * n + i]
            for (j in 0 until i) {
                var s = 0.0
                for (k in j until i) s -= l[i * n + k] * li[k * n + j]
                li[i * n + j] = s / l[i * n + i]
            }
        }
        val inv = DoubleArray(n * n)
        for (i in 0 until n) for (j in 0 until n) {
            var s = 0.0
            for (k in max(i, j) until n) s += li[k * n + i] * li[k * n + j]
            inv[i * n + j] = s
        }
        return inv
    }
}
