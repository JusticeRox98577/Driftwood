package org.oceanlive.nova.charge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.ui.ChargerText
import java.io.File
import java.nio.file.Files

class ChargersTest {
    /** A trimmed real-world Overpass reply (out center tags): a node, a way with a centre, a sparse node, a bad one. */
    private val sample = """
    {
      "version": 0.6,
      "generator": "Overpass API 0.7.62.1 084b4234",
      "osm3s": { "timestamp_osm_base": "2026-12-13T10:21:03Z", "copyright": "The data included in this document is from www.openstreetmap.org. The data is made available under ODbL." },
      "elements": [
        {
          "type": "node", "id": 9012345678, "lat": 52.5205, "lon": 13.4110,
          "tags": {
            "amenity": "charging_station", "name": "IONITY Alexanderplatz", "operator": "IONITY GmbH",
            "capacity": "6", "access": "yes", "fee": "yes", "opening_hours": "24/7",
            "socket:type2_combo": "6", "socket:type2_combo:output": "350 kW",
            "socket:chademo": "1", "socket:chademo:output": "50 kW",
            "addr:street": "Alexanderstraße", "addr:housenumber": "7", "addr:postcode": "10178", "addr:city": "Berlin"
          }
        },
        {
          "type": "way", "id": 123456789,
          "center": { "lat": 52.5300, "lon": 13.4000 },
          "nodes": [1, 2, 3, 4, 1],
          "tags": {
            "amenity": "charging_station", "operator": "Allego", "capacity": "2", "fee": "no",
            "socket:type2": "2", "socket:type2:output": "22 kW", "socket:schuko": "1", "socket:schuko:output": "3,7 kW"
          }
        },
        {
          "type": "node", "id": 42, "lat": 52.5100, "lon": 13.3900,
          "tags": { "amenity": "charging_station", "socket:type2_combo": "1", "socket:chademo": "no" }
        },
        { "type": "node", "id": 43, "tags": { "amenity": "charging_station" } }
      ]
    }
    """.trimIndent()

    private val berlin = LatLon(52.5200, 13.4050)

    @Test fun parsesOverpass() {
        val list = ChargerParse.overpass(sample)
        assertEquals(3, list.size)
        val ionity = list.first { it.id == "osm:node/9012345678" }
        assertEquals("IONITY Alexanderplatz", ionity.name)
        assertEquals("IONITY GmbH", ionity.operator)
        assertEquals(350.0, ionity.maxKw!!, 1e-9)
        assertEquals(listOf(Plug.CCS, Plug.CHADEMO), ionity.plugs)
        assertEquals(6, ionity.capacity)
        assertEquals(true, ionity.fee)
        assertEquals("24/7", ionity.openingHours)
        assertEquals("Alexanderstraße 7, 10178 Berlin", ionity.address)
        assertTrue(ionity.dcFast)

        val way = list.first { it.id == "osm:way/123456789" }
        assertEquals(52.53, way.lat, 1e-9)
        assertEquals("Allego", way.name)          // no name: falls back to the operator
        assertEquals(listOf(Plug.TYPE2), way.plugs) // schuko isn't listed...
        assertEquals(22.0, way.maxKw!!, 1e-9)     // ...but 22 kW is still the max
        assertEquals(false, way.fee)
        assertFalse(way.dcFast)

        val bare = list.first { it.id == "osm:node/42" }
        assertEquals("Charging station", bare.name)
        assertEquals(listOf(Plug.CCS), bare.plugs) // chademo=no is not a plug
        assertNull(bare.maxKw)
        assertTrue(bare.dcFast)                    // no kW, but a DC plug
    }

    @Test fun emptyOrOddReplies() {
        assertTrue(ChargerParse.overpass("""{"elements":[]}""").isEmpty())
        assertTrue(ChargerParse.overpass("""{"remark":"runtime error"}""").isEmpty())
    }

