package org.oceanlive.nova.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.perf.StagedStart.Step

class StagedStartTest {
    /** The one thread, with a clock of its own. */
    private class Thread1 {
        var now = 0L; private var n = 0
        private val tasks = ArrayList<Triple<Long, Int, () -> Unit>>()
        fun after(ms: Long, task: () -> Unit) { tasks += Triple(now + ms, n++, task) }
        fun until(t: Long) {
            while (true) {
                val next = tasks.filter { it.first <= t }.minWithOrNull(compareBy({ it.first }, { it.second })) ?: break
                tasks -= next; now = maxOf(now, next.first); next.third()
            }
            now = t
        }
    }

    private val thread = Thread1()
    private val did = ArrayList<String>()
    private val said = ArrayList<String>()
    private fun staged() = StagedStart(thread::after, { thread.now }, { said += it })
    private fun step(name: String, start: () -> Unit = {}) = Step(name, { did += "-$name@${thread.now}" }) { did += "$name@${thread.now}"; start() }
    private fun steps(vararg names: String) = names.map { step(it) }

    @Test fun theCarsOwnPartsAtOnceTheRestAfterTheFirstFrameAFewAtATime() {
        val s = staged()
        s.begin(steps("strip", "flag", "buttons"), steps("a", "b", "c", "d", "e", "f", "g"))
        assertEquals(emptyList<String>(), did)                         // nothing on the caller's thread
        thread.until(5_000)
        assertEquals(listOf("strip@0", "flag@0", "buttons@0"), did)
        did.clear(); s.open(); s.open()                                // the first frame, said twice
        thread.until(60_000)
        assertEquals(listOf("a@5000", "b@5000", "c@5000", "d@5400", "e@5400", "f@5400", "g@5800"), did)
        assertEquals(1, said.size)
        assertTrue(said[0], said[0].startsWith("start: 3 at once after 0 ms in 0 ms, first frame after 5000 ms, all 10 after 5800 ms"))
    }

    @Test fun nothingIsLeftOutWithoutAFirstFrame() {
        val s = staged()
        s.begin(steps("strip"), steps("a", "b", "c", "d"))
        thread.until(StagedStart.LATEST_MS + StagedStart.GAP_MS)
        assertEquals(listOf("strip@0", "a@15000", "b@15000", "c@15000", "d@15400"), did)
        assertTrue(said.single(), "no first frame after 15000 ms" in said.single())
        s.open(); thread.until(60_000)
        assertEquals(5, did.size)
    }

    @Test fun aFrameBeforeTheFirstStageStillComesSecond() {
        val s = staged()
        s.begin(steps("strip"), steps("a")); s.open()
        thread.until(0)
        assertEquals(listOf("strip@0", "a@0"), did)
    }

    @Test fun oneThatFailsDoesntStopTheOthers() {
        val s = staged()
        s.begin(listOf(step("strip") { throw IllegalStateException() }, step("buttons")), listOf(step("a") { throw NoClassDefFoundError() }, step("b")))
        s.open(); thread.until(1_000)
        assertEquals(listOf("strip@0", "buttons@0", "a@0", "b@0"), did)
        assertTrue(said.single(), said.single().endsWith("failed: strip (IllegalStateException), a (NoClassDefFoundError)"))
    }

    @Test fun aStoppedServiceStartsNothingMoreAndStopsWhatItStarted() {
        val s = staged()
        s.begin(steps("strip"), steps("a", "b", "c", "d", "e"))
        s.open(); thread.until(100)
        did.clear(); s.stop(); thread.until(60_000)
        assertEquals(listOf("-strip@100", "-a@100", "-b@100", "-c@100"), did)
        assertEquals(emptyList<String>(), said)
        // stopped before anything ran, or in the middle of a group
        did.clear(); staged().apply { begin(steps("strip"), steps("a")); open(); stop() }; thread.until(120_000)
        assertEquals(emptyList<String>(), did)
        lateinit var t: StagedStart
        t = staged().apply { begin(listOf(step("strip") { t.stop() }, step("buttons")), steps("a")); open() }
        thread.until(180_000)
        assertEquals(listOf("strip@120000", "-strip@120000"), did)
    }

    @Test fun aNewStartComesAfterTheOldStop() {
        val old = staged(); old.begin(steps("buttons"), emptyList()); thread.until(10)
        old.stop(); staged().begin(steps("buttons"), emptyList()); thread.until(20)
        assertEquals(listOf("buttons@0", "-buttons@10", "buttons@10"), did)
    }
}
