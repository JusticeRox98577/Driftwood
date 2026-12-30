package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReverseAutoTest {
    @Test fun parse() {
        assertEquals("192.0.2.10" to 443, ReverseAuto.parse("192.0.2.10:443"))
        assertEquals("pc.local" to 7001, ReverseAuto.parse(" pc.local "))
        assertNull(ReverseAuto.parse(""))
        assertNull(ReverseAuto.parse("host:abc"))
        assertNull(ReverseAuto.parse(":443"))
        assertNull(ReverseAuto.parse("host:70000"))
    }

    @Test fun runsOnlyOnTheNetworkItWasStartedOn() {
        assertEquals(true, ReverseAuto.mayRun("wifi:Home", "wifi:Home"))
        assertEquals(false, ReverseAuto.mayRun("wifi:Home", "wifi:Cafe"))
        assertEquals(false, ReverseAuto.mayRun("wifi:Home", null))
        assertEquals(true, ReverseAuto.mayRun(null, null))                         // a phone's own network, still on it
    }

    @Test fun connectsByItselfWhereAnAddressWorked() {
        val saved = mapOf("Home" to "192.0.2.10:443")
        assertEquals("192.0.2.10:443", ReverseAuto.choose("Home", "Home", saved::get, "192.0.2.20:443"))
        // CarPlay's hotspot took the ICC off its Wi-Fi: the last address that worked, through the car's modem
        assertEquals("192.0.2.20:443", ReverseAuto.choose(null, null, saved::get, "192.0.2.20:443"))
        assertNull(ReverseAuto.choose(null, null, saved::get, null))
        // never on another Wi-Fi, nor on one whose name is hidden
        assertNull(ReverseAuto.choose("Cafe", "Cafe", saved::get, "192.0.2.20:443"))
        assertNull(ReverseAuto.choose(null, "id:3", saved::get, "192.0.2.20:443"))
    }

    @Test fun keys() {
        assertEquals("addr:Home", ReverseAuto.key("Home"))
        assertEquals("addr:", ReverseAuto.key(null))
    }

    @Test fun theBoxShowsTheAddressThatWorkedThenTheTypedOne() {
        assertEquals("192.0.2.20:443", ReverseAuto.shown("192.0.2.20:443", "192.0.2.30:443", "192.0.2.10:443"))
        assertEquals("192.0.2.30:443", ReverseAuto.shown(null, "192.0.2.30:443", "192.0.2.10:443"))
        assertEquals("192.0.2.10:443", ReverseAuto.shown(null, "", "192.0.2.10:443"))
        assertEquals("192.0.2.10:443", ReverseAuto.shown(null, null, "192.0.2.10:443"))
    }
}
