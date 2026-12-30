package org.oceanlive.nova.icc

import org.junit.Assert.*
import org.junit.Test
import org.oceanlive.nova.icc.SteeringAdjust.Column
import org.oceanlive.nova.icc.SteeringAdjust.End
import org.oceanlive.nova.icc.SteeringAdjust.Outcome
import org.oceanlive.nova.icc.VhalBridge.Steer
import org.oceanlive.nova.link.Gear
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class WheelEngineTest {
    private var now = 0L
    private var gear: Gear? = Gear.P
    private var demo = false
    private var stop: End? = null
    private var moving = false
    private var owed = false
    private var how = Steer.SENT
    private var refuseStop = false
    private var sample = Column(53,47,0,0)
    private val writes = mutableListOf<Pair<Long, Int>>()
    private var reading: () -> Unit = {}
    private var pressing: () -> Unit = {}
    private var waiting: () -> Unit = {}
    private val seek = WheelSeek(wheelTarget(50,50), 0)
    private val engine = SteeringAdjustEngine(SteeringAdjust.Wish(),
        read = { check(!moving); reading(); sample },
        write = { code, wanted ->
            if (!wanted()) Steer.CANCELLED else {
                writes += now to code
                moving = code != 0
                if (moving) {
                    pressing()
                    how
                } else if (refuseStop) Steer.FAILED else Steer.SENT
            }
        }, gear = { gear }, demo = { demo }, mainThread = { false }, now = { now },
        pause = { now += it; waiting() }, log = {}, owed = { owed = it })
    private fun run() = engine.recall(seek, { stop }) as Outcome.Ended

    @Test fun tiltThenReachWithPrecisePulseAndNoReadDuringMotion() {
        reading = {
            if (writes.size == 2) sample = sample.copy(yPos = 50)
            if (writes.size == 4) sample = sample.copy(zPos = 50)
        }
        assertEquals(Outcome.Ended(End.DONE, 2, true), run())
        assertEquals(RecallResult.ARRIVED, seek.result?.result)
        assertEquals(listOf(1,0,3,0), writes.map { it.second })
        assertEquals(250L, writes[1].first - writes[0].first)
        assertTrue(writes[2].first - writes[1].first >= 800L)
        assertFalse(owed)
    }

    @Test fun stopsOnEveryExit() {
        for (reason in listOf(End.CANCELLED, End.LEFT, End.LEFT_PARK, End.GEAR_UNKNOWN, End.DEMO, End.ERROR)) {
            val rig = WheelEngineTest()
            rig.waiting = {
                if (rig.moving) when (reason) {
                    End.LEFT_PARK -> rig.gear = Gear.D
                    End.GEAR_UNKNOWN -> rig.gear = null
                    End.DEMO -> rig.demo = true
                    End.ERROR -> error("lost worker")
                    else -> rig.stop = reason
                }
            }
            assertEquals(Outcome.Ended(reason, 1, true), rig.run())
            assertEquals(listOf(1,0), rig.writes.map { it.second })
        }
    }

    @Test fun slowReadCannotStartAfterCancel() {
        reading = { if (now > 0) { now += 2_000; stop = End.CANCELLED } }
        assertEquals(End.CANCELLED, run().end)
        assertTrue(writes.isEmpty())
    }

    @Test fun stopRetriesAndKeepsDebt() {
        refuseStop = true
        assertFalse(run().offSent)
        assertEquals(SteeringAdjust.OFF_TRIES, writes.count { it.second == 0 })
        assertTrue(owed)
    }

    @Test fun failureStopsAndUnansweredMoveGetsSecondStop() {
        for (response in listOf(Steer.FAILED, Steer.UNANSWERED)) {
            val rig = WheelEngineTest()
            rig.how = response
            assertEquals(End.REFUSED, rig.run().end)
            assertEquals(if (response == Steer.FAILED) listOf(1,0) else listOf(1,0,0), rig.writes.map { it.second })
            assertFalse(rig.owed)
        }
    }

    @Test fun lateReplyStopsBeforeAnotherSample() {
        pressing = { now += 750; stop = End.CANCELLED }
        assertEquals(End.CANCELLED, run().end)
        assertEquals(listOf(1,0), writes.map { it.second })
    }

    @Test fun manualSessionOwnsEngine() {
        var refusal: Outcome? = null
        reading = { refusal = engine.recall(seek, { null }); stop = End.DONE }
        engine.run({ stop })
        assertEquals(Outcome.Refused("Already adjusting"), refusal)
        assertTrue(writes.isEmpty())
    }

    @Test fun independentTimerRequestsStopIfTheWorkerWaitsTooLong() {
        val stopped = CountDownLatch(1)
        val engine = SteeringAdjustEngine(SteeringAdjust.Wish(), read = { sample },
            write = { code, _ ->
                if (code == 0) stopped.countDown()
                Steer.SENT
            }, gear = { Gear.P }, demo = { false }, mainThread = { false },
            now = { now }, pause = { if (now > 0) stopped.await(3, TimeUnit.SECONDS); now += it },
            log = {})
        val outcome = engine.recall(seek, { null }) as Outcome.Ended
        assertEquals(End.ERROR, outcome.end)
        assertEquals(0L, stopped.count)
        assertTrue(outcome.offSent)
    }

    @Test fun noProductionEntryUntilValidation() {
        assertFalse(WheelValidation.complete)
        assertFalse(SteeringAdjustRunner.recall(wheelTarget(55,66)))
    }
}
