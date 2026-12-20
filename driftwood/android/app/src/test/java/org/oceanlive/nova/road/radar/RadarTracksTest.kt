package org.oceanlive.nova.road.radar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.road.ObjClass
import org.oceanlive.nova.road.RoadObject
import org.oceanlive.nova.road.RoadSmoother
import org.oceanlive.nova.road.RoadTrack

/** Track association (id, else nearest neighbour), steady shapes and eased tints (RadarTracks), and smooth motion. */
class RadarTracksTest {
    private fun s(slot: Int, id: Int?, long: Float, lat: Float = 0f, cls: ObjClass = ObjClass.CAR, h: Float = 1.45f,
                  rel: Float? = null, ttc: Float? = null) =
        RoadSmoother.Shown(slot, id, long, lat, 1.8f, 4.6f, h, cls, 0f, 0f, 1f, relSpeedKmh = rel, timeToReachS = ttc)

    @Test fun anIdKeepsItsTrackAcrossSlots() {
        val t = RadarTracks()
        t.update(listOf(s(1, 7, 30f), s(2, 8, 50f, 3.6f)), 20f, 0)
        val a = t.trackOf(0); val b = t.trackOf(1)
        // id 7 moved to slot 5 and 12 m away (a jump the nearest neighbour wouldn't follow): the same track
        t.update(listOf(s(2, 8, 50f, 3.6f), s(5, 7, 18f)), 20f, 33)
        assertEquals(b, t.trackOf(0))
        assertEquals(a, t.trackOf(1))
        assertEquals(2, t.started)
    }

    @Test fun aReusedIdFarAwayIsANewObject() {
        val t = RadarTracks()
        t.update(listOf(s(1, 7, 50f, cls = ObjClass.TRUCK, h = 3.4f)), 20f, 0)
        assertEquals(RadarShape.TRUCK, t.shapeOf(0))
        // driver assist gives the lorry's id to a pedestrian 40 m nearer: a new track with its own shape at once
        t.update(listOf(s(1, 7, 10f, 2f, cls = ObjClass.PED)), 20f, 33)
        assertEquals(2, t.started)
        assertEquals(RadarShape.PED, t.shapeOf(0))
    }

    @Test fun withoutIdsTheNearestNeighbourFollows() {
        val t = RadarTracks()
        var long = 40f
        t.update(listOf(s(1, null, long), s(2, null, long, 3.6f)), 25f, 0)
        val first = t.trackOf(0); val second = t.trackOf(1)
        for (f in 1..200) {
            long -= 0.15f
            // the list order changes too: association is by position, not index
            val list = if (f % 2 == 0) listOf(s(1, null, long), s(2, null, long + 0.1f, 3.6f)) else listOf(s(2, null, long + 0.1f, 3.6f), s(1, null, long))
            t.update(list, 25f, f * 33L)
            val i = if (f % 2 == 0) 0 else 1
            assertEquals(first, t.trackOf(i))
            assertEquals(second, t.trackOf(1 - i))
        }
        assertEquals(2, t.started)
    }

    @Test fun somethingFarFromEveryTrackIsNew() {
        val t = RadarTracks()
        t.update(listOf(s(1, null, 20f)), null, 0)
        t.update(listOf(s(1, null, 20.5f), s(2, null, 60f)), null, 33)
        assertEquals(2, t.started)
        assertNotEquals(t.trackOf(0), t.trackOf(1))
    }

    @Test fun anotherIdIsAnotherObjectEvenNearby() {
        val t = RadarTracks()
        t.update(listOf(s(1, 7, 20f)), null, 0)
        t.update(listOf(s(1, 9, 20.2f)), null, 33)
        assertEquals(2, t.started)
    }

    @Test fun unseenTracksAreLetGo() {
        val t = RadarTracks()
        t.update(listOf(s(1, 7, 20f)), null, 0)
        t.update(emptyList(), null, 1_000)
        assertEquals(1, t.size)
        t.update(emptyList(), null, 1_000 + RadarTracks.DROP_MS + 1)
        assertEquals(0, t.size)
    }

