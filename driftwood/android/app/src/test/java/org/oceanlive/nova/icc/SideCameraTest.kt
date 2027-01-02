package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.SideCamera.By
import org.oceanlive.nova.icc.SideCamera.Side
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.ui.DockShortcuts
import org.oceanlive.nova.ui.ShortcutId
import org.oceanlive.nova.ui.ShortcutPlace
import org.oceanlive.nova.ui.StripGate
import org.oceanlive.nova.ui.StripRules
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/** The view request itself: what goes out for the page and for the turn signal, and that what was opened is closed. */
class SideCameraTest {
    @After fun tearDown() { VhalBridge.resetForTest(); GatedWrites.resetForTest(); SideCamera.resetForTest() }

    private companion object { const val P = 1; const val R = 3; const val D = 4 }
    private val view = "SETI ${0x21400794}"; private val cancel = "SETI ${0x21401091}"
    private fun withCar(body: (FakeCar) -> Unit) { val car = FakeCar().install(); SideCamera.resetForTest(); try { body(car) } finally { car.uninstall() } }
    private fun FakeCar.drive(sig: Int, kmh: Double) { values[GatedWrites.GEAR_SIG] = "$sig"; values[GatedWrites.SPEED] = "$kmh"; VhalBridge.gear = { null } }
    private fun FakeCar.sends(v: Int) { values[GatedWrites.VIEW_SHOWN] = if (v == 0) "0" else "1"; values[GatedWrites.VIEW_STATUS] = "$v" }
    private fun tap(side: Side) = SideCamera.pressLive(side, GatedWrites.tap("test"))
    private fun FakeCar.signal(side: Side) = SideCamera.pressTurn(GatedWrites.signal(side, clock))

    /** One write opens it, one closes it; nothing else is ever sent. */
    @Test fun oneWriteEach() = withCar { car ->
        assertNull(tap(Side.LEFT)); assertNull(tap(Side.RIGHT)); assertEquals(Side.RIGHT to By.PAGE, SideCamera.showing to SideCamera.by)
        SideCamera.close(By.PAGE, "t"); SideCamera.close(By.PAGE, "t")
        car.clock += SideCamera.PAUSE_MS; car.drive(D, 5.0); assertNull(car.signal(Side.LEFT)); assertEquals(Side.LEFT to By.SIGNAL, SideCamera.showing to SideCamera.by)
        SideCamera.close(By.SIGNAL, "t")
        assertEquals(listOf("$view 2", "$view 3", "$view 0", "$view 2", "$view 0"), car.sets)
        assertNull(SideCamera.showing); assertNull(SideCamera.by); assertFalse(SideCamera.open)
    }

    /** Neither closes what the other has open, and the signal never asks over an open view. */
    @Test fun eachHasItsOwnView() = withCar { car ->
        car.drive(D, 5.0); tap(Side.LEFT); car.sent.clear()
        SideCamera.close(By.SIGNAL, "t"); assertEquals(SideCamera.BUSY, car.signal(Side.RIGHT)); assertTrue(car.sets.isEmpty())
        SideCamera.close(By.PAGE, "t"); car.clock += SideCamera.PAUSE_MS; assertNull(car.signal(Side.RIGHT)); car.sent.clear()
        SideCamera.close(By.PAGE, "t"); assertTrue(car.sets.isEmpty())
        SideCamera.takeOver(); SideCamera.close(By.SIGNAL, "t"); assertTrue("the page has it now", car.sets.isEmpty())
        SideCamera.close(By.PAGE, "t"); assertEquals(listOf("$view 0"), car.sets)
    }

    @Test fun thePagesViewStaysWhileItsRuleHolds() = withCar { car ->
        tap(Side.LEFT); car.sent.clear()
        repeat(3) { SideCamera.look() }; car.drive(D, 12.0); repeat(5) { SideCamera.look() }
        assertTrue("P, and D at walking pace", car.sets.isEmpty())
        car.drive(D, 17.0); SideCamera.look(); assertTrue("one odd reading", car.sets.isEmpty())
        SideCamera.look(); assertEquals(listOf("$view 0"), car.sets); assertNull(SideCamera.showing)
        SideCamera.look(); assertEquals("once", 1, car.sets.size)
    }

