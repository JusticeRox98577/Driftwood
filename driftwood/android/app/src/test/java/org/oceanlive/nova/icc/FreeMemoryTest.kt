package org.oceanlive.nova.icc

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeMemoryTest {
    @Test fun onlyThirdPartyAppsNeverKillAll() {
        val c = Grants.freeMemoryCommand("org.oceanlive.nova")
        assertTrue(c.contains("pm list packages -3"))
        assertTrue(c.contains("am kill \"\$p\""))
        assertTrue(c.contains("org.oceanlive.nova"))
        assertTrue(c.contains("com.reecedunn.espeak"))
        assertFalse(c.contains("kill-all"))
    }

    @Test fun onceperCarStartAndOnlyInPark() {
        val boot = 1_000_000_000L
        assertTrue(Grants.shouldFreeMemory(parked = true, lastBoot = 0, boot = boot))
        assertFalse(Grants.shouldFreeMemory(parked = true, lastBoot = boot + 3_000, boot = boot))   // same start
        assertFalse(Grants.shouldFreeMemory(parked = false, lastBoot = 0, boot = boot))             // never while driving
    }
}
