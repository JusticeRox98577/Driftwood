package org.oceanlive.nova.road.radar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The smooth shapes' outlines (RadarModels) and the convex hull that turns two rings into a body section (Hull). */
class RadarModelsTest {
    private val lat = FloatArray(RadarModels.MAX_POINTS)
    private val long = FloatArray(RadarModels.MAX_POINTS)
    private val up = FloatArray(RadarModels.MAX_POINTS)

    @Test fun aRingFitsTheVehicleAndIsRounded() {
        val ring = RadarModels.SUV.rings[1]          // the widest: full width and length
        val n = RadarModels.ring(ring, 4.8f, 2f, 1.6f, 0f, 0f, 0f, lat, long, up)
        assertEquals(RadarModels.RING_POINTS, n)
        for (i in 0 until n) {
            assertTrue(abs(lat[i]) <= 1.0001f && abs(long[i]) <= 2.4001f)
            assertEquals(ring[0] * 1.6f, up[i], 1e-5f)
        }
        assertEquals(1f, (0 until n).maxOf { lat[it] }, 1e-4f)
        assertEquals(2.4f, (0 until n).maxOf { long[it] }, 1e-4f)
        // rounded: no point sits on the exact corner
        assertTrue((0 until n).none { abs(abs(lat[it]) - 1f) < 1e-3f && abs(abs(long[it]) - 2.4f) < 1e-3f })
    }

    @Test fun aTurnedRingTurnsAndMoves() {
        val ring = RadarModels.SEDAN.rings[1]
        RadarModels.ring(ring, 4.6f, 1.8f, 1.45f, 3f, 20f, (Math.PI / 2).toFloat(), lat, long, up)
        // nose turned a quarter to the left: the length now lies across, around (3, 20)
        val latSpan = (0 until RadarModels.RING_POINTS).maxOf { lat[it] } - (0 until RadarModels.RING_POINTS).minOf { lat[it] }
        val longSpan = (0 until RadarModels.RING_POINTS).maxOf { long[it] } - (0 until RadarModels.RING_POINTS).minOf { long[it] }
        assertEquals(4.6f, latSpan, 1e-3f)
        assertEquals(1.8f, longSpan, 1e-3f)
        assertEquals(3f, (0 until RadarModels.RING_POINTS).map { lat[it] }.average().toFloat(), 1e-3f)
        assertEquals(20f, (0 until RadarModels.RING_POINTS).map { long[it] }.average().toFloat(), 1e-3f)
    }

    @Test fun everyShapeHasSaneParts() {
        for (s in RadarShape.values()) {
            val m = RadarModels.of(s)
            assertTrue(m.parts.isNotEmpty())
            for (p in m.parts) {
                assertTrue(p.a in m.rings.indices)
                assertTrue(p.b == -1 || p.b in m.rings.indices)
                if (p.b >= 0) assertTrue("$s: a section goes up", m.rings[p.b][0] >= m.rings[p.a][0])
            }
            for (r in m.rings) { assertEquals(5, r.size); assertTrue(r[2] < r[3]); assertTrue(r[1] > 0f) }
        }
    }

    @Test fun aWheelIsTwoRims() {
        val n = RadarModels.wheel(0.35f, 1.5f, 0.8f, 0.25f, 0f, 0f, 0f, lat, long, up)
        assertEquals(16, n)
        for (i in 0 until n) { assertTrue(up[i] in -1e-5f..0.70001f); assertTrue(abs(long[i] - 1.5f) <= 0.35001f) }
    }

    @Test fun hullOfASquareWithPointsInside() {
        val xy = floatArrayOf(0f, 0f, 10f, 0f, 5f, 5f, 10f, 10f, 0f, 10f, 3f, 7f, 5f, 0f)
        val order = IntArray(7); val out = IntArray(8)
        val k = Hull.compute(xy, 7, order, out)
        assertEquals(4, k)
        assertEquals(setOf(0, 1, 3, 4), (0 until k).map { out[it] }.toSet())
    }

    @Test fun hullOfFewPoints() {
        val order = IntArray(3); val out = IntArray(4)
        assertEquals(0, Hull.compute(FloatArray(0), 0, order, out))
        assertEquals(2, Hull.compute(floatArrayOf(1f, 1f, 2f, 2f), 2, order, out))
        assertTrue(Hull.compute(floatArrayOf(0f, 0f, 1f, 1f, 2f, 2f), 3, order, out) < 3)   // all on a line: no area
    }

    @Test fun twoRingsMakeAConvexSection() {
        val cam = RadarCamera.forView(1000f, 1400f)
        val m = RadarModels.SUV
        var n = RadarModels.ring(m.rings[3], 4.77f, 1.98f, 1.63f, 0f, 0f, 0f, lat, long, up)
        n += RadarModels.ring(m.rings[4], 4.77f, 1.98f, 1.63f, 0f, 0f, 0f, lat, long, up, n)
        val xy = FloatArray(2 * n)
        for (i in 0 until n) assertTrue(cam.project(lat[i], long[i], up[i], xy, 2 * i))
        val out = IntArray(n + 1)
        val k = Hull.compute(xy, n, IntArray(n), out)
        assertTrue(k in 4..n)
        // convex: every turn the same way
        for (i in 0 until k) {
            val a = out[i]; val b = out[(i + 1) % k]; val c = out[(i + 2) % k]
            val cross = (xy[2 * b] - xy[2 * a]) * (xy[2 * c + 1] - xy[2 * a + 1]) - (xy[2 * b + 1] - xy[2 * a + 1]) * (xy[2 * c] - xy[2 * a])
            assertTrue(cross > 0f)
        }
    }
}
