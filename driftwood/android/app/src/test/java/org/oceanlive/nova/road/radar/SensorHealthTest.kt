package org.oceanlive.nova.road.radar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.road.RawSample
import org.oceanlive.nova.road.RoadProps
import org.oceanlive.nova.road.Status

/** Camera and radar data freshness from the reads the Road view already makes (SensorHealth). */
class SensorHealthTest {
    private val lane = RoadProps.Scene.LEFT_LANE_TYPE.name
    private val curve = RoadProps.Scene.LANE_CURVATURE.name
    private val pos = RoadProps.slot(1).longDist.name
    private fun ok(name: String, at: Long) = name to RawSample(name, "1", null, at)
    private fun err(name: String, at: Long) = name to RawSample(name, null, "timeout", at)

    @Test fun groups() {
        assertTrue(lane in SensorHealth.CAMERA && curve in SensorHealth.CAMERA)
        assertTrue(pos in SensorHealth.RADAR && RoadProps.Scene.OBJNR.name in SensorHealth.RADAR)
        assertTrue(SensorHealth.CAMERA.none { it in SensorHealth.RADAR })
    }

    @Test fun theNewestGoodReadCounts() {
        val raw = mapOf(ok(lane, 1_000), ok(curve, 4_000), err(RoadProps.Scene.RIGHT_LANE_TYPE.name, 4_900))
        assertEquals(1_000L, SensorHealth.newestAgeMs(raw, SensorHealth.CAMERA, 5_000))
        assertNull(SensorHealth.newestAgeMs(raw, SensorHealth.RADAR, 5_000))
    }

    @Test fun freshness() {
        assertEquals(SensorHealth.State.OK, SensorHealth.freshness(1_000, 3_000, 9_000, 60_000))
        assertEquals(SensorHealth.State.LATE, SensorHealth.freshness(5_000, 3_000, 9_000, 60_000))
        assertEquals(SensorHealth.State.STALE, SensorHealth.freshness(10_000, 3_000, 9_000, 60_000))
        assertEquals(SensorHealth.State.STALE, SensorHealth.freshness(null, 3_000, 9_000, 60_000))
        assertEquals("just started: nothing to say yet", SensorHealth.State.OFF, SensorHealth.freshness(null, 3_000, 9_000, 1_000))
    }

    @Test fun aCameraThatStopsReportingSaysSo() {
        val t = SensorHealth.Tracker()
        val start = 100_000L
        t.assess(emptyMap(), Status.OK, true, 20f, start)
        val h = t.assess(mapOf(ok(lane, start), ok(pos, start + 19_500)), Status.OK, true, 20f, start + 20_000)
        assertEquals(SensorHealth.State.STALE, h.camera)
        assertEquals(SensorHealth.State.OK, h.radar)
        assertEquals("Camera not reporting", h.note)
    }

    @Test fun noLanesAtSpeedForLongIsNoted() {
        val t = SensorHealth.Tracker()
        var now = 0L
        var h = SensorHealth.Health.OFF
        while (now <= SensorHealth.NO_LANES_MS + 1_000) {
            h = t.assess(mapOf(ok(lane, now), ok(pos, now)), Status.OK, false, 25f, now)
            if (now < SensorHealth.NO_LANES_MS) assertEquals(SensorHealth.State.OK, h.camera)
            now += 1_000
        }
        assertEquals(SensorHealth.State.NO_LANES, h.camera)
        assertEquals("Camera sees no lane lines", h.note)
        // slowing down (a car park has no lines) clears it
        assertEquals(SensorHealth.State.OK, t.assess(mapOf(ok(lane, now), ok(pos, now)), Status.OK, false, 2f, now).camera)
    }

    @Test fun aBusyRoadsSlowerCameraReadsAreNotAFault() {
        val t = SensorHealth.Tracker()
        val start = 100_000L
        t.assess(emptyMap(), Status.OK, true, 20f, start)
        // the poller stretched the curvature to 8 s and the lane widths and types further (then RoadScheduler.fit; now RoadSnapshot.PERIODS)
        val periods = mapOf(curve to 8_000L, lane to 24_000L, pos to 1_000L)
        val now = start + 30_000
        val raw = mapOf(ok(curve, now - 9_500), ok(pos, now))
        assertEquals(SensorHealth.State.OK, t.assess(raw, Status.OK, true, 20f, now, periods).camera)
        // with the fixed limits it would have been called stale
        assertEquals(SensorHealth.State.STALE, SensorHealth.Tracker().also { it.assess(emptyMap(), Status.OK, true, 20f, start) }
            .assess(raw, Status.OK, true, 20f, now).camera)
        // really silent (6 of its periods and more): not reporting
        assertEquals(SensorHealth.State.STALE, t.assess(mapOf(ok(curve, now - 50_000), ok(pos, now)), Status.OK, true, 20f, now, periods).camera)
    }

    @Test fun carOffOrNoBridgeSaysNothing() {
        val t = SensorHealth.Tracker()
        assertEquals(SensorHealth.Health.OFF, t.assess(emptyMap(), Status.PAUSED, false, null, 50_000))
        assertEquals(SensorHealth.Health.OFF, t.assess(emptyMap(), Status.NO_BRIDGE, false, null, 90_000))
        assertNull(SensorHealth.Health.OFF.note)
        assertNull(SensorHealth.Health.OK.note)
    }

    @Test fun theWorseFirst() {
        assertEquals("Camera not reporting \u00b7 Radar not reporting", SensorHealth.note(SensorHealth.State.STALE, SensorHealth.State.STALE))
        assertEquals("Radar not reporting", SensorHealth.note(SensorHealth.State.LATE, SensorHealth.State.STALE))
        assertEquals("Camera late", SensorHealth.note(SensorHealth.State.LATE, SensorHealth.State.OK))
    }

    @Test fun aFailedReadCountsFromTheGoodOneBeforeIt() {
        val t = SensorHealth.Tracker()
        val start = 100_000L
        t.assess(emptyMap(), Status.OK, true, 20f, start)
        // the last batch failed, 1 s after a good one: still fine, then late, then not reporting
        fun raw(now: Long) = mapOf(lane to RawSample(lane, null, "no response", now, okAtMs = start + 10_000),
            curve to RawSample(curve, null, "no response", now), ok(pos, now))
        assertEquals(SensorHealth.State.OK, t.assess(raw(start + 11_000), Status.OK, true, 20f, start + 11_000).camera)
        assertEquals(SensorHealth.State.LATE, t.assess(raw(start + 15_000), Status.OK, true, 20f, start + 15_000).camera)
        assertEquals(SensorHealth.State.STALE, t.assess(raw(start + 20_000), Status.OK, true, 20f, start + 20_000).camera)
        // a good read from before the view started doesn't end the grace early
        assertEquals(SensorHealth.State.OFF, SensorHealth.freshness(30_000, 3_000, 9_000, 1_000))
    }
}
