package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.SteeringAdjust.Column
import org.oceanlive.nova.icc.SteeringAdjust.End
import org.oceanlive.nova.icc.SteeringAdjust.Outcome
import org.oceanlive.nova.icc.VhalBridge.WriteRules
import org.oceanlive.nova.link.Gear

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

    @Test fun switchTakesOnlyZeroAndOneOnInParkOffAnywhere() {
        val p = prop(SteeringAdjust.SWITCH)
        assertTrue(WriteRules.writable(p))
        for (v in 0..300) assertEquals("$v", v == 0 || v == 1, WriteRules.checkProp(p, "$v", Gear.P) == null)
        assertNotNull(WriteRules.checkProp(p, "1.5", Gear.P))
        assertNotNull(WriteRules.checkProp(p, "-1", Gear.P))
        for (g in listOf(null, Gear.UNKNOWN, Gear.D, Gear.R, Gear.N)) {
            assertNotNull("$g", WriteRules.checkProp(p, "1", g))
            assertNull("$g", WriteRules.checkProp(p, "0", g))
            assertNotNull("$g", WriteRules.checkProp(p, "2", g))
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

    // ---- key passthrough ----

    @Test fun leftWheelAndPadPassOnlyWhileAdjusting() {
        for (k in listOf(291, 292, 289, 284, 285, 286)) {
            assertTrue("$k", SteeringAdjust.passesKey(k, true))
            assertFalse("$k", SteeringAdjust.passesKey(k, false))
        }
        for (k in listOf(287, 288, 290, 85, 87, 88)) assertFalse("$k", SteeringAdjust.passesKey(k, true))
    }

    @Test fun polledLeftPadButtonsPassOnlyWhileAdjusting() {
        val left = listOf(CarButtons.Button.LEFT_UP, CarButtons.Button.LEFT_DOWN, CarButtons.Button.LEFT_LEFT, CarButtons.Button.LEFT_RIGHT)
        for (b in CarButtons.BUTTONS) {
            assertEquals("$b", b in left, SteeringAdjust.passesButton(b, true))
            assertFalse("$b", SteeringAdjust.passesButton(b, false))
        }
    }

    @Test fun carKeysPathPassesTheLeftWheelWhileAdjustingAndTakesItAgainAfter() {
        var adjusting = false
        val fired = mutableListOf<Int>()
        val path = CarKeys.Path(enabled = { true }, config = { CarKeys.Config() }, mediaToInApp = { false }, log = {},
            fire = { code, _, _ -> fired += code }, bridgeUp = { true },
            passThrough = { SteeringAdjust.passesKey(it, adjusting) })
        assertTrue(path.on("t", 291, true, 0)); assertTrue(path.on("t", 291, false, 0))
        assertEquals(listOf(291), fired)
        adjusting = true
        for (k in listOf(291, 292, 289, 284, 285, 286)) {
            assertFalse("$k", path.on("t", k, true, 0)); assertFalse("$k", path.on("t", k, true, 1)); assertFalse("$k", path.on("t", k, false, 0))
        }
        assertTrue(path.on("t", 287, true, 0)); path.on("t", 287, false, 0)   // the volume roller is still Driftwood's
        assertEquals(listOf(291, 287), fired)
        adjusting = false
        assertTrue(path.on("t", 292, true, 0)); assertTrue(path.on("t", 292, false, 0))
        assertEquals(listOf(291, 287, 292), fired)
    }

    // ---- parsing and texts ----

    @Test fun parseAndDescribe() {
        val c = SteeringAdjust.column(listOf(VhalBridge.Result.Ok("12"), VhalBridge.Result.Ok("30.0"), VhalBridge.Result.Err("x"), VhalBridge.Result.Ok(null)))
        assertEquals(Column(12, 30, null, null), c)
        assertEquals("reach 12 (status not read), tilt 30 (status not read)", SteeringAdjust.describe(c))
        assertTrue(SteeringAdjust.moved(Column(1, 2, 0, 0), Column(1, 3, 0, 0)))
        assertFalse(SteeringAdjust.moved(Column(1, 2, 0, 0), Column(1, 2, 1, 1)))
        assertFalse(SteeringAdjust.moved(Column(null, null, 0, 0), Column(1, 2, 0, 0)))
        val b = Column(1, 2, 0, 0)
        assertEquals("Done", SteeringAdjust.outcomeText(Outcome.Ended(End.DONE, true, true, b, b)))
        assertEquals("Done ${SteeringAdjust.NOT_CONFIRMED}", SteeringAdjust.outcomeText(Outcome.Ended(End.DONE, false, true, b, b)))
        assertTrue(SteeringAdjust.outcomeText(Outcome.Ended(End.TIMEOUT, true, false, b, b)).endsWith("check the car"))
        assertTrue(SteeringAdjust.outcomeText(Outcome.WriteFailed(false)).endsWith("check the car"))
    }

    // ---- the engine ----

    private var clock = 0L
    private val writes = mutableListOf<Pair<Long, Int>>()
    private val logs = mutableListOf<String>()
    private var gear: Gear? = Gear.P
    private var demo = false
    private var main = false
    private var car = Column(10, 20, 0, 0)
    private var writeOk: (Int) -> Boolean = { true }
    private var onRead: () -> Unit = {}
    private var stopSignal: End? = null

    /** What the engine noted about the 0 still owed to the car, with how many writes had gone out by then. */
    private val owed = mutableListOf<Pair<Boolean, Int>>()

    private val engine = SteeringAdjustEngine(
        read = { onRead(); car },
        write = { v -> writes += clock to v; writeOk(v) },
        gear = { gear }, demo = { demo }, mainThread = { main },
        now = { clock }, sleep = { clock += it }, log = { logs += it },
        owed = { owed += it to writes.size },
    )

    private fun values() = writes.map { it.second }

    @Test fun theOwedZeroIsNotedBeforeTheOneAndForgottenOnlyOnceItGotThrough() {
        engine.run({ End.DONE })
        assertEquals(listOf(1, 0), values())
        assertEquals(listOf(true to 0, false to 2), owed)
        // the bridge goes away before the 0: still owed
        owed.clear(); writes.clear(); writeOk = { it == 1 }
        val o = engine.run({ End.DONE }) as Outcome.Ended
        assertFalse(o.offSent)
        assertEquals(listOf(true to 0), owed)
        // the 1's reply was lost but the 0 got through
        owed.clear(); writes.clear(); writeOk = { it == 0 }
        assertEquals(Outcome.WriteFailed(true), engine.run({ End.DONE }))
        assertEquals(listOf(true to 0, false to 2), owed)
        // refused (not in Park): nothing sent, nothing owed
        owed.clear(); writes.clear(); gear = Gear.D
        engine.run({ End.DONE })
        assertTrue(owed.isEmpty() && writes.isEmpty())
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 40_000L, 60_000L, 60_000L), (0..5).map { SteeringAdjust.owedRetryMs(it) })
    }

    @Test fun timesOutAfterSixtySecondsAndWritesZeroOnce() {
        val o = engine.run({ stopSignal }) as Outcome.Ended
        assertEquals(End.TIMEOUT, o.end)
        assertEquals(listOf(1, 0), values())
        assertTrue(clock >= SteeringAdjust.TIMEOUT_MS && clock <= SteeringAdjust.TIMEOUT_MS + SteeringAdjust.POLL_MS)
        assertFalse(o.moved)
        assertTrue(o.offSent)
        assertTrue(logs.any { "not confirmed on this car yet" in it })
        assertFalse(engine.adjusting)
    }

    @Test fun doneEndsAndLogsPositionsBeforeAndAfter() {
        var n = 0
        onRead = { n++; if (n == 3) car = Column(14, 20, 1, 0); if (n == 5) stopSignal = End.DONE }
        val o = engine.run({ stopSignal }) as Outcome.Ended
        assertEquals(End.DONE, o.end)
        assertTrue(o.moved)
        assertEquals(listOf(1, 0), values())
        assertTrue(logs.any { "before: reach 10 (status 0), tilt 20 (status 0)" in it })
        assertTrue(logs.any { "after: reach 14 (status 1), tilt 20 (status 0)" in it })
        assertTrue(clock < 5_000)
    }

    @Test fun leavingParkOrLosingTheGearEndsIt() {
        for (g in listOf(Gear.D, Gear.R, null, Gear.UNKNOWN)) {
            writes.clear(); clock = 0; gear = Gear.P
            var n = 0
            onRead = { n++; if (n == 3) gear = g }
            val o = engine.run() as Outcome.Ended
            assertEquals("$g", if (g == Gear.D || g == Gear.R) End.LEFT_PARK else End.GEAR_UNKNOWN, o.end)
            assertEquals(listOf(1, 0), values())
        }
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
        assertTrue(writes.isEmpty())
    }

    @Test fun anExceptionStillWritesZero() {
        var n = 0
        onRead = { n++; if (n == 3) throw IllegalStateException("boom") }
        val o = engine.run() as Outcome.Ended
        assertEquals(End.ERROR, o.end)
        assertEquals(listOf(1, 0), values())
        assertFalse(engine.adjusting)
    }

    @Test fun zeroIsRetriedSixTimesAndTheOneIsNeverRepeated() {
        writeOk = { it == 1 }
        stopSignal = End.DONE
        val o = engine.run({ stopSignal }) as Outcome.Ended
        assertFalse(o.offSent)
        assertEquals(listOf(1, 0, 0, 0, 0, 0, 0), values())
        assertTrue(logs.any { "couldn't send the 0 after 6 tries" in it })
        assertTrue(SteeringAdjust.outcomeText(o).endsWith("check the car"))
    }

    @Test fun aFailedOneStillSendsZeroAndIsNotRetried() {
        writeOk = { it == 0 }
        assertEquals(Outcome.WriteFailed(true), engine.run())
        assertEquals(listOf(1, 0), values())
        assertFalse(engine.adjusting)
    }

    @Test fun adjustingIsOnOnlyWhileTheSessionRuns() {
        val seen = mutableListOf<Boolean>()
        var n = 0
        onRead = { n++; seen += engine.adjusting; if (n == 3) stopSignal = End.LEFT }
        val o = engine.run({ stopSignal }) as Outcome.Ended
        assertEquals(End.LEFT, o.end)
        assertEquals(listOf(false, true, true, false), seen)   // the before read comes ahead of the 1, the after read after the 0
        assertFalse(engine.adjusting)
    }
}
