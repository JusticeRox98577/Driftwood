package org.oceanlive.nova.nav.energy

import org.oceanlive.nova.route.EnergyEstimate
import org.oceanlive.nova.route.EnergyFit
import org.oceanlive.nova.route.EnergyModel
import org.oceanlive.nova.route.EnergyParams
import org.oceanlive.nova.route.EnergySegment
import org.oceanlive.nova.route.RouteProfile
import org.oceanlive.nova.route.SegmentWeather
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Battery on the Navigate tab: arrival % for each route in the preview, Fastest vs Eco, the reserve warning, charging
// stops and the live arrival estimate while guiding. Pure Kotlin (no android.*), unit-tested on the JVM. All energy
// goes through the route planner's own model (route/EnergyModel.segmentWh, fitted to the owner's trips), so the
// Navigate tab and the Route tab never disagree about what a stretch of road costs. The server does the routing; this
// is only light arithmetic per route (a few multiplications per ~1 km segment).

/**
 * What a route is scored with: the fitted model, the usable pack, the outside temperature and the driver's speed.
 * [wx], when it was made for the same profile (same segment count), gives each segment its forecast temperature and
 * headwind; [tempC] / [headwindKmh] fill in where it has none.
 */
data class EnergyConditions(
    val params: EnergyParams = EnergyParams.PRIOR,
    val usableKwh: Double = 106.5,
    /** Outside temperature for every segment (the car's sensor, else a cautious seasonal value); null = neutral. */
    val tempC: Double? = null,
    val headwindKmh: Double = 0.0,
    /** Actual / planned speed while moving (the owner's driving), applied to each segment's speed. */
    val speedRatio: Double = 1.0,
    val wx: SegmentWeather? = null,
) {
    /** [wx] when it belongs to a profile of [n] segments. */
    fun wxFor(n: Int): SegmentWeather? = wx?.takeIf { it.tempC.size == n && it.headwindKmh.size == n }

    companion object {
        fun of(fit: EnergyFit, tempC: Double?) = EnergyConditions(fit.params, fit.usableKwh, tempC?.takeIf { it.isFinite() })
    }
}

object TripEnergy {
    /**
     * kWh at the pack to drive [p] from [fromKm] to [toKm] (the whole route by default) under [c]: the planner's model
     * per segment with its speed and elevation profile; a segment cut by either end counts its share.
     */
    fun energyKwh(p: RouteProfile, c: EnergyConditions, fromKm: Double = 0.0, toKm: Double = p.totalKm): Double {
        // an unknown km mark (a leg the gateway didn't return) must not read as "free": NaN, for the caller to handle
        if (!fromKm.isFinite() || !toKm.isFinite()) return Double.NaN
        if (p.size == 0 || toKm <= fromKm) return 0.0
        val ratio = c.speedRatio.coerceIn(0.7, 1.3)
        val wx = c.wxFor(p.size)
        val bounded = !EnergyModel.isPrior(c.params)
        val pp = if (bounded) EnergyModel.priorOf(c.params) else c.params
        var wh = 0.0; var priorWh = 0.0
        var i = p.indexAt(max(0.0, fromKm))
        while (i < p.size) {
            val a = p.startKm[i]; val len = p.lenKm[i].toDouble()
            if (a >= toKm) break
            val lo = max(a, fromKm); val hi = min(a + len, toKm)
            if (hi > lo && len > 0) {
                val f = (hi - lo) / len
                val dh = (p.elevEndM[i] - p.elevStartM[i]).toDouble() * f
                val t = wx?.temp(i) ?: c.tempC
                val head = wx?.headwindKmh?.get(i)?.toDouble() ?: c.headwindKmh
                // drag at the cruise speed, base load and climate over the router's time
                val vE = p.cruiseKmh[i] * ratio; val vT = p.speedKmh[i] * ratio
                wh += EnergyModel.segmentWh(hi - lo, vE, dh, t, head, c.params, vT)
                if (bounded) priorWh += EnergyModel.segmentWh(hi - lo, vE, dh, t, head, pp, vT)
            }
            i++
        }
        if (bounded) wh *= EnergyModel.boundFactor(wh, priorWh)
        return wh / 1000.0
    }

