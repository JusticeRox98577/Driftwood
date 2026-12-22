package org.oceanlive.nova.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StopPlannerTest {
    /** A flat route of [km] km using [pctPerKm] % of the battery per km. */
    private fun route(km: Int, pctPerKm: Double) =
        DoubleArray(km + 1) { it.toDouble() } to DoubleArray(km + 1) { it * pctPerKm }

    private val table = StopPlanner.minutesTable(ChargeCurve.OCEAN_DEFAULT, 150.0, 20.0, 106.5)
    private fun cand(km: Double, detourPct: Double = 0.0, detourMin: Double = 0.0, t: DoubleArray = table) = StopPlanner.Candidate(km, detourPct, detourMin, t)

    @Test fun noStopWhenItReaches() {
        val (b, u) = route(300, 0.2)                                   // 60 %
        val out = StopPlanner.plan(StopPlanner.Input(b, u, 90.0, 15.0, 10.0, listOf(cand(150.0))))
        assertTrue(out.feasible); assertTrue(out.stops.isEmpty())
        assertEquals(30.0, out.arrivalPct, 1e-9)
    }

    @Test fun oneStopChargesOnlyWhatItNeeds() {
        val (b, u) = route(600, 0.2)                                   // 120 % in all
        val out = StopPlanner.plan(StopPlanner.Input(b, u, 90.0, 15.0, 10.0, listOf(cand(150.0), cand(300.0), cand(450.0))))
        assertTrue(out.feasible)
        assertEquals(1, out.stops.size)
        val s = out.stops[0]
        val km = listOf(150.0, 300.0, 450.0)[s.candidate]
        // Leaves with just enough for the rest plus the reserve (whole percent, rounded the safe way).
        val need = (600 - km) * 0.2 + 15.0
        assertTrue("departs ${s.departPct} for need $need", s.departPct >= need && s.departPct <= need + 1.0)
        assertTrue(out.arrivalPct >= 15.0)
        assertTrue(s.arrivePct >= 10)
        assertEquals(table[s.departPct] - table[s.arrivePct], s.minutes, 1e-9)
        assertEquals(s.minutes, out.chargeMinutes, 1e-9)
        // Charging is fastest low down: the stop should be the latest one that is still reachable (450 km is not: 90 % covers 400 km).
        assertEquals(300.0, km, 1e-9)
    }

    @Test fun twoStops() {
        val (b, u) = route(900, 0.22)                                  // 198 %
        val cands = (1..8).map { cand(it * 100.0) }
        val out = StopPlanner.plan(StopPlanner.Input(b, u, 80.0, 15.0, 10.0, cands))
        assertTrue(out.feasible)
        // 133 % to add: two stops at least; a third short one can be quicker (charging is fastest when low).
        assertTrue("${out.stops.size} stops", out.stops.size in 2..3)
        var soc = 80.0; var at = 0.0
        for (s in out.stops) {
            val km = cands[s.candidate].kmAlong
            val arrive = soc - (km - at) * 0.22
            assertTrue("arrive $arrive", arrive >= 10.0 - 1e-9)
            assertTrue(s.arrivePct <= arrive + 1e-9)
            soc = s.departPct.toDouble(); at = km
        }
        assertTrue(soc - (900 - at) * 0.22 >= 15.0 - 1e-9)
    }

    @Test fun detourCostsAreCounted() {
        val (b, u) = route(500, 0.2)
        // Two chargers at the same km: the one right on the road wins over one 10 minutes away.
        val out = StopPlanner.plan(StopPlanner.Input(b, u, 70.0, 15.0, 10.0, listOf(cand(250.0, 2.0, 10.0), cand(250.0))))
        assertTrue(out.feasible)
        assertEquals(1, out.stops[0].candidate)
        assertEquals(0.0, out.detourMinutes, 1e-9)
    }

    @Test fun unreachable() {
        val (b, u) = route(800, 0.25)
        val out = StopPlanner.plan(StopPlanner.Input(b, u, 50.0, 15.0, 10.0, emptyList()))
        assertFalse(out.feasible)
        assertEquals(140.0, out.gapAtKm!!, 0.5)                        // (50 - 15) / 0.25
    }

    @Test fun gapWithNoCharger() {
        val (b, u) = route(1000, 0.2)
        // Chargers only at 100 and 200, then nothing until 900: from 200 km at 100 % the car gets 425 km further.
        val out = StopPlanner.plan(StopPlanner.Input(b, u, 90.0, 15.0, 10.0, listOf(cand(100.0), cand(200.0), cand(900.0))))
        assertFalse(out.feasible)
        assertNotNull(out.gapAtKm)
        assertEquals(625.0, out.gapAtKm!!, 1.0)
    }

    @Test fun pctHelpers() {
        val (b, u) = route(10, 1.0)
        assertEquals(2.5, StopPlanner.pctAt(b, u, 2.5), 1e-9)
        assertEquals(10.0, StopPlanner.pctAt(b, u, 50.0), 1e-9)
        assertEquals(7.25, StopPlanner.kmAtPct(b, u, 7.25), 1e-9)
        assertEquals(10.0, StopPlanner.kmAtPct(b, u, 99.0), 1e-9)
    }

    @Test fun aLongDescentAfterAFullChargeNeverGoesOver100() {
        // charger 2 is down the pass from charger 1: driving there puts 3 % back into the battery
        val b = doubleArrayOf(0.0, 100.0, 120.0, 500.0); val u = doubleArrayOf(0.0, 60.0, 57.0, 140.0)
        val out = StopPlanner.plan(StopPlanner.Input(b, u, 90.0, 15.0, 10.0, listOf(cand(100.0), cand(120.0))))
        assertTrue(out.feasible)
        assertTrue(out.stops.isNotEmpty())
        assertTrue(out.stops.all { it.arrivePct in 0..100 && it.departPct in 0..100 })
        assertTrue(out.arrivalPct >= 15.0)
    }
}
