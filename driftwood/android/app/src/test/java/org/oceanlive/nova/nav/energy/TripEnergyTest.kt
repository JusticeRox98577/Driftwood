package org.oceanlive.nova.nav.energy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.route.EnergyModel
import org.oceanlive.nova.route.PlanBuilder
import org.oceanlive.nova.route.RouteEnergy
import org.oceanlive.nova.route.RouteTestData
import org.oceanlive.nova.route.SegmentWeather

class TripEnergyTest {
    private val fit = EnergyModel.priorFit()
    private val cond = EnergyConditions.of(fit, null)

    // ── scoring ──

    @Test fun energyMatchesThePlannersModel() {
        val p = RouteTestData.profile(120, 100f, climbM = 200f)
        val planner = RouteEnergy.segmentWh(p, SegmentWeather.none(p.size), fit.params).sum() / 1000
        assertEquals(planner, TripEnergy.energyKwh(p, cond), 1e-6)
        // ~22-23 kWh/100 km at 100 km/h on the priors
        assertTrue(TripEnergy.energyKwh(p, cond) in 22.0..35.0)
    }

    @Test fun partialRangesAddUpAndCountTheirShare() {
        val p = RouteTestData.profile(50, 90f)
        val all = TripEnergy.energyKwh(p, cond)
        val a = TripEnergy.energyKwh(p, cond, 0.0, 17.3); val b = TripEnergy.energyKwh(p, cond, 17.3, p.totalKm)
        assertEquals(all, a + b, 1e-6)
        assertEquals(all * 17.3 / p.totalKm, a, all * 0.01)
        assertEquals(0.0, TripEnergy.energyKwh(p, cond, 30.0, 30.0), 0.0)
    }

    @Test fun speedClimbAndColdCostMore() {
        val slow = RouteTestData.profile(100, 100f); val fast = RouteTestData.profile(100, 130f)
        assertTrue(TripEnergy.energyKwh(fast, cond) > TripEnergy.energyKwh(slow, cond) * 1.2)
        val hilly = RouteTestData.profile(100, 100f, climbM = 600f)
        assertTrue(TripEnergy.energyKwh(hilly, cond) > TripEnergy.energyKwh(slow, cond) + 4.0)    // ~2.5 t up 600 m
        assertTrue(TripEnergy.energyKwh(slow, EnergyConditions.of(fit, -10.0)) > TripEnergy.energyKwh(slow, cond))
        assertTrue(TripEnergy.energyKwh(slow, cond.copy(speedRatio = 1.1)) > TripEnergy.energyKwh(slow, cond))
    }

    @Test fun socGuardAndKmMapping() {
        assertNull(TripEnergy.validSoc(null)); assertNull(TripEnergy.validSoc(Double.NaN)); assertNull(TripEnergy.validSoc(0.0))
        assertNull(TripEnergy.validSoc(101.0)); assertEquals(55.0, TripEnergy.validSoc(55.0)!!, 0.0)
        val p = RouteTestData.profile(100)
        assertEquals(p.totalKm / 2, TripEnergy.kmOnProfile(50_500.0, 101_000.0, p), 1e-9)
        assertEquals(p.totalKm, TripEnergy.kmOnProfile(200_000.0, 101_000.0, p), 1e-9)
    }

    // ── eco label rule ──

    private fun s(i: Int, min: Double, kwh: Double) = ScoredRoute(i, min, 100.0, kwh)

    @Test fun ecoNeedsThreePercentOrOneKwh() {
        // 106.5 kWh pack: 3 % is 3.2 kWh, so 1 kWh decides
        val d = EcoRule.decide(listOf(s(0, 60.0, 20.0), s(1, 66.0, 18.9)), 106.5)!!
        assertEquals(0, d.fastest); assertEquals(1, d.eco)
        assertEquals("+6 min, +1% battery", EcoRule.deltaText(d, socKnown = true))
        assertNull(EcoRule.decide(listOf(s(0, 60.0, 20.0), s(1, 66.0, 19.2)), 106.5)!!.eco)          // 0.8 kWh: one route only
        // a small pack: 3 % of 20 kWh is 0.6 kWh, enough on its own
        assertEquals(1, EcoRule.decide(listOf(s(0, 60.0, 5.0), s(1, 62.0, 4.3)), 20.0)!!.eco)
    }

