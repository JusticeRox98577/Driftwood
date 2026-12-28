package org.oceanlive.nova.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.ChargeSession
import org.oceanlive.nova.charge.Charger
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.charge.Plug

class OceanNetworkTest {
    private val here = LatLon(47.0, -122.0)
    // 0.001 degrees of latitude is about 111 m
    private fun charger(id: String, north: Double, kw: Double = 150.0, plug: Plug = Plug.CCS, access: String? = null) =
        Charger(id, here.lat + north, here.lon, "C", maxKw = kw, plugs = listOf(plug), access = access)
    private fun session(peak: Double = 140.0, kwh: Double = 40.2, unseen: Boolean = false) =
        ChargeSession(1_000_000L, 1_000_000L + 31 * 60_000L, kwh, socStart = 20.0, socEnd = 60.0, peakKw = peak, unseen = unseen)

    @Test fun theServersNames() {
        assertEquals("node/12", NetworkRules.serverId("osm:node/12"))
        assertEquals("ocm/34", NetworkRules.serverId("ocm:34"))
        for (bad in listOf("node/12", "osm:home", "ocm:", "ocm:x1", "")) assertNull(NetworkRules.serverId(bad))
    }

    @Test fun oneCarHasAnotherNameAtEveryCharger() {
        val a = NetworkRules.who("s", "node/1")
        assertEquals(32, a.length)
        assertTrue(a.all { it in "0123456789abcdef" })
        assertEquals(a, NetworkRules.who("s", "node/1"))
        assertNotEquals(a, NetworkRules.who("s", "node/2"))
        assertNotEquals(a, NetworkRules.who("t", "node/1"))
    }

    @Test fun findsThePublicFastChargerTheCarStandsAt() {
        assertEquals("osm:node/1", NetworkRules.chargerAt(here, listOf(charger("osm:node/2", 0.0009), charger("osm:node/1", 0.0002)))?.id)
    }

    @Test fun sharesNothingWhenItCouldBeAnotherOneOrNoneOrPrivate() {
        assertNull(NetworkRules.chargerAt(here, emptyList()))
        assertNull(NetworkRules.chargerAt(here, listOf(charger("osm:node/1", 0.003))))
        assertNull(NetworkRules.chargerAt(here, listOf(charger("osm:node/1", 0.0002), charger("osm:node/2", 0.0003))))
        assertNull(NetworkRules.chargerAt(here, listOf(charger("osm:node/1", 0.0002, access = "private"))))
        assertNull(NetworkRules.chargerAt(here, listOf(charger("osm:node/1", 0.0002, kw = 11.0, plug = Plug.TYPE2))))
    }

    @Test fun aChargeAtHomeIsNeverShared() {
        assertTrue(NetworkRules.tellable(session()))
        assertFalse(NetworkRules.tellable(session(peak = 11.0)))
        assertFalse(NetworkRules.tellable(session(unseen = true)))
        assertFalse(NetworkRules.tellable(session(kwh = 0.2)))
    }

    @Test fun aReportHoldsNothingButWhatThePageSays() {
        val r = NetworkRules.report("node/1", "secret", session())
        assertEquals(setOf("charger", "who", "worked", "peakKw", "kwh", "minutes"), r.keys().asSequence().toSet())
        assertEquals(140, r.getInt("peakKw")); assertEquals(40, r.getInt("kwh")); assertEquals(31, r.getInt("minutes"))
        assertFalse("secret" in r.toString())
        assertEquals(setOf("charger", "who", "worked"), NetworkRules.report("node/1", "secret", null).keys().asSequence().toSet())
    }

    @Test fun readsAndSaysTheResults() {
        val got = NetworkRules.results("""{"chargers":{"node/1":{"cars":4,"visits":9,"worked":8,"kw":118,"daysAgo":1,"lastWorked":true},
            "node/2":{"cars":1,"visits":1,"worked":0,"kw":null,"daysAgo":0,"lastWorked":false}}}""")
        assertEquals("Worked 8 of 9 times for 4 Oceans, about 118 kW at best. Worked yesterday", NetworkRules.words(got.getValue("node/1")))
        assertEquals("Didn't work for 1 Ocean, last tried today", NetworkRules.words(got.getValue("node/2")))
        assertEquals("Worked for 2 Oceans, about 90 kW at best, last 70 days ago".replace("70 days", "2 months"),
            NetworkRules.words(ChargerResult(2, 3, 3, 90, 70, true)))
        assertFalse(NetworkRules.doubtful(got.getValue("node/1")))
        assertTrue(NetworkRules.doubtful(got.getValue("node/2")))
        assertEquals(emptyMap<String, ChargerResult>(), NetworkRules.results("{}"))
    }
}
