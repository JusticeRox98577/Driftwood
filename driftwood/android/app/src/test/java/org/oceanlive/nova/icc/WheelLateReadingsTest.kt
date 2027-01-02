package org.oceanlive.nova.icc

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.SteeringAdjust.Column
import org.oceanlive.nova.icc.VhalBridge.Steer
import org.oceanlive.nova.link.Gear

/**
 * The whole recall against a wheel that moves as the one in the car does (measured on 2027-01-01: reach 14.4 and tilt 17.4 counts a second,
 * 0.33 s to start, a little run-on) and tells its place late: only every so often, 0.52 s at the most.
 */
class WheelLateReadingsTest {
    private class Ride(val result: RecallResult?, val off: Int, val moves: Int, val took: Long)

    private class Axis(var at: Double, val speed: Double) {
        var told = Math.round(at).toInt(); var dir = 0; var goes = 0L; var on = 0; var rests = 0L
        fun tick(t: Long) {
            if (dir != 0 && t >= goes) { at += dir * speed / 1000; on = dir } else if (dir == 0 && t < rests) at += on * speed / 1000
        }
        fun stop(t: Long) { if (dir != 0 && on != 0) rests = t + 60; dir = 0 }
        fun go(d: Int, t: Long) { dir = d; on = 0; goes = t }
    }

    private fun ride(from: Pair<Int, Int>, to: Pair<Int, Int>, every: Long, phase: Long, pace: Double = 1.0, rates: WheelRates = WheelRates(), stiff: Long = 0): Ride {
        var now = 0L; var t = 0L; var moves = 0
        val tilt = Axis(from.first.toDouble(), 17.4 * pace); val reach = Axis(from.second.toDouble(), 14.4 * pace); val both = listOf(tilt, reach)
        fun until(time: Long) {
            while (t < time) { t++; both.forEach { it.tick(t); if ((t + phase) % every == 0L) it.told = Math.round(it.at).toInt() } }
        }
        val seek = WheelSeek(wheelTarget(to.first, to.second), 0, rates)
        SteeringAdjustEngine(SteeringAdjust.Wish(), read = { Column(tilt.told, reach.told, 0, 0) },
            write = { code, wanted ->
                if (!wanted()) Steer.CANCELLED else {
                    until(now)
                    if (code == 0) both.forEach { it.stop(now) } else {
                        moves++
                        when (SteeringAdjust.Move.entries.first { it.code == code }) {
                            SteeringAdjust.Move.UP -> tilt.go(-1, now + 330 + stiff); SteeringAdjust.Move.DOWN -> tilt.go(1, now + 330 + stiff)
                            SteeringAdjust.Move.OUT -> reach.go(1, now + 330 + stiff); SteeringAdjust.Move.IN -> reach.go(-1, now + 330 + stiff)
                        }
                    }
                    Steer.SENT
                }
            }, gear = { Gear.P }, demo = { false }, mainThread = { false }, now = { now },
            pause = { now += it; until(now); Thread.sleep(1) }, log = {}).recall(seek, { null })
        val took = now
        until(now + 1_000)
        return Ride(seek.result?.result, maxOf(abs(Math.round(tilt.at).toInt() - to.first), abs(Math.round(reach.at).toInt() - to.second)), moves, took)
    }

    /** In a car like the one measured one move for each axis is enough, from the first time on. */
    @Test fun oneMoveEachWhateverItsReadingsDo() {
        for (every in listOf(50L, 300L, 520L)) for (phase in listOf(0L, every / 3, every * 2 / 3)) for ((dy, dz) in listOf(30 to -40, -12 to 9, -35 to 0, 0 to 45)) {
            val r = ride(50 to 50, 50 + dy to 50 + dz, every, phase)
            val what = "told every $every ms from $phase, by $dy and $dz"
            assertEquals(what, RecallResult.ARRIVED, r.result)
            assertTrue("$what: ${r.off} off", r.off <= 2)
            assertEquals(what, listOf(dy, dz).count { it != 0 }, r.moves)
        }
        assertTrue("both, in one go", ride(50 to 50, 20 to 90, 300, 0).took < 7_000)
    }

    /** A wheel a fifth slower or quicker (the car's voltage) gets there too, and what it learns from late readings makes the next ones better. */
    @Test fun whatItLearnsHolds() {
        for (every in listOf(50L, 520L)) for (pace in listOf(.8, 1.2)) {
            val rates = WheelRates()
            var last = Ride(null, 0, 0, 0)
            for (n in 0 until 10) {
                last = if (n % 2 == 0) ride(25 to 20, 65 to 75, every, n * 97L % every, pace, rates) else ride(65 to 75, 25 to 20, every, n * 97L % every, pace, rates)
                assertEquals("$every $pace $n", RecallResult.ARRIVED, last.result)
                assertTrue("$every $pace $n: ${last.off} off", last.off <= 2)
            }
            assertTrue("$every $pace: ${last.moves}", last.moves <= 3)
        }
    }

    /** A wheel that doesn't start on the shortest move gets a longer one, and only then it is said to be stuck. */
    @Test fun aShortMoveThatDidNothingIsTriedAgain() {
        assertEquals(RecallResult.ARRIVED, ride(50 to 50, 50 to 53, 300, 0, stiff = 200).result)
        val stuck = ride(50 to 50, 50 to 53, 300, 0, pace = 0.0)
        assertEquals(RecallResult.STALLED, stuck.result); assertEquals(WheelSeek.STALLS, stuck.moves)
        assertEquals("a long one ends at once", 1, ride(50 to 50, 50 to 90, 300, 0, pace = 0.0).moves)
    }
}
