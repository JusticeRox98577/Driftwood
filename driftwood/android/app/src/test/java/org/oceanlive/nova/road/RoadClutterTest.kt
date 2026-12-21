package org.oceanlive.nova.road

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.VhalBridge

/**
 * What the car showed on 2026-12-18 (in town at night, cruise off): a fire hydrant at the roadside drawn as a car, two
 * slots carrying the same ID 8 at once, whole-metre distances behind "OK <value>" replies. Roadside clutter is hidden,
 * a duplicated id doesn't drive identity, and the bridge's values decode.
 */
class RoadClutterTest {
    private fun obj(long: Float, lat: Float, at: Long, id: Int? = 8, slot: Int = 1, cls: ObjClass = ObjClass.UNKNOWN,
                    length: Float = 4.4f, sizeKnown: Boolean = true) =
        RoadObject(slot, id, long, lat, 1.0f, length, 1.5f, cls, false, 0f, 14, at, sizeKnown = sizeKnown)

    /**
     * Feeds samples every [everyMs] from 0 to [to] (frames every 20 ms) with our speed [ego] (m/s, null: unknown) on
     * [frame]; [check] sees every frame's drawn objects. Distances are rounded to whole metres, as the car sends them.
     */
    private fun drive(s: RoadSmoother, to: Long, ego: Float?, frame: RoadTrack.RoadFrame = RoadTrack.RoadFrame(),
                      everyMs: Long = 500, objs: (Long) -> List<RoadObject>,
                      check: (Long, List<RoadSmoother.Shown>) -> Unit = { _, _ -> }) {
        var t = 0L
        while (t <= to) {
            if (t % everyMs == 0L) s.update(objs(t).map { it.copy(longM = kotlin.math.round(it.longM), latM = kotlin.math.round(it.latM)) },
                t, frame, null, ego)
            check(t, s.frame(t))
            t += 20
        }
    }

    // ---- pure pieces ----

    @Test fun groundSpeedIsOurSpeedPlusTheRelativeOne() {
        assertEquals(0f, RoadTrack.groundSpeedMps(12f, -12f)!!, 1e-6f)          // standing: we close in at our speed
        assertEquals(-24f, RoadTrack.groundSpeedMps(12f, -36f)!!, 1e-6f)        // oncoming
        assertNull(RoadTrack.groundSpeedMps(null, -12f))
        assertNull(RoadTrack.groundSpeedMps(Float.NaN, -12f))
    }

    @Test fun roadsideIsBeyondTheNextLanesOrTheRightEdge() {
        val f = RoadTrack.RoadFrame(3.6f)
        assertFalse(RoadTrack.roadside(0f, f))
        assertFalse(RoadTrack.roadside(-3.6f, f))                                // the next lane
        assertFalse(RoadTrack.roadside(5.3f, f))
        assertTrue(RoadTrack.roadside(-5.5f, f))                                 // beyond 1.5 lane widths
        assertTrue(RoadTrack.roadside(6f, f))
        assertFalse(RoadTrack.roadside(-4f, f))                                  // no edge known: the next lane
        val edged = f.copy(rightEdgeM = -1.8f)
        assertTrue(RoadTrack.roadside(-4f, edged))                               // beyond the solid right line
        assertFalse(RoadTrack.roadside(-2.4f, edged))                            // hugging the line: still on the road
        assertFalse(RoadTrack.roadside(4f, edged))                               // the edge is only on the right
        assertFalse(RoadTrack.roadside(Float.NaN, edged))
    }

    @Test fun aSolidRightLineIsTheRoadsEdgeOnlyWhenEnabled() {
        val solid = Lanes(LineType.DASHED, LineType.SOLID, 1.6f, 2.0f, 3.6f, 0f, true)
        // off by default: in town a solid line often separates driving lanes
        assertFalse(RoadTrack.RIGHT_SOLID_IS_EDGE)
        assertNull(RoadTrack.roadFrame(solid).rightEdgeM)
        assertEquals(-1.8f, RoadTrack.roadFrame(solid, rightSolidIsEdge = true).rightEdgeM!!, 1e-5f)
        assertNull(RoadTrack.roadFrame(solid.copy(rightType = LineType.DASHED), rightSolidIsEdge = true).rightEdgeM)
        assertNull(RoadTrack.roadFrame(solid.copy(valid = false), rightSolidIsEdge = true).rightEdgeM)
        assertNull(RoadTrack.roadFrame(Lanes.NONE).rightEdgeM)
        assertNull(RoadTrack.roadFrame(null).rightEdgeM)
    }