    @Test fun anUnknownGearOrReverseClosesThePagesView() {
        for ((why, change) in listOf<Pair<String, (FakeCar) -> Unit>>(
            "reverse" to { it.drive(R, 1.0) }, "gear unknown" to { it.values[GatedWrites.GEAR_SIG_VLD] = "0" }, "no speed" to { it.values.remove(GatedWrites.SPEED) },
        )) withCar { car ->
            tap(Side.RIGHT); car.sent.clear(); change(car)
            repeat(2) { SideCamera.look() }
            assertEquals(why, listOf("$view 0"), car.sets)
        }
    }

    /** The turn signal's view has a stricter rule: only the car's own valid signal in a forward gear keeps it. */
    @Test fun theSignalsViewClosesOutOfAForwardGear() {
        for ((why, change) in listOf<Pair<String, (FakeCar) -> Unit>>(
            "P" to { it.drive(P, 0.0) }, "N" to { it.drive(2, 5.0) }, "invalid" to { it.values[GatedWrites.GEAR_SIG_VLD] = "0" },
            "only the head unit's gear" to { it.values.remove(GatedWrites.GEAR_SIG); VhalBridge.gear = { Gear.D } }, "too fast" to { it.drive(D, 16.1) },
        )) withCar { car ->
            car.drive(D, 5.0); car.signal(Side.RIGHT); car.sends(3); car.sent.clear()
            repeat(3) { SideCamera.look() }; assertTrue(car.sets.isEmpty())
            change(car); repeat(2) { SideCamera.look() }
            assertEquals(why, listOf("$view 0"), car.sets); assertFalse(SideCamera.open)
        }
    }

    /** In reverse nothing is written for the turn signal's view, not even its end; that follows as soon as the car is out of it. */
    @Test fun nothingOfTheSignalsIsWrittenInReverse() = withCar { car ->
        var record: String? = null
        SideCamera.save = { record = it; true }
        car.drive(D, 5.0); car.signal(Side.LEFT); car.sends(2); car.sent.clear()
        car.drive(R, 0.0); car.sends(4); val lines = ArrayList<String>(); GatedWrites.sink = { lines += it }
        SideCamera.close(By.SIGNAL, "reverse"); repeat(200) { SideCamera.look() }
        assertEquals("once, for the test in the car", listOf("side camera: in reverse the car sends view 4, the request 2 stands"), lines)
        assertTrue(car.sets.isEmpty()); assertTrue(SideCamera.open); assertEquals("still to be closed after a restart", "2s", record)
        car.values[GatedWrites.GEAR_SIG_VLD] = "0"; SideCamera.look(); assertTrue("reverse, though not valid", car.sets.isEmpty()); car.values[GatedWrites.GEAR_SIG_VLD] = "1"
        car.drive(D, 0.0); SideCamera.look(); assertTrue("the car still shows its rear camera", car.sets.isEmpty())
        car.sends(0); SideCamera.look()
        assertEquals("at the first look", listOf("$view 0"), car.sets); assertFalse(SideCamera.open); assertNull(record)
    }

    /** Any other view than the one Driftwood asked for isn't closed by the signal's end, the other side's neither. */
    @Test fun aViewOfTheCarsOwnIsLeftAlone() {
        for (side in Side.entries) {
            for (v in 1..8) assertEquals("$v", v != side.value, SideCamera.held(v, side))
            assertFalse(SideCamera.held(null, side)); assertFalse(SideCamera.held(0, side))
        }
        withCar { car ->
            car.drive(D, 5.0); car.signal(Side.LEFT); car.sends(3); car.sent.clear()
            SideCamera.close(By.SIGNAL, "t"); repeat(20) { SideCamera.look() }; assertTrue("the car's own right view", car.sets.isEmpty())
            car.sends(0); SideCamera.look(); assertEquals(listOf("$view 0"), car.sets)
        }
    }

    // ---- reverse, selected at the worst moment ----

    private val gearLine = "GETI ${VhalProps.byName.getValue(GatedWrites.GEAR_SIG).id}"
    /** Runs [then] behind the [n]th answer to [line] from now on. */
    private fun after(line: String, n: Int, then: () -> Unit) {
        val real = VhalBridge.transport; var seen = 0
        VhalBridge.transport = VhalBridge.Transport { l -> real.exchange(l).also { if (l == line && ++seen == n) then() } }
    }

