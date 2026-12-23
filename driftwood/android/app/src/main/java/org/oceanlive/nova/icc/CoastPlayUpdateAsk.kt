package org.oceanlive.nova.icc

import android.content.Context
import android.net.Uri
import android.util.Log
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Once CoastPlay is installed, Driftwood no longer downloads its updates: it asks CoastPlay to check, and CoastPlay
 * offers what it finds on the track its user chose in CoastPlay (stable or beta) from its maintainer's signed release
 * manifests; its Update button installs it. Driftwood asks at its own update checks (its start, every 6 hours, "Check
 * for updates now"). Settings, "Update CoastPlay now" is the whole update ([CoastPlayUpdateNow]); it only asks for a
 * check when this CoastPlay is too old for that.
 *
 *   contentResolver.call(Uri.parse("content://com.coastplay.nova"), "check_updates", null, null)
 *     -> status: started | recent | off, reason
 *
 * CoastPlay's provider admits only apps signed with Driftwood's release keys, rate-limits the request and only starts
 * a check: nothing is sent to it but the method name. A CoastPlay without the method answers null; one without the
 * provider throws: both are "this CoastPlay can't be asked" (it still checks when its user taps Update).
 */
object CoastPlayUpdateAsk {
    private const val TAG = "CoastPlayUpdateAsk"
    const val METHOD = "check_updates"
    /** A CoastPlay that doesn't answer within this long (it may have to start first) is given up on. */
    private const val WAIT_S = 20L

    /** Pure: CoastPlay's provider for [pkg] (its own package + ".nova"). */
    fun authority(pkg: String) = "$pkg.nova"

    /** Pure: the Updates status line for CoastPlay's answer ([status] null: no answer), or [failure] when the call threw. */
    fun statusLine(status: String?, failure: String? = null): String = when {
        failure != null -> "CoastPlay couldn't be asked to check for updates ($failure)"
        status == "started" -> "CoastPlay is checking for its update; it offers what it finds when you open it"
        status == "recent" -> "CoastPlay checked for its update a moment ago"
        status == "off" -> "This CoastPlay build doesn't update itself"
        else -> "This CoastPlay can't be asked to check; it checks when you tap Update in CoastPlay"
    }

    /**
     * Asks the installed CoastPlay [pkg] to check for its update (blocking: call it off the main thread) and returns the
     * status line. An unstable client: CoastPlay dying or being replaced never takes Driftwood with it. On a thread of
     * its own: a CoastPlay that hangs must not hold the updater's thread, or Driftwood's own updates stop.
     */
    fun ask(context: Context, pkg: String): String {
        val call = FutureTask {
            context.contentResolver.acquireUnstableContentProviderClient(Uri.parse("content://${authority(pkg)}"))
                ?.use { it.call(METHOD, null, null)?.getString("status") }
        }
        thread(name = "coastplay-ask", isDaemon = true) { call.run() }
        return line { call.get(WAIT_S, TimeUnit.SECONDS) }.also { Log.i(TAG, "$pkg: $it") }
    }

    /** [statusLine] of what [answer] gives: a status, null (no provider, no such method), or an exception. */
    internal fun line(answer: () -> String?): String = try { statusLine(answer()) }
        catch (e: Exception) { statusLine(null, ((e as? ExecutionException)?.cause ?: e).javaClass.simpleName) }
}
