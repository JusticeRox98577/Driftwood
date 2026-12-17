package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarDataProviderTest {
    private val pin = CoastPlayInstall.MAINTAINER_CERT

    @Test fun onlyMaintainerSignedCoastPlayMayRead() {
        assertTrue(CarDataProvider.allowedOf(listOf("com.coastplay")) { listOf(pin) })
        assertFalse(CarDataProvider.allowedOf(listOf("com.coastplay")) { listOf("00".repeat(32)) })
        assertFalse(CarDataProvider.allowedOf(listOf("com.evil")) { listOf(pin) })
        assertFalse(CarDataProvider.allowedOf(emptyList()) { listOf(pin) })
        assertFalse(CarDataProvider.allowedOf(listOf("com.coastplay")) { listOf(pin, pin) })
    }

    @Test fun rowsHoldKnownKeysAgeAndDemo() {
        val r = CarDataProvider.rows(mapOf("soc" to 80.0, "range_km" to 300.0, "secret" to 1.0, "power_kw" to Double.NaN), 1000, 1500, false).toMap()
        assertEquals(80.0, r["soc"]!!, 0.0)
        assertEquals(300.0, r["range_km"]!!, 0.0)
        assertFalse("secret" in r)
        assertFalse("power_kw" in r)
        assertEquals(500.0, r["age_ms"]!!, 0.0)
        assertEquals(0.0, r["demo"]!!, 0.0)
        assertEquals(-1.0, CarDataProvider.rows(emptyMap(), 0, 1500, true).toMap()["age_ms"]!!, 0.0)
    }
}
