package org.oceanlive.nova.road

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.VhalProps

class RoadEngineTest {
    /** The Road view's share of the bridge's ~20 connections a second (as before the snapshots). */
    private val MAX_CONNECTIONS_PER_SEC = 12

    /** A fake car and clock around one engine; [step] runs the engine's loop body by hand. */
    private class Rig(
        var up: Boolean = true,
        var on: Boolean? = true,
        val speed: Double? = 90.0,
        readOverride: ((VhalProps.Prop) -> VhalBridge.Result)? = null,
    ) {
        var clock = 1_000_000L
        val car = HashMap<String, String>()
        val reads = ArrayList<Pair<Long, String>>()
        var launched: Runnable? = null
        /** When each connection (one batch of GET lines) was made. */
        val conns = ArrayList<Long>()
        private val readOne: (VhalProps.Prop) -> VhalBridge.Result =
            readOverride ?: { p -> reads += clock to p.name; VhalBridge.Result.Ok(car[p.name] ?: if (p.t == "F") "0.0" else "0") }
        val engine = RoadData.Engine(
            read = readOne,
            available = { up }, now = { clock }, launch = { launched = it }, sleep = { clock += it },
            carOn = { on }, speedKmh = { speed },
            readBatch = { ps -> conns += clock; assertTrue(ps.size <= VhalBridge.ADAS_MAX_BATCH); ps.map(readOne) },
        )

        fun runFor(ms: Long) {
            val end = clock + ms
            while (clock < end) clock += engine.step().coerceAtLeast(1)
        }

        fun carAhead(slot: Int = 1, long: String = "25.0", lat: String = "0.4") {
            val s = RoadProps.slot(slot)
            car[RoadProps.Scene.OBJNR.name] = "1"
            car[s.longDist.name] = long; car[s.latDist.name] = lat
            car[s.longSign.name] = "0"; car[s.latSign.name] = "0"
            car[s.width.name] = "1.8"; car[s.length.name] = "4.6"; car[s.conf.name] = "90"; car[s.classification.name] = "1"
            car[s.brakeLight.name] = "1"
        }
    }

    @After fun tearDown() = VhalBridge.resetForTest()

    @Test fun withoutTheBridgeItSaysSoAndReadsNothing() {
        val r = Rig(up = false)
        r.engine.subscribe()
        r.runFor(10_000)
        assertEquals(Status.NO_BRIDGE, r.engine.scene.value.status)
        assertTrue(r.reads.isEmpty())
    }

    @Test fun carOffPausesWithNoReads() {
        val r = Rig(on = false)
        r.engine.subscribe()
        r.runFor(10_000)
        assertEquals(Status.PAUSED, r.engine.scene.value.status)
        assertTrue(r.reads.isEmpty())
        // unknown ignition counts as on
        r.on = null
        r.runFor(2_000)
        assertTrue(r.reads.isNotEmpty())
    }

    @Test fun findsACarAndDrawsIt() {
        val r = Rig()
        r.carAhead()
        r.engine.subscribe()
        r.runFor(8_000)
        val s = r.engine.scene.value
        assertEquals(Status.OK, s.status)
        val o = s.objects.single()
        assertEquals(1, o.slot)
        assertEquals(25f, o.longM, 0.01f)
        assertTrue(o.brake)
        assertEquals(ObjClass.CAR, o.cls)
        assertTrue(r.engine.decoded.value.getValue(1).obj != null)
        assertTrue("${s.readsPerSec}", s.readsPerSec in 3.5f..5f)               // one connection a snapshot
    }

    @Test fun findsAnObjectInALaterSlotWithoutObjnr() {
        val r = Rig()
        r.carAhead(slot = 6)
        r.car.remove(RoadProps.Scene.OBJNR.name)
        r.engine.subscribe()
        r.runFor(20_000)
        assertEquals(listOf(6), r.engine.scene.value.objects.map { it.slot })
    }

