package org.oceanlive.nova.road

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadSmootherTest {
    private fun obj(long: Float, lat: Float = 0f, at: Long, id: Int? = 5, brake: Boolean = false, slot: Int = 1) =
        RoadObject(slot, id, long, lat, 1.8f, 4.5f, 1.5f, ObjClass.CAR, brake, 0f, 90, at)

    @Test fun aStillObjectStaysPutAndSizesEaseWithoutOvershoot() {
        val s = RoadSmoother()
        var t = 0L
        s.update(listOf(obj(25f, at = 0)), 0)
        var lastW = s.frame(0).single().widthM
        while (t < 3000) {
            t += 33
            // the same place every 500 ms (no speed); from 1 s on the car reports it is wider
            if (t / 500 != (t - 33) / 500) s.update(listOf(obj(25f, at = t).copy(widthM = if (t >= 1000) 2.5f else 1.8f)), t)
            val o = s.frame(t).single()
            assertEquals("no drift", 25f, o.longM, 1e-4f)
            assertTrue("never past the target: ${o.widthM}", o.widthM <= 2.5f + 1e-4f)
            assertTrue("monotone: ${o.widthM} after $lastW", o.widthM >= lastW - 1e-5f)
            lastW = o.widthM
        }
        assertEquals(2.5f, lastW, 0.02f)
    }

    @Test fun aMovedStillObjectEasesOverMonotonically() {
        val s = RoadSmoother()
        s.update(listOf(obj(20f, at = 0)), 0)
        s.frame(0)
        // a slow move (under 3 m/s): eased over, never backwards
        s.update(listOf(obj(24f, at = 1400)), 1400)
        var t = 1400L
        var last = s.frame(t).single().longM
        while (t < 2400) {
            t += 33
            val now = s.frame(t).single().longM
            assertTrue(now >= last - 1e-4f)
            last = now
        }
        assertTrue(last > 23.5f)
    }

    @Test fun fadesInThenStaysOpaque() {
        val s = RoadSmoother()
        s.update(listOf(obj(20f, at = 0)), 0)
        assertEquals(0f, s.frame(0).single().alpha, 0f)
        assertEquals(0.5f, s.frame(150).single().alpha, 0.01f)
        assertEquals(1f, s.frame(300).single().alpha, 0f)
        s.update(listOf(obj(20f, at = 400)), 400)
        assertEquals(1f, s.frame(500).single().alpha, 0f)
    }

    @Test fun anotherIdSnapsAndFadesIn() {
        val s = RoadSmoother()
        s.update(listOf(obj(20f, at = 0)), 0)
        s.frame(0); s.frame(400)
        s.update(listOf(obj(60f, at = 500, id = 9)), 500)
        val o = s.frame(500).single()
        assertEquals(60f, o.longM, 0f)                    // in place at once, not sliding 40 m
        assertEquals(9, o.id)
        assertTrue(o.alpha < 0.5f)                        // fading in again
        // a big jump with the same id snaps too
        s.frame(900)
        s.update(listOf(obj(15f, at = 1000, id = 9)), 1000)
        assertEquals(15f, s.frame(1000).single().longM, 0f)
    }

    @Test fun aStaleTrackFadesOutAndGoes() {
        val s = RoadSmoother()
        s.update(listOf(obj(20f, at = 0)), 0)
        s.frame(0); s.frame(200); s.frame(300)
        assertEquals(1f, s.frame(300).single().alpha, 0f)
        s.update(emptyList(), 400)                        // no longer reported
        val a1 = s.frame(500).single().alpha
        assertTrue(a1 < 1f)
        assertEquals(0.6f, a1, 0.01f)                     // 200 ms of a 500 ms fade
        s.frame(700)
        s.frame(900)
        assertTrue(s.frame(1000).isEmpty())
        assertFalse(s.busy())
    }

    @Test fun gapsBetweenReadsDontFadeATrackedCar() {
        // positions every 2 s (a busy road's far tier): the poller still has the object, so it stays fully drawn
        val s = RoadSmoother()
        var t = 0L
        s.update(listOf(obj(30f, at = 0)), 0)
        while (t < 12_000) {
            t += 33
            val at = t / 2000 * 2000
            s.update(listOf(obj(30f, at = at)), t)              // the scene keeps the last sample between reads
            val a = s.frame(t).single().alpha
            if (t > 400) assertEquals("at $t", 1f, a, 0f)
        }
    }

    @Test fun aSceneThatStopsComingFadesOnlyAfterTheBackstop() {
        val s = RoadSmoother()
        s.update(listOf(obj(20f, at = 0)), 0)
        s.frame(0); s.frame(300)
        var t = 300L
        while (t < RoadSmoother.STALE_MS - 100) { t += 100; s.update(listOf(obj(20f, at = 0)), t); s.frame(t) }
        assertEquals(1f, s.frame(t).single().alpha, 0f)
        t += 300
        s.update(listOf(obj(20f, at = 0)), t)
        assertTrue(s.frame(t).single().alpha < 1f)
    }

    /**
     * LONGDIST and LATDIST are separate reads: lat 84 ms after long, then long again 416 ms later. A car closing in at
     * 8 m/s in a steady lateral position must not wobble sideways, nor ever fade out again.
     */
    @Test fun separateAxisReadsDontWobbleOrFlash() {
        for (latFirst in listOf(false, true)) {
            val s = RoadSmoother()
            val trueLat = 1.3f
            fun trueLong(t: Long) = 60f - 8f * t / 1000f
            var longM = trueLong(0); var longAt = 0L
            var latM = trueLat; var latAt = 0L
            s.update(listOf(obj(longM, latM, at = 0)), 0)
            var t = 0L
            var maxAlpha = 0f
            while (t < 5_000) {
                t += 2
                val phase = t % 500
                val longPhase = if (latFirst) 84L else 0L
                val latPhase = if (latFirst) 0L else 84L
                var changed = false
                if (phase == longPhase) { longM = trueLong(t); longAt = t; changed = true }
                if (phase == latPhase) { latM = trueLat + (if ((t / 500) % 2 == 0L) 0.05f else -0.05f); latAt = t; changed = true }
                if (changed) s.update(listOf(obj(longM, latM, at = maxOf(longAt, latAt)).copy(longAtMs = longAt, latAtMs = latAt)), t)
                if (t % 32 == 0L) {
                    val o = s.frame(t).single()
                    assertTrue("lat ${o.latM} at $t (latFirst $latFirst)", kotlin.math.abs(o.latM - trueLat) <= 0.2f)
                    if (maxAlpha >= 1f) assertEquals("faded again at $t", 1f, o.alpha, 0f)
                    maxAlpha = maxOf(maxAlpha, o.alpha)
                    if (t > 1_000) assertTrue("long ${o.longM} vs ${trueLong(t)} at $t", kotlin.math.abs(o.longM - trueLong(t)) < 2.5f)
                }
            }
            assertEquals(1f, maxAlpha, 0f)
        }
    }

    @Test fun brakeLightsCrossFadeAndHold() {
        val s = RoadSmoother()
        s.update(listOf(obj(20f, at = 0)), 0)
        s.frame(0)
        s.update(listOf(obj(20f, at = 100, brake = true)), 100)
        assertEquals(0.4f, s.frame(100).single().brake, 0.01f)             // 100 ms of 250 ms
        assertEquals(0.8f, s.frame(200).single().brake, 0.01f)
        assertEquals(1f, s.frame(400).single().brake, 0f)
        // off after only 200 ms on: held until 600 ms have passed
        s.update(listOf(obj(20f, at = 300, brake = false)), 300)
        assertEquals(1f, s.frame(600).single().brake, 0f)
        assertEquals(1f, s.frame(690).single().brake, 0f)
        assertTrue(s.frame(800).single().brake < 1f)
        assertEquals(0f, s.frame(1100).single().brake, 0f)
    }

    @Test fun movesSmoothlyAlongAConstantSpeed() {
        val s = RoadSmoother()
        // a car pulling away at 5 m/s, sampled every 500 ms
        var t = 0L
        val shown = ArrayList<Float>()
        while (t <= 5000) {
            if (t % 500 == 0L) s.update(listOf(obj(20f + 5f * t / 1000f, at = t)), t)
            shown += s.frame(t).single().longM
            t += 25
        }
        // never jumps backwards, and keeps close to the truth
        for ((a, b) in shown.zipWithNext()) assertTrue("$a then $b", b >= a - 1e-3f)
        assertEquals(45f, shown.last(), 1.5f)
    }

    @Test fun farToNear() {
        val s = RoadSmoother()
        s.update(listOf(obj(10f, at = 0, slot = 1), obj(50f, at = 0, slot = 2), obj(30f, at = 0, slot = 3)), 0)
        assertEquals(listOf(2, 3, 1), s.frame(0).map { it.slot })
    }
}