    @Test fun ecoPicksTheLowestEnergyOtherRouteAndFastestIsTheQuickest() {
        val d = EcoRule.decide(listOf(s(0, 61.0, 30.0), s(1, 60.0, 31.0), s(2, 70.0, 26.0), s(3, 65.0, 27.0)), 106.5)!!
        assertEquals(1, d.fastest); assertEquals(2, d.eco)
        assertEquals(5.0, d.savedKwh, 1e-9); assertEquals(10.0, d.extraMin, 1e-9)
        assertEquals("+10 min, +5% battery", EcoRule.deltaText(d, true))
        assertEquals("+10 min, −5.0 kWh", EcoRule.deltaText(d, false))
        // only one candidate, or none scored
        assertNull(EcoRule.decide(listOf(s(0, 60.0, 20.0)), 106.5)!!.eco)
        assertNull(EcoRule.decide(emptyList(), 106.5))
    }

    @Test fun ecoOnSlowerRoadsBeatsFastestByTheModel() {
        val fast = RouteTestData.profile(200, 130f); val eco = RouteTestData.profile(200, 115f)
        val a = TripEnergy.energyKwh(fast, cond); val b = TripEnergy.energyKwh(eco, cond)
        val d = EcoRule.decide(listOf(ScoredRoute(0, fast.totalS / 60, 200.0, a), ScoredRoute(1, eco.totalS / 60, 200.0, b)), cond.usableKwh)!!
        assertEquals(1, d.eco)
        assertTrue(d.savedPct > 3)
        assertTrue(EcoRule.deltaText(d, true).startsWith("+12 min"))
    }

    @Test fun ecoIsNeverAMuchSlowerDetour() {
        // Pullman to Othello, WA (Valhalla): fastest 144 min; its 192 km alternate 188 min uses 7 kWh less only
        // because it is slower: not an Eco route. The eco costing's own route (144.1 min, 2 kWh less) is.
        val d = EcoRule.decide(listOf(s(0, 144.0, 46.7), s(1, 182.8, 53.6), s(2, 187.9, 39.3), s(3, 144.1, 44.8)), 106.5)!!
        assertEquals(0, d.fastest); assertEquals(3, d.eco)
        assertNull(EcoRule.decide(listOf(s(0, 144.0, 46.7), s(1, 187.9, 39.3)), 106.5)!!.eco)
        // the allowance: a fifth of the drive, at least 10 min
        assertEquals(28.8, EcoRule.extraAllowanceMin(144.0), 1e-9)
        assertEquals(10.0, EcoRule.extraAllowanceMin(30.0), 1e-9)
        assertEquals(1, EcoRule.decide(listOf(s(0, 144.0, 46.7), s(1, 172.0, 40.0)), 106.5)!!.eco)
    }

    // ── warning thresholds ──

    @Test fun reserveLevels() {
        assertEquals(ReserveLevel.OK, ReserveRule.level(15.0, 15.0))
        assertEquals(ReserveLevel.BELOW_RESERVE, ReserveRule.level(14.9, 15.0))
        assertEquals(ReserveLevel.CANNOT_REACH, ReserveRule.level(2.9, 15.0))
        assertNull(ReserveRule.text(ReserveLevel.OK, 40.0, 15.0))
        assertEquals("Arriving at the destination with 9%, below your 15% reserve", ReserveRule.text(ReserveLevel.BELOW_RESERVE, 9.2, 15.0))
        assertEquals("Not enough battery to reach the charging stop", ReserveRule.text(ReserveLevel.CANNOT_REACH, -4.0, 10.0, atStop = true))
    }

