package org.oceanlive.nova.icc

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import org.oceanlive.nova.update.InstallBoard
import org.oceanlive.nova.update.InstallCenter
import org.oceanlive.nova.update.InstallKind
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Installs other apps on the head unit: from a download link or from a file the owner picks (USB stick, Downloads).
 * Always with Android's own install screen (a PackageInstaller session; the owner taps Install), never through the
 * car's ADB. Only in Park: the car's driving lock would hide the screen, so outside Park the card waits for Park.
 *
 * Every install reports to Nova's installer (update/InstallCenter.kt): the floating card shows the download
 * with a real bar (bytes of total), then checking, "Waiting for Park" when needed, "Tap Install on Android's screen",
 * then the result. A download can be cancelled from the card; a failure offers Retry.
 * Blocking: call off the UI thread.
 */
object AppInstaller {
    /** What the installer card calls the job: [title] (null: from the link, then the APK's own label), stable [id], [kind]. */
    data class Target(val title: String? = null, val id: String? = null, val kind: InstallKind = InstallKind.OTHER,
                      val expect: Expect? = null)

    /** The list entry the owner tapped: the download must be this package, and this file when the list has its [sha256]. */
    data class Expect(val pkg: String, val sha256: String? = null)

    const val NOT_SECURE = "Download failed: the link isn't secure (only https links are used)"
    const val WRONG_FILE = "Not installed: the download isn't the file the list promises. Refresh the list and try again."

    /** Pure: only https is downloaded, the first link and every redirect. */
    fun secure(link: String): Boolean =
        runCatching { URL(link.trim()).let { it.protocol.equals("https", ignoreCase = true) && it.host.isNotEmpty() } }.getOrDefault(false)

    /** Pure: why a download isn't what the owner tapped ([pkg], [sha256]: read from the file), or null when it is. */
    fun mismatch(expect: Expect?, pkg: String?, sha256: String): String? = when {
        expect == null -> null
        !expect.sha256.isNullOrBlank() && !expect.sha256.trim().equals(sha256, ignoreCase = true) -> WRONG_FILE
        pkg != expect.pkg -> "Not installed: the download is ${pkg ?: "not a readable app"}, not ${expect.pkg}"
        else -> null
    }

    /**
     * Where an APK waits for Park and Android's installer: Driftwood's own storage, so no other app can swap the file
     * after it was checked (not backed up, and not emptied by Android when space is short).
     */
    private fun staging(context: Context): File = File(context.noBackupFilesDir, "install").apply { mkdirs() }

    /** Staging files in use by this process; anything else in the folder is left over from a stopped install. */
    private val staged = java.util.Collections.synchronizedSet(HashSet<String>())
    private val stagedSeq = java.util.concurrent.atomic.AtomicLong()

    /** One staging file per run, so two installs (or a cancelled one still ending) never write the same file. */
    private fun stagingFile(context: Context): File = synchronized(staged) {
        val d = staging(context)
        d.listFiles()?.forEach { if (it.path !in staged) it.delete() }
        // where older builds kept them (shared storage)
        runCatching { context.getExternalFilesDir(null)?.let { File(it, "install").deleteRecursively() } }
        File(d, "dl-${System.currentTimeMillis()}-${stagedSeq.incrementAndGet()}.apk").also { staged += it.path }
    }

    private fun drop(f: File) { f.delete(); staged -= f.path }

    /** The downloads running now, by job id, with their cancel flags. */
    private val running = HashMap<String, AtomicBoolean>()

    /** Takes [id] for a new download; false when one is already running under it (and wasn't cancelled). */
    internal fun claim(id: String, cancelled: AtomicBoolean): Boolean = synchronized(running) {
        if (running[id]?.get() == false) false else { running[id] = cancelled; true }
    }
    internal fun release(id: String, cancelled: AtomicBoolean) { synchronized(running) { if (running[id] === cancelled) running.remove(id) } }

    /** Downloads [url] (following redirects) and installs it. Returns a status line. */
    fun fromUrl(context: Context, url: String, progress: (String) -> Unit): String = fromUrl(context, url, Target(), progress)

