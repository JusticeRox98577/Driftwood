package org.oceanlive.nova

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File

/**
 * Notes what Driftwood was doing when its screen stopped answering, for the Drive check's report. A thread of its own asks
 * the main thread for a sign of life every second. Without one for [FreezeRules.STUCK_MS] it writes down where the main
 * thread is, three times, as somebody may restart the screen before it ever answers. Many short waits within a minute are
 * noted too ([FreezeRules.Slow]).
 *
 * A note has the time, the version, the memory and names of places in the code: no words from the screen, no message of an
 * error, nothing about the car or the driver. It stays on the car until the driver taps Send report. It never throws, and
 * changes nothing about how Driftwood runs.
 */
object FreezeWatch {
    private const val FILE = "freezes.txt"
    private const val BEAT_MS = 1_000L

    @Volatile private var started = false
    private val lock = Any()

    fun start(context: Context) {
        if (started) return
        started = true
        try {
            val app = context.applicationContext ?: context
            Thread({ watch(app) }, "freeze-watch").apply { isDaemon = true; priority = Thread.MAX_PRIORITY }.start()
        } catch (_: Throwable) {}
    }

    private fun watch(app: Context) {
        val handler = Handler(Looper.getMainLooper())
        // uptimeMillis stands still while the car's screen sleeps: a night isn't a freeze
        val watcher = Watcher(Looper.getMainLooper().thread, { handler.post(it) }, { SystemClock.uptimeMillis() }, { head(app, it) }, { save(app, it) })
        while (true) {
            try {
                watcher.look()
                Thread.sleep(BEAT_MS)
            } catch (_: InterruptedException) {
                return
            } catch (_: Throwable) {
                try { Thread.sleep(BEAT_MS * 10) } catch (_: Throwable) { return }
            }
        }
    }

    /** Asks [main] by [post] for a sign of life, and hands [save] a note when none comes. [head]: a note's first line for what happened. */
    internal class Watcher(private val main: Thread, private val post: (() -> Unit) -> Unit, private val clock: () -> Long,
                           private val head: (String) -> String, private val save: (String) -> Unit) {
        private val slow = FreezeRules.Slow()

        /** One question: comes back once it is answered. */
        fun look() {
            val asked = clock()
            val answered = java.util.concurrent.atomic.AtomicLong(-1L)
            post { answered.set(clock()) }
            var noted = 0
            var place: List<String>? = null
            while (answered.get() < 0) {
                Thread.sleep(FreezeRules.LOOK_MS)
                if (answered.get() >= 0) break
                val waited = clock() - asked
                if (place == null && waited >= FreezeRules.SLOW_MS) place = FreezeRules.lines(main.stackTrace, 12)
                if (noted < FreezeRules.NOTES_AT_MS.size && waited >= FreezeRules.NOTES_AT_MS[noted]) {
                    noted++
                    save(FreezeRules.note(head("didn't answer for ${waited / 1000} s"), main.stackTrace, others()))
                }
            }
            if (noted > 0) save(FreezeRules.header(head("answered again after ${(answered.get() - asked) / 1000} s")))
            else place?.let { p -> slow.add(answered.get(), p)?.let { save(FreezeRules.header(head("slow: ${FreezeRules.Slow.MANY} waits within a minute")) + it) } }
        }

        /** The other threads that are in Driftwood's own code just now: one of them may hold what the main thread waits for. */
        private fun others(): Map<String, Array<StackTraceElement>> = Thread.getAllStackTraces()
            .filter { (t, s) -> t !== main && t !== Thread.currentThread() && FreezeRules.ours(s) }
            .map { (t, s) -> "${t.name} (${t.state.name.lowercase()})" to s }.toMap()
    }

