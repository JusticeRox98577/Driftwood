package org.oceanlive.nova.update

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Nova's one installer: every download and install (Nova itself, CoastPlay, Store apps, Install from file, the box
 * firmware, Android OTA) reports here, and the floating progress card (ui/InstallProgress.kt) shows it on every tab,
 * in the driving overlay too, and in Settings. It only shows progress: installs still go through Android's own
 * install screen (or the existing deliberate paths), Park rules stay where they are.
 *
 * HOW A CALLER USES IT (any thread; every call is thread-safe and cheap):
 *
 *     // 1. Start a job. Pass a stable id ("nova", "coastplay", "store:<package>", "firmware") so a re-check or a
 *     //    retry reuses the same card instead of stacking a new one. Without an id a fresh one is made.
 *     val job = InstallCenter.start("CoastPlay", InstallKind.COAST_PLAY, id = "coastplay",
 *                                   cancel = { call.cancel() })          // optional: shows a Cancel button
 *
 *     // 2. Report bytes while downloading (total = -1 when the size is unknown: the bar goes indeterminate).
 *     //    Calls closer than 150 ms apart are dropped, so reporting every buffer is fine.
 *     job.downloading(bytesSoFar, totalBytes)
 *
 *     // 3. Change phase as the install moves on.
 *     job.verifying()                                  // checking the hash/signature
 *     job.waitingForPark("Nova installs when parked")  // a Park-only rule is holding it
 *     job.waitingForYou()                              // Android's install screen is open: "Tap Install"
 *     job.installing()
 *
 *     // 4. Finish or fail. Done clears itself after 8 s; Failed stays until the owner dismisses it or taps Retry.
 *     job.done("Updated to 0.1.42")                    // "" -> "Updated ✓" / "Installed ✓"
 *     job.fail("No connection", retry = { checkAgain() })
 *
 * The same calls exist on the object by id (InstallCenter.progress(id, b, t), .phase(id, p), .done(id, m),
 * .fail(id, m, retry), .dismiss(id), .cancel(id), .retry(id)), for code that keeps only the id. Calls for an id
 * that isn't there (dismissed, cleared) are ignored, and phase changes after Done/Failed are ignored until the
 * job is started again. Retry: the failed card turns back into "Waiting to start" in place (no flash) and the action
 * runs, which normally calls start() again with the same id. Cancel: the UI removes the card and runs the cancel
 * action (only offered when given, and only while Queued, Checking or Downloading: once the download is checked the
 * install can't be stopped, so the Cancel goes away). Every card can be hidden (dismiss) at any time; hiding only
 * removes the card, the work goes on and later calls for the gone id are ignored.
 *
 * Readers collect [InstallCenter.jobs]; the text for the card comes from the pure helpers in [InstallText].
 */
enum class InstallKind { NOVA_APP, COAST_PLAY, STORE_APP, FROM_FILE, FIRMWARE, ANDROID_OTA, OTHER }

/** Where a job is. [finished] ones are Done or Failed. */
sealed class InstallPhase {
    object Queued : InstallPhase() { override fun toString() = "Queued" }
    /** Asking the update server whether there's something new ("Check for updates now", Retry). */
    object Checking : InstallPhase() { override fun toString() = "Checking" }
    /** [total] is -1 when the size isn't known. */
    data class Downloading(val bytes: Long, val total: Long = -1) : InstallPhase()
    object Verifying : InstallPhase() { override fun toString() = "Verifying" }
    /** A Park-only rule is holding the install; [reason] is shown under the title when given. */
    data class WaitingForPark(val reason: String = "") : InstallPhase()
    /** Android's install screen is open and needs the owner's tap. */
    object WaitingForYou : InstallPhase() { override fun toString() = "WaitingForYou" }
    /**
     * Downloaded and allowed to install, but another app is in front: an automatic install never opens Android's
     * install screen over another app. The card's Install button (the job's retry action) opens it at once.
     */
    object ReadyToInstall : InstallPhase() { override fun toString() = "ReadyToInstall" }
    object Installing : InstallPhase() { override fun toString() = "Installing" }
    data class Done(val message: String = "") : InstallPhase()
    data class Failed(val message: String) : InstallPhase()

    val finished: Boolean get() = this is Done || this is Failed
    /** Whether a Cancel still means something here (before the download is checked). */
    val cancellable: Boolean get() = this == Queued || this == Checking || this is Downloading
}

/** One download/install as the card shows it. [bytesPerSecond] is a smoothed download speed (0 = not known yet). */
data class InstallJob(
    val id: String,
    val title: String,
    val kind: InstallKind,
    val phase: InstallPhase = InstallPhase.Queued,
    val startedAt: Long,
    val updatedAt: Long,
    /** An optional second line (a version, "from USB"), replaced by WaitingForPark's reason while waiting. */
    val detail: String? = null,
    val bytesPerSecond: Double = 0.0,
    val retry: (() -> Unit)? = null,
    val cancel: (() -> Unit)? = null,
    internal val sampleAt: Long = 0,
    internal val sampleBytes: Long = 0,
    /** Which start() made this card (a restart with the same id gets a new one), so a late Cancel/Retry/follow of an
     *  older run never touches a newer one. */
    val run: Long = 0,
)

/**
 * The job list and its rules, with the clock and the timer passed in (tests drive both). [InstallCenter] is the
 * process-wide one.
 */
open class InstallBoard(
    private val clock: () -> Long,
    private val schedule: (delayMs: Long, block: () -> Unit) -> Unit,
) {
    private val state = MutableStateFlow<List<InstallJob>>(emptyList())
    private val seq = AtomicLong()

    /** All jobs, oldest first. */
    val jobs: StateFlow<List<InstallJob>> = state.asStateFlow()

    /** The handle a caller keeps; see the top of this file. */
    class Handle internal constructor(val id: String, private val board: InstallBoard) {
        fun downloading(bytes: Long, total: Long = -1) = board.progress(id, bytes, total)
        fun verifying() = board.phase(id, InstallPhase.Verifying)
        fun waitingForPark(reason: String = "") = board.phase(id, InstallPhase.WaitingForPark(reason))
        fun waitingForYou() = board.waitingForYou(id)
        fun installing() = board.phase(id, InstallPhase.Installing)
        fun phase(phase: InstallPhase) = board.phase(id, phase)
        fun detail(text: String?) = board.detail(id, text)
        fun done(message: String = "") = board.done(id, message)
        fun fail(message: String, retry: (() -> Unit)? = null) = board.fail(id, message, retry)
    }

    /**
     * Starts (or restarts, for an [id] already there: same place in the list, fresh state) a job. [retry] is kept
     * for a later fail() without its own; [cancel] shows a Cancel button until the job finishes.
     */
    fun start(
        title: String, kind: InstallKind, id: String? = null, detail: String? = null,
        phase: InstallPhase = InstallPhase.Queued, retry: (() -> Unit)? = null, cancel: (() -> Unit)? = null,
    ): Handle {
        val key = id ?: "job-${seq.incrementAndGet()}"
        val now = clock()
        val first = if (phase.finished) InstallPhase.Queued else phase
        val job = InstallJob(key, title, kind, first, now, now, detail,
            retry = retry, cancel = cancel?.takeIf { first.cancellable }, sampleAt = now, run = seq.incrementAndGet())
        while (true) {
            val list = state.value
            val next = if (list.any { it.id == key }) list.map { if (it.id == key) job else it } else list + job
            if (state.compareAndSet(list, next)) break
        }
        if (phase is InstallPhase.Done) done(key, phase.message) else if (phase is InstallPhase.Failed) fail(key, phase.message)
        return Handle(key, this)
    }

    /** The handle for a job that's there (to report on a job another part started), or null. */
    fun handle(id: String): Handle? = if (job(id) != null) Handle(id, this) else null

    fun job(id: String): InstallJob? = state.value.firstOrNull { it.id == id }

    /** Download progress; also moves the job into Downloading. See the throttle note at the top. */
    fun progress(id: String, bytes: Long, total: Long = -1) {
        val now = clock()
        val t = if (total > 0) total else -1L
        val b = bytes.coerceAtLeast(0)
        edit(id) { j ->
            if (j.phase.finished) return@edit null
            val prev = j.phase as? InstallPhase.Downloading
            if (prev == null) {
                return@edit j.copy(phase = InstallPhase.Downloading(b, t), updatedAt = now, bytesPerSecond = 0.0, sampleAt = now, sampleBytes = b)
            }
            if (prev.bytes == b && prev.total == t) return@edit null
            val complete = t > 0 && b >= t
            // (a clock set back in between, GPS for one, counts as due: else the bar stands still until it catches up)
            if (!complete && now - j.updatedAt in 0 until THROTTLE_MS) return@edit null
            val rate = InstallText.nextRate(j.bytesPerSecond, j.sampleBytes, j.sampleAt, b, now)
            if (rate == null) j.copy(phase = InstallPhase.Downloading(b, t), updatedAt = now)
            else j.copy(phase = InstallPhase.Downloading(b, t), updatedAt = now, bytesPerSecond = rate, sampleAt = now, sampleBytes = b)
        }
    }

    /** Moves a running job to [phase] (Done/Failed go through [done]/[fail]). [retry]: kept for a later fail(), like start()'s. */
    fun phase(id: String, phase: InstallPhase, retry: (() -> Unit)? = null) {
        when (phase) {
            is InstallPhase.Done -> return done(id, phase.message)
            is InstallPhase.Failed -> return fail(id, phase.message, retry)
            is InstallPhase.Downloading -> return progress(id, phase.bytes, phase.total)
            else -> Unit
        }
        val now = clock()
        edit(id) { j ->
            if (j.phase.finished || j.phase == phase) null
            else j.copy(phase = phase, updatedAt = now, retry = retry ?: j.retry, cancel = j.cancel?.takeIf { phase.cancellable })
        }
    }

    /**
     * The install was handed to Android: its screen comes up. Not over a card that holds that screen already
     * ([ready]: the car left Park while Android read the app), where it would take the Install button away.
     */
    fun waitingForYou(id: String) {
        val now = clock()
        edit(id) { j ->
            if (j.phase.finished || j.phase == InstallPhase.WaitingForYou || j.phase == InstallPhase.ReadyToInstall) null
            else j.copy(phase = InstallPhase.WaitingForYou, updatedAt = now, cancel = null)
        }
    }

    fun detail(id: String, text: String?) {
        edit(id) { j -> if (j.detail == text) null else j.copy(detail = text) }
    }

    /** Finished well; the card clears itself [AUTO_CLEAR_MS] later. */
    fun done(id: String, message: String = "") {
        val now = clock()
        val j = edit(id) { j -> if (j.phase.finished) null else j.copy(phase = InstallPhase.Done(message), updatedAt = now, retry = null, cancel = null) }
            ?: return
        val stamp = j.updatedAt
        schedule(AUTO_CLEAR_MS) { removeIf(id) { it.phase is InstallPhase.Done && it.updatedAt == stamp } }
    }

    /** Failed: stays until dismissed; [retry] (or the one given to start) shows a Retry button. */
    fun fail(id: String, message: String, retry: (() -> Unit)? = null) {
        val now = clock()
        edit(id) { j ->
            if (j.phase.finished) null
            else j.copy(phase = InstallPhase.Failed(message), updatedAt = now, retry = retry ?: j.retry, cancel = null)
        }
    }

    /**
     * "Update ready – tap to install": the job is held because Nova isn't in front ([InstallPhase.ReadyToInstall]);
     * [install] runs on the card's Install tap (through [retry]) and opens Android's install screen then.
     */
    fun ready(id: String, install: () -> Unit) {
        val now = clock()
        edit(id) { j ->
            if (j.phase.finished || (j.phase == InstallPhase.ReadyToInstall && j.retry === install)) null
            else j.copy(phase = InstallPhase.ReadyToInstall, updatedAt = now, retry = install, cancel = null)
        }
    }

    /** Removes the card (the owner closed it). */
    fun dismiss(id: String) = removeIf(id) { true }

    /** Removes the card and runs its cancel action, if it has one (only when the card removed is the one read). */
    fun cancel(id: String) {
        val read = job(id) ?: return
        val action = read.cancel ?: return
        if (removeIf(id) { it.run == read.run && it.cancel != null }) action()
    }

    /**
     * Runs a failed card's retry action (which normally starts the job again). The card stays where it is, back to
     * "Waiting to start" without the Retry button, so it doesn't slide out and in again.
     */
    fun retry(id: String) {
        val read = job(id) ?: return
        val action = read.retry ?: return
        val now = clock()
        val changed = edit(id) { j ->
            if (j.run != read.run || (j.phase !is InstallPhase.Failed && j.phase != InstallPhase.ReadyToInstall)) null
            else j.copy(phase = InstallPhase.Queued, updatedAt = now, retry = null, cancel = null, bytesPerSecond = 0.0)
        }
        if (changed != null) action()
    }

    /** Removes job [id] when [test] holds; true when something was removed. */
    private fun removeIf(id: String, test: (InstallJob) -> Boolean): Boolean {
        while (true) {
            val list = state.value
            val next = list.filterNot { it.id == id && test(it) }
            if (next.size == list.size) return false
            if (state.compareAndSet(list, next)) return true
        }
    }

    /** Applies [f] to job [id] atomically; null from [f] means no change. Returns the new job. */
    private fun edit(id: String, f: (InstallJob) -> InstallJob?): InstallJob? {
        while (true) {
            val list = state.value
            val i = list.indexOfFirst { it.id == id }
            if (i < 0) return null
            val next = f(list[i]) ?: return null
            val copy = list.toMutableList().also { it[i] = next }
            if (state.compareAndSet(list, copy)) return next
        }
    }

    companion object {
        const val AUTO_CLEAR_MS = 8_000L
        const val THROTTLE_MS = 150L
    }
}

/** The process-wide installer (also read by the driving overlay, which has no Activity). */
object InstallCenter : InstallBoard(System::currentTimeMillis, { delay, block -> Timer.run.schedule(block, delay, TimeUnit.MILLISECONDS) }) {
    private object Timer {
        val run: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "nova-install-center").apply { isDaemon = true }
        }
    }
}