    /** Another write holds the bridge while the driver selects reverse: the request that waited behind it doesn't go out. */
    @Test fun aRequestThatWaitedLooksAtTheGearAgain() {
        for (signal in listOf(true, false)) withCar { car ->
            car.drive(D, 5.0)
            val real = VhalBridge.transport; val inOther = CountDownLatch(1); val go = CountDownLatch(1)
            VhalBridge.transport = VhalBridge.Transport { l -> if (l.startsWith("SETI") && !l.startsWith(view)) { inOther.countDown(); go.await() }; real.exchange(l) }
            val climate = ClimateControl.Control.entries.first { ClimateControl.check(it, 1, false) == null }
            val other = thread { VhalBridge.writeClimate(climate, 1) }; inOther.await()
            var err: String? = null
            val asks = thread { err = if (signal) car.signal(Side.LEFT) else tap(Side.LEFT) }
            while (asks.state != Thread.State.BLOCKED) Thread.sleep(2)
            car.drive(R, 0.0); go.countDown(); other.join(); asks.join()
            assertEquals("refused: ${GatedWrites.LIVE_REVERSE}", err); assertTrue("$signal", car.sets.none { it.startsWith(view) }); assertFalse(SideCamera.open)
        }
    }

    @Test fun theLastLookAtTheGear() {
        for (signal in listOf(true, false)) for ((why, change) in listOf<Pair<String, (FakeCar) -> Unit>>(
            "reverse" to { it.drive(R, 0.0) }, "no answer" to { it.values.remove(GatedWrites.GEAR_SIG) }, "a late one" to { it.clock += GatedWrites.LAST_LOOK_MS + 1 })) withCar { car ->
            car.drive(D, 5.0); var n = 0; val real = VhalBridge.transport
            // the first answer is the look that says yes, the second the one right before the request
            VhalBridge.transport = VhalBridge.Transport { l -> if (l == gearLine && ++n == 2) change(car); real.exchange(l) }
            assertNotNull(why, if (signal) car.signal(Side.RIGHT) else tap(Side.RIGHT)); assertTrue("$why, $signal", car.sets.isEmpty()); assertFalse(SideCamera.open)
        }
        assertNull(GatedWrites.lastGearReason(D, true, null)); assertNotNull(GatedWrites.lastGearReason(R, true, Gear.D)); assertNotNull(GatedWrites.lastGearReason(null, true, Gear.D)); assertNotNull(GatedWrites.lastGearReason(0, true, Gear.D))
        // a car that never had the signal goes by the head unit's own gear
        assertNull(GatedWrites.lastGearReason(null, false, Gear.D)); for (g in listOf(null, Gear.R, Gear.UNKNOWN)) assertNotNull("$g", GatedWrites.lastGearReason(null, false, g))
    }

    /** It crossed with reverse all the same: taken back with one 0, at once, and nothing after that. */
    @Test fun aRequestThatCrossedWithReverseIsTakenBack() {
        withCar { car ->
            car.drive(D, 5.0); car.onSet = { n, v -> if (n.endsWith("ICC_VIEWREQ") && v == "2") car.drive(R, 0.0) }
            assertEquals("refused: ${GatedWrites.LIVE_REVERSE}", car.signal(Side.LEFT)); assertEquals(listOf("$view 2", "$view 0"), car.sets); assertFalse(SideCamera.open)
            car.sends(4); repeat(200) { car.clock += 500; SideCamera.look() }; assertEquals(2, car.sets.size)
        }
        withCar { car ->                                                               // the 0 isn't taken at first
            car.drive(D, 5.0); val real = VhalBridge.transport; var busy = true
            car.onSet = { n, v -> if (n.endsWith("ICC_VIEWREQ") && v == "2") car.drive(R, 0.0) }
            VhalBridge.transport = VhalBridge.Transport { l -> if (busy && l == "$view 0") "ERR busy" else real.exchange(l) }
            car.signal(Side.LEFT); assertTrue(SideCamera.open); busy = false; SideCamera.look(); assertEquals(listOf("$view 2", "$view 0"), car.sets); assertFalse(SideCamera.open)
        }
        withCar { car ->                                                               // seen in a forward gear first: reverse came later, nothing is written
            car.drive(D, 5.0); car.signal(Side.LEFT); car.sent.clear(); car.drive(R, 0.0); SideCamera.close(By.SIGNAL, "t"); repeat(20) { SideCamera.look() }; assertTrue(car.sets.isEmpty())
        }
    }

