package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ParkSensors.Motion
import org.oceanlive.nova.icc.ParkSensors.Sensor
import org.oceanlive.nova.icc.ParkSensors.Side
import org.oceanlive.nova.link.Gear

/** The 16 parking sensors: what a value means, when they are read, and that an old arc never stays. */
class ParkSensorsTest {
    @Test fun allSixteenReadOnlyInOneBatch() {
        val ids = mapOf("F" to listOf(557846815, 557846817, 557846819, 557846821), "B" to listOf(557846814, 557846816, 557846818, 557846820),
            "L" to listOf(557846822, 557846823, 557846824, 557846825), "R" to listOf(557846826, 557846827, 557846828, 557846829))
        assertEquals(16, Sensor.entries.size)
        for (s in Sensor.entries) {
            val p = VhalProps.byName.getValue(s.prop)
            assertEquals(s.name, ids.getValue(s.name.take(1))[s.index], p.id)
            assertEquals(s.name.take(1), s.side.name.take(1))
            assertTrue(s.name, p in VhalProps.READ_ONLY)
            assertFalse(s.name, VhalBridge.WriteRules.writable(p))
        }
        assertEquals(16, VhalBridge.batchCommands(Sensor.entries.map { VhalProps.byName.getValue(it.prop) })!!.size)
    }

    @Test fun onlyAZoneDraws() {
        for (s in Sensor.entries) {
            val most = if (s.side == Side.BACK) 8 else 4
            for (v in -1..16) assertEquals("$s $v", if (v in 1..most) v else null, ParkSensors.zone(s, v))
            assertNull(ParkSensors.zone(s, null)); assertNull(ParkSensors.zone(s, Int.MIN_VALUE))
        }
    }

    @Test fun zonesToRings() {
        assertEquals(listOf(1, 2, 3, 4), (1..4).map { ParkSensors.ring(Sensor.F0, it) })
        assertEquals(listOf(1, 2, 3, 4), (1..4).map { ParkSensors.ring(Sensor.L3, it) })
        assertEquals(listOf(1, 1, 2, 2, 3, 3, 4, 4), (1..8).map { ParkSensors.ring(Sensor.B1, it) })
    }

    @Test fun whenTheyAreRead() {
        fun at(g: Gear?, kmh: Double?, seen: Boolean = false, demo: Boolean = false) = ParkSensors.pollMs(g, kmh, seen, demo)
        for (g in listOf(Gear.D, Gear.N, Gear.R)) {
            assertEquals(400L, at(g, 0.0)); assertEquals(400L, at(g, 14.9)); assertEquals(400L, at(g, -3.0))
            assertNull(at(g, 15.0)); assertNull(at(g, 90.0)); assertNull(at(g, -20.0))
            assertNull("speed not known", at(g, null)); assertNull(at(g, Double.NaN))
        }
        assertEquals(2_000L, at(Gear.P, 0.0)); assertEquals(2_000L, at(Gear.P, null))
        // something in sight in Park: often enough that its arc is never older than it may be
        assertTrue(at(Gear.P, 0.0, seen = true)!! < ParkSensors.FRESH_MS)
        // and one answer may be missed on the way without it blinking
        assertTrue(2 * ParkSensors.MOVING_MS < ParkSensors.FRESH_MS)
        assertNull(at(Gear.UNKNOWN, 0.0)); assertNull(at(null, 0.0))
        assertNull(at(Gear.R, 2.0, demo = true)); assertNull(at(Gear.P, 0.0, demo = true))
    }

    // ---- the engine ----

    private var now = 50_000L
    private var car = Motion(Gear.D, 5.0)
    private val values = IntArray(16) { 9 }
    private var answers = true
    private var reads = 0
    private val waiting = ArrayDeque<Runnable>()
    private var slow = false
    private var gone = false
    private val e = ParkSensors.Engine({ car }, { false }, { out -> reads++; values.copyInto(out); answers }, { now }, { r ->
        if (gone) return@Engine false                                           // the reader was shut down at this moment
        if (slow) waiting += r else r.run()
        true
    })
    private fun see(s: Sensor, v: Int) { values[s.ordinal] = v }
    /** Looks as the timer does, for [ms]. */
    private fun drive(ms: Long) { val end = now + ms; while (now < end) now += e.tick() }