/** The words and numbers on the progress card; pure, so they're unit-tested. */
object InstallText {
    private const val KB = 1_000.0
    private const val MB = 1_000_000.0
    private const val GB = 1_000_000_000.0

    /** 0..100, or null when the total isn't known. */
    fun percent(bytes: Long, total: Long): Int? =
        if (total <= 0) null else (bytes.coerceIn(0, total) * 100 / total).toInt()

    /** The bar's fill (0..1), or null for an indeterminate bar. */
    fun fraction(phase: InstallPhase): Float? = when (phase) {
        is InstallPhase.Downloading -> if (phase.total > 0) phase.bytes.coerceIn(0, phase.total).toFloat() / phase.total else null
        is InstallPhase.Done -> 1f
        // downloaded already: the bar stays full instead of emptying (the card hides it while waiting for Park)
        is InstallPhase.WaitingForPark, InstallPhase.WaitingForYou, InstallPhase.ReadyToInstall -> 1f
        is InstallPhase.Failed -> 0f
        else -> null   // Queued, Checking, Verifying, Installing: no numbers, the bar moves
    }

    /** "12.3 MB", "640 KB", "1.24 GB". */
    fun size(bytes: Long): String = amount(bytes, unitFor(bytes)) + " " + unitFor(bytes).name

