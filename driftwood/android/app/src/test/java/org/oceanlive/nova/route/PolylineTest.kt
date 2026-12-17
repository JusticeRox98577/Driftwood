package org.oceanlive.nova.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.charge.LatLon

class PolylineTest {
    @Test fun decodesTheReferenceExample() {
        // Google's documented example, precision 5.
        val p = Polyline.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@", 5)
        assertEquals(3, p.size)
        assertEquals(38.5, p[0].lat, 1e-9); assertEquals(-120.2, p[0].lon, 1e-9)
        assertEquals(40.7, p[1].lat, 1e-9); assertEquals(-120.95, p[1].lon, 1e-9)
        assertEquals(43.252, p[2].lat, 1e-9); assertEquals(-126.453, p[2].lon, 1e-9)
    }

    @Test fun encodeDecodeRoundTripAtPrecision6() {
        val pts = listOf(LatLon(41.878101, -87.629773), LatLon(41.8650, -87.624099), LatLon(-33.9, 151.2))
        val back = Polyline.decode(Polyline.encode(pts, 6), 6)
        assertEquals(pts.size, back.size)
        for (i in pts.indices) { assertEquals(pts[i].lat, back[i].lat, 1e-6); assertEquals(pts[i].lon, back[i].lon, 1e-6) }
    }

    @Test fun brokenInputStopsCleanly() {
        assertTrue(Polyline.decode("", 6).isEmpty())
        assertEquals(1, Polyline.decode("_p~iF~ps|U_ulL", 5).size)       // a dangling half pair is dropped
    }

    @Test fun thinKeepsEnds() {
        val pts = List(1000) { LatLon(0.0, it * 0.001) }
        val t = Polyline.thin(pts, 50)
        assertEquals(50, t.size); assertEquals(pts.first(), t.first()); assertEquals(pts.last(), t.last())
    }

    @Test fun profileOfAStraightRoad() {
        val p = RouteTestData.profile(10, 100f, climbM = 100f)
        assertEquals(10, p.size)
        assertEquals(10.0, p.totalKm, 0.01)
        assertEquals(360.0, p.totalS, 1.0)                                  // 10 km at 100 km/h
        for (i in 0 until p.size) { assertEquals(1.0, p.lenKm[i].toDouble(), 0.01); assertEquals(90.0, p.bearingDeg[i].toDouble(), 0.5) }
        assertEquals(200.0, p.elevStartM[0].toDouble(), 0.5)
        assertEquals(300.0, p.elevEndM[9].toDouble(), 0.5)
        assertEquals(180.0, p.etaAt(5.0), 1.0)
        assertEquals(7, p.indexAt(7.5))
    }

    @Test fun cruiseCapAndOddLengths() {
        val p = ProfileBuilder.build(RouteTestData.straightRoute(5, 130f), stepKm = 2.0, cruiseCapKmh = 110.0)
        assertEquals(3, p.size)                                             // 2 + 2 + 1 km
        assertEquals(1.0, p.lenKm[2].toDouble(), 0.01)
        assertTrue(p.speedKmh.all { it <= 110f })
    }

    @Test fun profileJsonRoundTrip() {
        val p = RouteTestData.profile(25, 90f, 50f)
        val q = RouteProfile.fromJson(p.toJson())!!
        assertEquals(p.size, q.size)
        assertEquals(p.totalKm, q.totalKm, 0.01)
        assertEquals(p.totalS, q.totalS, 1.0)
        assertEquals(p.elevEndM[24].toDouble(), q.elevEndM[24].toDouble(), 0.1)
        assertEquals(p.shape.size, q.shape.size)
    }

    @Test fun elevationFillFromSamples() {
        val p = ProfileBuilder.build(RouteTestData.straightRoute(10).let { RawRoute(it.points, it.edgeSpeedKmh, null, 1.0, 0.0, 0.0, "osrm") })
        val (pts, interval) = ProfileBuilder.samplePoints(p, 6)
        assertEquals(6, pts.size); assertEquals(2.0, interval, 1e-3)
        val q = ProfileBuilder.withElevation(p, floatArrayOf(0f, 20f, 40f, 60f, 80f, 100f), interval)
        assertTrue(q.hasElevation)
        assertEquals(100.0, q.elevEndM[9].toDouble(), 0.5)
        assertEquals(10.0, q.elevEndM[0].toDouble(), 0.5)
    }
}
