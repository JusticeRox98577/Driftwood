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

    @Test fun keys() {
        assertEquals("addr:Home", ReverseAuto.key("Home"))
        assertEquals("addr:", ReverseAuto.key(null))
    }
}
