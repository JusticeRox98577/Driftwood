package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test fun waitsLongerAfterEachFailureUpToAMinute() {
        assertEquals(2000L, AdbBridge.backoffMs(0))
        assertEquals(4000L, AdbBridge.backoffMs(1))
        assertEquals(60_000L, AdbBridge.backoffMs(9))
    }

    @Test fun aLinkFromAnOlderVersionGetsTwoHoursFromTheUpdate() {
        val now = 1_800_000_000_000L
        assertEquals(now + AdbBridge.MAX_ON_MS, AdbBridge.endsAt(0, now))      // no end saved: not over at once
        assertFalse(AdbBridge.over(now, AdbBridge.endsAt(0, now)))
        assertEquals(now - 5, AdbBridge.endsAt(now - 5, now))                  // a saved end stays, also after a restart
    }

    @Test fun aSwitchOnEndsByItself() {
        val now = 1_800_000_000_000L
        assertFalse(AdbBridge.over(now, now + 60_000))
        assertTrue(AdbBridge.over(now, now))
        assertTrue(AdbBridge.over(now, 0))
        assertTrue(AdbBridge.over(now - 400L * 86_400_000, now + 60_000))     // the clock was set back a year
    }
}
