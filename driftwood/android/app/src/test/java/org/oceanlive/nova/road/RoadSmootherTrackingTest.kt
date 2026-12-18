package org.oceanlive.nova.road

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The smoother's filter, identity, extra information and lead car (the drawing rules are in RoadSmootherTest). */
class RoadSmootherTrackingTest {
    private fun obj(long: Float, lat: Float = 0f, at: Long, id: Int? = 5, slot: Int = 1, cls: ObjClass = ObjClass.CAR,
                    length: Float = 4.5f, sizeKnown: Boolean = true) =
        RoadObject(slot, id, long, lat, 1.8f, length, 1.5f, cls, false, 0f, 90, at, sizeKnown = sizeKnown)

    /** Feeds [s] samples every [everyMs] from [from] to [to] (frames every 33 ms), [long]/[lat] by time. */
    private fun drive(s: RoadSmoother, from: Long, to: Long, everyMs: Long = 500, accTarget: Int? = null,
                      objs: (Long) -> List<RoadObject>): Long {
        var t = from
        while (t <= to) {
            if ((t - from) % everyMs == 0L) s.update(objs(t), t, RoadTrack.RoadFrame(), accTarget)
            s.frame(t)
            t += 1
            while ((t - from) % 33 != 0L && (t - from) % everyMs != 0L) t++
        }
        return t
    }

    @Test fun theDrawnDistanceFollowsTheFilterThroughNoise() {
        val s = RoadSmoother()
        // closing in at 5 m/s from 50 m, the distance scattering +-0.6 m around the truth
        val noise = floatArrayOf(.6f, -.5f, .4f, -.6f, .3f, -.2f, .5f, -.4f, .6f, -.6f, .2f, -.3f, .5f, -.5f, .4f, -.4f)
        var k = 0
        var worst = 0f
        var t = 0L
        var o: RoadSmoother.Shown? = null
        while (t <= 7_700) {
            if (t % 500 == 0L) s.update(listOf(obj(50f - 5f * t / 1000f + noise[k++ % noise.size], at = t)), t)
            o = s.frame(t).singleOrNull()
            // after the first two seconds: within the drawing's lag (no extrapolation past 300 ms of the 500 ms read gap,
            // then the easing: up to ~1.5 m at 5 m/s) plus a little noise
            if (t > 2_000) worst = maxOf(worst, kotlin.math.abs(o!!.longM - (50f - 5f * t / 1000f)))
            t += 20
        }
        assertTrue("worst $worst m off", worst < 2.0f)
        o!!
        val truth = 50f - 5f * 7.7f
        // the relative speed comes from the filter: closing at ~18 km/h
        assertEquals(-18f, o.relSpeedKmh!!, 3f)
        // and the time to reach the car: ~2.3 s
        assertEquals(truth / 5f, o.timeToReachS!!, 0.5f)
    }

    @Test fun aSampleTheGateRejectsIsIgnoredAndCounted() {
        val s = RoadSmoother()
        var t = drive(s, 0, 5_000) { t -> listOf(obj(30f, at = t)) }
        val before = s.frame(t).single().longM
        // 12 m further in 0.5 s: possible by the plain speed rule (40 m/s), but far outside what the filter predicts
        assertTrue(RoadTrack.plausibleLong(30f, 42f, 500))
        s.update(listOf(obj(42f, at = 5_500)), 5_500)
        assertEquals(1, s.rejectedJumps)
        assertEquals(1, s.gatedSamples)
        t = 5_520
        assertEquals(before, s.frame(t).single().longM, 0.01f)
        // back near the track: accepted as usual
        s.update(listOf(obj(30.2f, at = 6_000)), 6_000)
        assertEquals(1, s.rejectedJumps)
        // two gated samples that agree with each other: another object, started there
        s.update(listOf(obj(45f, at = 6_500)), 6_500)
        s.update(listOf(obj(45.2f, at = 7_000)), 7_000)
        assertEquals(3, s.rejectedJumps)
        assertEquals(45.2f, s.frame(7_000).single().longM, 0.01f)
    }

