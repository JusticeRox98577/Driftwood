package org.oceanlive.nova.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.ChargeSession
import java.util.Random

class EnergyModelTest {
    private val p = EnergyParams.PRIOR

    @Test fun priorsGivePlausibleOceanConsumption() {
        val city = EnergyModel.segmentWh(EnergySegment(1.0, 50.0, tempC = 18.0), p)
        val hwy = EnergyModel.segmentWh(EnergySegment(1.0, 110.0, tempC = 18.0), p)
        assertTrue("city $city", city in 100.0..160.0)
        assertTrue("highway $hwy", hwy in 200.0..270.0)
        assertTrue(hwy > city)
    }

    @Test fun coldHeadwindAndClimbCostMore() {
        val base = EnergyModel.segmentWh(EnergySegment(1.0, 100.0, tempC = 18.0), p)
        assertTrue(EnergyModel.segmentWh(EnergySegment(1.0, 100.0, tempC = -10.0), p) > base + 30)
        assertTrue(EnergyModel.segmentWh(EnergySegment(1.0, 100.0, tempC = 18.0, headwindKmh = 20.0), p) > base + 30)
        assertTrue(EnergyModel.segmentWh(EnergySegment(1.0, 100.0, tempC = 18.0, headwindKmh = -20.0), p) < base - 30)
        // A/C at city speed outweighs the thinner hot air.
        assertTrue(EnergyModel.segmentWh(EnergySegment(1.0, 50.0, tempC = 30.0), p) > EnergyModel.segmentWh(EnergySegment(1.0, 50.0, tempC = 18.0), p) + 5)
        // 10 m up over a km: m g h / eta = 2524*9.81*10/3600/0.88 ~ 78 Wh
        val up = EnergyModel.segmentWh(EnergySegment(1.0, 100.0, 0.0, 10.0, 18.0), p)
        assertEquals(base + 2524 * 9.81 * 10 / 3600 / 0.88, up, 0.5)
    }

    @Test fun steepDescentRegeneratesAndPrimitiveMatches() {
        val s = EnergySegment(1.0, 80.0, 100.0, 40.0, 10.0)   // -6 %
        val b = EnergyModel.breakdown(s, p)
        assertTrue(b.regenWh < 0)
        assertEquals(b.totalWh, EnergyModel.segmentWh(1.0, 80.0, -60.0, 10.0, 0.0, p), 1e-9)
        assertTrue(b.totalWh < 0)   // gives back more than the base load costs
        // Up and back down loses energy (round trip efficiency < 1).
        val upWh = EnergyModel.segmentWh(EnergySegment(1.0, 80.0, 40.0, 100.0, 10.0), p)
        val flat = EnergyModel.segmentWh(EnergySegment(1.0, 80.0, tempC = 10.0), p)
        assertTrue(upWh + b.totalWh > 2 * flat)
        for (seg in listOf(EnergySegment(1.0, 100.0, 0.0, 5.0, -3.0, 12.0), EnergySegment(2.0, 60.0, 5.0, 0.0, 28.0, -8.0)))
            assertEquals(EnergyModel.segmentWh(seg, p), EnergyModel.segmentWh(seg.lenKm, seg.speedKmh, seg.elevEndM - seg.elevStartM, seg.tempC, seg.headwindKmh, p), 1e-9)
    }

    @Test fun headwindComponent() {
        assertEquals(20.0, EnergyModel.headwindKmh(0.0, 20.0, 0.0), 1e-9)      // driving north, wind from north
        assertEquals(-20.0, EnergyModel.headwindKmh(180.0, 20.0, 0.0), 1e-9)
        assertEquals(0.0, EnergyModel.headwindKmh(90.0, 20.0, 0.0), 1e-9)
    }

    @Test fun breakdownAddsUp() {
        val b = EnergyModel.breakdown(EnergySegment(10.0, 90.0, 0.0, 30.0, -5.0, 5.0), p)
        assertEquals(b.rollWh + b.aeroWh + b.climbWh + b.regenWh + b.auxWh + b.climateWh, b.totalWh, 1e-9)
        assertTrue(b.climateWh > 0 && b.auxWh > 0 && b.climbWh > 0)
        assertEquals(10.0, b.km, 1e-9)
    }

    /** Synthetic trips from known parameters (same physics as the planner) plus noise. */
    private fun synth(truth: EnergyParams, n: Int, noise: Double, seed: Long = 1): List<TripObservation> {
        val r = Random(seed)
        return List(n) { i ->
            val km = 5.0 + r.nextDouble() * 80
            val v = 30.0 + r.nextDouble() * 95
            val t = -15.0 + r.nextDouble() * 50
            val dh = (r.nextDouble() - 0.5) * 100
            val wh = EnergyModel.segmentWh(km, v, dh, t, 0.0, truth) + r.nextGaussian() * noise * km
            TripObservation(km, wh / 1000, km / v * 3600, v2Mean = v * v, outsideC = t, netElevM = dh, endMs = 1_000_000L + i)
        }
    }

