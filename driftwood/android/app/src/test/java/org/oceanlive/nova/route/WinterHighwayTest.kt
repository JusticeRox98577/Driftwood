package org.oceanlive.nova.route

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.nav.energy.EnergyConditions
import org.oceanlive.nova.nav.energy.TripEnergy

/**
 * The owner's report: "says I can make it to Seattle with 22 %". A 462 km trip to Seattle (: US-195, SR-26 timed by
 * Valhalla at 74 km/h on a 65 mph road, I-90 over Snoqualmie Pass) in December must need about the whole pack, not
 * 75 % of it. The route below is the real one's speeds, limits and elevations from Valhalla's route and
 * trace_attributes replies (per stretch, 1 km points).
 */
class WinterHighwayTest {
    /** One stretch: km, Valhalla's speed (km/h), posted limit (km/h, null unknown), elevation at its end (m). */
    private data class Stretch(val km: Int, val vT: Float, val limit: Float?, val elevEnd: Float)

    private val winterTrip = listOf(
        Stretch(25, 89f, 105f, 700f),          // US-195
        Stretch(128, 74f, 105f, 400f),         // SR-26, 65 mph
        Stretch(67, 74f, 97f, 250f),           // SR-26, 60 mph
        Stretch(20, 74f, 89f, 180f),           // SR-26, 55 mph, down to the Columbia
        Stretch(155, 103f, 113f, 921f),        // I-90 70 mph, up to Snoqualmie Pass
        Stretch(37, 103f, 105f, 200f),         // I-90 65 mph, down
        Stretch(30, 90f, 97f, 50f),            // into Seattle
    )

    private fun raw(stretches: List<Stretch>, withLimits: Boolean = true): RawRoute {
        val total = stretches.sumOf { it.km }
        val dLon = 1.0 / (111.195 * Math.cos(Math.toRadians(47.0)))
        val pts = List(total + 1) { LatLon(47.0, -117.18 - it * dLon) }
        val speeds = FloatArray(total); val limits = FloatArray(total); val elev = FloatArray(total + 1)
        var k = 0; var e0 = 770f
        elev[0] = e0
        for (s in stretches) {
            for (j in 0 until s.km) {
                speeds[k] = s.vT; limits[k] = s.limit ?: Float.NaN
                elev[k + 1] = e0 + (s.elevEnd - e0) * (j + 1) / s.km
                k++
            }
            e0 = s.elevEnd
        }
        val timeS = stretches.sumOf { it.km / it.vT.toDouble() * 3600 }
        return RawRoute(pts, speeds, elev, 1.0, total.toDouble(), timeS, "test", if (withLimits) limits else null)
    }

    private val usable = 106.5

    private fun pct(kwh: Double) = kwh / usable * 100

    @Test fun pullmanToSeattleInDecemberNeedsAboutTheWholePack() {
        val p = ProfileBuilder.build(raw(winterTrip))
        assertEquals(462.0, p.totalKm, 1.0)
        // the drag is timed at what traffic really drives: 65 mph SR-26 at ~110 km/h, not Valhalla's 74
        val sr26 = p.cruiseKmh[60]
        assertTrue("SR-26 cruise $sr26", sr26 in 105f..115f)
        assertEquals(74f, p.speedKmh[60], 1f)                                    // the ETA keeps the router's speed
        assertEquals(5.42, p.totalS / 3600, 0.05)
        val fit = EnergyModel.priorFit(usable)
        val at6 = TripEnergy.estimate(p, EnergyConditions.of(fit, 6.0), fit)
        // ~104-112 % of the pack at the 6 °C forecast: at least one stop, never "arrive with 22 %"
        assertTrue("6 °C: ${pct(at6.kwh)} %", pct(at6.kwh) in 98.0..118.0)
        val wh = at6.kwh * 1000 / p.totalKm
        assertTrue("Wh/km $wh", wh in 200.0..270.0)
        // the seasonal fallback (no forecast, no car sensor: December 0 °C) is more cautious still
        val at0 = TripEnergy.estimate(p, EnergyConditions.of(fit, EnergyModel.seasonalC(12, 47.0)), fit)
        assertTrue(at0.kwh > at6.kwh)
        assertTrue("0 °C: ${pct(at0.kwh)} %", pct(at0.kwh) in 102.0..125.0)
        // starting at 97 %, the cautious arrival is far below any reserve
        assertTrue(97 - pct(at6.cautious(0.5)) < 0)
    }

