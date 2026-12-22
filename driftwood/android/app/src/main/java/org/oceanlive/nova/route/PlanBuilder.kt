package org.oceanlive.nova.route

import org.oceanlive.nova.charge.LatLon
import kotlin.math.max

/** The driver's planning choices. */
data class PlanOptions(
    val reservePct: Double = 15.0,
    val stopMinPct: Double = 10.0,
    val minChargerKw: Double = 50.0,
    /** Plan for mean consumption + z sd. */
    val cautiousZ: Double = 0.5,
    val metric: Boolean = false,
    /** The notes' temperatures: °F or °C (Units.fahrenheit; not simply the miles' countries: the UK reads °C). */
    val fahrenheit: Boolean = !metric,
)

/**
 * Puts a plan together from parts already fetched: the route profile, the weather on it, the energy fit, the charge
 * curve and the chargers near the route. Pure (no I/O), so the whole pipeline after the network is unit-tested.
 */
object PlanBuilder {
    /** Driving off the route to a charger and back: town speed and consumption. */
    const val DETOUR_KMH = 40.0
    const val DETOUR_WH_PER_KM = 190.0

    /**
     * Battery % the whole trip takes at cautious consumption (the fitted model with the weather, plus [cautiousZ] sd):
     * what decides whether a charger search is needed at all.
     */
    fun cautiousNeedPct(profile: RouteProfile, wx: SegmentWeather, fit: EnergyFit, cautiousZ: Double): Double {
        val segWh = RouteEnergy.segmentWh(profile, wx, fit.params)
        val est = EnergyModel.predict(RouteEnergy.energySegments(profile, wx), fit)
        val factor = if (est.kwh > 0) max(1.0, est.cautious(cautiousZ) / est.kwh) else 1.0
        return RouteEnergy.cumulativePct(segWh, fit.usableKwh, factor).lastOrNull() ?: 0.0
    }

