package org.oceanlive.nova.update

import android.content.pm.PackageInstaller
import android.os.Looper
import android.util.Log

/**
 * Clearing the way for a new install screen. On Android 8.1 an install confirmation left open in the background
 * (Home, not Back or Cancel) stays in com.android.packageinstaller's task, and the next install screen brings THAT one
 * back instead of the new one (the owner picked Prime Video and was shown "Install CoastPlay"). So before a new
 * session is committed, every inactive session of this app (any package) is abandoned, and a packageinstaller task
 * still around is force-stopped through LocalAdb (best effort, short). Active sessions (being written or installed
 * right now) are left alone.
 */
object InstallSessions {
    const val INSTALLER = "com.android.packageinstaller"

    /** One of this app's sessions as PackageInstaller lists it. */
    data class Seen(val id: Int, val active: Boolean, val pkg: String?)

    /**
     * Pure: the sessions to abandon before a new one is committed: every inactive one, whatever its package, except
     * those in [mine] (created by this process and not yet committed: another install going on in parallel, whose
     * session is inactive between createSession and openSession).
     */
    fun toAbandon(sessions: List<Seen>, mine: Set<Int> = emptySet()): List<Int> =
        sessions.filter { !it.active && it.id !in mine }.map { it.id }

    /** Guards [abandonInactive] against [created]: listing and abandoning vs creating and remembering a session. */
    private val lock = Any()
    /** Sessions this process created and hasn't committed or abandoned yet ([created] .. [finished]). */
    private val inFlight = java.util.Collections.synchronizedSet(HashSet<Int>())

    /** Creates a session and remembers it as in flight, so a parallel [abandonInactive] leaves it alone. */
    fun created(make: () -> Int): Int = synchronized(lock) { make().also { inFlight += it } }

    /** The session [id] was committed or abandoned. */
    fun finished(id: Int) { inFlight -= id }

    private val installerRef = Regex("""(^|[\s={])com\.android\.packageinstaller(/|\s|\}|$)""")

    /**
     * Pure: whether `dumpsys activity activities` shows a task or activity of the package installer (a confirmation
     * left open). Only task/activity lines count, so a mention elsewhere (a broadcast, a provider) doesn't.
     */
    fun installerHasTask(dump: String): Boolean = dump.lineSequence().any { line ->
        (line.contains("TaskRecord") || line.contains("realActivity") || line.contains("ActivityRecord") ||
            line.contains("A=") || line.contains("affinity=")) && installerRef.containsMatchIn(line)
    }

    /** The dumpsys lines [installerHasTask] reads (kept short: only task and activity lines). */
    const val DUMP_CMD = "dumpsys activity activities | grep -E 'TaskRecord|realActivity|ActivityRecord' | head -200"

    /** Abandons this app's inactive sessions and returns them; their "aborted" results are reported to [abandoned] (not news). */
    fun abandonInactive(pi: PackageInstaller, abandoned: MutableSet<Int>): List<Int> = synchronized(lock) {
        val seen = runCatching { pi.mySessions.map { Seen(it.sessionId, it.isActive, it.appPackageName) } }.getOrDefault(emptyList())
        toAbandon(seen, synchronized(inFlight) { inFlight.toSet() }).onEach { id ->
            abandoned += id
            runCatching { pi.abandonSession(id) }
        }
    }

    /** [stopStaleInstaller]'s gate: the force-stop is sent only if it wins (IDLE -> SENDING) before the caller gives up (IDLE -> LATE). */
    const val IDLE = 0
    const val SENDING = 1
    const val LATE = 2

    /**
     * Force-stops the package installer when it has a task (a stale confirmation), through LocalAdb. Best effort: never
     * on the main thread (it waits on adb), and given up after [budgetMs].
     */
    fun stopStaleInstaller(budgetMs: Long = 5_000) {
        if (Looper.myLooper() == Looper.getMainLooper()) return
        // too late once the new session is on its way: a force-stop then would close the NEW install screen. The check of
        // the gate and the force-stop happen while holding LocalAdb's lock (its exec is @Synchronized on it, re-entrant),
        // so a force-stop queued behind another adb caller can't go out after the caller has moved on.
        val gate = java.util.concurrent.atomic.AtomicInteger(IDLE)
        val adb = org.oceanlive.nova.icc.LocalAdb
        val t = Thread({
            runCatching {
                val dump = adb.exec(DUMP_CMD, 3_000, limit = 256 * 1024, waitMs = 2_000, retry = false)
                if (installerHasTask(dump)) synchronized(adb) {
                    if (gate.compareAndSet(IDLE, SENDING)) {
                        adb.exec("am force-stop $INSTALLER", 3_000, waitMs = 1_000, retry = false)
                        Log.i(Updater.TAG, "stopped a stale install screen")
                    }
                }
            }.onFailure { Log.w(Updater.TAG, "stale install screen check: ${it.message}") }
        }, "nova-stale-installer")
        t.isDaemon = true
        t.start()
        runCatching { t.join(budgetMs) }
        if (!gate.compareAndSet(IDLE, LATE)) {
            // the force-stop is already going out: wait for it (bounded by its own adb timeouts) before the new session
            runCatching { t.join(SEND_WAIT_MS) }
            if (t.isAlive) Log.w(Updater.TAG, "stale install screen: force-stop still pending")
        }
    }

    /** The longest a force-stop already sent can take (connect 1 s + 3 s read), with room. */
    const val SEND_WAIT_MS = 5_000L
}
