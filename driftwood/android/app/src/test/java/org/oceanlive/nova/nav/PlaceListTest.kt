package org.oceanlive.nova.nav

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.route.Place
import org.oceanlive.nova.route.SearchHit

class PlaceListTest {
    @Test fun distancesInTheOwnersUnitsFarOnesSayAway() {
        assertEquals("2.4 mi", PlaceList.distanceText(2.4 * 1.609344, imperial = true, far = false))
        assertEquals("312 mi away", PlaceList.distanceText(312 * 1.609344, imperial = true, far = true))
        assertEquals("3.9 km", PlaceList.distanceText(3.9, imperial = false, far = false))
        assertEquals("800 m", PlaceList.distanceText(0.8, imperial = false, far = false))
        assertEquals("502 km away", PlaceList.distanceText(502.0, imperial = false, far = true))
        assertNull(PlaceList.distanceText(null, imperial = true, far = false))
        assertNull(PlaceList.distanceText(Double.NaN, imperial = true, far = false))
    }

    @Test fun businessesLookLikeWebSearchesAddressesDoNot() {
        for (q in listOf("Starbucks", "blue heron coffee", "Meijer gas station", "Starbucks on Main Street", "Kalamazoo"))
            assertTrue(q, PlaceList.likelyWeb(q))
        for (q in listOf("123 Main St", "Main Street", "Main St, Portage", "49002", "42.29, -85.58", "Hauptstraße 5", "Elm St & 5th Ave", "x"))
            assertFalse(q, PlaceList.likelyWeb(q))
    }

    @Test fun likelyWebFollowsTheGatewaysClassifyQuery() {
        // business names with digits go to the web search on the gateway, as here
        for (q in listOf("7-Eleven", "Pier 39", "Studio 54 Bar", "Costco"))
            assertTrue(q, PlaceList.likelyWeb(q))
        // address-looking ones go to the address search first there (and to the web search only if it finds nothing)
        for (q in listOf("Starbucks Main St", "Route 66 Diner", "Unter den Linden 12", "SW1A 1AA", "K1A 0B1", "1234 AB", "221B Baker Street"))
            assertFalse(q, PlaceList.likelyWeb(q))
    }

    @Test fun theCarWaitsForTheWebSearchWhateverTheQueryLooksLike() {
        // "7-Eleven" and "Starbucks Main St" can both end up in the gateway's web search: the wait never depends on
        // the car's guess, only on a position (the gateway needs one) and a caller that waits
        assertTrue(PlaceList.waitsForWeb(hasPosition = true, callerWaits = true))
        assertFalse(PlaceList.waitsForWeb(hasPosition = false, callerWaits = true))
        assertFalse(PlaceList.waitsForWeb(hasPosition = true, callerWaits = false))
    }

    @Test fun searchingTheWebLabelAfterAMomentForBusinesses() {
        assertEquals("Searching…", PlaceList.searchingLabel("Starbucks", 200))
        assertEquals("Searching the web…", PlaceList.searchingLabel("Starbucks", PlaceList.WEB_AFTER_MS))
        assertEquals("Searching…", PlaceList.searchingLabel("123 Main St", 20_000))
    }

    @Test fun noteOnlyWhenTheWebSearchWasNotUsed() {
        assertNull(PlaceList.note(null)); assertNull(PlaceList.note(""))
        assertTrue(PlaceList.note("daily_limit")!!.contains("limit"))
        assertTrue(PlaceList.note("timeout")!!.contains("map matches"))
        // ask-proxy's per-network cap is a limit too
        assertTrue(PlaceList.note("network")!!.contains("limit"))
        assertTrue(PlaceList.note("gateway")!!.contains("didn't answer"))
    }

