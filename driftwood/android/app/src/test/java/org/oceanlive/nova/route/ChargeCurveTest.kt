package org.oceanlive.nova.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.ChargeSession

class ChargeCurveTest {
    private val c = ChargeCurve.OCEAN_DEFAULT

    @Test fun defaultTenToEightyIsAboutHalfAnHour() {
        val m = c.minutesToCharge(10.0, 80.0, 350.0)
        assertTrue("10-80 took $m min", m in 28.0..40.0)
    }

    @Test fun slowerStationsColdAndAc() {
        val fast = c.minutesToCharge(10.0, 80.0, 350.0)
        assertTrue(c.minutesToCharge(10.0, 80.0, 50.0) > fast * 2)
        assertTrue(c.minutesToCharge(10.0, 80.0, 350.0, tempC = -10.0) > fast * 1.2)
        // 11 kW AC: ~74.5 kWh at ~9.9 kW is about 7.5 h.
        assertEquals(74.55 / 9.9 * 60, c.minutesToCharge(10.0, 80.0, 11.0), 5.0)
        assertEquals(0.0, c.minutesToCharge(60.0, 50.0, 150.0), 0.0)
    }

    @Test fun socAfterInvertsMinutes() {
        val m = c.minutesToCharge(15.0, 70.0, 150.0, 5.0, 100.0)
        assertEquals(70.0, c.socAfter(15.0, m, 150.0, 5.0, 100.0), 0.05)
        assertEquals(100.0, c.socAfter(90.0, 600.0, 150.0), 1e-9)
    }

    @Test fun kwInterpolatesAndTapers() {
        assertEquals((182.0 + 175.0) / 2, c.kwAt(25.0), 1e-9)
        assertTrue(c.kwAt(90.0) < c.kwAt(50.0))
        assertEquals(50.0 * ChargeCurve.CHARGER_EFFECTIVE, c.kwAt(20.0, 50.0), 1e-9)
    }

    /** A session whose curve follows [kwOf] (car-limited) between two battery %. */
    private fun session(from: Double, to: Double, kwOf: (Double) -> Double, cap: Double = 1000.0): ChargeSession {
        val pts = 100
        val socs = (0 until pts).map { from + (to - from) * (it + 0.5) / pts }
        // Evenly spaced in time: energy per point is kw, so sample battery % by energy, not evenly. Close enough for a test
        // with a gentle curve: build by stepping time.
        val curve = ArrayList<Float>(); var s = from
        val usable = 100.0; val dtH = 0.5 / 60
        while (s < to) { val k = minOf(kwOf(s), cap); curve.add(k.toFloat()); s += k * dtH / usable * 100 }
        val added = curve.sumOf { it.toDouble() } * dtH
        return ChargeSession(0, 1, added, socStart = from, socEnd = to, peakKw = curve.max().toDouble(), curveKw = curve.take(120).let { if (curve.size > 120) curve.chunked((curve.size + 119) / 120) { it.average().toFloat() } else it })
            .also { assertTrue(socs.isNotEmpty()) }
    }

    @Test fun learnsASlowerTaper() {
        val slow = { s: Double -> c.kwAt(s) * 0.7 }
        val sessions = List(6) { session(10.0, 85.0, slow) }
        val learned = ChargeCurve.learn(sessions)
        assertEquals(6, learned.learnedSessions)
        // In the taper the learnt curve moves well toward 70 % of the default.
        assertTrue(learned.kwAt(70.0) < c.kwAt(70.0) * 0.85)
        assertTrue(learned.minutesToCharge(10.0, 80.0, 350.0) > c.minutesToCharge(10.0, 80.0, 350.0))
    }

    @Test fun stationLimitedSessionsDoNotLowerThePeak() {
        val sessions = List(6) { session(10.0, 60.0, { s -> c.kwAt(s) }, cap = 50.0) }
        val learned = ChargeCurve.learn(sessions)
        assertEquals(c.kwAt(20.0), learned.kwAt(20.0), 1e-9)
        assertEquals(c, ChargeCurve.learn(emptyList()))
    }

    @Test fun theRampUpAtASlowStationDoesNotCount() {
        // a 50 kW station from 15 %: the first 15 s average 30 kW, then the plateau
        val curve = listOf(30f) + List(100) { 50f }
        val s = ChargeSession(0, 1, 25.0, socStart = 15.0, socEnd = 40.0, peakKw = 50.0, curveKw = curve)
        val learned = ChargeCurve.learn(List(6) { s })
        for (soc in listOf(10.0, 20.0, 30.0)) assertEquals(c.kwAt(soc), learned.kwAt(soc), 1e-9)
    }
}