    @Test fun liveWarningHasHysteresis() {
        var l = ReserveLevel.OK
        l = ReserveRule.live(l, 14.8, 15.0); assertEquals(ReserveLevel.BELOW_RESERVE, l)
        l = ReserveRule.live(l, 15.4, 15.0); assertEquals(ReserveLevel.BELOW_RESERVE, l)     // not yet clear
        l = ReserveRule.live(l, 16.1, 15.0); assertEquals(ReserveLevel.OK, l)
        l = ReserveRule.live(l, 2.0, 15.0); assertEquals(ReserveLevel.CANNOT_REACH, l)
        l = ReserveRule.live(l, 3.5, 15.0); assertEquals(ReserveLevel.CANNOT_REACH, l)
        l = ReserveRule.live(l, 4.2, 15.0); assertEquals(ReserveLevel.BELOW_RESERVE, l)
    }

    // ── charging stops ──

    @Test fun stopCardAndArrivals() {
        val stop = ChargeStop("Ionity", 45.0, 6.0, 150_000.0, 12.0, 80.0, 24.6)
        assertEquals("Charge to 80% (~25 min)", stop.cardText)
        val stops = listOf(stop, stop.copy(name = "Second", alongM = 400_000.0))
        assertNull(ChargeStops.cardFor(stops, 100_000.0, 40.0))
        assertEquals(stop to false, ChargeStops.cardFor(stops, 149_000.0, 15.0))
        assertEquals(stop to true, ChargeStops.cardFor(stops, 149_950.0, 12.0))
        assertEquals(stop to true, ChargeStops.cardFor(stops, 150_050.0, 60.0))               // charging, still there
        assertNull(ChargeStops.cardFor(stops, 150_050.0, 80.0))                                // charged: on its way
        assertNull(ChargeStops.cardFor(stops, 150_500.0, 40.0))                                // left
        assertEquals("Second", ChargeStops.next(stops, 150_000.0)!!.name)

        val p = RouteTestData.profile(300, 100f)
        val (at, end) = ChargeStops.arrivals(90.0, listOf(stop.copy(chargeToPct = 70.0)), listOf(150.0), p.totalKm, cond.usableKwh) { a, b -> TripEnergy.energyKwh(p, cond, a, b) }
        val half = TripEnergy.pct(TripEnergy.energyKwh(p, cond, 0.0, 150.0), cond.usableKwh)
        assertEquals(90.0 - half, at[0], 1e-6)
        assertEquals(70.0 - TripEnergy.pct(TripEnergy.energyKwh(p, cond, 150.0, p.totalKm), cond.usableKwh), end, 1e-6)
    }

    // ── live estimate ──

    /** Drives [p] at its planned speed using [ratio] x the model's energy, one update every [stepS] seconds. */
    private fun drive(la: LiveArrival, p: org.oceanlive.nova.route.RouteProfile, startSoc: Double, ratio: Double, toKm: Double,
                      stepS: Double = 10.0, socOf: (Double) -> Double? = { it }): LiveEstimate? {
        var km = 0.0; var t = 0L; var last: LiveEstimate? = null
        val v = p.cruiseKmh[0].toDouble()                 // driving at the planned cruise speed (what the energy is timed at)
        while (km <= toKm) {
            val used = TripEnergy.pct(TripEnergy.energyKwh(p, cond, 0.0, km) * ratio, cond.usableKwh)
            last = la.update(km, socOf(startSoc - used), null, v, t) ?: last
            km += v * stepS / 3600; t += (stepS * 1000).toLong()
        }
        return last
    }

    @Test fun liveEstimateFollowsTheModelWhenConsumptionIsAsPredicted() {
        val p = RouteTestData.profile(200, 100f)
        val la = LiveArrival(p, cond)
        val first = la.update(0.0, 80.0, null, 0.0, 0)!!
        assertEquals(80.0 - TripEnergy.pct(TripEnergy.energyKwh(p, cond), cond.usableKwh), first.arrivalPct, 1e-6)
        val e = drive(la, p, 80.0, 1.0, 100.0)!!
        assertEquals(1.0, e.factor, 0.02)
        assertEquals(first.arrivalPct, e.arrivalPct, 0.5)
    }