    @Test fun measuredFromTheCarNearOnesFirstServerOrderKept() {
        val here = LatLon(42.29, -85.58)
        fun p(name: String, lat: Double, lon: Double, km: Double) = Place(name, lat, lon, "addr", hit = SearchHit(km = km, web = true, confidence = 0.9))
        // the gateway measured from 0.1°-rounded coordinates; the car measures from itself
        val far = p("Far one", 44.76, -85.62, 1.0)
        val a = p("A", 42.30, -85.58, 9.0)
        val b = p("B", 42.25, -85.58, 3.0)
        val own = Place("Home", 42.31, -85.6)                        // a recent: no search details, left alone
        val out = PlaceList.measured(listOf(far, a, b, own), here)
        assertEquals(listOf("A", "B", "Home", "Far one"), out.map { it.name })
        assertEquals(1.11, out[0].hit!!.km!!, 0.02)
        assertFalse(out[0].hit!!.far)
        assertTrue(out[3].hit!!.far)
        assertNull(out[2].hit)
        // without a position: as they came
        assertEquals(listOf(far, a, b), PlaceList.measured(listOf(far, a, b), null))
    }

    @Test fun navigateSearchReplyKeepsOrderBadgesAndTheUnavailableReason() {
        val o = JSONObject("""{"results":[
            {"name":"Blue Heron Coffee","label":"112 S Main St, Portage","lat":42.2,"lon":-85.58,"km":2.4,"far":false,"source":"smart","confidence":0.9},
            {"name":"Blue Heron Coffee","label":"Traverse City","lat":44.76,"lon":-85.62,"km":290.1,"far":true,"source":"address"}],
            "mode":"smart"}""")
        val s = NavApi.parseSearch(o)
        assertEquals(2, s.places.size)
        assertTrue(s.places[0].hit!!.web); assertEquals(2.4, s.places[0].km!!, 1e-9)
        assertTrue(s.places[1].hit!!.far); assertFalse(s.places[1].hit!!.web)
        assertNull(s.smartUnavailable)
        assertEquals("daily_limit", NavApi.parseSearch(JSONObject("""{"results":[],"smart_unavailable":"daily_limit"}""")).smartUnavailable)
    }

    @Test fun oneAddressAtTwoMapPointsIsLabelledAndKeptTogether() {
        val body = """{"results":[
 {"name":"400 Broad Street","label":"Seattle, US","lat":47.605136,"lon":-122.363830,"category":"place","type":"house","km":2.1,"source":"address","confidence":0,"address":"400 Broad Street, Seattle, Washington 98109, US","far":false,"conflict":true},
 {"name":"400 Broad Street","label":"Seattle, US","lat":47.620500,"lon":-122.349300,"category":"place","type":"house","km":0.4,"source":"address","confidence":0,"address":"400 Broad Street, Seattle, Washington 98109, US","far":false,"conflict":true}
],"attribution":"x","mode":"address","note":"This address has more than one map point. Pick the right one."}"""
        val found = NavApi.parseSearch(JSONObject(body))
        assertEquals("This address has more than one map point. Pick the right one.", found.conflictNote)
        assertEquals(listOf("2 map points", "2 map points"), found.places.map { PlaceList.conflictLabel(it, found.places) })
        assertNull(NavApi.parseSearch(JSONObject("""{"results":[{"name":"A","label":"B","lat":1,"lon":2}]}""")).conflictNote)

        val a = Place("400 Broad Street", 47.605136, -122.363830, "Seattle, US", hit = SearchHit(km = 2.1, conflict = true))
        val b = Place("400 Broad Street", 47.620500, -122.349300, "Seattle, US", hit = SearchHit(km = 0.4, conflict = true))
        val other = Place("Broad St Cafe", 47.613763, -122.344546, "Seattle, US", hit = SearchHit(km = 1.0))
        assertEquals("2 map points", PlaceList.conflictLabel(a, listOf(a, b, other)))
        assertNull(PlaceList.conflictLabel(other, listOf(a, b, other)))
        // measured from the car: the far one moves after the near ones, but the address's two points stay side by side
        val farB = b.copy(lat = 48.79)
        val out = PlaceList.measured(listOf(a, other, farB), LatLon(47.623763, -122.344546))
        assertEquals(listOf(a.lat, farB.lat, other.lat), out.map { it.lat })
        assertTrue(out.take(2).all { it.hit!!.conflict })
    }
}
