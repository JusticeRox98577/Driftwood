package org.oceanlive.nova.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.charge.Plug

class CorridorChargersTest {
    private val p = RouteTestData.profile(300)

    @Test fun projectsOntoTheRouteAndDropsFarOnes() {
        val list = CorridorChargers.project(listOf(
            RouteTestData.chargerAt(120.4, offKm = 2.0, id = "a"),
            RouteTestData.chargerAt(50.0, offKm = 0.1, id = "b"),
            RouteTestData.chargerAt(200.0, offKm = 9.0, id = "far"),
            RouteTestData.chargerAt(50.0, offKm = 0.1, id = "b"),               // duplicate id
        ), p)
        assertEquals(listOf("b", "a"), list.map { it.charger.id })
        assertEquals(50.0, list[0].kmAlong, 1.01)
        assertEquals(120.0, list[1].kmAlong, 1.01)
        assertEquals(2.0, list[1].offKm, 0.6)                                   // to the nearest segment start (<= 0.5 km along)
        assertEquals(list[1].offKm * RouteCharger.DETOUR_FACTOR, list[1].detourKm, 1e-9)
    }

    @Test fun usableForTheOcean() {
        assertTrue(CorridorChargers.usable(RouteTestData.chargerAt(1.0, 150.0), 50.0))
        assertFalse(CorridorChargers.usable(RouteTestData.chargerAt(1.0, 22.0, plugs = listOf(Plug.TYPE2)), 50.0))     // AC
        assertFalse(CorridorChargers.usable(RouteTestData.chargerAt(1.0, 250.0, plugs = listOf(Plug.NACS)), 50.0))     // Tesla only
        assertFalse(CorridorChargers.usable(RouteTestData.chargerAt(1.0, 50.0), 100.0))                               // too slow
        assertTrue(CorridorChargers.usable(RouteTestData.chargerAt(1.0, null, plugs = listOf(Plug.CCS)), 50.0))       // untagged DC
        assertFalse(CorridorChargers.usable(RouteTestData.chargerAt(1.0, 150.0).copy(access = "private"), 50.0))
        assertFalse(CorridorChargers.usable(RouteTestData.chargerAt(1.0, 150.0).copy(operational = false), 50.0))
    }

    @Test fun pruneKeepsTheFastestPerBucket() {
        val list = (0 until 10).map { RouteCharger(RouteTestData.chargerAt(10.0 + it, 50.0 + it * 20, id = "x$it"), 10.0 + it, 0.1 * it) } +
            RouteCharger(RouteTestData.chargerAt(60.0, 350.0, id = "y"), 60.0, 0.2)
        val kept = CorridorChargers.prune(list, 50.0)
        assertEquals(listOf("x7", "x8", "x9", "y"), kept.map { it.charger.id })
    }

    @Test fun chunksAndQuery() {
        val chunks = CorridorChargers.chunks(p, chunkKm = 100.0, stepKm = 10.0)
        assertEquals(3, chunks.size)
        assertTrue(chunks.all { it.size in 10..12 })
        assertEquals(chunks[0].last(), chunks[1].first())                     // chunks join up
        val q = CorridorChargers.overpassQuery(chunks[0], 5000)
        assertTrue(q.startsWith("[out:json][timeout:60];(node[amenity=charging_station](around:5000,45.000,5.000,"))
        assertTrue(q.endsWith("out center tags 1500;"))
        assertEquals(CorridorChargers.chunkKey(chunks[0]), CorridorChargers.chunkKey(chunks[0].toList()))
        assertFalse(CorridorChargers.chunkKey(chunks[0]) == CorridorChargers.chunkKey(chunks[1]))
    }

    @Test fun aRoadThatComesBackKeepsItsWholeLine() {
        // 20 km north, the same road back, then on to the south
        val pts = listOf(LatLon(45.0, 5.0), LatLon(45.18, 5.0), LatLon(45.0, 5.0), LatLon(44.6, 5.0))
        val there = ProfileBuilder.build(RawRoute(pts, floatArrayOf(80f, 80f, 80f), null, 1.0, 0.0, 0.0, "test"))
        val line = CorridorChargers.chunks(there).single()
        // no jump from the far end to where the new road starts: the points stay about 5 km apart
        assertTrue(line.zipWithNext { a, b -> Math.abs(a.lat - b.lat) * 111.2 }.all { it in 1.0..8.0 })
        assertEquals(45.18, line.maxOf { it.lat }, 0.03)
    }

    @Test fun theSearchLineIsRoundedToAboutAKilometreAndTheSearchIsWiderForIt() {
        val from = LatLon(45.123456, 5.123456); val to = LatLon(45.124, 5.124)
        val short = ProfileBuilder.build(RawRoute(listOf(from, to), floatArrayOf(50f), null, 1.0, 0.0, 0.0, "test"))
        // the trip's ends are the line's ends: never the exact place, and still a line (the gateway wants two points)
        val line = CorridorChargers.chunks(short).single()
        assertTrue(line.size >= 2)
        val all = line + CorridorChargers.chunks(p).flatten()
        for (q in all) { assertEquals(Math.round(q.lat * 100) / 100.0, q.lat, 0.0); assertEquals(Math.round(q.lon * 100) / 100.0, q.lon, 0.0) }
        // half a step off on both axes at the equator (the worst case) is inside what the search adds
        val worst = Math.hypot(0.005 * 111.32, 0.005 * 111.32)
        assertTrue(CorridorChargers.CORRIDOR_KM + worst <= CorridorChargers.SEARCH_KM)
    }
}