    @Test fun theOldTimingWasTheBug() {
        // drag at Valhalla's ETA speeds and no temperature: what Navigate computed (~75 % of the pack, "22 %" from 97 %)
        val p = ProfileBuilder.build(raw(winterTrip))
        val old = RouteProfile(p.lat, p.lon, p.lenKm, p.bearingDeg, p.speedKmh, p.elevStartM, p.elevEndM, p.startKm, p.etaS,
            p.end, p.hasElevation, p.source, p.shape)                            // cruise = router speed
        val fit = EnergyModel.priorFit(usable)
        val then = pct(TripEnergy.energyKwh(old, EnergyConditions(EnergyParams(heatKwPerC = 0.12), usable, null)))
        assertTrue("old $then", then in 70.0..80.0)
        val now = pct(TripEnergy.energyKwh(p, EnergyConditions.of(fit, 6.0)))
        assertTrue("now $now vs old $then", now - then > 20)
    }

    @Test fun withoutSpeedLimitsTheCruiseSpeedIsStillRealistic() {
        // the public routers give no limits: a rural road timed at the router's default gets 97 km/h, a motorway +8
        val p = ProfileBuilder.build(raw(winterTrip, withLimits = false))
        assertEquals(97f, p.cruiseKmh[60], 0.5f)
        assertEquals(111f, p.cruiseKmh[300], 0.5f)
        val fit = EnergyModel.priorFit(usable)
        val e = pct(TripEnergy.energyKwh(p, EnergyConditions.of(fit, 6.0)))
        assertTrue("no limits: $e", e in 90.0..112.0)
    }

    @Test fun ecoTopSpeedAndCruiseCapLimitTheDragSpeed() {
        val eco = ProfileBuilder.build(raw(winterTrip), topSpeedKmh = 105.0)
        assertTrue((0 until eco.size).all { eco.cruiseKmh[it] <= 105.01f })
        val capped = ProfileBuilder.build(raw(winterTrip), cruiseCapKmh = 100.0)
        assertTrue((0 until capped.size).all { capped.cruiseKmh[it] <= 100.01f })
    }

    @Test fun cruiseSpeedRules() {
        assertEquals(110.0, ProfileBuilder.cruiseKmh(74.0, 105.0), 1e-9)       // 55 mph and up: 5 over the limit
        assertEquals(118.0, ProfileBuilder.cruiseKmh(103.0, 113.0), 1e-9)
        assertEquals(80.0, ProfileBuilder.cruiseKmh(70.0, 80.0), 1e-9)         // 60+ km/h roads: the limit
        assertEquals(30.0, ProfileBuilder.cruiseKmh(30.0, 50.0), 1e-9)         // town: the router's speed
        assertEquals(108.0, ProfileBuilder.cruiseKmh(100.0, null), 1e-9)       // motorway, no limit known
        assertEquals(97.0, ProfileBuilder.cruiseKmh(74.0, null), 1e-9)         // rural road at the router's default
        assertEquals(40.0, ProfileBuilder.cruiseKmh(40.0, null), 1e-9)
    }

    @Test fun aLearntModelCantPromiseTheHighwayOnHalfTheEnergy() {
        val p = ProfileBuilder.build(raw(winterTrip))
        // the old clamps allowed roll 30 and aero 60: ~107 Wh/km at 113 km/h
        val optimistic = EnergyModel.priorFit(usable).let { it.copy(params = it.params.copy(rollWhKm = 30.0, aeroWhKm100 = 60.0), level = FitLevel.HIGH) }
        val prior = EnergyModel.priorFit(usable)
        val eOpt = TripEnergy.estimate(p, EnergyConditions.of(optimistic, 6.0), optimistic).kwh
        val ePrior = TripEnergy.estimate(p, EnergyConditions.of(prior, 6.0), prior).kwh
        assertTrue("optimistic $eOpt vs prior $ePrior", eOpt >= 0.85 * ePrior - 0.5)
        assertTrue(TripEnergy.energyKwh(p, EnergyConditions.of(optimistic, 6.0)) >= 0.85 * ePrior - 0.5)
        val segs = RouteEnergy.segmentWh(p, SegmentWeather.none(p.size), optimistic.params).sum() / 1000
        assertTrue(segs >= 0.85 * TripEnergy.energyKwh(p, EnergyConditions(prior.params, usable, null)) - 0.5)
        // and the per-segment floor: flat road at 113 km/h never under 0.85 x the prior's still-air losses
        val wh = EnergyModel.segmentWh(1.0, 113.0, 0.0, 15.0, 0.0, optimistic.params, 113.0)
        assertTrue("$wh", wh >= 0.85 * EnergyModel.priorFlatWhKm(113.0))
    }

    @Test fun shortSlowTripsDontTeachTheDragTerm() {
        // 40 town trips at 30 km/h using little energy: the fit's drag stays near the prior, inside its range
        val trips = (1..40).map { TripObservation(8.0, 8.0 * 0.150, 8.0 / 30 * 3600, outsideC = 15.0, endMs = it.toLong()) }
        val f = EnergyModel.fit(trips, nowMs = 41)
        assertTrue("aero ${f.params.aeroWhKm100}", f.params.aeroWhKm100 in 115.0..140.0)
        assertTrue(f.params.rollWhKm in EnergyModel.ROLL_RANGE)
        assertTrue(f.params.heatKwPerC in 0.06..0.35)
    }

