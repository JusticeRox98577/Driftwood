package org.oceanlive.nova.road

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RoadTrack's extra information per object: relative speed, time to reach, cutting in, a steadier class, the lead car. */
class RoadTrackInfoTest {
    @Test fun relativeSpeedOnlyOnceKnown() {
        assertEquals(-18f, RoadTrack.relSpeedKmh(-5f, 1f, 3)!!, 1e-4f)
        assertEquals(36f, RoadTrack.relSpeedKmh(10f, 1f, 2)!!, 1e-4f)
        assertNull(RoadTrack.relSpeedKmh(-5f, 1f, 1))                          // one sample: no speed
        assertNull(RoadTrack.relSpeedKmh(-5f, RoadTrack.REL_SPEED_MAX_STD_MPS + .1f, 5))
        assertNull(RoadTrack.relSpeedKmh(Float.NaN, 1f, 5))
    }

    @Test fun timeToReachOnlyWhenClosingAndPlausible() {
        assertEquals(5f, RoadTrack.timeToReach(20f, -4f, .5f, 5)!!, 1e-4f)
        assertNull(RoadTrack.timeToReach(20f, 2f, .5f, 5))                      // pulling away
        assertNull(RoadTrack.timeToReach(20f, -.5f, .5f, 5))                    // barely closing
        assertNull(RoadTrack.timeToReach(-5f, -4f, .5f, 5))                     // behind
        assertNull(RoadTrack.timeToReach(100f, -4f, .5f, 5))                    // 25 s away: not worth a number
        assertNull(RoadTrack.timeToReach(20f, -4f, 3f, 5))                      // speed not known well
        assertNull(RoadTrack.timeToReach(20f, -4f, .5f, 2))                     // too few samples
    }

    // the lateral filter's steady covariance at 0.5 s reads (R_LAT 1 m, ACC_LAT 0.7): var x, cov, var v
    private val px = .445f; private val pc = .261f; private val pv = .357f
    private fun RoadTrack.CutIn.at(lane: Int?, long: Float, lat: Float, v: Float, n: Int, p00: Float = px, p01: Float = pc,
                                   p11: Float = pv) = update(lane, long, lat, v, p00, p01, p11, n, 3.6f)

    @Test fun cuttingInIsTheJointSignificanceOfMovedAndSpeed() {
        assertEquals(0f, RoadTrack.cutInD2(0f, 0f, px, pc, pv), 1e-6f)
        // moved and speed together in the direction noise also takes them (correlated): little evidence
        assertTrue(RoadTrack.cutInD2(1f, 1f, px, pc, pv) < 4f)
        // well over toward us and still moving: strong evidence
        assertTrue(RoadTrack.cutInD2(2.7f, 1.5f, px, pc, pv) >= RoadTrack.CUT_IN_D2)
        // a degenerate covariance says nothing
        assertEquals(0f, RoadTrack.cutInD2(3f, 1f, 1f, 1f, 1f), 0f)
    }

    @Test fun cuttingInNeedsTwoSignificantSamplesTowardUsAndHasHysteresis() {
        val c = RoadTrack.CutIn()
        // in the left lane (1) at 20 m, still: nothing
        for (k in 0..3) assertFalse(c.at(1, 20f, 3.6f, 0f, 3 + k))
        // moving toward us at 1 m/s but only 1 m off its lane's centre: within the noise, nothing
        repeat(3) { assertFalse(c.at(1, 20f, 2.6f, -1f, 8 + it)) }
        // well over toward us and still moving (drawn in our lane already, just in from the left): on at the second
        assertFalse(c.at(0, 20f, .9f, -1.5f, 11))
        assertTrue(c.at(0, 20f, .85f, -1.5f, 12))
        // slower but over the off threshold: stays on (hysteresis)
        assertTrue(c.at(0, 20f, .7f, -.3f, 13))
        // within the centre band: it is in, off
        assertFalse(c.at(0, 20f, .4f, -.6f, 14))
        // from the right lane (-1) toward us is + (leftward)
        val r = RoadTrack.CutIn()
        r.at(-1, 10f, -.9f, 1.5f, 5)
        assertTrue(r.at(-1, 10f, -.85f, 1.5f, 6))
        assertFalse(r.at(-1, 10f, -.8f, .1f, 7))                               // stopped moving: off
        // moving away from us never counts
        val a = RoadTrack.CutIn()
        repeat(5) { assertFalse(a.at(1, 20f, 4f, .9f, 5 + it)) }
    }