    @Test fun kwExtraction() {
        assertEquals(50.0, ChargerParse.kw("50 kW")!!, 1e-9)
        assertEquals(22.0, ChargerParse.kw("22kW")!!, 1e-9)
        assertEquals(7.4, ChargerParse.kw("7,4 kW")!!, 1e-9)
        assertEquals(150.0, ChargerParse.kw("2x150 kW")!!, 1e-9)
        assertEquals(50.0, ChargerParse.kw("50000 W")!!, 1e-9)
        assertEquals(22.0, ChargerParse.kw("11 kW;22 kW")!!, 1e-9)
        assertEquals(50.0, ChargerParse.kw("22 kW, 50 kW")!!, 1e-9)
        assertEquals(22.0, ChargerParse.kw("7,4 kW, 22 kW")!!, 1e-9)
        assertEquals(150.0, ChargerParse.kw("150")!!, 1e-9)
        assertEquals(11.0, ChargerParse.kw("11000")!!, 1e-9)
        assertNull(ChargerParse.kw(""))
        assertNull(ChargerParse.kw("unknown"))
        assertNull(ChargerParse.kw("0 kW"))
    }

    @Test fun voltsAndAmpsAreNotPower() {
        assertNull(ChargerParse.kw("400 V"))
        assertNull(ChargerParse.kw("32 A"))
        assertNull(ChargerParse.kw("400V 32A"))
        assertNull(ChargerParse.kw("230 V, 16 A"))
        assertEquals(22.0, ChargerParse.kw("400 V 32 A 22 kW")!!, 1e-9)
        assertEquals(22.0, ChargerParse.kw("22 kW (400 V, 32 A)")!!, 1e-9)
        assertNull(ChargerParse.kw("up to 400"))     // a number in a text without a unit says nothing
    }

    @Test fun fixAgeUsesMonotonicClock() {
        assertEquals(90_000L, Chargers.fixAgeMs(100_000_000_000L, 10_000_000_000L))
        assertEquals(0L, Chargers.fixAgeMs(5_000_000L, 5_000_000L))
        assertNull(Chargers.fixAgeMs(5_000_000L, 0L))               // no timestamp
        assertNull(Chargers.fixAgeMs(5_000_000L, 9_000_000_000L))   // from before this boot
    }

    @Test fun plugMapping() {
        assertEquals(Plug.CCS, ChargerParse.plugOfSocket("type2_combo"))
        assertEquals(Plug.CCS, ChargerParse.plugOfSocket("type1_combo"))
        assertEquals(Plug.NACS, ChargerParse.plugOfSocket("nacs"))
        assertEquals(Plug.NACS, ChargerParse.plugOfSocket("tesla_supercharger"))
        assertEquals(Plug.TYPE2, ChargerParse.plugOfSocket("type2_cable"))
        assertEquals(Plug.CHADEMO, ChargerParse.plugOfSocket("chademo"))
        assertNull(ChargerParse.plugOfSocket("schuko"))
        assertEquals(Plug.TESLA_AC, ChargerParse.plugOfSocket("tesla_destination"))   // an AC wall connector
        assertFalse(Plug.TESLA_AC.dc)
        assertEquals(Plug.CCS, ChargerParse.plugOfTitle("CCS (Type 2)"))
        assertEquals(Plug.TYPE2, ChargerParse.plugOfTitle("Type 2 (Socket Only)"))
        assertEquals(Plug.NACS, ChargerParse.plugOfTitle("NACS / Tesla Supercharger"))
        assertEquals(Plug.TYPE1, ChargerParse.plugOfTitle("Type 1 (J1772)"))
    }

    @Test fun sortsByDistance() {
        val sorted = Geo.sortByDistance(ChargerParse.overpass(sample), berlin)
        assertEquals(listOf("osm:node/9012345678", "osm:way/123456789", "osm:node/42"), sorted.map { it.charger.id })
        assertTrue(sorted.zipWithNext().all { (a, b) -> a.km <= b.km })
        assertEquals(0.41, sorted[0].km, 0.02)      // ~410 m east
        assertEquals(82.0, sorted[0].bearing, 3.0)  // east, a little north
    }

