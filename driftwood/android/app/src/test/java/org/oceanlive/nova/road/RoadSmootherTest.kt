package org.oceanlive.nova.road

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadSmootherTest {
    private fun obj(long: Float, lat: Float = 0f, at: Long, id: Int? = 5, brake: Boolean = false, slot: Int = 1) =
        RoadObject(slot, id, long, lat, 1.8f, 4.5f, 1.5f, ObjClass.CAR, brake, 0f, 90, at)

    /** Two agreeing real samples (at [at] and 100 ms later): the object is shown from then on. Returns that time. */
    private fun confirmed(s: RoadSmoother, o: RoadObject, at: Long): Long {
        s.update(listOf(o.copy(lastSeenMs = at, longAtMs = at, latAtMs = at)), at)
        s.update(listOf(o.copy(lastSeenMs = at + 100, longAtMs = at + 100, latAtMs = at + 100)), at + 100)
        return at + 100
    }

    @Test fun aStillObjectStaysPutAndSizesEaseWithoutOvershoot() {
        val s = RoadSmoother()
        var t = 0L
        s.update(listOf(obj(25f, at = 0)), 0)
        var lastW: Float? = null
        while (t < 3000) {
            t += 33
            // the same place every 500 ms (no speed); from 1 s on the car reports it is wider
            if (t / 500 != (t - 33) / 500) s.update(listOf(obj(25f, at = t).copy(widthM = if (t >= 1000) 2.5f else 1.8f)), t)
            val o = s.frame(t).singleOrNull() ?: continue
            assertEquals("no drift", 25f, o.longM, 1e-4f)
            assertTrue("never past the target: ${o.widthM}", o.widthM <= 2.5f + 1e-4f)
            lastW?.let { assertTrue("monotone: ${o.widthM} after $it", o.widthM >= it - 1e-5f) }
            lastW = o.widthM
        }
        assertEquals(2.5f, lastW!!, 0.02f)
    }

    @Test fun aMovedStillObjectEasesOverMonotonically() {
        val s = RoadSmoother()
        var t = confirmed(s, obj(20f, at = 0), 0)
        s.frame(t)
        // a slow move (under 3 m/s): eased over, never backwards
        s.update(listOf(obj(24f, at = 1400)), 1400)
        t = 1400L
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
        val t = confirmed(s, obj(20f, at = 0), 0)
        assertEquals(0f, s.frame(t).single().alpha, 0f)
        assertEquals(0.5f, s.frame(t + 150).single().alpha, 0.01f)
        assertEquals(1f, s.frame(t + 300).single().alpha, 0f)
        s.update(listOf(obj(20f, at = t + 400)), t + 400)
        assertEquals(1f, s.frame(t + 500).single().alpha, 0f)
    }

    // ---- debounce in ----

    @Test fun oneSampleIsNeverShown() {
        val s = RoadSmoother()
        s.update(listOf(obj(20f, at = 0)), 0)
        for (t in 0L..1_500L step 50) assertTrue(s.frame(t).isEmpty())
        // the same sample re-sent is not a second sample
        s.update(listOf(obj(20f, at = 0)), 1_600)
        assertTrue(s.frame(1_600).isEmpty())
        // a second real one that agrees: shown
        s.update(listOf(obj(21f, at = 1_700)), 1_700)
        // drawn from the filter's estimate: within a centimetre of the sample
        assertEquals(21f, s.frame(1_700).single().longM, 0.01f)
    }

    @Test fun twoSamplesThatDisagreeAreNotShown() {
        val s = RoadSmoother()
        s.update(listOf(obj(20f, 3.6f, at = 0)), 0)
        s.update(listOf(obj(70f, 3.6f, at = 500)), 500)               // 100 m/s: not the same object
        assertTrue(s.frame(500).isEmpty())
        s.update(listOf(obj(70f, -3.6f, at = 1_000)), 1_000)          // 7 m sideways in 0.5 s: not either
        assertTrue(s.frame(1_000).isEmpty())
        s.update(listOf(obj(69f, -3.6f, at = 1_500)), 1_500)          // agrees with the last: shown there
        val o = s.frame(1_500).single()
        assertEquals(69f, o.longM, 0.01f)                              // the filter's estimate, within a centimetre
        assertEquals(-3.6f, o.latM, 1e-4f)
    }

    @Test fun anotherIdNeedsTwoSamplesThenAppearsInPlace() {
        val s = RoadSmoother()
        val t = confirmed(s, obj(20f, at = 0), 0)
        s.frame(t); s.frame(t + 400)
        s.update(listOf(obj(60f, at = 500, id = 9)), 500)
        assertTrue(s.frame(500).isEmpty())                // the new id is a candidate, the old one is gone
        s.update(listOf(obj(60f, at = 600, id = 9)), 600)
        val o = s.frame(600).single()
        assertEquals(60f, o.longM, 0f)                    // in place at once, not sliding 40 m
        assertEquals(9, o.id)
        assertTrue(o.alpha < 0.5f)                        // fading in
    }

    // ---- impossible jumps ----

    @Test fun anImpossibleJumpIsIgnoredAndTwoAgreeingOnesStartANewObject() {
        val s = RoadSmoother()
        var t = confirmed(s, obj(30f, 0f, at = 0), 0)
        while (t < 1_000) { t += 50; s.frame(t) }
        // sideways: 7 m in 1 s (7 m/s) is no car moving
        s.update(listOf(obj(30f, 7.2f, at = 1_100)), 1_100)
        assertEquals(1, s.rejectedJumps)
        for (k in 0..10) assertEquals(0f, s.frame(1_100L + k * 30).single().latM, 1e-4f)
        // back where it was: accepted as usual, the jump forgotten
        s.update(listOf(obj(30.5f, 0f, at = 1_600)), 1_600)
        assertEquals(1, s.rejectedJumps)
        assertEquals(1f, s.frame(1_650).single().alpha, 0f)
        // along the road: 50 m in 0.5 s (100 m/s) is a jump too
        s.update(listOf(obj(80f, 0f, at = 2_100)), 2_100)
        assertEquals(2, s.rejectedJumps)
        assertTrue(s.frame(2_150).single().longM < 32f)
        // a second jumped sample that agrees with the first: another object now, started there (fading in)
        s.update(listOf(obj(80.5f, 0f, at = 2_300)), 2_300)
        assertEquals(3, s.rejectedJumps)
        val o = s.frame(2_300).single()
        assertEquals(80.5f, o.longM, 1e-4f)
        assertEquals(1f, o.alpha, 0f)                     // started again there without blinking out
    }

    @Test fun theSameJumpedSampleReSentCountsOnce() {
        val s = RoadSmoother()
        val one = obj(30f, 0f, at = 0, slot = 1)
        val other = obj(50f, 3.6f, at = 0, slot = 2)
        s.update(listOf(one, other), 0)
        val one1 = one.copy(longAtMs = 100, latAtMs = 100, lastSeenMs = 100)
        s.update(listOf(one1, other.copy(longAtMs = 100, latAtMs = 100, lastSeenMs = 100)), 100)
        var t = 100L
        while (t < 1_000) { t += 50; s.frame(t) }
        assertEquals(2, s.frame(t).size)
        // one impossible jump for slot 1
        val jumped = obj(30f, 7.2f, at = 1_100, slot = 1)
        var o2 = other.copy(longAtMs = 1_000, latAtMs = 1_000, lastSeenMs = 1_000)
        s.update(listOf(jumped, o2), 1_100)
        assertEquals(1, s.rejectedJumps)
        // the poller re-sends it with every scene (slot 2's new reads, the 1 s republish): still the one jump
        for (k in 1..4) {
            val at = 1_100L + k * 200
            o2 = other.copy(longM = 50f + k * 0.1f, longAtMs = at, latAtMs = at, lastSeenMs = at)
            s.update(listOf(jumped, o2), at)
            val shown = s.frame(at).first { it.slot == 1 }
            assertEquals("at $at", 0f, shown.latM, 1e-4f)
            assertEquals("at $at", 1f, shown.alpha, 0f)
        }
        assertEquals(1, s.rejectedJumps)
        // a new long read with the jumped lateral still cached: judged on its own axis, accepted
        s.update(listOf(jumped.copy(longM = 30.5f, longAtMs = 2_400, lastSeenMs = 2_400), o2), 2_400)
        assertEquals(1, s.rejectedJumps)
        assertEquals(0f, s.frame(2_450).first { it.slot == 1 }.latM, 1e-4f)
    }

    // ---- slowly read objects ----

    @Test fun aRarelyReadObjectIsConfirmedBySamplesThreeSecondsApart() {
        for (period in listOf<Long?>(null, 2_000L, 3_000L)) {
            val s = RoadSmoother()
            fun o(at: Long) = obj(70f, 3.6f, at = at).copy(posPeriodMs = period)
            s.update(listOf(o(0)), 0)
            var t = 0L
            while (t < 3_000) {
                t += 100
                s.update(listOf(o(0)), t)                     // the cached sample, re-sent
                assertTrue("one sample shown (period $period)", s.frame(t).isEmpty())
            }
            s.update(listOf(o(3_000)), 3_000)
            assertEquals("period $period", 70f, s.frame(3_050).single().longM, 1e-4f)
        }
        // six seconds apart, on a stretched far tier
        val s = RoadSmoother()
        fun o(at: Long) = obj(80f, 0f, at = at).copy(posPeriodMs = 6_000L)
        s.update(listOf(o(0)), 0)
        for (t in 100L..6_000L step 100) { s.update(listOf(o(0)), t); s.frame(t) }
        s.update(listOf(o(6_000)), 6_000)
        assertEquals(80f, s.frame(6_050).single().longM, 1e-4f)
        // a sample already older than a candidate may wait is no candidate: the next one is only the first
        val s2 = RoadSmoother()
        s2.update(listOf(obj(80f, at = 0)), RoadSmoother.STALE_MAX_MS + 100)
        s2.update(listOf(obj(80f, at = RoadSmoother.STALE_MAX_MS + 200)), RoadSmoother.STALE_MAX_MS + 200)
        assertTrue(s2.frame(RoadSmoother.STALE_MAX_MS + 250).isEmpty())
    }

    @Test fun jumpsThatDisagreeWithEachOtherNeverMoveIt() {
        val s = RoadSmoother()
        var t = confirmed(s, obj(30f, 0f, at = 0), 0)
        s.frame(t)
        // scatter: each sample far from the track and from the one before
        val longs = listOf(120f, 150f, 120f, 150f, 120f, 150f)
        for ((i, l) in longs.withIndex()) {
            t = 200L + i * 100
            s.update(listOf(obj(l, 0f, at = t)), t)
            assertEquals("at $t", 30f, s.frame(t).single().longM, 0.01f)
        }
        assertEquals(longs.size, s.rejectedJumps)
    }

    // ---- freeze, don't drift ----

    @Test fun aHeldObjectDoesntMoveAtAllAndFadesAfterTwoSeconds() {
        val s = RoadSmoother()
        // pulling away at 10 m/s and drifting sideways in its lane, sampled every 500 ms
        var t = 0L
        while (t <= 2_000) { if (t % 500 == 0L) s.update(listOf(obj(20f + 10f * t / 1000f, 0.3f, at = t)), t); s.frame(t); t += 50 }
        val lastReal = 2_000L
        var t2 = lastReal + 50
        s.frame(t2)
        // from here the poller only re-sends the last real position, held
        val heldObj = obj(40f, 0.3f, at = lastReal).copy(held = true)
        s.update(listOf(heldObj), t2)
        val first = s.frame(t2).single()
        var lastAlpha = first.alpha
        while (t2 + 33 <= lastReal + RoadSmoother.STALE_MS) {
            t2 += 33
            s.update(listOf(heldObj), t2)
            val o = s.frame(t2).single()
            assertEquals("still at $t2", first.longM, o.longM, 0f)
            assertEquals("still at $t2", first.latM, o.latM, 0f)
            assertEquals(1f, o.alpha, 0f)
            lastAlpha = o.alpha
        }
        assertEquals(1f, lastAlpha, 0f)
        // no real sample for 2 s: fades out (not after a 20 s backstop) and goes
        var gone = false
        while (t2 < lastReal + RoadSmoother.STALE_MS + 1_000) {
            t2 += 33
            s.update(listOf(heldObj), t2)
            val o = s.frame(t2).singleOrNull()
            if (o == null) { gone = true; break }
            assertEquals(first.longM, o.longM, 0f)
            assertTrue(o.alpha <= lastAlpha)
            lastAlpha = o.alpha
        }
        assertTrue(gone)
        // and a real sample afterwards is a new object again (debounced)
        s.update(listOf(obj(41f, 0.3f, at = t2 + 100)), t2 + 100)
        assertTrue(s.frame(t2 + 100).isEmpty())
    }

    @Test fun noNewSampleFreezesInsteadOfExtrapolating() {
        val s = RoadSmoother()
        // closing in at 8 m/s, then the samples stop changing time (the same sample re-sent): no drift onward
        var t = 0L
        while (t <= 1_500) { s.update(listOf(obj(40f - 8f * t / 1000f, at = t)), t); s.frame(t); t += 500 }
        var t2 = 1_500L
        var frozenAt: Float? = null
        while (t2 < 1_500 + RoadSmoother.STALE_MS - 50) {
            t2 += 33
            s.update(listOf(obj(28f, at = 1_500)), t2)
            val o = s.frame(t2).single()
            assertTrue("never past where it was seen: ${o.longM}", o.longM >= 28f - 8f * RoadSmoother.EXTRAPOLATE_MS / 1000f - 1e-3f)
            if (t2 - 1_500 > 1_000) {                         // 1.5 of its 500 ms read gaps have passed long ago
                if (frozenAt == null) frozenAt = o.longM
                assertEquals("frozen at $t2", frozenAt!!, o.longM, 0f)
            }
        }
        // ~2 s without a real sample: fading
        var a = 1f
        repeat(10) { t2 += 50; a = s.frame(t2).singleOrNull()?.alpha ?: 0f }
        assertTrue("alpha $a", a < 1f)
    }

    @Test fun aStaleTrackFadesOutAndGoes() {
        val s = RoadSmoother()
        val t = confirmed(s, obj(20f, at = 0), 0)
        s.frame(t); s.frame(t + 200); s.frame(t + 300)
        assertEquals(1f, s.frame(t + 300).single().alpha, 0f)
        s.update(emptyList(), t + 400)                    // no longer reported
        val a1 = s.frame(t + 500).single().alpha
        assertEquals(0.6f, a1, 0.01f)                     // 200 ms of a 500 ms fade
        s.frame(t + 700)
        s.frame(t + 900)
        assertTrue(s.frame(t + 1000).isEmpty())
        assertFalse(s.busy())
    }

    @Test fun gapsBetweenReadsDontFadeATrackedCar() {
        // positions every 2 s (a busy road's far tier): real samples keep coming, so it stays fully drawn
        val s = RoadSmoother()
        var t = 0L
        s.update(listOf(obj(30f, at = 0)), 0)
        while (t < 12_000) {
            t += 33
            val at = t / 2000 * 2000
            s.update(listOf(obj(30f, at = at)), t)              // the scene keeps the last sample between reads
            val o = s.frame(t).singleOrNull()
            if (t > 2_400) assertEquals("at $t", 1f, o!!.alpha, 0f)
        }
    }

    // ---- lanes ----

    @Test fun lateralIsDrawnAtTheLaneCentre() {
        val s = RoadSmoother()
        // scattered lateral readings in the lane to the left (3.6 m lanes): drawn at 3.6, not wobbling
        val lats = listOf(2.9f, 3.1f, 4.2f, 3.3f, 4.0f, 2.8f)
        var t = 0L
        for (l in lats) { s.update(listOf(obj(30f, l, at = t)), t); s.frame(t); t += 500 }
        while (t < 4_300) { t += 33; s.frame(t) }
        // (it was last sampled at 2.5 s: frozen since, at the centre, and not yet faded)
        assertEquals(3.6f, s.frame(t).single().latM, 0.02f)
        // a wider lane from the camera: the centre follows
        val s2 = RoadSmoother()
        t = 0L
        for (l in lats) { s2.update(listOf(obj(30f, l, at = t)), t, laneWidthM = 3.2f); t += 500; s2.frame(t - 400); s2.frame(t - 100) }
        assertEquals(3.2f, s2.frame(t).single().latM, 0.05f)
    }

    @Test fun aLaneChangeNeedsTwoSamplesAndIsSlow() {
        val s = RoadSmoother()
        var frameAt = 0L
        fun framesTo(to: Long, check: (RoadSmoother.Shown) -> Unit = {}) {
            while (frameAt < to) { frameAt += 20; s.frame(frameAt).singleOrNull()?.let(check) }
        }
        fun sample(lat: Float, at: Long) { s.update(listOf(obj(30f, lat, at = at)), at) }
        for (at in 0L..1_500L step 500) { sample(0.2f, at); framesTo(at + 480) }
        assertEquals(0f, s.frame(frameAt).single().latM, 1e-3f)
        val inLane: (RoadSmoother.Shown) -> Unit = { assertEquals("at $frameAt", 0f, it.latM, 1e-3f) }
        // one sample nearer the next lane (2.0 m: past its 1.8 m line), then back: it stays in its lane
        sample(2.0f, 2_000); framesTo(2_480, inLane)
        sample(0.5f, 2_500); framesTo(3_480, inLane)
        // the first of two in the next lane: still in its lane
        sample(2.4f, 3_500); framesTo(3_980, inLane)
        // the second: it moves over, never faster than 2 m/s, eased, never back
        sample(3.0f, 4_000)
        var last = s.frame(frameAt).single().latM
        var reached = false
        while (frameAt < 8_000) {
            frameAt += 20
            if (frameAt % 500 == 0L) sample(3.4f, frameAt)
            val o = s.frame(frameAt).single()
            assertTrue("faster than 2 m/s: ${o.latM} after $last", o.latM - last <= RoadSmoother.MAX_V_LAT * 0.02f + 1e-4f)
            assertTrue("monotone", o.latM >= last - 1e-4f)
            last = o.latM
            if (kotlin.math.abs(o.latM - 3.6f) < 0.05f) reached = true
        }
        assertTrue("reached the next lane's centre: $last", reached)
    }

    @Test fun aCarInOurLaneOnACurveStaysInOurLane() {
        // a 1 km-radius curve bending left: a car 60 m ahead in our lane reads ~1.8 m to the left (half a lane)
        val c = 0.001f
        val road = RoadTrack.RoadFrame(3.6f, c, 0f)
        val s = RoadSmoother()
        var t = 0L
        val raw = RoadProjection.bend(c, 60f)
        for (k in 0..8) {
            val l = raw + if (k % 2 == 0) 0.3f else -0.3f      // scattered either side of half a lane
            s.update(listOf(obj(60f, l, at = t)), t, road); s.frame(t)
            t += 500
        }
        val o = s.frame(t).single()
        assertEquals("drawn on the bent lane (our lane's centre at 60 m)", raw, o.latM, 0.02f)
        // and with us off-centre (0.5 m right of our lane's centre: it is 0.5 m to our left), on the drawn lane too
        val lanes = Lanes(LineType.DASHED, LineType.DASHED, 2.3f, 1.3f, 3.6f, c, true)
        val road2 = RoadTrack.roadFrame(lanes)
        assertEquals(0.5f, road2.laneCentreM, 1e-5f)
        val s2 = RoadSmoother()
        t = 0L
        for (k in 0..8) {
            // a car in the left lane, 30 m ahead
            s2.update(listOf(obj(30f, 3.6f + 0.5f + RoadProjection.bend(c, 30f) + 0.4f, at = t)), t, road2); s2.frame(t)
            t += 500
        }
        assertEquals(3.6f + 0.5f + RoadProjection.bend(c, 30f), s2.frame(t).single().latM, 0.02f)
    }

    @Test fun oneOutlierOnASlowTierDoesntChangeTheLane() {
        // lateral reads 1 s apart (the near tier): one scattered reading must not switch the lane on time alone
        val s = RoadSmoother()
        var frameAt = 0L
        fun framesTo(to: Long) { while (frameAt < to) { frameAt += 20; s.frame(frameAt).singleOrNull()?.let {
            assertEquals("at $frameAt", 0f, it.latM, 1e-3f) } } }
        fun sample(lat: Float, at: Long) { s.update(listOf(obj(30f, lat, at = at).copy(posPeriodMs = 1_000)), at) }
        for (at in 0L..3_000L step 1_000) { sample(0.3f, at); framesTo(at + 990) }
        sample(2.3f, 4_000); framesTo(4_990)                 // the outlier stands for 1 s: the next read answers it
        sample(0.2f, 5_000); framesTo(6_500)
    }

    @Test fun lateralEasesMoreSlowlyThanLongitudinal() {
        assertTrue(RoadSmoother.TAU_LAT_MS >= 2 * RoadSmoother.TAU_LONG_MS)
        assertTrue(RoadSmoother.MAX_V_LAT <= 2f)
    }

    /**
     * LONGDIST and LATDIST are separate reads: lat 84 ms after long, then long again 416 ms later. A car closing in at
     * 8 m/s in a steady lateral position must not wobble sideways, nor ever fade out again.
     */
    @Test fun separateAxisReadsDontWobbleOrFlash() {
        for (latFirst in listOf(false, true)) {
            val s = RoadSmoother()
            val trueLat = 1.3f                                       // in our lane (3.6 m): drawn at its centre, 0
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
                    val o = s.frame(t).singleOrNull() ?: continue
                    assertEquals("lat at $t (latFirst $latFirst)", 0f, o.latM, 0f)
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
        s.update(listOf(obj(20f, at = 50)), 50)
        s.frame(50)
        s.update(listOf(obj(20f, at = 100, brake = true)), 100)
        assertEquals(0.2f, s.frame(100).single().brake, 0.01f)             // 50 ms of 250 ms
        assertEquals(0.6f, s.frame(200).single().brake, 0.01f)
        assertEquals(1f, s.frame(400).single().brake, 0f)
        // off after only 200 ms on: held until 600 ms have passed
        s.update(listOf(obj(20f, at = 300, brake = false)), 300)
        assertEquals(1f, s.frame(600).single().brake, 0f)
        assertEquals(1f, s.frame(690).single().brake, 0f)
        assertTrue(s.frame(800).single().brake < 1f)
        assertEquals(0f, s.frame(1000).single().brake, 0f)
    }

    @Test fun movesSmoothlyAlongAConstantSpeed() {
        val s = RoadSmoother()
        // a car pulling away at 5 m/s, sampled every 500 ms
        var t = 0L
        val shown = ArrayList<Float>()
        while (t <= 5000) {
            if (t % 500 == 0L) s.update(listOf(obj(20f + 5f * t / 1000f, at = t)), t)
            s.frame(t).singleOrNull()?.let { shown += it.longM }
            t += 25
        }
        // never jumps backwards, and keeps close to the truth
        for ((a, b) in shown.zipWithNext()) assertTrue("$a then $b", b >= a - 1e-3f)
        assertEquals(45f, shown.last(), 1.5f)
    }

    @Test fun farToNear() {
        val s = RoadSmoother()
        val objs = listOf(obj(10f, 3.6f, at = 0, slot = 1), obj(50f, at = 0, slot = 2), obj(30f, at = 0, slot = 3))
        s.update(objs, 0)
        s.update(objs.map { it.copy(longAtMs = 100, latAtMs = 100, lastSeenMs = 100) }, 100)
        assertEquals(listOf(2, 3, 1), s.frame(100).map { it.slot })
    }
}
