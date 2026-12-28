package org.oceanlive.nova.road

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.VhalProps
import org.oceanlive.nova.road.radar.RadarCamera
import java.util.Locale
import kotlin.math.abs

/** Left is left: every value with a side, from what the car sends to where it is on the screen, in both drawings. */
class RoadSidesTest {
    private val sc = RoadProps.Scene

    /** A road with a dashed line 1.6 m to our left and a solid one 2.0 m to our right (we are left of the middle). */
    private val lines = mapOf(sc.LEFT_LANE_TYPE.name to "2", sc.RIGHT_LANE_TYPE.name to "1", sc.LEFT_LANE_WIDTH.name to "1.6",
        sc.RIGHT_LANE_WIDTH.name to "2.0", sc.REAL_LANE_WIDTH.name to "3.6", sc.LANE_CURVATURE.name to "0")

    /** An object as the car sends it: [side] metres with the code 0 for the right and 1 for the left. */
    private fun car(slot: Int, ahead: Float, side: Float, left: Boolean, id: Int = 10 + slot): Map<String, String> {
        val s = RoadProps.slot(slot)
        return mapOf(s.id.name to "$id", s.classification.name to "1", s.conf.name to "1", s.length.name to "4.4", s.width.name to "1.8",
            s.longDist.name to "%.2f".format(Locale.ROOT, abs(ahead)), s.longSign.name to if (ahead < 0f) "1" else "0",
            s.latDist.name to "%.2f".format(Locale.ROOT, side), s.latSign.name to if (left) "1" else "0")
    }

    private fun decode(slot: Int, raw: Map<String, String>, swapped: Boolean = false) =
        RoadDecode.decodeObject(RoadProps.slot(slot), raw, 1_000, swapped = swapped).obj!!

    /** The codes themselves, as in docs/vhal-confirmed.md: whoever turns one of them round has to have seen it on a car. */
    @Test fun theCodesOfTheCar() {
        fun at(slot: Int, side: String, front: String): Pair<Float, Float>? = RoadDecode.decodeObject(RoadProps.slot(slot), mapOf("FISKER_BUS2_ADAS_OBJ${slot}_ID" to "7",
            "FISKER_BUS2_ADAS_OBJ${slot}_CLASSIFICATION" to "1", "FISKER_BUS2_ADAS_OBJ${slot}_CONF" to "1", "FISKER_BUS2_ADAS_OBJ${slot}_LONGDIST" to "20.0",
            "FISKER_BUS2_ADAS_OBJ${slot}_LATDIST" to "3.5", "FISKER_BUS2_ADAS_OBJ${slot}_LATDISTSIGN" to side, "FISKER_BUS2_ADAS_OBJ${slot}_LONGDISTSIGN" to front), 1_000).obj?.let { it.latM to it.longM }
        for (slot in 1..RoadProps.SLOT_COUNT) {
            assertEquals("0: right, ahead", -3.5f to 20f, at(slot, "0", "0")); assertEquals("1: left", 3.5f to 20f, at(slot, "1", "0")); assertEquals("1: behind", -3.5f to -20f, at(slot, "0", "1"))
            for (n in listOf("2", "-1", "255")) { assertNull(at(slot, n, "0")); assertNull(at(slot, "0", n)) }
        }
        assertEquals("OBJ1's, as the car numbers it", 557847385, RoadProps.slot(1).latSign.id)
    }

    @Test fun aCarOnTheRightIsOnTheRight() {
        val right = decode(1, car(1, 20f, 3.5f, left = false))
        val left = decode(2, car(2, 20f, 3.5f, left = true))
        assertEquals(-3.5f, right.latM, 1e-4f)
        assertEquals(3.5f, left.latM, 1e-4f)
        // both drawings, upright, lying and small: the centre line between them
        for ((w, h) in listOf(1080f to 1700f, 1920f to 900f, 600f to 260f)) {
            for (p in listOf(RoadProjection.page(w, h), RoadProjection.compact(w, h))) {
                assertTrue(p.toScreen(right.latM, 20f)!!.first > w / 2f)
                assertTrue(p.toScreen(left.latM, 20f)!!.first < w / 2f)
                val xy = FloatArray(2)
                assertTrue(p.project(right.latM, 20f, 0f, xy, 0)); assertTrue(xy[0] > w / 2f)
            }
            for (compact in listOf(false, true)) {
                val c = RadarCamera.forView(w, h, compact)
                assertTrue(c.x(right.latM, 20f) > w / 2f); assertTrue(c.x(left.latM, 20f) < w / 2f)
            }
        }
    }