    /** The whole route as the model's segments under [c] (for [estimate]'s uncertainty). */
    fun segments(p: RouteProfile, c: EnergyConditions): List<EnergySegment> {
        val ratio = c.speedRatio.coerceIn(0.7, 1.3)
        val wx = c.wxFor(p.size)
        return List(p.size) { i ->
            EnergySegment(p.lenKm[i].toDouble(), p.cruiseKmh[i] * ratio, p.elevStartM[i].toDouble(), p.elevEndM[i].toDouble(),
                wx?.temp(i) ?: c.tempC, wx?.headwindKmh?.get(i)?.toDouble() ?: c.headwindKmh, p.speedKmh[i] * ratio)
        }
    }

    /** The model's mean and sd for the whole of [p] under [c] ([fit] gives the uncertainty; its params should be [c]'s). */
    fun estimate(p: RouteProfile, c: EnergyConditions, fit: EnergyFit): EnergyEstimate =
        EnergyModel.predict(segments(p, c), fit.copy(params = c.params))

    /** kWh as % of the usable pack. */
    fun pct(kwh: Double, usableKwh: Double): Double = if (usableKwh > 0) kwh / usableKwh * 100.0 else 0.0

    /** A battery % the car reported, or null when it can't be one (missing, NaN, 0 from a dead read, over 100). */
    fun validSoc(soc: Double?): Double? = soc?.takeIf { it.isFinite() && it > 0.5 && it <= 100.0 }

    const val SOC_HEAD = 1
    const val SOC_OBD = 2

    /**
     * The battery % from the head unit or the OBD adapter, with its source: the [prefer]red one while it gives a valid
     * reading (the two differ by a few %: displayed vs BMS), else the head unit, else the adapter; null when neither.
     */
    fun pickSoc(head: Double?, obd: Double?, prefer: Int): Pair<Double, Int>? {
        val h = validSoc(head); val o = validSoc(obd)
        return when {
            prefer == SOC_OBD && o != null -> o to SOC_OBD
            h != null -> h to SOC_HEAD
            o != null -> o to SOC_OBD
            else -> null
        }
    }

    /** Map metres along a Navigate route ([navTotalM] long) to km along its energy profile (lengths differ slightly). */
    fun kmOnProfile(alongM: Double, navTotalM: Double, p: RouteProfile): Double =
        if (navTotalM <= 0) 0.0 else (alongM / navTotalM).coerceIn(0.0, 1.0) * p.totalKm
}

/** One route the preview can offer, scored. [kwh] is the model's mean for the whole drive. */
data class ScoredRoute(val index: Int, val minutes: Double, val km: Double, val kwh: Double)

/** Which candidate is Fastest and which (if any) is labelled Eco, and what Eco saves. */
data class EcoDecision(val fastest: Int, val eco: Int?, val savedKwh: Double = 0.0, val savedPct: Double = 0.0, val extraMin: Double = 0.0)

object EcoRule {
    /** Eco is offered only when it saves at least this much battery... */
    const val MIN_SAVED_PCT = 3.0
    /** ...or this many kWh (whichever is reached first). */
    const val MIN_SAVED_KWH = 1.0

    /**
     * Eco may take at most this share of Fastest's time longer ([MIN_EXTRA_ALLOWANCE_MIN] on short trips). Valhalla's
     * alternates can be long detours: Pullman to Othello, WA, its second alternate is 192 km and 188 min against the
     * fastest 177 km and 144 min, and it uses less energy only because it is slower. Offered as Eco, it showed "3 h 08"
     * for a 2 h 24 drive.
     */
    const val MAX_EXTRA_FRACTION = 0.2
    const val MIN_EXTRA_ALLOWANCE_MIN = 10.0

    /** The most minutes Eco may add to a Fastest route of [fastestMin]. */
    fun extraAllowanceMin(fastestMin: Double): Double = maxOf(MIN_EXTRA_ALLOWANCE_MIN, fastestMin * MAX_EXTRA_FRACTION)