    @Test fun theCatalogDefaultsAreNoPhantomCar() {
        val r = Rig()
        r.engine.subscribe()
        r.runFor(10_000)
        val s = r.engine.scene.value
        assertTrue(s.objects.isEmpty())
        assertEquals(Status.NO_OBJECTS, s.status)
        assertFalse(s.lanes.valid)
    }

    @Test fun neverMoreThanTheBudgetPerSecond() {
        val r = Rig()
        for (n in 1..8) r.carAhead(slot = n, long = "${10 + n * 8}.0")
        r.car[RoadProps.Scene.OBJNR.name] = "8"
        r.engine.debug = true
        r.engine.subscribe()
        r.runFor(30_000)
        assertConnectionBudget(r.conns)
        assertEquals(8, r.engine.scene.value.objects.size)
        // every slot's position is read in every snapshot, 4 times a second, however many objects there are
        val longReads = r.reads.filter { it.second == RoadProps.slot(8).longDist.name }.map { it.first }
        assertTrue(longReads.zipWithNext { a, b -> b - a }.all { it <= RoadSnapshot.SNAPSHOT_MS })
    }

    private fun assertConnectionBudget(t: List<Long>) {
        assertTrue(t.size > 20)
        for (i in t.indices) {
            val inWindow = t.subList(i, t.size).takeWhile { it < t[i] + 1000 }.size
            assertTrue("$inWindow connections in a second", inWindow <= MAX_CONNECTIONS_PER_SEC)
        }
    }

    @Test fun errorsDontCrashAndTheLastValueIsKeptForAWhile() {
        var fail = false
        lateinit var rig: Rig
        rig = Rig(readOverride = { p ->
            if (fail) VhalBridge.Result.Err("InvocationTargetException")
            else VhalBridge.Result.Ok(rig.car[p.name] ?: if (p.t == "F") "0.0" else "0")
        })
        rig.carAhead()
        rig.engine.subscribe()
        rig.runFor(6_000)
        assertEquals(1, rig.engine.scene.value.objects.size)
        fail = true
        rig.runFor(1_000)
        assertEquals(1, rig.engine.scene.value.objects.size)            // the last position is still fresh
        val raw = rig.engine.raw.value.values.filter { it.err != null }
        assertTrue(raw.isNotEmpty())
        assertTrue(raw.all { it.raw == null && it.err == "InvocationTargetException" })
        assertTrue("when it last read well is kept", raw.all { (it.okAtMs ?: it.atMs) < it.atMs })
        rig.runFor(5_000)
        // positions went stale: not drawn any more. The slot still reads as occupied (its size is kept), but the hold
        // of the last position lasts only POSITION_TTL_MS after that position was really read, not after it was decoded
        assertTrue(rig.engine.scene.value.objects.isEmpty())
    }

    /** The bridge answers but every read fails: only a snapshot now and then, and full speed again on the first good read. */
    @Test fun readsThatAllFailAreAskedLessOften() {
        var fail = true
        lateinit var rig: Rig
        rig = Rig(readOverride = { p -> if (fail) VhalBridge.Result.Err("no such property") else VhalBridge.Result.Ok(rig.car[p.name] ?: "0") })
        rig.carAhead()
        rig.engine.subscribe()
        rig.runFor(5_000)
        rig.conns.clear()
        rig.runFor(30_000)
        assertTrue("${rig.conns.size} connections", rig.conns.size in 20..75)     // 300 at the usual rate
        fail = false
        rig.runFor(RoadData.FAILING_SLEEP_MS + 1_000)
        assertEquals(1, rig.engine.scene.value.objects.size)
        rig.conns.clear()
        rig.runFor(10_000)
        assertTrue("${rig.conns.size} connections", rig.conns.size in 38..50)      // four snapshots a second again
    }

    @Test fun aThrowingReadDoesntStopThePolling() {
        val r = Rig(readOverride = { throw IllegalStateException("boom") })
        r.engine.subscribe()
        r.runFor(3_000)
        assertTrue(r.engine.raw.value.values.all { it.err == "boom" })
    }