    /** "12.3 of 20.5 MB" (both in the total's unit), or "12.3 MB" when the total isn't known. */
    fun sizeText(bytes: Long, total: Long): String {
        if (total <= 0) return size(bytes)
        val u = unitFor(total)
        return "${amount(bytes.coerceIn(0, total), u)} of ${amount(total, u)} ${u.name}"
    }

    /** "2.4 MB/s", "350 KB/s", or null while the speed isn't known. */
    fun speedText(bytesPerSecond: Double): String? = when {
        bytesPerSecond < 1 -> null
        bytesPerSecond < MB -> "${Math.round(bytesPerSecond / KB).coerceAtLeast(1)} KB/s"
        else -> String.format(Locale.US, "%.1f MB/s", bytesPerSecond / MB)
    }

    /** "12 s left", "about 3 min left", "about 1 h 5 min left", or null when it can't be told. */
    fun etaText(bytes: Long, total: Long, bytesPerSecond: Double): String? {
        if (total <= 0 || bytesPerSecond < 1 || bytes >= total) return null
        val secs = Math.ceil((total - bytes) / bytesPerSecond).toLong()
        return when {
            secs < 60 -> "$secs s left"
            secs < 3600 -> "about ${Math.round(secs / 60.0).coerceAtLeast(1)} min left"
            secs < 24 * 3600 -> {
                val m = Math.round(secs / 60.0)
                if (m % 60 == 0L) "about ${m / 60} h left" else "about ${m / 60} h ${m % 60} min left"
            }
            else -> null
        }
    }

