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

    private val wifi = "100 192.0.2.10"
    private val modem = "101 198.51.100.7"

    @Test fun connectsOnceTheNetworkIsTheSameForAWhile() {
        val s = ReverseAuto.Settle()
        assertEquals(5_000, s.waitMs(ReverseAuto.Net("wifi:Home", wifi, false), 1_000))
        assertEquals(2_000, s.waitMs(ReverseAuto.Net("wifi:Home", wifi, false), 4_000))
        assertEquals(5_000, s.waitMs(ReverseAuto.Net("wifi:Home", "100 192.0.2.11", false), 5_000))   // another address: again
        assertEquals(0, s.waitMs(ReverseAuto.Net("wifi:Home", "100 192.0.2.11", false), 10_000))
        assertEquals(0, s.waitMs(ReverseAuto.Net("wifi:Home", "100 192.0.2.11", false), 900_000))
    }

    /** What the screen does after a start: its Wi-Fi first, the modem once that is online, then the Wi-Fi goes. */
    @Test fun aStartConnectsOnceOverTheNetworkThatStays() {
        val s = ReverseAuto.Settle()
        assertEquals(75_000, s.waitMs(ReverseAuto.Net("wifi:Home", wifi, true), 0))
        assertEquals(35_000, s.waitMs(ReverseAuto.Net("wifi:Home", wifi, true), 40_000))
        assertEquals(34_000, s.waitMs(ReverseAuto.Net("wifi:Home", modem, true), 41_000))
        assertEquals(0, s.waitMs(ReverseAuto.Net(null, modem, false), 70_000))                        // the Wi-Fi went: at once
    }

    @Test fun aModemThatNeverGetsOnlineHoldsItUpOnlySoLong() {
        val s = ReverseAuto.Settle()
        s.waitMs(ReverseAuto.Net("wifi:Home", wifi, true), 0)
        assertEquals(0, s.waitMs(ReverseAuto.Net("wifi:Home", wifi, true), 75_000))
        assertEquals(5_000, s.waitMs(ReverseAuto.Net(null, modem, false), 80_000))                    // a change later on
    }

    @Test fun whatIsAboutToChange() {
        assertEquals(true, ReverseAuto.changing(overWifi = true, here = "wifi:Home", wired = true))
        assertEquals(true, ReverseAuto.changing(overWifi = true, here = null, wired = false))         // its name comes
        assertEquals(false, ReverseAuto.changing(overWifi = true, here = "wifi:Home", wired = false))
        assertEquals(true, ReverseAuto.changing(overWifi = false, here = "wifi:Home", wired = true))
        assertEquals(false, ReverseAuto.changing(overWifi = false, here = null, wired = true))
    }

    @Test fun dialsAgainOnlyWhereSomethingChanged() {
        assertEquals(true, ReverseAuto.stays(true, "192.0.2.10:443", "192.0.2.10:443", wifi, wifi))
        assertEquals(false, ReverseAuto.stays(true, "192.0.2.10:443", "192.0.2.10:443", wifi, modem))
        assertEquals(false, ReverseAuto.stays(true, "192.0.2.10:443", "192.0.2.20:443", wifi, wifi))
        assertEquals(true, ReverseAuto.stays(false, "192.0.2.30:443", "192.0.2.10:443", null, wifi))  // the owner's own
    }
}