    /** The signal ends just as reverse is selected: between Driftwood's looks, or right before the 0. */
    @Test fun aCloseThatCrossesWithReverseWaits() {
        for (n in 1..2) withCar { car ->
            car.drive(D, 5.0); car.signal(Side.LEFT); car.sends(2); car.sent.clear(); after(gearLine, n) { car.drive(R, 0.0) }
            SideCamera.close(By.SIGNAL, "the signal ended"); car.sends(4); repeat(100) { car.clock += 500; SideCamera.look() }
            assertTrue("$n: ${car.sets}", car.sets.isEmpty()); assertTrue(SideCamera.open)
            car.drive(D, 1.0); car.sends(0); SideCamera.look(); assertEquals(listOf("$view 0"), car.sets)
        }
    }

    /** The look right before the 0 comes late, and says reverse: that counts all the same. */
    @Test fun aLateReverseStillHoldsTheClose() = withCar { car ->
        car.drive(D, 5.0); car.signal(Side.LEFT); car.sent.clear(); var n = 0; val real = VhalBridge.transport
        VhalBridge.transport = VhalBridge.Transport { l -> if (l == gearLine && ++n == 3) { car.clock += 900; car.drive(R, 0.0) }; real.exchange(l) }
        SideCamera.close(By.SIGNAL, "t"); assertEquals(3, n); assertTrue(car.sets.isEmpty()); assertTrue(SideCamera.open)
    }

    /** Once in reverse, only the car's own valid signal ends it: a look without an answer doesn't, however long that lasts. */
    @Test fun anUnreadGearIsStillReverse() = withCar { car ->
        car.drive(D, 5.0); car.signal(Side.LEFT); car.sent.clear(); car.drive(R, 2.0); car.sends(4)
        SideCamera.close(By.SIGNAL, "t"); SideCamera.look()
        fun wait(why: String) { repeat(30) { car.clock += 500; SideCamera.look() }; assertTrue(why, car.sets.isEmpty()) }
        car.values.remove(GatedWrites.GEAR_SIG); wait("the gear unread")
        car.values.remove(GatedWrites.VIEW_STATUS); wait("the view too")
        val real = VhalBridge.transport; VhalBridge.transport = VhalBridge.Transport { l -> if (l.startsWith("GET")) throw VhalBridge.NoReplyException() else real.exchange(l) }
        wait("no answer to anything"); VhalBridge.transport = real
        car.drive(D, 2.0); car.values[GatedWrites.GEAR_SIG_VLD] = "0"; wait("another gear, but not valid")
        car.values[GatedWrites.GEAR_SIG_VLD] = "1"; SideCamera.look(); assertEquals(listOf("$view 0"), car.sets)
    }

    /** No gear at all, and none in reverse before: two seconds for it to come back, then it is closed all the same. */
    @Test fun aGearThatIsGoneHoldsItOnlyForAMoment() = withCar { car ->
        car.drive(D, 5.0); car.signal(Side.LEFT); car.sends(2); car.sent.clear(); car.values.remove(GatedWrites.GEAR_SIG)
        SideCamera.close(By.SIGNAL, "t"); while (car.sets.isEmpty() && car.clock < 1_100_000) { val t = car.clock; SideCamera.look(); if (car.sets.isEmpty()) car.clock = t + 500 }
        assertEquals(listOf("$view 0"), car.sets); assertTrue("${car.clock}", car.clock - 1_000_000 in SideCamera.BLIND_MS..SideCamera.BLIND_MS + 1_500)
    }

    // ---- after the close ----

    /** The signal's next request leaves the car two seconds to see the 0, also when that 0 came late. */
    @Test fun aPauseAfterEveryClose() = withCar { car ->
        car.drive(D, 5.0); car.signal(Side.LEFT); car.drive(R, 1.0); SideCamera.close(By.SIGNAL, "reverse"); car.clock += 8_000; car.drive(D, 1.0); SideCamera.look()
        car.sends(0); car.sent.clear(); assertEquals(SideCamera.BUSY, car.signal(Side.LEFT)); car.clock += SideCamera.PAUSE_MS - 100; assertEquals(SideCamera.BUSY, car.signal(Side.LEFT)); assertTrue(car.sets.isEmpty())
        car.clock += 100; assertNull(car.signal(Side.LEFT)); assertEquals(listOf("$view 2"), car.sets)
    }

