package org.oceanlive.nova.road.radar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The owner's Road view camera: above and behind our car, the road running up to a horizon (RadarCamera). */
class RadarCameraTest {
    private val out = FloatArray(2)

    private fun at(c: RadarCamera, lat: Float, long: Float, up: Float = 0f): Pair<Float, Float> {
        assertTrue("in front of the camera: $lat, $long, $up", c.project(lat, long, up, out))
        return out[0] to out[1]
    }

    @Test fun ourCarSitsLowInTheMiddleAndTheHorizonNearTheTop() {
        for ((w, h) in listOf(1032f to 1450f, 1800f to 800f, 560f to 360f)) {
            val c = RadarCamera.forView(w, h)
            val rear = at(c, 0f, -2.6f)
            assertEquals(w / 2f, rear.first, 0.01f)
            assertTrue("our car in the lower part: ${rear.second / h}", rear.second / h in 0.8f..0.95f)
            assertTrue("horizon near the top: ${c.horizonY / h}", c.horizonY / h in 0.05f..0.3f)
            assertTrue(c.horizonY < at(c, 0f, 150f).second)
        }
    }

    @Test fun fartherIsHigherAndCloserToTheMiddle() {
        val c = RadarCamera.forView(1000f, 1400f)
        var lastY = Float.MAX_VALUE
        var lastX = Float.MIN_VALUE
        for (l in listOf(-8f, 0f, 10f, 30f, 60f, 110f)) {
            val (x, y) = at(c, 1.8f, l)
            assertTrue("higher at $l", y < lastY)
            assertTrue("toward the middle at $l", x > lastX)
            lastY = y; lastX = x
        }
    }

    @Test fun leftIsLeftAndHeightGoesUp() {
        val c = RadarCamera.forView(1920f, 1080f)
        assertTrue(at(c, 2f, 20f).first < c.centreX)
        assertTrue(at(c, -2f, 20f).first > c.centreX)
        assertTrue(at(c, 0f, 20f, 1.5f).second < at(c, 0f, 20f).second)
        assertEquals(c.x(1f, 12f, 0.5f), at(c, 1f, 12f, 0.5f).first, 1e-3f)
        assertEquals(c.y(1f, 12f, 0.5f), at(c, 1f, 12f, 0.5f).second, 1e-3f)
    }

    @Test fun nothingBehindTheCameraIsProjected() {
        val c = RadarCamera.forView(1000f, 1000f)
        out[0] = 42f; out[1] = 43f
        assertFalse(c.project(0f, -c.camBackM - 20f, 0f, out))
        assertEquals("left alone", 42f, out[0], 0f)
        assertTrue(c.x(0f, -c.camBackM - 20f).isNaN())
        assertEquals(0f, c.scaleAt(-c.camBackM - 20f), 0f)
    }

    @Test fun sizesShrinkWithDistance() {
        val c = RadarCamera.forView(1000f, 1400f)
        assertTrue(c.scaleAt(0f) > c.scaleAt(20f))
        assertTrue(c.scaleAt(20f) > c.scaleAt(100f))
    }

    @Test fun objectsFadeGentlyAtTheEndsOfTheRange() {
        val c = RadarCamera.forView(1000f, 1400f)
        assertEquals(0f, c.rangeFade(c.maxLongM), 0f)
        assertEquals(0f, c.rangeFade(c.minLongM), 0f)
        assertEquals(1f, c.rangeFade(20f), 0f)
        assertEquals(1f, c.rangeFade(0f), 0f)
        var last = 1f
        var l = 60f
        while (l < c.maxLongM) { val f = c.rangeFade(l); assertTrue(f <= last + 1e-6f); last = f; l += 2f }
        assertTrue(c.rangeFade(c.maxLongM - 3f) in 0.001f..0.2f)
    }

    @Test fun portraitLooksDownMoreSteeply() {
        val p = RadarCamera.forView(1080f, 1600f)
        val l = RadarCamera.forView(1920f, 1080f)
        assertTrue(p.pitchDeg > l.pitchDeg)
        assertEquals(0f, RadarCamera.portraitness(1920f, 1080f), 0f)
        assertEquals(1f, RadarCamera.portraitness(600f, 1200f), 0f)
    }

    @Test fun theCompactViewSeesLessFar() {
        assertTrue(RadarCamera.forView(500f, 340f, compact = true).maxLongM < RadarCamera.forView(500f, 340f).maxLongM)
    }

    @Test fun roadCurvesAndTurns() {
        assertEquals(0f, RadarCamera.bend(0.002f, -5f), 0f)
        assertEquals(0.5f * 0.002f * 100f * 100f, RadarCamera.bend(0.002f, 100f), 1e-4f)
        assertEquals(0.2f, RadarCamera.roadYaw(0.002f, 100f), 1e-5f)
    }
}