    @Test fun anIdChangeInASlotStartsANewTrack() {
        val s = RoadSmoother()
        drive(s, 0, 2_000) { t -> listOf(obj(20f, at = t, id = 5)) }
        s.update(listOf(obj(20.5f, at = 2_500, id = 6)), 2_500)
        assertTrue("the new id is a candidate", s.frame(2_500).isEmpty())
        s.update(listOf(obj(20.6f, at = 3_000, id = 6)), 3_000)
        assertEquals(6, s.frame(3_000).single().id)
        // id 0 means no id: it neither starts a new track nor moves one
        val z = RoadSmoother()
        drive(z, 0, 1_000) { t -> listOf(obj(20f, at = t, id = 0)) }
        z.update(listOf(obj(20.1f, at = 1_500, id = 7)), 1_500)
        assertEquals(1, z.frame(1_500).size)
    }

    @Test fun theSameIdInAnotherSlotContinuesItsTrack() {
        val s = RoadSmoother()
        var t = drive(s, 0, 3_000) { t -> listOf(obj(30f - 2f * t / 1000f, at = t, id = 41, slot = 2)) }
        val before = s.frame(t).single()
        assertEquals(1f, before.alpha, 0f)
        // driver assist now reports id 41 in slot 5 (slot 2 empty): the same car, moved: no new candidate, no fade
        s.update(listOf(obj(30f - 2f * 3.5f, at = 3_500, id = 41, slot = 5)), 3_500)
        val moved = s.frame(3_500).single()
        assertEquals(5, moved.slot)
        assertEquals(41, moved.id)
        assertEquals(1f, moved.alpha, 0f)
        assertEquals(before.longM, moved.longM, 1.5f)
        assertEquals(1, s.movedTracks)
        assertNotNull("its speed carried over", moved.relSpeedKmh)
        // two cars swapping slots keep their own tracks
        val w = RoadSmoother()
        drive(w, 0, 2_000) { t -> listOf(obj(20f, 3.6f, at = t, id = 1, slot = 1), obj(50f, at = t, id = 2, slot = 2)) }
        w.update(listOf(obj(20f, 3.6f, at = 2_500, id = 1, slot = 2), obj(50f, at = 2_500, id = 2, slot = 1)), 2_500)
        val sw = w.frame(2_500).associateBy { it.slot }
        assertEquals(2, w.movedTracks)
        assertEquals(1, sw.getValue(2).id); assertEquals(20f, sw.getValue(2).longM, 0.2f)
        assertEquals(2, sw.getValue(1).id); assertEquals(50f, sw.getValue(1).longM, 0.2f)
        assertTrue(sw.values.all { it.alpha == 1f })
        // the same id still reported in its old slot too: ambiguous, nothing moves
        val a = RoadSmoother()
        drive(a, 0, 1_000) { t -> listOf(obj(20f, at = t, id = 9, slot = 1)) }
        a.update(listOf(obj(20f, at = 1_500, id = 9, slot = 1), obj(60f, at = 1_500, id = 9, slot = 3)), 1_500)
        assertEquals(0, a.movedTracks)
    }

    @Test fun aCarCuttingInIsFlaggedSteadily() {
        val s = RoadSmoother()
        // a car in the left lane 20 m ahead, steady for 2 s, then moving into our lane at 1.5 m/s (read every 250 ms)
        fun lat(t: Long) = if (t <= 2_000) 3.6f else (3.6f - 1.5f * (t - 2_000) / 1000f).coerceAtLeast(0f)
        var flagged = false
        var flaggedAt = -1L
        var flips = 0
        var last = false
        var t = 0L
        while (t <= 8_000) {
            if (t % 250 == 0L) s.update(listOf(obj(20f, lat(t), at = t)), t)
            val o = s.frame(t).singleOrNull()
            if (o != null) {
                if (t <= 2_000) assertFalse("still in its lane at $t", o.cutIn)
                if (o.cutIn != last) flips++
                last = o.cutIn
                if (o.cutIn && flaggedAt < 0) flaggedAt = t
                flagged = flagged || o.cutIn
            }
            t += 10
        }
        println("cut-in flagged at $flaggedAt ms, the car at ${lat(flaggedAt)} m")
        assertTrue("flagged while cutting in", flagged)
        assertTrue("on once and off once at most (no flashing): $flips", flips <= 2)
        // a car keeping to its lane (scattered readings) is never flagged
        val k = RoadSmoother()
        val scatter = floatArrayOf(.4f, -.3f, .2f, -.4f, .3f, -.2f)
        var i = 0
        t = 0
        while (t <= 8_000) {
            if (t % 500 == 0L) k.update(listOf(obj(25f, 3.6f + scatter[i++ % scatter.size], at = t)), t)
            k.frame(t).singleOrNull()?.let { assertFalse("at $t", it.cutIn) }
            t += 20
        }
    }

