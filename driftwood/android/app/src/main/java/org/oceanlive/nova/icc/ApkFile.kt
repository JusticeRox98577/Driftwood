package org.oceanlive.nova.icc

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import org.oceanlive.nova.update.InstallCenter
import org.oceanlive.nova.update.InstallKind
import org.oceanlive.nova.update.InstallPhase
import org.oceanlive.nova.update.Updater
import java.io.File
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * "Install from file" in the Store: an APK (or a split-app bundle: .apks, .xapk, .apkm, see ApkBundle) the owner has on a USB stick or in Downloads. The file is picked
 * with Android's document picker, copied into the app's cache, read with PackageManager, shown to the owner,
 * and installed through Android's own install screen (Updater.installWithAndroid), only in Park — never through the
 * car's ADB. Each step shows on Nova's installer card
 * (update/InstallCenter.kt): copying (with a bar), checking, "Tap Install on Android's screen", then the result.
 */
object ApkFile {
    /** What the picker offers: APKs first; any file as a fallback (USB sticks often report APKs as a plain file). */
    val PICK_TYPES = arrayOf("application/vnd.android.package-archive", "*/*")

    /** Pure: the card's title for a picked file ("Prime Video.apks" -> "Prime Video"). */
    fun titleOf(name: String?): String =
        name?.replace(Regex("""\.(apk|apks|xapk|apkm)$""", RegexOption.IGNORE_CASE), "")?.takeIf { it.isNotBlank() } ?: "App from file"

    data class Info(val pkg: String, val label: String, val versionName: String?, val versionCode: Long, val size: Long)

    enum class Kind { NEW, UPDATE, SAME, OLDER }

    /** Pure: what installing [newCode] means next to the installed version ([installedCode] null: not installed). */
    fun kind(installedCode: Long?, newCode: Long): Kind = when {
        installedCode == null -> Kind.NEW
        newCode > installedCode -> Kind.UPDATE
        newCode == installedCode -> Kind.SAME
        else -> Kind.OLDER
    }

    /** Pure: a file size for people ("12.3 MB", "850 KB"). */
    fun sizeText(bytes: Long): String = when {
        bytes >= 1_000_000_000 -> String.format(Locale.US, "%.1f GB", bytes / 1e9)
        bytes >= 1_000_000 -> String.format(Locale.US, "%.1f MB", bytes / 1e6)
        bytes >= 1_000 -> "${bytes / 1_000} KB"
        else -> "$bytes B"
    }

    /** Pure: the version as people read it: "2.4.1 (241)", or just the code when the APK names no version. */
    fun versionText(name: String?, code: Long): String =
        if (name.isNullOrBlank()) "build $code" else "${name.trim()} ($code)"