    @Test fun stopsAfterTheGraceAndPauses() {
        val r = Rig(up = false)
        val h = r.engine.subscribe()
        assertTrue(r.engine.isRunning)
        h.close(); h.close()
        assertEquals(0, r.engine.subscriberCount)
        val start = r.clock
        r.launched!!.run()                                   // the loop, on this thread with the fake clock
        assertFalse(r.engine.isRunning)
        assertTrue(r.clock - start >= RoadData.GRACE_MS)
        assertTrue(r.clock - start < RoadData.GRACE_MS + 3_000)
        assertEquals(Status.PAUSED, r.engine.scene.value.status)
    }

    /** How much a drive asks of the car: what is there, not eight slots four times a second (that was 316 values on 10 connections). */
    @Test fun aDriveReadsOnlyWhatIsThere() {
        fun perSecond(cars: Int, all: Boolean = false): Pair<Int, Int> {
            val r = Rig()
            for (n in 1..cars) r.carAhead(slot = n, long = "${10 + n * 8}.0")
            r.engine.details = all
            r.engine.subscribe()
            r.runFor(5_000)
            r.reads.clear(); r.conns.clear()
            r.runFor(20_000)
            assertEquals(cars, r.engine.scene.value.objects.size)
            return r.reads.size / 20 to r.conns.size / 20
        }
        assertEquals("everything, as before", 316 to 10, perSecond(3, all = true))
        assertEquals("an empty road", 43 to 4, perSecond(0))
        assertEquals("a car ahead", 74 to 4, perSecond(1))
        assertEquals("three", 136 to 6, perSecond(3))
        assertEquals("every slot", 291 to 10, perSecond(8))
    }

    /** An empty slot is only looked into; what turns up in it is whole in the same snapshot, whichever of its two fields says so. */
    @Test fun aNewObjectIsThereAtOnce() {
        for (hidden in listOf(null, RoadProps.slot(6).length, RoadProps.slot(6).longDist)) {
            val r = Rig()
            r.engine.subscribe()
            r.runFor(5_000)
            assertTrue(r.engine.scene.value.objects.isEmpty())
            r.carAhead(slot = 6, long = "33.0", lat = "3.1")
            if (hidden != null) r.car[hidden.name] = "0.0"
            r.runFor(if (hidden == null) RoadSnapshot.SNAPSHOT_MS else 2 * RoadSnapshot.SNAPSHOT_MS)
            if (hidden == RoadProps.slot(6).longDist) r.car[hidden.name] = "33.0"          // it was between two updates
            r.runFor(RoadSnapshot.SNAPSHOT_MS)
            val o = r.engine.scene.value.objects.single()
            assertEquals(6, o.slot); assertEquals(33f, o.longM, 0f); assertEquals(4.6f, o.lengthM, 0f)
        }
    }

    /** A slot that is empty but still has its last distance standing in it isn't read whole over and over. */
    @Test fun whatAnEmptySlotKeepsIsNoObject() {
        val r = Rig()
        for (n in 1..8) { val s = RoadProps.slot(n); r.car[s.classification.name] = "9"; r.car[s.longDist.name] = "2$n.0" }
        r.engine.subscribe()
        r.runFor(5_000)
        r.reads.clear()
        r.runFor(10_000)
        assertEquals(430, r.reads.size)
        assertTrue(r.engine.scene.value.objects.isEmpty())
        assertTrue(r.engine.decoded.value.values.all { it.reason == RoadDecode.EMPTY_MARKER })
        r.carAhead(slot = 4, long = "31.0")
        r.runFor(500)
        assertEquals(listOf(4), r.engine.scene.value.objects.map { it.slot })
    }

    /** The raw values and a recording have everything, also of the empty slots. */
    @Test fun theRawValuesAndARecordingHaveEverything() {
        val r = Rig()
        r.engine.subscribe()
        r.runFor(3_000)
        var on = true
        r.engine.recording = { on }
        r.reads.clear()
        r.runFor(1_100)
        assertEquals(RoadProps.ALL.map { it.name }.toSet(), r.reads.map { it.second }.toSet())
        on = false
        r.runFor(1_000)
        r.reads.clear()
        r.runFor(1_000)
        assertTrue("${r.reads.size}", r.reads.size < 60)
    }