    @Test fun coldAddsRollingResistanceAndHeating() {
        val warm = EnergyModel.segmentWh(10.0, 100.0, 0.0, 20.0, 0.0, EnergyParams.PRIOR, 100.0)
        val cold = EnergyModel.segmentWh(10.0, 100.0, 0.0, -5.0, 0.0, EnergyParams.PRIOR, 100.0)
        val b = EnergyModel.breakdown(EnergySegment(10.0, 100.0, tempC = -5.0, timeKmh = 100.0))
        assertEquals(EnergyParams.PRIOR.rollWhKm * 1.08 * 10, b.rollWh, 1e-6)      // +8 % at -5 °C
        assertEquals(0.15 * 21 * 0.1 * 1000, b.climateWh, 1e-6)                    // 0.15 kW/°C below 16 °C, 6 min
        assertTrue(cold - warm > 300)
        assertEquals(1.0, EnergyModel.coldRollFactor(null), 1e-12)
    }

    @Test fun seasonalFallbackTemperature() {
        assertEquals(0.0, EnergyModel.seasonalC(12, 46.7), 1e-9)
        assertEquals(5.0, EnergyModel.seasonalC(11, 46.7), 1e-9)
        assertEquals(20.0, EnergyModel.seasonalC(7, 46.7), 1e-9)
        assertEquals(20.0, EnergyModel.seasonalC(1, -33.9), 1e-9)                // southern summer
        assertEquals(0.0, EnergyModel.seasonalC(7, -33.9), 1e-9)
    }

    @Test fun gatewaySpeedLimitsAndEdgeSpeedsReachTheProfile() {
        val dLon = 1.0 / (111.195 * Math.cos(Math.toRadians(47.0)))
        val pts = List(21) { LatLon(47.0, -117.0 - it * dLon) }
        val body = JSONObject().put("polyline", Polyline.encode(pts, 6)).put("km", 20.0).put("min", 19.5)
            .put("maneuvers", JSONArray().put(JSONObject().put("type", "start").put("shape_index", 0).put("km", 20.0).put("min", 19.5))
                .put(JSONObject().put("type", "destination").put("shape_index", 20).put("km", 0.0).put("min", 0.0)))
            .put("speed_limits", JSONArray().put(JSONObject().put("km_from_start", 0.0).put("kmh", 50))
                .put(JSONObject().put("km_from_start", 5.0).put("kmh", 105)).put(JSONObject().put("km_from_start", 15.0).put("kmh", JSONObject.NULL)))
            .put("edge_speeds", JSONArray().put(JSONObject().put("km_from_start", 0.0).put("kmh", 40))
                .put(JSONObject().put("km_from_start", 5.0).put("kmh", 75)))
        val (raw, nav) = GatewayParse.route(body.toString())
        val lim = raw.limitKmh!!
        assertEquals(50f, lim[2], 0f)
        assertEquals(105f, lim[10], 0f)
        assertTrue(lim[17].isNaN())
        assertEquals("town: the router's", 40f, raw.edgeSpeedKmh[2], 0.3f)
        assertEquals("open road: route/DriveTime's floor", 105 * DriveTime.FLOOR_OF_LIMIT.toFloat(), raw.edgeSpeedKmh[10], 0.3f)
        assertEquals("no limit known: the router's", 75f, raw.edgeSpeedKmh[17], 0.5f)
        assertEquals(3, nav.speedLimits.size)                                  // the guidance's limits as before
        val p = ProfileBuilder.build(raw)
        assertTrue("town ${p.cruiseKmh[2]}", p.cruiseKmh[2] < 60f)             // town: the router's speed
        assertTrue("open ${p.cruiseKmh[10]}", p.cruiseKmh[10] in 105f..115f)    // 65 mph road: ~110
        assertTrue("no limit ${p.cruiseKmh[17]}", p.cruiseKmh[17] >= 97f)     // unknown limit, rural speed: 97+
    }

    @Test fun cachedProfilesKeepTheirCruiseSpeeds() {
        val p = ProfileBuilder.build(raw(winterTrip))
        val back = RouteProfile.fromJson(p.toJson())!!
        assertEquals(p.cruiseKmh[60], back.cruiseKmh[60], 0.1f)
        // a profile cached before cruise speeds (version 1) is rebuilt, not read with the router's speeds
        assertEquals(null, RouteProfile.fromJson(p.toJson().put("v", 1)))
    }
}
