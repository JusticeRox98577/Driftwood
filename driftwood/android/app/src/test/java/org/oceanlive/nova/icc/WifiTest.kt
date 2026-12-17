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
}
