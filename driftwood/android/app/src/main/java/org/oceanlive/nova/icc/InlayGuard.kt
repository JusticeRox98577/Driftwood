package org.oceanlive.nova.icc

import android.os.Process
import kotlin.concurrent.thread

/**
 * What Driftwood puts on the driver display goes away by its main thread: when its time is over, when the car leaves Park, on
 * Stop. If that thread hangs, nobody would take it away. So while something is up there, a thread of its own looks on, and
 * ends Driftwood's process if need be: Android then removes the window with it, and starts Driftwood again.
 */
internal object InlayGuard {
    /** How often it looks, and how long the main thread may say nothing, or be late with taking the window away. */
    const val LOOK_MS = 500L
    const val GRACE_MS = 5_000L

    /** Pure: one window's looks. Counted, not timed: a car that slept in between hung nowhere. [limitMs]: how long the window may be up. */
    class Looks(limitMs: Long) {
        private val most = (limitMs + GRACE_MS) / LOOK_MS
        private var all = 0L
        private var same = 0L
        private var last = -1L

        /** One look; [beats]: how often the main thread has said that it runs. Why the process has to end, or null. */
        fun look(beats: Long): String? {
            all++
            if (beats == last) same++ else { same = 0; last = beats }
            return if (same * LOOK_MS >= GRACE_MS) "Driftwood hangs" else if (all > most) "it is up for too long" else null
        }
    }

    @Volatile private var up = 0
    @Volatile private var beats = 0L

    /** Main thread: a window just came up; it goes within [limitMs]. */
    fun up(limitMs: Long) {
        val mine = ++up
        thread(name = "inlay-guard", isDaemon = true) {
            val looks = Looks(limitMs)
            while (up == mine) {
                Thread.sleep(LOOK_MS)
                val why = looks.look(beats) ?: continue
                if (up != mine) break
                DriveLog.add("driver display: $why; Driftwood starts again")
                Thread.sleep(SAY_MS)                             // the log's line is written a moment later
                if (up == mine) Process.killProcess(Process.myPid())
            }
        }
    }

    /** Main thread, several times a second while it is up. */
    fun beat() { beats++ }

    /** Main thread: it is gone. */
    fun down() { up++ }

    private const val SAY_MS = 1_000L
}
