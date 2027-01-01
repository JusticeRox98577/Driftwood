package org.oceanlive.nova.icc

import org.junit.Assert.assertNull

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.oceanlive.nova.icc.ChargeTire.Outcome
import org.oceanlive.nova.icc.ChargeTire.Rate
import org.oceanlive.nova.icc.ChargeTire.RateOutcome
import org.oceanlive.nova.icc.ChargeTire.Target
import org.oceanlive.nova.icc.ChargeTireEngine.TpmsOutcome
import org.oceanlive.nova.icc.VhalBridge.WriteRules

class ChargeTireEngineTest {
    private var clock = 0L
    private val writes = mutableListOf<Triple<Long, String, Int>>()
    private val logs = mutableListOf<String>()
    private val confirmed = mutableListOf<Target>()
    private val armed = mutableListOf<Pair<String, Int?>>()
    private var parked = true
    private var demo = false
    private var main = false
    /** The car: its statuses; [follow] copies a written request into its status. */
    private val status = HashMap<String, Int?>()
    private var follow = true
    private var writeOk: (String, Int) -> Boolean = { _, _ -> true }
    /** Called on every read (with the clock), for a car that changes its calibration status over time. */
    private var onRead: (String) -> Unit = {}
    /** The charging power, kW (signed). */
    private var power: () -> Double? = { null }
    private val rates = mutableListOf<Rate>()

    private val engine = ChargeTireEngine(
        read = { n -> onRead(n); status[n] },
        write = { n, v ->
            writes += Triple(clock, n, v)
            val ok = writeOk(n, v)
            if (ok && follow) Target.entries.firstOrNull { it.setProp == n }?.let { status[it.statusProp] = v }
            ok
        },
        parked = { parked }, demo = { demo }, mainThread = { main },
        now = { clock }, sleep = { clock += it }, log = { logs += it },
        markConfirmed = { confirmed += it },
        armRestore = { n, v -> armed += n to v },
        readPower = { power() },
        markRate = { rates += it },
    )

    @Test fun multipleStepsUseOneVerifiedWriteAndPreserveRollback() {
        status[ChargeTire.LIMIT_STATUS] = 70
        assertEquals(Outcome.Confirmed(85), engine.setLimit(70, 85))
        assertEquals(listOf(85), writes.map { it.third })
        follow = false
        assertEquals(Outcome.NotConfirmed(85, 65, true), engine.setLimit(85, 65))
        assertEquals(listOf(85, 65, 85), writes.map { it.third })
    }

    @Test fun refuseStaleUnsupportedAndUnparkedRequests() {
        status[ChargeTire.LIMIT_STATUS] = 80
        assertTrue(engine.setLimit(75, 95) is Outcome.Refused)
        assertTrue(engine.setLimit(80, 82) is Outcome.Refused)
        assertTrue(engine.setLimit(80, 105) is Outcome.Refused)
        parked = false
        assertTrue(engine.setLimit(80, 85) is Outcome.Refused)
        parked = true
        demo = true
        assertTrue(engine.setLimit(80, 85) is Outcome.Refused)
        assertTrue(writes.isEmpty())
    }

    @Test fun aFollowedChangeIsKeptAndRemembered() {
        status[ChargeTire.LIMIT_STATUS] = 80
        val o = engine.step(Target.LIMIT, 1)
        assertEquals(Outcome.Confirmed(85), o)
        assertEquals(listOf(WriteRules.CHARGE_LIMIT_SET to 85), writes.map { it.second to it.third })
        assertEquals(listOf(Target.LIMIT), confirmed)
        assertTrue(clock <= ChargeTire.POLL_MS)          // stops watching as soon as it followed
        assertTrue(logs.any { "write ${WriteRules.CHARGE_LIMIT_SET}=85" in it })
    }

    @Test fun anUnfollowedChangeIsWrittenBackAfterThreeSeconds() {
        status[ChargeTire.LIMIT_STATUS] = 80
        follow = false
        val o = engine.step(Target.LIMIT, -1)
        assertEquals(Outcome.NotConfirmed(80, 75, restored = true), o)
        assertEquals(listOf(75, 80), writes.map { it.third })
        assertTrue(writes.all { it.second == WriteRules.CHARGE_LIMIT_SET })
        assertTrue(writes[1].first >= ChargeTire.WATCH_MS)    // watched the whole 3 s first
        assertTrue(confirmed.isEmpty())
        assertEquals("Charge limit not confirmed on this car yet", ChargeTire.outcomeText(Target.LIMIT, o))
    }

    @Test fun aFailedWriteBackIsReported() {
        status[ChargeTire.LIMIT_STATUS] = 80
        follow = false
        writeOk = { _, v -> v != 80 }
        assertEquals(Outcome.NotConfirmed(80, 85, restored = false), engine.step(Target.LIMIT, 1))
    }

