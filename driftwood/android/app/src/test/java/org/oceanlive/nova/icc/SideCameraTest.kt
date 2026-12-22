package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.SideCamera.Side
import org.oceanlive.nova.icc.SideCamera.Step
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.ui.DockShortcuts
import org.oceanlive.nova.ui.ShortcutId
import org.oceanlive.nova.ui.ShortcutPlace
import org.oceanlive.nova.ui.StripGate
import org.oceanlive.nova.ui.StripRules

class SideCameraTest {
    @After fun tearDown() { VhalBridge.resetForTest(); GatedWrites.resetForTest(); SideCamera.resetForTest() }

    @Test fun openIsOneViewRequest() {
        assertEquals(listOf(Step("ICC_VIEWREQ", 2)), SideCamera.plan(Side.LEFT, null))
        assertEquals(listOf(Step("ICC_VIEWREQ", 3)), SideCamera.plan(Side.RIGHT, null))
        assertEquals(listOf(Step("ICC_VIEWREQ", 3)), SideCamera.plan(Side.RIGHT, Side.LEFT))   // switch sides
    }

    @Test fun secondTapClosesTheStockWay() {
        assertEquals(listOf(Step("ICC_SVS_CAMVWCNCLREQ", 1), Step(null, 300), Step("ICC_SVS_CAMVWCNCLREQ", 0),
            Step("ICC_VIEWREQ", 0)), SideCamera.plan(Side.LEFT, Side.LEFT))
    }

    @Test fun everyPlannedWriteIsAllowedInParkOnly() {
        val now = 1_000_000L
        GatedWrites.now = { now }
        val tap = GatedWrites.tap("test")
        fun readings(g: Gear?) = GatedWrites.Readings(0, null, null, 0.0, 1, g, false)
        for (side in Side.entries) for (showing in listOf(null, Side.LEFT, Side.RIGHT)) {
            for (s in SideCamera.plan(side, showing)) {
                val name = s.name ?: continue
                val t = GatedWrites.Target.byName(name)!!
                assertNull("$side/$showing $s", GatedWrites.check(t, s.value, readings(Gear.P), tap, "locked", null, now, null))
                if (s.value in t.releases) continue          // closing: the view request 0 and the cancel's 0
                for (g in listOf(null, Gear.R, Gear.N, Gear.D))
                    assertTrue(GatedWrites.check(t, s.value, readings(g), tap, "locked", null, now, null) != null)
                assertTrue(GatedWrites.check(t, s.value, readings(Gear.P), null, "locked", null, now, null) != null)   // no tap
            }
        }
        GatedWrites.resetForTest()
    }

    @Test fun runsThroughTheBridgeAndStopsAtARefusal() {
        val car = FakeCar().install()
        try {
            var slept = 0L
            val tap = GatedWrites.tap("test")
            val write = { n: String, v: Int -> GatedWrites.camera(n, v, tap, "test") }
            assertNull(SideCamera.runSteps(SideCamera.plan(Side.LEFT, null), write) { slept += it })
            assertNull(SideCamera.runSteps(SideCamera.plan(Side.LEFT, Side.LEFT), write) { slept += it })
            assertEquals(listOf("SETI ${0x21400794} 2", "SETI ${0x21401091} 1", "SETI ${0x21401091} 0", "SETI ${0x21400794} 0"),
                car.sets)
            assertEquals(300L, slept)
            car.sent.clear()
            VhalBridge.gear = { Gear.D }; car.values[GatedWrites.GEAR_SIG] = "4"
            val err = SideCamera.runSteps(SideCamera.plan(Side.RIGHT, null), write) { }
            assertTrue(err!!.startsWith("refused: only in Park"))
            assertTrue(car.sets.isEmpty())
            assertEquals("Right camera: Park only", SideCamera.message(Side.RIGHT, false, err))
            assertEquals("Left camera needs the VHAL bridge", SideCamera.message(Side.LEFT, false, VhalBridge.NOT_AVAILABLE))
            assertEquals("Left camera closed", SideCamera.message(Side.LEFT, true, null))
        } finally { car.uninstall() }
    }

