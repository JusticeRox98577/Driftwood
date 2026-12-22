package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AdbBridgeTest {
    @Test fun readsTheAddressTheOwnerTyped() {
        assertEquals("192.168.1.20" to 7000, AdbBridge.parse(" 192.168.1.20 "))
        assertEquals("192.168.1.20" to 7100, AdbBridge.parse("192.168.1.20:7100"))
        assertEquals("my-mac.local" to 7000, AdbBridge.parse("my-mac.local"))
        assertNull(AdbBridge.parse(""))
        assertNull(AdbBridge.parse("192.168.1.20:0"))
        assertNull(AdbBridge.parse("192.168.1.20:99999"))
        assertNull(AdbBridge.parse("http://x"))
        assertNull(AdbBridge.parse("a b"))
    }

    @Test fun endsByTheTimeSavedWhenItWasSwitchedOn() {
        val t = 1_800_000_000_000L
        assertEquals(AdbBridge.MAX_ON_MS, AdbBridge.leftMs(t + AdbBridge.MAX_ON_MS, t))
        assertEquals(5_000L, AdbBridge.leftMs(t + 5_000, t))                       // also after a restart of the car
        assertEquals(0L, AdbBridge.leftMs(t, t))
        assertEquals(0L, AdbBridge.leftMs(0, t))                                   // never saved
        assertEquals(0L, AdbBridge.leftMs(t + AdbBridge.MAX_ON_MS + 60_000, t))    // the clock was set back since
        // remote diagnostics: the same rule; its commands only while they are fresh by the server's clock
        assertEquals(0L, RemoteDiag.leftMs(0, t))
        assertEquals(60_000L, RemoteDiag.leftMs(t + 60_000, t))
        assertEquals(true, RemoteDiag.fresh("$t", t + 60_000))
        assertEquals(false, RemoteDiag.fresh("$t", t + 3_600_000))
        assertEquals(false, RemoteDiag.fresh("$t", t - 3_600_000))
        assertEquals(false, RemoteDiag.fresh("x", t))
    }

    @Test fun aShortOrSilentLinkCountsAsAFailure() {
        assertEquals(true, AdbBridge.linkWorked(joined = true, ms = AdbBridge.SHORT_LINK_MS))
        assertEquals(false, AdbBridge.linkWorked(joined = true, ms = 500))
        assertEquals(false, AdbBridge.linkWorked(joined = false, ms = 60_000))
    }

    @Test fun waitsLongerAfterEachFailureUpToAMinute() {
        assertEquals(2000L, AdbBridge.backoffMs(0))
        assertEquals(4000L, AdbBridge.backoffMs(1))
        assertEquals(60_000L, AdbBridge.backoffMs(9))
    }

    @Test fun aSwitchOnEndsByItself() {
        val now = 1_800_000_000_000L
        assertEquals(60_000L, AdbBridge.leftMs(now + 60_000, now))
        assertEquals(0L, AdbBridge.leftMs(now, now))
        assertEquals(0L, AdbBridge.leftMs(0, now))                                // switched on in an older version: no end saved, so off
        assertEquals(0L, AdbBridge.leftMs(now + 60_000, now - 400L * 86_400_000)) // the clock was set back a year
    }
}
