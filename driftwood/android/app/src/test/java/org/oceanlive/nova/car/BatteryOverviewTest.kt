package org.oceanlive.nova.car

import org.junit.Assert.*
import org.junit.Test

class BatteryOverviewTest {
    private val sample = ChargeSession(1, 2000, 20.0, socStart = 35.0, socEnd = 55.0)
    @Test fun excludesCircularPartialAndInvalidSamples() {
        val invalid = listOf(sample.copy(unseen = true), sample.copy(estimated = true),
            sample.copy(socStart = null), sample.copy(socStart = 35.1), sample.copy(socEnd = 101.0),
            sample.copy(addedKwh = 1.0), sample.copy(addedKwh = Double.NaN), sample.copy(addedKwh = 30.0))
        assertNull(capacityEstimate(invalid + sample, 106.5))
        val estimate = capacityEstimate(invalid + sample + sample.copy(addedKwh = 19.0), 106.5)!!
        assertEquals(2, estimate.samples)
        assertEquals(100.0, estimate.usable, .001)
        assertEquals(93.8967, estimate.percent, .001)
    }
    @Test fun usesConfiguredBatteryAndMedian() {
        val charges = listOf(14.0, 20.0, 13.0).map { sample.copy(addedKwh = it) }
        assertEquals(93.3333, capacityEstimate(charges, 75.0)!!.percent, .001)
        assertNull(capacityEstimate(charges, 0.0))
    }
    @Test fun overnightCountsBothDaysButNeverCountsGaps() {
        val day = 86400000L
        val parking = listOf(ParkObservation(day + 5000, 60000, .1), ParkObservation(7 * day, 60000, .2))
        assertEquals(3, observedDays(parking, java.time.ZoneOffset.UTC))
    }
    @Test fun parkingPersistsWithoutJoiningGapsOrWritingEveryTick() {
        val p = ParkLog()
        p.update(60001, 60000, .001)
        assertEquals(60.0, p.observations().single().watts, .001)
        assertNotNull(p.checkpoint())
        p.update(62001, 62000, .0011)
        assertNull(p.checkpoint())
        p.update(80000, 0, 0.0)
        val q = ParkLog()
        q.restore("broken;1,60000,NaN;" + p.checkpoint())
        q.update(200000, 60000, .002)
        assertEquals(listOf(60000L, 62000L), q.observations().map { it.ms })
    }
}
