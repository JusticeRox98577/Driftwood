package org.oceanlive.nova.icc

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test
import org.oceanlive.nova.icc.SteeringAdjust.Column
import org.oceanlive.nova.icc.SteeringAdjust.Move

internal fun wheelTarget(y: Int, z: Int) = requireNotNull(WheelTarget.from(
    CarProfileModel.Profile("test", "Test", mirrorAndWheel = mapOf(PositionAxis.TILT to y, PositionAxis.REACH to z))))

class WheelRecallTest {
    private fun at(y: Int, z: Int = 50) = Column(y, z, 0, 0)
    @Test fun savedSignalsUseTheirOriginalKeysAndNeedBoth() {
        val profiles = CarProfileModel.decode("""[{"id":"1","name":"A","positions":{"REACH":35,"TILT":66}},
            {"id":"2","name":"B","positions":{"TILT":20}},{"id":"3","name":"C","positions":{"REACH":300,"TILT":66}}]""")
        val target = WheelTarget.from(profiles.first())!!
        assertEquals(35, target.tilt)
        assertEquals(66, target.reach)
        assertNull(WheelTarget.from(profiles[1]))
        assertNull(WheelTarget.from(profiles[2]))
    }

    @Test fun twoStableReadingsAndSettleAfterConfirmedStop() {
        val s = WheelSeek(wheelTarget(42, 50), 0)
        assertEquals(WheelSeek.Wait, s.step(at(50), 0))
        assertEquals(WheelSeek.Wait, s.step(at(49), 100))
        assertEquals(WheelSeek.Wait, s.step(at(49).copy(ySts = 1), 200))
        assertEquals(WheelSeek.Wait, s.step(at(49), 300))
        assertEquals(WheelSeek.Pulse(Move.UP, 600), s.step(at(49), 400))
        assertFalse(s.ready(1500))
        s.stopped(1500)
        assertFalse(s.ready(2199))
        assertEquals(WheelSeek.Wait, s.step(at(44), 2200))
        assertEquals(WheelSeek.Finished(RecallResult.ARRIVED), s.step(at(44), 2300))
    }

    @Test fun rejectMissingInvalidOrTimedOut() {
        for (c in listOf(Column.UNREAD, at(-1), at(1, 101), at(50).copy(zSts = null)))
            assertEquals(WheelSeek.Finished(RecallResult.UNREAD), WheelSeek(wheelTarget(0,0), 0).step(c, 0))
        assertEquals(WheelSeek.Finished(RecallResult.LIMIT), WheelSeek(wheelTarget(0,0), 0).step(at(40), 45000))
    }

    @Test fun boundsAndProgress() {
        fun trace(vararg samples: Int): Pair<List<Long>, RecallResult> {
            val s = WheelSeek(wheelTarget(50, 50), 0)
            val pulses = mutableListOf<Long>()
            var t = 0L
            for (y in samples) {
                assertEquals(WheelSeek.Wait, s.step(at(y), t))
                when (val d = s.step(at(y), t + 100)) {
                    is WheelSeek.Finished -> return pulses to d.result
                    is WheelSeek.Pulse -> {
                        pulses += d.ms
                        t += d.ms + 100
                        s.stopped(t)
                        t += 700
                    }
                    else -> error("Expected a decision")
                }
            }
            error("Unfinished")
        }
        assertEquals(listOf(250L,350L,450L) to RecallResult.STALLED, trace(47,47,47,47))
        assertEquals(RecallResult.WRONG_WAY, trace(40,37).second)
        assertEquals(RecallResult.CLOSE, trace(40,54,46).second)
        assertEquals(RecallResult.LIMIT, trace(40,54,45).second)
        assertEquals(RecallResult.LIMIT, trace(*(0..12).toList().toIntArray()).second)
        assertEquals(emptyList<Long>() to RecallResult.ARRIVED, trace(52))
    }

    @Test fun allAxisPairsAndSeededRunOnAlwaysTerminate() {
        val random = Random(4921)
        for (from in 0..100) for (to in 0..100) for (noise in listOf(false,true)) {
            val seek = WheelSeek(wheelTarget(to, 100-to), 0)
            var y = from
            var z = 100-from
            var time = 0L
            var pulses = 0
            while (true) {
                assertTrue(time <= 46_000)
                val next = seek.step(at(y,z), time)
                when (next) {
                    is WheelSeek.Finished -> {
                        if (!noise) assertEquals(RecallResult.ARRIVED, next.result)
                        if (next.result == RecallResult.ARRIVED) assertTrue(abs(y-to) <= 2 && abs(z-(100-to)) <= 2)
                        break
                    }
                    WheelSeek.Wait -> time += 100
                    is WheelSeek.Pulse -> {
                        assertTrue(++pulses <= 24 && next.ms in 250..1000)
                        time += next.ms
                        seek.stopped(time)
                        val runOn = random.nextLong(250,501)
                        assertFalse(seek.ready(time + runOn))
                        val amount = next.ms.toInt()/100 + if (noise) random.nextInt(-2,3) else 0
                        when (next.move) {
                            Move.UP -> y -= amount
                            Move.DOWN -> y += amount
                            Move.OUT -> z += amount
                            Move.IN -> z -= amount
                        }
                        y = y.coerceIn(0,100)
                        z = z.coerceIn(0,100)
                        time += 700
                    }
                }
            }
        }
    }
}
