package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.StockClimate.Vent
import org.oceanlive.nova.icc.StockClimate.VentAt
import org.oceanlive.nova.icc.StockClimateReader
import org.oceanlive.nova.icc.VentMemory
import org.oceanlive.nova.ui.StockClimateLogic.Knob
import org.oceanlive.nova.ui.StockClimateLogic.VentPlace

class VentMemoryTest {
    private val disk = mutableMapOf<Vent, String>()
    private var writes = 0
    private fun start() = VentMemory().apply { attach(disk::get) { v, value -> disk[v] = value; writes++ } }
    private val left = Vent.MID_LEFT
    private val closed = VentAt(null, null, true)
    private val direction = VentAt(-40, 60, false)

    @Test fun missingFeedbackOnThreeVentsDoesNotUndoOpenOrClose() {
        val memory = start()
        // Synthetic cases for closure, a single valid axis, missing readings and zero codes.
        val raw = listOf(null to "12", "8" to "0", null to null, "0" to "0")
        for ((i, v) in Vent.entries.withIndex()) {
            val at = StockClimateReader.ventOf(raw[i].first, raw[i].second)
            val place = VentPlace()
            val state = memory.state(v)
            val initial = place.display(at, state.value, 0)
            assertFalse(initial.remembered)
            if (i == 0) {
                assertEquals(Knob.Closed, initial.knob)
                continue
            }
            assertEquals(Knob.Unknown, initial.knob)
            place.sent(Knob.Closed, 10)
            memory.update(v, closed, 11, sent = true)
            val shut = place.display(at, state.value, 12_000)
            assertEquals(Knob.Closed, shut.knob)
            assertTrue(shut.remembered)
            place.sent(Knob.At(-40, 60), 13_000)
            memory.update(v, direction, 13_001, sent = true)
            val fallback = place.display(at, state.value, 30_000)
            assertTrue(fallback.remembered)
            assertEquals(Knob.At(-40, if (i == 1) 40 else 60), fallback.knob)
            assertTrue(fallback.description.contains("Last setting"))
        }
        assertNull(memory.state(Vent.LEFT).value.saved)
    }

    @Test fun rebootRestoresDirectionEvenWhenClosedAndDoesNotReplayAnything() {
        val original = start()
        original.update(left, direction, 100, sent = true)
        original.update(left, closed, 200, sent = true)
        original.update(Vent.RIGHT, VentAt(80, 0, false), 300, sent = true)
        val again = start()
        val place = VentPlace()
        val restored = place.display(null, again.state(left).value, 1)
        assertTrue(restored.remembered)
        assertEquals(Knob.Closed, restored.knob)
        assertEquals(Knob.At(-40, 60), StockClimateLogic.tapped(restored.knob, place.lastOpen))
        assertEquals(Knob.At(80, 0), VentPlace().display(null, again.state(Vent.RIGHT).value, 1).knob)
        assertNull(again.state(Vent.MID_RIGHT).value.saved)
        assertEquals(3, writes)
    }

    @Test fun feedbackWinsAfterSettlingAndReplacesStaleDataOnlyOnce() {
        val m = start()
        val state = m.state(left)
        val place = VentPlace()
        m.update(left, direction, 100, sent = true)
        m.update(left, closed, 1_000)
        assertEquals(Knob.At(-40, 60), place.display(closed, state.value, 1_000).knob)
        val end = 100 + VentMemory.SETTLE_MS
        repeat(10) { m.update(left, closed, end + it) }
        val live = place.display(closed, state.value, end)
        assertFalse(live.remembered)
        assertEquals(Knob.Closed, live.knob)
        assertEquals(2, writes)
        assertEquals(Knob.Closed, VentPlace().display(null, start().state(left).value, 0).knob)
        m.update(left, VentAt(80, 20, false), end + 200)
        assertEquals(Knob.At(80, 20), place.display(null, state.value, end + 201).knob)
    }

    @Test fun rejectedOpenDoesNotReplaceTheSavedDirection() {
        val m = start()
        m.update(left, direction, 1)
        m.update(left, closed, 2)
        val place = VentPlace()
        val entry = m.state(left).value
        place.display(null, entry, 3)
        val rejected = Knob.At(100, 100)
        place.sent(rejected, 4)
        place.refused(rejected)
        assertEquals(Knob.Closed, place.display(null, entry, 5).knob)
        assertEquals(Knob.At(-40, 60), place.lastOpen)
        assertEquals(2, writes)
    }

    @Test fun malformedCacheAndPartialFeedbackDoNotInventPositions() {
        for (invalid in listOf("0,0", "1,101,0", "0,0,-101", "0,,", "2,0,0", "1,a,b")) {
            disk[left] = invalid
            val m = start()
            m.update(left, VentAt(null, 0, null), 300)
            assertNull(m.state(left).value.saved)
        }
        assertEquals(0, writes)
    }
}