    @Test fun distanceAndScale() {
        assertEquals(878.0, Geo.distanceKm(LatLon(52.52, 13.405), LatLon(48.8566, 2.3522)), 5.0)  // Berlin-Paris
        assertEquals(5.0, Geo.niceScale(7.3), 1e-9)
        assertEquals(2.0, Geo.niceScale(2.0), 1e-9)
        assertEquals(0.5, Geo.niceScale(0.8), 1e-9)
        assertEquals(10.0, Geo.niceScale(19.0), 1e-9)
    }

    @Test fun mergesOpenChargeMap() {
        val ocm = ChargerParse.openChargeMap("""
        [
          { "ID": 1001, "NumberOfPoints": 6,
            "AddressInfo": { "Title": "Alexanderplatz", "AddressLine1": "Alexanderstr. 7", "Town": "Berlin", "Postcode": "10178",
                             "Latitude": 52.52052, "Longitude": 13.41102 },
            "OperatorInfo": { "Title": "IONITY" },
            "StatusType": { "Title": "Operational", "IsOperational": true },
            "Connections": [ { "ConnectionType": { "Title": "CCS (Type 2)" }, "PowerKW": 350 } ] },
          { "ID": 1002,
            "AddressInfo": { "Title": "Hotel garage", "Latitude": 52.60, "Longitude": 13.30 },
            "StatusType": { "Title": "Not Operational", "IsOperational": false },
            "Connections": [ { "ConnectionType": { "Title": "Type 2 (Socket Only)" }, "PowerKW": 11 } ] }
        ]
        """.trimIndent())
        assertEquals(2, ocm.size)
        val merged = ChargerParse.merge(ChargerParse.overpass(sample), ocm)
        assertEquals(4, merged.size)
        val ionity = merged.first { it.id == "osm:node/9012345678" }
        assertEquals("Operational", ionity.status)
        assertEquals(true, ionity.operational)
        val hotel = merged.first { it.id == "ocm:1002" }
        assertEquals(false, hotel.operational)
        assertEquals(11.0, hotel.maxKw!!, 1e-9)
        assertEquals(listOf(Plug.TYPE2), hotel.plugs)
    }

    @Test fun cacheExpiry() {
        val day = ChargerCache.DAY
        assertTrue(ChargerCache.fresh(1_000L, 1_000L + day - 1, day))
        assertFalse(ChargerCache.fresh(1_000L, 1_000L + day, day))
        assertFalse(ChargerCache.fresh(10_000L, 5_000L, day))   // saved "in the future": clock jumped, not fresh
    }

    @Test fun cacheRoundTripNearestAndPrune() {
        val dir = Files.createTempDirectory("chargers").toFile()
        try {
            val cache = ChargerCache(dir)
            val k = ChargerCache.key("osm", berlin)
            assertEquals("osm_525_134", k)
            assertEquals("osm_m339_1512", ChargerCache.key("osm", LatLon(-33.87, 151.21)))
            cache.save(k, 5_000L, berlin, 25.0, sample)
            val e = cache.load(k)
            assertNotNull(e)
            assertEquals(5_000L, e!!.savedAt)
            assertEquals(25.0, e.radiusKm, 1e-9)
            assertEquals(3, ChargerParse.overpass(e.body).size)
            // nearest saved area for a spot 5 km away; none within 1 km of Munich
            assertNotNull(cache.nearest(LatLon(52.56, 13.40), 60.0))
            assertNull(cache.nearest(LatLon(48.14, 11.58), 60.0))
            // prune removes what's older than two weeks
            cache.prune(now = 5_000L + 15 * ChargerCache.DAY)
            assertNull(cache.load(k))
        } finally { dir.deleteRecursively() }
    }