    @Test fun theShapeChangesOnlyAfterHolding() {
        val t = RadarTracks()
        t.update(listOf(s(1, 7, 20f, h = 1.45f)), null, 0)
        assertEquals(RadarShape.SEDAN, t.shapeOf(0))
        // a single taller reading: still a saloon
        t.update(listOf(s(1, 7, 20f, h = 1.7f)), null, 100)
        t.update(listOf(s(1, 7, 20f, h = 1.45f)), null, 200)
        assertEquals(RadarShape.SEDAN, t.shapeOf(0))
        // taller for longer than the hold: an SUV
        var now = 300L
        while (now < 300 + RadarTracks.SHAPE_HOLD_MS) { t.update(listOf(s(1, 7, 20f, h = 1.7f)), null, now); assertEquals(RadarShape.SEDAN, t.shapeOf(0)); now += 100 }
        t.update(listOf(s(1, 7, 20f, h = 1.7f)), null, now)
        assertEquals(RadarShape.SUV, t.shapeOf(0))
    }

    @Test fun theTintEasesAndAppearsAtOnceForANewFastCloser() {
        val t = RadarTracks()
        t.update(listOf(s(1, 7, 15f, rel = -40f, ttc = 1.4f)), 20f, 0)
        assertEquals("new and closing fast: red at once", 2f, t.tintOf(0), 1e-4f)
        t.update(listOf(s(2, 8, 60f, rel = -2f, ttc = null)), 20f, 33)
        assertEquals(0f, t.tintOf(0), 0f)
        // a calm car starts closing fast: the tint rises over a few frames, never jumps
        val u = RadarTracks()
        var last = 0f
        for (f in 0..30) {
            u.update(listOf(s(1, 7, 20f, rel = if (f == 0) -2f else -40f, ttc = if (f == 0) null else 1.8f)), 20f, f * 33L)
            val now = u.tintOf(0)
            assertTrue("no jump: $last -> $now", now - last <= 0.6f)
            assertTrue(now >= last)
            last = now
        }
        assertEquals(2f, last, 0.05f)
    }

    @Test fun beyondTheCapacityTheCallerPicks() {
        val t = RadarTracks(capacity = 2)
        t.update(listOf(s(1, 1, 10f), s(2, 2, 20f), s(3, 3, 30f)), null, 0)
        assertEquals(null, t.shapeOf(2))
        assertEquals(0f, t.tintOf(2), 0f)
    }

    /** Smooth motion: samples twice a second, frames 30 times a second, no jump between frames, a gentle fade in. */
    @Test fun positionsMoveSmoothlyBetweenSamples() {
        val smoother = RoadSmoother()
        val tracks = RadarTracks()
        val road = RoadTrack.RoadFrame()
        var lastLong: Float? = null
        var lastAlpha = 0f
        var maxStep = 0f
        var t = 0L
        var next = 0L
        while (t <= 6_000L) {
            if (t >= next) {
                next += 500L
                // closing in at 5 m/s from 40 m
                val long = 40f - 5f * t / 1000f
                smoother.update(listOf(RoadObject(1, 7, long, 0.1f, 1.8f, 4.6f, 1.5f, ObjClass.CAR, false, 0f, 90, t)), t, road, null, 25f)
            }
            val shown = smoother.frame(t)
            tracks.update(shown, 25f, t)
            shown.singleOrNull()?.let { o ->
                lastLong?.let { maxStep = maxOf(maxStep, kotlin.math.abs(o.longM - it)) }
                lastLong = o.longM
                assertTrue("fades in, never flickers: $lastAlpha -> ${o.alpha}", o.alpha >= lastAlpha - 1e-4f)
                lastAlpha = o.alpha
                assertEquals(RadarShape.SEDAN, tracks.shapeOf(0))
            }
            t += 33L
        }
        assertTrue("drawn", lastLong != null)
        assertEquals(1f, lastAlpha, 1e-3f)
        // 5 m/s is 0.165 m a frame; without interpolation it would jump 2.5 m at each sample
        assertTrue("largest step between frames $maxStep m", maxStep < 0.8f)
        assertEquals(1, tracks.started)
    }
}