    @Test fun cuttingInOnlyNearFromTheNextLaneAndWhenSignificant() {
        val far = RoadTrack.CutIn()
        repeat(4) { assertFalse(far.at(1, 55f, .9f, -1.5f, 5 + it)) }          // beyond 40 m
        val ours = RoadTrack.CutIn()
        repeat(4) { assertFalse(ours.at(0, 20f, .9f, -1.5f, 5 + it)) }         // in our lane all along: not coming in
        val twoOver = RoadTrack.CutIn()
        repeat(4) { assertFalse(twoOver.at(2, 20f, 5f, -1.5f, 5 + it)) }       // two lanes over
        val unsure = RoadTrack.CutIn()                                         // the filter unsure: not significant
        repeat(4) { assertFalse(unsure.at(1, 20f, .9f, -1.5f, 5 + it, p00 = 2f, p01 = 0f, p11 = 2f)) }
        val young = RoadTrack.CutIn()
        assertFalse(young.at(1, 20f, .9f, -1.5f, 1)); assertFalse(young.at(1, 20f, .9f, -1.5f, 2))
        // drawn in our lane too long ago: no longer "coming from the next lane"
        val late = RoadTrack.CutIn()
        late.at(1, 20f, 3.6f, 0f, 3)
        repeat(RoadTrack.CUT_IN_LATE_SAMPLES) { late.at(0, 20f, 1.5f, 0f, 4 + it) }
        repeat(3) { assertFalse(late.at(0, 20f, .9f, -1.5f, 20 + it)) }
        // out of range between samples: off at once; reset forgets the side
        val c = RoadTrack.CutIn()
        c.at(1, 20f, .9f, -1.5f, 5); c.at(1, 20f, .85f, -1.5f, 6)
        assertTrue(c.on)
        c.check(45f)
        assertFalse(c.on)
        c.at(1, 20f, .9f, -1.5f, 7); c.at(1, 20f, .85f, -1.5f, 8)
        assertTrue(c.on)
        c.reset()
        assertFalse(c.on)
    }

    @Test fun aCarSteadyInTheNextLaneWithMetreNoiseIsNeverCuttingIn() {
        // the filter's own model: 1 m Gaussian lateral noise, a car holding its lane (left, +1), read every 0.25, 0.5,
        // 1 and 2 s for an hour each (seeded)
        for (gapMs in longArrayOf(250, 500, 1_000, 2_000)) {
            val rnd = java.util.Random(7L + gapMs)
            val kf = RoadKalman.Filter()
            val c = RoadTrack.CutIn()
            val snap = RoadTrack.LaneSnap()
            var t = 0L
            var on = 0
            while (t <= 3_600_000L) {
                val z = 3.6f + rnd.nextGaussian().toFloat() * RoadKalman.R_LAT_M
                kf.lat.update(z, t)
                snap.sample(z, 3.6f, t, gapMs.toFloat())
                val a = kf.lat
                if (c.update(snap.lane, 20f, a.x, a.v, a.p00, a.p01, a.p11, a.updates, 3.6f)) on++
                t += gapMs
            }
            assertEquals("gap $gapMs ms", 0, on)
        }
    }

    @Test fun aSteadierClassFromTheHistory() {
        // the class code says nothing; the car's 4.4 m length says car (its width 1.0 has an unknown scale)
        val v = RoadTrack.ClassVote()
        v.add(ObjClass.UNKNOWN, 4.4f, 1.0f, sizeKnown = true)
        assertEquals(ObjClass.CAR, v.cls)
        assertEquals(4.4f, v.lengthM!!, 1e-5f)
        // one odd code doesn't flip it; a steady new one does
        v.add(ObjClass.TRUCK, 4.4f, 1f, true)
        assertEquals(ObjClass.CAR, v.cls)
        repeat(4) { v.add(ObjClass.TRUCK, 4.4f, 1f, true) }
        assertEquals(ObjClass.TRUCK, v.cls)
        // a default size (not sent) never votes by size
        val d = RoadTrack.ClassVote()
        d.add(ObjClass.UNKNOWN, 4.6f, 1.85f, sizeKnown = false)
        assertEquals(ObjClass.UNKNOWN, d.cls)
        assertNull(d.lengthM)
        // unknown first, then known: the known class takes over as soon as it leads
        val u = RoadTrack.ClassVote()
        u.add(ObjClass.UNKNOWN, 0f, 0f, false)
        u.add(ObjClass.CAR, 4.5f, 1.8f, true)
        assertEquals(ObjClass.CAR, u.cls)
        // the length is averaged: one stray reading of 9 m doesn't make a car a truck
        val s = RoadTrack.ClassVote()
        repeat(5) { s.add(ObjClass.UNKNOWN, 4.4f, 1f, true) }
        s.add(ObjClass.UNKNOWN, 9f, 1f, true)
        assertEquals(ObjClass.CAR, s.cls)
    }

