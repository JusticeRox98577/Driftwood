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

    @Test fun waitsLongerAfterEachFailureUpToAMinute() {
        assertEquals(2000L, AdbBridge.backoffMs(0))
        assertEquals(4000L, AdbBridge.backoffMs(1))
        assertEquals(60_000L, AdbBridge.backoffMs(9))
    }
}
