package org.oceanlive.nova.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RangeCheckTest {
    @Test fun boundsAndSentinels() {
        assertNull(RangeCheck.validKm(Double.NaN))
        assertNull(RangeCheck.validKm(Double.POSITIVE_INFINITY))
        assertNull(RangeCheck.validKm(-1.0))
        assertNull(RangeCheck.validKm(611.0))
        assertEquals(610.0, RangeCheck.validKm(610.0)!!, 0.0)
        // 0 km only with the battery (nearly) empty
        assertNull(RangeCheck.validKm(0.0, soc = 40.0))
        assertNull(RangeCheck.validKm(0.0))
        assertEquals(0.0, RangeCheck.validKm(0.0, soc = 1.0)!!, 0.0)
        // raw "no reading" codes, before scaling
        for (raw in listOf(65535.0, 32767.0, 1022.0, 1023.0, 2046.0, 2047.0, 4095.0, 4294967295.0, Int.MAX_VALUE.toDouble())) {
            assertNull("$raw", RangeCheck.validRaw(raw, 0.001))
        }
        assertEquals(150.5, RangeCheck.validRaw(150500.0, 0.001)!!, 1e-9)
        assertEquals(102.35, RangeCheck.validRaw(1023.5, 0.1)!!, 1e-9)    // not a whole number: a real reading
    }

    /** Live, 13 Dec 2026: the nav app's 753 km at 61 % (64.8 kWh) is impossible; the car's 150.5 km is fine. */
    @Test fun rejectsTheNavValueKeepsTheCars() {
        assertNull(RangeCheck.validKm(752.958, soc = 61.0))
        assertNull(RangeCheck.validKm(752.958, soc = 61.0, kwh = 64.843))
        assertEquals(150.5, RangeCheck.validKm(150.5, soc = 61.0, kwh = 64.843)!!, 0.0)
        // 61 %: at most 61 % x 106.3 x 7 x 1.15 = 522 km
        assertTrue(RangeCheck.validKm(520.0, soc = 61.0) != null)
        assertNull(RangeCheck.validKm(525.0, soc = 61.0))
    }

    @Test fun freshness() {
        val t0 = 1_000_000_000L
        val r = CarRange(150.5, t0, 61.0)
        assertEquals(150.5, RangeCheck.fresh(r, 61.0, t0 + 14 * 60_000)!!, 0.0)
        assertNull(RangeCheck.fresh(r, 61.0, t0 + 16 * 60_000))         // too old
        assertNull(RangeCheck.fresh(r, 58.0, t0 + 60_000))              // battery moved 3 points
        assertEquals(150.5, RangeCheck.fresh(r, 59.5, t0 + 60_000)!!, 0.0)
        assertNull(RangeCheck.fresh(null, 61.0, t0))
        assertNull(RangeCheck.fresh(CarRange(700.0, t0, 61.0), 61.0, t0))
    }

    @Test fun learningIsBoundedAndSmoothed() {
        // the first good pair is taken as is
        val k1 = RangeCheck.learn(null, 150.5, 0, 64.843, 30_000)!!
        assertEquals(2.321, k1, 0.001)
        // the next moves only 20 % of the way
        val k2 = RangeCheck.learn(k1, 200.0, 0, 50.0, 0)!!
        assertEquals(k1 + 0.2 * (4.0 - k1), k2, 1e-9)
        // pairs over a minute apart, too little energy, or ratios outside 1.5..7 are ignored
        assertEquals(k1, RangeCheck.learn(k1, 200.0, 0, 50.0, 61_000)!!, 0.0)
        assertEquals(k1, RangeCheck.learn(k1, 20.0, 0, 2.0, 0)!!, 0.0)
        assertEquals(k1, RangeCheck.learn(k1, 400.0, 0, 50.0, 0)!!, 0.0)       // 8 km/kWh
        assertEquals(k1, RangeCheck.learn(k1, 50.0, 0, 50.0, 0)!!, 0.0)        // 1 km/kWh
        assertEquals(null, RangeCheck.learn(null, 752.958, 0, 64.843, 0))      // the nav value: 11.6 km/kWh
        // a stored value out of bounds is dropped
        assertEquals(null, RangeCheck.learn(11.6, 50.0, 0, 50.0, 0))
    }

    @Test fun estimateIsClampedAndHonest() {
        assertEquals(64.843 * 2.32, RangeCheck.estimateKm(61.0, 64.843, 2.32)!!, 1e-9)
        // the factor is held to 1.5..7 km/kWh, and the result to a full pack's 610 km
        assertEquals(50.0 * 7.0, RangeCheck.estimateKm(null, 50.0, 11.6)!!, 1e-9)
        assertEquals(50.0 * 1.5, RangeCheck.estimateKm(null, 50.0, 0.5)!!, 1e-9)
        assertEquals(610.0, RangeCheck.estimateKm(100.0, null, 7.0)!!, 1e-9)
        // nothing learned: Ocean Live's 210 Wh/km
        assertEquals(50.0 * 1000 / 210, RangeCheck.estimateKm(null, 50.0, null)!!, 1e-9)
        assertEquals(0.0, RangeCheck.estimateKm(0.0, null, null)!!, 0.0)
        assertNull(RangeCheck.estimateKm(null, null, 3.0))
    }
}