    private val view = "SETI ${0x21400794}"; private val cancel = "SETI ${0x21401091}"
    private fun withCar(body: (FakeCar) -> Unit) { val car = FakeCar().install(); SideCamera.resetForTest(); try { body(car) } finally { car.uninstall() } }
    private fun FakeCar.tap(side: Side) = SideCamera.press(side, GatedWrites.tap("test")) { clock += it }

    /** Out of Park the cancel pulse is refused; the view request 0 still goes out and closes it. */
    @Test fun theSecondTapClosesItOutOfParkToo() = withCar { car ->
        assertTrue(car.tap(Side.LEFT).contains("Tap again to close")); assertEquals(Side.LEFT, SideCamera.showing)
        car.sent.clear()
        VhalBridge.gear = { Gear.D }; car.values[GatedWrites.GEAR_SIG] = "4"
        assertEquals("Left camera closed", car.tap(Side.LEFT))
        assertEquals(listOf("$view 0"), car.sets); assertNull(SideCamera.showing)
        // an opening is refused there
        assertEquals("Left camera: Park only", car.tap(Side.LEFT)); assertNull(SideCamera.showing)
    }

    /** No picture while driving: a view opened in Park is closed when the car leaves Park or gets faster than 16 km/h. */
    @Test fun anOpenViewIsClosedWhenTheCarDrivesOff() {
        for ((why, change) in listOf<Pair<String, (FakeCar) -> Unit>>(
            "D" to { VhalBridge.gear = { Gear.D }; it.values[GatedWrites.GEAR_SIG] = "4" },
            "the signal alone" to { it.values[GatedWrites.GEAR_SIG] = "3" },
            "gear unknown" to { it.values[GatedWrites.GEAR_SIG_VLD] = "0" },
            "above 16 km/h" to { it.values[GatedWrites.SPEED] = "17.0" },
            "in Demo" to { VhalBridge.demo = { true }; VhalBridge.gear = { null }; it.values[GatedWrites.GEAR_SIG] = "4" },
        )) withCar { car ->
            car.tap(Side.RIGHT); car.sent.clear()
            repeat(5) { SideCamera.look() }
            assertTrue("$why: stays open in Park", car.sets.isEmpty()); assertEquals(Side.RIGHT, SideCamera.showing)
            change(car)
            SideCamera.look(); assertTrue("$why: one odd reading", car.sets.isEmpty())
            SideCamera.look()
            assertEquals(why, listOf("$view 0"), car.sets); assertNull(why, SideCamera.showing)
            SideCamera.look(); assertEquals("$why: once", 1, car.sets.size)
        }
    }

    /** Held back by the update flag (Park, but the gear signal went invalid): tried again until it goes through. */
    @Test fun aCloseThatDoesntGoThroughIsTriedAgain() = withCar { car ->
        car.tap(Side.LEFT); car.sent.clear()
        car.values[GatedWrites.GEAR_SIG_VLD] = "0"; car.values[GatedWrites.FLASH_FLAG] = "1"
        repeat(3) { SideCamera.look() }
        assertTrue(car.sets.isEmpty()); assertEquals("still to be closed", Side.LEFT, SideCamera.showing)
        car.values[GatedWrites.FLASH_FLAG] = "0"
        SideCamera.look()
        assertEquals(listOf("$view 0"), car.sets); assertNull(SideCamera.showing)
    }

    /** The update flag may read something else than 0 on the road: the view is closed all the same. */
    @Test fun anUpdateFlagNeverKeepsItOpenWhileDriving() = withCar { car ->
        car.tap(Side.LEFT); car.sent.clear()
        VhalBridge.gear = { null }; car.values[GatedWrites.GEAR_SIG] = "4"; car.values[GatedWrites.SPEED] = "50.0"; car.values[GatedWrites.FLASH_FLAG] = "1"
        repeat(2) { SideCamera.look() }
        assertEquals(listOf("$view 0"), car.sets); assertFalse(SideCamera.open)
    }