    @Test fun liveEstimateLearnsHigherConsumptionGraduallyAndSmoothly() {
        val p = RouteTestData.profile(300, 100f)
        val la = LiveArrival(p, cond)
        la.update(0.0, 90.0, null, 0.0, 0)
        val early = drive(LiveArrival(p, cond), p, 90.0, 1.3, 8.0)!!
        assertTrue("early factor ${early.factor}", early.factor in 1.0..1.15)                  // a few km: mostly the model
        val late = drive(la, p, 90.0, 1.3, 150.0)!!
        assertTrue("late factor ${late.factor}", late.factor in 1.2..1.3)                       // ~33 kWh driven: mostly measured
        val model = 90.0 - TripEnergy.pct(TripEnergy.energyKwh(p, cond), cond.usableKwh)
        assertTrue(late.arrivalPct < model - 5)
        // smoothing: one jumpy reading moves the factor only a little
        val before = la.factor
        la.update(151.0, late.socPct - 3, null, 100.0, 10_000_000L)
        assertTrue("jump ${la.factor - before}", la.factor - before < 0.04)
    }

    @Test fun invalidSocReadingsAreBridgedAndAChargeRestartsTheMeasurement() {
        val p = RouteTestData.profile(300, 100f)
        val la = LiveArrival(p, cond)
        assertNull(la.update(0.0, null, null, 0.0, 0))                                          // nothing to go on yet
        drive(la, p, 80.0, 1.0, 60.0)
        val f = la.factor
        val bridged = la.update(62.0, 0.0, null, 100.0, 3_000_000L)!!                           // a dead read
        assertTrue(bridged.socPct in 60.0..70.0)
        assertEquals(f, la.factor, 0.02)
        // charged at a stop: 30 -> 80 %, the estimate starts again from 80 % and keeps what it learnt
        val after = la.update(63.0, 80.0, null, 0.0, 3_100_000L)!!
        assertEquals(80.0, after.socPct, 0.0)
        assertEquals(0.0, after.drivenKm, 1e-9)
        assertEquals(f, after.factor, 0.02)
    }

    /**
     * Drives [p] from [fromKm] to [toKm] at its planned speed with exactly the model's consumption, one fix a second, the
     * battery % whole as the car gives it; ([startMs], [startSoc]) at [fromKm]. Returns the time and the battery % after.
     */
    private fun driveBySecond(la: LiveArrival, p: org.oceanlive.nova.route.RouteProfile, fromKm: Double, toKm: Double, startSoc: Double, startMs: Long): Pair<Long, Double> {
        val v = p.cruiseKmh[0].toDouble()
        var km = fromKm; var t = startMs; var soc = startSoc
        while (km < toKm) {
            km = minOf(toKm, km + v / 3600); t += 1000
            soc = startSoc - TripEnergy.pct(TripEnergy.energyKwh(p, cond, fromKm, km), cond.usableKwh)
            la.update(km, Math.round(soc).toDouble(), null, v, t)
        }
        return t to soc
    }

    @Test fun aChargeInSmallStepsRestartsTheMeasurement() {
        val p = RouteTestData.profile(400, 100f)
        val la = LiveArrival(p, cond)
        la.update(0.0, 80.0, null, 0.0, 0)
        var (t, soc) = driveBySecond(la, p, 0.0, 150.0, 80.0, 0)
        val learnt = la.factor
        assertEquals(1.0, learnt, 0.05)
        // a fast charger: 1 % every 30 s, one fix a second, to 80 %, then 5 minutes parked
        while (soc < 80.0) { soc = minOf(80.0, soc + 1.0 / 30); t += 1000; la.update(150.0, Math.round(soc).toDouble(), null, 0.0, t) }
        assertEquals("while charging nothing is learnt", learnt, la.factor, 0.02)
        repeat(300) { t += 1000; la.update(150.0, 80.0, null, 0.0, t) }
        assertEquals("the measurement starts where the charge ended", 0.0, la.update(150.0, 80.0, null, 0.0, t + 1000)!!.drivenKm, 1e-9)
        // 200 km on with the model's own consumption: the estimate still agrees with it (it read ~0.6 before)
        val (t2, end) = driveBySecond(la, p, 150.0, 350.0, 80.0, t + 1000)
        assertEquals(1.0, la.factor, 0.05)
        val e = la.update(350.0, Math.round(end).toDouble(), null, 100.0, t2 + 1000)!!
        assertEquals(end - TripEnergy.pct(TripEnergy.energyKwh(p, cond, 350.0, p.totalKm), cond.usableKwh), e.arrivalPct, 2.0)
    }

