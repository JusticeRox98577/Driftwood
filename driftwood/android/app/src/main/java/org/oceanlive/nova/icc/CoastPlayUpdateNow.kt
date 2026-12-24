package org.oceanlive.nova.icc

import android.content.ContentProviderClient
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import org.oceanlive.nova.update.InstallCenter
import org.oceanlive.nova.update.InstallPhase
import org.oceanlive.nova.update.installJobFor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Settings, "Update CoastPlay now" with a CoastPlay installed: the tap is the whole update. CoastPlay checks the track
 * chosen in CoastPlay, downloads its maintainer's signed build and installs it (without a question where it can, else on
 * Android's install screen); Driftwood only shows how far it is, on CoastPlay's card.
 *
 * In Park only: the install replaces CoastPlay, which ends a running CarPlay or Android Auto session (directions, music,
 * a call), and Android's install screen must never come up over the camera. Driftwood asks only in Park
 * ([org.oceanlive.nova.update.outOfPark]). For a car that drives off during the download the rule is CoastPlay's to keep:
 * its install step (state "installing" as well as "confirm") waits for Park and for the end of a session.
 *
 *   call(content://com.coastplay.nova, "update_now")     -> status: started | running | off
 *   call(content://com.coastplay.nova, "update_status")  -> state, bytes, total, version, reason
 *
 * CoastPlay is replaced by the install, so the end is read from Android: a newer version installed. A CoastPlay
 * that doesn't know the method is asked to check instead ([CoastPlayUpdateAsk]), as at Driftwood's own checks; for one
 * that doesn't know that either, Driftwood downloads the update itself, as 2.3.2 did.
 */
object CoastPlayUpdateNow {
    private const val TAG = "CoastPlayUpdateNow"
    const val METHOD = "update_now"
    const val METHOD_STATUS = "update_status"
    private const val POLL_MS = 700L
    private const val START_WAIT_S = 20L
    private const val CALL_WAIT_S = 10L
    /** While installing CoastPlay is gone for a moment; longer than this and it didn't come back. */
    const val GONE_INSTALLING_MS = 3 * 60_000L
    const val GONE_MS = 30_000L
    /** Nothing moved for this long. */
    const val STALLED_MS = 6 * 60_000L
    /** Android's install screen waits for the owner; CoastPlay gives up on it by itself before this. */
    const val STALLED_CONFIRM_MS = 15 * 60_000L

    /** The card and the Updates line for a tap outside Park. */
    const val IN_PARK = "Not now: CoastPlay updates in Park"

    private val running = AtomicBoolean(false)

    /** CoastPlay's answer to "update_status". */
    data class Answer(val state: String, val bytes: Long = 0, val total: Long = -1, val version: String = "", val reason: String = "")

    sealed class Step {
        data class Show(val phase: InstallPhase) : Step()
        /** Nothing new to show. */
        object Wait : Step()
        data class Done(val message: String) : Step()
        data class Failed(val why: String) : Step()
    }

    /** Pure: the card's phase for CoastPlay's [answer]; null for a state that isn't a running one. */
    fun phase(answer: Answer): InstallPhase? = when (answer.state) {
        "checking" -> InstallPhase.Checking
        "downloading" -> InstallPhase.Downloading(answer.bytes, answer.total)
        "verifying" -> InstallPhase.Verifying
        "installing" -> InstallPhase.Installing
        "confirm" -> InstallPhase.WaitingForYou
        else -> null
    }

    /** Follows one update from CoastPlay's answers; no Android, the clock passed in. [before]: the version installed at the tap. */
    class Follower(private val before: Long, startedAt: Long) {
        private var last: Answer? = null
        private var answeredAt = startedAt
        private var movedAt = startedAt

        /** [answer]: null when CoastPlay didn't answer. [installed]: its versionCode now (0: none). */
        fun next(answer: Answer?, installed: Long, now: Long): Step {
            if (installed > before) return Step.Done("")
            if (answer == null) {
                val installing = last?.state == "installing" || last?.state == "confirm"
                return if (now - answeredAt < (if (installing) GONE_INSTALLING_MS else GONE_MS)) Step.Wait
                else Step.Failed("CoastPlay stopped answering. Open it to see its version")
            }
            answeredAt = now
            if (answer != last) movedAt = now
            last = answer
            if (answer.state == "up_to_date") return Step.Done("Up to date")
            if (answer.state == "failed") return Step.Failed(answer.reason.trim().replaceFirstChar { it.uppercase() }.ifEmpty { "The update failed" })
            // idle: CoastPlay started again without the update
            val phase = phase(answer) ?: return Step.Failed("CoastPlay restarted before the update was installed")
            if (now - movedAt >= (if (answer.state == "confirm") STALLED_CONFIRM_MS else STALLED_MS)) return Step.Failed("The update stopped moving")
            return Step.Show(phase)
        }
    }

    internal fun answer(b: Bundle?): Answer? {
        val state = b?.getString("state") ?: return null
        return Answer(state, b.getLong("bytes", 0), b.getLong("total", -1), b.getString("version").orEmpty(), b.getString("reason").orEmpty())
    }

    /**
     * Starts the update of the installed CoastPlay [pkg] and follows it on CoastPlay's card; a second tap meanwhile does
     * nothing. Outside Park only the card says so, with Retry. [status]: the Updates line. [tooOld]: this CoastPlay can't
     * update itself, Driftwood takes over (its card too). Never blocks.
     */
    fun start(context: Context, pkg: String, status: (String) -> Unit, tooOld: () -> Unit) {
        if (!running.compareAndSet(false, true)) return
        val app = context.applicationContext
        val ref = installJobFor("coastplay")
        val retry = { start(app, pkg, status, tooOld) }
        if (org.oceanlive.nova.update.outOfPark(org.oceanlive.nova.Hub.state.value.vehicle)) {
            running.set(false)
            InstallCenter.start(ref.title, ref.kind, ref.id, retry = retry).fail(IN_PARK)
            status(IN_PARK)
            return
        }
        val job = InstallCenter.start(ref.title, ref.kind, ref.id, phase = InstallPhase.Checking, retry = retry)
        status("Asking CoastPlay to update…")
        thread(name = "coastplay-update-now", isDaemon = true) {
            // calls run on a thread of their own: a CoastPlay that hangs is given up on, never waited for
            val calls = Executors.newCachedThreadPool { r -> Thread(r, "coastplay-call").apply { isDaemon = true } }
            var client: ContentProviderClient? = null
            // unstable: CoastPlay being replaced never takes Driftwood with it. Kept open so Android keeps CoastPlay running
            fun call(method: String, waitS: Long): Bundle? = calls.submit(Callable {
                val c = client ?: app.contentResolver.acquireUnstableContentProviderClient(Uri.parse("content://${CoastPlayUpdateAsk.authority(pkg)}"))
                    ?.also { client = it }
                c?.call(method, null, null)
            }).get(waitS, TimeUnit.SECONDS)
            fun close() { runCatching { client?.release() }; client = null }
            try {
                val before = CoastPlayInstall.installedVersion(app.packageManager)
                val started = runCatching { call(METHOD, START_WAIT_S)?.getString("status") }
                    .onFailure { Log.w(TAG, "update_now: ${it.javaClass.simpleName}") }.getOrNull()
                Log.i(TAG, "$pkg: $started")
                if (started != "started" && started != "running") {
                    val asked = if (started == "off") CoastPlayUpdateAsk.Answer("off") else CoastPlayUpdateAsk.ask(app, pkg)
                    if (asked.old) { tooOld(); return@thread }
                    status(asked.line)
                    // CoastPlay looks by itself now: nothing to follow here. Anything else stays on the card for the owner to see
                    if (asked.checking) InstallCenter.dismiss(ref.id) else job.fail(asked.line)
                    return@thread
                }
                status("CoastPlay is updating")
                val follow = Follower(before, SystemClock.elapsedRealtime())
                while (true) {
                    val answer = runCatching { answer(call(METHOD_STATUS, CALL_WAIT_S)) }.onFailure { close() }.getOrNull()
                    if (!answer?.version.isNullOrEmpty()) job.detail("Version ${answer!!.version}")
                    when (val step = follow.next(answer, CoastPlayInstall.installedVersion(app.packageManager), SystemClock.elapsedRealtime())) {
                        is Step.Show -> job.phase(step.phase)
                        Step.Wait -> Unit
                        is Step.Done -> {
                            job.done(step.message)
                            status(if (step.message.isEmpty()) "CoastPlay updated" else "CoastPlay is up to date")
                            return@thread
                        }
                        is Step.Failed -> {
                            Log.w(TAG, "not updated: ${step.why}")
                            job.fail(step.why)
                            status("CoastPlay didn't update: ${step.why}")
                            return@thread
                        }
                    }
                    Thread.sleep(POLL_MS)
                }
            } catch (e: Exception) {
                Log.w(TAG, "update_now", e)
                job.fail("The update failed")
                status("CoastPlay didn't update")
            } finally {
                close()
                calls.shutdownNow()
                running.set(false)
            }
        }
    }
}