    @Test fun aRefusedWriteIsWrittenBackWithoutWatching() {
        // a refusal can be a reply timeout after the line went out: the reported value is written back at once
        status[ChargeTire.LIMIT_STATUS] = 80
        writeOk = { _, _ -> false }
        assertTrue(engine.step(Target.LIMIT, 1) is Outcome.WriteFailed)
        assertEquals(listOf(85, 80), writes.map { it.third })
        assertEquals(0L, clock)
        assertEquals(listOf(WriteRules.CHARGE_LIMIT_SET to 80, WriteRules.CHARGE_LIMIT_SET to null), armed)
    }

    @Test fun anExceptionDuringTheWatchStillWritesBack() {
        status[ChargeTire.LIMIT_STATUS] = 80
        follow = false
        onRead = { if (clock > 0) throw InterruptedException() }
        try { engine.step(Target.LIMIT, 1); fail("expected the exception") } catch (_: InterruptedException) {}
        assertEquals(listOf(85, 80), writes.map { it.third })
        assertTrue(confirmed.isEmpty())
        assertEquals(null, armed.last().second)
        // and the engine is free again
        onRead = {}
        assertTrue(engine.step(Target.LIMIT, 1) is Outcome.NotConfirmed)
    }

    @Test fun aConfirmedChangeIsNotWrittenBack() {
        status[ChargeTire.LIMIT_STATUS] = 80
        engine.step(Target.LIMIT, 1)
        assertEquals(listOf(85), writes.map { it.third })
        assertEquals(listOf(WriteRules.CHARGE_LIMIT_SET to 80, WriteRules.CHARGE_LIMIT_SET to null), armed)
    }

    // ---- the charge rate: a code sent once, the power change logged as a hint ----

    @Test fun limitIsReadInAmpsAndSentAsOneCode() {
        for (amps in listOf(8,16,32)) {
            val r = Rate.ofAmps(amps)!!
            status[ChargeTire.RATE_STATUS] = amps
            val before = clock
            val outcome = engine.setRate(r) as RateOutcome.Set
            assertTrue(outcome.verified)
            assertEquals("", ChargeTire.rateOutcomeText(outcome))
            assertEquals(ChargeTire.POLL_MS, clock - before)
        }
        assertEquals(listOf(1,2,3), writes.map { it.third })
        for (v in listOf(null,0,1,2,3,15,31)) assertNull(Rate.ofAmps(v))
    }

    @Test fun aRateWhileNotChargingIsSentOnceAndRemembered() {
        power = { -1.5 }                         // plugged in but stopped: power flows out
        val o = engine.setRate(Rate.A16)
        assertEquals(RateOutcome.Set(Rate.A16, -1.5, null), o)
        assertEquals(listOf(WriteRules.CHARGE_RATE_SET to 2), writes.map { it.second to it.third })
        assertEquals(listOf(Rate.A16), rates)
        assertEquals(ChargeTire.RATE_WATCH_MS, clock) // no limit reading
        assertTrue(armed.isEmpty())              // never written back
    }

    @Test fun aRateWhileChargingLogsThePowerChange() {
        var now = 5.6
        power = { now }
        writeOk = { _, v -> now = if (v == 1) 1.6 else now; true }
        val o = engine.setRate(Rate.A8)
        assertEquals(RateOutcome.Set(Rate.A8, 5.6, 1.6), o)
        assertEquals(listOf(WriteRules.CHARGE_RATE_SET to 1), writes.map { it.second to it.third })
        assertEquals(ChargeTire.RATE_WATCH_MS, clock) // a power change alone does not confirm amps
        assertTrue(logs.any { "charging power 5.6 kW before, 1.6 kW after" in it })
    }

    @Test fun aRateWhilePowerStaysIsWatchedForItsWholeTime() {
        power = { 5.6 }
        assertEquals(RateOutcome.Set(Rate.A32, 5.6, 5.6), engine.setRate(Rate.A32))
        assertTrue(clock >= ChargeTire.RATE_WATCH_MS)
        assertEquals(listOf(3), writes.map { it.third })
    }

    @Test fun aRefusedRateIsReportedAndNotRemembered() {
        writeOk = { _, _ -> false }
        assertTrue(engine.setRate(Rate.A16) is RateOutcome.WriteFailed)
        assertTrue(rates.isEmpty())
        assertEquals(1, writes.size)
    }

    @Test fun rateIsRefusedOutsideParkInDemoAndOnTheMainThread() {
        parked = false
        assertEquals(RateOutcome.Refused("Only in Park"), engine.setRate(Rate.A16))
        parked = true; demo = true
        assertEquals(RateOutcome.Refused("Not in Demo"), engine.setRate(Rate.A16))
        demo = false; main = true
        assertEquals(RateOutcome.Refused("Not on the main thread"), engine.setRate(Rate.A16))
        assertTrue(writes.isEmpty())
    }