    /** The car took the 0 and shows the view all the same: one more after a second, then it is said, and nothing else is sent. */
    @Test fun aPictureThatStays() {
        for (who in By.entries) withCar { car ->
            val left = ArrayList<SideCamera.Left?>(); SideCamera.onLeft = { left += it }; val lines = ArrayList<String>(); GatedWrites.sink = { lines += it }
            fun wait(ms: Long) { val until = car.clock + ms; while (car.clock < until) { val t = car.clock; SideCamera.look(); car.clock = maxOf(car.clock, minOf(t + 500, until)) } }
            car.drive(D, 5.0); if (who == By.SIGNAL) car.signal(Side.LEFT) else tap(Side.LEFT)
            car.sends(2); car.sent.clear(); SideCamera.close(who, "t"); assertEquals(SideCamera.Left.GOING, SideCamera.left(who)); assertFalse("the 0 was taken", SideCamera.open)
            wait(900); assertEquals(1, car.sets.size); wait(1_000); assertEquals(listOf("$view 0", "$view 0"), car.sets); assertTrue(left.isEmpty())
            wait(1_500); assertEquals(listOf<SideCamera.Left?>(SideCamera.Left.STILL), left); assertEquals(SideCamera.Left.STILL, SideCamera.stuck(who)); assertNull(SideCamera.stuck(By.entries.first { it != who }))
            wait(60_000); assertEquals("no more than that", 2, car.sets.size); assertEquals("$lines", 1, lines.count { "still sends view 2" in it && it.startsWith("side camera") })
            car.sends(0); SideCamera.look(); assertEquals(listOf(SideCamera.Left.STILL, null), left); assertNull(SideCamera.left(who))
        }
        for ((why, change) in listOf<Pair<String, (FakeCar) -> Unit>>("reverse" to { it.drive(R, 0.0) }, "the car's own view" to { it.sends(8) }, "gone" to { it.sends(0) })) withCar { car ->
            val left = ArrayList<SideCamera.Left?>(); SideCamera.onLeft = { left += it }
            car.drive(D, 5.0); car.signal(Side.LEFT); car.sends(2); SideCamera.close(By.SIGNAL, "t"); car.sent.clear(); change(car)
            repeat(20) { car.clock += 500; SideCamera.look() }; assertTrue(why, car.sets.isEmpty() && left.isEmpty()); assertNull(SideCamera.left(By.SIGNAL))
        }
        withCar { car ->                                                               // no gear to go by: not a second time
            tap(Side.LEFT); car.sends(2); SideCamera.close(By.PAGE, "t"); car.sent.clear(); car.values.remove(GatedWrites.GEAR_SIG); VhalBridge.gear = { null }
            repeat(20) { car.clock += 500; SideCamera.look() }; assertTrue(car.sets.isEmpty()); assertEquals(SideCamera.Left.STILL, SideCamera.stuck(By.PAGE))
        }
        withCar { car ->                                                               // a car that doesn't say which view it sends is taken at its word
            tap(Side.LEFT); SideCamera.close(By.PAGE, "t"); car.sent.clear(); repeat(20) { car.clock += 500; SideCamera.look() }; assertTrue(car.sets.isEmpty()); assertNull(SideCamera.left(By.PAGE))
        }
    }

