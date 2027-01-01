package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ParkSensors
import org.oceanlive.nova.icc.ParkSensors.Sensor
import org.oceanlive.nova.icc.ParkSensors.Side

/** The arcs round the car: how many rings a zone lights, and where they are. */
class StockSensorsTest {
    @Test fun cameraTargetsStayAboveStatusRow() {
        for (height in listOf(160f, 184f, 240f, 320f, 430f, 560f, 880f)) {
            val scale = 1.25f * minOf(1f, height / 430f)
            val center = StockSensors.cameraCenterY(height, scale, 234f)
            assertTrue(center >= 30f)
            assertTrue(center + 30f <= height - 8f)
        }
    }

    @Test fun ringsAreLitFromTheFarthestInToTheZone() {
        // front and sides tell four zones apart: one ring each
        assertEquals(listOf(4, 3, 2, 1), (1..4).map { StockSensors.rings(Sensor.F0, it).count() })
        assertEquals(listOf(4, 3, 2, 1), (1..4).map { StockSensors.rings(Sensor.L2, it).count() })
        // the back eight: two to a ring
        assertEquals(listOf(4, 4, 3, 3, 2, 2, 1, 1), (1..8).map { StockSensors.rings(Sensor.B1, it).count() })
        assertTrue((1..4).all { ParkSensors.RINGS in StockSensors.rings(Sensor.R3, it) })
        assertEquals("the nearest beside the car, not over its sides", listOf(44.3f, 54.7f, 65.7f, 76.7f), (1..4).map { Math.round(StockSensors.radius(it) * 10) / 10f })
    }

    @Test fun nothingSeenDrawsNothing() {
        val none = StockSensors.lit(emptyMap())
        assertTrue(none.arcs.isEmpty() && none.lines.isEmpty())
    }

    /** On the whole screen (1080 wide; the car's front edge at y 197, its axis at x 540): front left one ring, front right two. */
    @Test fun frontLeftOneFrontRightTwo() {
        val lit = StockSensors.lit(mapOf(Sensor.F0 to 4, Sensor.F3 to 3))
        assertTrue(lit.lines.isEmpty())
        assertEquals(3, lit.arcs.size)
        assertTrue("amber all", lit.arcs.none { it.near })
        fun end(a: StockSensors.Arc, degrees: Float) = Math.toRadians(degrees.toDouble()).let {
            540 + a.x + a.r * Math.cos(it) to 197 + a.y + a.r * Math.sin(it)
        }
        val left = lit.arcs.single { it.x < 0 }
        val (x0, y0) = end(left, left.start); val (x1, y1) = end(left, left.start + left.sweep)
        assertEquals(456.0, x0, .1); assertEquals(240.0, y0, .1)
        assertEquals(496.7, x1, .1); assertEquals(172.3, y1, .1)
        val right = lit.arcs.filter { it.x > 0 }.sortedByDescending { it.r }
        assertEquals(listOf(76.7f, 65.7f), right.map { it.r })
        val (x2, y2) = end(right[0], right[0].start + right[0].sweep)
        assertEquals(624.0, x2, .1); assertEquals(240.0, y2, .1)
    }

    /** Only the ring right at the car is red. */
    @Test fun theNearestRingIsRed() {
        for (s in Sensor.entries) {
            val near = StockSensors.lit(mapOf(s to 1))
            assertEquals("$s", 1, near.arcs.count { it.near } + near.lines.count { it.near } - if (s.side == Side.FRONT || s.side == Side.BACK) (if (s.index in 1..2) 1 else 0) else 0)
            val far = StockSensors.lit(mapOf(s to s.zones))
            assertTrue("$s", far.arcs.none { it.near } && far.lines.none { it.near })
        }
    }

    /** The front's four zones close one arch over the nose, the back's its mirror image, and no zone lies over its neighbour. */
    @Test fun theZonesCloseTheirArch() {
        fun span(s: Sensor) = StockSensors.lit(mapOf(s to s.zones)).arcs.single().let { it.start to it.start + it.sweep }
        fun same(a: Float, b: Float) = assertEquals(((a % 360) + 360) % 360, ((b % 360) + 360) % 360, .01f)
        same(180f, span(Sensor.F0).first); same(span(Sensor.F0).second, span(Sensor.F1).first); same(270f, span(Sensor.F1).second)
        same(270f, span(Sensor.F2).first); same(span(Sensor.F2).second, span(Sensor.F3).first); same(0f, span(Sensor.F3).second)
        same(0f, span(Sensor.B3).first); same(span(Sensor.B3).second, span(Sensor.B2).first); same(90f, span(Sensor.B2).second)
        same(90f, span(Sensor.B1).first); same(span(Sensor.B1).second, span(Sensor.B0).first); same(180f, span(Sensor.B0).second)
        // the middle zones reach the car's axis
        for (s in listOf(Sensor.F1, Sensor.F2, Sensor.B1, Sensor.B2)) assertEquals(0f, StockSensors.lit(mapOf(s to 1)).lines.first().x1, 0f)
        val front = StockSensors.lit(mapOf(Sensor.F0 to 1)).arcs.first(); val back = StockSensors.lit(mapOf(Sensor.B0 to 1)).arcs.first()
        assertEquals(StockSensors.CAR_H, front.y + back.y, .01f)
    }

    /** The sides' lines go on where the corners' arcs end, one behind the other from the front to the back. */
    @Test fun theSidesRunBesideTheCar() {
        val all = StockSensors.lit(Sensor.entries.filter { it.side == Side.LEFT || it.side == Side.RIGHT }.associateWith { 4 })
        assertTrue(all.arcs.isEmpty())
        assertEquals(8, all.lines.size)
        assertTrue(all.lines.all { it.x0 == it.x1 && kotlin.math.abs(it.x0) > 83f })
        val left = all.lines.filter { it.x0 < 0 }.sortedBy { it.y0 }
        assertEquals(4, left.size)
        for (i in 1 until 4) assertTrue(left[i].y0 > left[i - 1].y1)
        assertTrue(left.first().y0 >= 43f && left.last().y1 <= StockSensors.CAR_H - 43f)
    }
}