    @Test fun theLeadCarIsTheCruisesTargetOrTheNearestAheadInOurLane() {
        val s = RoadSmoother()
        fun scene(t: Long) = listOf(obj(40f, at = t, id = 21, slot = 1), obj(18f, at = t, id = 22, slot = 2),
            obj(10f, 3.6f, at = t, id = 23, slot = 3))
        drive(s, 0, 1_500, accTarget = null) { scene(it) }
        var shown = s.frame(1_520)
        assertEquals(listOf(2), shown.filter { it.lead }.map { it.slot })      // nearest ahead in our lane
        assertEquals(2, s.leadSlot)
        // the cruise says it follows id 21
        s.update(scene(2_000), 2_000, RoadTrack.RoadFrame(), accTargetId = 21)
        shown = s.frame(2_000)
        assertEquals(listOf(1), shown.filter { it.lead }.map { it.slot })
        assertEquals(1, shown.count { it.lead })
        assertEquals(1, shown.single { it.slot == 3 }.lane)                     // lanes are reported
    }

    @Test fun aFrozenObjectShowsNoSpeeds() {
        val s = RoadSmoother()
        drive(s, 0, 3_000) { t -> listOf(obj(40f - 4f * t / 1000f, at = t)) }
        assertNotNull(s.frame(3_020).single().relSpeedKmh)
        // no new sample for a while: frozen, so nothing claims to know its speed now
        val o = s.frame(4_200).single()
        assertNull(o.relSpeedKmh)
        assertNull(o.timeToReachS)
    }

    @Test fun theClassIsSteadiedFromTheLength() {
        val s = RoadSmoother()
        // class code unknown, the car sends LENGTH 4.4 and WIDTH 1.0 (seen on the car): drawn as a car
        drive(s, 0, 1_000) { t -> listOf(obj(30f, at = t, cls = ObjClass.UNKNOWN, length = 4.4f)) }
        assertEquals(ObjClass.CAR, s.frame(1_020).single().cls)
        // one stray class code doesn't change it
        s.update(listOf(obj(30f, at = 1_500, cls = ObjClass.PED, length = 4.4f)), 1_500)
        assertEquals(ObjClass.CAR, s.frame(1_520).single().cls)
    }

    @Test fun theDebugStateListsEachTrack() {
        val s = RoadSmoother()
        drive(s, 0, 1_000) { t -> listOf(obj(30f, at = t, slot = 2), obj(60f, at = t, slot = 1)) }
        val d = s.debugTracks()
        assertEquals(listOf(1, 2), d.map { it.slot })
        assertTrue(d.all { it.confirmed && it.longUpdates >= 2 && it.latUpdates >= 2 })
        assertEquals(30f, d[1].longM, 0.01f)
        s.clear()
        assertTrue(s.debugTracks().isEmpty())
        assertNull(s.leadSlot)
    }

