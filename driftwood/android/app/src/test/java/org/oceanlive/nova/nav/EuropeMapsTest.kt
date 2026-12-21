package org.oceanlive.nova.nav

import org.junit.Assert.assertEquals
import org.junit.Test
import org.oceanlive.nova.cluster.Units

/** Driving in Europe: units by the device's country, and the map style list told where the car is (whole degrees). */
class EuropeMapsTest {
    @Test fun unitsFollowTheCountryUntilChosen() {
        assertEquals(Units.KM, Units.defaultFor("DE"))
        assertEquals(Units.KM, Units.defaultFor("fr"))
        assertEquals(Units.KM, Units.defaultFor("IE"))
        assertEquals(Units.KM, Units.defaultFor("CA"))
        assertEquals(Units.MI, Units.defaultFor("US"))
        assertEquals(Units.MI, Units.defaultFor("GB"))
        assertEquals(Units.MI, Units.defaultFor(""))
        assertEquals(Units.MI, Units.defaultFor(null))
    }

    @Test fun styleListSaysWhereTheCarIsCoarsely() {
        assertEquals("?near=53,13", NavApi.nearQuery(52.52, 13.40))
        assertEquals("?near=41,-74", NavApi.nearQuery(40.71, -74.01))
        assertEquals("", NavApi.nearQuery(null, 13.0))
        assertEquals("", NavApi.nearQuery(Double.NaN, 13.0))
        assertEquals("", NavApi.nearQuery(95.0, 13.0))
    }
}