    fun build(
        origin: LatLon,
        destination: Place,
        profile: RouteProfile,
        wx: SegmentWeather,
        fit: EnergyFit,
        curve: ChargeCurve,
        nearRoute: List<RouteCharger>,
        startSocPct: Double,
        opts: PlanOptions,
        extraNotes: List<String> = emptyList(),
        hasWeather: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
        search: ChargerSearch = ChargerSearch(),
        /** Without a forecast or the car's sensor: the seasonal temperature the plan assumed (EnergyModel.seasonalC). */
        seasonalTempC: Double? = null,
    ): PlanResult {
        val usable = fit.usableKwh
        val segWh = RouteEnergy.segmentWh(profile, wx, fit.params)
        val est = EnergyModel.predict(RouteEnergy.energySegments(profile, wx), fit)
        val meanKwh = segWh.sum() / 1000.0
        val factor = if (est.kwh > 0) max(1.0, est.cautious(opts.cautiousZ) / est.kwh) else 1.0
        val bound = RouteEnergy.boundariesKm(profile)
        val meanCum = RouteEnergy.cumulativePct(segWh, usable)
        val cautCum = RouteEnergy.cumulativePct(segWh, usable, factor)

        val cands = CorridorChargers.prune(nearRoute, opts.minChargerKw)
        val pctPerKm = DETOUR_WH_PER_KM / (usable * 10.0)
        val inputs = cands.map { rc ->
            val temp = wx.temp(profile.indexAt(rc.kmAlong))
            StopPlanner.Candidate(rc.kmAlong, rc.detourKm * pctPerKm * factor, rc.detourKm / DETOUR_KMH * 60.0,
                StopPlanner.minutesTable(curve, rc.kw, temp, usable))
        }
        val out = StopPlanner.plan(StopPlanner.Input(bound, cautCum, startSocPct, opts.reservePct, opts.stopMinPct, inputs))

        // What to expect (mean consumption) along the chosen plan: arrival % and minutes from there.
        val stops = ArrayList<PlanStop>()
        var soc = startSocPct; var prevKm = 0.0; var prevDetour = 0.0
        for (s in out.stops) {
            val rc = cands[s.candidate]
            val arrive = soc - (StopPlanner.pctAt(bound, meanCum, rc.kmAlong) - StopPlanner.pctAt(bound, meanCum, prevKm)) -
                prevDetour - rc.detourKm * pctPerKm
            val depart = max(s.departPct.toDouble(), arrive)
            val temp = wx.temp(profile.indexAt(rc.kmAlong))
            val minutes = curve.minutesToCharge(arrive, depart, rc.kw, temp, usable)
            stops.add(PlanStop(rc, arrive, depart, minutes, temp))
            soc = depart; prevKm = rc.kmAlong; prevDetour = rc.detourKm * pctPerKm
        }
        val arrival = soc - (meanCum.last() - StopPlanner.pctAt(bound, meanCum, prevKm)) - prevDetour
        val trace = socTrace(profile.totalKm, bound, meanCum, startSocPct, if (out.feasible) stops else emptyList(), pctPerKm)

        var conf = when (fit.level) { FitLevel.HIGH -> Confidence.HIGH; FitLevel.MEDIUM -> Confidence.MEDIUM; else -> Confidence.LOW }
        if ((!profile.hasElevation || !hasWeather) && conf != Confidence.LOW) conf = Confidence.entries[conf.ordinal - 1]

        val notes = ArrayList<String>()
        // the charger search's outcome first (Navigate shows the first notes only): a failed search is never "none found"
        notes.addAll(searchNotes(search, out.feasible, cands.isEmpty(), out.gapAtKm, opts))
        if (!out.feasible) {
            val left = Math.round(startSocPct - cautCum.last())
            notes.add(if (left > 0) "At cautious consumption the battery would reach $left % on arrival without charging."
                      else "At cautious consumption the battery would run out before arriving without charging.")
        }
        if (out.feasible) stops.filter { it.charger.powerUnknown }.forEach {
            notes.add("${it.charger.charger.name}: power not listed, planned at ${CorridorChargers.MAYBE_DC_KW.toInt()} kW.")
        }
        RouteEnergy.weatherNote(profile, wx, opts.metric, opts.fahrenheit)?.let { notes.add(it) }
        if (!profile.hasElevation) notes.add("No elevation data: hills are not counted.")
        if (!hasWeather) notes.add(seasonalTempC?.let { t ->
            "No weather forecast or outside temperature: planned for a typical " +
                RouteEnergy.degrees(t, opts.fahrenheit) + " for the season."
        } ?: "No weather forecast: planned at the car's outside temperature.")
        if (fit.level == FitLevel.PRIOR) notes.add("Using typical Ocean consumption until Driftwood has logged a few of your trips.")
        notes.addAll(extraNotes)

        return PlanResult(
            origin = origin, destination = destination, profile = profile, startSocPct = startSocPct,
            arrivalSocPct = if (out.feasible) arrival else startSocPct - meanCum.last(),
            cautiousArrivalPct = out.arrivalPct, stops = if (out.feasible) stops else emptyList(), feasible = out.feasible,
            energyKwh = meanKwh, energySdKwh = est.sdKwh, driveMinutes = profile.totalS / 60.0,
            chargeMinutes = if (out.feasible) stops.sumOf { it.chargeMinutes } else 0.0,
            detourMinutes = if (out.feasible) out.detourMinutes else 0.0,
            confidence = conf, notes = notes, gapAtKm = out.gapAtKm, chargersConsidered = cands.size,
            usableKwh = usable, plannedAtMs = nowMs, socTrace = trace, reservePct = opts.reservePct,
        )
    }

    /** The failed-search note, the first one a plan with no reachable charger shows. */
    const val SEARCH_FAILED_TEXT = "Couldn't look up chargers along the route (the charger services didn't answer). Try again shortly."
    const val NONE_FOUND_TEXT = "No usable fast charger was found along this route."

