package org.oceanlive.nova.ui

import org.oceanlive.nova.nav.CoastRoute
import org.oceanlive.nova.cluster.Units
import org.junit.Assert.assertEquals
import org.junit.Test

class OceanClusterLabTest {
    @Test fun routeTotalsAreNotTurnDistances() {
        val route = CoastRoute("Pier", "Main St", 1609, 121, false, false)
        assertEquals("1.0 mi left" to "Main St", route.labSummary(Units.MI))
        assertEquals("1.6 km to stop", route.copy(stop=true).labSummary(Units.KM).first)
        assertEquals("3 min left" to "Pier", route.copy(remainingMeters=null,currentRoad=null).labSummary(Units.MI))
        assertEquals("Rerouting" to "CoastPlay", route.copy(recalculating=true).labSummary(Units.MI))
    }
}
