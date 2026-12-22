package org.oceanlive.nova.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicPlanTest {
    private val pref = MicConfigs.MIC_48K

    @Test fun quickTestStartsWithThePreferredConfig() {
        assertEquals(listOf(pref), MicPlan.baseline(pref, all = false))
        val e = MicPlan.experiment(pref, all = false)
        assertEquals(pref, e.first())
        assertEquals(MicConfigs.EXPERIMENT.size, e.size)
        assertEquals(1, e.count { it == pref })
    }

    @Test fun testAllRunsEverything() {
        assertEquals(MicConfigs.BASELINE, MicPlan.baseline(pref, all = true))
        assertEquals(MicConfigs.EXPERIMENT, MicPlan.experiment(pref, all = true))
    }

    @Test fun quickTestStopsOnceAUsableConfigHasSound() {
        val live = MicStep(pref, 1, opened = true, started = true, samples = 100, nonZero = 100, peak = 0.1f)
        val silent = MicStep(MicConfigs.MIC_16K, 1, opened = true, started = true, samples = 100, nonZero = 0)
        val baselineLive = live.copy(phase = 0)
        val stereoLive = MicStep(MicConfig(Src.MIC, 48000, channels = 2), 1, true, true, 100, 100, 0.1f)
        assertFalse(MicPlan.done(emptyList(), all = false))
        assertFalse(MicPlan.done(listOf(silent, baselineLive), all = false))
        assertFalse(MicPlan.done(listOf(stereoLive), all = false))           // not a config Nova can use
        assertTrue(MicPlan.done(listOf(silent, live), all = false))
        assertFalse(MicPlan.done(listOf(live), all = true))
    }

    @Test fun deadlines() {
        assertTrue(MicPlan.STEP_MS + MicJudge.WARMUP_MS < MicPlan.STEP_DEADLINE_MS)
        assertEquals(2_500L, MicPlan.left(1_000, 1_000))
        assertEquals(500L, MicPlan.left(1_000, 3_000))
        assertEquals(0L, MicPlan.left(1_000, 9_000))
    }

    @Test fun timedOutStepsSaySo() {
        val t = MicStep(MicConfigs.VC_16K, 1, opened = false, started = false, timedOut = true)
        assertTrue(MicReport.line(t).contains("timed out"))
        assertFalse(t.live)
    }

    @Test fun readsAWholeChunkWithoutHanging() {
        var t = 0L
        val parts = ArrayDeque(listOf(0, 40, 0, 60))
        assertEquals(100, MicRead.fill(100, { t }, { t += it }) { _, want -> minOf(want, parts.removeFirst()) })
        // a recorder that has died hands out nothing for ever: an error after a while, never an endless wait
        t = 0
        assertTrue(MicRead.fill(100, { t }, { t += it }) { _, _ -> 0 } < 0)
        assertTrue(t in MicRead.STALL_MS..MicRead.STALL_MS + 100)
        // what came before a stall or an error is still handed out
        t = 0
        var first = true
        assertEquals(30, MicRead.fill(100, { t }, { t += it }) { _, _ -> if (first) { first = false; 30 } else 0 })
        assertEquals(-3, MicRead.fill(100, { t }, { t += it }) { _, _ -> -3 })
    }
}
