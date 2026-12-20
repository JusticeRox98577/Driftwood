package org.oceanlive.nova.road.radar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Closing-speed tints by time to reach (RadarTint): amber under 4 s, red under 2 s, calm otherwise. */
class RadarTintTest {
    @Test fun thresholds() {
        assertEquals(0, RadarTint.target(null, -20f))
        assertEquals(0, RadarTint.target(6f, -20f))
        assertEquals(1, RadarTint.target(3.9f, -20f))
        assertEquals(1, RadarTint.target(2.1f, -20f))
        assertEquals(2, RadarTint.target(1.9f, -20f))
        assertEquals(2, RadarTint.target(0.5f, -40f))
    }

    @Test fun nothingSillyCounts() {
        assertEquals(0, RadarTint.target(Float.NaN, -20f))
        assertEquals(0, RadarTint.target(-1f, -20f))
        assertEquals(0, RadarTint.target(0f, -20f))
        // following at nearly the same speed never tints, however close
        assertEquals(0, RadarTint.target(1.5f, -3f))
        // closing speed unknown: the time to reach alone decides
        assertEquals(2, RadarTint.target(1.5f, null))
    }

    @Test fun hysteresisHoldsALevelNearItsEdge() {
        assertEquals(1, RadarTint.target(4.5f, -20f, current = 1))      // under 4 x 1.25
        assertEquals(0, RadarTint.target(5.1f, -20f, current = 1))
        assertEquals(2, RadarTint.target(2.3f, -20f, current = 2))      // under 2 x 1.25
        assertEquals(1, RadarTint.target(2.6f, -20f, current = 2))
        assertEquals(1, RadarTint.target(2.3f, -20f, current = 1))      // red only under 2 s
    }

    @Test fun theDrawnTintEasesWithoutOvershoot() {
        var d = 0f
        var last = 0f
        repeat(60) {
            d = RadarTint.ease(d, 2, 33)
            assertTrue(d >= last && d <= 2f)
            last = d
        }
        assertEquals(2f, d, 0.01f)
        assertEquals("a long gap is one bounded step", RadarMotion.ease(0f, 1f, 200, 250f), RadarMotion.ease(0f, 1f, 60_000, 250f), 0f)
    }

    @Test fun colours() {
        val neutral = 0xCC808080.toInt(); val amber = 0xFFFFA000.toInt(); val red = 0xFFFF0000.toInt()
        assertEquals(neutral, RadarTint.colour(0f, neutral, amber, red))
        assertEquals(RadarColour.withAlpha(amber, 0xCC), RadarTint.colour(1f, neutral, amber, red))
        assertEquals(RadarColour.withAlpha(red, 0xCC), RadarTint.colour(2f, neutral, amber, red))
        assertEquals(RadarColour.withAlpha(red, 0xCC), RadarTint.colour(7f, neutral, amber, red))
        val half = RadarTint.colour(0.5f, neutral, amber, red)
        assertTrue(RadarColour.r(half) in 0x81..0xFE)
    }

    @Test fun colourSums() {
        assertEquals(0x80, RadarColour.a(RadarColour.fade(-1, 0.5f)))
        assertEquals(0xFFFFFF, RadarColour.fade(-1, 0.5f) and 0xFFFFFF)
        assertEquals(0, RadarColour.a(RadarColour.fade(0xFF123456.toInt(), 0f)))
        assertEquals(0xFF000000.toInt(), RadarColour.shade(0xFF808080.toInt(), -1f))
        assertEquals(-1, RadarColour.shade(0xFF808080.toInt(), 1f))
        assertEquals(12f, RadarMotion.extrapolate(10f, 20f, 100, 300), 1e-5f)
        assertEquals("at most the limit ahead", 16f, RadarMotion.extrapolate(10f, 20f, 5_000, 300), 1e-5f)
        assertEquals(10f, RadarMotion.extrapolate(10f, Float.NaN, 100, 300), 0f)
    }
}