    @Test fun theRecorderGetsEverySample() {
        val r = Rig()
        val got = ArrayList<RawSample>()
        r.engine.sink = { got += it }
        r.engine.subscribe()
        r.runFor(3_000)
        assertEquals(r.reads.size, got.size)
        assertTrue(got.all { it.propName.startsWith("FISKER_BUS2_ADAS_") })
    }

    /** Through the real bridge client with a fake socket: only GET commands, only for the Road view's properties. */
    @Test fun onlyGetsAreEverSent() {
        val sent = ArrayList<String>()
        var clock = 5_000_000L
        VhalBridge.resetForTest()
        VhalBridge.now = { clock }
        VhalBridge.sleep = { clock += it }
        VhalBridge.transport = VhalBridge.Transport { line -> sent += line; if (line.startsWith("GETF")) "OK 12.5" else "OK 1" }
        val e = RoadData.Engine(read = { VhalBridge.readAdasView(it) }, available = { VhalBridge.available() }, now = { clock },
            launch = { }, sleep = { clock += it }, carOn = { true }, speedKmh = { 50.0 },
            readBatch = { VhalBridge.readAdasViewBatch(it) })
        e.debug = true
        e.subscribe()
        val end = clock + 20_000
        while (clock < end) clock += e.step().coerceAtLeast(1)
        assertTrue(sent.size > 50)
        val ids = RoadProps.ALL.map { it.id.toString() }.toSet() + VhalProps.byName.getValue("FISKER_POWER_MODE").id.toString()
        for (line in sent) {
            assertTrue(line, line.startsWith("GETI ") || line.startsWith("GETF "))
            val w = line.split(' ')
            assertEquals(line, 2, w.size)                        // global: never an area
            assertTrue(line, w[1] in ids)
        }
        assertNotNull(e.scene.value)
    }

    // ---- review fixes ----

    /** A view that comes back right as the grace ends (in either moment of the exit) still gets a polling loop. */
    @Test fun aViewComingBackJustAsTheGraceEndsStillGetsPolling() {
        for (which in 1..2) {
            var clock = 1_000_000L
            val launched = ArrayList<Runnable>()
            var again: AutoCloseable? = null
            var closed = false
            var nowCalls = -1                       // counting the now() calls after the grace is over
            var sleepsWhileOpen = 0
            var stranded = false
            lateinit var e: RoadData.Engine
            e = RoadData.Engine(
                read = { VhalBridge.Result.Err("x") }, available = { false },
                now = {
                    if (nowCalls >= 0 && again == null && ++nowCalls == which) again = e.subscribe()
                    clock
                },
                launch = { launched += it },
                sleep = { ms ->
                    clock += ms
                    if (again != null && !closed) {
                        if (!e.isRunning) stranded = true
                        if (++sleepsWhileOpen == 3) { again!!.close(); closed = true }
                    }
                    if (again == null && clock - 1_000_000L >= RoadData.GRACE_MS) nowCalls = 0
                },
                carOn = { true }, speedKmh = { null },
            )
            e.subscribe().close()
            var ran = 0
            while (ran < launched.size) { launched[ran++].run() }
            assertNotNull("which $which", again)
            assertFalse("which $which: stranded", stranded)
            assertEquals("which $which: polled while the view was open", 3, sleepsWhileOpen)
            assertFalse(e.isRunning)
            assertTrue("never two loops at once", launched.size <= 2)
        }
    }

    @Test fun eightObjectsAllStayOnScreen() {
        val r = Rig()
        for (n in 1..8) r.carAhead(slot = n, long = "${10 + n * 9}.0", lat = if (n % 2 == 0) "3.4" else "0.6")
        for (n in 1..8) r.car[RoadProps.slot(n).latSign.name] = if (n % 3 == 0) "1" else "0"
        r.car[RoadProps.Scene.OBJNR.name] = "8"
        r.engine.subscribe()
        r.runFor(20_000)
        val end = r.clock + 60_000
        while (r.clock < end) {
            r.clock += r.engine.step().coerceAtLeast(1)
            assertEquals("at ${r.clock}", (1..8).toList(), r.engine.scene.value.objects.map { it.slot }.sorted())
        }
        assertConnectionBudget(r.conns)
    }