    @Test fun standingNeedsTwoWellKnownSamplesWhileWeMove() {
        val s = RoadTrack.Still()
        assertFalse(s.update(12f, -12f, 1f, 2))                                  // too few samples
        assertFalse(s.update(12f, -12f, 5f, 4))                                  // speed not known well
        assertFalse(s.decided)
        assertFalse(s.update(12f, -11.5f, 1f, 3))                                // one in a row: not yet
        assertFalse(s.decided)
        assertTrue(s.update(12f, -12.4f, 1f, 4))
        assertTrue(s.decided)
        // hysteresis: 3 m/s on the ground is still standing, 4 isn't
        assertTrue(s.update(12f, -9f, 1f, 5))
        assertFalse(s.update(12f, -8f, 1f, 6))
        // our speed unknown: everything forgotten
        assertTrue(s.decided)
        s.update(null, -12f, 1f, 7)
        assertFalse(s.on); assertFalse(s.decided)
    }

    @Test fun nothingIsStandingWhileWeAreStopped() {
        val s = RoadTrack.Still()
        // stopped at a light: a car stopped beside us has ground speed 0 too, but we can't tell it from the kerb
        repeat(5) { assertFalse(s.update(0.5f, 0f, 0.5f, 3 + it)) }
        assertFalse(s.decided)
        // driving along with a car at our speed: moving
        repeat(5) { assertFalse(s.update(12f, 0f, 0.5f, 10 + it)) }
        assertTrue(s.decided)
    }

    @Test fun clutterIsHiddenOnlyOffTheRoadAndWithOurSpeedKnown() {
        val standing = RoadTrack.Still().apply { update(12f, -12f, 1f, 3); update(12f, -12f, 1f, 4) }
        assertTrue(standing.on)
        val undecided = RoadTrack.Still()
        val moving = RoadTrack.Still().apply { update(12f, 0f, 1f, 3); update(12f, 0f, 1f, 4) }
        assertTrue(RoadTrack.hideAsClutter(12f, true, standing))
        assertFalse(RoadTrack.hideAsClutter(12f, false, standing))               // in a lane: a stopped car shows
        assertFalse(RoadTrack.hideAsClutter(null, true, standing))               // our speed unknown: as before
        assertTrue(RoadTrack.hideAsClutter(12f, true, undecided))                // not yet known: not flashed up first
        assertTrue(RoadTrack.hideAsClutter(12f, true, undecided, RoadTrack.UNDECIDED_HIDE_MS - 1))
        // ... but only for a while: a car two lanes over or oncoming is drawn even while undecided
        assertFalse(RoadTrack.hideAsClutter(12f, true, undecided, RoadTrack.UNDECIDED_HIDE_MS))
        assertFalse(RoadTrack.hideAsClutter(1f, true, undecided))                // stopped ourselves: shown
        assertFalse(RoadTrack.hideAsClutter(12f, true, moving))
    }

    @Test fun theLengthAloneNeverMakesAStandingRoadsideObjectACar() {
        assertEquals(ObjClass.UNKNOWN, RoadTrack.drawnClass(ObjClass.CAR, codeSeen = false, standing = true, isRoadside = true))
        // in a driving lane (ours, or the next one: a queue of stopped cars beside us) the length class stays
        assertEquals(ObjClass.CAR, RoadTrack.drawnClass(ObjClass.CAR, codeSeen = false, standing = true, isRoadside = false))
        assertEquals(ObjClass.CAR, RoadTrack.drawnClass(ObjClass.CAR, codeSeen = true, standing = true, isRoadside = true))
        assertEquals(ObjClass.CAR, RoadTrack.drawnClass(ObjClass.CAR, codeSeen = false, standing = false, isRoadside = true))
        val v = RoadTrack.ClassVote()
        v.add(ObjClass.UNKNOWN, 4.4f, 1f, true)
        assertEquals(ObjClass.CAR, v.cls)                                        // the length fallback
        assertFalse(v.codeSeen)
        v.add(ObjClass.CAR, 4.4f, 1f, true)
        assertTrue(v.codeSeen)
    }