    /**
     * Fastest = the quickest candidate (the first on a tie: the gateway's "fastest" answer comes first). Eco = the
     * lowest-energy other candidate within [extraAllowanceMin] of Fastest's time, only if it saves at least
     * [MIN_SAVED_PCT] % of the pack or [MIN_SAVED_KWH]; otherwise just one route is shown.
     */
    fun decide(cands: List<ScoredRoute>, usableKwh: Double): EcoDecision? {
        val ok = cands.filter { it.kwh.isFinite() && it.minutes.isFinite() }
        if (ok.isEmpty()) return null
        val fastest = ok.minWith(compareBy<ScoredRoute> { it.minutes }.thenBy { cands.indexOf(it) })
        val allowed = extraAllowanceMin(fastest.minutes)
        val eco = ok.filter { it !== fastest && it.minutes - fastest.minutes <= allowed }.minByOrNull { it.kwh }
            ?: return EcoDecision(fastest.index, null)
        val saved = fastest.kwh - eco.kwh
        val savedPct = TripEnergy.pct(saved, usableKwh)
        if (saved < MIN_SAVED_KWH && savedPct < MIN_SAVED_PCT) return EcoDecision(fastest.index, null)
        return EcoDecision(fastest.index, eco.index, saved, savedPct, eco.minutes - fastest.minutes)
    }

    /** The Eco card's line against Fastest: "+6 min, +9% battery" (or kWh when the battery % is unknown). */
    fun deltaText(d: EcoDecision, socKnown: Boolean): String {
        val m = d.extraMin.roundToInt()
        val time = when { m > 0 -> "+$m min"; m < 0 -> "−${-m} min"; else -> "same time" }
        val gain = if (socKnown) "+${d.savedPct.roundToInt().coerceAtLeast(1)}% battery"
                   else "−${"%.1f".format(java.util.Locale.US, d.savedKwh)} kWh"
        return "$time, $gain"
    }
}

/** How the predicted arrival compares with the owner's reserve (route planner settings). */
enum class ReserveLevel { OK, BELOW_RESERVE, CANNOT_REACH }

object ReserveRule {
    /** Below this predicted arrival %, the car may not get there at all. */
    const val CANNOT_REACH_PCT = 3.0
    /** While guiding, a warning clears only once the estimate is this far back above its threshold (no flicker). */
    const val HYSTERESIS_PCT = 1.0

    fun level(arrivalPct: Double, reservePct: Double): ReserveLevel = when {
        arrivalPct < CANNOT_REACH_PCT -> ReserveLevel.CANNOT_REACH
        arrivalPct < reservePct -> ReserveLevel.BELOW_RESERVE
        else -> ReserveLevel.OK
    }

    /** [level] with hysteresis against the previous level, for the live estimate (updated every fix). */
    fun live(prev: ReserveLevel, arrivalPct: Double, reservePct: Double): ReserveLevel {
        val now = level(arrivalPct, reservePct)
        if (now.ordinal >= prev.ordinal) return now
        // getting better: step down only once clear of the threshold by the hysteresis
        val shifted = level(arrivalPct - HYSTERESIS_PCT, reservePct)
        return if (shifted.ordinal < prev.ordinal) shifted else prev
    }

    /** One short line for the screen, or null when all is well. */
    fun text(level: ReserveLevel, arrivalPct: Double, reservePct: Double, atStop: Boolean = false): String? {
        val where = if (atStop) "the charging stop" else "the destination"
        return when (level) {
            ReserveLevel.OK -> null
            ReserveLevel.BELOW_RESERVE -> "Arriving at $where with ${arrivalPct.roundToInt().coerceAtLeast(0)}%, below your ${reservePct.roundToInt()}% reserve"
            ReserveLevel.CANNOT_REACH -> if (arrivalPct < 0) "Not enough battery to reach $where" else "Battery may run out before $where"
        }
    }
}