    /** A car passing us in the next lane (+12 m to -12 m): it never bounces back to the mirrored side. */
    @Test fun aPassingCarDoesntBounce() {
        val r = Rig()
        val s = RoadProps.slot(1)
        r.carAhead(long = "12.0", lat = "3.5")
        r.engine.subscribe()
        r.runFor(8_000)
        val t0 = r.clock
        fun truth(t: Long) = 12f - 4f * (t - t0) / 1000f
        var seen = 0
        while (r.clock < t0 + 6_000) {
            val v = truth(r.clock)
            r.car[s.longDist.name] = "%.2f".format(java.util.Locale.ROOT, kotlin.math.abs(v))
            r.car[s.longSign.name] = if (v >= 0f) "0" else "1"
            r.clock += r.engine.step().coerceAtLeast(1)
            val o = r.engine.scene.value.objects.singleOrNull() ?: continue
            seen++
            assertTrue("drawn ${o.longM} vs ${truth(r.clock)}", kotlin.math.abs(o.longM - truth(r.clock)) < 3.0f)
        }
        assertTrue("seen $seen", seen > 20)                     // one step per snapshot (4 a second)
    }

    /** The lead car leaves its slot: the distance reads 0 while its old lateral is still fresh. No box on our car. */
    @Test fun anEmptiedSlotIsNoPhantomOnOurCar() {
        val r = Rig()
        val s = RoadProps.slot(1)
        r.carAhead(long = "20.0", lat = "0.2")
        r.engine.subscribe()
        r.runFor(6_000)
        assertEquals(1, r.engine.scene.value.objects.size)
        r.car[s.longDist.name] = "0.0"; r.car[s.latDist.name] = "0.0"; r.car[RoadProps.Scene.OBJNR.name] = "0"
        val end = r.clock + 8_000
        while (r.clock < end) {
            r.clock += r.engine.step().coerceAtLeast(1)
            for (o in r.engine.scene.value.objects)
                assertFalse("phantom at ${o.longM}/${o.latM}", kotlin.math.abs(o.longM) < 2.5f && kotlin.math.abs(o.latM) < 1.1f)
        }
        assertTrue(r.engine.scene.value.objects.isEmpty())
    }

    /** The slot is reused by another object (a truck): the old car's class and size never go with the new id. */
    @Test fun aReusedSlotDropsTheOldObjectsAttributes() {
        val r = Rig()
        val s = RoadProps.slot(1)
        r.carAhead(long = "20.0", lat = "0.4")
        r.car[s.id.name] = "7"
        r.engine.subscribe()
        r.runFor(8_000)
        assertEquals(ObjClass.CAR, r.engine.scene.value.objects.single().cls)
        r.car[s.id.name] = "9"; r.car[s.longDist.name] = "40.0"; r.car[s.width.name] = "2.5"; r.car[s.length.name] = "12.0"
        r.car[s.classification.name] = "2"
        var firstNine: Long? = null
        val end = r.clock + 30_000
        while (r.clock < end) {
            r.clock += r.engine.step().coerceAtLeast(1)
            val o = r.engine.scene.value.objects.singleOrNull() ?: continue
            if (o.id == 9) {
                if (firstNine == null) firstNine = r.clock
                assertTrue("the old car's class with the new id", o.cls != ObjClass.CAR)
                assertTrue("the old car's width with the new id", o.widthM != 1.8f)
            }
        }
        assertNotNull(firstNine)
        val o = r.engine.scene.value.objects.single()
        assertEquals(9, o.id)
        assertEquals(ObjClass.TRUCK, o.cls)
    }

    // ---- what the car showed 2026-12-18: positions drop to 0 between updates ----