    @Test fun aRiseOnADescentIsNotAChargeUntilItIsMoreThanTwoPercent() {
        val p = RouteTestData.profile(100, 100f)
        val la = LiveArrival(p, cond)
        la.update(0.0, 60.0, null, 0.0, 0)
        la.update(10.0, 58.0, null, 100.0, 360_000)
        assertEquals(12.0, la.update(12.0, 59.0, null, 100.0, 432_000)!!.drivenKm, 1e-9)
        assertEquals(14.0, la.update(14.0, 60.0, null, 100.0, 504_000)!!.drivenKm, 1e-9)
        assertEquals(0.0, la.update(16.0, 61.0, null, 100.0, 576_000)!!.drivenKm, 1e-9)          // 3 % above the lowest
    }

    @Test fun aGpsGapDoesNotReadAsDrivingFasterThanPlanned() {
        val p = RouteTestData.profile(200, 100f)
        fun arrival(gap: (LiveArrival, Double, Long) -> Unit): Double {
            val la = LiveArrival(p, cond)
            val v = p.cruiseKmh[0].toDouble()
            fun soc(km: Double) = 80.0 - TripEnergy.pct(TripEnergy.energyKwh(p, cond, 0.0, km), cond.usableKwh)
            var km = 0.0; var t = 0L
            // 10 minutes at the planned speed, 5 minutes in a tunnel at the same speed, then on
            while (t <= 600_000) { la.update(km, soc(km), null, v, t); km += v / 3600; t += 1000 }
            gap(la, km, t)
            km += v * 300 / 3600; t += 300_000
            var last = 0.0
            repeat(5) { last = la.update(km, soc(km), null, v, t)!!.arrivalPct; km += v / 3600; t += 1000 }
            return last
        }
        val expected = 80.0 - TripEnergy.pct(TripEnergy.energyKwh(p, cond), cond.usableKwh)
        assertEquals("no fixes at all", expected, arrival { _, _, _ -> }, 0.3)
        // poor fixes that don't move the car along the route
        assertEquals("poor fixes", expected, arrival { la, km, t -> for (k in 1 until 300) la.update(km, null, null, 100.0, t + k * 1000L) }, 0.3)
    }

    @Test fun carriedFactorAndProjection() {
        val p = RouteTestData.profile(200, 100f)
        val la = LiveArrival(p, cond, prior = 1.2)
        assertEquals(1.2, la.factor, 0.0)
        val e = la.update(0.0, 70.0, null, 0.0, 0)!!
        assertEquals(70.0 - TripEnergy.pct(TripEnergy.energyKwh(p, cond) * 1.2, cond.usableKwh), e.arrivalPct, 1e-6)
        assertEquals(e.arrivalPct, la.project(0.0, 70.0), 1e-6)
        assertNotNull(la.update(10.0, 68.0, 5.0, 100.0, 360_000))
    }

    @Test fun cautiousNeedMatchesNavigateScoring() {
        // the charging decision uses the planner's own cautious figure; the mean is what Navigate shows
        val p = RouteTestData.profile(400, 110f)
        val need = PlanBuilder.cautiousNeedPct(p, SegmentWeather.none(p.size), fit, 0.5)
        assertTrue(need > TripEnergy.pct(TripEnergy.energyKwh(p, cond), cond.usableKwh))
    }
}
