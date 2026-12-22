package org.oceanlive.nova.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.charge.Charger
import org.oceanlive.nova.charge.ChargerParse
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.charge.Plug

/**
 * The owner's report: "no usable fast charger, even though there are plenty along I-90 and WA-26". A failed search
 * must say it failed, stations OSM lists without power or plugs (Electrify America, EVgo...) must count, and Open
 * Charge Map's sites merge in.
 */
class ChargerSearchTest {
    private fun untagged(km: Double, name: String, operator: String? = null) =
        RouteTestData.chargerAt(km, kw = null, plugs = emptyList(), id = "osm:node/$km").copy(name = name, operator = operator)

    @Test fun dcNetworksWithoutPowerTagsAreMaybeDc() {
        assertTrue(CorridorChargers.maybeDc(untagged(10.0, "Electrify America")))
        assertTrue(CorridorChargers.maybeDc(untagged(10.0, "Charging station", "EVgo")))
        assertTrue(CorridorChargers.maybeDc(untagged(10.0, "Pilot Travel Center")))
        // NACS in North America: not for the Ocean (the test chargers sit in France, so this one is moved to Washington)
        assertFalse(CorridorChargers.maybeDc(untagged(10.0, "Tesla Supercharger").copy(lat = 47.0, lon = -120.0)))
        assertFalse(CorridorChargers.maybeDc(untagged(10.0, "ChargePoint")))              // mostly AC
        assertFalse(CorridorChargers.maybeDc(untagged(10.0, "Charging station")))
        // power or plugs known: the usual rules decide
        assertFalse(CorridorChargers.maybeDc(RouteTestData.chargerAt(10.0, kw = 7.0, plugs = listOf(Plug.TYPE1)).copy(name = "Electrify America")))
        assertTrue(CorridorChargers.usable(untagged(10.0, "Electrify America"), 50.0))
        assertFalse(CorridorChargers.usable(untagged(10.0, "Hotel parking"), 50.0))
        // NACS-only sites stay out; a Magic Dock (CCS listed) is in
        assertFalse(CorridorChargers.usable(RouteTestData.chargerAt(5.0, kw = 250.0, plugs = listOf(Plug.NACS)), 50.0))
        assertTrue(CorridorChargers.usable(RouteTestData.chargerAt(5.0, kw = 250.0, plugs = listOf(Plug.NACS, Plug.CCS)), 50.0))
    }

    @Test fun europeanDcNetworksAndSuperchargersInEurope() {
        for (n in listOf("IONITY Holzkirchen", "Fastned", "Allego", "EnBW HyperNetz", "Aral pulse", "InstaVolt", "GRIDSERVE",
                "Electra", "Atlante", "Zunder", "Powerdot", "E.ON Drive", "Clever"))
            assertTrue(n, CorridorChargers.maybeDc(untagged(10.0, n)))
        assertTrue(CorridorChargers.maybeDc(untagged(10.0, "Tesla Supercharger")))       // in France: CCS2 cars welcome
        assertFalse(CorridorChargers.maybeDc(untagged(10.0, "Autopilot Parking")))       // whole words only
        assertFalse(CorridorChargers.maybeDc(untagged(10.0, "Stadtwerke Ladesäule")))
    }

    @Test fun maybeDcIsPlannedAt50kWAndOnlyWhereNoKnownChargerIsNear() {
        val p = RouteTestData.profile(200, 100f)
        val known = RouteTestData.chargerAt(50.0, kw = 150.0)
        val nearKnown = untagged(55.0, "Electrify America")
        val alone = untagged(130.0, "EVgo")
        val near = CorridorChargers.project(listOf(known, nearKnown, alone), p)
        val rcAlone = near.first { it.charger.id == alone.id }
        assertTrue(rcAlone.powerUnknown)
        assertEquals(CorridorChargers.MAYBE_DC_KW, rcAlone.kw, 1e-9)
        val kept = CorridorChargers.prune(near, 50.0).map { it.charger.id }
        assertTrue(known.id in kept)
        assertFalse("a known DC charger 5 km away is better", nearKnown.id in kept)
        assertTrue("nothing better within 10 km", alone.id in kept)
        // in a bucket, known DC chargers come before maybe ones even when slower
        val a = untagged(201.0, "Electrify America"); val b = RouteTestData.chargerAt(215.0, kw = 50.0)
        val p2 = RouteTestData.profile(300, 100f)
        val order = CorridorChargers.prune(CorridorChargers.project(listOf(a, b), p2), 50.0, perBucket = 1).map { it.charger.id }
        assertEquals(listOf(b.id), order)
    }

    @Test fun aMaybeDcStopIsPlannedAndNoted() {
        val p = RouteTestData.profile(500, 100f)
        val near = CorridorChargers.project(listOf(untagged(250.0, "Electrify America")), p)
        val r = PlanBuilder.build(LatLon(45.0, 5.0), Place("D", 45.0, 12.0), p, SegmentWeather.none(p.size), EnergyModel.priorFit(),
            ChargeCurve.OCEAN_DEFAULT, near, 90.0, PlanOptions())
        assertTrue(r.feasible)
        assertEquals(1, r.stops.size)
        assertTrue(r.notes.toString(), r.notes.any { "power not listed" in it })
    }