    @Test fun parkDemoAndMainThreadAreRefusedBeforeAnything() {
        status[ChargeTire.LIMIT_STATUS] = 80
        parked = false
        assertEquals(Outcome.Refused("Only in Park"), engine.step(Target.LIMIT, 1))
        assertEquals(TpmsOutcome.Refused("Only in Park"), engine.resetTpms())
        parked = true; demo = true
        assertEquals(Outcome.Refused("Not in Demo"), engine.step(Target.LIMIT, 1))
        assertEquals(TpmsOutcome.Refused("Not in Demo"), engine.resetTpms())
        demo = false; main = true
        assertEquals(Outcome.Refused("Not on the main thread"), engine.step(Target.LIMIT, 1))
        assertEquals(TpmsOutcome.Refused("Not on the main thread"), engine.resetTpms())
        assertTrue(writes.isEmpty())
    }

    @Test fun tireResetIsOneMomentaryPulseThenFiveSecondsOfWatching() {
        // statuses not readable (forbidden-classified): sent once, reported as not confirmed
        val o = engine.resetTpms()
        assertEquals(TpmsOutcome.Sent(started = false, released = true), o)
        assertEquals(listOf(WriteRules.TPMS_RESET to 1, WriteRules.TPMS_RESET to 0), writes.map { it.second to it.third })
        assertEquals(ChargeTire.TPMS_PULSE_MS, writes[1].first - writes[0].first)
        assertTrue(clock >= ChargeTire.TPMS_PULSE_MS + ChargeTire.TPMS_WATCH_MS)
        // never repeated by itself
        assertEquals(1, writes.count { it.third == 1 })
    }

    @Test fun tireResetReportsAStartedCalibration() {
        status[ChargeTire.TPMS_CAL] = 0
        status[ChargeTire.TPMS_CAL_PREV] = 0
        onRead = { if (clock >= 2_500) status[ChargeTire.TPMS_CAL] = 1 }
        assertEquals(TpmsOutcome.Sent(started = true, released = true), engine.resetTpms())
        assertTrue(clock < ChargeTire.TPMS_PULSE_MS + ChargeTire.TPMS_WATCH_MS)    // stopped watching once it changed
        assertEquals("Calibration started", ChargeTire.tpmsText(true))
    }

    @Test fun tireResetRetriesOnlyTheRelease() {
        var zeros = 0
        writeOk = { _, v -> if (v == 0) ++zeros >= 3 else true }
        assertEquals(TpmsOutcome.Sent(started = false, released = true), engine.resetTpms())
        assertEquals(1, writes.count { it.third == 1 })
        assertEquals(3, writes.count { it.third == 0 })
        // a release that never goes through is reported
        writes.clear(); writeOk = { _, v -> v != 0 }
        assertEquals(TpmsOutcome.Sent(started = false, released = false), engine.resetTpms())
        assertEquals(ChargeTireEngine.RELEASE_TRIES, writes.count { it.third == 0 })
        assertEquals(1, writes.count { it.third == 1 })
    }

    @Test fun aFailedOneStillGetsItsRelease() {
        // the 1 may be live in the car even when the bridge reports failure: the 0 is always sent
        writeOk = { _, v -> v == 0 }
        assertTrue(engine.resetTpms() is TpmsOutcome.WriteFailed)
        assertEquals(listOf(1, 0), writes.map { it.third })
        assertEquals(1, writes.count { it.third == 1 })
    }

    @Test fun anExceptionDuringTheHoldStillReleases() {
        var throwOnce = true
        val e = ChargeTireEngine(
            read = { null },
            write = { n, v -> writes += Triple(clock, n, v); true },
            parked = { true }, demo = { false }, mainThread = { false },
            now = { clock },
            sleep = { if (throwOnce) { throwOnce = false; throw InterruptedException() } else clock += it },
            log = { logs += it }, markConfirmed = {},
        )
        try { e.resetTpms(); fail("expected the exception") } catch (_: InterruptedException) {}
        assertEquals(listOf(1, 0), writes.map { it.third })
    }

    @Test fun anExceptionFromTheOneStillReleases() {
        writeOk = { _, v -> if (v == 1) throw RuntimeException("timeout") else true }
        try { engine.resetTpms(); fail("expected the exception") } catch (_: RuntimeException) {}
        assertEquals(listOf(1, 0), writes.map { it.third })
    }

    @Test fun oneOperationAtATime() {
        status[ChargeTire.LIMIT_STATUS] = 80
        var inner: Any? = null
        onRead = { if (inner == null && it == ChargeTire.LIMIT_STATUS) { inner = "x"; inner = engine.step(Target.LIMIT, 1) } }
        engine.step(Target.LIMIT, 1)
        assertEquals(Outcome.Refused("Busy, try again"), inner)
        assertFalse(writes.any { it.third == 90 })
    }
}
