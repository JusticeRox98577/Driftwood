package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Test

class WayOnlineTest {
    @Test fun onlineThroughTheCar() {
        assertEquals(true, WayOnline.throughCar(there = true, wifi = false, works = true))
        assertEquals(false, WayOnline.throughCar(there = true, wifi = true, works = true))
        assertEquals(false, WayOnline.throughCar(there = true, wifi = false, works = false))
        assertEquals(false, WayOnline.throughCar(there = false, wifi = false, works = false))
    }

    @Test fun theNetworksNameFirst() {
        assertEquals("Connected to Home", WayOnline.words("Home", true, "Not connected") { "Connected to $it" })
        assertEquals("Online through the car", WayOnline.words(null, true, "Not connected"))
        assertEquals("Not connected", WayOnline.words(null, false, "Not connected"))
    }
}
