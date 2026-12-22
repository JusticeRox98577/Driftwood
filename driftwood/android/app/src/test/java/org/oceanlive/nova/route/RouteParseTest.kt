package org.oceanlive.nova.route

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.oceanlive.nova.charge.LatLon

class RouteParseTest {
    @Test fun valhallaReply() {
        val raw = RouteParse.valhalla(RouteTestData.VALHALLA)
        assertEquals("valhalla", raw.source)
        assertEquals(82, raw.points.size)
        assertEquals(raw.points.size - 1, raw.edgeSpeedKmh.size)
        assertEquals(41.8781, raw.points.first().lat, 1e-3)
        assertEquals(1.927, raw.distanceKm, 1e-9)
        assertEquals(235.455, raw.timeS, 1e-9)
        assertEquals(3, raw.elevation!!.size); assertEquals(1.0, raw.elevIntervalKm, 1e-9)
        // maneuver 3: 1.477 km in 176.5 s = 30.1 km/h on edges 21..80
        assertEquals(30.1, raw.edgeSpeedKmh[50].toDouble(), 0.1)
        val p = ProfileBuilder.build(raw, LatLon(41.865, -87.624))
        assertEquals(2, p.size)
        assertEquals(1.927, p.totalKm, 0.01)
        assertEquals(235.5, p.totalS, 2.0)
        assertTrue(p.hasElevation)
        assertEquals(181.0, p.elevStartM[0].toDouble(), 0.01)
    }

    @Test fun valhallaErrors() {
        try { RouteParse.valhalla(RouteTestData.VALHALLA_TOO_FAR); fail() } catch (e: RouteException) { assertEquals("route_failed", e.code) }
        try { RouteParse.valhalla(RouteTestData.VALHALLA_NO_PATH); fail() } catch (e: RouteException) { assertEquals("no_route", e.code) }
        try { RouteParse.valhalla("""{"trip":{"legs":[]}}"""); fail() } catch (e: RouteException) { assertEquals("no_route", e.code) }
    }

    @Test fun valhallaRequestAsksForElevationEveryKm() {
        val o = JSONObject(RouteParse.valhallaRequest(LatLon(41.0, -87.0), LatLon(42.0, -85.0)))
        assertEquals(1000, o.getInt("elevation_interval"))
        assertEquals("auto", o.getString("costing"))
        assertEquals("kilometers", o.getJSONObject("directions_options").getString("units"))
        assertEquals(2, o.getJSONArray("locations").length())
    }

    @Test fun thePublicRoutersGetBothEndsToAbout11Metres() {
        val from = LatLon(41.123456, -87.654321); val to = LatLon(42.987654, -85.123449)
        val l = JSONObject(RouteParse.valhallaRequest(from, to)).getJSONArray("locations")
        assertEquals(41.1235, l.getJSONObject(0).getDouble("lat"), 1e-9); assertEquals(-87.6543, l.getJSONObject(0).getDouble("lon"), 1e-9)
        assertEquals(42.9877, l.getJSONObject(1).getDouble("lat"), 1e-9); assertEquals(-85.1234, l.getJSONObject(1).getDouble("lon"), 1e-9)
        assertTrue(RouteParse.osrmPath(from, to).startsWith("/route/v1/driving/-87.654300,41.123500;-85.123400,42.987700?"))
    }

    @Test fun osrmReply() {
        val pts = listOf(LatLon(45.0, 5.0), LatLon(45.0, 5.01), LatLon(45.0, 5.03))
        val body = JSONObject("""{"code":"Ok","routes":[{"distance":2360.0,"duration":120.0,
            "legs":[{"annotation":{"distance":[786.0,1574.0],"duration":[40.0,0.0]}}]}]}""")
            .also { it.getJSONArray("routes").getJSONObject(0).put("geometry", Polyline.encode(pts, 6)) }.toString()
        val raw = RouteParse.osrm(body)
        assertEquals(3, raw.points.size)
        assertEquals(70.74, raw.edgeSpeedKmh[0].toDouble(), 0.1)
        assertEquals(raw.edgeSpeedKmh[0], raw.edgeSpeedKmh[1])                 // a zero duration takes its neighbour's speed
        assertNull(raw.elevation)
        assertEquals(2.36, raw.distanceKm, 1e-9)
        try { RouteParse.osrm("""{"code":"NoRoute"}"""); fail() } catch (e: RouteException) { assertEquals("no_route", e.code) }
        assertTrue(RouteParse.osrmPath(LatLon(45.0, 5.0), LatLon(46.0, 6.0)).startsWith("/route/v1/driving/5.000000,45.000000;6.000000,46.000000?"))
    }

    @Test fun nominatimReply() {
        val list = RouteParse.nominatim(RouteTestData.NOMINATIM)
        assertEquals(2, list.size)
        assertEquals("Kalamazoo", list[0].name)
        assertEquals(42.291707, list[0].lat, 1e-6)
        assertEquals("Kalamazoo County", list[1].name)                         // no name: the display name's first part
        val path = RouteParse.nominatimPath("Grand Rapids, MI", LatLon(42.3, -85.6))
        assertTrue(path.contains("q=Grand+Rapids%2C+MI")); assertTrue(path.contains("bounded=0")); assertTrue(path.contains("format=jsonv2"))
    }

    @Test fun openMeteoReplies() {
        val w = RouteParse.forecast(RouteTestData.FORECAST)
        assertEquals(2, w.size)
        assertEquals(7.8f, w[1].tempC[0]); assertEquals(235f, w[1].windFromDeg[0])
        assertEquals(1, w[0].hourIndex(1797152400L + 600))
        assertEquals(0, w[0].hourIndex(0))
        val single = RouteParse.forecast(JSONObject(org.json.JSONArray(RouteTestData.FORECAST).getJSONObject(0).toString()).toString())
        assertEquals(1, single.size)
        val e = RouteParse.elevation(RouteTestData.ELEVATION)
        assertEquals(2, e.size); assertEquals(244f, e[1])
        assertTrue(RouteParse.elevationPath(listOf(LatLon(1.0, 2.0), LatLon(3.0, 4.0))).endsWith("latitude=1.0000,3.0000&longitude=2.0000,4.0000"))
    }

    @Test fun placesAndCoordinates() {
        val p = Place.parseCoords(" 42.29, -85.58 ")!!
        assertEquals(PlaceKind.COORDS, p.kind); assertEquals(-85.58, p.lon, 1e-9)
        assertNull(Place.parseCoords("Chicago"))
        assertNull(Place.parseCoords("95, 10"))
        val back = Place.fromJson(Place("Home", 1.0, 2.0, "Somewhere", PlaceKind.FAVOURITE).toJson())
        assertNotNull(back); assertEquals(PlaceKind.FAVOURITE, back!!.kind); assertEquals("Somewhere", back.detail)
    }
}