    /** Downloads [url] and installs it, reporting to InstallCenter as [target]. Returns a status line. */
    fun fromUrl(context: Context, url: String, target: Target, progress: (String) -> Unit): String {
        val app = context.applicationContext
        val id = target.id ?: "install:${url.trim()}"
        val title = target.title ?: titleFromUrl(url)
        val cancelled = AtomicBoolean()
        // tapped again while it downloads (the screen was left and opened again): the card already follows the first one
        if (!claim(id, cancelled)) return "Already downloading $title"
        val retry = { thread(isDaemon = true, name = "nova-install") { fromUrl(app, url, target.copy(id = id)) {} }; Unit }
        val job = InstallCenter.start(title, target.kind, id = id, retry = retry, cancel = { cancelled.set(true) })
        val f = stagingFile(app)
        val sha = java.security.MessageDigest.getInstance("SHA-256")
        return try {
            var link = url.trim()
            repeat(6) {
                if (!secure(link)) { android.util.Log.i("AppInstaller", "refused a link that isn't https"); return failed(job, NOT_SECURE) }
                val c = URL(link).openConnection() as HttpURLConnection
                c.instanceFollowRedirects = false
                c.connectTimeout = 20_000; c.readTimeout = 60_000
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 8.1.0) Nova")
                val code = c.responseCode
                if (code in 300..399) { link = URL(URL(link), c.getHeaderField("Location")).toString(); c.disconnect(); return@repeat }
                if (code != 200) return failed(job, "Download failed: HTTP $code")
                val total = c.contentLengthLong
                job.downloading(0, total)
                c.inputStream.use { inp -> f.outputStream().use { out ->
                    val buf = ByteArray(256 * 1024); var n: Int; var got = 0L; var shown = 0L
                    while (inp.read(buf).also { n = it } > 0) {
                        if (cancelled.get()) break
                        out.write(buf, 0, n); sha.update(buf, 0, n); got += n
                        job.downloading(got, total)
                        if (got - shown > 2_000_000) { shown = got; progress("Downloading… ${got / 1_000_000} MB" + if (total > 0) " of ${total / 1_000_000} MB" else "") }
                    }
                } }
                if (cancelled.get()) return "Cancelled"
                release(id, cancelled)
                return install(app, f, job, title, target.kind, retry, cancelled, progress, target.expect,
                    sha.digest().joinToString("") { "%02x".format(it) })
            }
            failed(job, "Download failed: too many redirects")
        } catch (e: Exception) {
            if (cancelled.get()) "Cancelled" else failed(job, "Download failed: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            release(id, cancelled)
            drop(f)                                      // refused, cancelled, failed, or the install session has its own copy
        }
    }

    /** Copies the picked file and installs it. */
    fun fromUri(context: Context, uri: Uri, progress: (String) -> Unit): String {
        val app = context.applicationContext
        val id = "file:$uri"
        val title = ApkFile.displayName(app, uri)?.removeSuffix(".apk") ?: "App from file"
        val cancelled = AtomicBoolean()
        val job = InstallCenter.start(title, InstallKind.FROM_FILE, id = id, detail = "Copying the file", cancel = { cancelled.set(true) })
        val f = stagingFile(app)
        progress("Copying…")
        val total = ApkFile.size(app, uri)
        val copied = runCatching {
            ApkFile.copy(app, uri, f, cancelled) { b -> job.downloading(b, total) }
        }.getOrElse { drop(f); return if (cancelled.get()) "Cancelled" else failed(job, "Can't read that file") }
        if (!copied) { drop(f); return "Cancelled" }
        job.detail(null)
        return try { install(app, f, job, title, InstallKind.FROM_FILE, null, cancelled, progress) } finally { drop(f) }
    }

    private fun failed(job: InstallBoard.Handle, text: String): String { job.fail(text); return text }

