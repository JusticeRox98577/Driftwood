package org.oceanlive.nova.road

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.VhalProps
import java.util.Locale
import kotlin.math.abs

/**
 * The owner's reports, end to end (poller -> decode -> smoother) with the raw values the car sent on 2026-12-18
 * (LENGTH 4.4, WIDTH 1.0, CONF 1, CLASSIFICATION 0, OBJNR 0, signs 0/1, ids per object). Before the snapshots: "no
 * cars detected" with 5-6 around, a car straight ahead not shown, oncoming cars never shown, wrong speeds.
 */
class RoadDetectionTest {
    /** A fake car (values by property name, changeable per moment) and clock around one engine and one smoother. */
    private class Drive(val egoMps: Float = 20f) {
        var clock = 1_000_000L
        val car = HashMap<String, String>()
        val conns = ArrayList<Long>()
        val engine = RoadData.Engine(
            read = { p -> VhalBridge.Result.Ok(car[p.name] ?: if (p.t == "F") "0.0" else "0") },
            available = { true }, now = { clock }, launch = { }, sleep = { clock += it },
            carOn = { true }, speedKmh = { egoMps * 3.6 },
            readBatch = { ps -> conns += clock; ps.map { p -> VhalBridge.Result.Ok(car[p.name] ?: if (p.t == "F") "0.0" else "0") } },
        )
        val smoother = RoadSmoother()
        var shown: List<RoadSmoother.Shown> = emptyList()

        fun put(p: VhalProps.Prop, v: String) { car[p.name] = v }

        /** A real object in [slot] at signed [long]/[lat] (magnitudes with sign codes, as the car sends them). */
        fun obj(slot: Int, id: Int, long: Float, lat: Float, length: String = "4.4") {
            val s = RoadProps.slot(slot)
            put(s.id, "$id"); put(s.classification, "0"); put(s.conf, "1")
            put(s.longDist, "%.2f".format(Locale.ROOT, abs(long))); put(s.longSign, if (long < 0f) "1" else "0")
            put(s.latDist, "%.2f".format(Locale.ROOT, abs(lat))); put(s.latSign, if (lat > 0f) "1" else "0")
            put(s.length, length); put(s.width, "1.0")
        }

        fun empty(slot: Int) {
            val s = RoadProps.slot(slot)
            for (p in s.all) put(p, if (p.t == "F") "0.0" else "0")
            put(s.classification, "9")
        }

        /** Runs the engine and the screen's smoother for [ms], [each] (the car's truth) before every step. */
        fun run(ms: Long, each: (Long) -> Unit = {}, check: (Long) -> Unit = {}) {
            val end = clock + ms
            while (clock < end) {
                each(clock)
                clock += engine.step().coerceAtLeast(1)
                val sc = engine.scene.value
                smoother.update(sc.objects, clock, RoadTrack.roadFrame(sc.lanes), sc.accPrimaryId, sc.egoSpeedMps)
                shown = smoother.frame(clock)
                check(clock)
            }
        }
    }

    /** "98% of the time no cars detected, with 5-6 cars around": six cars, all drawn within a second, and they stay. */
    @Test fun sixCarsAroundAreAllShownAndStay() {
        val d = Drive()
        val cars = listOf(Triple(1, 22f, 0.2f), Triple(2, 35f, 3.6f), Triple(3, -8f, -3.5f), Triple(4, 61f, -3.4f),
            Triple(5, 12f, 3.5f), Triple(6, 90f, 0.4f))
        // each drives at its own small relative speed
        val each: (Long) -> Unit = { t ->
            val s = (t - 1_000_000L) / 1000f
            for ((slot, long, lat) in cars) d.obj(slot, 10 + slot, long + (slot - 3) * 0.1f * s, lat)
        }
        d.engine.subscribe()
        d.run(1_000, each)
        assertEquals(Status.OK, d.engine.scene.value.status)
        assertEquals(6, d.engine.scene.value.objects.size)
        assertEquals(6, d.shown.size)
        var minShown = 6
        d.run(30_000, each) { minShown = minOf(minShown, d.shown.count { it.alpha > 0.5f }) }
        assertEquals("every car stays drawn", 6, minShown)
        assertEquals(0, d.smoother.rejectedJumps)
        // within the Road view's share of the bridge
        val t = d.conns
        for (i in t.indices) assertTrue(t.subList(i, t.size).takeWhile { it < t[i] + 1000 }.size <= 12)
    }

    /** "A car directly ahead not shown": its lateral reads exactly 0. Drawn from the first snapshot, in our lane. */
    @Test fun aCarStraightAheadIsShown() {
        val d = Drive()
        d.obj(1, 8, 18f, 0f)
        d.engine.subscribe()
        d.run(300)
        val o = d.engine.scene.value.objects.single()
        assertEquals(0f, o.latM, 0f)
        assertNull(d.engine.decoded.value.getValue(1).reason)
        d.run(1_000)
        val s = d.shown.single()
        assertEquals(0, s.lane)
        assertTrue(s.lead)
    }

