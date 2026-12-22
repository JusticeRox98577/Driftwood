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

    @Test fun theAppsStartedWithTheCarStayOpen() {
        val c = Grants.freeMemoryCommand("org.oceanlive.nova", setOf("com.example.radio", "x; rm -rf /"))
        assertTrue(c.contains("|com.example.radio)"))
        assertFalse(c.contains("rm -rf"))                                          // only a package name gets into a shell command
    }

    @Test fun onceperCarStartAndOnlyInPark() {
        assertTrue(Grants.shouldFreeMemory(parked = true, lastBoot = null, boot = "b"))
        assertTrue(Grants.shouldFreeMemory(parked = true, lastBoot = "a", boot = "b"))
        assertFalse(Grants.shouldFreeMemory(parked = true, lastBoot = "b", boot = "b"))             // same start
        assertFalse(Grants.shouldFreeMemory(parked = false, lastBoot = null, boot = "b"))           // never while driving
    }

    @Test fun theMicrophoneAndCallsAreNotAmongTheAutomaticGrants() {
        val all = Grants.commands("p")
        assertTrue(all.containsAll(Grants.carDataCommands("p")))
        assertTrue(all.none { "RECORD_AUDIO" in it || "READ_PHONE_STATE" in it })
        // what an update puts back by itself is only what the car's data needs
        assertTrue(Grants.carDataCommands("p").none { "LOCATION" in it || "notification" in it || "USAGE" in it })
    }
}