    /** The bridge took the request but no answer came (an exception, or a closed connection): it is watched all the same. */
    @Test fun anUnansweredOpenIsWatchedToo() {
        val lost = listOf<(String) -> String?>({ throw java.io.IOException("no answer") }, { null }, { "" })
        for ((i, how) in lost.withIndex()) withCar { car ->
            val real = VhalBridge.transport
            VhalBridge.transport = VhalBridge.Transport { l -> if (l == "$view 2") { car.sent += l; how(l) } else real.exchange(l) }
            assertTrue(car.tap(Side.LEFT).contains("didn't open") || i == 0)
            assertEquals("$i", Side.LEFT, SideCamera.showing)
        }
        // refused by the bridge itself: nothing opened
        withCar { car ->
            val real = VhalBridge.transport
            VhalBridge.transport = VhalBridge.Transport { l -> if (l == "$view 2") "ERR unsupported property" else real.exchange(l) }
            car.tap(Side.LEFT)
            assertNull(SideCamera.showing)
        }
    }

    /** The bridge is there but the view request got no answer in time: the view may be open, so it is closed outside Park. */
    @Test fun aViewRequestWithoutAReplyIsClosedOutsidePark() = withCar { car ->
        val real = VhalBridge.transport
        VhalBridge.transport = VhalBridge.Transport { l -> if (l == "$view 3") { car.sent += l; throw VhalBridge.NoReplyException() } else real.exchange(l) }
        assertTrue(car.tap(Side.RIGHT).contains(VhalBridge.NO_REPLY)); assertTrue(VhalBridge.unanswered(VhalBridge.NO_REPLY))
        assertEquals(Side.RIGHT, SideCamera.showing)
        VhalBridge.transport = real; car.sent.clear()
        repeat(3) { SideCamera.look() }
        assertTrue("stays open in Park", car.sets.isEmpty())
        VhalBridge.gear = { Gear.D }; car.values[GatedWrites.GEAR_SIG] = "4"
        repeat(2) { SideCamera.look() }
        assertEquals(listOf("$view 0"), car.sets); assertNull(SideCamera.showing)
    }

    /** Without the bridge (most cars) the message says so, whatever else can't be read then, and nothing is tried or logged. */
    @Test fun withoutTheBridgeATapSaysSo() = withCar { car ->
        VhalBridge.transport = VhalBridge.Transport { throw java.io.IOException("refused") }
        assertEquals("Left camera needs the VHAL bridge", car.tap(Side.LEFT))
        assertEquals("Right camera needs the VHAL bridge", car.tap(Side.RIGHT))
        assertTrue(GatedWrites.entries().isEmpty()); assertFalse(SideCamera.open)
    }

    /** The pulse was cut off after its 1: its 0 goes out before the view request 0, and is tried until the car takes it. */
    @Test fun theCancelNeverStaysAtOne() {
        fun cutOff(car: FakeCar, dead: (String) -> Boolean) {
            car.tap(Side.LEFT); car.sent.clear()
            val real = VhalBridge.transport
            VhalBridge.transport = VhalBridge.Transport { l -> if (dead(l)) { if (l == "$cancel 1") car.sent += l; throw java.io.IOException("cut off") } else real.exchange(l) }
            car.tap(Side.LEFT)
            VhalBridge.transport = real; car.clock += VhalBridge.PROBE_DOWN_TTL_MS
        }
        // the 1 went out, its answer didn't come back and the bridge was gone for the rest
        withCar { car ->
            cutOff(car) { it == "$cancel 1" }
            assertEquals(listOf("$cancel 1"), car.sets); assertTrue(SideCamera.open)
            VhalBridge.gear = { null }; car.values[GatedWrites.GEAR_SIG] = "4"; car.values[GatedWrites.SPEED] = "50.0"
            SideCamera.look()
            assertEquals(listOf("$cancel 1", "$cancel 0", "$view 0"), car.sets); assertFalse(SideCamera.open)
        }
        // only the cancel's 0 failed: the view is closed, the 0 is still sent
        withCar { car ->
            car.tap(Side.LEFT); car.sent.clear()
            val real = VhalBridge.transport
            VhalBridge.transport = VhalBridge.Transport { l -> if (l == "$cancel 0") "ERR busy" else real.exchange(l) }
            assertEquals("Left camera closed", car.tap(Side.LEFT)); assertNull(SideCamera.showing); assertTrue(SideCamera.open)
            VhalBridge.transport = real; car.sent.clear()
            SideCamera.look(); assertEquals(listOf("$cancel 0"), car.sets); assertFalse(SideCamera.open)
            SideCamera.look(); assertEquals(1, car.sets.size)
        }
    }