/** A charging stop on a Navigate route: where, the battery % on arrival, what to charge to and for how long. */
data class ChargeStop(
    val name: String,
    val lat: Double,
    val lon: Double,
    /** Metres along the guided route where the stop's leg ends (NaN until the route through it is known). */
    val alongM: Double,
    val arrivePct: Double?,
    val chargeToPct: Double,
    val minutes: Double,
    val kw: Double? = null,
) {
    /** "Charge to 80% (~25 min)". */
    val cardText: String get() = "Charge to ${chargeToPct.roundToInt()}% (~${max(1, minutes.roundToInt())} min)"

    /** Who the stop is across reroutes ([alongM] changes with every new route; the charger's position doesn't). */
    val key: String get() = String.format(java.util.Locale.US, "%.5f,%.5f", lat, lon)
}

object ChargeStops {
    /** Within this many metres before the stop counts as arrived there. */
    const val ARRIVED_M = 80.0
    /** The card shows from this far before the stop... */
    const val SHOW_BEFORE_M = 1500.0
    /** ...and until the car is this far past it (back on the way), or charged to the target. */
    const val HIDE_AFTER_M = 400.0

    /** The stop the guidance screen shows a card for, and whether the car is there; null when none is near. */
    fun cardFor(stops: List<ChargeStop>, alongM: Double, socPct: Double?): Pair<ChargeStop, Boolean>? {
        for (s in stops) {
            if (s.alongM.isNaN()) continue
            val d = s.alongM - alongM
            if (d > SHOW_BEFORE_M) return null          // stops are in route order: the rest are further still
            if (d < -HIDE_AFTER_M) continue
            val arrived = d <= ARRIVED_M
            // charged to the target while there (also when parked just short of the stop point): on its way
            if (arrived && charged(s, socPct)) continue
            return s to arrived
        }
        return null
    }

    /** The car has charged to the stop's target (half a percent short counts). */
    fun charged(s: ChargeStop, socPct: Double?): Boolean = socPct != null && socPct >= s.chargeToPct - 0.5

    /**
     * The stops a reroute keeps as via points: not reached yet and not visited already ([visited]: [ChargeStop.key]s
     * of the stops the car arrived at), so a reroute leaving a charger never sends the driver back to it.
     */
    fun ahead(stops: List<ChargeStop>, alongM: Double, visited: Set<String>): List<ChargeStop> =
        stops.filter { it.key !in visited && (it.alongM.isNaN() || it.alongM - alongM > ARRIVED_M) }

    /**
     * Charging minutes still to come while guiding: each stop ahead in full (plus the planner's per-stop overhead), and
     * the stop the car is at ([atStop], with the battery % now) for the share of the charge still to go.
     */
    fun minutesLeft(ahead: List<ChargeStop>, atStop: ChargeStop?, socPct: Double?, overheadMin: Double): Double {
        var m = ahead.sumOf { it.minutes + overheadMin }
        if (atStop != null) {
            val from = atStop.arrivePct
            val share = if (socPct != null && from != null && atStop.chargeToPct > from)
                ((atStop.chargeToPct - socPct) / (atStop.chargeToPct - from)).coerceIn(0.0, 1.0) else 1.0
            m += atStop.minutes * share
        }
        return m
    }

    /** The next stop still ahead of [alongM] (not reached yet), if any. */
    fun next(stops: List<ChargeStop>, alongM: Double): ChargeStop? = stops.firstOrNull { !it.alongM.isNaN() && it.alongM - alongM > ARRIVED_M }

    /**
     * Battery % along a route with stops: arrival at each stop (from [startPct] or the previous stop's target) and at
     * the destination. [energyBetween] gives kWh between two km marks on the profile; [stopKm] the stops' km marks.
     */
    fun arrivals(startPct: Double, stops: List<ChargeStop>, stopKm: List<Double>, totalKm: Double, usableKwh: Double,
                 energyBetween: (Double, Double) -> Double): Pair<List<Double>, Double> {
        var soc = startPct; var prev = 0.0
        val at = ArrayList<Double>()
        for ((k, s) in stops.withIndex()) {
            val km = stopKm.getOrNull(k)?.takeIf { it.isFinite() } ?: continue
            val arrive = soc - TripEnergy.pct(energyBetween(prev, km), usableKwh)
            at.add(arrive)
            soc = max(s.chargeToPct, arrive); prev = km
        }
        return at to (soc - TripEnergy.pct(energyBetween(prev, totalKm), usableKwh))
    }
}

