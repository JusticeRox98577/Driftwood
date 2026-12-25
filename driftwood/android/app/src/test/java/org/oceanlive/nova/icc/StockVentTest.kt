package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.StockClimate.Vent

/** The vents' codes both ways, and the pace the page's presses go out at. */
class StockVentTest {
    /** The table of docs/vhal-confirmed.md: a half-open range of percents for each code. */
    private val table = listOf(-100..-91, -90..-71, -70..-51, -50..-31, -30..-11, -10..9, 10..29, 30..49, 50..69, 70..89, 90..100)

    @Test fun everyPercentHasItsCode() {
        for ((i, r) in table.withIndex()) for (p in r) assertEquals("$p %", i + 1, ClimateControl.ventCode(p))
        assertEquals((-100..100).toList(), table.flatten())
        // a finger past the edge of its field
        assertEquals(1, ClimateControl.ventCode(-250)); assertEquals(11, ClimateControl.ventCode(Int.MAX_VALUE))
        assertEquals(1, ClimateControl.ventCode(Int.MIN_VALUE))
    }

    @Test fun theCodeSaysTheMiddleOfItsRange() {
        assertEquals(listOf(-95, -80, -60, -40, -20, 0, 20, 40, 60, 80, 95), ClimateControl.VENT_CODES.map { ClimateControl.ventPercent(it) })
        for (c in ClimateControl.VENT_CODES) assertEquals(c, ClimateControl.ventCode(ClimateControl.ventPercent(c)!!))
        for (c in listOf(null, 0, -1, ClimateControl.VENT_CLOSED, 13, 255)) assertNull("$c", ClimateControl.ventPercent(c))
    }

    // ---- the pace ----

    private var now = 0L
    private val gone = mutableListOf<Pair<Long, String>>()
    private fun line() = StockClimate.Line { now }
    private fun StockClimate.Line.put(key: Any, writes: Int, name: String) = add(StockClimate.Line.Press(key, writes) { gone += now to name })

    /** Sends all that waits, sleeping as long as it is told to. */
    private fun StockClimate.Line.run() {
        while (true) {
            val (p, wait) = next() ?: return
            if (p != null) p.send() else { assertTrue("waits for something: $wait", wait in 1..1_000); now += wait }
        }
    }

    @Test fun theNewestPlaceWins() {
        val l = line()
        l.put(Vent.LEFT, 2, "left 1"); l.put(Vent.RIGHT, 2, "right"); l.put(Vent.LEFT, 2, "left 2")
        l.run()
        assertEquals(listOf("left 2", "right"), gone.map { it.second })
    }

    @Test fun ventsKeepTheirDistanceOthersNeedNot() {
        val l = line()
        l.put(Vent.LEFT, 1, "a"); l.put(Vent.RIGHT, 1, "b"); l.put("lock", 1, "lock")
        l.run()
        assertEquals(listOf(0L to "a", 0L to "lock", 400L to "b"), gone)
    }

    @Test fun neverMoreThanFourWritesInASecond() {
        val l = line()
        val writes = mutableListOf<Long>()
        fun put(k: Any, n: Int) = l.add(StockClimate.Line.Press(k, n) { repeat(n) { writes += now } })
        for (v in Vent.entries) put(v, 2)                                       // "centre all"
        put("power", 3); put("sync", 2)
        l.run()
        assertEquals(13, writes.size)
        for (t in writes) assertTrue("${writes.filter { it in t until t + 1_000 }}", writes.count { it in t until t + 1_000 } <= StockClimate.MAX_WRITES)
        assertTrue("done within a few seconds: ${writes.last()}", writes.last() <= 4_000)
    }

    @Test fun nothingWaitingIsNothingToDo() {
        assertNull(line().next())
    }
}