    @Test fun duplicateIdsInOneScene() {
        // seen on the car: slots 1 and 2 both CONF 1, ID 8, at 51 m, lateral 1 and 3 m
        val scene = listOf(obj(51f, 1f, 0, id = 8, slot = 1), obj(51f, 3f, 0, id = 8, slot = 2))
        assertEquals(setOf(8), RoadTrack.duplicateIds(scene))
        assertTrue(RoadTrack.duplicateIds(listOf(obj(51f, 1f, 0, id = 8, slot = 1), obj(30f, 0f, 0, id = 9, slot = 2))).isEmpty())
        assertTrue(RoadTrack.duplicateIds(listOf(obj(51f, 1f, 0, id = 0, slot = 1), obj(30f, 0f, 0, id = 0, slot = 2))).isEmpty())
        assertTrue(RoadTrack.duplicateIds(listOf(obj(51f, 1f, 0, id = null, slot = 1), obj(30f, 0f, 0, id = null, slot = 2))).isEmpty())
        assertTrue(RoadTrack.duplicateIds(emptyList()).isEmpty())
        // the same id about the same place: maybe one object seen in two slots (it moved), not a duplicate
        assertTrue(RoadTrack.duplicateIds(listOf(obj(20f, 0f, 0, slot = 1), obj(20.1f, 0.5f, 0, slot = 3))).isEmpty())
        // a stale occurrence (the caller says it isn't fresh) doesn't count
        assertTrue(RoadTrack.duplicateIds(scene) { it.slot != 1 }.isEmpty())
    }

    @Test fun theShownStatusSaysOnlyRoadsideWhenOnlyClutterIsThere() {
        assertEquals(Status.OK, RoadDecode.shownStatus(Status.OK, null, 10_000))
        assertEquals(Status.OK, RoadDecode.shownStatus(Status.OK, 9_000, 10_000))       // not for 3 s yet
        assertEquals(Status.ONLY_ROADSIDE, RoadDecode.shownStatus(Status.OK, 7_000, 10_000))
        assertEquals(Status.NO_BRIDGE, RoadDecode.shownStatus(Status.NO_BRIDGE, 0, 10_000))
        assertEquals(12.5f, RoadDecode.egoSpeedMps(45.0)!!, 1e-4f)
        assertNull(RoadDecode.egoSpeedMps(null))
        assertNull(RoadDecode.egoSpeedMps(-3.0))
        assertNull(RoadDecode.egoSpeedMps(Double.NaN))
    }

    // ---- the smoother ----

    /** A hydrant 6 m to the right, we drive at 12 m/s toward it: it stands still on the ground. */
    private fun hydrant(t: Long, lat: Float = -6f) = obj(80f - 12f * t / 1000f, lat, t)

    @Test fun aHydrantBesideTheRoadIsNeverDrawn() {
        val s = RoadSmoother()
        var hiddenSince: Long? = null
        drive(s, 4_000, ego = 12f, objs = { t -> listOf(hydrant(t)) }) { t, shown ->
            assertTrue("drawn at $t: $shown", shown.isEmpty())
            if (hiddenSince == null) hiddenSince = s.onlyClutterSince
        }
        assertNotNull(s.onlyClutterSince)
        assertEquals(Status.ONLY_ROADSIDE, RoadDecode.shownStatus(Status.OK, s.onlyClutterSince, 4_000))
        val d = s.debugTracks().single()
        assertTrue(d.clutter)
        assertEquals(0f, d.groundMps!!, 2f)
        assertFalse("hidden clutter alone needs no frames", s.busy())
    }

    @Test fun beyondASolidRightLineTooEvenInTheNextLanesRange() {
        val s = RoadSmoother()
        drive(s, 4_000, ego = 12f, frame = RoadTrack.RoadFrame(3.6f, rightEdgeM = -1.8f),
            objs = { t -> listOf(hydrant(t, lat = -4f)) }) { t, shown -> assertTrue("drawn at $t", shown.isEmpty()) }
    }

    @Test fun withoutAnEdgeOneInTheNextLaneIsDrawnByItsLength() {
        // the hydrant at 4 m (one of its readings on the car), no edge line: in the next lane's range, where it can't
        // be told from a stopped car, so drawn as one would be (the documented trade-off in RoadTrack.drawnClass)
        val s = RoadSmoother()
        var last: List<RoadSmoother.Shown> = emptyList()
        drive(s, 4_000, ego = 12f, objs = { t -> listOf(hydrant(t, lat = -4f)) }) { _, shown -> last = shown }
        val o = last.single()
        assertEquals(-1, o.lane)
        assertEquals(ObjClass.CAR, o.cls)
        assertNull(s.onlyClutterSince)
    }

