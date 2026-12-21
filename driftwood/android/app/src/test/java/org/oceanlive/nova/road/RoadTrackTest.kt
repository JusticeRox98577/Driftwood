package org.oceanlive.nova.road

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadTrackTest {
    @Test fun plausibleMotion() {
        // sideways: 3 m/s plus 0.5 m of read noise
        assertTrue(RoadTrack.plausibleLat(0f, 1.9f, 500))
        assertFalse(RoadTrack.plausibleLat(0f, 2.1f, 500))
        assertTrue(RoadTrack.plausibleLat(3.6f, 3.2f, 0))             // noise between two reads at once
        assertFalse(RoadTrack.plausibleLat(2f, 8f, 1_000))             // the car's 2..8 m scatter: a jump
        // along the road: 70 m/s plus 2 m (oncoming traffic closes at both speeds added)
        assertTrue(RoadTrack.plausibleLong(7f, 26f, 500))
        assertFalse(RoadTrack.plausibleLong(26f, 0f, 250))             // a 0 between updates is no motion
        assertTrue(RoadTrack.plausibleLong(80f, 65f, 250))             // oncoming at 60 m/s, one snapshot later
        assertTrue(RoadTrack.plausibleLong(26f, 46f, 1_000))
        assertFalse(RoadTrack.plausibleLong(-20f, 60f, 1_000))
    }

    @Test fun consistentComparesOnlyTheAxesBothHave() {
        val a = RoadTrack.Sample(30f, 1_000, 0f, 1_000)
        assertTrue(RoadTrack.consistent(a, RoadTrack.Sample(31f, 1_500, null, 1_000)))
        assertFalse(RoadTrack.consistent(a, RoadTrack.Sample(31f, 1_500, 6f, 1_500)))
        assertFalse(RoadTrack.consistent(a, RoadTrack.Sample(80f, 1_500, null, 1_000)))
        assertTrue(RoadTrack.consistent(a, RoadTrack.Sample(null, 1_000, 1.2f, 1_400)))
    }

    @Test fun laneWidthFromTheCameraWhenValid() {
        assertEquals(RoadDecode.DEFAULT_LANE_WIDTH_M, RoadTrack.laneWidth(null), 0f)
        assertEquals(RoadDecode.DEFAULT_LANE_WIDTH_M, RoadTrack.laneWidth(Lanes.NONE.copy(laneWidthM = 3.1f)), 0f)
        assertEquals(3.1f, RoadTrack.laneWidth(Lanes.NONE.copy(laneWidthM = 3.1f, valid = true)), 0f)
        assertEquals(RoadDecode.DEFAULT_LANE_WIDTH_M, RoadTrack.laneWidth(Lanes.NONE.copy(laneWidthM = 9f, valid = true)), 0f)
    }

    @Test fun nearestLaneCentre() {
        val w = 3.6f
        assertEquals(0, RoadTrack.laneIndex(0.3f, w))
        assertEquals(0, RoadTrack.laneIndex(-1.7f, w))
        assertEquals(1, RoadTrack.laneIndex(1.9f, w))
        assertEquals(-1, RoadTrack.laneIndex(-3.0f, w))
        assertEquals(2, RoadTrack.laneIndex(7.9f, w))
        assertEquals(2, RoadTrack.laneIndex(15f, w))                   // at most two lanes over
        assertEquals(-2, RoadTrack.laneIndex(-15f, w))
        assertEquals(-7.2f, RoadTrack.laneCentre(-2, w), 1e-5f)
    }

    @Test fun laneSnapNeedsTwoSamplesInARow() {
        val w = 3.6f
        val l = RoadTrack.LaneSnap()
        assertNull(l.centre(w))
        l.sample(0.4f, w, 0)
        assertEquals(0f, l.centre(w)!!, 0f)
        l.sample(2.0f, w, 500)                                         // one: not yet
        assertEquals(0, l.lane)
        l.sample(0.9f, w, 1_000)                                       // back: the count starts again
        l.sample(2.2f, w, 1_500)
        assertEquals(0, l.lane)
        l.sample(3.9f, w, 2_000)                                       // the second in a row: switched
        assertEquals(1, l.lane)
        assertEquals(3.6f, l.centre(w)!!, 1e-5f)
        // the width changes: the same lane, its new centre
        assertEquals(3.2f, l.centre(3.2f)!!, 1e-5f)
        // a different new lane in between restarts the count
        l.sample(-0.2f, w, 2_500)                                      // candidate 0
        l.sample(7.5f, w, 3_000)                                       // candidate 2 (not 0's second)
        assertEquals(1, l.lane)
        l.sample(7.4f, w, 3_500)
        assertEquals(2, l.lane)
    }

    @Test fun laneSnapAlsoSwitchesAfterALoneSampleStandsLongEnough() {
        val w = 3.6f
        val l = RoadTrack.LaneSnap()
        l.sample(0f, w, 0)
        l.sample(-2.5f, w, 1_000)
        l.tick(1_000 + RoadTrack.LANE_SWITCH_MS - 1)
        assertEquals(0, l.lane)
        l.tick(1_000 + RoadTrack.LANE_SWITCH_MS)
        assertEquals(-1, l.lane)
        // nothing pending: ticking changes nothing
        l.tick(10_000)
        assertEquals(-1, l.lane)
    }

    @Test fun aLoneSampleOnASlowTierMustStandLongerThanItsReadGap() {
        val w = 3.6f
        val l = RoadTrack.LaneSnap()
        l.sample(0f, w, 0, 1_000f)
        l.sample(2.4f, w, 1_000, 1_000f)                               // reads 1 s apart: 0.8 s is too soon
        l.tick(1_000 + RoadTrack.LANE_SWITCH_MS)
        assertEquals(0, l.lane)
        l.sample(0.1f, w, 2_000, 1_000f)                               // answered by the next read: stays
        l.tick(10_000)
        assertEquals(0, l.lane)
        assertEquals(1_500L, RoadTrack.laneSwitchAfterMs(1_000f))
        assertEquals(RoadTrack.LANE_SWITCH_MS, RoadTrack.laneSwitchAfterMs(500f))
        // unanswered for 1.5 read gaps: switched
        l.sample(-2.5f, w, 3_000, 1_000f)
        l.tick(4_499)
        assertEquals(0, l.lane)
        l.tick(4_500)
        assertEquals(-1, l.lane)
    }

    @Test fun roadFrameSnapsAlongTheCurveAndOurOffset() {
        val c = 0.001f
        val f = RoadTrack.RoadFrame(3.6f, c, 0.5f)
        // a car at our lane's centre 60 m ahead on the curve: 0 in road coordinates
        val raw = 0.5f + 0.5f * c * 60f * 60f
        assertEquals(0f, f.toRoad(raw, 60f), 1e-4f)
        assertEquals(0, RoadTrack.laneIndex(f.toRoad(raw, 60f), 3.6f))
        assertEquals(1, RoadTrack.laneIndex(raw, 3.6f))                 // (straight snapping would put it a lane over)
        assertEquals(raw, f.fromRoad(0f, 60f), 1e-4f)
        // the frame from the camera: our offset only when it sees lines
        val lanes = Lanes(LineType.SOLID, LineType.DASHED, 1.2f, 2.4f, 3.6f, c, true)
        assertEquals(-0.6f, RoadTrack.roadFrame(lanes).laneCentreM, 1e-5f)
        assertEquals(c, RoadTrack.roadFrame(lanes).curvature1pm, 0f)
        assertEquals(0f, RoadTrack.roadFrame(lanes.copy(valid = false)).laneCentreM, 0f)
        assertEquals(RoadTrack.RoadFrame(), RoadTrack.roadFrame(null))
    }
}
