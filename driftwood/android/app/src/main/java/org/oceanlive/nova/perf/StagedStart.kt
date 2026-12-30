package org.oceanlive.nova.perf

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The service's start in two stages, on one thread of its own, never on the main thread: what the car needs at once
 * ([begin]'s first list: its buttons, its climate strip, what a cut-off run has to put back), one after the other in the
 * order given; the rest once the first frame is on screen ([open]), [AT_ONCE] at a time with [GAP_MS] between, or
 * [LATEST_MS] after the beginning when no frame ever comes. So nothing is left out, and the car's small processor doesn't
 * get it all in the same second as the first screen.
 *
 * [stop] ends it: nothing more starts, and what did start is stopped, on the same thread. A next start of the service comes
 * after that on it, so an old stop never ends what a new start began.
 *
 * [after] runs a task on the one thread, that many ms from now, equal ones in order; [say] gets one line once all have started.
 */
class StagedStart(private val after: (Long, () -> Unit) -> Unit, private val clock: () -> Long, private val say: (String) -> Unit) {
    /** Something to start. [start] returns soon (its work is on a thread of its own); what it throws is logged, and the next one goes on. */
    class Step(val name: String, val stop: () -> Unit = {}, val start: () -> Unit)

    @Volatile private var stopped = false
    // the rest only on the one thread
    private var opened = false
    private val waiting = ArrayDeque<Step>()
    private val started = ArrayList<Step>()
    private val took = ArrayList<Pair<String, Long>>()
    private val failed = ArrayList<String>()
    private var begun = 0L
    private var first = ""

    /** Once, as the service starts. */
    fun begin(now: List<Step>, later: List<Step>) {
        val asked = clock()
        after(0) {
            begun = asked
            waiting += later
            val from = clock()
            now.forEach(::run)
            first = "${took.size} at once after ${from - asked} ms in ${clock() - from} ms"
        }
        after(LATEST_MS) { open("no first frame") }
    }

    /** The first frame is there. Any thread, any number of times. */
    fun open() = after(0) { open("first frame") }

    private fun open(why: String) {
        if (opened || stopped) return
        opened = true
        first += ", $why after ${clock() - begun} ms"
        next()
    }

    private fun next() {
        repeat(AT_ONCE) { waiting.removeFirstOrNull()?.let(::run) }
        if (stopped) return
        if (waiting.isNotEmpty()) { after(GAP_MS, ::next); return }
        val slow = took.sortedByDescending { it.second }.take(3).joinToString { "${it.first} ${it.second}" }
        say("start: $first, all ${took.size} after ${clock() - begun} ms; slowest $slow ms" +
            if (failed.isEmpty()) "" else "; failed: ${failed.joinToString()}")
    }

    private fun run(s: Step) {
        if (stopped) return
        val from = clock()
        started += s
        try { s.start() } catch (e: Throwable) { failed += "${s.name} (${e.javaClass.simpleName})" }
        took += s.name to clock() - from
    }

    /** The service ends. Any thread. */
    fun stop() {
        stopped = true
        after(0) {
            waiting.clear()
            for (s in started) try { s.stop() } catch (_: Throwable) {}
            started.clear()
        }
    }

    companion object {
        const val AT_ONCE = 3
        const val GAP_MS = 400L
        const val LATEST_MS = 15_000L

        private val thread by lazy { Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "start").apply { isDaemon = true } } }

        /** On the process's one start thread. */
        fun onItsThread(say: (String) -> Unit) = StagedStart(
            after = { ms, task -> thread.schedule({ runCatching(task) }, ms, TimeUnit.MILLISECONDS) },
            clock = android.os.SystemClock::elapsedRealtime, say = say)
    }
}