    /** One picture never has the cars of one side and the lines of the other: a car beyond the solid right line stays beyond it. */
    @Test fun carsAndLinesAreOnTheSameSides() {
        val l = RoadDecode.decodeLanes(lines)
        assertEquals(LineType.DASHED, l.leftType); assertEquals(LineType.SOLID, l.rightType)
        assertEquals(1.6f, l.leftOffsetM, 1e-4f); assertEquals(2.0f, l.rightOffsetM, 1e-4f)
        val o = decode(1, car(1, 15f, 3.8f, left = false))
        val page = RoadProjection.page(1080f, 1700f); val radar = RadarCamera.forView(1080f, 1700f)
        assertTrue(page.toScreen(o.latM, 15f)!!.first > page.toScreen(-l.rightOffsetM, 15f)!!.first)
        assertTrue(radar.x(o.latM, 15f) > radar.x(-l.rightOffsetM, 15f))
        // in its lane: the next one to the right, with our own place in ours taken into account
        val road = RoadTrack.roadFrame(l)
        assertEquals("our lane's middle is a little to our right", -0.2f, road.laneCentreM, 1e-4f)
        assertEquals(-1, RoadTrack.laneIndex(road.toRoad(o.latM, 15f), road.laneWidthM))
        assertEquals(1, RoadTrack.laneIndex(road.toRoad(decode(2, car(2, 15f, 3.4f, left = true)).latM, 15f), road.laneWidthM))
        // the words of the raw values and the details say the same
        assertTrue(RoadDetails.verdict(RoadDecode.Decoded(o, null), null).first.contains("3.8 m right"))
    }

    /** A bend to the left goes left on the screen, and a car in our lane far ahead goes with it, not with the straight. */
    @Test fun theBendTakesTheCarsAlong() {
        for ((radius, side) in listOf("600" to -1, "-600" to 1)) {
            val l = RoadDecode.decodeLanes(lines + (sc.LANE_CURVATURE.name to radius))
            val p = RoadProjection.page(1080f, 1700f); val r = RadarCamera.forView(1080f, 1700f)
            val b = RoadProjection.bend(l.curvature1pm, 60f)
            assertEquals("60 m along a bend of 600 m", 3f, abs(b), 0.01f)
            assertEquals(side, if (p.toScreen(b, 60f)!!.first > 540f) 1 else -1)
            assertEquals(side, if (r.x(RadarCamera.bend(l.curvature1pm, 60f), 60f) > 540f) 1 else -1)
            assertEquals(0, RoadTrack.laneIndex(RoadTrack.roadFrame(l).toRoad(b, 60f), 3.6f))
        }
        // a gentle bend leaves the car ahead in its lane (read as a curvature it was three lanes off)
        val gentle = RoadTrack.roadFrame(RoadDecode.decodeLanes(lines + (sc.LANE_CURVATURE.name to "900")))
        assertEquals(0, RoadTrack.laneIndex(gentle.toRoad(1.4f, 50f), 3.6f))
    }

    @Test fun theSwitchTurnsTheCarsOnly() {
        val raw = car(1, 20f, 3.5f, left = false)
        assertEquals(3.5f, decode(1, raw, swapped = true).latM, 1e-4f)
        assertEquals("ahead stays ahead", 20f, decode(1, raw, swapped = true).longM, 1e-4f)
        assertEquals(0f, RoadDecode.toLeft(0f, swapped = true), 0f)
        for (v in listOf(-4f, 0f, 2.5f)) assertEquals(-RoadDecode.toLeft(v), RoadDecode.toLeft(v, swapped = true), 0f)
    }

    // ---- through the reading loop ----

    private class Rig(var warn: Pair<String, String> = "0" to "0") {
        var clock = 1_000_000L
        val car = HashMap<String, String>()
        val notes = ArrayList<String>()
        var asked = 0
        val engine = RoadData.Engine(
            read = { p -> VhalBridge.Result.Ok(car[p.name] ?: if (p.t == "F") "0.0" else "0") },
            available = { true }, now = { clock }, launch = { }, sleep = { clock += it }, carOn = { true }, speedKmh = { 80.0 },
            blindSpot = { asked++; listOf(VhalBridge.Result.Ok(warn.first), VhalBridge.Result.Ok(warn.second)) }, note = { notes += it },
        ).also { it.subscribe() }
        fun runFor(ms: Long) { val end = clock + ms; while (clock < end) clock += engine.step().coerceAtLeast(1) }
    }

    @Test fun theSwitchWorksAtOnceAndForgetsTheOldSide() {
        val r = Rig()
        r.car += car(1, 20f, 3.5f, left = false)
        r.runFor(2_000)
        assertEquals(-3.5f, r.engine.scene.value.objects.single().latM, 1e-4f)
        // the position reads 0 for a moment just then: the side from before the switch isn't kept
        r.engine.swapped = true
        r.car[RoadProps.slot(1).latDist.name] = "0.0"; r.car[RoadProps.slot(1).longDist.name] = "0.0"
        r.runFor(1_000)
        assertTrue(r.engine.scene.value.objects.isEmpty())
        r.car += car(1, 20f, 3.5f, left = false)
        r.runFor(1_000)
        assertEquals(3.5f, r.engine.scene.value.objects.single().latM, 1e-4f)
    }

