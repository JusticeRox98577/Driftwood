package org.oceanlive.nova.copilot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.oceanlive.nova.car.Trip

class CopilotCarAndroidTest {
    private fun trip(ageDays: Int, km: Double, kwh: Double): Trip {
        val start = 1_800_000_000_000L - ageDays * 86_400_000L
        return Trip(start, start + 3_600_000, km, true, kwh, 0.0)
    }

    @Test fun recentAverageIsOfTheNewestTrips() {
        // newest first, as TripLog keeps them: ten at 200 Wh/km, then older ones at 300
        val trips = (0 until 10).map { trip(it, 50.0, 10.0) } + (10 until 30).map { trip(it, 50.0, 15.0) }
        assertEquals(200.0, CopilotCarAndroid.recentWhPerKm(trips)!!, 1e-9)
        // a trip without a power reading doesn't count
        assertEquals(200.0, CopilotCarAndroid.recentWhPerKm(listOf(trip(0, 50.0, 0.0)) + trips)!!, 1e-9)
        assertNull(CopilotCarAndroid.recentWhPerKm(emptyList()))
        assertNull(CopilotCarAndroid.recentWhPerKm(listOf(trip(0, 50.0, 0.0))))
    }
}
