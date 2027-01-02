package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.SteeringAdjust.Column
import org.oceanlive.nova.icc.SteeringAdjust.End
import org.oceanlive.nova.icc.SteeringAdjust.KeyUse
import org.oceanlive.nova.icc.SteeringAdjust.Move
import org.oceanlive.nova.icc.SteeringAdjust.Outcome
import org.oceanlive.nova.icc.VhalBridge.Steer
import org.oceanlive.nova.icc.VhalBridge.WriteRules
import org.oceanlive.nova.link.Gear
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class SteeringAdjustTest {
    private fun prop(n: String) = VhalProps.byName.getValue(n)

    // ---- the signals ----

    @Test fun signalsAreTheCatalogEntries() {
        assertEquals(557843749, prop(SteeringAdjust.SWITCH).id)
        assertEquals(557842970, prop(SteeringAdjust.Y_STS).id)
        assertEquals(557842971, prop(SteeringAdjust.Z_STS).id)
        assertEquals(557842972, prop(SteeringAdjust.Y_POS).id)
        assertEquals(557842973, prop(SteeringAdjust.Z_POS).id)
        for (n in SteeringAdjust.READS) assertTrue(n, VhalBridge.readable(prop(n)))
        // the column's own statuses are another module's: never written
        for (n in SteeringAdjust.READS) assertFalse(n, WriteRules.writable(prop(n)))
    }

    // ---- write rules ----

    @Test fun theDirectionsAreTheCarsOwnAndOnlyInParkTheStopAnywhere() {
        // Fisker's SteeringWheelAdjustmentMode: OFF 0, UP 1, DOWN 2, OUT 3, IN 4
        assertEquals(mapOf(Move.UP to 1, Move.DOWN to 2, Move.OUT to 3, Move.IN to 4), Move.entries.associateWith { it.code })
        assertEquals(0, SteeringAdjust.OFF)
        val p = prop(SteeringAdjust.SWITCH)
        assertTrue(WriteRules.writable(p))
        for (v in 0..300) assertEquals("$v", v in 0..4, WriteRules.checkProp(p, "$v", Gear.P) == null)
        assertNotNull(WriteRules.checkProp(p, "1.5", Gear.P))
        assertNotNull(WriteRules.checkProp(p, "-1", Gear.P))
        for (g in listOf(null, Gear.UNKNOWN, Gear.D, Gear.R, Gear.N)) {
            for (m in Move.entries) assertNotNull("$g $m", WriteRules.checkProp(p, "${m.code}", g))
            assertNull("$g", WriteRules.checkProp(p, "0", g))
        }
        assertEquals("SETI 557843749 1", WriteRules.propCommand(p, WriteRules.value(p, "1")!!))
    }

    @Test fun memorySyncAndRotatorAreNotTouchedByThisFeature() {
        val names = listOf(SteeringAdjust.SWITCH) + SteeringAdjust.READS
        for (id in listOf(557843747, 557843748, 557843920, 557843923)) assertTrue(names.none { VhalProps.byName[it]?.id == id })
    }

    // ---- when the button shows ----

    @Test fun rowOnlyWithTheBridgeAndButtonOnlyInParkOutsideDemo() {
        assertTrue(SteeringAdjust.showRow(true))
        assertFalse(SteeringAdjust.showRow(false))
        assertFalse(SteeringAdjust.showRow(null))
        assertNull(SteeringAdjust.disabledWhy(Gear.P, demo = false))
        assertEquals("Not in Demo", SteeringAdjust.disabledWhy(Gear.P, demo = true))
        for (g in listOf(null, Gear.UNKNOWN, Gear.D, Gear.R, Gear.N)) assertEquals("Park to adjust", SteeringAdjust.disabledWhy(g, false))
    }

    // ---- end conditions ----

    @Test fun endReasons() {
        fun end(now: Long, g: Gear?, demo: Boolean = false, stop: End? = null) = SteeringAdjust.endReason(now, 1000, g, demo, stop)
        assertNull(end(1000, Gear.P))
        assertNull(end(1000 + SteeringAdjust.TIMEOUT_MS - 1, Gear.P))
        assertEquals(End.TIMEOUT, end(1000 + SteeringAdjust.TIMEOUT_MS, Gear.P))
        assertEquals(End.LEFT_PARK, end(1000, Gear.D))
        assertEquals(End.LEFT_PARK, end(1000, Gear.R))
        assertEquals(End.GEAR_UNKNOWN, end(1000, null))
        assertEquals(End.GEAR_UNKNOWN, end(1000, Gear.UNKNOWN))
        assertEquals(End.DEMO, end(1000, Gear.P, demo = true))
        assertEquals(End.DONE, end(1000, Gear.D, stop = End.DONE))
        assertEquals(End.LEFT, end(1000, Gear.P, stop = End.LEFT))
    }

    // ---- what is wanted ----

    @Test fun aHeldButtonMovesUntilLetGoAndNeverLongerThanItsLimit() {
        val w = SteeringAdjust.Wish()
        assertNull(w.at(0)); assertNull(w.lastUse())
        w.hold(Move.IN, 1000)
        assertEquals(Move.IN, w.at(1000)); assertEquals(Move.IN, w.at(1000 + SteeringAdjust.HOLD_MAX_MS - 1))
        w.release(Move.IN, 3000)
        assertNull(w.at(3000)); assertEquals(3000L, w.lastUse())
        // the release never came
        w.hold(Move.OUT, 5000)
        assertNull(w.at(5000 + SteeringAdjust.HOLD_MAX_MS)); assertNull(w.at(5000 + SteeringAdjust.HOLD_MAX_MS + 1))
        // two fingers: the newest wins, and letting go of the older one changes nothing
        w.hold(Move.UP, 20_000); w.hold(Move.DOWN, 20_100); w.release(Move.UP, 20_200)
        assertEquals(Move.DOWN, w.at(20_300))
        w.release(Move.DOWN, 20_400); assertNull(w.at(20_400))
    }

    @Test fun aNotchMovesForASecondAndSeveralForThreeAtMost() {
        val w = SteeringAdjust.Wish()
        w.notch(Move.UP, 1, 0)
        assertEquals(Move.UP, w.at(999)); assertNull(w.at(1000))
        w.notch(Move.DOWN, 2, 2000)
        assertEquals(Move.DOWN, w.at(3999)); assertNull(w.at(4000))
        w.notch(Move.DOWN, 50, 5000)
        assertEquals(Move.DOWN, w.at(7999)); assertNull(w.at(8000))
        w.notch(Move.DOWN, 0, 9000); assertNull(w.at(10_000))
        // a notch back turns it around at once; a release of a button that isn't held changes nothing; a press stops it
        w.notch(Move.UP, 1, 20_000); w.notch(Move.DOWN, 1, 20_100); assertEquals(Move.DOWN, w.at(20_100))
        w.release(Move.DOWN, 20_200); assertEquals(Move.DOWN, w.at(20_300))
        w.stop(20_400); assertNull(w.at(20_400))
        w.reset(); assertNull(w.lastUse())
    }

    // ---- the wheel's keys ----

    @Test fun theKeysDoWhatFiskersOwnAppDoes() {
        assertEquals(mapOf(291 to KeyUse.Notch(Move.UP), 292 to KeyUse.Notch(Move.DOWN), 289 to KeyUse.Stop,
            285 to KeyUse.Hold(Move.IN), 286 to KeyUse.Hold(Move.OUT), 284 to KeyUse.Nothing), SteeringAdjust.KEYS)
    }

    @Test fun keysAreTakenWholeAndOnlyDuringASession() {
        var adjusting = false
        val acts = mutableListOf<Triple<KeyUse, Boolean, Int>>()
        val k = SteeringAdjust.Keys({ adjusting }, { 0L }) { u, d, r -> acts += Triple(u, d, r) }
        for (c in SteeringAdjust.KEYS.keys) { assertFalse(k.on(c, true, 0)); assertFalse(k.on(c, true, 1)); assertFalse(k.on(c, false, 0)) }
        // down before the session, up in it: not ours half way
        assertFalse(k.on(285, true, 0)); adjusting = true; assertFalse(k.on(285, true, 1)); assertFalse(k.on(285, false, 0))
        assertFalse(k.on(289, true, 3)); assertFalse(k.on(289, false, 0))
        assertTrue(acts.isEmpty())
        // but the scroll wheel's further notches may come as repeats
        assertTrue(k.on(291, true, 2)); assertTrue(k.on(291, false, 0))
        assertEquals(listOf(Triple(KeyUse.Notch(Move.UP), true, 2), Triple(KeyUse.Notch(Move.UP), false, 0)), acts); acts.clear()
        for (c in listOf(287, 288, 290, 85, 87, 88)) { assertFalse("$c", k.on(c, true, 0)); assertFalse("$c", k.on(c, false, 0)) }
        assertTrue(k.on(286, true, 0))
        adjusting = false          // the session ends while it is held: its repeats and its up are still taken
        assertTrue(k.on(286, true, 1)); assertTrue(k.on(286, false, 0)); assertFalse(k.on(286, false, 0))
        assertEquals(listOf(Triple(KeyUse.Hold(Move.OUT), true, 0), Triple(KeyUse.Hold(Move.OUT), false, 0)), acts)
    }

    @Test fun aStuckScrollKeyStopsMovingAfterTheHoldLimit() {
        var t = 0L
        var moves = 0
        val k = SteeringAdjust.Keys({ true }, { t }) { u, d, _ -> if (d && u is KeyUse.Notch) moves++ }
        assertTrue(k.on(291, true, 0)); var rc = 0
        repeat(400) { t += 50; rc++; assertTrue(k.on(291, true, rc)) }   // held 20 s, its up never comes
        assertTrue(moves > 0)
        assertTrue("movement bounded near the hold limit", moves * 50L <= SteeringAdjust.HOLD_MAX_MS + 100)
        val before = moves
        assertTrue(k.on(291, true, 0)); assertEquals(before + 1, moves)   // a fresh press moves again
    }

    @Test fun aKeyWhoseUpNeverCameIsAnOrdinaryKeyAgainAfterTheSession() {
        var adjusting = true
        val k = SteeringAdjust.Keys({ adjusting }, { 0L }) { _, _, _ -> }
        assertTrue(k.on(285, true, 0))
        adjusting = false
        assertFalse(k.on(285, true, 0)); assertFalse(k.on(285, false, 0))
    }

    @Test fun polledLeftPadButtonsDoNothingDuringASession() {
        val left = listOf(CarButtons.Button.LEFT_UP, CarButtons.Button.LEFT_DOWN, CarButtons.Button.LEFT_LEFT, CarButtons.Button.LEFT_RIGHT)
        for (b in CarButtons.BUTTONS) {
            assertEquals("$b", b in left, SteeringAdjust.holdsButton(b, true))
            assertFalse("$b", SteeringAdjust.holdsButton(b, false))
        }
    }

    @Test fun theScrollWheelIsVolumeAgainAfterTheSession() {
        var adjusting = false
        val fired = mutableListOf<Int>()
        val moved = mutableListOf<KeyUse>()
        val keys = SteeringAdjust.Keys({ adjusting }, { 0L }) { u, d, _ -> if (d) moved += u }
        val path = CarKeys.Path(enabled = { true }, config = { CarKeys.Config() }, mediaToInApp = { false }, log = {},
            fire = { code, _, _ -> fired += code }, bridgeUp = { true }, steering = keys::on)
        assertTrue(path.on("t", 291, true, 0)); assertTrue(path.on("t", 291, false, 0))
        assertEquals(listOf(291), fired)
        adjusting = true
        for (k in SteeringAdjust.KEYS.keys) { assertTrue("$k", path.on("t", k, true, 0)); assertTrue("$k", path.on("t", k, false, 0)) }
        assertTrue(path.on("t", 287, true, 0)); path.on("t", 287, false, 0)   // the volume roller is still the volume
        assertEquals(listOf(291, 287), fired)
        assertEquals(SteeringAdjust.KEYS.values.toList(), moved)
        adjusting = false
        assertTrue(path.on("t", 292, true, 0)); assertTrue(path.on("t", 292, false, 0))
        assertEquals(listOf(291, 287, 292), fired)
    }

    // ---- parsing and texts ----

    @Test fun parseAndDescribe() {
        val c = SteeringAdjust.column(listOf(VhalBridge.Result.Ok("12"), VhalBridge.Result.Ok("30.0"), VhalBridge.Result.Err("x"), VhalBridge.Result.Ok(null)))
        assertEquals(Column(12, 30, null, null), c)
        assertEquals("reach 30 (status not read), tilt 12 (status not read)", SteeringAdjust.describe(c))
        assertEquals("Done", SteeringAdjust.outcomeText(Outcome.Ended(End.DONE, 2, true)))
        for (e in End.entries) {
            assertFalse("$e", "isn't moving" in SteeringAdjust.outcomeText(Outcome.Ended(e, 1, true)))
            assertTrue("$e", SteeringAdjust.outcomeText(Outcome.Ended(e, 1, false)).endsWith("check that the wheel isn't moving"))
        }
        assertEquals("Park to adjust", SteeringAdjust.outcomeText(Outcome.Refused("Park to adjust")))
    }

    @Test fun theWheelsOwnButtonsArePromisedOnlyWhenDriftwoodGetsThem() {
        assertNull(SteeringAdjust.wheelHint(null))
        assertNull(SteeringAdjust.wheelHint(FiskerLauncher.State.UNKNOWN))
        assertEquals(SteeringAdjust.WHEEL_TAKEN, SteeringAdjust.wheelHint(FiskerLauncher.State.INSTALLED))
        for (s in listOf(FiskerLauncher.State.REMOVED, FiskerLauncher.State.UNINSTALLED, FiskerLauncher.State.DISABLED))
            assertEquals(SteeringAdjust.WHEEL_HINT, SteeringAdjust.wheelHint(s))
    }

    // ---- the engine ----

    private var clock = 0L
    private val writes = mutableListOf<Pair<Long, Int>>()
    private val logs = mutableListOf<String>()
    private var gear: Gear? = Gear.P
    private var demo = false
    private var main = false
    private var writeOk: (Int) -> Boolean = { true }
    private var answers: (Int) -> Boolean = { true }
    /** A slow bridge: what happens while a direction waits to be sent. */
    private var beforeSending: () -> Unit = {}
    private var carIsOwed = false
    private val reads = mutableListOf<Long>()
    private var stopSignal: End? = null
    /** What happens at a time: run once the clock gets there. */
    private val script = java.util.TreeMap<Long, () -> Unit>()
    private val wish = SteeringAdjust.Wish()

    /** What the engine noted about the 0 still owed to the car, with how many writes had gone out by then. */
    private val owed = mutableListOf<Pair<Boolean, Int>>()

    private val engine = SteeringAdjustEngine(
        wish = wish,
        read = { reads += clock; Column(10, 20, 0, 0) },
        write = { v, wanted ->
            if (v != 0) beforeSending()
            if (!wanted()) Steer.CANCELLED else { writes += clock to v; if (!answers(v)) Steer.UNANSWERED else if (writeOk(v)) Steer.SENT else Steer.FAILED }
        },
        gear = { gear }, demo = { demo }, mainThread = { main },
        now = { clock },
        pause = { ms ->
            // like the real one: something pressed wakes it before the time is over
            val next = script.firstEntry()
            if (next != null && next.key <= clock + ms) { clock = maxOf(clock, next.key); script.remove(next.key); next.value() } else clock += ms
        },
        log = { logs += it },
        owed = { owed += it to writes.size; carIsOwed = it },
        isOwed = { carIsOwed },
    )

    private fun values() = writes.map { it.second }
    private fun at(ms: Long, what: () -> Unit) { script[ms] = what }
    private fun run() = engine.run({ stopSignal }) as Outcome.Ended

    @Test fun openingASessionMovesNothing() {
        val o = run()
        assertEquals(Outcome.Ended(End.TIMEOUT, 0, true), o)
        assertTrue(writes.isEmpty() && owed.isEmpty())
        assertTrue(clock in SteeringAdjust.TIMEOUT_MS..SteeringAdjust.TIMEOUT_MS + SteeringAdjust.TICK_MS)
    }

    @Test fun aHeldButtonMovesAndLettingGoStopsAtOnce() {
        at(1010) { wish.hold(Move.DOWN, clock) }
        at(2345) { wish.release(Move.DOWN, clock) }
        at(5000) { stopSignal = End.DONE }
        assertEquals(Outcome.Ended(End.DONE, 1, true), run())
        assertEquals(listOf(1010L to 2, 2345L to 0), writes)
        assertEquals(listOf(true to 0, false to 2), owed)
        assertTrue(reads.none { it in 1010..2344 })      // no read while it moves
        assertTrue(reads.size >= 2)
    }

    @Test fun aLostReleaseStopsByItself() {
        at(1000) { wish.hold(Move.UP, clock) }
        at(30_000) { stopSignal = End.DONE }
        run()
        assertEquals(listOf(1, 0), values())
        assertTrue(writes[1].first - writes[0].first in SteeringAdjust.HOLD_MAX_MS..SteeringAdjust.HOLD_MAX_MS + SteeringAdjust.TICK_MS)
    }

    @Test fun notchesMoveForASecondEachAndTurnAround() {
        at(1000) { wish.notch(Move.UP, 1, clock) }
        at(4000) { wish.notch(Move.UP, 1, clock) }
        at(4500) { wish.notch(Move.DOWN, 1, clock) }
        at(9000) { stopSignal = End.DONE }
        assertEquals(3, run().moves)
        // the 0 also between two directions
        assertEquals(listOf(1, 0, 1, 0, 2, 0), values())
        assertEquals(listOf(4500L, 4500L), writes.subList(3, 5).map { it.first })
        assertTrue(writes[1].first in 2000..2100 && writes[5].first in 5500..5600)
    }

    @Test fun usingItKeepsTheSessionOpen() {
        at(50_000) { wish.notch(Move.UP, 1, clock) }
        assertEquals(End.TIMEOUT, run().end)
        assertTrue(clock in 110_000..110_200)
    }

    @Test fun everyEndDuringAMoveStopsIt() {
        val ends: List<Pair<End, () -> Unit>> = listOf(End.LEFT_PARK to { gear = Gear.D }, End.GEAR_UNKNOWN to { gear = null }, End.DEMO to { demo = true },
            End.DONE to { stopSignal = End.DONE }, End.LEFT to { stopSignal = End.LEFT })
        for ((end, how) in ends) {
            writes.clear(); clock = 0; gear = Gear.P; demo = false; stopSignal = null
            at(1000) { wish.hold(Move.OUT, clock) }
            at(2000) { how() }
            assertEquals(Outcome.Ended(end, 1, true), run())
            assertEquals("$end", listOf(1000L to 3, 2000L to 0), writes)
            assertNull("$end", wish.at(clock))
        }
    }

    @Test fun anExceptionDuringAMoveStillStopsIt() {
        at(1000) { wish.hold(Move.UP, clock) }
        at(2000) { throw IllegalStateException("boom") }
        assertEquals(Outcome.Ended(End.ERROR, 1, true), run())
        assertEquals(listOf(1, 0), values())
    }

    @Test fun aRefusedMoveIsFollowedByTheStopAndNotTriedAgain() {
        writeOk = { it == 0 }
        at(1000) { wish.hold(Move.UP, clock) }
        assertEquals(Outcome.Ended(End.REFUSED, 0, true), run())
        assertEquals(listOf(1, 0), values())
        assertEquals(listOf(true to 0, false to 2), owed)
    }

    @Test fun aMoveWithoutAnAnswerIsStoppedAgainInCaseItCameLate() {
        answers = { it == 0 }
        at(1000) { wish.hold(Move.UP, clock) }
        at(1000 + SteeringAdjust.LATE_MS / 2) { }         // a wake mid-wait must not fire the late 0 early
        assertEquals(Outcome.Ended(End.REFUSED, 0, true), run())
        assertEquals(listOf(1000L to 1, 1000L to 0, 1000L + SteeringAdjust.LATE_MS to 0), writes)
        assertEquals("owed until the second 0", listOf(true to 0, false to 3), owed)
    }

    // ---- the 0 that is still owed ----

    /** Waits up to 5 s for [what], which other threads bring about. */
    private fun eventually(why: String, what: () -> Boolean) {
        val until = System.nanoTime() + 5_000_000_000
        while (!what()) { assertTrue(why, System.nanoTime() < until); Thread.sleep(2) }
    }
    private val kept = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
    private val sends = AtomicInteger()
    private val stops = AtomicInteger()

    @Test fun anOwedStopIsTriedUntilTheCarTookItAndAtOnceWhenAskedAgain() {
        val taken = AtomicBoolean(false)
        // a minute between tries, as after a long time without the bridge
        val o = OwedStop({ sends.incrementAndGet(); taken.get() }, { false }, { kept += it }, { stops.incrementAndGet() }, { 60_000L })
        o.note(true); o.note(true)
        assertEquals(listOf(true), kept)
        o.sendNow()
        eventually("the first try") { sends.get() == 1 }
        for (n in 2..4) { Thread.sleep(20); o.sendNow(); eventually("asked again: at once, try $n") { sends.get() >= n } }
        assertTrue(o.owed); assertEquals(0, stops.get())
        taken.set(true); Thread.sleep(20); o.sendNow()
        eventually("taken") { !o.owed && stops.get() == 1 }
        assertEquals(listOf(true, false), kept)
        // settled: asking again sends nothing more
        val n = sends.get()
        o.sendNow(); Thread.sleep(50); assertEquals(n, sends.get())
        // a new move starts a fresh round
        o.note(true); o.sendNow(); eventually("the next one") { !o.owed }
        assertTrue(sends.get() > n)
    }

    @Test fun anUnansweredOwedMoveGetsASecondZeroEvenWhenTheFirstTriesFailed() {
        // the move had no answer (markLate) and the car only takes the 0 later: it must still go out twice
        val o = OwedStop({ sends.incrementAndGet(); true }, { false }, { kept += it }, { stops.incrementAndGet() }, { 5L }, lateMs = 10L)
        o.note(true); o.markLate(); o.sendNow()
        eventually("stopped") { !o.owed && stops.get() == 1 }
        assertTrue("the 0 went out at least twice", sends.get() >= 2)
        assertEquals(listOf(true, false), kept)
    }

    @Test fun aFailedLateStopStaysOwedUntilBothWritesSucceed() {
        val o = OwedStop({ sends.incrementAndGet() != 2 }, { false }, { kept += it }, { stops.incrementAndGet() }, { 5L }, lateMs = 10L)
        o.note(true); o.markLate(); o.sendNow()
        eventually("late stop retried") { !o.owed && stops.get() == 1 }
        assertEquals(4, sends.get())
        assertEquals(listOf(true, false), kept)
    }

    /** A move nobody answered: its late stops go at their times however slow the car is, each until it is taken, and are kept until the last. */
    @Test fun lateStopsKeepTheirTimesAndTheirNote() {
        var clock = 0L; val sent = mutableListOf<Long>(); val saved = mutableListOf<Boolean>(); var fails = 0
        lateinit var l: LateStops
        l = LateStops({ sent += clock; clock += 1_500; (fails-- <= 0).also { assertTrue("none starts meanwhile", l.pending) } }, { saved += it }, { clock }, { clock += it }, { it.run() })
        l.begin()
        assertEquals(LateStops.AT_MS, sent); assertEquals(listOf(true, false), saved); assertFalse(l.pending)
        // the car doesn't take the first ones: tried on, and the last is still one of its own
        clock = 0; sent.clear(); saved.clear(); fails = 2; l.begin()
        assertEquals(listOf(5_000L, 7_000L, 9_000L, 10_500L, 20_000L), sent); assertEquals(listOf(true, false), saved)
        // another unanswered move while they wait: they begin anew
        clock = 0; sent.clear(); var again = true
        val m = LateStops({ sent += clock; if (again && clock >= 10_000) { again = false; later!!.begin() }; true }, {}, { clock }, { clock += it }, { it.run() }).also { later = it }
        m.begin()
        assertEquals(listOf(5_000L, 10_000L, 15_000L, 20_000L, 30_000L), sent); assertFalse(m.pending)
    }
    private var later: LateStops? = null

    @Test fun aStopSentBeforeANewerMoveDoesNotSettleIt() {
        val sending = CountDownLatch(1); val go = CountDownLatch(1); val session = AtomicBoolean(false)
        val o = OwedStop({ if (sends.incrementAndGet() == 1) { sending.countDown(); go.await(5, TimeUnit.SECONDS) }; true },
            { session.get() }, { kept += it }, { stops.incrementAndGet() }, { 10L })
        o.note(true); o.sendNow()
        assertTrue(sending.await(5, TimeUnit.SECONDS))
        session.set(true); o.note(true)          // a session starts and moves while that 0 is on its way
        go.countDown()
        eventually("the first 0 went out") { stops.get() == 1 }
        Thread.sleep(60)
        assertTrue("the newer move is still owed its 0", o.owed); assertEquals(listOf(true), kept)
        assertEquals("the session sends its own", 1, sends.get())
        session.set(false)
        eventually("then it is stopped too") { !o.owed }
        assertEquals(2, sends.get())
    }

    @Test fun aThreadThatCouldNotStartDoesNotCountAsOne() {
        var memory = false
        val o = OwedStop({ sends.incrementAndGet(); true }, { false }, { kept += it }, {}, { 10L },
            { if (memory) Thread(it).start() else throw OutOfMemoryError("pthread_create failed") })
        o.restore()
        assertTrue(o.owed); assertTrue(runCatching { o.sendNow() }.isFailure)
        memory = true; o.sendNow()
        eventually("sent once there is a thread") { !o.owed }
        assertEquals(1, sends.get())
    }

    @Test fun aStopThatDoesNotGetThroughIsTriedSixTimesThenOwed() {
        writeOk = { it != 0 }
        at(1000) { wish.hold(Move.UP, clock) }
        at(2000) { wish.release(Move.UP, clock) }
        assertEquals(Outcome.Ended(End.REFUSED, 1, false), run())
        assertEquals(listOf(1, 0, 0, 0, 0, 0, 0), values())
        assertTrue(writes.last().first - writes[1].first <= SteeringAdjust.OFF_RETRY_MS * SteeringAdjust.OFF_TRIES)
        assertEquals(listOf(true to 0), owed)
        assertTrue(logs.any { "couldn't send the 0 after 6 tries" in it })
        assertTrue(carIsOwed)
        // then every second for a minute, every 5 s for ten more, once a minute
        assertEquals(60_000L, (0 until 60).sumOf { SteeringAdjust.owedRetryMs(it) })
        assertEquals(600_000L, (60 until 180).sumOf { SteeringAdjust.owedRetryMs(it) })
        assertEquals(60_000L, SteeringAdjust.owedRetryMs(180)); assertEquals(60_000L, SteeringAdjust.owedRetryMs(Int.MAX_VALUE))
    }

    @Test fun aSessionSendsAnOwedStopFirst() {
        carIsOwed = true
        at(5000) { stopSignal = End.DONE }
        assertEquals(Outcome.Ended(End.DONE, 0, true), run())
        assertEquals(listOf(0L to 0, SteeringAdjust.LATE_MS to 0), writes)
        assertFalse(carIsOwed)
        // it doesn't get through: no session, and nothing moves
        writes.clear(); clock = 0; stopSignal = null; carIsOwed = true; writeOk = { false }
        assertEquals(Outcome.Ended(End.REFUSED, 0, false), run())
        assertEquals(List(SteeringAdjust.OFF_TRIES) { 0 }, values())
        assertTrue(carIsOwed)
    }

    @Test fun aButtonLetGoWhileTheBridgeIsSlowMovesNothing() {
        beforeSending = { clock += 2000; wish.release(Move.UP, clock) }
        at(1000) { wish.hold(Move.UP, clock) }
        at(9000) { stopSignal = End.DONE }
        assertEquals(Outcome.Ended(End.DONE, 0, true), run())
        assertTrue(writes.isEmpty()); assertFalse(carIsOwed)
        // Done pressed meanwhile: the same
        clock = 0; stopSignal = null
        beforeSending = { stopSignal = End.DONE }
        at(1000) { wish.hold(Move.UP, clock) }
        assertEquals(Outcome.Ended(End.DONE, 0, true), run())
        assertTrue(writes.isEmpty()); assertFalse(carIsOwed)
    }

    @Test fun aTurnAroundLetGoMeanwhileStillStopsTheFirstMove() {
        at(1000) { wish.hold(Move.UP, clock) }
        // the way back waits 3 s for the bridge: the first move doesn't
        at(2000) { beforeSending = { clock += 3000; wish.release(Move.DOWN, clock) }; wish.hold(Move.DOWN, clock) }
        at(9000) { stopSignal = End.DONE }
        assertEquals(Outcome.Ended(End.DONE, 1, true), run())
        assertEquals(listOf(1000L to 1, 2000L to 0), writes)
        assertFalse(carIsOwed)
    }

    @Test fun refusedOutsideParkInDemoAndOnTheMainThreadWithoutWriting() {
        gear = Gear.D
        assertEquals(Outcome.Refused("Park to adjust"), engine.run())
        gear = null
        assertEquals(Outcome.Refused("Park to adjust"), engine.run())
        gear = Gear.P; demo = true
        assertEquals(Outcome.Refused("Not in Demo"), engine.run())
        demo = false; main = true
        assertEquals(Outcome.Refused("Not on the main thread"), engine.run())
        assertTrue(writes.isEmpty() && owed.isEmpty())
    }

    @Test fun whatWasPressedBeforeTheSessionDoesNotMoveIt() {
        wish.hold(Move.UP, 0)
        at(2000) { stopSignal = End.DONE }
        assertEquals(0, run().moves)
        assertTrue(writes.isEmpty())
    }
}