    /** Driftwood restarts with a view open: it is closed at once, in any gear, and tried until the car takes it. */
    @Test fun aRestartClosesWhatWasOpen() {
        for ((sig, kmh) in listOf("1" to "0.0", "4" to "0.0", "4" to "50.0")) withCar { car ->
            var record: String? = null
            val seen = ArrayList<String?>()
            SideCamera.save = { seen += it; record = it; true }
            val real = VhalBridge.transport
            VhalBridge.transport = VhalBridge.Transport { l -> if (l.startsWith("SETI")) assertNotNull("saved before $l", record); real.exchange(l) }
            car.tap(Side.RIGHT)
            assertEquals(listOf<String?>("3"), seen)
            SideCamera.resetForTest(); car.sent.clear()                  // the process is gone, the record isn't
            car.values[GatedWrites.GEAR_SIG] = sig; car.values[GatedWrites.SPEED] = kmh
            VhalBridge.gear = { if (sig == "1") Gear.P else null }
            SideCamera.save = { record = it; true }
            SideCamera.restore(record); assertTrue(SideCamera.open)
            VhalBridge.transport = VhalBridge.Transport { throw java.io.IOException("not there yet") }
            repeat(3) { SideCamera.look() }
            assertEquals("kept until the car took it", "3", record)
            VhalBridge.transport = real; car.clock += VhalBridge.PROBE_DOWN_TTL_MS
            SideCamera.look()
            assertEquals(listOf("$view 0"), car.sets); assertFalse(SideCamera.open); assertNull(record)
        }
        // stopped in the middle of the cancel pulse: both releases
        withCar { car ->
            var record: String? = "2c"
            SideCamera.save = { record = it; true }
            SideCamera.restore(record)
            SideCamera.look()
            assertEquals(listOf("$cancel 0", "$view 0"), car.sets); assertNull(record)
        }
        for ((side, c) in listOf(Side.LEFT to false, Side.RIGHT to true, null to true)) assertEquals(side to c, SideCamera.decode(SideCamera.encode(side, c)))
        assertNull(SideCamera.encode(null, false)); assertEquals(null to false, SideCamera.decode(null))
        // nothing is opened that couldn't be closed after a restart
        withCar { car ->
            SideCamera.save = { false }
            assertTrue(car.tap(Side.LEFT).contains("didn't open")); assertTrue(car.sets.isEmpty())
        }
    }

    /** The cancel's 0 is still tried when its 1 failed, and the message goes by the view request itself. */
    @Test fun releasesStillGoOutAfterAFailedStep() {
        val sent = ArrayList<String>()
        val write = { n: String, v: Int -> sent += "$n=$v"; if (v == 1) VhalBridge.Result.Err("refused: x") else VhalBridge.Result.Ok(null) }
        assertNull(SideCamera.runSteps(SideCamera.plan(Side.LEFT, Side.LEFT), write) { })
        assertEquals(listOf("ICC_SVS_CAMVWCNCLREQ=1", "ICC_SVS_CAMVWCNCLREQ=0", "ICC_VIEWREQ=0"), sent)
        assertNotNull(SideCamera.runSteps(SideCamera.plan(Side.LEFT, null), { _, _ -> VhalBridge.Result.Err("no") }) { })
    }

    @Test fun shortcutsAreParkOnlyAndOnTheCarOnly() {
        val car = ShortcutPlace(fisker = true); val box = ShortcutPlace(fisker = false)
        for (id in listOf(ShortcutId.LEFT_CAMERA, ShortcutId.RIGHT_CAMERA)) {
            assertTrue(id in DockShortcuts.available(car))
            assertTrue(id !in DockShortcuts.available(box))
            assertEquals(StripGate.PARK_ONLY, StripRules.gate(id, parked = false))
        }
        assertEquals(listOf(ShortcutId.LEFT_CAMERA, ShortcutId.RIGHT_CAMERA),
            DockShortcuts.parse("left_camera,right_camera", car).map { it.id })
    }
}