    @Test fun searchStatus() {
        assertEquals(ChargerSearch.Status.OK, ChargerSearch.of(2, 0).status)
        assertEquals(ChargerSearch.Status.PARTIAL, ChargerSearch.of(2, 1).status)
        assertEquals(ChargerSearch.Status.FAILED, ChargerSearch.of(2, 2).status)
        assertEquals(ChargerSearch.Status.PARTIAL, ChargerSearch.of(2, 0, outOfTime = true).status)
        // partial replies (some data) on every stretch: partial, not failed
        assertEquals(ChargerSearch.Status.PARTIAL, ChargerSearch.of(2, 2, failed = 0).status)
        assertEquals(ChargerSearch.Status.FAILED, CorridorFetch.Result(emptyList(), 2, totalChunks = 2).search.status)
    }

    private fun farTrip(search: ChargerSearch, chargers: List<Charger> = emptyList()): PlanResult {
        val p = RouteTestData.profile(600, 110f)
        return PlanBuilder.build(LatLon(45.0, 5.0), Place("D", 45.0, 12.0), p, SegmentWeather.none(p.size), EnergyModel.priorFit(),
            ChargeCurve.OCEAN_DEFAULT, CorridorChargers.project(chargers, p), 90.0, PlanOptions(), search = search)
    }

    @Test fun aFailedSearchIsNeverReportedAsNoChargers() {
        val failed = farTrip(ChargerSearch.of(3, 3))
        assertFalse(failed.feasible)
        assertEquals(PlanBuilder.SEARCH_FAILED_TEXT, failed.notes.first())
        assertFalse(failed.notes.any { it == PlanBuilder.NONE_FOUND_TEXT })
        val partial = farTrip(ChargerSearch.of(3, 1))
        assertTrue(partial.notes.first(), partial.notes.first().startsWith("No fast charger found in the parts of the route Driftwood could check"))
        assertTrue(partial.notes.first().contains("1 of 3"))
        val none = farTrip(ChargerSearch.of(3, 0))
        assertEquals(PlanBuilder.NONE_FOUND_TEXT, none.notes.first())
        // an infeasible plan also says where the battery would be at cautious consumption
        assertTrue(none.notes.toString(), none.notes.any { it.startsWith("At cautious consumption") })
    }

    @Test fun missingDataOnAFeasiblePlanIsNoted() {
        val ok = PlanBuilder.searchNotes(ChargerSearch.of(2, 1), true, false, null, PlanOptions())
        assertTrue(ok.first().startsWith("Charger data is missing for 1 of 2"))
        val quick = PlanBuilder.searchNotes(ChargerSearch.of(2, 1, outOfTime = true), true, false, null, PlanOptions())
        assertTrue(quick.first().startsWith("Planned quickly"))
        assertTrue(PlanBuilder.searchNotes(ChargerSearch.SKIPPED, true, true, null, PlanOptions()).isEmpty())
        assertTrue(PlanBuilder.searchNotes(ChargerSearch.of(1, 0, truncated = true), true, false, null, PlanOptions()).single().startsWith("Some stretches"))
    }

    @Test fun openChargeMapFillsWhatOsmLacksAndAddsItsOwnSites() {
        val osmEa = Charger("osm:node/1", 47.0, -120.0, "Electrify America", operator = "Electrify America")
        val ocmEa = Charger("ocm:11", 47.0002, -120.0002, "Walmart Ellensburg", maxKw = 350.0, plugs = listOf(Plug.CCS), source = "ocm",
            status = "Operational", operational = true)
        val ocmOnly = Charger("ocm:12", 47.3, -121.0, "EVgo Cle Elum", maxKw = 100.0, plugs = listOf(Plug.CCS, Plug.CHADEMO), source = "ocm")
        val merged = ChargerParse.merge(listOf(osmEa), listOf(ocmEa, ocmOnly))
        assertEquals(2, merged.size)                                           // deduped: one site, not two
        val ea = merged.first { it.id == "osm:node/1" }
        assertEquals(350.0, ea.maxKw!!, 1e-9)                                  // power and plugs from OCM: a known DC charger now
        assertTrue(ea.dcFast && CorridorChargers.usable(ea, 50.0))
        assertFalse(CorridorChargers.maybeDc(ea))
        assertTrue(merged.any { it.id == "ocm:12" })
    }

    @Test fun ocmCorridorQuery() {
        val line = listOf(LatLon(46.73, -117.18), LatLon(47.0, -120.0), LatLon(47.61, -122.33))
        val q = CorridorFetch.ocmPath(line)
        assertTrue(q.contains("levelid=3")); assertTrue(q.contains("distance=5")); assertTrue(q.contains("distanceunit=KM"))
        assertTrue(q.contains("maxresults=500"))
        val enc = java.net.URLDecoder.decode(q.substringAfter("polyline="), "UTF-8")
        assertEquals(line, Polyline.decode(enc, 5))                            // precision 5, as OCM reads it
        assertFalse("the key goes in a header, never the URL", q.contains("key"))
    }

    @Test fun aCachedStretchStillSaysItWasCutOff() {
        val gateway = """{"chargers":[{"id":"node/1","name":"A","lat":47.0,"lon":-120.0}],"truncated":true,"partial":false}"""
        val r = CorridorFetch.parseChunk(gateway)!!
        assertEquals(1, r.chargers.size)
        assertTrue(r.truncated)
        val overpass = CorridorFetch.parseChunk("""{"version":0.6,"elements":[{"type":"node","id":1,"lat":47.0,"lon":-120.0,"tags":{"amenity":"charging_station"}}]}""")!!
        assertEquals(1, overpass.chargers.size)
        assertFalse(overpass.truncated)
        assertEquals(null, CorridorFetch.parseChunk("<html>"))
    }
}
