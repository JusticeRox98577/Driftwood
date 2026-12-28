package org.oceanlive.nova.cluster

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.cluster.MapPace.Level

/** The driver display's map turns calmly and gives way when the processor is busy. */
class MapPaceTest {
    private fun MapPace.look(late: Double, from: Long, times: Int = MapPace.LOOKS): Level { var l = level; repeat(times) { l = frame(late, from + it * 400) }; return l }

    @Test fun drawsLessWhenTheScreenIsLate() {
        val p = MapPace()
        assertEquals(Level.FULL, p.look(12.0, 0))
        assertEquals("one late frame is nothing", Level.FULL, p.frame(400.0, 2_000))
        p.look(12.0, 2_400)
        assertEquals(Level.EASY, p.look(60.0, 10_000)); assertEquals(Level.SLOW, p.look(150.0, 20_000)); assertEquals(Level.REST, p.look(400.0, 30_000))
        assertTrue(Level.entries.zipWithNext().all { (a, b) -> a.fps > b.fps })
    }

    @Test fun andMoreAgainOnlySlowly() {
        val p = MapPace()
        p.look(400.0, 0); assertEquals(Level.REST, p.level)
        assertEquals("calm, but not for long yet", Level.REST, p.look(10.0, 10_000))
        assertEquals("one step after ten quiet seconds", Level.SLOW, p.frame(10.0, 22_000))
        assertEquals(Level.SLOW, p.frame(10.0, 26_000)); assertEquals(Level.EASY, p.frame(10.0, 32_100)); assertEquals(Level.FULL, p.frame(10.0, 42_200))
    }

    @Test fun turnsCalmly() {
        val p = MapPace()
        assertEquals(10.0, p.turn(10.0, 20.0, 0)!!, 1e-9)
        assertEquals("a bend of two degrees doesn't move the map", 10.0, p.turn(12.0, 20.0, 1_000)!!, 1e-9)
        assertEquals("a corner: 30 degrees a second", 40.0, p.turn(100.0, 10.0, 2_000)!!, 1e-9)
        assertEquals(70.0, p.turn(100.0, 10.0, 3_000)!!, 1e-9); assertEquals(100.0, p.turn(100.0, 10.0, 4_000)!!, 1e-9)
        assertEquals("standing it doesn't turn", 100.0, p.turn(250.0, .4, 5_000)!!, 1e-9)
        assertEquals("no bearing: the last one", 100.0, p.turn(null, 20.0, 6_000)!!, 1e-9)
        assertNull(MapPace().turn(null, 20.0, 0))
    }

    @Test fun theShortWayRound() {
        val p = MapPace()
        p.turn(350.0, 20.0, 0)
        assertEquals(20.0, p.turn(80.0, 20.0, 1_000)!!, 1e-9)
        val q = MapPace(); q.turn(10.0, 20.0, 0)
        assertEquals(340.0, q.turn(280.0, 20.0, 1_000)!!, 1e-9)
        // after a pause no leap: at most two seconds' worth
        val r = MapPace(); r.turn(0.0, 20.0, 0)
        assertEquals(60.0, r.turn(170.0, 20.0, 600_000)!!, 1e-9)
    }
}