    /**
     * Pure: what the plan says about the charger search, most important first. "No usable fast charger" only when
     * every stretch of the route answered; a search that failed or covered only part of the route says so.
     */
    fun searchNotes(search: ChargerSearch, feasible: Boolean, noCandidates: Boolean, gapAtKm: Double?, opts: PlanOptions): List<String> {
        val out = ArrayList<String>()
        val missing = if (search.total > 1) " for ${search.missing} of ${search.total} stretches" else ""
        if (!feasible) {
            val at = gapAtKm?.let { " after about " + dist(it, opts.metric) } ?: ""
            when {
                noCandidates && search.status == ChargerSearch.Status.FAILED -> out.add(SEARCH_FAILED_TEXT)
                noCandidates && search.status == ChargerSearch.Status.PARTIAL ->
                    out.add("No fast charger found in the parts of the route Driftwood could check; charger data is missing$missing.")
                noCandidates -> out.add(NONE_FOUND_TEXT)
                else -> {
                    out.add("No fast charger within reach$at; the battery would drop below ${opts.reservePct.toInt()} %.")
                    if (search.status != ChargerSearch.Status.OK) out.add("Charger data is missing$missing (the charger service didn't answer).")
                }
            }
        } else if (search.outOfTime) {
            out.add("Planned quickly: charger data covers only part of the route. Plan again on the Route screen for the full picture.")
        } else if (search.status != ChargerSearch.Status.OK) {
            out.add("Charger data is missing$missing (the charger service didn't answer).")
        }
        if (search.truncated) out.add("Some stretches have more chargers than one search returns: only part of them were considered.")
        return out
    }

    /** Expected battery % at ~[points] places along the route, with each stop's arrival and departure. */
    internal fun socTrace(totalKm: Double, bound: DoubleArray, meanCum: DoubleArray, startSoc: Double, stops: List<PlanStop>,
                          pctPerKm: Double, points: Int = 200): List<Pair<Double, Double>> {
        val out = ArrayList<Pair<Double, Double>>()
        var soc = startSoc; var legKm = 0.0; var legDetour = 0.0
        val step = maxOf(0.5, totalKm / points)
        fun walk(toKm: Double) {
            var km = legKm
            while (km < toKm) {
                out.add(km to soc - legDetour - (StopPlanner.pctAt(bound, meanCum, km) - StopPlanner.pctAt(bound, meanCum, legKm)))
                km += step
            }
        }
        for (s in stops) {
            walk(s.charger.kmAlong)
            out.add(s.charger.kmAlong to s.arriveSocPct); out.add(s.charger.kmAlong to s.departSocPct)
            soc = s.departSocPct; legKm = s.charger.kmAlong; legDetour = s.charger.detourKm * pctPerKm
        }
        walk(totalKm)
        out.add(totalKm to soc - legDetour - (meanCum.last() - StopPlanner.pctAt(bound, meanCum, legKm)))
        return out
    }

    fun dist(km: Double, metric: Boolean): String =
        if (metric) "${Math.round(km)} km" else "${Math.round(km / 1.609344)} mi"

    /** The plan as the copilot's plan_route tool reads it. */
    fun toRoutePlan(r: PlanResult, destinationLabel: String): RoutePlan = RoutePlan(
        destination = destinationLabel,
        distanceKm = r.profile.totalKm,
        driveMinutes = Math.round(r.driveMinutes + r.detourMinutes).toInt(),
        arrivalSocPct = r.arrivalSocPct,
        feasible = r.feasible,
        stops = r.stops.map { s ->
            RoutePlanStop(s.charger.charger.name, s.charger.charger.lat, s.charger.charger.lon, s.charger.kmAlong,
                s.arriveSocPct, s.departSocPct, Math.round(s.chargeMinutes).toInt(), s.charger.charger.maxKw)
        },
        confidence = r.confidence.name.lowercase(),
        note = r.notes.joinToString(" ").take(400).ifBlank { null },
    )
}
