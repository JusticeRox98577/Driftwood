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

    /** The car's shell: start takes the kind, nobody to tell, no page of a provider's, and who asks; stop the kind and who asks. */
    @Test fun theHotspotsSwitch() {
        assertEquals("service call connectivity 24 i32 0 i32 0 i32 0 s16 com.android.shell 2>&1", Wifi.hotspotCommand(true, 24))
        assertEquals("service call connectivity 25 i32 0 s16 com.android.shell 2>&1", Wifi.hotspotCommand(false, 25))
        for (yes in listOf("Result: Parcel(00000000    '....')", "Result: Parcel(\n  0x00000000: 00000000 00000000 '........')")) assertEquals(yes, true, Wifi.hotspotTaken(yes))
        for (no in listOf("Result: Parcel(\n  0x00000000: ffffffff 0000003d 006f0063 '....=...c.o.')", "Result: Parcel(fffffffc ffffffff    '........')",
            "service: Service connectivity does not exist", "")) assertEquals(no, false, Wifi.hotspotTaken(no))
    }

    @Test fun whileTheHotspotIsOnWifiSaysSo() { assertEquals("Hotspot on", Wifi.offWords(true)); assertEquals("Off", Wifi.offWords(false)) }
}