    /** Checks and installs [f] (the caller deletes it afterwards); [expect] and [sha256]: see [mismatch]. */
    private fun install(
        context: Context, f: File, first: InstallBoard.Handle, title: String, kind: InstallKind,
        retry: (() -> Unit)?, cancelled: AtomicBoolean, progress: (String) -> Unit, expect: Expect? = null, sha256: String = "",
    ): String {
        first.verifying()                                // (the card's Cancel goes away here)
        // a Cancel tapped just before that still counts: nothing is installed
        if (cancelled.get()) return "Cancelled"
        val head = f.inputStream().use { val b = ByteArray(2); it.read(b); b }
        if (head[0] != 'P'.code.toByte() || head[1] != 'K'.code.toByte()) {
            return failed(first, "That isn't an APK (a web page or a bundle?). Pick the APK download, not the page or the BUNDLE.")
        }
        // The APK's own name and package; past this point the install can't be cancelled from the card.
        val archive = runCatching { context.packageManager.getPackageArchiveInfo(f.path, 0) }.getOrNull()
        val pkg = archive?.packageName
        mismatch(expect, pkg, sha256)?.let { return failed(first, it) }
        val label = archive?.applicationInfo?.let { a ->
            a.sourceDir = f.path; a.publicSourceDir = f.path
            runCatching { a.loadLabel(context.packageManager).toString() }.getOrNull()
        }?.takeIf { it.isNotBlank() && it != pkg } ?: title
        if (cancelled.get()) return "Cancelled"
        val job = InstallCenter.start(label, kind, id = first.id, retry = retry,
            phase = org.oceanlive.nova.update.InstallPhase.Installing)
        // Android's install screen only shows in Park (the driving lock hides it): wait for Park first
        when (waitForPark(job, progress)) {
            true -> Unit
            false -> return failed(job, "Not installed: the car wasn't put in Park" + if (retry != null) ". Tap Retry in Park" else "")
            null -> return "Cancelled"
        }
        job.installing()
        progress("Installing ${f.length() / 1_000_000} MB…")
        val since = System.currentTimeMillis()
        return runCatching {
            org.oceanlive.nova.update.Updater.installWithAndroid(context, f, pkg, jobId = job.id)   // InstallResult reports to the same card
            job.waitingForYou()
            // without the package nothing can be watched: InstallResult (by the card's id) finishes it, or the ✕ hides it
            if (pkg != null) followAndroid(context, pkg, job, since)
            "Android's installer is opening: tap Install"
        }.getOrElse {
            android.util.Log.i("AppInstaller", "not installed: ${it.message}")
            failed(job, "Not installed: Android's installer didn't open (${it.message ?: it.javaClass.simpleName})")
        }
    }

    /** How long an install waits for Park before giving up (Retry starts it again). */
    const val PARK_WAIT_MS = 30 * 60_000L

    /**
     * Pure: whether Android's install screen may open with the car in [gear] at [speedCentiKmh]: unless the car is
     * known to be driving (a known gear other than P, or a speed above 0; the car's driving lock covers the screen
     * then). An unknown gear (no car data: a box away from the car, or a gear that never reads, as on this ICC) is
     * fine, since the owner who started it taps Install.
     */
    fun mayOpenInstaller(gear: org.oceanlive.nova.link.Gear?, speedCentiKmh: Int? = null): Boolean =
        !org.oceanlive.nova.car.Driving.knownDriving(gear, speedCentiKmh)

    /**
     * Waits (the card says "Waiting for Park") until [mayOpenInstaller]: true then, false when it timed out, null when
     * the card was dismissed or restarted.
     */
    private fun waitForPark(job: InstallBoard.Handle, progress: (String) -> Unit): Boolean? {
        fun ok() = org.oceanlive.nova.Hub.state.value.vehicle.let { mayOpenInstaller(it?.gear, it?.speedCentiKmh) }
        if (ok()) return true
        val run = InstallCenter.job(job.id)?.run
        job.waitingForPark("Put the car in Park, then tap Install on Android's screen")
        progress("Waiting for Park…")
        val end = System.currentTimeMillis() + PARK_WAIT_MS
        while (System.currentTimeMillis() < end) {
            Thread.sleep(2_000)
            val j = InstallCenter.job(job.id)
            if (j == null || j.run != run) return null              // dismissed or restarted
            if (ok()) return true
        }
        return false
    }

