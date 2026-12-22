package org.oceanlive.nova.nav.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class MapRetryTest {
    @Test fun waitsLongerAfterEachTry() {
        assertEquals(listOf(10_000L, 20_000L, 40_000L, 80_000L, 160_000L, 300_000L, 300_000L), (0..6).map { MapRetry.waitMs(it) })
        assertEquals(300_000L, MapRetry.waitMs(Int.MAX_VALUE))
    }
}