    @Test fun fitRecoversKnownParameters() {
        val truth = EnergyParams(rollWhKm = 95.0, aeroWhKm100 = 110.0, auxKw = 0.6, heatKwPerC = 0.18, coolKwPerC = 0.05)
        val fit = EnergyModel.fit(synth(truth, 300, 5.0), nowMs = 1_000_400L)
        val f = fit.params
        assertEquals(95.0, f.rollWhKm, 6.0)
        assertEquals(110.0, f.aeroWhKm100, 6.0)
        assertEquals(0.6, f.auxKw, 0.2)
        assertEquals(0.18, f.heatKwPerC, 0.02)
        assertEquals(0.05, f.coolKwPerC, 0.03)
        assertEquals(FitLevel.HIGH, fit.level)
        assertTrue("sigma ${fit.sigmaWhKm}", fit.sigmaWhKm < 12)
        // Predictions on a new route match the truth.
        val route = List(200) { EnergySegment(1.0, 105.0, 0.0, 0.0, 2.0) }
        val est = EnergyModel.predict(route, fit)
        val trueKwh = route.sumOf { EnergyModel.segmentWh(it, truth) } / 1000
        assertEquals(trueKwh, est.kwh, 0.03 * trueKwh)
        assertTrue(est.sdKwh > 0 && est.sdKwh < 0.1 * est.kwh)
    }

    @Test fun fewTripsStayNearPriorsAndOutliersAreDamped() {
        val truth = EnergyParams(rollWhKm = 95.0)
        val trips = synth(truth, 4, 5.0) + TripObservation(40.0, 40.0 * 0.6, 1800.0, outsideC = 15.0, endMs = 2_000_000) // 600 Wh/km glitch
        val fit = EnergyModel.fit(trips, nowMs = 2_000_000)
        assertEquals(FitLevel.LOW, fit.level)
        assertTrue(fit.params.aeroWhKm100 in 90.0..170.0)
        assertTrue(fit.params.heatKwPerC >= 0)
    }

    @Test fun noTripsGivesPriorFitWithWideUncertainty() {
        val fit = EnergyModel.fit(emptyList())
        assertEquals(FitLevel.PRIOR, fit.level)
        assertEquals(EnergyParams.PRIOR, fit.params)
        val route = List(300) { EnergySegment(1.0, 110.0, tempC = 10.0) }
        val est = EnergyModel.predict(route, fit)
        assertTrue(est.sdKwh > 0.08 * est.kwh)
        assertTrue(est.cautious(0.5) > est.kwh)
    }

    @Test fun featuresRejectJunk() {
        assertNull(EnergyModel.features(TripObservation(1.0, 0.2, 300.0)))              // too short
        assertNull(EnergyModel.features(TripObservation(20.0, 0.1, 1200.0)))            // 5 Wh/km
        assertNull(EnergyModel.features(TripObservation(20.0, 4.0, 30.0)))              // impossible speed
        assertNotNull(EnergyModel.features(TripObservation(20.0, 4.0, 1200.0)))
    }

    @Test fun usableCapacityFromTripsAndSessions() {
        val trips = List(10) { TripObservation(100.0, 20.0, 3600.0, socStart = 80.0, socEnd = 80.0 - 20.0 / 0.98) }   // 98 kWh per 100 %
        val sessions = List(10) { ChargeSession(0, 1, addedKwh = 49.0, socStart = 20.0, socEnd = 70.0, peakKw = 150.0) }
        val u = EnergyModel.estimateUsableKwh(trips, sessions, 106.5)
        assertEquals((98.0 * 20 + 106.5 * 3) / 23, u, 0.3)   // 20 samples at 98, pulled a little toward nominal
        assertEquals(106.5, EnergyModel.estimateUsableKwh(emptyList(), emptyList(), 106.5), 1e-9)
        // Nonsense (a 5 % change) is ignored; clamps stay within 75..105 %.
        assertEquals(106.5, EnergyModel.estimateUsableKwh(listOf(TripObservation(10.0, 2.0, 600.0, socStart = 50.0, socEnd = 45.0)), emptyList(), 106.5), 1e-9)
    }

    @Test fun invertSpd() {
        val m = doubleArrayOf(4.0, 1.0, 0.5, 1.0, 3.0, 0.2, 0.5, 0.2, 2.0)
        val inv = EnergyModel.invertSpd(m)!!
        for (i in 0 until 3) for (j in 0 until 3) {
            val s = (0 until 3).sumOf { k -> m[i * 3 + k] * inv[k * 3 + j] }
            assertEquals(if (i == j) 1.0 else 0.0, s, 1e-9)
        }
        assertNull(EnergyModel.invertSpd(doubleArrayOf(1.0, 2.0, 2.0, 1.0)))
    }
}