    /** Head-on: a car in the oncoming lane closing at 55 m/s (it 35 m/s, we 20 m/s) is confirmed and follows the truth. */
    @Test fun anOncomingCarIsShownAndTracked() {
        val d = Drive(egoMps = 20f)
        d.engine.subscribe()
        d.run(1_000)                                                  // nothing yet
        val t0 = d.clock
        fun truth(t: Long) = 150f - 55f * (t - t0) / 1000f
        var firstShown: Long? = null
        var worst = 0f
        var lastSent = 0f
        d.run(2_600, { t -> lastSent = truth(t); d.obj(2, 31, lastSent, 3.6f) }) { t ->
            val o = d.shown.firstOrNull { it.slot == 2 && it.alpha > 0f } ?: return@run
            if (firstShown == null) firstShown = t
            if (t - firstShown!! > 750) worst = maxOf(worst, abs(o.longM - truth(t)))
        }
        assertNotNull("never shown", firstShown)
        assertTrue("shown after ${firstShown!! - t0} ms", firstShown!! - t0 <= 1_000)
        // the drawing eases toward the filter (calm), so it trails a 55 m/s object a little; the filter itself is close
        assertTrue("drawn off by $worst m", worst < 15f)
        assertEquals(0, d.smoother.rejectedJumps)
        val tr = d.smoother.debugTracks().single()
        assertEquals(lastSent, tr.longM, 3f)                          // the filter at the latest snapshot's reading
        assertEquals(-55f, tr.vLongMps, 6f)                            // its closing speed, from the snapshots
    }

    /**
     * The ADAS hands a slot to another object: every field of the snapshot changes at once. The drawn object is always
     * one or the other, never the first car's distance with the second car's lateral (the old poller's mixed reads).
     */
    @Test fun aSlotHandedToAnotherObjectNeverMixesThem() {
        val d = Drive()
        d.obj(1, 5, 20f, 0.3f)
        d.engine.subscribe()
        var k = 0
        d.run(20_000, { t -> if ((t / 700) % 2 == 0L) d.obj(1, 5, 20f, 0.3f) else d.obj(1, 9, 60f, -3.5f) }) {
            for (o in d.engine.scene.value.objects) {
                k++
                val a = abs(o.longM - 20f) < 0.01f && abs(o.latM - 0.3f) < 0.01f && o.id == 5
                val b = abs(o.longM - 60f) < 0.01f && abs(o.latM + 3.5f) < 0.01f && o.id == 9
                assertTrue("mixed: ${o.id} ${o.longM}/${o.latM}", a || b)
            }
        }
        assertTrue(k > 60)
    }

    /** An emptied slot (class 9, size 0) is gone at the next snapshot; a fresh object there is found at once. */
    @Test fun slotsEmptyAndFillWithinASnapshot() {
        val d = Drive()
        d.obj(3, 14, 40f, -3.5f)
        d.engine.subscribe()
        d.run(500)
        assertEquals(listOf(3), d.engine.scene.value.objects.map { it.slot })
        d.empty(3)
        d.run(300)
        assertTrue(d.engine.scene.value.objects.isEmpty())
        assertEquals(RoadDecode.EMPTY_MARKER, d.engine.decoded.value.getValue(3).reason)
        d.obj(7, 15, 25f, 3.4f)
        d.run(300)
        assertEquals(listOf(7), d.engine.scene.value.objects.map { it.slot })
    }

    /** Implausible sizes and odd confidence values never drop a car (they used to, and blacked the slot out for 5 s). */
    @Test fun oddSizesAndConfidenceNeverDropACar() {
        val d = Drive()
        d.obj(1, 4, 30f, 0.5f, length = "45.0")
        val s = RoadProps.slot(1)
        d.put(s.width, "7.0"); d.put(s.conf, "20")
        d.engine.subscribe()
        d.run(600)
        val o = d.engine.scene.value.objects.single()
        assertEquals(RoadDecode.defaultLength(o.cls), o.lengthM, 0f)
        assertNotNull(d.engine.decoded.value.getValue(1).note)
    }

    /** A hydrant 6 m to the right while we drive: hidden, and the screen says only roadside objects, not "none reported". */
    @Test fun aHydrantIsHiddenWithAnHonestStatus() {
        val d = Drive(egoMps = 12f)
        d.engine.subscribe()
        val t0 = d.clock
        d.run(6_000, { t -> d.obj(4, 21, 70f - 12f * (t - t0) / 1000f, -6f, length = "0.6") }) { t ->
            if (t - t0 > 300) assertTrue("drawn at ${t - t0}", d.shown.none { it.alpha > 0.05f })
        }
        assertEquals(Status.ONLY_ROADSIDE, RoadDecode.shownStatus(d.engine.scene.value.status, d.smoother.onlyClutterSince, d.clock))
        assertFalse(RoadDecode.shownStatus(Status.OK, d.smoother.onlyClutterSince, d.clock) == Status.NO_OBJECTS)
    }
}