    /** The car's own pattern: size 4.4 x 1.0, CONF 1, class 0, OBJNR 0, positions with 0 between real updates. */
    private fun Rig.realCar(slot: Int = 1, long: String = "26.0", lat: String = "3.4") {
        val s = RoadProps.slot(slot)
        car[RoadProps.Scene.OBJNR.name] = "0"
        car[s.longDist.name] = long; car[s.latDist.name] = lat
        car[s.longSign.name] = "0"; car[s.latSign.name] = "1"
        car[s.width.name] = "1.0"; car[s.length.name] = "4.4"; car[s.conf.name] = "1"; car[s.classification.name] = "0"
    }

    /**
     * A still-occupied slot whose position reads 0 holds its last REAL position (marked held, never moved, never at 0 m),
     * for at most POSITION_TTL_MS after that position was read. (Before the hold, the object vanished at once.)
     */
    @Test fun anOccupiedSlotWhosePositionReadsZeroHoldsItsLastPosition() {
        val r = Rig()
        val s = RoadProps.slot(1)
        r.realCar()
        r.engine.subscribe()
        r.runFor(6_000)
        val real = r.engine.scene.value.objects.single()
        assertFalse(real.held)
        assertEquals(26f, real.longM, 0.01f)
        // the position drops to 0 (size and CONF stay set)
        r.car[s.longDist.name] = "0.0"; r.car[s.latDist.name] = "0.0"
        val dropAt = r.clock
        var heldSeen = false
        while (r.clock < dropAt + RoadData.POSITION_TTL_MS - 500) {
            r.clock += r.engine.step().coerceAtLeast(1)
            val o = r.engine.scene.value.objects.singleOrNull() ?: continue
            assertEquals("held where it was", 26f, o.longM, 0.01f)
            assertEquals(3.4f, o.latM, 0.01f)
            if (o.held) heldSeen = true
        }
        assertTrue(heldSeen)
        assertEquals(RoadDecode.POSITION_BETWEEN_UPDATES, r.engine.decoded.value.getValue(1).reason)
        // a real position again: drawn from it, not held
        r.car[s.longDist.name] = "46.0"; r.car[s.latDist.name] = "3.6"
        r.runFor(3_000)
        val back = r.engine.scene.value.objects.single()
        assertFalse(back.held)
        assertEquals(46f, back.longM, 0.01f)
        // the position stays 0: the hold ends POSITION_TTL_MS after the last real read
        r.car[s.longDist.name] = "0.0"; r.car[s.latDist.name] = "0.0"
        r.runFor(RoadData.POSITION_TTL_MS + 1_500)
        assertTrue(r.engine.scene.value.objects.isEmpty())
    }

    /** An emptied slot (size 0, CONF 0, class 9) is removed as soon as that is read, not held. */
    @Test fun anEmptiedSlotIsRemovedNotHeld() {
        val r = Rig()
        val s = RoadProps.slot(1)
        r.realCar()
        r.engine.subscribe()
        r.runFor(6_000)
        assertEquals(1, r.engine.scene.value.objects.size)
        r.car[s.longDist.name] = "0.0"; r.car[s.latDist.name] = "0.0"
        r.car[s.width.name] = "0.0"; r.car[s.length.name] = "0.0"; r.car[s.conf.name] = "0"; r.car[s.classification.name] = "9"
        // never a phantom at 0, and gone once its size and level read 0 (or its last real position is too old)
        val end = r.clock + RoadData.POSITION_TTL_MS + 1_000
        var emptySeenAt: Long? = null
        while (r.clock < end) {
            r.clock += r.engine.step().coerceAtLeast(1)
            for (o in r.engine.scene.value.objects) assertEquals(26f, o.longM, 0.01f)
            if (r.engine.decoded.value[1]?.reason == "all zero (empty slot)") emptySeenAt = emptySeenAt ?: r.clock
            if (emptySeenAt != null) assertTrue("held after the slot read empty", r.engine.scene.value.objects.isEmpty())
        }
        assertTrue(r.engine.scene.value.objects.isEmpty())
    }