    @Test fun cacheKeepsTheSquareNotTheFixAndOfflineSkipsOcmFiles() {
        val dir = Files.createTempDirectory("chargers").toFile()
        try {
            val cache = ChargerCache(dir)
            val here = LatLon(52.52437, 13.41053)
            // an OCM reply (a JSON array) nearer than the OSM one must not be picked for the Overpass fallback
            assertTrue(cache.save(ChargerCache.key("ocm", here), 1_000L, here, 25.0, "[]"))
            val far = LatLon(52.70, 13.40)
            assertTrue(cache.save(ChargerCache.key("osm", far), 1_000L, far, 25.0, sample))
            val hit = cache.nearest(here, 60.0, "osm")
            assertNotNull(hit)
            assertEquals(ChargerCache.key("osm", far), hit!!.first)
            assertEquals(3, ChargerParse.overpassOrNull(hit.second.body)!!.size)
            // the header holds the square's centre, not the car's fix
            val e = cache.header(ChargerCache.key("ocm", here))!!
            assertEquals(52.55, e.lat, 1e-9)
            assertEquals(13.45, e.lon, 1e-9)
            assertEquals("", e.body)
        } finally { dir.deleteRecursively() }
    }

    @Test fun saveNeverThrowsAndLeavesNoTemp() {
        val file = Files.createTempFile("notadir", ".x").toFile()   // a file where the folder should be
        try {
            assertFalse(ChargerCache(File(file, "chargers")).save("osm_1_2", 1L, berlin, 25.0, sample))
        } finally { file.delete() }
    }

    @Test fun overpassErrorRepliesAreNotGood() {
        assertNotNull(ChargerParse.overpassOrNull(sample))
        assertNull(ChargerParse.overpassOrNull("""{"elements":[],"remark":"runtime error: Query timed out in \"query\" at line 1 after 26 seconds."}"""))
        assertNull(ChargerParse.overpassOrNull("<html><body>Too busy</body></html>"))
        assertNull(ChargerParse.overpassOrNull("""{"version":0.6}"""))
        assertEquals(LatLon(52.52, 13.41), ChargerCache.coarse(LatLon(52.52437, 13.41053)))
    }

    @Test fun overpassQueryShape() {
        val q = Chargers.overpassQuery(berlin, 25_000)
        assertTrue(q.startsWith("[out:json]"))
        assertTrue("node[amenity=charging_station](around:25000,52.52000,13.40500)" in q)
        assertTrue("way[amenity=charging_station]" in q)
        assertTrue("out center tags ${Chargers.MAX_RESULTS};" in q)
    }

    private fun site(vararg plugs: Plug, kw: Double? = null, works: Boolean? = null, access: String? = null, id: String = "x") =
        Charger("osm:node/$id", 52.5, 13.4, "Site", plugs = plugs.toList(), maxKw = kw, operational = works, access = access)

    @Test fun acOnlyIsNeverFast() {
        assertFalse(site(Plug.TYPE2, kw = 43.0).dcFast)
        assertFalse(site(Plug.TESLA_AC, kw = 80.0).dcFast)
        assertTrue(site(Plug.CCS, Plug.TYPE2, kw = 43.0).dcFast)
        assertTrue(site(kw = 150.0).dcFast)          // no plugs tagged: the power says it
        assertFalse(site(Plug.CCS, kw = 22.0).dcFast)
    }

    @Test fun picksOnlyWhatTheOceanCanUse() {
        assertTrue(site(Plug.CCS, kw = 150.0).fits(fast = true))
        assertTrue(site(kw = 150.0).fits(fast = true))                            // plugs unknown
        assertFalse(site(Plug.NACS, kw = 250.0).fits(fast = true))
        assertFalse(site(Plug.CHADEMO, kw = 50.0).fits(fast = true))
        assertFalse(site(Plug.CHADEMO, Plug.TYPE2, kw = 50.0).fits(fast = true))
        assertTrue(site(Plug.CHADEMO, Plug.TYPE2, kw = 50.0).fits(fast = false))  // on its AC plug
        assertFalse(site(Plug.CHADEMO, Plug.TYPE2, kw = 50.0).fits(fast = false, minKw = 50.0))
        assertFalse(site(Plug.NACS, kw = 250.0).fits(fast = false))
        assertTrue(site(Plug.TYPE1).fits(fast = false))
        assertTrue(site(Plug.TYPE2, kw = 22.0).fits(fast = false, minKw = 11.0))
        assertFalse(site(Plug.TYPE2, kw = 7.4).fits(fast = false, minKw = 11.0))
        // broken or not for the public
        assertFalse(site(Plug.CCS, kw = 150.0, works = false).fits(fast = true))
        assertTrue(site(Plug.CCS, kw = 150.0, works = true, access = "customers").fits(fast = true))
        for (a in listOf("private", "Private", "no")) assertFalse(a, site(Plug.CCS, kw = 150.0, access = a).fits(fast = true))
    }