    // ---- Following Android's install screen -------------------------------------------------------------------

    /** What watching Android's install screen has seen so far. */
    enum class Follow { WAIT, DONE, NOT_INSTALLED, TIMED_OUT }

    /** How long the session may be gone before "not installed" (the package broadcast can lag a little). */
    const val GONE_GRACE_MS = 3_000L
    /** An install screen left open (Home on 8.1 keeps it) is given up on after this. */
    const val FOLLOW_TIMEOUT_MS = 20 * 60_000L

    /**
     * Pure: the outcome from one look. [updatedAt]: the package's lastUpdateTime (null: not installed); [since]: when
     * the APK was handed to Android; [sessionOpen]: Nova still has an install session for it; [goneForMs]: how long
     * it has had none; [elapsedMs]: since the hand-off.
     */
    fun follow(updatedAt: Long?, since: Long, sessionOpen: Boolean, goneForMs: Long, elapsedMs: Long): Follow = when {
        updatedAt != null && updatedAt >= since -> Follow.DONE
        !sessionOpen && goneForMs >= GONE_GRACE_MS -> Follow.NOT_INSTALLED
        elapsedMs >= FOLLOW_TIMEOUT_MS -> Follow.TIMED_OUT
        else -> Follow.WAIT
    }

    /**
     * Watches [pkg] after it was handed to Android's install screen at [since] and finishes [job]: Done once the package
     * is (re)installed, Failed when the screen was cancelled or Android refused it. Stops when the card is dismissed or
     * restarted. Runs on its own thread; returns at once.
     */
    fun followAndroid(context: Context, pkg: String, job: InstallBoard.Handle, since: Long) {
        val app = context.applicationContext
        val run = InstallCenter.job(job.id)?.run ?: return
        thread(isDaemon = true, name = "nova-install-follow") {
            var goneAt = -1L
            var shownAt = since
            while (true) {
                Thread.sleep(1_000)
                val now = System.currentTimeMillis()
                val j = InstallCenter.job(job.id)
                if (j == null || j.run != run || j.phase.finished) return@thread
                // held for the owner's tap (another app was in front, update/NovaFront): the screen isn't open yet,
                // so its time limit starts only once it is
                if (j.phase == org.oceanlive.nova.update.InstallPhase.ReadyToInstall) { shownAt = now; goneAt = -1L; continue }
                val updated = try { app.packageManager.getPackageInfo(pkg, 0).lastUpdateTime } catch (_: PackageManager.NameNotFoundException) { null }
                val open = runCatching { app.packageManager.packageInstaller.mySessions.any { it.appPackageName == pkg } }.getOrDefault(true)
                if (open) goneAt = -1L else if (goneAt < 0) goneAt = now
                when (follow(updated, since, open, if (goneAt < 0) 0 else now - goneAt, now - shownAt)) {
                    Follow.WAIT -> Unit
                    Follow.DONE -> { job.done(); return@thread }
                    Follow.NOT_INSTALLED -> { job.fail("Not installed: cancelled, or Android refused it"); return@thread }
                    Follow.TIMED_OUT -> { job.fail("Android's install screen wasn't finished"); return@thread }
                }
            }
        }
    }

    /** Pure: a name for the card before the APK's own label is known: "f-droid-1.2.apk?x" -> "f droid 1.2". */
    fun titleFromUrl(url: String): String {
        val path = url.trim().substringBefore('?').substringBefore('#').let { u ->
            if ("://" in u) u.substringAfter("://").substringAfter('/', "") else u
        }
        val last = path.trimEnd('/').substringAfterLast('/')
        val name = runCatching { java.net.URLDecoder.decode(last, "UTF-8") }.getOrDefault(last)
            .removeSuffix(".apk").replace('_', ' ').replace('-', ' ').trim()
        return name.ifEmpty { "App" }
    }
}