    /** Pure: the label to show; the package name when the APK has no label of its own. */
    fun labelText(label: CharSequence?, pkg: String): String =
        label?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != pkg } ?: pkg

    /** Pure: the confirmation line under the app's name ([parts]: a bundle's splits picked for the car). */
    fun summary(info: Info, installedCode: Long?, installedName: String?, parts: String? = null): String {
        val base = "Version ${versionText(info.versionName, info.versionCode)} · ${sizeText(info.size)}" +
            (parts?.let { if (it.isEmpty()) "\nApp bundle: base only" else "\nApp bundle: base + $it" } ?: "")
        val what = when (kind(installedCode, info.versionCode)) {
            Kind.NEW -> "New install."
            Kind.UPDATE -> "Updates the installed ${versionText(installedName, installedCode!!)}."
            Kind.SAME -> "Same version as installed: reinstalls it."
            Kind.OLDER -> "Older than the installed ${versionText(installedName, installedCode!!)}: Android will likely refuse it."
        }
        return "$base\n$what"
    }

    /** Pure: the button text on the confirmation. */
    fun actionText(kind: Kind): String = when (kind) {
        Kind.NEW -> "Install"
        Kind.UPDATE -> "Update"
        Kind.SAME -> "Reinstall"
        Kind.OLDER -> "Try anyway"
    }

    /** Pure: whether the first bytes are a ZIP header ("PK\3\4"); every APK is a ZIP. */
    fun looksLikeZip(head: ByteArray): Boolean =
        head.size >= 4 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() && head[2] == 3.toByte() && head[3] == 4.toByte()

    const val NOT_APK = "That file isn't an Android app (APK)."
    const val UNREADABLE = "Couldn't read the app in that file. It may be damaged, incomplete, or not an APK."

    /** The cache copy's folder; emptied before each pick so an interrupted install leaves nothing behind for long. */
    private fun dir(context: Context) = File(context.cacheDir, "install-from-file")

    /** Pure: the message for a picked file that isn't a zip: an encrypted .apkm gets its own. */
    fun notZipMessage(name: String?): String = if (ApkBundle.bundleExt(name) == "apkm") ApkBundle.APKM_ENCRYPTED else NOT_APK

    /**
     * Copies the picked document into cache, reporting bytes copied. Fails with a clear message for a file that isn't
     * a ZIP (an APK or a bundle).
     */
    fun copyToCache(context: Context, uri: Uri, name: String? = null, cancelled: AtomicBoolean = AtomicBoolean(),
                    progress: (Long) -> Unit = {}): Result<File> = runCatching {
        val d = dir(context)
        d.deleteRecursively(); d.mkdirs()
        val f = File(d, "picked.bin")
        if (!copy(context, uri, f, cancelled, progress)) { f.delete(); throw CancellationException(CANCELLED) }
        val head = ByteArray(4)
        val n = f.inputStream().use { it.read(head) }
        if (n < 4 || !looksLikeZip(head)) { f.delete(); throw IllegalArgumentException(notZipMessage(name)) }
        f
    }.onFailure { dir(context).deleteRecursively() }     // a stick pulled out, no space left: no partial copy stays

    /** What a picked zip holds: one APK, or a bundle of APKs (and OBB data). */
    data class Unpacked(val files: List<File>, val parts: String?, val note: String?)

    /**
     * Turns the picked zip [f] into the APK(s) to install. An APK (it has a manifest) is used as it is. A bundle's APKs
     * are unpacked next to it, read (manifest, signer), and narrowed to what fits the car (ApkBundle.choose); parts
     * that don't belong together are refused. [f] itself is deleted once unpacked. Blocking.
     */
    fun unpack(context: Context, f: File, name: String?, cancelled: AtomicBoolean = AtomicBoolean()): Result<Unpacked> = runCatching {
        val entries = java.util.zip.ZipFile(f).use { z -> z.entries().asSequence().map { it.name }.toList() }
        if ("AndroidManifest.xml" in entries) {
            val apk = File(f.parentFile, "picked.apk")
            if (!f.renameTo(apk)) throw IllegalStateException("couldn't keep the copy")
            return@runCatching Unpacked(listOf(apk), null, null)
        }
        val apks = entries.filter(ApkBundle::isApkEntry)
        if (apks.isEmpty()) { f.delete(); throw IllegalArgumentException(notZipMessage(name)) }
        val out = ArrayList<Pair<File, ApkBundle.Part>>()
        try {
            java.util.zip.ZipFile(f).use { z ->
                apks.forEachIndexed { i, e ->
                    if (cancelled.get()) throw CancellationException(CANCELLED)
                    val pf = File(f.parentFile, "part$i.apk")
                    z.getInputStream(z.getEntry(e)).use { inp -> pf.outputStream().use { inp.copyTo(it, 256 * 1024) } }
                    val m = ApkBundle.manifestOf(pf) ?: throw IllegalArgumentException("The part ${e.substringAfterLast('/')} in that bundle isn't a readable APK.")
                    out += pf to ApkBundle.Part(e, m, ApkBundle.signersOf(pf), pf.length())
                }
            }
            f.delete()
            val choice = ApkBundle.choose(out.map { it.second }, deviceAbis(), deviceDpi(context), deviceLanguages(context)).getOrThrow()
            ApkBundle.mismatch(choice)?.let { throw IllegalArgumentException(it) }
            val keep = choice.install.map { p -> out.first { it.second === p }.first }
            out.map { it.first }.filter { it !in keep }.forEach { it.delete() }
            Unpacked(keep, choice.splitText, if (entries.any(ApkBundle::isObbEntry)) ApkBundle.OBB_NOTE else null)
        } catch (e: Throwable) {
            f.delete(); out.forEach { it.first.delete() }
            throw e
        }
    }.onFailure { f.parentFile?.deleteRecursively() }   // also the part being written when it failed

    /** This device's ABIs, best first (the car: x86_64, x86). */
    private fun deviceAbis(): List<String> = Build.SUPPORTED_ABIS?.toList()?.takeIf { it.isNotEmpty() } ?: ApkBundle.CAR_ABIS

    private fun deviceDpi(context: Context): Int = context.resources.displayMetrics.densityDpi.takeIf { it > 0 } ?: ApkBundle.FALLBACK_DPI

    /** The device's languages ("en", ...), from its locale list. */
    private fun deviceLanguages(context: Context): Set<String> {
        val l = context.resources.configuration.locales
        return ((0 until l.size()).map { l[it].language } + Locale.getDefault().language).filter { it.isNotEmpty() }.toSet()
    }

    /** Copies [uri] into [to], calling [progress] with the bytes so far. False when [cancelled] stopped it. */
    fun copy(context: Context, uri: Uri, to: File, cancelled: AtomicBoolean, progress: (Long) -> Unit): Boolean {
        val input = context.contentResolver.openInputStream(uri) ?: error("Couldn't open that file.")
        input.use { inp -> to.outputStream().use { out ->
            val buf = ByteArray(256 * 1024); var n: Int; var got = 0L
            while (inp.read(buf).also { n = it } > 0) {
                if (cancelled.get()) return false
                out.write(buf, 0, n); got += n
                progress(got)
            }
        } }
        return true
    }

    /** The picked document's size in bytes, or -1 when the provider doesn't say. */
    fun size(context: Context, uri: Uri): Long = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    }.getOrNull()?.takeIf { it > 0 } ?: -1L

    /** The picked document's own name, for messages ("app.apk"); null when the provider doesn't say. */
    fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    /** Reads the package name, label and version from the APK in [f]. */
    fun read(context: Context, f: File): Result<Info> = runCatching {
        val pm = context.packageManager
        val pi: PackageInfo = pm.getPackageArchiveInfo(f.path, 0) ?: throw IllegalArgumentException(UNREADABLE)
        val app = pi.applicationInfo
        val label = app?.let { a ->
            a.sourceDir = f.path; a.publicSourceDir = f.path     // so the label resources load from the archive
            runCatching { a.loadLabel(pm) }.getOrNull()
        }
        Info(pi.packageName, labelText(label, pi.packageName), pi.versionName, code(pi), f.length())
    }

    /** The installed version of [pkg] (code, name), or null when it isn't installed. */
    fun installed(context: Context, pkg: String): Pair<Long, String?>? = try {
        val pi = context.packageManager.getPackageInfo(pkg, 0)
        code(pi) to pi.versionName
    } catch (_: PackageManager.NameNotFoundException) { null }

    @Suppress("DEPRECATION")
    private fun code(pi: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()

    /**
     * An app picked from a file, copied into cache and read, waiting for the owner to confirm. [files]: the APK, or a
     * bundle's base first and then the splits picked for the car ([parts] names them, [note] says what was left out).
     */
    data class Picked(val files: List<File>, val info: Info, val installed: Pair<Long, String?>?, val fileName: String?,
                      val parts: String? = null, val note: String? = null)

    /** The installer card's id while a picked file is copied and read (before its package is known). */
    const val PICK_JOB = "file:picking"
    const val CANCELLED = "Cancelled"

    /** Pure: the installer card's id for installing [pkg] from a file. */
    fun jobId(pkg: String) = "file:$pkg"

    /**
     * Copies and reads the picked [uri] with a card on Nova's installer (copying with a bar, then checking). Blocking.
     * On success the card is removed (the Store's confirmation takes over); a failure stays on the card. A cancel from
     * the card fails the result with [CANCELLED].
     */
    fun load(context: Context, uri: Uri): Result<Picked> {
        val name = displayName(context, uri)
        val cancelled = AtomicBoolean()
        val title = titleOf(name)
        val job = InstallCenter.start(title, InstallKind.FROM_FILE, id = PICK_JOB,
            detail = "Copying the file", cancel = { cancelled.set(true) })
        val total = size(context, uri)
        job.downloading(0, total)
        val r = copyToCache(context, uri, name, cancelled) { b -> job.downloading(b, total) }.mapCatching { f ->
            if (cancelled.get()) { discard(f); throw CancellationException(CANCELLED) }
            InstallCenter.start(title, InstallKind.FROM_FILE, id = PICK_JOB,
                detail = "Checking the app", phase = InstallPhase.Verifying)
            val u = unpack(context, f, name, cancelled).getOrThrow()
            val info = read(context, u.files[0]).onFailure { discard(u.files) }.getOrThrow()
                .let { it.copy(size = u.files.sumOf { p -> p.length() }) }
            Picked(u.files, info, installed(context, info.pkg), name, u.parts, u.note)
        }
        r.onSuccess { InstallCenter.dismiss(PICK_JOB) }
            .onFailure { e ->
                if (e is CancellationException) InstallCenter.dismiss(PICK_JOB)
                else job.fail(e.message?.takeIf { e is IllegalArgumentException } ?: "Couldn't use that file: ${e.message}")
            }
        return r
    }

    /**
     * Hands [files] (one APK, or a bundle's base and splits, in one session) to Android's install screen (the owner confirms there), then deletes the cache copy: the install
     * session holds its own copy once installWithAndroid returns. The installer card follows it: opening Android's
     * installer, "Tap Install on Android's screen", then installed, or not installed when the screen was cancelled.
     */
    fun install(context: Context, files: List<File>, info: Info): Result<Unit> {
        val job = InstallCenter.start(info.label, InstallKind.FROM_FILE, id = jobId(info.pkg),
            detail = "Opening Android's installer…")
        val since = System.currentTimeMillis()
        return runCatching { Updater.installWithAndroid(context, files, info.pkg, jobId = job.id) }.also { discard(files) }
            .onSuccess {
                job.detail("Version ${versionText(info.versionName, info.versionCode)} · ${sizeText(info.size)}")
                job.waitingForYou()
                AppInstaller.followAndroid(context, info.pkg, job, since)
            }
            .onFailure { job.fail("Couldn't start the install: ${it.message}") }
    }

    /** Deletes the cache copy (a refused file, a cancelled confirmation, or after the install session has it). */
    fun discard(f: File?) { runCatching { f?.delete() } }
    fun discard(files: List<File>?) { files?.forEach { discard(it) } }
}
