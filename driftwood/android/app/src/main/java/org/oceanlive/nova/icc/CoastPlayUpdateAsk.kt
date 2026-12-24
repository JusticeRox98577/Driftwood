package org.oceanlive.nova.icc

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Once CoastPlay updates itself, Driftwood no longer downloads its updates: it asks CoastPlay to check, and CoastPlay
 * offers what it finds on the track its user chose in CoastPlay (stable or beta) from its maintainer's signed release
 * manifests; its Update button installs it. Driftwood asks at its own update checks (its start, every 6 hours, "Check
 * for updates now"). Settings, "Update CoastPlay now" is the whole update ([CoastPlayUpdateNow]).
 *
 *   contentResolver.call(Uri.parse("content://com.coastplay.nova"), "check_updates", null, null)
 *     -> status: started | recent | off, reason
 *
 * CoastPlay's provider admits only apps signed with Driftwood's release keys, rate-limits the request and only starts
 * a check: nothing is sent to it but the method name. A CoastPlay from before that has no such provider, or one that
 * doesn't know the method ([Answer.old]): Driftwood downloads its updates, as 2.3.2 did (Updater.tickApp).
 */
object CoastPlayUpdateAsk {
    private const val TAG = "CoastPlayUpdateAsk"
    const val METHOD = "check_updates"
    /** A CoastPlay that doesn't answer within this long (it may have to start first) is given up on. */
    private const val WAIT_S = 20L

    /** Pure: CoastPlay's provider for [pkg] (its own package + ".nova"). */
    fun authority(pkg: String) = "$pkg.nova"

    /** Whether the installed CoastPlay [pkg] has the provider at all. Asks only Android: CoastPlay isn't started for it. */
    fun hasProvider(pm: PackageManager, pkg: String): Boolean =
        runCatching { pm.resolveContentProvider(authority(pkg), 0)?.packageName == pkg }.getOrDefault(true)

    /** What CoastPlay answered: its [status] (null: it doesn't know the method), or [failure] when the call failed. */
    data class Answer(val status: String?, val failure: String? = null) {
        /** A CoastPlay from before it updated itself: Driftwood still brings its updates. */
        val old: Boolean get() = status == null && failure == null
        /** CoastPlay took the request. */
        val checking: Boolean get() = status == "started" || status == "recent"
        val line: String get() = statusLine(status, failure)
    }

    /** Pure: the Updates status line for CoastPlay's answer ([status] null: too old for it), or [failure] when the call threw. */
    fun statusLine(status: String?, failure: String? = null): String = when {
        failure != null -> "CoastPlay couldn't be asked to check for updates ($failure)"
        status == null -> "This CoastPlay doesn't update itself yet: Update CoastPlay now gets its newest release"
        status == "started" -> "CoastPlay is checking for its update; it offers what it finds when you open it"
        status == "recent" -> "CoastPlay checked for its update a moment ago"
        status == "off" -> "This CoastPlay build doesn't update itself"
        else -> "This CoastPlay can't be updated from here. Open CoastPlay and tap Update in it"
    }

    /**
     * Asks the installed CoastPlay [pkg] to check for its update (blocking: call it off the main thread) and returns its
     * answer. An unstable client: CoastPlay dying or being replaced never takes Driftwood with it. On a thread of
     * its own: a CoastPlay that hangs must not hold the updater's thread, or Driftwood's own updates stop.
     */
    fun ask(context: Context, pkg: String): Answer {
        if (!hasProvider(context.packageManager, pkg)) return Answer(null).also { Log.i(TAG, "$pkg: no provider") }
        val call = FutureTask {
            // the provider is there: no client means CoastPlay didn't start, not that it is an older one
            val c = context.contentResolver.acquireUnstableContentProviderClient(Uri.parse("content://${authority(pkg)}"))
                ?: error("CoastPlay didn't start")
            c.use { it.call(METHOD, null, null)?.run { getString("status") ?: "" } }
        }
        thread(name = "coastplay-ask", isDaemon = true) { call.run() }
        return answer { call.get(WAIT_S, TimeUnit.SECONDS) }.also { Log.i(TAG, "$pkg: $it") }
    }

    /**
     * What [call] gives as an [Answer]: a status, null or a refusal of the method's name (a provider may answer an
     * unknown method either way: an older CoastPlay), or another exception (no answer now, which says nothing about its age).
     */
    internal fun answer(call: () -> String?): Answer = try { Answer(call()) }
        catch (e: Exception) {
            val why = (e as? ExecutionException)?.cause ?: e
            if (why is IllegalArgumentException || why is UnsupportedOperationException) Answer(null)
            else Answer(null, why.javaClass.simpleName)
        }
}