    /** Only one axis reads 0 between updates: the object never jumps to 0 m beside us or into our lane. */
    @Test fun aPartialZeroNeverMovesTheObject() {
        val r = Rig()
        val s = RoadProps.slot(1)
        r.realCar(long = "26.0", lat = "3.4")
        r.engine.subscribe()
        r.runFor(6_000)
        val end = r.clock + 20_000
        var k = 0
        while (r.clock < end) {
            // every other second one axis reads 0, the other its real value
            val phase = (r.clock / 1_000) % 4
            r.car[s.longDist.name] = if (phase == 1L) "0.0" else "26.0"
            r.car[s.latDist.name] = if (phase == 3L) "0.0" else "3.4"
            r.clock += r.engine.step().coerceAtLeast(1)
            for (o in r.engine.scene.value.objects) {
                k++
                assertEquals("long at ${r.clock}", 26f, o.longM, 0.01f)
                assertEquals("lat at ${r.clock}", 3.4f, o.latM, 0.01f)
            }
        }
        assertTrue("$k", k > 60)                               // one step per snapshot (4 a second)
    }

    /** Only a position reading 0 between updates is held: any other rejection (here: out of range) clears the slot. */
    @Test fun anotherRejectionIsNotHeld() {
        val r = Rig()
        val s = RoadProps.slot(1)
        r.realCar()
        r.engine.subscribe()
        r.runFor(6_000)
        assertEquals(1, r.engine.scene.value.objects.size)
        r.car[s.latDist.name] = "40.0"                      // the slot still occupied (size, CONF set)
        val end = r.clock + 3_000
        var rejectedAt: Long? = null
        while (r.clock < end) {
            r.clock += r.engine.step().coerceAtLeast(1)
            for (o in r.engine.scene.value.objects) assertFalse("a rejection is not held", o.held)
            val reason = r.engine.decoded.value[1]?.reason
            if (reason != null && reason.startsWith("lateral out of range")) rejectedAt = rejectedAt ?: r.clock
            if (rejectedAt != null) assertTrue("still drawn after the rejection", r.engine.scene.value.objects.isEmpty())
        }
        assertNotNull(rejectedAt)
    }

    /** The objects carry the slot's position read period (the smoother waits that long for a second sample). */
    @Test fun objectsCarryTheirReadPeriod() {
        val r = Rig()
        r.carAhead()
        r.engine.subscribe()
        r.runFor(8_000)
        val p = r.engine.scene.value.objects.single().posPeriodMs
        assertNotNull(p)
        assertTrue("period $p", p!! in 100L..10_000L)
    }

    @Test fun theCruisesTargetAndStateReachTheScene() {
        val r = Rig()
        r.carAhead()
        r.car[RoadProps.slot(1).id.name] = "17"
        r.car[RoadProps.Scene.ACC_PRIMARY_TARGET.name] = "17"
        r.car[RoadProps.Scene.ACC_STATE.name] = "2"
        r.engine.subscribe()
        r.runFor(8_000)
        val s = r.engine.scene.value
        assertEquals(17, s.accPrimaryId)
        assertEquals(null, s.accSecondaryId)                                 // 0: none
        assertEquals(AccState.ON, s.accState)
        assertEquals(17, s.objects.single().id)
        // the cruise's reads are only ever GETs of its three display signals
        assertTrue(r.reads.any { it.second == RoadProps.Scene.ACC_PRIMARY_TARGET.name })
    }

    @Test fun readsThatKeepFailingSaySoAndRecover() {
        var fail = true
        lateinit var rig: Rig
        rig = Rig(readOverride = { p ->
            if (fail) VhalBridge.Result.Err("InvocationTargetException")
            else VhalBridge.Result.Ok(rig.car[p.name] ?: if (p.t == "F") "0.0" else "0")
        })
        rig.engine.subscribe()
        rig.runFor(5_000)
        assertEquals(Status.READS_FAILING, rig.engine.scene.value.status)
        fail = false
        rig.runFor(5_000)
        assertEquals(Status.NO_OBJECTS, rig.engine.scene.value.status)
        assertEquals(AccState.OFF, rig.engine.scene.value.accState)          // the catalog default 0: off
    }
}
