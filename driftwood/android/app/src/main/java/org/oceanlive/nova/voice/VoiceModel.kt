package org.oceanlive.nova.voice

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * The offline speech model (Vosk, English): never bundled, downloaded only when the driver asks for it, from a
 * configurable URL, checked with sha256, then unpacked into filesDir/voice/model. Downloads resume after a dropped
 * connection (HTTP Range) and retry a few times. All calls here block: run them on a background thread.
 */
object VoiceModel {
    /** vosk-model-small-en-us-0.15 (Apache 2.0): 41,205,931 bytes zipped, ~71 MB unpacked. */
    const val DEFAULT_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
    const val DEFAULT_SHA256 = "30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498"
    const val DEFAULT_SIZE_MB = 40
    const val DEFAULT_INSTALLED_MB = 71

    private const val PREFS = "voice"
    private const val MARKER = ".nova-ok"
    private const val ATTEMPTS = 4

    /** Where the model comes from: always an https URL with a sha256 to check the download against. */
    data class Config(val url: String, val sha256: String, val sizeMb: Int, val installedMb: Int)

    class Cancelled : IOException("Download cancelled")

    /** A failure worded for the driver (the panel and Settings show [message] as it is). */
    class Problem(message: String, cause: Throwable? = null) : IOException(message, cause)

    private val DEFAULT = Config(DEFAULT_URL, DEFAULT_SHA256, DEFAULT_SIZE_MB, DEFAULT_INSTALLED_MB)

    /** Pure: [c] may be downloaded (https, a 64-hex sha256, sane sizes). */
    fun valid(c: Config): Boolean =
        c.url.startsWith("https://", ignoreCase = true) && Regex("[0-9a-fA-F]{64}").matches(c.sha256) &&
            c.sizeMb in 1..2000 && c.installedMb in 1..4000

    /** The model to download: the one set with [setConfig] when it is valid, else the default. */
    fun config(context: Context): Config {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val url = p.getString("model_url", null)?.takeIf { it.isNotBlank() } ?: return DEFAULT
        val c = Config(url, p.getString("model_sha256", "") ?: "", p.getInt("model_size_mb", DEFAULT_SIZE_MB), p.getInt("model_installed_mb", DEFAULT_INSTALLED_MB))
        return if (valid(c)) c else DEFAULT
    }

