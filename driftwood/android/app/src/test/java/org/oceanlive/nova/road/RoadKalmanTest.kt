package org.oceanlive.nova.road

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class RoadKalmanTest {
    private fun longAxis() = RoadKalman.Filter().long
    private fun latAxis() = RoadKalman.Filter().lat

    @Test fun startsAtTheFirstSampleStandingStill() {
        val a = longAxis()
        assertFalse(a.ready)
        assertEquals(0f, a.d2(100f, 0), 0f)                 // nothing to gate against yet
        a.update(30f, 1_000)
        assertTrue(a.ready)
        assertEquals(30f, a.x, 0f)
        assertEquals(0f, a.v, 0f)
        assertEquals(RoadKalman.R_LONG_M, a.xStd, 1e-5f)
        assertEquals(RoadKalman.V0_LONG_MPS, a.vStd, 1e-4f)
        assertEquals(1, a.updates)
        assertEquals(1_000L, a.atMs)
    }

    @Test fun aStillObjectStaysExactlyPut() {
        val a = longAxis()
        for (k in 0..20) a.update(25f, k * 500L)
        assertEquals(25f, a.x, 0f)
        assertEquals(0f, a.v, 0f)
        assertTrue("${a.vStd}", a.vStd < 1.5f)
    }

    @Test fun convergesOnAConstantSpeedThroughNoise() {
        val rnd = Random(7)
        val a = longAxis()
        // closing in at 6 m/s from 60 m, distance read every 500 ms with 0.4 m of noise
        var t = 0L
        while (t <= 8_000) {
            val truth = 60f - 6f * t / 1000f
            a.update(truth + (rnd.nextFloat() - .5f) * .8f, t)
            t += 500
        }
        assertEquals(-6f, a.v, 0.8f)
        assertEquals(60f - 6f * 8f, a.x, 0.6f)
        assertTrue("speed known well: ${a.vStd}", a.vStd < 1.5f)
        assertTrue("position known well: ${a.xStd}", a.xStd < RoadKalman.R_LONG_M)
    }

    @Test fun twoExactSamplesGiveTheSpeedQuickly() {
        val a = longAxis()
        a.update(40f, 0); a.update(36f, 500)
        assertEquals(-8f, a.v, 0.3f)                         // the start's uncertain speed takes the difference
        assertEquals(36f, a.x, 0.05f)
    }

    @Test fun lateralNoiseIsTrustedLessThanDistance() {
        assertTrue(RoadKalman.R_LAT_M > RoadKalman.R_LONG_M)
        assertTrue(RoadKalman.ACC_LAT_MPS2 < RoadKalman.ACC_LONG_MPS2)
        // the same jump moves the lateral estimate less than the distance one
        val lo = longAxis(); val la = latAxis()
        for (k in 0..6) { lo.update(10f, k * 500L); la.update(10f, k * 500L) }
        lo.update(11f, 3_500); la.update(11f, 3_500)
        assertTrue("${la.x} vs ${lo.x}", la.x - 10f < lo.x - 10f)
    }

    @Test fun eachAxisOnlyMovesWithItsOwnSamples() {
        val f = RoadKalman.Filter()
        f.long.update(30f, 0); f.lat.update(3.6f, 80)
        f.long.update(29f, 500)
        // lateral untouched by a distance sample
        assertEquals(3.6f, f.lat.x, 0f)
        assertEquals(80L, f.lat.atMs)
        assertEquals(1, f.lat.updates)
        assertEquals(2, f.long.updates)
        f.lat.update(3.4f, 580)
        assertEquals(2, f.lat.updates)
        assertEquals(500L, f.long.atMs)
    }

    @Test fun aGapWidensTheGateAndTheFirstSampleAfterItIsTaken() {
        val a = longAxis()
        for (k in 0..10) a.update(30f, k * 500L)
        val soon = a.d2(36f, 5_500)
        val late = a.d2(36f, 10_000)
        assertTrue("6 m in 0.5 s after a steady track is an outlier: $soon", soon > RoadKalman.GATE_D2)
        assertTrue("6 m after 5 s of nothing is plausible: $late", late < RoadKalman.GATE_D2)
        assertTrue(a.predictedVar(10_000) > a.predictedVar(5_500))
        a.update(36f, 10_000)
        assertEquals(36f, a.x, 0.5f)
        // a gap longer than MAX_DT_S is bounded (no overflow, still finite)
        a.update(37f, 10_000 + 3_600_000)
        assertTrue(a.x.isFinite() && a.p00.isFinite() && a.p11.isFinite())
    }

    @Test fun theInnovationGateCatchesOutliersAndPassesRealMotion() {
        val f = RoadKalman.Filter()
        var t = 0L
        while (t <= 5_000) { f.long.update(30f - 2f * t / 1000f, t); f.lat.update(0.2f, t); t += 500 }
        // the next distance where it should be: fine; 8 m off: an outlier
        assertTrue(f.long.accepts(30f - 2f * 5.5f, 5_500))
        assertFalse(f.long.accepts(30f - 2f * 5.5f + 8f, 5_500))
        // braking hard (relative 4 m/s^2 for 0.5 s): still accepted
        assertTrue(f.long.accepts(30f - 2f * 5.5f - 0.5f, 5_500))
        // sideways the readings scatter: a 2 m lateral reading passes, 9 m doesn't
        assertTrue(f.lat.accepts(2.2f, 5_500))
        assertFalse(f.lat.accepts(9.2f, 5_500))
    }

    @Test fun theSpeedIsNeverBelievedBeyondItsCap() {
        val a = latAxis()
        a.update(0f, 0); a.update(10f, 100)                  // 100 m/s sideways
        assertTrue(abs(a.v) <= RoadTrack.MAX_LAT_SPEED_MPS)
    }

    @Test fun neverExtrapolatesBeyondItsWindow() {
        val a = longAxis()
        a.update(40f, 0); a.update(36f, 500); a.update(32f, 1_000)
        val v = a.v
        assertEquals(a.x, a.at(1_000, 300), 0f)
        assertEquals(a.x + v * 0.3f, a.at(1_300, 300), 1e-4f)
        assertEquals(a.x + v * 0.3f, a.at(5_000, 300), 1e-4f)   // frozen after the window
        assertEquals(a.x, a.at(900, 300), 0f)                     // never backwards in time
        // predictions don't change the state
        val x = a.x
        a.predicted(9_000); a.d2(0f, 9_000)
        assertEquals(x, a.x, 0f)
    }

    @Test fun anOlderSampleDoesntRewindTheClock() {
        val a = longAxis()
        a.update(30f, 1_000); a.update(30f, 800)
        assertEquals(1_000L, a.atMs)
    }
}
