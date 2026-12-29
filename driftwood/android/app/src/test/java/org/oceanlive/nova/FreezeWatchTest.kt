package org.oceanlive.nova

import org.junit.Assert.*
import org.junit.Test

class FreezeWatchTest {
    private fun at(cls: String, m: String = "run", line: Int = 1) = StackTraceElement(cls, m, "X.kt", line)
    private fun deep(n: Int) = Array(n) { at("android.os.Handler", "m$it", it) }

    @Test fun aNoteSaysWhereItWas() {
        val main = arrayOf(at("java.lang.Object", "wait", -2), at("org.oceanlive.nova.ui.HomeScreen", "draw", 42))
        val note = FreezeRules.note("2026-12-29 · 2.13.1 · didn't answer for 4 s", main, mapOf("b (blocked)" to main, "a (runnable)" to main))
        assertTrue(note.startsWith("### 2026-12-29 · 2.13.1 · didn't answer for 4 s\n  java.lang.Object.wait:-2\n  org.oceanlive.nova.ui.HomeScreen.draw:42\n"))
        assertTrue(note.indexOf(" also: a (runnable)") in 1 until note.indexOf(" also: b (blocked)"))
    }

    @Test fun ourOwnPlaceIsNeverCutOff() {
        val l = FreezeRules.lines(deep(60) + at("org.oceanlive.nova.ui.StockHome", "place", 7), 45)
        assertEquals(46, l.size); assertEquals("… org.oceanlive.nova.ui.StockHome.place:7", l.last())
        assertFalse(FreezeRules.ours(deep(3))); assertTrue(FreezeRules.ours(arrayOf(at("org.oceanlive.nova.Hub"))))
    }

    @Test fun onlyTheNewestAreKeptAndWhole() {
        var all = ""
        repeat(200) { all = FreezeRules.keep(all, FreezeRules.note("note $it", deep(30), emptyMap())) }
        assertTrue(all.length <= FreezeRules.MAX_CHARS); assertTrue(all.startsWith("### note ")); assertTrue("### note 199\n" in all); assertFalse("### note 0\n" in all)
        val huge = FreezeRules.keep("### old\n", "### big\n" + "x".repeat(FreezeRules.MAX_CHARS * 2))
        assertTrue(huge.length <= FreezeRules.MAX_CHARS && huge.startsWith("### big"))
        assertEquals("a broken file does no harm", "### n\n", FreezeRules.keep("half a line", "### n\n"))
    }

    @Test fun manyShortWaitsAreOneNote() {
        val s = FreezeRules.Slow(); val a = listOf("android.x:1", "org.oceanlive.nova.A.b:2"); val b = listOf("android.y:1")
        repeat(FreezeRules.Slow.MANY - 1) { assertNull(s.add(it * 1000L, if (it < 2) b else a)) }
        val note = s.add(8_000L, a)!!
        assertTrue(note, note.startsWith(" 6×\n  android.x:1\n") && " 2×\n  android.y:1\n" in note)
        repeat(30) { assertNull("once in ten minutes", s.add(10_000L + it * 1000, a)) }
        val far = FreezeRules.Slow(); repeat(20) { assertNull("spread out they are nothing", far.add(it * 20_000L, a)) }
    }

    /** A thread that really hangs on a lock another one holds: the notes name both places. The clock runs ten times as fast here. */
    @Test fun aRealFreeze() {
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
        val main = pool.submit(java.util.concurrent.Callable { Thread.currentThread() }).get()
        val t0 = System.nanoTime()
        val notes = java.util.Collections.synchronizedList(mutableListOf<String>())
        val w = FreezeWatch.Watcher(main, { pool.execute(it) }, { (System.nanoTime() - t0) / 100_000 }, { it }, { notes += it })
        try {
            repeat(3) { w.look() }
            assertEquals("nothing while it answers", emptyList<String>(), notes.toList())
            val lock = Any(); val held = java.util.concurrent.CountDownLatch(1); val free = java.util.concurrent.CountDownLatch(1)
            val holder = Thread({ synchronized(lock) { held.countDown(); holdOn(free) } }, "holder").apply { start() }
            held.await()
            pool.execute { waitFor(lock) }
            Thread({ Thread.sleep(1_100); free.countDown() }, "end").start()      // 11 s of this clock: two notes, then the answer
            w.look()
            holder.join()
            assertEquals(notes.joinToString("\n"), 3, notes.size)
            assertTrue(notes[0], notes[0].startsWith("### didn't answer for 4 s\n") && "FreezeWatchTest.waitFor" in notes[0])
            assertTrue(notes[0], "also: holder" in notes[0] && "FreezeWatchTest.holdOn" in notes[0])
            assertTrue(notes[2], notes[2].startsWith("### answered again after "))
        } finally { pool.shutdownNow() }
    }
    private fun holdOn(free: java.util.concurrent.CountDownLatch) { free.await() }
    private fun waitFor(lock: Any) { synchronized(lock) { } }

    @Test fun theTimes() {
        assertTrue(FreezeRules.SLOW_MS < FreezeRules.STUCK_MS); assertEquals(FreezeRules.STUCK_MS, FreezeRules.NOTES_AT_MS.first())
        assertEquals(FreezeRules.NOTES_AT_MS.sorted(), FreezeRules.NOTES_AT_MS.toList())
    }
}
