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
        assertEquals(Move.UP, (s.step(at(49), 400) as WheelSeek.Pulse).move)
        assertFalse(s.ready(1500))
        s.stopped(1500)
        assertFalse(s.ready(1500 + WheelSeek.SETTLE_MS - 1))
        assertEquals(WheelSeek.Wait, s.step(at(44), 2200))
        assertEquals(WheelSeek.Finished(RecallResult.ARRIVED), s.step(at(44), 2300))
    }

    /** What was measured in the car (2027-01-01): 3.19 s took reach 42 counts, 0.35 s one, 0.25 s none. */
    @Test fun itStartsFromWhatTheCarDid() {
        fun ms(tilt: Int, reach: Int): Pair<Move, Long> = WheelSeek(wheelTarget(tilt, reach), 0).let { it.step(at(50), 0); (it.step(at(50), 100) as WheelSeek.Pulse).let { p -> p.move to p.ms } }
        assertEquals(Move.OUT, ms(50, 92).first); assertEquals(3_187.0, ms(50, 92).second.toDouble(), 15.0)
        assertEquals(Move.IN, ms(50, 8).first); assertEquals(ms(50, 92).second, ms(50, 8).second)
        assertTrue("the least that does something", ms(50, 53).second in 350..600)
        assertTrue("tilt is the quicker one", ms(8, 50).second < ms(50, 8).second)
        val s = WheelSeek(wheelTarget(50, 100), 0); s.step(at(50, 0), 0)
        assertTrue("the whole way", (s.step(at(50, 0), 100) as WheelSeek.Pulse).ms in 7_000..WheelSeek.MOST_MS)
    }

    /** Both axes in one go, and one look at the end: reach starts right after tilt has stopped. */
    @Test fun reachFollowsTiltWithoutALook() {
        val s = WheelSeek(wheelTarget(30, 70), 0)
        s.step(at(50), 0)
        assertEquals(Move.UP, (s.step(at(50), 100) as WheelSeek.Pulse).move)
        s.stopped(1500)
        assertFalse(s.ready(1500 + WheelSeek.NEXT_MS - 1))
        // tilt is still told on its way, which is nobody's fault
        assertEquals(Move.OUT, (s.step(at(36), 1700) as WheelSeek.Pulse).move)
        s.observe(at(31, 53), 2100); s.observe(at(30, 58), 2450)
        assertFalse(s.mustStop(2450))
        // once it has come to rest it has to stay there
        s.observe(at(30, 62), 2700); assertFalse(s.mustStop(2700))
        val t = WheelSeek(wheelTarget(30, 70), 0); t.step(at(50), 0); t.step(at(50), 100); t.stopped(1500); t.step(at(36), 1700)
        t.observe(at(30, 62), 2500); t.observe(at(27, 64), 2800)
        assertTrue(t.mustStop(2800)); assertEquals(RecallResult.WRONG_WAY, t.result?.result)
        s.stopped(3000)
        s.step(at(30, 70), 3700); assertEquals(WheelSeek.Finished(RecallResult.ARRIVED), s.step(at(30, 70), 3800))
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
                        t += WheelSeek.SETTLE_MS
                    }
                    else -> error("Expected a decision")
                }
            }
            error("Unfinished")
        }
        trace(47,47,47,47).let { (ms, end) ->
            assertEquals(RecallResult.STALLED, end); assertEquals(WheelSeek.STALLS, ms.size)
            assertEquals("each a little longer", listOf(100L, 100L), ms.zipWithNext { a, b -> b - a })
        }
        assertEquals("one that didn't get it going", RecallResult.ARRIVED, trace(47,47,49).second)
        assertEquals("a long one that changed nothing", 1, trace(10,10).also { assertEquals(RecallResult.STALLED, it.second) }.first.size)
        assertEquals(RecallResult.WRONG_WAY, trace(40,37).second)
        assertEquals(RecallResult.CLOSE, trace(40,54,46).second)
        assertEquals(RecallResult.LIMIT, trace(40,54,45).second)
        assertEquals(RecallResult.LIMIT, trace(*(0..12).toList().toIntArray()).second)
        assertEquals(emptyList<Long>() to RecallResult.ARRIVED, trace(52))
    }

    /** A car whose wheel is slower or quicker than the one measured is known after its first long move; each direction for itself. */
    @Test fun aMoveTeachesItsDirection() {
        val rates = WheelRates()
        assertEquals(rates.rate(Move.IN), rates.rate(Move.OUT))
        rates.learn(Move.UP, 3_000, 26, 10f)
        assertEquals(10f, rates.rate(Move.UP).speed, .01f); assertEquals(-4f, rates.rate(Move.UP).extra, .01f)
        assertEquals(17.4f, rates.rate(Move.DOWN).speed, .01f)
        // the next ones count less, a short one only for what is lost at its start, nonsense not at all
        rates.learn(Move.UP, 3_000, 32, 12f); assertEquals(11f, rates.rate(Move.UP).speed, .01f)
        rates.learn(Move.UP, 700, 5, null); assertEquals(11f, rates.rate(Move.UP).speed, .01f)
        val kept = rates.rate(Move.UP)
        rates.learn(Move.UP, 3_000, 90, 30f); rates.learn(Move.UP, 3_000, 1, 11f); assertEquals(kept, rates.rate(Move.UP))
    }

    @Test fun feedbackEndsMotionOnLossStallCrossAxisAndWrongDirection() {
        fun check(c: Column?, elapsed: Long, reason: RecallResult) {
            val s = WheelSeek(wheelTarget(20, 50), 0)
            s.step(at(50), 0)
            s.step(at(50), 100)
            if (c != null) s.observe(c, 100 + elapsed)
            assertTrue(s.mustStop(100 + elapsed))
            assertEquals(reason, s.result?.result)
        }
        check(null, WheelSeek.UNREAD_MS, RecallResult.UNREAD)
        check(Column.UNREAD, 100, RecallResult.UNREAD)
        check(at(51), 100, RecallResult.WRONG_WAY)
        check(at(49, 52), 100, RecallResult.WRONG_WAY)
        // the car's own pauses between two positions (0.5 s, once 0.76 s) are no stall, twice that is
        val s = WheelSeek(wheelTarget(20, 50), 0)
        s.step(at(50), 0); s.step(at(50), 100)
        s.observe(at(50), 900); assertFalse(s.mustStop(900))
        s.observe(at(50), 1550); assertFalse(s.mustStop(1599))
        assertTrue(s.mustStop(1600)); assertEquals(RecallResult.STALLED, s.result?.result)
        // told to be there: it is further by now
        val t = WheelSeek(wheelTarget(20, 50), 0); t.step(at(50), 0); t.step(at(50), 100)
        t.observe(at(21), 900); assertFalse(t.mustStop(900)); t.observe(at(20), 1000); assertTrue(t.mustStop(1000)); assertNull(t.result)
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
                        assertTrue(++pulses <= 8 && next.ms in WheelSeek.LEAST_MS..WheelSeek.MOST_MS)
                        time += next.ms
                        seek.stopped(time)
                        assertFalse(seek.ready(time + WheelSeek.NEXT_MS - 1))
                        val tilts = next.move == Move.UP || next.move == Move.DOWN
                        val amount = Math.round(next.ms * (if (tilts) 17.4 else 14.4) / 1000 - if (tilts) 4.9 else 3.9).toInt() + if (noise) random.nextInt(-2,3) else 0
                        when (next.move) {
                            Move.UP -> y -= amount
                            Move.DOWN -> y += amount
                            Move.OUT -> z += amount
                            Move.IN -> z -= amount
                        }
                        y = y.coerceIn(0,100)
                        z = z.coerceIn(0,100)
                        time += WheelSeek.NEXT_MS
                    }
                }
            }
        }
    }
}
