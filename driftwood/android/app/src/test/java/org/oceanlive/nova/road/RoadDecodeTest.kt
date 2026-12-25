package org.oceanlive.nova.road

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadDecodeTest {
    private val s1 = RoadProps.slot(1)
    private val sc = RoadProps.Scene

    private fun slot(long: String? = "20.0", lat: String? = "1.5", longSign: String? = "0", latSign: String? = "1",
                     width: String? = "1.8", length: String? = "4.5", conf: String? = "90", cls: String? = "1",
                     brake: String? = "0", height: String? = null, id: String? = "7", heading: String? = null): Map<String, String> {
        val m = HashMap<String, String>()
        fun put(p: org.oceanlive.nova.icc.VhalProps.Prop, v: String?) { if (v != null) m[p.name] = v }
        put(s1.longDist, long); put(s1.latDist, lat); put(s1.longSign, longSign); put(s1.latSign, latSign)
        put(s1.width, width); put(s1.length, length); put(s1.conf, conf); put(s1.classification, cls)
        put(s1.brakeLight, brake); put(s1.height, height); put(s1.id, id); put(s1.heading, heading)
        return m
    }

    private fun decode(m: Map<String, String>) = RoadDecode.decodeObject(s1, m, 123L)

    @Test fun aPlainCarAhead() {
        val o = decode(slot()).obj!!
        assertEquals(1, o.slot)
        assertEquals(7, o.id)
        assertEquals(20f, o.longM, 1e-4f)
        assertEquals(1.5f, o.latM, 1e-4f)          // sign code 1: to the left, + in Driftwood
        assertEquals(ObjClass.CAR, o.cls)
        assertFalse(o.brake)
        assertEquals(90, o.conf)
        assertEquals(123L, o.lastSeenMs)
    }

    @Test fun signCodes() {
        assertEquals(-20f, decode(slot(longSign = "1")).obj!!.longM, 1e-4f)
        assertEquals(1.5f, decode(slot(latSign = "1")).obj!!.latM, 1e-4f)          // left
        assertEquals(-1.5f, decode(slot(latSign = "0")).obj!!.latM, 1e-4f)         // right
        // an unknown sign code: not drawn
        assertNull(decode(slot(latSign = "2")).obj)
        assertEquals("unknown sign code (lat: 2)", decode(slot(latSign = "2")).reason)
        // a missing sign: not drawn yet
        assertNull(decode(slot(longSign = null)).obj)
        assertEquals("no sign (long)", decode(slot(longSign = null)).reason)
        // a negative magnitude is trusted as it is, whatever the code
        assertEquals(2.5f, decode(slot(lat = "-2.5", latSign = "0")).obj!!.latM, 1e-4f)
        assertEquals(2.5f, decode(slot(lat = "-2.5", latSign = null)).obj!!.latM, 1e-4f)
        assertEquals(3f, RoadDecode.signed(3f, 0)!!, 0f)
        assertEquals(-3f, RoadDecode.signed(3f, 1)!!, 0f)
        assertNull(RoadDecode.signed(3f, 7))
        assertNull(RoadDecode.signed(3f, null))
        assertEquals(0f, RoadDecode.signed(0f, null)!!, 0f)
    }

    @Test fun anAllZeroSlotIsNoPhantomCar() {
        // the catalog's (and the emulator's) untouched defaults
        val d = decode(slot(long = "0.0", lat = "0.0", width = "0.0", length = "0.0", conf = "0", cls = "0", id = "0"))
        assertNull(d.obj)
        assertEquals(RoadDecode.EMPTY_ALL_ZERO, d.reason)
        assertFalse(d.hardReject)                                  // nothing there is no rejection
        assertNull(decode(slot(long = null)).obj)
        assertFalse(decode(slot(long = null)).hardReject)          // not read yet is not a rejection
    }

    @Test fun outOfRangeIsRejected() {
        assertNull(decode(slot(long = "250")).obj)
        assertNull(decode(slot(long = "31", longSign = "1")).obj)       // too far behind
        assertNotNull(decode(slot(long = "25", longSign = "1")).obj)    // beside / just behind is fine
        assertNull(decode(slot(lat = "20")).obj)
        assertNotNull(decode(slot(lat = "19.9")).obj)
        // an implausible size is ignored (the class's default drawn), never a reason to drop the object
        assertEquals(RoadDecode.defaultWidth(ObjClass.CAR), decode(slot(width = "5")).obj!!.widthM, 0f)
        assertEquals("width 5.0 m ignored", decode(slot(width = "5")).note)
        assertNotNull(decode(slot(width = "0.2")).obj)
        assertEquals(RoadDecode.defaultLength(ObjClass.CAR), decode(slot(length = "25")).obj!!.lengthM, 0f)
        assertNull(decode(slot(height = "9")).obj!!.heightM)
        assertEquals(1.5f, decode(slot(height = "1.5")).obj!!.heightM!!, 0f)
        assertTrue(decode(slot(long = "250")).reason!!.startsWith("distance out of range"))
        assertNull(decode(slot(long = "NaN")).obj)
        assertNull(decode(slot(long = "abc")).obj)
    }

    @Test fun sizesNotGivenUseTheClassDefaults() {
        val o = decode(slot(width = "0.0", length = null)).obj!!
        assertEquals(RoadDecode.defaultWidth(ObjClass.CAR), o.widthM, 0f)
        assertEquals(RoadDecode.defaultLength(ObjClass.CAR), o.lengthM, 0f)
        assertNull(o.heightM)
    }

    /** Values read from the car (2026-12-18): a real object, CONF level 1, class 0, width 1.0, sign 1. */
    @Test fun aRealObjectFromTheCarIsDrawn() {
        val o = decode(slot(long = "26.0", lat = "2.0", longSign = "1", latSign = "1", width = "1.0", length = null,
            conf = "1", cls = "0")).obj
        assertNotNull(o)
        assertNotNull(decode(slot(long = "51.0", lat = "5.0", conf = "1", cls = "0", width = "1.0")).obj)
    }

    /** On the car the position drops to 0 between updates while the size and level stay: the slot is still occupied. */
    @Test fun slotStillOccupiedWhileThePositionReadsZero() {
        assertTrue(RoadDecode.slotOccupied(s1, slot(long = "0.0", lat = "0.0", width = "1.0", length = "4.4", conf = "1")))
        assertFalse(RoadDecode.slotOccupied(s1, slot(long = "0.0", lat = "0.0", width = "0.0", length = "0.0", conf = "0", cls = "9")))
    }

    /**
     * On the car one axis can read 0 between updates while the other still holds the object's value: that axis keeps
     * its last value (with its old read time: nothing new for the smoother), never jumps to 0. A real 0 is drawn.
     */
    @Test fun aZeroBetweenUpdatesKeepsThatAxis() {
        val last = RoadDecode.Last(26f, 800, 3.1f, 800)
        // the distance reads 0 while the object was 26 m ahead: it stays at 26 m, the lateral is new
        val o = RoadDecode.decodeObject(s1, slot(long = "0.0", lat = "3.0", width = "1.0", length = "4.4", conf = "1"), 1_000, last)
        assertEquals(26f, o.obj!!.longM, 0f)
        assertEquals(800L, o.obj!!.longAtMs)
        assertEquals(3.0f, o.obj!!.latM, 1e-5f)
        assertEquals(1_000L, o.obj!!.latAtMs)
        assertEquals("distance 0 between updates: kept", o.note)
        // the lateral reads 0 while the object was 4 m to the side: not a jump into our lane
        val o2 = RoadDecode.decodeObject(s1, slot(long = "46.0", lat = "0.0", width = "1.0", length = "4.4", conf = "1"), 1_300,
            RoadDecode.Last(45f, 1_000, 4f, 1_000)).obj!!
        assertEquals(4f, o2.latM, 0f)
        assertEquals(46f, o2.longM, 0f)
        // both 0 in an occupied slot: between updates; in an emptied one (size 0, conf 0, class 9): empty
        assertEquals(RoadDecode.POSITION_BETWEEN_UPDATES, decode(slot(long = "0.0", lat = "0.0", width = "1.0", length = "4.4", conf = "1")).reason)
        assertEquals(RoadDecode.EMPTY_MARKER, decode(slot(long = "0.0", lat = "0.0", width = "0.0", length = "0.0", conf = "0", cls = "9")).reason)
        // a real 0: the lateral of a car that was already near our centre line, the distance of one passing beside us
        assertNotNull(RoadDecode.decodeObject(s1, slot(long = "46.0", lat = "0.0"), 1_300, RoadDecode.Last(45f, 1_000, 0.3f, 1_000)).obj)
        assertNotNull(RoadDecode.decodeObject(s1, slot(long = "0.0", lat = "3.4"), 1_300, RoadDecode.Last(1.2f, 1_000, 3.4f, 1_000)).obj)
    }

    /** A held axis is only held for a moment: a distance that stays 0 for longer is not kept from a stale read forever. */
    @Test fun aHeldAxisExpires() {
        val m = slot(long = "0.0", lat = "3.0", width = "1.0", length = "4.4", conf = "1")
        val last = RoadDecode.Last(26f, 1_000, 3.1f, 2_900)
        assertNotNull(RoadDecode.decodeObject(s1, m, 1_000 + RoadDecode.AXIS_HOLD_MAX_MS, last).obj)
        val d = RoadDecode.decodeObject(s1, m, 1_001 + RoadDecode.AXIS_HOLD_MAX_MS, last)
        assertNull(d.obj)
        assertEquals(RoadDecode.POSITION_BETWEEN_UPDATES, d.reason)
    }

    /** The owner's "car directly ahead not shown": a lead car whose lateral reads exactly 0 is drawn, first read or not. */
    @Test fun aCarStraightAheadWithLateralZeroIsDrawn() {
        val o = decode(slot(long = "18.0", lat = "0.0", width = "1.0", length = "4.4", conf = "1", cls = "0", id = "12")).obj!!
        assertEquals(18f, o.longM, 0f)
        assertEquals(0f, o.latM, 0f)
        assertNull(decode(slot(long = "18.0", lat = "0.0")).reason)
        assertFalse(decode(slot(long = "18.0", lat = "0.0")).hardReject)
        // and one level with us in the next lane (distance 0)
        assertEquals(0f, decode(slot(long = "0.0", lat = "3.5", length = "4.4")).obj!!.longM, 0f)
    }

    /** An emptied slot can read class 9 with its last position still there: nothing is drawn from it. */
    @Test fun classNineWithNoSizeIsAnEmptySlot() {
        val d = decode(slot(long = "31.0", lat = "2.0", width = "0.0", length = "0.0", conf = "0", cls = "9", id = "0"))
        assertNull(d.obj)
        assertEquals(RoadDecode.EMPTY_MARKER, d.reason)
        assertFalse(RoadDecode.slotOccupied(s1, slot(long = "0.0", lat = "0.0", width = "0.0", length = "0.0", conf = "0", cls = "9", id = "4")))
        // class 9 with a size is not the empty marker (unverified code): by its size
        assertNotNull(decode(slot(cls = "9", length = "4.4")).obj)
        assertEquals("empty", RoadDecode.describe(s1.classification.name, "9"))
        // a known id alone says the slot holds something (its position may read 0 between updates)
        assertTrue(RoadDecode.slotOccupied(s1, slot(long = "0.0", lat = "0.0", width = "0.0", length = "0.0", conf = "0", cls = "0", id = "4")))
    }

    @Test fun zeroIsDropoutRule() {
        assertTrue(RoadDecode.zeroIsDropout(0f, 26f, RoadDecode.ZERO_REAL_LONG_M))
        assertTrue(RoadDecode.zeroIsDropout(0f, -4f, RoadDecode.ZERO_REAL_LAT_M))
        assertFalse(RoadDecode.zeroIsDropout(0f, 0.4f, RoadDecode.ZERO_REAL_LAT_M))
        assertFalse(RoadDecode.zeroIsDropout(0f, null, RoadDecode.ZERO_REAL_LAT_M))   // nothing before: taken as read
        assertFalse(RoadDecode.zeroIsDropout(0.1f, 26f, RoadDecode.ZERO_REAL_LONG_M))
    }

    @Test fun confidenceIsDisplayOnly() {
        // never a veto (its scale is unverified; Fisker's own view never reads it)
        for (c in listOf("1", "8", "20", "39", "40", "63", "255")) assertNotNull("conf $c", decode(slot(conf = c)).obj)
        assertEquals(20, decode(slot(conf = "20")).obj!!.conf)
        assertNotNull(decode(slot(conf = null)).obj)              // not read: no veto
        assertNotNull(decode(slot(conf = "0")).obj)               // 0: not given
        assertEquals(100, RoadDecode.confPct(7))                  // a small scale: 0..7
        assertEquals(42, RoadDecode.confPct(3))
        assertNotNull(decode(slot(conf = "2")).obj)               // a small level counts as detected (seen on the car)
        assertEquals(100, RoadDecode.confPct(250))
        assertNull(RoadDecode.confPct(-1))
    }

    @Test fun classesAndTheSizeFallback() {
        assertEquals(ObjClass.TRUCK, decode(slot(cls = "2", length = "12")).obj!!.cls)
        assertEquals(ObjClass.MOTO, decode(slot(cls = "3", width = "0.8", length = "2.1")).obj!!.cls)
        assertEquals(ObjClass.PED, decode(slot(cls = "4", width = "0.6", length = "0.6")).obj!!.cls)
        // an unknown code: by size
        assertEquals(ObjClass.TRUCK, decode(slot(cls = "99", length = "9")).obj!!.cls)
        assertEquals(ObjClass.MOTO, decode(slot(cls = "99", width = "0.7", length = "2.0")).obj!!.cls)
        assertEquals(ObjClass.UNKNOWN, decode(slot(cls = "99")).obj!!.cls)
        assertEquals(ObjClass.UNKNOWN, decode(slot(cls = null)).obj!!.cls)
    }

    @Test fun brakeLightAndHeading() {
        assertTrue(decode(slot(brake = "1")).obj!!.brake)
        assertFalse(decode(slot(brake = "2")).obj!!.brake)        // invalid
        assertFalse(decode(slot(brake = null)).obj!!.brake)
        assertEquals(0.2f, decode(slot(heading = "0.2")).obj!!.headingRad!!, 1e-5f)
        assertEquals(0f, decode(slot(heading = "1.5")).obj!!.headingRad!!, 0f)   // too much: kept straight
        assertNull(decode(slot(heading = null)).obj!!.headingRad)
    }

    @Test fun theBendIsARadius() {
        assertEquals(0f, RoadDecode.curvature(null), 0f)
        assertEquals("straight", 0f, RoadDecode.curvature(0), 0f)
        assertEquals("to the left", 0.002f, RoadDecode.curvature(500), 1e-7f)
        assertEquals("to the right", -0.002f, RoadDecode.curvature(-500), 1e-7f)
        assertEquals("two's complement", -0.002f, RoadDecode.curvature(65536 - 500), 1e-7f)
        assertEquals("a gentle bend is a gentle one", 1f / 900, RoadDecode.curvature(900), 1e-7f)
        assertEquals("tighter than 100 m: not believed", 0f, RoadDecode.curvature(50), 0f)
        for (none in listOf(3_150, 3_200, -3_150, Int.MIN_VALUE, Int.MAX_VALUE)) assertEquals("$none", 0f, RoadDecode.curvature(none), 0f)
    }

    @Test fun lanes() {
        val none = RoadDecode.decodeLanes(emptyMap())
        assertFalse(none.valid)
        assertEquals(RoadDecode.DEFAULT_LANE_WIDTH_M, none.laneWidthM, 0f)
        // the catalog defaults: nothing valid
        assertFalse(RoadDecode.decodeLanes(mapOf(sc.LEFT_LANE_TYPE.name to "0", sc.RIGHT_LANE_TYPE.name to "0",
            sc.LEFT_LANE_WIDTH.name to "0.0", sc.RIGHT_LANE_WIDTH.name to "0.0", sc.REAL_LANE_WIDTH.name to "0.0")).valid)
        val l = RoadDecode.decodeLanes(mapOf(sc.LEFT_LANE_TYPE.name to "2", sc.RIGHT_LANE_TYPE.name to "1",
            sc.LEFT_LANE_WIDTH.name to "1.6", sc.RIGHT_LANE_WIDTH.name to "2.0", sc.REAL_LANE_WIDTH.name to "3.6",
            sc.LANE_CURVATURE.name to "2000"))
        assertTrue(l.valid)
        assertEquals(LineType.DASHED, l.leftType)
        assertEquals(LineType.SOLID, l.rightType)
        assertEquals(1.6f, l.leftOffsetM, 1e-5f)                // half-widths: where the car sits in its lane
        assertEquals(2.0f, l.rightOffsetM, 1e-5f)
        assertEquals(3.6f, l.laneWidthM, 1e-5f)
        assertEquals(0.0005f, l.curvature1pm, 1e-7f)
        // both look like full widths: lines at +-width/2
        val full = RoadDecode.decodeLanes(mapOf(sc.LEFT_LANE_WIDTH.name to "3.5", sc.RIGHT_LANE_WIDTH.name to "3.5"))
        assertEquals(1.75f, full.leftOffsetM, 1e-5f)
        assertEquals(3.5f, full.laneWidthM, 1e-5f)
        // unknown type: drawn faint
        assertEquals(LineType.UNKNOWN, RoadDecode.decodeLanes(mapOf(sc.LEFT_LANE_TYPE.name to "9")).leftType)
        assertEquals(LineType.DOUBLE, RoadDecode.decodeLanes(mapOf(sc.LEFT_LANE_TYPE.name to "3")).leftType)
        // a nonsense real width falls back
        assertEquals(RoadDecode.DEFAULT_LANE_WIDTH_M, RoadDecode.decodeLanes(mapOf(sc.REAL_LANE_WIDTH.name to "12")).laneWidthM, 0f)
    }

    @Test fun cruiseGap() {
        val gap = mapOf(sc.ACC_GAP.name to "2")
        assertNull(RoadDecode.decodeGap(gap, null))                 // speed unknown
        assertNull(RoadDecode.decodeGap(gap, 0.0))
        assertNull(RoadDecode.decodeGap(mapOf(sc.ACC_GAP.name to "0"), 100.0))
        assertNull(RoadDecode.decodeGap(mapOf(sc.ACC_GAP.name to "7"), 100.0))
        val g = RoadDecode.decodeGap(gap, 90.0)!!                  // 25 m/s x 1.4 s
        assertEquals(2, g.level)
        assertEquals(35f, g.lengthM, 1e-3f)
        assertEquals(8f, RoadDecode.decodeGap(gap, 5.0)!!.lengthM, 0f)
        assertEquals(80f, RoadDecode.decodeGap(mapOf(sc.ACC_GAP.name to "4"), 200.0)!!.lengthM, 0f)
    }

    @Test fun construction() {
        assertNull(RoadDecode.decodeConstruction(emptyMap()))
        assertNull(RoadDecode.decodeConstruction(mapOf(sc.CONSTRUCTION_TYPE.name to "0")))
        val c = RoadDecode.decodeConstruction(mapOf(sc.CONSTRUCTION_TYPE.name to "1", sc.CONSTRUCTION_DIST.name to "45"))!!
        assertEquals("cones", c.type)
        assertEquals(45f, c.distM!!, 0f)
        assertNull(RoadDecode.decodeConstruction(mapOf(sc.CONSTRUCTION_TYPE.name to "2", sc.CONSTRUCTION_DIST.name to "900"))!!.distM)
    }

    @Test fun objectCount() {
        assertEquals(3, RoadDecode.objectCount(mapOf(sc.OBJNR.name to "3")))
        assertNull(RoadDecode.objectCount(mapOf(sc.OBJNR.name to "40")))
        assertNull(RoadDecode.objectCount(emptyMap()))
    }

    @Test fun status() {
        fun st(up: Boolean = true, paused: Boolean = false, read: Boolean = true, n: Int = 0, last: Long? = null, now: Long = 10_000) =
            RoadDecode.sceneStatus(up, paused, read, n, last, 5_000, now)
        assertEquals(Status.PAUSED, st(paused = true, up = false))
        assertEquals(Status.NO_BRIDGE, st(up = false))
        assertEquals(Status.WAITING, st(read = false))
        assertEquals(Status.OK, st(n = 2))
        assertEquals(Status.NO_OBJECTS, st(now = 8_000))                   // 3 s since the start, nothing
        assertEquals(Status.WAITING, st(now = 6_000))                      // too soon to say
        assertEquals(Status.OK, st(last = 9_000))                          // just lost: keep calm
        assertEquals(Status.NO_OBJECTS, st(last = 6_000))
    }

    @Test fun describeForTheDebugPanel() {
        assertEquals("DASHED", RoadDecode.describe(sc.LEFT_LANE_TYPE.name, "2"))
        assertEquals("-", RoadDecode.describe(s1.latSign.name, "1"))
        assertEquals("brake on", RoadDecode.describe(s1.brakeLight.name, "1"))
        assertEquals("CAR", RoadDecode.describe(s1.classification.name, "1"))
        assertEquals("gap 2", RoadDecode.describe(sc.ACC_GAP.name, "2"))
        assertEquals("", RoadDecode.describe(s1.longDist.name, "12"))
        assertEquals("", RoadDecode.describe(s1.longDist.name, null))
    }

    // ---- one snapshot per slot ----

    @Test fun bothAxesComeFromTheSnapshotTime() {
        val o = RoadDecode.decodeObject(s1, slot(), 10_000).obj!!
        assertEquals(10_000L, o.longAtMs)
        assertEquals(10_000L, o.latAtMs)
        assertEquals(10_000L, o.lastSeenMs)
    }

    @Test fun nothingOverlapsOurOwnCar() {
        val d = decode(slot(long = "1.0", lat = "0.2"))
        assertNull(d.obj)
        assertEquals("overlaps our car", d.reason)
        assertTrue(d.hardReject)
        // right beside us, in the next lane: fine
        assertNotNull(decode(slot(long = "1.0", lat = "3.4")).obj)
    }

    // ---- the honest status, the cruise's targets and state ----

    @Test fun readsFailingIsItsOwnStatus() {
        // bridge up, every read failing for 3 s: "Driver assist data unavailable", not "no vehicles"
        assertTrue(RoadDecode.readsFailing(errorsInRow = 12, lastOkAt = null, startedAt = 0, now = 3_000))
        assertTrue(RoadDecode.readsFailing(5, lastOkAt = 1_000, startedAt = 0, now = 4_000))
        assertFalse(RoadDecode.readsFailing(4, lastOkAt = null, startedAt = 0, now = 9_000))        // a few errors: no
        assertFalse(RoadDecode.readsFailing(20, lastOkAt = 2_000, startedAt = 0, now = 4_000))      // good read just now
        assertFalse(RoadDecode.readsFailing(0, lastOkAt = null, startedAt = 0, now = 9_000))
        fun st(failing: Boolean, up: Boolean = true, paused: Boolean = false, n: Int = 0) =
            RoadDecode.sceneStatus(up, paused, true, n, null, 0, 10_000, failing)
        assertEquals(Status.READS_FAILING, st(true))
        assertEquals(Status.READS_FAILING, st(true, n = 1))
        assertEquals(Status.NO_BRIDGE, st(true, up = false))                  // the bridge missing says that
        assertEquals(Status.PAUSED, st(true, paused = true))
        assertEquals(Status.NO_OBJECTS, st(false))
        // never read anything and failing: failing, not "connecting"
        assertEquals(Status.READS_FAILING, RoadDecode.sceneStatus(true, false, false, 0, null, 0, 10_000, true))
    }

    @Test fun theCruiseHintOnlyWithNothingShownAndTheCruiseOff() {
        assertTrue(RoadDecode.accHint(Status.NO_OBJECTS, AccState.OFF))
        assertFalse(RoadDecode.accHint(Status.NO_OBJECTS, AccState.ON))
        assertFalse(RoadDecode.accHint(Status.NO_OBJECTS, AccState.UNKNOWN))
        assertFalse(RoadDecode.accHint(Status.OK, AccState.OFF))
        assertFalse(RoadDecode.accHint(Status.READS_FAILING, AccState.OFF))
    }

    @Test fun theCruisesTargetsAndState() {
        val m = mapOf(sc.ACC_PRIMARY_TARGET.name to "17", sc.ACC_SECOND_TARGET.name to "0", sc.ACC_STATE.name to "0")
        assertEquals(17, RoadDecode.accTargetId(m, sc.ACC_PRIMARY_TARGET))
        assertNull(RoadDecode.accTargetId(m, sc.ACC_SECOND_TARGET))              // 0: no target
        assertNull(RoadDecode.accTargetId(emptyMap(), sc.ACC_PRIMARY_TARGET))
        assertEquals(AccState.OFF, RoadDecode.accState(m))
        assertEquals(AccState.ON, RoadDecode.accState(mapOf(sc.ACC_STATE.name to "3")))
        assertEquals(AccState.UNKNOWN, RoadDecode.accState(emptyMap()))
        assertEquals(AccState.UNKNOWN, RoadDecode.accState(mapOf(sc.ACC_STATE.name to "x")))
        assertTrue(RoadDecode.knownId(4)); assertFalse(RoadDecode.knownId(0)); assertFalse(RoadDecode.knownId(null))
        assertEquals("acc off", RoadDecode.describe(sc.ACC_STATE.name, "0"))
        assertEquals("acc on", RoadDecode.describe(sc.ACC_STATE.name, "2"))
        assertEquals("target id 17", RoadDecode.describe(sc.ACC_PRIMARY_TARGET.name, "17"))
        assertEquals("none", RoadDecode.describe(sc.ACC_SECOND_TARGET.name, "0"))
    }

    @Test fun theDecodedObjectSaysWhetherItsLengthWasSent() {
        val sent = RoadDecode.decodeObject(s1, mapOf(s1.longDist.name to "20", s1.latDist.name to "0.5",
            s1.longSign.name to "0", s1.latSign.name to "0", s1.length.name to "4.4", s1.conf.name to "1"), 0).obj!!
        assertTrue(sent.sizeKnown)
        assertEquals(4.4f, sent.lengthM, 1e-5f)
        val notSent = RoadDecode.decodeObject(s1, mapOf(s1.longDist.name to "20", s1.latDist.name to "0.5",
            s1.longSign.name to "0", s1.latSign.name to "0", s1.length.name to "0", s1.conf.name to "1"), 0).obj!!
        assertFalse(notSent.sizeKnown)
    }
}