    private fun head(app: Context, what: String): String {
        val r = Runtime.getRuntime()
        val mb = 1024 * 1024
        val at = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())
        val version = try { app.packageManager.getPackageInfo(app.packageName, 0).versionName } catch (_: Throwable) { "?" }
        return "$at · $version · $what · memory ${(r.totalMemory() - r.freeMemory()) / mb} of ${r.maxMemory() / mb} MB, native " +
            "${android.os.Debug.getNativeHeapAllocatedSize() / mb} MB · running ${(SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()) / 60_000} min"
    }

    private fun file(c: Context) = File(c.filesDir, FILE)

    private fun save(c: Context, note: String) = synchronized(lock) {
        try {
            val f = file(c)
            val all = FreezeRules.keep(if (f.exists()) f.readText() else "", note)
            val part = File(c.filesDir, "$FILE.part")
            part.writeText(all)
            part.renameTo(f)
        } catch (_: Throwable) {}
    }

    /** The notes kept, oldest first; empty without one. Off the main thread. */
    fun read(c: Context): String = synchronized(lock) { try { file(c).takeIf { it.exists() }?.readText().orEmpty() } catch (_: Throwable) { "" } }
}

/** The pure part of [FreezeWatch]. */
internal object FreezeRules {
    /** How often it looks whether the answer has come. */
    const val LOOK_MS = 100L
    /** A wait a driver feels. */
    const val SLOW_MS = 700L
    /** No answer for this long is a freeze (Android itself speaks up after 5 s without an answer to a touch). */
    const val STUCK_MS = 4_000L
    /** When a freeze is written down: thrice, so a place that stays the same can be told from one that goes round. */
    val NOTES_AT_MS = longArrayOf(STUCK_MS, 8_000L, 20_000L)

    const val MAIN_LINES = 45
    const val OTHER_LINES = 6
    const val MAX_OTHERS = 12
    /** What is kept: the newest notes, as many as fit into this. */
    const val MAX_CHARS = 24_000
    const val START = "### "
    private const val OWN = "org.oceanlive."

    fun ours(stack: Array<StackTraceElement>): Boolean = stack.any { it.className.startsWith(OWN) }

    /** The top [max] places of [stack], and the first of Driftwood's own further down when none of them is. */
    fun lines(stack: Array<StackTraceElement>, max: Int): List<String> {
        fun say(e: StackTraceElement) = "${e.className}.${e.methodName}:${e.lineNumber}"
        val top = stack.take(max)
        val own = if (top.none { it.className.startsWith(OWN) }) stack.drop(max).filter { it.className.startsWith(OWN) }.take(5) else emptyList()
        return top.map(::say) + own.map { "… " + say(it) }
    }

    fun header(head: String): String = "$START$head\n"

    fun note(head: String, main: Array<StackTraceElement>, others: Map<String, Array<StackTraceElement>>): String = buildString {
        append(header(head))
        for (l in lines(main, MAIN_LINES)) append("  ").append(l).append('\n')
        for ((name, s) in others.entries.sortedBy { it.key }.take(MAX_OTHERS)) {
            append(" also: ").append(name).append('\n')
            for (l in lines(s, OTHER_LINES)) append("  ").append(l).append('\n')
        }
    }

    /** [old] with [note] behind it, whole notes only, the oldest gone first. A note that is too long by itself is cut. */
    fun keep(old: String, note: String): String {
        val new = if (note.length <= MAX_CHARS) note else note.take(MAX_CHARS - 1) + "\n"
        val notes = ArrayDeque(old.split(Regex("(?m)^(?=$START)")).filter { it.startsWith(START) })
        while (notes.isNotEmpty() && notes.sumOf { it.length } + new.length > MAX_CHARS) notes.removeAt(0)
        return notes.joinToString("") + new
    }

    /** Short waits: [MANY] of them within a minute are one note, with the places they were at, the most frequent first; then none for [REST_MS]. */
    class Slow {
        private val waits = mutableListOf<Pair<Long, List<String>>>()
        private var quietUntil = Long.MIN_VALUE

        /** A wait that ended at [now], at [place]. The note's lines once there are enough, else null. */
        fun add(now: Long, place: List<String>): String? {
            if (now < quietUntil) return null
            waits.removeAll { now - it.first > 60_000L }
            waits += now to place
            if (waits.size < MANY) return null
            val out = waits.groupBy { it.second.take(3) + it.second.filter { l -> OWN in l }.take(3) }.entries.sortedByDescending { it.value.size }.take(4)
                .joinToString("") { (_, same) -> " ${same.size}×\n" + same.first().second.joinToString("") { "  $it\n" } }
            waits.clear()
            quietUntil = now + REST_MS
            return out
        }

        companion object { const val MANY = 8; const val REST_MS = 600_000L }
    }
}