    @Test fun aStoppedCarInTheLaneToOurRightIsDrawnAsACarDespiteASolidLine() {
        // a queue at a light in the lane to our right, beyond a solid line (a turn lane): we drive past at 10 m/s.
        // It stands on the ground, unclassified, but it is in a driving lane: drawn, as a car.
        val solid = Lanes(LineType.DASHED, LineType.SOLID, 1.8f, 1.8f, 3.6f, 0f, true)
        val s = RoadSmoother()
        var last: List<RoadSmoother.Shown> = emptyList()
        drive(s, 4_000, ego = 10f, frame = RoadTrack.roadFrame(solid),
            objs = { t -> listOf(obj(70f - 10f * t / 1000f, -3.5f, t)) }) { _, shown -> last = shown }
        val o = last.single()
        assertEquals(-1, o.lane)
        assertEquals(ObjClass.CAR, o.cls)
        assertFalse(s.debugTracks().single().clutter)
        assertNull(s.onlyClutterSince)
    }

    @Test fun ourSpeedUnknownDrawsItAsBefore() {
        val s = RoadSmoother()
        var last: List<RoadSmoother.Shown> = emptyList()
        drive(s, 4_000, ego = null, objs = { t -> listOf(hydrant(t)) }) { _, shown -> last = shown }
        assertEquals(1, last.size)
        assertEquals(ObjClass.CAR, last.single().cls)                            // the length fallback, as before
        assertNull(s.onlyClutterSince)
    }

    @Test fun aStoppedCarAheadInOurLaneIsDrawn() {
        val s = RoadSmoother()
        var last: List<RoadSmoother.Shown> = emptyList()
        drive(s, 4_000, ego = 12f, objs = { t -> listOf(obj(80f - 12f * t / 1000f, 0f, t)) }) { _, shown -> last = shown }
        val o = last.single()
        assertEquals(0, o.lane)
        assertEquals(ObjClass.CAR, o.cls)
        assertTrue(o.lead)
    }

    @Test fun aCarDrivingFarToTheSideIsDrawnOnceKnownMoving() {
        val s = RoadSmoother()
        var firstShown: Long? = null
        drive(s, 4_000, ego = 12f, objs = { t -> listOf(obj(30f, -6f, t)) }) { t, shown ->
            if (shown.isNotEmpty() && firstShown == null) firstShown = t
        }
        assertNotNull("never drawn", firstShown)
        assertTrue("drawn at $firstShown", firstShown!! <= 2_500)
        assertFalse(s.debugTracks().single().clutter)
    }

    @Test fun aClutterTrackForgottenOnceGone() {
        val s = RoadSmoother()
        drive(s, 3_000, ego = 12f, objs = { t -> listOf(hydrant(t)) })
        s.update(emptyList(), 3_100, RoadTrack.RoadFrame(), null, 12f)
        s.frame(3_100)
        assertTrue(s.debugTracks().isEmpty())
        assertNull(s.onlyClutterSince)
    }

    // ---- ids that are not unique ----

    @Test fun twoSlotsWithTheSameIdDontMoveATrack() {
        // slots 1 and 2 both report ID 8 (51 m; 1 m and 3 m left), each tracked; then slot 2 empties and slot 3
        // reports ID 8 at 1.2 m: the id identifies nothing, so no track moves (before, slot 2's track could jump to
        // slot 3, by the map's order); slot 3 is its own object, slot 2's track fades out
        val s = RoadSmoother()
        var t = 0L
        while (t <= 2_000) {
            s.update(listOf(obj(51f, 1f, t, slot = 1), obj(51f, 3f, t, slot = 2)), t); s.frame(t); t += 500
        }
        assertEquals(listOf(1, 2), s.debugTracks().map { it.slot })
        while (t <= 4_000) {
            s.update(listOf(obj(51f, 1f, t, slot = 1), obj(51f, 1.2f, t, slot = 3)), t); s.frame(t); t += 500
        }
        assertEquals(0, s.movedTracks)
        val tracks = s.debugTracks()
        assertEquals(1f, tracks.first { it.slot == 1 }.latRoadM, 0.05f)         // slot 1's track is still where it was
        assertTrue(tracks.first { it.slot == 3 }.confirmed)                      // slot 3: its own, confirmed by position
        assertTrue(tracks.first { it.slot == 3 }.longUpdates <= 5)               // not slot 2's filter carried over
        for (k in 1..20) s.frame(t + 200L * k)
        assertTrue(s.debugTracks().none { it.slot == 2 })
    }