    /** The bridge is gone with a view open: said after the second try, started once where that may be, closed as soon as it answers. */
    @Test fun aBridgeThatIsGone() = withCar { car ->
        val left = ArrayList<SideCamera.Left?>(); SideCamera.onLeft = { left += it }; var starts = 0; var may = false; SideCamera.startBridge = { if (may) starts++; may }
        tap(Side.LEFT); car.sent.clear(); assertTrue(left.isEmpty())
        val real = VhalBridge.transport; VhalBridge.transport = VhalBridge.Transport { throw java.io.IOException("gone") }; SideCamera.look()
        SideCamera.close(By.PAGE, "t"); SideCamera.look(); assertEquals(listOf<SideCamera.Left?>(SideCamera.Left.OWED), left); assertEquals(SideCamera.Left.OWED, SideCamera.stuck(By.PAGE))
        SideCamera.wakeBridge(); assertEquals("not on the road", 0, starts); may = true; repeat(5) { SideCamera.wakeBridge() }; assertEquals("once", 1, starts)
        repeat(70) { SideCamera.look() }; assertEquals(SideCamera.SLOW_MS, SideCamera.pause())
        VhalBridge.transport = real; car.clock += VhalBridge.PROBE_DOWN_TTL_MS; SideCamera.look()
        assertEquals(listOf("$view 0"), car.sets); assertEquals(listOf(SideCamera.Left.OWED, null), left); assertEquals(SideCamera.WATCH_MS, SideCamera.pause())
        // from before a restart: nobody knows whether anything is on the screen
        left.clear(); SideCamera.restore("2"); VhalBridge.transport = VhalBridge.Transport { throw java.io.IOException("not there yet") }; car.clock += 60_000; repeat(10) { SideCamera.look() }; assertTrue(left.isEmpty())
    }

    /** The long wait between two tries ends as soon as the bridge is back. */
    @Test fun theWaitEndsWithTheBridge() {
        fun slept(ms: Long, up: (Long) -> Boolean?): Long { var t = 0L; SideCamera.nap(ms, { up(t) }) { t += it }; return t }
        assertEquals(30_000, slept(30_000) { false }); assertEquals(30_000, slept(30_000) { true }); assertEquals(30_000, slept(30_000) { null })
        assertEquals(3_000, slept(30_000) { it >= 3_000 }); assertEquals(500, slept(500) { false }); assertEquals(700, slept(700) { true })
    }

    /** Held back by the update flag (Park, but the gear signal went invalid): tried again until it goes through. */
    @Test fun aCloseThatDoesntGoThroughIsTriedAgain() = withCar { car ->
        tap(Side.LEFT); car.sent.clear()
        car.values[GatedWrites.GEAR_SIG_VLD] = "0"; car.values[GatedWrites.FLASH_FLAG] = "1"
        repeat(3) { SideCamera.look() }
        assertTrue(car.sets.isEmpty()); assertEquals("still to be closed", Side.LEFT, SideCamera.showing)
        car.values[GatedWrites.FLASH_FLAG] = "0"
        SideCamera.look()
        assertEquals(listOf("$view 0"), car.sets); assertNull(SideCamera.showing)
    }

    /** The update flag may read something else than 0 on the road: the view is closed all the same. */
    @Test fun anUpdateFlagNeverKeepsItOpenWhileDriving() = withCar { car ->
        tap(Side.LEFT); car.sent.clear()
        car.drive(D, 50.0); car.values[GatedWrites.FLASH_FLAG] = "1"
        repeat(2) { SideCamera.look() }
        assertEquals(listOf("$view 0"), car.sets); assertFalse(SideCamera.open)
    }

    /** The bridge took the request but no answer came: the view may be open, so it is watched and closed all the same. */
    @Test fun anUnansweredOpenIsWatchedToo() {
        val lost = listOf<(String) -> String?>({ throw java.io.IOException("no answer") }, { null }, { "" }, { throw VhalBridge.NoReplyException() })
        for ((i, how) in lost.withIndex()) withCar { car ->
            val real = VhalBridge.transport
            VhalBridge.transport = VhalBridge.Transport { l -> if (l == "$view 2") { car.sent += l; how(l) } else real.exchange(l) }
            assertNotNull(tap(Side.LEFT)); assertEquals("$i", Side.LEFT, SideCamera.showing)
            VhalBridge.transport = real; car.clock += VhalBridge.PROBE_DOWN_TTL_MS; car.sent.clear()
            SideCamera.close(By.PAGE, "t"); assertEquals(listOf("$view 0"), car.sets)
        }
        withCar { car ->                                                               // refused by the bridge itself: nothing opened
            val real = VhalBridge.transport
            VhalBridge.transport = VhalBridge.Transport { l -> if (l == "$view 2") "ERR unsupported property" else real.exchange(l) }
            assertNotNull(tap(Side.LEFT)); assertNull(SideCamera.showing); assertTrue(car.sets.isEmpty())
        }
        withCar { car ->                                                               // no bridge at all: nothing is tried
            VhalBridge.transport = VhalBridge.Transport { throw java.io.IOException("refused") }
            assertEquals(VhalBridge.NOT_AVAILABLE, tap(Side.LEFT)); assertTrue(GatedWrites.entries().isEmpty()); assertFalse(SideCamera.open); assertTrue(car.sets.isEmpty())
        }
    }