    private fun reply(radiusKm: Double, n: Int, from: Int = 0, fast: Boolean = true): Chargers.Fetched {
        val els = (from until from + n).joinToString(",") {
            """{"type":"node","id":${it + 1},"lat":52.5,"lon":13.4,"tags":{"amenity":"charging_station","socket:${if (fast) "type2_combo" else "type2"}":"1"}}"""
        }
        val body = """{"elements":[$els]}"""
        return Chargers.Fetched(body, radiusKm, ChargerParse.overpass(body))
    }

    @Test fun widensWhileThereAreFew() {
        assertEquals(25.0, Chargers.nextRadius(emptyList())!!, 1e-9)
        assertNull(Chargers.nextRadius(listOf(reply(25.0, 40))))
        assertEquals(50.0, Chargers.nextRadius(listOf(reply(25.0, 3)))!!, 1e-9)
        assertEquals(50.0, Chargers.nextRadius(listOf(reply(25.0, 40, fast = false)))!!, 1e-9)   // plenty, but no fast one
        assertEquals(80.0, Chargers.nextRadius(listOf(reply(25.0, 3), reply(50.0, 5)))!!, 1e-9)
        assertNull(Chargers.nextRadius(listOf(reply(25.0, 0), reply(50.0, 0), reply(80.0, 0))))
    }

    @Test fun narrowsWhenAReplyWasCutOff() {
        val full = Chargers.MAX_RESULTS
        assertTrue(reply(25.0, full).cut)
        assertEquals(10.0, Chargers.nextRadius(listOf(reply(25.0, full)))!!, 1e-9)
        assertEquals(5.0, Chargers.nextRadius(listOf(reply(25.0, full), reply(10.0, full)))!!, 1e-9)
        assertNull(Chargers.nextRadius(listOf(reply(25.0, full), reply(10.0, full), reply(5.0, full))))
        assertNull(Chargers.nextRadius(listOf(reply(25.0, full), reply(10.0, 3))))      // that one is complete
        assertNull(Chargers.nextRadius(listOf(reply(25.0, 3), reply(50.0, full))))      // the smaller one was complete

        // the smaller circle's chargers are in the list even when the big reply left them out
        val both = Chargers.joined(listOf(reply(25.0, full), reply(10.0, 300, from = full - 100)))!!
        assertEquals(full + 200, both.list.size)
        assertEquals(10.0, both.radiusKm, 1e-9)
        assertEquals(both.list.map { it.id }, ChargerParse.overpassOrNull(both.body)!!.map { it.id })   // what the cache keeps
        assertEquals(25.0, Chargers.joined(listOf(reply(25.0, 3), reply(50.0, full)))!!.radiusKm, 1e-9)
        assertEquals(50.0, Chargers.joined(listOf(reply(25.0, 3), reply(50.0, 9)))!!.radiusKm, 1e-9)
        assertNull(Chargers.joined(emptyList()))
        // the smaller circle never came: nothing is known to be complete, until the smallest was asked
        assertEquals(0.0, Chargers.joined(listOf(reply(25.0, full)))!!.radiusKm, 1e-9)
        assertEquals(0.0, Chargers.joined(listOf(reply(25.0, full), reply(10.0, full)))!!.radiusKm, 1e-9)
        assertEquals(5.0, Chargers.joined(listOf(reply(25.0, full), reply(10.0, full), reply(5.0, full)))!!.radiusKm, 1e-9)
    }