    /** The car warns on its left while the only car near us is drawn on the right: once it is sure, one line in the Drive log. */
    @Test fun theBlindSpotWarningsTellASwappedPicture() {
        for (swapped in listOf(false, true)) {
            val r = Rig()
            r.engine.swapped = swapped
            r.car += car(1, 60f, 0.2f, left = false)
            r.runFor(5_000)
            assertEquals("nothing near: not asked", 0, r.asked)
            repeat(4) {
                r.car += car(2, -5f, 3.4f, left = true)          // someone overtakes us on the left ...
                r.runFor(2_000)
                r.warn = "2" to "0"                               // ... and the car says so
                r.runFor(4_000)
                r.warn = "0" to "0"
                r.car += car(2, 40f, 3.4f, left = true)
                r.runFor(8_000)
            }
            assertEquals("$swapped: ${r.notes}", 1, r.notes.size)
            assertEquals(if (swapped) RoadSideCheck.swappedLine(3, 0) else RoadSideCheck.rightLine(3), r.notes[0])
            val n = r.asked
            r.car += car(2, -5f, 3.4f, left = true); r.runFor(5_000)
            assertEquals("said: not asked any more", n, r.asked)
        }
    }

    @Test fun theCheckNeedsOneClearSide() {
        fun o(lat: Float, long: Float = 0f, slot: Int = 1) = RoadObject(slot, 5, long, lat, 1.8f, 4.4f, null, ObjClass.CAR, false, null, null, 0)
        assertEquals(1, RoadSideCheck.nearSide(listOf(o(3.4f), o(-3.4f, long = 30f, slot = 2))))
        assertEquals(-1, RoadSideCheck.nearSide(listOf(o(-3.4f, long = -8f))))
        assertEquals("on both", 0, RoadSideCheck.nearSide(listOf(o(3.4f), o(-3.4f, slot = 2))))
        assertEquals("behind us in our lane", 0, RoadSideCheck.nearSide(listOf(o(0.4f, long = -8f))))
        assertEquals("three lanes over", 0, RoadSideCheck.nearSide(listOf(o(9f))))
        val c = RoadSideCheck()
        var t = 0L
        fun warned(l: Int?, r: Int?, objs: List<RoadObject>, forMs: Long = 0): String? {
            var said: String? = null
            for (k in 0..(forMs / 1_000)) { t += 1_000; if (c.due(objs, t)) c.saw(l, r, objs, t)?.let { said = it } }
            t += 10_000
            return said
        }
        // one long warning counts once; both sides at once, or an answer that didn't come, not at all
        assertNull(warned(1, 0, listOf(o(-3.4f)), forMs = 60_000))
        assertNull(warned(1, 1, listOf(o(-3.4f))))
        assertNull(warned(null, 2, listOf(o(3.4f))))
        assertNull(warned(0, 7, listOf(o(3.4f))))
        assertNull(warned(0, 3, listOf(o(3.4f))))
        // two that fit in between: it takes six that don't to be sure
        repeat(2) { assertNull(warned(2, 0, listOf(o(3.4f)))) }
        repeat(3) { assertNull(warned(2, 0, listOf(o(-3.4f)))) }
        assertEquals(RoadSideCheck.swappedLine(6, 2), warned(0, 2, listOf(o(3.4f))))
        assertEquals(null, RoadSideCheck().saw(1, 0, listOf(o(-3.4f)), 1_000))
        c.reset()
        assertNull(warned(1, 0, listOf(o(-3.4f)))); assertNull(warned(0, 1, listOf(o(3.4f))))
        assertEquals(RoadSideCheck.swappedLine(3, 0), warned(1, 0, listOf(o(-3.4f))))
        assertFalse(c.due(listOf(o(3.4f)), t + 60_000))
    }

    /** The warnings are ordinary readable properties, read by name, and never written. */
    @Test fun theWarningsAreReadable() {
        assertEquals(listOf("FISKER_BUS2_ADAS_BSD_CID_LEDISPREQ", "FISKER_BUS2_ADAS_BSD_CID_RIDISPREQ"), RoadProps.BLIND_SPOT.map { it.name })
        for (p in RoadProps.BLIND_SPOT) {
            assertTrue(VhalBridge.readable(p)); assertFalse(VhalBridge.WriteRules.writable(p)); assertTrue(p.id in VhalProps.READ_ONLY_IDS)
            assertFalse(p in RoadProps.ALL)
        }
        assertEquals("on one connection", RoadProps.BLIND_SPOT.map { "GETI ${it.id}" }, VhalBridge.batchCommands(RoadProps.BLIND_SPOT))
    }
}