    /** Driftwood restarts with a view open: it is closed, and tried until the car takes it. */
    @Test fun aRestartClosesWhatWasOpen() {
        for (signal in listOf(false, true)) for ((sig, kmh) in listOf(P to 0.0, D to 0.0, D to 50.0)) withCar { car ->
            var record: String? = null
            SideCamera.save = { record = it; true }
            val real = VhalBridge.transport
            VhalBridge.transport = VhalBridge.Transport { l -> if (l == "$view 3") assertNotNull("saved before $l", record); real.exchange(l) }
            car.drive(D, 5.0); if (signal) car.signal(Side.RIGHT) else tap(Side.RIGHT)
            assertEquals(if (signal) "3s" else "3", record)
            SideCamera.resetForTest(); car.sent.clear()                  // the process is gone, the record isn't
            car.drive(sig, kmh); SideCamera.save = { record = it; true }
            SideCamera.restore(record); assertTrue(SideCamera.open)
            VhalBridge.transport = VhalBridge.Transport { throw java.io.IOException("not there yet") }
            repeat(3) { SideCamera.look() }
            assertNotNull("kept until the car took it", record)
            VhalBridge.transport = real; car.clock += VhalBridge.PROBE_DOWN_TTL_MS
            SideCamera.look()
            assertEquals(listOf("$view 0"), car.sets); assertFalse(SideCamera.open); assertNull(record)
        }
        withCar { car ->                                                               // restarted in reverse: only once it is over
            car.drive(R, 0.0); SideCamera.restore("2s"); repeat(5) { SideCamera.look() }; assertTrue(car.sets.isEmpty())
            car.drive(P, 0.0); SideCamera.look(); assertEquals(listOf("$view 0"), car.sets)
        }
        withCar { car ->                                                               // what an older Driftwood left in the middle of its cancel pulse
            var record: String? = "2c"
            SideCamera.save = { record = it; true }
            SideCamera.restore(record); SideCamera.look()
            assertEquals(listOf("$cancel 0", "$view 0"), car.sets); assertNull(record)
        }
        for (side in listOf(Side.LEFT, Side.RIGHT)) for (c in listOf(false, true)) for (s in listOf(false, true))
            assertEquals(Triple(side, c, s), SideCamera.decode(SideCamera.encode(side, c, s)))
        assertEquals(Triple(null, true, false), SideCamera.decode(SideCamera.encode(null, true, signal = true)))
        assertNull(SideCamera.encode(null, false)); assertEquals(Triple(null, false, false), SideCamera.decode(null))
        withCar { car ->                                                               // nothing is opened that couldn't be closed after a restart
            SideCamera.save = { false }; car.drive(D, 5.0)
            assertEquals(SideCamera.NOT_SAVED, tap(Side.LEFT)); assertEquals(SideCamera.NOT_SAVED, car.signal(Side.LEFT)); assertTrue(car.sets.isEmpty())
        }
    }

    /** On every Ocean's own screen, with Fisker's launcher or without it, and not Park only: the page has the rule. */
    @Test fun theShortcuts() {
        for (car in listOf(ShortcutPlace(fisker = true), ShortcutPlace(fisker = false, car = true))) {
            for (id in listOf(ShortcutId.LEFT_CAMERA, ShortcutId.RIGHT_CAMERA, ShortcutId.CAMERAS)) assertTrue("$id", id in DockShortcuts.available(car))
            assertEquals(listOf(ShortcutId.LEFT_CAMERA, ShortcutId.RIGHT_CAMERA), DockShortcuts.parse("left_camera,right_camera", car).map { it.id })
        }
        for (id in listOf(ShortcutId.LEFT_CAMERA, ShortcutId.RIGHT_CAMERA, ShortcutId.CAMERAS)) {
            assertFalse("$id", id in DockShortcuts.available(ShortcutPlace(fisker = false)))
            assertEquals(StripGate.RUN, StripRules.gate(id, parked = false))
        }
    }

