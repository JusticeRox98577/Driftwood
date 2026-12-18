package org.oceanlive.nova.icc

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Launches of Driftwood's own screen within half a second are coalesced (NovaLaunch.kt). */
class NovaLaunchTest {
    @Test fun aBurstIsOneLaunch() {
        val d = LaunchDebounce(500)
        assertTrue(d.allow(10_000))
        assertFalse(d.allow(10_000))
        assertFalse(d.allow(10_200))
        assertFalse(d.allow(10_499))
        assertTrue(d.allow(10_500))
        assertFalse(d.allow(10_900))
    }

    @Test fun theFirstLaunchAlwaysGoes() {
        assertTrue(LaunchDebounce(500).allow(0))
        assertTrue(LaunchDebounce(500).allow(Long.MAX_VALUE))
    }

    @Test fun aClockGoingBackDoesNotBlockForever() {
        val d = LaunchDebounce(500)
        assertTrue(d.allow(1_000_000))
        assertTrue(d.allow(5))            // a reboot: a new clock
        assertFalse(d.allow(100))
    }
}