    @Test fun aDuplicatedIdIsCaughtWhenTheSlotsArriveInTurn() {
        // as the poller does it: one property read at a time, a scene every 100 ms, so each update brings a new
        // sample for one slot only. Slot 1 tracks ID 8 at (51, 1); then slot 2 shows ID 8 at (51, 3) while slot 1's
        // sample is a little older: still two live objects with the same id, so slot 1's track must not jump to slot 2.
        val s = RoadSmoother()
        var t = 0L
        while (t <= 2_000) { s.update(listOf(obj(51f, 1f, t, slot = 1)), t); s.frame(t); t += 500 }
        assertTrue(s.debugTracks().single().confirmed)
        var slot1At = 2_000L
        var slot2At = -1L
        while (t <= 4_000) {
            // staggered: slot 2's sample, then 100 ms later slot 1's, each in its own update
            slot2At = t
            s.update(listOf(obj(51f, 1f, slot1At, slot = 1), obj(51f, 3f, slot2At, slot = 2)), t); s.frame(t)
            slot1At = t + 100
            s.update(listOf(obj(51f, 1f, slot1At, slot = 1), obj(51f, 3f, slot2At, slot = 2)), t + 100); s.frame(t + 100)
            t += 500
        }
        assertEquals(0, s.movedTracks)
        val tracks = s.debugTracks()
        assertEquals(1f, tracks.first { it.slot == 1 }.latRoadM, 0.05f)
        assertTrue(tracks.any { it.slot == 2 })
    }

    @Test fun aHeldSlotRepeatingItsIdIsNoDuplicate() {
        val moved = listOf(obj(51f, 1f, 0, slot = 1).copy(held = true), obj(51f, 1f, 500, slot = 3))
        assertTrue(RoadTrack.duplicateIds(moved).isEmpty())
    }

    @Test fun aDuplicatedIdDoesntStartANewTrack() {
        // slot 2 tracks an object with id 5; then slots 1 and 2 both report ID 8: slot 2's id changed, but a duplicated
        // id says nothing about identity, so its track carries on by position (no candidate gap, nothing blinks)
        val s = RoadSmoother()
        var t = 0L
        while (t <= 2_000) { s.update(listOf(obj(51f, 3f, t, id = 5, slot = 2)), t); s.frame(t); t += 500 }
        val before = s.debugTracks().single()
        assertTrue(before.confirmed)
        while (t <= 4_000) {
            s.update(listOf(obj(51f, 1f, t, id = 8, slot = 1), obj(51f, 3f, t, id = 8, slot = 2)), t)
            val shown = s.frame(t)
            assertNotNull("slot 2 blinked out at $t", shown.firstOrNull { it.slot == 2 })
            t += 500
        }
        val slot2 = s.debugTracks().first { it.slot == 2 }
        assertEquals(5, slot2.id)                                                // kept: 8 identifies nothing
        assertTrue(slot2.longUpdates > before.longUpdates)                       // the same filter, carried on
        assertEquals(0, s.movedTracks)
    }

    @Test fun aUniqueIdStillMovesItsTrack() {
        // unchanged behaviour for a real unique id: slot 1's car shows up in slot 3 with the same id
        val s = RoadSmoother()
        var t = 0L
        while (t <= 2_000) { s.update(listOf(obj(30f, 0f, t, id = 21, slot = 1)), t); s.frame(t); t += 500 }
        s.update(listOf(obj(30f, 0f, 2_000, id = 21, slot = 1).copy(held = true), obj(30f, 0f, 2_500, id = 21, slot = 3)), 2_500)
        assertEquals(1, s.movedTracks)
    }

    // ---- the bridge's replies ----

    @Test fun okRepliesAndWholeMetresDecode() {
        assertEquals(VhalBridge.Result.Ok("51.0"), VhalBridge.parse("OK 51.0"))
        assertEquals(VhalBridge.Result.Ok("8"), VhalBridge.parse("OK 8"))
        val sl = RoadProps.slot(1)
        fun v(reply: String) = (VhalBridge.parse(reply) as VhalBridge.Result.Ok).value!!
        for (long in listOf("OK 51.0", "OK 51")) {
            val raw = mapOf(sl.longDist.name to v(long), sl.latDist.name to v("OK 4.0"),
                sl.longSign.name to v("OK 0"), sl.latSign.name to v("OK 0"),
                sl.conf.name to v("OK 1"), sl.id.name to v("OK 8"))
            val o = RoadDecode.decodeObject(sl, raw, 1_000).obj!!
            assertEquals(51f, o.longM, 0f)
            assertEquals(4f, o.latM, 0f)
            assertEquals(8, o.id)
            assertFalse(o.sizeKnown)
        }
        // the empty slots: CONF 0, ID 0, positions 0
        val empty = mapOf(sl.longDist.name to v("OK 0.0"), sl.latDist.name to v("OK 0.0"), sl.conf.name to v("OK 0"),
            sl.id.name to v("OK 0"))
        val d = RoadDecode.decodeObject(sl, empty, 1_000)
        assertNull(d.obj)
        assertFalse(RoadDecode.knownId(0))
    }
}