    @Test fun crossingALaneLineIsNoLateralMotionOfTheOthers() {
        // a car two lanes to our left, steady relative to us; our offset in the lane is read as -1.7 m (we are near the
        // left line), then we cross it: the offset flips to +1.9 m, the car is in the next lane now (lane 1)
        val s = RoadSmoother()
        val before = RoadTrack.RoadFrame(3.6f, 0f, -1.7f)
        val after = RoadTrack.RoadFrame(3.6f, 0f, 1.9f)
        var t = 0L
        var lastLat: Float? = null
        var worstStep = 0f
        while (t <= 12_000) {
            val frame = if (t < 4_000) before else after
            if (t % 500 == 0L) s.update(listOf(obj(20f, 5.5f, at = t)), t, frame)
            val o = s.frame(t).singleOrNull()
            if (o != null) {
                assertFalse("cutting in at $t", o.cutIn)
                if (t > 4_000) assertEquals("lane at $t", 1, o.lane)
                lastLat?.let { worstStep = maxOf(worstStep, kotlin.math.abs(o.latM - it)) }
                lastLat = o.latM
            }
            t += 20
        }
        assertEquals(1, s.laneJumps)
        // the car doesn't jump on screen (it is where it was, relative to us)
        assertTrue("worst step $worstStep m", worstStep < .2f)
        // the filter saw no lateral motion
        val d = s.debugTracks().single()
        assertEquals(0f, d.vLatMps, .05f)
        assertEquals(3.6f, d.latRoadM, .05f)
    }

    @Test fun aMovedCarIsContinuedThoughItsOldSlotStillSendsItsId() {
        // car 7 in slot 2, closing in; it then shows up in slot 5 while slot 2 keeps re-sending id 7 (its id is read
        // only every few seconds) with the old position held, for a few scenes
        val s = RoadSmoother()
        fun long(t: Long) = 30f - 2f * t / 1000f
        var t = drive(s, 0, 3_000, accTarget = 7) { t -> listOf(obj(long(t), at = t, id = 7, slot = 2)) }
        val before = s.frame(t).single()
        val ghost = obj(long(3_000), at = 3_000, id = 7, slot = 2).copy(held = true)
        t = 3_500
        while (t <= 6_000) {
            s.update(listOf(ghost, obj(long(t), at = t, id = 7, slot = 5)), t, RoadTrack.RoadFrame(), 7)
            val shown = s.frame(t)
            assertEquals("one car 7 at $t", 1, shown.count { it.id == 7 })
            val o = shown.single()
            assertEquals(5, o.slot)
            assertEquals(1f, o.alpha, 0f)
            assertTrue(o.lead)
            assertNotNull("its filter carried over", o.relSpeedKmh)
            t += 500
        }
        assertEquals(1, s.movedTracks)
        assertEquals(5, s.leadSlot)
        assertEquals(before.longM - 5f, s.frame(6_000).single().longM, 1.5f)
        // the old slot re-sending the same (not newer) sample, not flagged held: stale as well
        val r = RoadSmoother()
        drive(r, 0, 2_000) { t -> listOf(obj(long(t), at = t, id = 8, slot = 1)) }
        val old = obj(long(2_000), at = 2_000, id = 8, slot = 1)
        r.update(listOf(old, obj(long(2_500), at = 2_500, id = 8, slot = 4)), 2_500)
        assertEquals(1, r.movedTracks)
        assertEquals(listOf(4), r.frame(2_500).map { it.slot })
        // first ambiguous (the old slot still sends fresh, fitting samples): a candidate with the id in the new slot;
        // then the old slot goes stale: the track moves there, replacing the candidate, nothing lost
        val c = RoadSmoother()
        drive(c, 0, 2_000) { t -> listOf(obj(20f, at = t, id = 9, slot = 1)) }
        c.update(listOf(obj(20f, at = 2_500, id = 9, slot = 1), obj(20.1f, at = 2_500, id = 9, slot = 3)), 2_500)
        assertEquals(0, c.movedTracks)
        c.update(listOf(obj(20f, at = 2_500, id = 9, slot = 1).copy(held = true), obj(20.1f, at = 3_000, id = 9, slot = 3)), 3_000)
        assertEquals(1, c.movedTracks)
        val sh = c.frame(3_000)
        assertEquals(listOf(3), sh.map { it.slot })
        assertEquals(1f, sh.single().alpha, 0f)
        // a car in the old slot that is clearly another one (a jump away) with the stale id: ambiguous, nothing moves
        val j = RoadSmoother()
        drive(j, 0, 2_000) { t -> listOf(obj(20f, at = t, id = 9, slot = 1)) }
        j.update(listOf(obj(20.1f, at = 2_500, id = 9, slot = 1), obj(60f, at = 2_500, id = 9, slot = 3)), 2_500)
        assertEquals(0, j.movedTracks)
    }
}
