package org.oceanlive.nova.icc

import android.content.Context
import android.os.SystemClock

/**
 * Whether Driftwood runs because the car's screen started, or only because Driftwood itself started again: an update, a
 * crash, Android ending it. What the owner set for a car start (climate AUTO, heated seats, the key fob's profile, the
 * FiPilot page, the apps to start) belongs to the first alone, also when the start had to leave it out (no gear yet, say):
 * caught up with at an update, it would change the climate under the driver. Opening Fisker's app counts too: it sends the
 * car the climate it has stored whenever its screen comes up.
 *
 * A restart of the screen counts as a car start: the head unit doesn't tell the two apart.
 */
internal object CarStart {
    private const val PREFS = "nova"
    private const val K_BOOT = "carStartBootId"
    private const val K_APK = "carStartApk"
    private const val K_AT = "carStartAt"

    /** [First.at] when that run wasn't a car start. */
    const val NOT_A_START = -1L
    /** Driftwood starts with Android: a first run later than this after the screen came on is something else. */
    const val LATE_MS = 10 * 60_000L
    /** Ended this soon after its first run (a crash): still the car start, so what it was about to do may go on. */
    const val AGAIN_MS = 2 * 60_000L
    /** A first run with another APK later than this after the screen came on is the update itself: an earlier run just wasn't kept. */
    const val UPDATED_MS = 2 * 60_000L

    /** Driftwood's first run since the screen started ([boot]): when its APK was installed ([apk]), and when that run began ([at], ms since boot). */
    data class First(val boot: String, val apk: Long, val at: Long)

    /** Pure: the first run since [boot], for a run that begins [now]: the [saved] one if it is from the same boot, else this one. */
    fun first(saved: First?, boot: String, apk: Long, now: Long): First = when {
        saved != null && saved.boot == boot -> saved
        // nothing saved: just installed, or updated from a Driftwood that didn't keep this
        saved == null || now > LATE_MS || (saved.apk != apk && now > UPDATED_MS) -> First(boot, apk, NOT_A_START)
        else -> First(boot, apk, now)
    }

    /** Pure: whether a run that begins [now] belongs to the car start that [first] was: never once another APK was installed. */
    fun belongs(first: First, apk: Long, now: Long): Boolean =
        first.apk == apk && recent(first.at, now)

    /** One process's answer from [look], kept once there is one. A look that failed (the settings can't be read yet) says no, and the next one looks again. */
    internal class Answer(private val look: () -> Boolean) {
        private var known: Boolean? = null
        @Synchronized fun get(): Boolean = known ?: (runCatching(look).getOrNull()?.also { known = it } ?: false)
    }

    private var answer: Answer? = null

    /** This process's answer, worked out once, as it starts (DriftwoodApp), and the same for as long as it runs. Not known: no. */
    @Synchronized
    fun isStart(c: Context): Boolean {
        val a = answer ?: run {
            val app = c.applicationContext ?: c; val began = SystemClock.elapsedRealtime()
            Answer { look(app, began) }.also { answer = it }
        }
        return a.get()
    }

    /**
     * Whether the car started only just now, for what comes as somebody gets in: this process may have run for an hour before
     * Driftwood's first window is there, and by then the climate is what the driver made it.
     */
    fun justNow(c: Context): Boolean = isStart(c) && runCatching {
        recent(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(K_AT, NOT_A_START), SystemClock.elapsedRealtime())
    }.getOrDefault(false)

    /** Pure: whether the car start that began [at] is still close [now]. */
    fun recent(at: Long, now: Long): Boolean = at != NOT_A_START && now - at in 0..AGAIN_MS

    /** [now]: when this process began. */
    @Suppress("DEPRECATION")
    private fun look(c: Context, now: Long): Boolean {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val apk = c.packageManager.getPackageInfo(c.packageName, 0).lastUpdateTime
        val saved = p.getString(K_BOOT, null)?.let { First(it, p.getLong(K_APK, 0L), p.getLong(K_AT, NOT_A_START)) }
        val f = first(saved, BootId.now, apk, now)
        if (f != saved) p.edit().putString(K_BOOT, f.boot).putLong(K_APK, f.apk).putLong(K_AT, f.at).apply()
        return belongs(f, apk, now)
    }
}