    /** In every build, and until they were compared with the car's own chimes a line over them says to go by those. */
    @Test fun aGuessUntilTheyAreConfirmed() {
        assertFalse(ParkSensors.CONFIRMED)
        val area = java.io.File("src/main/java/org/oceanlive/nova/ui/StockCar.kt").readText()
        assertTrue(area.substringAfter("private fun SensorArcs(").substringBefore("drawSensors(").let { "tellsGuess(org.oceanlive.nova.icc.ParkSensors.CONFIRMED)" in it && "Go by the car's own chimes" in it })
    }

    /** Seldom enough to leave the bridge's 20 requests a second to the car's buttons. */
    @Test fun twoOrThreeTimesASecondWhileMovingSlowly() {
        e.start(); drive(2_000)
        assertEquals(5, reads)
        assertEquals(emptyMap<Sensor, Int>(), e.zones.value)
        see(Sensor.F0, 4); see(Sensor.F3, 3); see(Sensor.F1, 15); see(Sensor.B2, 0)
        drive(400)
        assertEquals(mapOf(Sensor.F0 to 4, Sensor.F3 to 3), e.zones.value)
    }

    @Test fun goneAtOnceWhenAReadFails() {
        e.start(); see(Sensor.R0, 1); drive(400); assertEquals(1, e.zones.value.size)
        answers = false; drive(400)
        assertEquals(emptyMap<Sensor, Int>(), e.zones.value)
    }

    @Test fun goneAfterASecondWhenTheAnswerHangs() {
        e.start(); see(Sensor.R0, 1); drive(400)
        slow = true
        drive(600); assertEquals("still fresh", 1, e.zones.value.size)
        drive(600); assertEquals(emptyMap<Sensor, Int>(), e.zones.value)
        assertEquals("one read at a time", 1, waiting.size)
        waiting.removeFirst().run()                                             // the late answer tells of a second ago
        assertEquals(emptyMap<Sensor, Int>(), e.zones.value)
        slow = false; drive(200); assertEquals(1, e.zones.value.size)
    }

    @Test fun goneAboveTheSpeedAndWithoutAGear() {
        e.start(); see(Sensor.L1, 2)
        for (m in listOf(Motion(Gear.D, 15.0), Motion(Gear.D, null), Motion(null, 5.0), Motion(Gear.UNKNOWN, 0.0))) {
            car = Motion(Gear.D, 5.0); drive(400); assertEquals(1, e.zones.value.size)
            car = m; e.tick(); assertEquals("$m", emptyMap<Sensor, Int>(), e.zones.value)
            val n = reads; drive(3_000); assertEquals("$m", n, reads)
        }
    }

    @Test fun seldomInParkAndNoBlinking() {
        car = Motion(Gear.P, 0.0)
        e.start(); drive(10_000)
        assertTrue("$reads", reads in 5..6)
        see(Sensor.B0, 3); drive(2_500)
        var seen = 0; var looks = 0
        repeat(40) { now += e.tick(); looks++; if (e.zones.value.isNotEmpty()) seen++ }
        assertEquals(looks, seen)
    }

    /** The last watcher leaves just as a read is asked for: that read never runs, and the next visit reads as usual. */
    @Test fun aReadThatWasNeverTakenDoesNotStopTheNext() {
        e.start(); see(Sensor.F1, 2)
        gone = true; e.tick()
        e.stop(); gone = false
        e.start(); drive(600)
        assertTrue("$reads", reads >= 2)
        assertEquals(mapOf(Sensor.F1 to 2), e.zones.value)
        // and one that ends badly holds nothing up either
        answers = false; drive(400); answers = true; drive(400)
        assertEquals(1, e.zones.value.size)
    }

    @Test fun nothingAfterTheLastWatcher() {
        e.start(); see(Sensor.F2, 1); slow = true; e.tick()
        e.stop()
        waiting.removeFirst().run()
        assertEquals(emptyMap<Sensor, Int>(), e.zones.value)
        val n = reads; drive(1_000); assertEquals(n, reads)
    }
}