    /**
     * Uses another model (for example a mirror, or a bigger English model). Pass null [url] to go back to the default.
     * The URL must be https and [sha256] its 64-hex checksum: an unchecked model is refused (returns false).
     */
    fun setConfig(context: Context, url: String?, sha256: String, sizeMb: Int = DEFAULT_SIZE_MB, installedMb: Int = DEFAULT_INSTALLED_MB): Boolean {
        val c = url?.trim()?.takeIf { it.isNotEmpty() }?.let { Config(it, sha256.trim().lowercase(), sizeMb, installedMb) }
        if (c != null && !valid(c)) return false
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            if (c == null) { remove("model_url"); remove("model_sha256"); remove("model_size_mb"); remove("model_installed_mb") }
            else { putString("model_url", c.url); putString("model_sha256", c.sha256); putInt("model_size_mb", c.sizeMb); putInt("model_installed_mb", c.installedMb) }
        }.apply()
        File(dir(context), "model.zip.part").delete()   // a part file from another URL must not be resumed
        return true
    }

    fun dir(context: Context) = File(context.filesDir, "voice")
    fun modelDir(context: Context) = File(dir(context), "model")
    private fun partFile(context: Context) = File(dir(context), "model.zip.part")

    /** The marker and folder last checked, so [isReady] stays cheap. */
    @Volatile private var checked: Pair<Long, Boolean>? = null

    fun isReady(context: Context): Boolean {
        val marker = File(modelDir(context), MARKER)
        val at = marker.lastModified()
        if (at == 0L) return false
        checked?.let { (t, ok) -> if (t == at) return ok }
        return intact(modelDir(context)).also { checked = at to it }
    }

    /** Whether the installed files are all there: as many bytes as when they were installed (older installs didn't note it). */
    fun intact(model: File): Boolean = runCatching {
        val marker = File(model, MARKER)
        val noted = marker.readText().trim().removePrefix("ok").trim()
        val now = sizeOf(model) - marker.length()
        if (noted.isEmpty()) now > 0 else noted.toLongOrNull() == now
    }.getOrDefault(false)

    /** Notes that the model in [model] is complete ([intact]). */
    fun mark(model: File) {
        val size = sizeOf(model)
        FileOutputStream(File(model, MARKER)).use { it.write("ok $size\n".toByteArray()); it.fd.sync() }
    }

    /** The model can't be loaded: it counts as not installed, so Settings and the panel offer the download again. */
    fun broken(context: Context) { File(modelDir(context), MARKER).delete() }

    /** Bytes already downloaded towards the next install (to show "resume"). */
    fun partialBytes(context: Context): Long = partFile(context).let { if (it.exists()) it.length() else 0L }

    /** Disk used by the installed model, in MB (0 when not installed). */
    fun installedMb(context: Context): Int = (sizeOf(modelDir(context)) / (1024 * 1024)).toInt()

    /** Removes the model and any partial download. */
    fun delete(context: Context) {
        dir(context).deleteRecursively()
    }

    /**
     * Downloads, verifies and unpacks the model. [onProgress] gets 0..100 (the unpacking is reported as 100).
     * [cancelled] is polled while downloading. Throws IOException with a message for the driver on failure; the part
     * already downloaded is kept, so the next call resumes.
     */
    fun download(context: Context, onProgress: (Int) -> Unit, cancelled: () -> Boolean = { false }) {
        val cfg = config(context)
        val dir = dir(context).apply { mkdirs() }
        val part = partFile(context)
        val needBytes = (cfg.sizeMb.toLong() * 1024 * 1024 - part.length()).coerceAtLeast(0) + cfg.installedMb.toLong() * 1024 * 1024 + 20L * 1024 * 1024
        if (dir.usableSpace in 1 until needBytes)
            throw Problem("Not enough free space: the voice model needs about ${needBytes / (1024 * 1024)} MB.")
        if (!valid(cfg)) throw Problem("The voice model's address isn't valid.")

        var lastError: IOException? = null
        for (attempt in 1..ATTEMPTS) {
            if (cancelled()) throw Cancelled()
            try { fetch(cfg, part, onProgress, cancelled); lastError = null; break }
            catch (e: Cancelled) { throw e }
            catch (e: Problem) { part.delete(); throw e }     // far too big: retrying won't help, nor resuming
            catch (e: IOException) {
                lastError = e
                if (attempt < ATTEMPTS) sleepUnlessCancelled(2000L shl (attempt - 1), cancelled)
            }
        }
        lastError?.let { throw (it as? Problem) ?: Problem("Download failed. Check the internet connection, then try again to resume.", it) }

        if (!verify(part, cfg.sha256)) {
            part.delete()
            throw Problem("The downloaded model is damaged. Try again.")
        }
        onProgress(100)
        // A part file that can't be installed must not be "resumed" (HTTP 416) forever: start over next time.
        try { install(part, dir, modelDir(context), cfg.installedMb.toLong() * 1024 * 1024 * 2) }
        catch (e: IOException) { part.delete(); throw e }
        part.delete()
    }

    private fun sleepUnlessCancelled(ms: Long, cancelled: () -> Boolean) {
        val until = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < until) { if (cancelled()) throw Cancelled(); Thread.sleep(200) }
    }

    /** One download attempt, resuming [part] when the server allows it. */
    private fun fetch(cfg: Config, part: File, onProgress: (Int) -> Unit, cancelled: () -> Boolean) {
        var offset = if (part.exists()) part.length() else 0L
        val c = URL(cfg.url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15000; c.readTimeout = 30000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "Nova")
            if (offset > 0) c.setRequestProperty("Range", "bytes=$offset-")
            val code = c.responseCode
            when {
                code == 416 && offset > 0 -> return            // already complete; the checksum decides
                code == HttpURLConnection.HTTP_PARTIAL && offset > 0 -> {}
                code == HttpURLConnection.HTTP_OK -> offset = 0  // no resume support: start over
                else -> throw IOException("HTTP $code")
            }
            val len = c.contentLengthLong
            val expected = cfg.sizeMb.toLong() * 1024 * 1024
            val total = if (len > 0) offset + len else expected
            // Never more than about the model's size: a wrong server or a captive portal must not fill the disk.
            val cap = maxCopyBytes(expected, if (len > 0) offset + len else -1)
            if (offset + len.coerceAtLeast(0) > cap) throw Problem("The server sent something much bigger than the voice model.")
            var done = offset
            var lastPct = -1
            c.inputStream.use { input ->
                FileOutputStream(part, offset > 0).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled()) throw Cancelled()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (done > cap) throw Problem("The server sent something much bigger than the voice model.")
                        val pct = (done * 99 / total.coerceAtLeast(1)).toInt().coerceIn(0, 99)
                        if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                    }
                }
            }
            if (len > 0 && done < offset + len) throw IOException("connection closed early")
        } finally { c.disconnect() }
    }

    /** Unpacks the zip into a temporary folder, finds the model inside it and moves it into place. */
    private fun install(zip: File, dir: File, target: File, maxBytes: Long) {
        val tmp = File(dir, "model.tmp")
        tmp.deleteRecursively(); tmp.mkdirs()
        try {
            FileInputStream(zip).use { unzip(it, tmp, maxBytes) }
            val root = findModelRoot(tmp) ?: throw Problem("The download is not a voice model. Try again.")
            target.deleteRecursively()
            if (!root.renameTo(target)) throw Problem("Could not move the voice model into place. Try again.")
            mark(target)
        } finally { tmp.deleteRecursively() }
    }

    /** Pure: the most bytes a download may write: ~1.2x the expected size (or the server's length when close to it). */
    fun maxCopyBytes(expected: Long, serverLength: Long): Long {
        val base = if (serverLength in 1..(expected * 3 / 2)) maxOf(expected, serverLength) else expected
        return base + base / 5
    }

    /** Unzips [input] into [dest], refusing entries that would land outside it and more than [maxBytes] in all. */
    fun unzip(input: InputStream, dest: File, maxBytes: Long = Long.MAX_VALUE) {
        var total = 0L
        ZipInputStream(input.buffered()).use { z ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val e = z.nextEntry ?: break
                val f = safeEntry(dest, e.name) ?: throw Problem("The voice model download is damaged. Try again.")
                if (e.isDirectory) { f.mkdirs(); continue }
                f.parentFile?.mkdirs()
                FileOutputStream(f).use { out ->
                    while (true) {
                        val n = z.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) throw Problem("The voice model unpacks to far more than expected, so it was not installed.")
                        out.write(buf, 0, n)
                    }
                    out.fd.sync()                           // a power cut right after must not leave an empty file behind the marker
                }
            }
        }
    }

    /** The file for zip entry [name] under [root], or null when the name escapes [root] (zip slip). */
    fun safeEntry(root: File, name: String): File? {
        if (name.isEmpty() || name.startsWith("/") || name.startsWith("\\") || name.contains(':')) return null
        val parts = name.replace('\\', '/').split('/')
        if (parts.any { it == ".." }) return null
        val f = File(root, name)
        val base = root.canonicalPath + File.separator
        return if ((f.canonicalPath + File.separator).startsWith(base)) f else null
    }

    /** The folder holding the model (it has am/final.mdl and conf/), at the top or one folder down. */
    fun findModelRoot(dir: File): File? {
        fun isModel(d: File) = File(d, "am/final.mdl").isFile && File(d, "conf").isDirectory
        if (isModel(dir)) return dir
        return dir.listFiles()?.firstOrNull { it.isDirectory && isModel(it) }
    }

    fun sha256(file: File): String = FileInputStream(file).use { sha256(it) }

    fun sha256(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** True when [file] matches [expected] (hex, any case). A blank [expected] never matches: every model is checked. */
    fun verify(file: File, expected: String): Boolean =
        expected.isNotBlank() && file.isFile && sha256(file).equals(expected.trim(), ignoreCase = true)

    private fun sizeOf(f: File): Long = if (f.isDirectory) (f.listFiles()?.sumOf { sizeOf(it) } ?: 0L) else f.length()
}
