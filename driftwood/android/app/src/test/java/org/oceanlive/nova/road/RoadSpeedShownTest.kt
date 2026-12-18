package org.oceanlive.nova.road

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.ui.RoadText

/**
 * The road view shows an object's speed only once the estimate is confident (enough real samples, steady) and hides it
 * again as soon as the real samples stop (the owner saw a wrong speed on the car ahead).
 */
class RoadSpeedShownTest {
    @Test fun theGate() {
        val n = RoadTrack.SPEED_SHOW_MIN_SAMPLES
        assertTrue(RoadTrack.speedShown(n, 1.2f, 0.5f, 300))
        assertFalse(RoadTrack.speedShown(n - 1, 1.2f, 0.5f, 300))                  // too few real samples
        assertFalse(RoadTrack.speedShown(n, RoadTrack.SPEED_SHOW_MAX_STD_MPS + .1f, 0.5f, 300))
        assertFalse(RoadTrack.speedShown(n, 1.2f, RoadTrack.SPEED_SHOW_MAX_SPREAD_MPS + .1f, 300))   // unsteady
        assertFalse(RoadTrack.speedShown(n, 1.2f, null, 300))                      // spread not known yet
        assertFalse(RoadTrack.speedShown(n, 1.2f, 0.5f, RoadTrack.SPEED_SHOW_MAX_AGE_MS + 1))   // stale
        assertTrue(RoadTrack.speedShown(n, 1.2f, 0.5f, RoadTrack.SPEED_SHOW_MAX_AGE_MS))
        assertFalse(RoadTrack.speedShown(n, 1.2f, 0.5f, -5))
        assertFalse(RoadTrack.speedShown(n, Float.NaN, 0.5f, 300))
        assertFalse(RoadTrack.speedShown(n, 1.2f, Float.NaN, 300))
    }

    @Test fun theSpread() {
        val s = RoadTrack.SpeedSpread()
        s.note(1, 0f)                                                              // the first sample's own 0: left out
        for (u in 2 until 2 + RoadTrack.SPEED_WINDOW - 1) s.note(u, -5f)
        assertNull(s.spreadMps())                                                  // not a full window yet
        s.note(2 + RoadTrack.SPEED_WINDOW - 1, -5f)
        assertEquals(0f, s.spreadMps()!!, 1e-6f)
        // frames without a new sample add nothing
        repeat(10) { s.note(2 + RoadTrack.SPEED_WINDOW - 1, 50f) }
        assertEquals(0f, s.spreadMps()!!, 1e-6f)
        // a jumpy estimate spreads
        s.note(10, 3f)
        assertTrue(s.spreadMps()!! > RoadTrack.SPEED_SHOW_MAX_SPREAD_MPS)
        // the filter started over: forgotten
        s.note(1, 0f)
        assertNull(s.spreadMps())
    }

    private fun obj(long: Float, at: Long, id: Int? = 5) =
        RoadObject(1, id, long, 0f, 1.8f, 4.5f, 1.5f, ObjClass.CAR, false, 0f, 90, at, sizeKnown = true)

    @Test fun notShownUntilConfidentAndHiddenWhenStale() {
        val s = RoadSmoother()
        val noise = floatArrayOf(.3f, -.2f, .25f, -.3f, .1f, -.15f, .2f, -.25f)
        var k = 0
        var firstConfidentAt: Long? = null
        var samples = 0
        var t = 0L
        while (t <= 6_000) {
            if (t % 500 == 0L) { s.update(listOf(obj(50f - 5f * t / 1000f + noise[k++ % noise.size], at = t)), t); samples++ }
            val o = s.frame(t).singleOrNull()                               // a candidate until its second sample
            if (o != null && o.speedConfident && firstConfidentAt == null) {
                firstConfidentAt = t
                assertTrue("confident after only $samples samples", samples >= RoadTrack.SPEED_SHOW_MIN_SAMPLES)
            }
            t += 20
        }
        assertTrue("never confident", firstConfidentAt != null)
        val o = s.frame(6_000).single()
        assertTrue(o.speedConfident); assertEquals(-18f, o.relSpeedKmh!!, 4f)
        // no new sample: the speed goes once the last one is older than the limit
        assertFalse(s.frame(6_000 + RoadTrack.SPEED_SHOW_MAX_AGE_MS + 20).single().speedConfident)
    }

    @Test fun aJumpyObjectIsNotShown() {
        val s = RoadSmoother()
        // a mixed-up reading: the distance jumps back and forth by a few metres every sample
        val longs = floatArrayOf(40f, 43f, 39f, 44f, 38f, 43f, 39f, 44f, 38f, 43f, 39f, 44f)
        var t = 0L
        var i = 0
        while (t <= 5_500) {
            if (t % 500 == 0L) s.update(listOf(obj(longs[i++ % longs.size], at = t)), t)
            assertFalse("shown at $t", s.frame(t).singleOrNull()?.speedConfident ?: false)
            t += 20
        }
    }

    @Test fun theLabelHidesAtOnceWhenNotConfident() {
        val l = RoadText.LeadSpeed()
        assertEquals(0, l.update(1, -20f, 0, confident = false))
        assertEquals(-20, l.update(1, -20f, 100, confident = true))
        // stale or unsteady: gone at once (no hold, no once-a-second limit)
        assertEquals(0, l.update(1, -20f, 200, confident = false))
        assertEquals(0, l.update(1, null, 300))
    }
}