    /** The phase in plain words, as the card shows it. */
    fun phaseLabel(phase: InstallPhase, kind: InstallKind): String = when (phase) {
        InstallPhase.Queued -> "Waiting to start"
        InstallPhase.Checking -> "Checking for updates…"
        is InstallPhase.Downloading -> "Downloading"
        InstallPhase.Verifying -> "Checking the download"
        // a wait for something else (CoastPlay to be closed, a session to end) doesn't say Park while parked
        is InstallPhase.WaitingForPark ->
            if (phase.reason.isBlank() || phase.reason.contains("park", ignoreCase = true)) "Waiting for Park" else "Waiting"
        InstallPhase.WaitingForYou -> "Tap Install on Android's screen"
        InstallPhase.ReadyToInstall -> if (kind == InstallKind.NOVA_APP || kind == InstallKind.COAST_PLAY) "Update ready – tap to install" else "Ready – tap to install"
        InstallPhase.Installing -> "Installing…"
        is InstallPhase.Done -> phase.message.ifBlank {
            if (kind == InstallKind.NOVA_APP || kind == InstallKind.FIRMWARE || kind == InstallKind.ANDROID_OTA) "Updated ✓" else "Installed ✓"
        }
        is InstallPhase.Failed -> failedText(phase.message)
    }

