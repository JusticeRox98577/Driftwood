package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.road.ObjClass
import org.oceanlive.nova.road.RoadObject
import org.oceanlive.nova.road.RoadScene
import org.oceanlive.nova.road.RoadSmoother
import org.oceanlive.nova.road.Status
import org.oceanlive.nova.road.radar.RadarTracks

/** How often the Road view is drawn: 30 times a second while something moves, not at all while nothing does. */
class RoadFramesTest {
    /** The screen's loop (RoadMotion) with a clock of its own: snapshots every 250 ms, a look every 33 or 120 ms at most. */
    private class Screen(tracks: RadarTracks? = null) {
        val frames = RoadFrames(RoadSmoother(), tracks)
        var t = 0L
        var drawn = 0
        var looks = 0
        /** The largest step (m) between two pictures along the road, and the last picture's distance from the truth. */
        var step = 0f

        fun run(ms: Long, ego: Float? = 25f, cars: (Long) -> List<RoadObject>) {
            val end = t + ms
            var next = t
            var look = t
            var calm = true
            while (t < end) {
                var woken = false
                if (t >= next) { next += 250; woken = frames.feed(RoadScene(Status.OK, cars(t), egoSpeedMps = ego), t) }
                if (t >= look || woken && calm) {
                    looks++
                    val before = frames.shown
                    val moved = frames.step(t)
                    look = when (val w = frames.nextLookMs(moved)) { null -> Long.MAX_VALUE; RoadFrames.NEXT_MS -> t + 33; else -> t + w }
                    calm = look != t + 33                       // between two pictures the loop only waits
                    if (moved) {
                        drawn++
                        for (o in frames.shown) before.firstOrNull { it.slot == o.slot }?.let { step = maxOf(step, kotlin.math.abs(o.longM - it.longM)) }
                    }
                }
                t += 1
            }
        }
        /** Pictures drawn while [ms] pass. */
        fun drawnIn(ms: Long, ego: Float? = 25f, cars: (Long) -> List<RoadObject>): Int { val n = drawn; run(ms, ego, cars); return drawn - n }
    }

    private fun car(slot: Int, long: Float, lat: Float, at: Long) =
        RoadObject(slot, 10 + slot, long, lat, 1.8f, 4.4f, null, ObjClass.CAR, false, null, 90, at, posPeriodMs = 250)

    /** Three cars, as the reports of a drive have them: read in whole tenths of a metre. */
    private fun queue(t: Long) = listOf(car(1, 7f, 0.1f, t), car(2, 14f, 3.5f, t), car(3, -1f, -3.4f, t))

    @Test fun nothingMovesNothingIsDrawn() {
        for (tracks in listOf(null, RadarTracks())) {
            val s = Screen(tracks)
            s.run(5_000, ego = 0f) { queue(it) }
            assertEquals(3, s.frames.shown.size)
            assertEquals("a queue at the lights (it was 30 a second)", 0, s.drawnIn(10_000, ego = 0f) { queue(it) })
            // and it looks for something new a few times a second only
            val n = s.looks; s.run(10_000, ego = 0f) { queue(it) }
            assertTrue("${s.looks - n}", s.looks - n in 40..130)
        }
    }

    /** Behind a car at our own speed: its distance wavers by a tenth or two, and the picture follows that, not the clock. */
    @Test fun followingACarTakesFewPictures() {
        val s = Screen()
        val cars = { t: Long -> listOf(car(1, 30f + 0.1f * ((t / 250) % 3), 0.1f, t)) }
        s.run(5_000, cars = cars)
        val n = s.drawnIn(10_000, cars = cars)
        assertTrue("$n in 10 s (it was 300)", n < 100)
    }

    @Test fun whatMovesIsDrawnSmoothly() {
        val s = Screen()
        // closing in at 10 m/s from 90 m
        val cars = { t: Long -> listOf(car(1, 90f - 10f * t / 1000f, 0.1f, t)) }
        s.run(3_000, cars = cars)
        s.step = 0f
        val n = s.drawnIn(5_000, cars = cars)
        assertTrue("$n in 5 s", n in 130..152)
        assertTrue("steps of ${s.step} m", s.step < 0.6f)
        assertEquals(90f - 10f * s.t / 1000f, s.frames.shown.single().longM, 3f)
    }

    /** A car that comes, one that brakes and one that goes: the fades run to their end. */
    @Test fun fadesEnd() {
        val s = Screen(RadarTracks())
        s.run(2_000) { emptyList() }
        assertEquals("an empty road: nobody to draw", 0, s.drawn)
        assertEquals("and asleep after the first look", 1, s.looks)
        s.run(3_000) { listOf(car(1, 20f, 0.1f, it)) }
        assertEquals(1f, s.frames.shown.single().alpha, 0f)
        assertTrue(s.frames.label!!.isNotEmpty())
        s.run(2_000) { listOf(car(1, 20f, 0.1f, it).copy(brake = true)) }
        assertEquals(1f, s.frames.shown.single().brake, 0f)
        s.run(3_000) { emptyList() }
        assertTrue(s.frames.shown.isEmpty()); assertNull(s.frames.label); assertFalse(s.frames.busy)
    }

    @Test fun whatCountsAsAnotherPicture() {
        val a = RoadSmoother.Shown(1, 7, 20f, 0f, 1.8f, 4.4f, 1.5f, ObjClass.CAR, 0f, 0f, 1f, lane = 0)
        fun d(b: RoadSmoother.Shown) = RoadFrames.differs(a, b)
        assertFalse(d(a)); assertFalse(d(a.copy(longM = 20.02f))); assertFalse(d(a.copy(latM = 0.005f)))
        assertFalse("what isn't drawn", d(a.copy(relSpeedKmh = 3f, headingRad = .1f, frozen = true)))
        assertTrue(d(a.copy(longM = 20.2f))); assertTrue(d(a.copy(latM = 0.05f)))
        assertTrue(d(a.copy(slot = 2))); assertTrue(d(a.copy(cls = ObjClass.TRUCK))); assertTrue(d(a.copy(lead = true))); assertTrue(d(a.copy(cutIn = true)))
        assertFalse(d(a.copy(brake = 0.01f))); assertTrue(d(a.copy(brake = 0.05f)))
        assertTrue("the end of a fade", RoadFrames.differs(a.copy(alpha = 0.99f), a)); assertTrue(RoadFrames.differs(a.copy(brake = 0.01f), a))
        // far away the same move is smaller
        val far = a.copy(longM = 100f)
        assertFalse(RoadFrames.differs(far, far.copy(longM = 100.3f))); assertTrue(d(a.copy(longM = 20.3f)))
    }

    /** The page is composed again only for what it shows itself: the scene without where the others are and the time. */
    @Test fun thePageIgnoresWhatMoves() {
        val a = RoadScene(Status.OK, queue(1_000), atMs = 1_000, readsPerSec = 4f, egoSpeedMps = 20f, accPrimaryId = 11)
        val b = a.copy(objects = queue(1_250), atMs = 1_250, readsPerSec = 5f, egoSpeedMps = 21f)
        assertEquals(a.forPage(), b.forPage())
        assertEquals(3, a.forPage().around)
        // the cruise gap follows our speed: by the metre
        fun gap(m: Float) = a.copy(gap = org.oceanlive.nova.road.AccGap(2, m)).forPage()
        assertEquals(gap(33.8f), gap(34.3f)); assertFalse(gap(33.8f) == gap(35f))
        assertFalse(a.forPage() == RoadScene(Status.OK, queue(1_000).take(2)).forPage())
        assertFalse(a.forPage() == a.copy(status = Status.PAUSED).forPage())
    }
}