    @Test fun sizeClasses() {
        assertEquals(ObjClass.CAR, RoadDecode.sizeClass(4.4f, 1.0f))
        assertEquals(ObjClass.TRUCK, RoadDecode.sizeClass(9f, null))
        assertEquals(ObjClass.MOTO, RoadDecode.sizeClass(2.0f, 0.8f))
        assertEquals(ObjClass.UNKNOWN, RoadDecode.sizeClass(2.8f, 2f))
        assertEquals(ObjClass.UNKNOWN, RoadDecode.sizeClass(null, 1f))
    }

    private fun shown(slot: Int, id: Int?, long: Float, lane: Int?, alpha: Float = 1f) =
        RoadSmoother.Shown(slot, id, long, 0f, 1.8f, 4.5f, 1.5f, ObjClass.CAR, 0f, 0f, alpha, lane = lane)

    @Test fun theLeadCarIsTheCruisesTargetElseTheNearestAheadInOurLane() {
        val list = listOf(shown(1, 11, 60f, 0), shown(2, 12, 25f, 0), shown(3, 13, 12f, 1), shown(4, 14, -6f, 0))
        // by the cruise's target id
        assertEquals(0, RoadTrack.pickLead(list, 11))
        assertEquals(2, RoadTrack.pickLead(list, 13))                   // even in another lane (the cruise knows best)
        // no target, an id nobody has, or id 0 (none): the nearest ahead in our lane
        assertEquals(1, RoadTrack.pickLead(list, null))
        assertEquals(1, RoadTrack.pickLead(list, 99))
        assertEquals(1, RoadTrack.pickLead(list, 0))
        // the target behind us is no lead
        assertEquals(1, RoadTrack.pickLead(list, 14))
        // nothing ahead in our lane: none
        assertNull(RoadTrack.pickLead(listOf(shown(3, 13, 12f, 1), shown(4, 14, -6f, 0)), null))
        // a faded-out one doesn't count
        assertNull(RoadTrack.pickLead(listOf(shown(2, 12, 25f, 0, alpha = 0f)), null))
        assertNull(RoadTrack.pickLead(emptyList(), 11))
    }

    @Test fun aFreshTargetBeatsAFrozenGhostWithTheSameId() {
        // a car moved slots: the old slot still carries its id (frozen), the new one is live; far to near
        val ghost = shown(2, 7, 30f, 0).copy(frozen = true)
        val live = shown(5, 7, 25f, 0)
        assertEquals(1, RoadTrack.pickLead(listOf(ghost, live), 7))
        assertEquals(0, RoadTrack.pickLead(listOf(live.copy(longM = 31f), ghost), 7))
        // two live ones: the lead so far, then the nearer
        val a = shown(1, 7, 30f, 0); val b = shown(3, 7, 20f, 0)
        assertEquals(1, RoadTrack.pickLead(listOf(a, b), 7))
        assertEquals(0, RoadTrack.pickLead(listOf(a, b), 7, prevSlot = 1))
    }

    @Test fun theLeadHoldsThroughATogglingTargetAndCloseRivals() {
        val h = RoadTrack.LeadHold()
        val far = shown(1, 21, 30f, 0); val near = shown(2, 22, 18f, 0)
        val list = listOf(far, near)
        // the cruise follows 21: at once
        assertEquals(0, h.update(list, 21, 0))
        assertEquals(1, h.slot)
        // the 1 Hz target read toggles to 0 (none) for a second: the fallback (nearest, slot 2) doesn't take over
        for (t in 0L..1_000L step 100) assertEquals(0, h.update(list, 0, 1_000 + t))
        // back to 21: still slot 1, nothing hopped
        assertEquals(0, h.update(list, 21, 2_100))
        // the target stays 0: the fallback takes over only after LEAD_SWITCH_MS
        assertEquals(0, h.update(list, 0, 3_000))
        assertEquals(0, h.update(list, 0, 3_000 + RoadTrack.LEAD_SWITCH_MS - 1))
        assertEquals(1, h.update(list, 0, 3_000 + RoadTrack.LEAD_SWITCH_MS))
        assertEquals(2, h.slot)
        // two cars in our lane about equally near swapping order: no hop for a while
        val x = shown(3, 31, 20.2f, 0); val y = shown(4, 32, 20f, 0)
        val g = RoadTrack.LeadHold()
        assertEquals(1, g.update(listOf(x, y), null, 0))                     // slot 4, nearer
        var hops = 0
        var last = g.slot
        for (k in 1..15) {
            val l = if (k % 2 == 0) listOf(x, y) else listOf(x.copy(longM = 19.8f), y)
            g.update(l, null, k * 100L)
            if (g.slot != last) hops++
            last = g.slot
        }
        assertEquals(0, hops)
        // the lead gone: the next pick at once
        assertEquals(0, g.update(listOf(x), null, 1_600))
        assertEquals(3, g.slot)
        g.clear(); assertNull(g.slot)
    }
}