    /** A failure in words: the message alone when it already says so ("Download failed: …", "Couldn't …",
     *  "Not installed: …"), otherwise "Failed: " before it. */
    fun failedText(message: String): String {
        val m = message.trim().ifBlank { return "Failed: something went wrong" }
        val l = m.lowercase(Locale.US)
        val says = l.contains("fail") || listOf("not ", "couldn't", "can't", "didn't", "wasn't", "isn't", "that isn't", "cancelled")
            .any { l.startsWith(it) }
        return if (says) m.replaceFirstChar { it.uppercaseChar() } else "Failed: $m"
    }

    /** The numbers line under the bar: "12.3 of 20.5 MB · 2.1 MB/s · 4 s left"; null when there are none. */
    fun progressLine(job: InstallJob): String? {
        val d = job.phase as? InstallPhase.Downloading ?: return null
        return listOfNotNull(sizeText(d.bytes, d.total), speedText(job.bytesPerSecond), etaText(d.bytes, d.total, job.bytesPerSecond))
            .joinToString(" · ") { org.oceanlive.nova.ui.Lang.t(it) }
    }

    /**
     * The job the compact card shows first: one that needs the owner (Android's install screen, then a failure),
     * then the most recently updated running one, then a finished one.
     */
    fun headline(jobs: List<InstallJob>): InstallJob? = jobs.maxWithOrNull(compareBy<InstallJob>({ rank(it.phase) }, { it.updatedAt }))

    /** [jobs] in the order the expanded sheet lists them: [headline] first, then by the same rank. */
    fun ordered(jobs: List<InstallJob>): List<InstallJob> = jobs.sortedWith(compareByDescending<InstallJob>({ rank(it.phase) }).thenByDescending { it.updatedAt })

    private fun rank(p: InstallPhase) = when (p) {
        InstallPhase.WaitingForYou -> 4
        is InstallPhase.Failed, InstallPhase.ReadyToInstall -> 3
        is InstallPhase.Done -> 1
        else -> 2
    }

    /** The second line: the Park reason while waiting, otherwise the caller's detail. */
    fun detailLine(job: InstallJob): String? =
        (job.phase as? InstallPhase.WaitingForPark)?.reason?.takeIf { it.isNotBlank() } ?: job.detail?.takeIf { it.isNotBlank() }

    /**
     * The next smoothed speed from a new sample, or null when less than half a second has passed since the last
     * sample (keep it, measure over a longer stretch). A backwards jump (a restarted download) resets to 0.
     */
    fun nextRate(prevRate: Double, prevBytes: Long, prevAt: Long, bytes: Long, now: Long): Double? {
        val dt = now - prevAt
        if (dt < 0) return prevRate                // the clock was set back: measure again from here
        if (dt < 500) return null
        if (bytes < prevBytes) return 0.0
        val inst = (bytes - prevBytes) * 1000.0 / dt
        return if (prevRate <= 0) inst else prevRate * 0.7 + inst * 0.3
    }

    private enum class SizeUnit(val scale: Double) { KB(1_000.0), MB(1_000_000.0), GB(1_000_000_000.0) }

    private fun unitFor(bytes: Long) = when {
        bytes >= GB -> SizeUnit.GB
        bytes >= MB -> SizeUnit.MB
        else -> SizeUnit.KB
    }

    private fun amount(bytes: Long, u: SizeUnit): String = when (u) {
        SizeUnit.KB -> Math.round(bytes / u.scale).toString()
        SizeUnit.MB -> String.format(Locale.US, "%.1f", bytes / u.scale)
        SizeUnit.GB -> String.format(Locale.US, "%.2f", bytes / u.scale)
    }
}