/** The live estimate shown while guiding. */
data class LiveEstimate(
    val socPct: Double,
    /** Battery % on arrival at [targetKm] (the next charging stop, or the destination). */
    val arrivalPct: Double,
    val remainingKwh: Double,
    /** Learned actual / model consumption so far (1 = as predicted). */
    val factor: Double,
    val drivenKm: Double,
)

/**
 * The arrival estimate during guidance: the model's energy for the rest of the route (at the car's current outside
 * temperature and the driver's actual speed so far), times a correction learnt from what the battery really gave
 * since the start. The correction trusts the measurement only as far as the energy behind it allows (the battery %
 * is coarse: 1 % is about 1 kWh), so a few km of driving barely moves it and 30 kWh of driving mostly decides it; it is
 * also smoothed over time. A charge (the battery % rising, however slowly) starts a new measurement from where it ends,
 * keeping what was learnt before it. Not thread-safe: the session calls it from its one guidance thread.
 */
class LiveArrival(
    val profile: RouteProfile,
    private val base: EnergyConditions,
    /** The correction to start from (carried over a reroute), 1 = trust the model. */
    prior: Double = 1.0,
) {
    var factor: Double = prior.coerceIn(MIN_FACTOR, MAX_FACTOR); private set
    /** What the measurement is weighed against: the prior, then (after a charge) what was learnt before it. */
    private var anchor = factor
    private var speedRatio = 1.0
    private var baseKm = Double.NaN
    private var baseSoc = Double.NaN
    /** The lowest battery % since the base, and [factor] while the battery was there (what was learnt before a charge). */
    private var minSoc = Double.NaN
    private var minFactor = factor
    /** Charged since the base: until the car has driven [MIN_KM] on, the base follows the battery up. */
    private var charging = false
    private var lastSoc = Double.NaN
    private var lastSocKm = Double.NaN
    private var lastKm = Double.NaN
    private var lastMs = Long.MIN_VALUE
    /** When the car last got further along the route (a tunnel: no fixes, or poor ones that don't move it). */
    private var movedMs = Long.MIN_VALUE
    private var movingS = 0.0
    private var plannedMovingS = 0.0

    /** Conditions now: the car's outside temperature when it has one, the driver's speed so far. */
    private fun cond(tempC: Double?) = base.copy(tempC = tempC?.takeIf { it.isFinite() } ?: base.tempC, speedRatio = speedRatio)

    /**
     * One step: [alongKm] on [profile], the car's battery % ([socPct], may be invalid), outside temperature, speed.
     * Returns the estimate to [targetKm], or null before the first valid battery %.
     */
    fun update(alongKm: Double, socPct: Double?, tempC: Double?, speedKmh: Double?, nowMs: Long, targetKm: Double = profile.totalKm): LiveEstimate? {
        val km = alongKm.coerceIn(0.0, profile.totalKm)
        val dtS = if (lastMs == Long.MIN_VALUE) 0.0 else ((nowMs - lastMs) / 1000.0).coerceIn(0.0, 10.0)
        // the driver's speed against the plan's, while moving (traffic lights and stops left out); a jump along the
        // route after a gap is left out too: how long it took isn't known from this one step
        val gap = movedMs != Long.MIN_VALUE && nowMs - movedMs > MAX_STEP_MS
        if (lastKm.isNaN() || km != lastKm) movedMs = nowMs
        if (dtS > 0 && !gap && !lastKm.isNaN() && speedKmh != null && speedKmh > 5 && km > lastKm) {
            movingS += dtS
            // against the cruise speeds the energy is planned at (the router's slower ETA would count the ratio twice)
            plannedMovingS += profile.cruiseEtaAt(km) - profile.cruiseEtaAt(lastKm)
        }
        var soc = TripEnergy.validSoc(socPct)
        if (soc == null && !lastSoc.isNaN()) {
            // no good reading now: carry the last one forward by the model (a glitch must not swing the estimate)
            soc = lastSoc - TripEnergy.pct(TripEnergy.energyKwh(profile, cond(tempC), lastSocKm, km) * factor, base.usableKwh)
        } else if (soc != null && !baseKm.isNaN()) {
            // charged: measure afresh from here, with what was learnt before the rise read as "used almost nothing". It
            // is measured from the lowest %, not the last: a charge comes in steps of about 1 %
            if (soc > minSoc + RISE_PCT) { factor = minFactor; charging = true; baseKm = Double.NaN }
            else if (charging && km - baseKm >= MIN_KM) charging = false
            else if (charging && soc > baseSoc) baseKm = Double.NaN      // still charging
        }
        lastMs = nowMs
        if (soc == null) { lastKm = km; return null }
        if (baseKm.isNaN() || km < baseKm - 0.5) {
            baseKm = km; baseSoc = soc; minSoc = soc; anchor = factor; movingS = 0.0; plannedMovingS = 0.0
        }
        lastKm = km
        if (TripEnergy.validSoc(socPct) != null) { lastSoc = soc; lastSocKm = km }

        val driven = km - baseKm
        if (movingS > 180 && plannedMovingS > 0) {
            val r = (plannedMovingS / movingS).coerceIn(0.8, 1.2)
            val w = min(1.0, movingS / 1200.0)
            speedRatio = 1.0 + w * (r - 1.0)
        }
        val predicted = TripEnergy.energyKwh(profile, cond(tempC), baseKm, km)
        val actual = (baseSoc - soc) / 100.0 * base.usableKwh
        if (predicted >= MIN_PREDICTED_KWH && driven >= MIN_KM) {
            val ratio = (actual / predicted).coerceIn(MIN_FACTOR, MAX_FACTOR)
            val w = predicted / (predicted + TRUST_KWH)
            val target = anchor + w * (ratio - anchor)
            val a = if (dtS <= 0) 1.0 else 1.0 - exp(-dtS / SMOOTH_S)
            factor = (factor + a * (target - factor)).coerceIn(MIN_FACTOR, MAX_FACTOR)
        }
        if (soc <= minSoc && lastSocKm == km) { minSoc = soc; minFactor = factor }      // (a real reading, not a carried one)
        val remaining = TripEnergy.energyKwh(profile, cond(tempC), km, max(km, targetKm)) * factor
        return LiveEstimate(soc, soc - TripEnergy.pct(remaining, base.usableKwh), remaining, factor, driven)
    }

    /**
     * The battery % now comes from another source (head unit vs OBD adapter: displayed vs BMS %, a few % apart):
     * measure afresh from the next reading, keeping what was learnt, so the switch reads as neither a charge nor a drain.
     */
    fun restartMeasurement() { baseKm = Double.NaN; lastSoc = Double.NaN; lastSocKm = Double.NaN }

    /** Battery % at [toKm] starting from [fromKm] with [socPct], at the learnt correction (after a charging stop). */
    fun project(fromKm: Double, socPct: Double, toKm: Double = profile.totalKm, tempC: Double? = null): Double =
        socPct - TripEnergy.pct(TripEnergy.energyKwh(profile, cond(tempC), fromKm, toKm) * factor, base.usableKwh)

    companion object {
        const val MIN_FACTOR = 0.6
        const val MAX_FACTOR = 1.8
        /** The correction starts learning after this much driving and predicted energy. */
        const val MIN_KM = 2.0
        const val MIN_PREDICTED_KWH = 0.8
        /** Predicted kWh at which the measurement and the model weigh the same. */
        const val TRUST_KWH = 4.0
        /** Time constant of the smoothing, s. */
        const val SMOOTH_S = 30.0
        /** A battery % this much above the lowest since the measurement started is a charge. */
        const val RISE_PCT = 2.0
        /** A step along the route after a longer standstill than this (a tunnel) says nothing about the speed. */
        const val MAX_STEP_MS = 10_000L
    }
}