    /** Seen in the car: its picture stays up after the 0. The driver's own Close goes on to what the picture's X does, three times at most. */
    @Test fun closedByHandEndsAPictureThatStays() = withCar { car ->
        val left = mutableListOf<SideCamera.Left?>(); SideCamera.onLeft = { left += it }
        val x = listOf("$cancel 1", "$cancel 0", "$view 0")
        car.drive(P, 0.0); tap(Side.RIGHT); car.sends(3); SideCamera.look(); car.sent.clear()
        SideCamera.byHand(); SideCamera.close(By.PAGE, "t"); assertEquals(listOf("$view 0"), car.sets); car.sent.clear()
        SideCamera.look(); assertTrue("it gets a moment", car.sets.isEmpty())
        repeat(SideCamera.HAND_TRIES) { n -> car.clock += if (n == 0) SideCamera.AGAIN_MS else SideCamera.HAND_MS; SideCamera.look(); assertEquals("$n", x, car.sets); car.sent.clear(); SideCamera.look(); assertTrue(car.sets.isEmpty()); assertTrue("nothing said yet", left.isEmpty()) }
        repeat(20) { car.clock += 500; SideCamera.look() }; assertTrue("and no more", car.sets.isEmpty()); assertEquals(listOf<SideCamera.Left?>(SideCamera.Left.STILL), left)
        car.sends(0); SideCamera.look(); assertFalse(SideCamera.going)
    }

    /** Close: the page stays round the picture, closing, and goes with it; at once where the car shows nothing. */
    @Test fun thePageGoesWithThePicture() = withCar { car ->
        val page = LiveCamera.page; val later = mutableListOf<() -> Unit>()
        LiveCamera.page = LivePage({ _, then -> later += then }) { LiveCamera.leave() }
        try {
            SideCamera.onGone = LiveCamera::gone; SideCamera.onLeft = LiveCamera::left
            LiveCamera.opens(LiveCamera.View.RIGHT); LiveCamera.end(); assertFalse("nothing was asked for yet", LiveCamera.open.value)
            car.drive(P, 0.0); tap(Side.RIGHT); car.sends(3); LiveCamera.opens(LiveCamera.View.RIGHT); SideCamera.look()
            LiveCamera.end(); SideCamera.close(By.PAGE, "t")
            fun closing() = LiveCamera.open.value && LiveCamera.state.value.let { it.phase == LiveCamera.Phase.CLOSING && it.view == LiveCamera.View.RIGHT && it.note == null }
            assertTrue(closing()); assertEquals("Closing right…", org.oceanlive.nova.ui.cameraTitle(LiveCamera.state.value)); assertFalse("a tap opens it again", LiveCamera.shows(LiveCamera.View.RIGHT))
            car.clock += 1_500; SideCamera.look(); assertTrue(closing())
            car.sends(0); car.clock += 500; SideCamera.look(); assertFalse(LiveCamera.open.value)
            // one that stays up says so in the same place, and the page is never left there for good
            tap(Side.RIGHT); car.sends(3); LiveCamera.opens(LiveCamera.View.RIGHT); SideCamera.look(); later.clear(); LiveCamera.end(); SideCamera.close(By.PAGE, "t")
            later.forEach { it() }; assertFalse(LiveCamera.open.value)
        } finally { LiveCamera.leave(); LiveCamera.page = page }
    }

    /** Between the look and the cancel the car put up a view of its own: that one stays. */
    @Test fun anotherViewIsNotCancelled() = withCar { car ->
        car.drive(P, 0.0); car.sends(7)
        assertTrue("another view" in GatedWrites.cameraDismiss("t", only = 3).text()); assertTrue(car.sets.isEmpty())
        car.sends(3); assertTrue(GatedWrites.cameraDismiss("t", only = 3).isOk); assertTrue("$cancel 1" in car.sets)
    }

    /** Without a tap the cancel never goes out, and in reverse not with one either. */
    @Test fun onlyByHandAndNeverInReverse() {
        for ((hand, gear) in listOf(false to P, true to R)) withCar { car ->
            car.drive(P, 0.0); tap(Side.RIGHT); car.sends(3); SideCamera.look()
            if (hand) SideCamera.byHand(); SideCamera.close(By.PAGE, "t"); car.sent.clear(); car.drive(gear, 0.0)
            repeat(20) { car.clock += 500; SideCamera.look() }
            assertTrue("$hand $gear ${car.sets}", car.sets.none { it.startsWith(cancel) })
        }
    }
}
