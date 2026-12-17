package org.oceanlive.nova.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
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
}