    @Test fun listIsOutdatedAfterADayOrADrive() {
        val now = 1_800_000_000_000L
        val st = ChargersState(status = ChargersState.Status.READY, here = berlin, radiusKm = 25.0, savedAt = now - 3_600_000)
        val north = { km: Double -> LatLon(berlin.lat + km / 111.2, berlin.lon) }
        assertFalse(st.outdated(berlin, now))
        assertFalse(st.outdated(north(5.0), now))
        assertTrue(st.outdated(north(60.0), now))
        assertTrue(st.outdated(berlin, now + 25 * 3_600_000L))
        // a city's small circle is left sooner
        assertTrue(st.copy(radiusKm = 5.0).outdated(north(4.0), now))
        assertTrue(st.copy(radiusKm = 5.0).partial)
        assertFalse(st.partial)
        // offline with a saved list: trying again on the spot won't help, somewhere else it may
        val off = st.copy(offline = true, savedAt = now - 5 * 86_400_000L)
        assertFalse(off.outdated(berlin, now))
        assertTrue(off.outdated(north(60.0), now))
        assertFalse(ChargersState().outdated(berlin, now))
        // nothing known to be complete (the smaller circles never came): still no new load at every question on the spot
        val none = st.copy(radiusKm = 0.0)
        assertTrue(none.partial)
        assertFalse(none.outdated(north(0.8), now))
        assertTrue(none.outdated(north(3.0), now))
    }

    @Test fun saysHowFarAroundTheCarTheListIsComplete() {
        val st = ChargersState(status = ChargersState.Status.READY, here = berlin, center = LatLon(berlin.lat + 20 / 111.2, berlin.lon), radiusKm = 50.0)
        assertEquals(30.0, st.completeKm(berlin), 0.1)       // the circle's middle is 20 km away
        assertEquals(50.0, st.copy(center = null).completeKm(berlin), 0.1)
        assertEquals(0.0, st.completeKm(LatLon(berlin.lat + 1, berlin.lon)), 1e-9)
        assertEquals(0.0, ChargersState().completeKm(berlin), 1e-9)
        assertFalse(ChargersState().partial)
    }

    @Test fun liveStatusIsOldAfterHalfAnHour() {
        val now = 1_800_000_000_000L
        assertFalse(ChargersState().live)
        assertFalse(ChargersState().statusOld(now))
        val st = ChargersState(liveAt = now)
        assertTrue(st.live)
        assertFalse(st.statusOld(now + 29 * 60_000L))
        assertTrue(st.statusOld(now + 31 * 60_000L))
        assertTrue(st.statusOld(now - 60_000L))              // the clock was set back
    }

    @Test fun oldLiveStatusIsNotShown() {
        val c = site(Plug.CCS, kw = 150.0, works = false).copy(status = "Temporarily Unavailable")
        val old = Chargers.withoutStatus(listOf(c)).single()
        assertNull(old.status)
        assertNull(old.operational)
        assertEquals(c.plugs, old.plugs)
        assertTrue(old.fits(fast = true))
    }

    @Test fun texts() {
        assertEquals("0.4 km", ChargerText.distance(0.41, Units.KM))
        assertEquals("12 km", ChargerText.distance(12.3, Units.KM))
        assertEquals("6.2 mi", ChargerText.distance(10.0, Units.MI))
        assertEquals("350 kW", ChargerText.kw(350.0))
        assertEquals("7.4 kW", ChargerText.kw(7.4))
        assertEquals("– kW", ChargerText.kw(null))
        assertEquals("500 m", ChargerText.scale(0.5, Units.KM))
        assertEquals("0.5 mi", ChargerText.scale(0.5, Units.MI))
        assertEquals("10 km", ChargerText.scale(10.0, Units.KM))
        assertEquals("3 h ago", ChargerText.age(0L, 3 * 3_600_000L + 5))
        val c = Charger("osm:node/1", 52.5205, 13.411, "IONITY Alex")
        assertEquals("geo:52.520500,13.411000?q=52.520500,13.411000(IONITY%20Alex)", ChargerText.geoUri(c))
    }
}
