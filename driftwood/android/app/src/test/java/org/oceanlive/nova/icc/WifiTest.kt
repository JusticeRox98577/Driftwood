package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Test

class WifiTest {
    @Test fun readsSecurity() {
        assertEquals(Wifi.Security.WPA, Wifi.security("[WPA2-PSK-CCMP][ESS]"))
        assertEquals(Wifi.Security.WPA, Wifi.security("[RSN-SAE-CCMP][ESS]"))
        assertEquals(Wifi.Security.WEP, Wifi.security("[WEP][ESS]"))
        assertEquals(Wifi.Security.OPEN, Wifi.security("[ESS]"))
        assertEquals(Wifi.Security.OPEN, Wifi.security(null))
    }

    @Test fun quotesNames() {
        assertEquals("\"Phone hotspot\"", Wifi.quote("Phone hotspot"))
        assertEquals("Phone hotspot", Wifi.unquote("\"Phone hotspot\""))
    }

    @Test fun anOpenCopyOfAProtectedNetworkIsAnotherNetwork() {
        val home = Wifi.Network("Home", Wifi.Security.WPA, 2)
        val copy = Wifi.Network("Home", Wifi.Security.OPEN, 4)
        val list = Wifi.distinct(listOf(home, copy, home.copy(level = 3), Wifi.Network("Cafe", Wifi.Security.OPEN, 1)))
        assertEquals(listOf(copy, home.copy(level = 3), Wifi.Network("Cafe", Wifi.Security.OPEN, 1)), list)
        assertEquals(true, Wifi.openTwin(copy, listOf("Home" to Wifi.Security.WPA)))
        assertEquals(false, Wifi.openTwin(copy, listOf("Home" to Wifi.Security.OPEN, "Other" to Wifi.Security.WPA)))
        assertEquals(false, Wifi.openTwin(home, listOf("Home" to Wifi.Security.WPA)))
    }
}
