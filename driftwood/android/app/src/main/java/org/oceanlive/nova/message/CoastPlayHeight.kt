package org.oceanlive.nova.message

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.SystemClock
import org.oceanlive.nova.icc.CoastPlaySwap
import org.oceanlive.nova.icc.CoastPlayUpdateAsk
import kotlin.concurrent.thread

/**
 * The height of CoastPlay's messages (its Display, "Notification height"), so that Driftwood's stand in the same place; its
 * [DEFAULT] without a CoastPlay that says it. There is no setting for it in Driftwood.
 *
 *   content://com.coastplay.nova/notice_height -> one row, one column: percent (0..100, see [MessageRules.top])
 *
 * CoastPlay lets only apps signed with Driftwood's release keys read it, and tells the uri's observers when it changes.
 * A message never waits for this: it takes the number known so far, kept over restarts, and moves if another one comes.
 */
internal object CoastPlayHeight {
    const val DEFAULT = 96
    private const val PATH = "notice_height"
    private const val COLUMN = "percent"
    private const val KEY = "coastplay_percent"

    /** When to ask: once in each run, again when CoastPlay says it changed, and now and then while there was no answer. Pure. */
    class Ask {
        private var answered = false
        private var askedAt: Long? = null
        /** Whether to ask at [now]; if so it counts as asked. */
        @Synchronized fun due(now: Long): Boolean = (!answered && askedAt.let { it == null || now - it >= AGAIN_MS }).also { if (it) askedAt = now }
        @Synchronized fun answered() { answered = true }
        @Synchronized fun changed() { answered = false; askedAt = null }
        private companion object { const val AGAIN_MS = 10 * 60_000L }
    }

    /** Pure: the height for CoastPlay's [answer]: [DEFAULT] when it has none, or none that makes sense. */
    fun of(answer: Int?): Int = answer?.takeIf { it in 0..100 } ?: DEFAULT

    private val ask = Ask()
    @Volatile private var known: Int? = null
    private var observed: String? = null

    private fun prefs(c: Context) = c.getSharedPreferences("messages", Context.MODE_PRIVATE)

    fun percent(c: Context): Int = known ?: of(runCatching { prefs(c).getInt(KEY, DEFAULT) }.getOrNull()).also { known = it }

    /** Asks CoastPlay in the background if it is time to; [changed] (on that thread) when the height is another one now. */
    fun refresh(c: Context, changed: () -> Unit) {
        if (!ask.due(SystemClock.elapsedRealtime())) return
        thread(name = "coastplay-height", isDaemon = true) {
            // no answer at all (CoastPlay is being replaced, say): the number known so far stays
            val got = runCatching { read(c) { ask.changed(); refresh(c, changed) } }.getOrElse { return@thread }
            if (got != null) ask.answered()
            val now = of(got)
            if (now == percent(c)) return@thread
            known = now
            prefs(c).edit().putInt(KEY, now).apply()
            changed()
        }
    }

    /** CoastPlay's number; null: no CoastPlay, or one that doesn't say it. Throws when it can't be asked now. */
    private fun read(c: Context, told: () -> Unit): Int? {
        val pkg = CoastPlaySwap.installed(c.packageManager)?.takeIf { CoastPlayUpdateAsk.hasProvider(c.packageManager, it) } ?: return null
        val uri = Uri.parse("content://${CoastPlayUpdateAsk.authority(pkg)}/$PATH")
        // before it is read, so that no change is missed
        if (observed != pkg) {
            c.contentResolver.registerContentObserver(uri, false, object : ContentObserver(null) { override fun onChange(selfChange: Boolean) = told() })
            observed = pkg
        }
        val client = c.contentResolver.acquireUnstableContentProviderClient(uri) ?: error("CoastPlay didn't start")
        return try {
            client.use { it.query(uri, null, null, null, null)?.use { r -> r.getColumnIndex(COLUMN).let { i -> if (i >= 0 && r.moveToFirst()) r.getInt(i) else null } } }
        } catch (_: SecurityException) { null }                      // (a build CoastPlay doesn't know, such as a debug one)
    }
}
