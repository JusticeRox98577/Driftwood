package org.oceanlive.nova.road

import java.io.BufferedWriter
import java.io.File

/**
 * "Record 3 min" in the Road view's debug panel: every raw sample the engine reads, appended to
 * filesDir/road/road-<yyyyMMdd-HHmmss>.csv, for working out the encodings (RoadDecode). Property values and times only:
 * no VIN, no location, nothing else. Stays on this head unit: nothing is uploaded. Stops by itself after [MAX_MS] or
 * when the screen goes; keeps the newest [KEEP_FILES] recordings.
 */
class RoadRecorder(private val dir: File, private val now: () -> Long) {
    private val lock = Any()
    private var out: BufferedWriter? = null
    private var startedAt = 0L
    private var lastFlush = 0L
    @Volatile var file: File? = null; private set
    @Volatile var rows = 0; private set

    /** False once the time is up, also while no samples come to end it (no Road page shown). */
    val recording: Boolean get() = synchronized(lock) { out != null && now() - startedAt < MAX_MS }

    /** Elapsed ms of the current recording (0 when not recording). */
    fun elapsedMs(): Long = synchronized(lock) { if (out == null) 0L else now() - startedAt }

    /** Starts a new file named after [stamp] ("20261218-093012"). Returns it, or null when it couldn't be opened. */
    fun start(stamp: String): File? = synchronized(lock) {
        stopLocked()
        return runCatching {
            dir.mkdirs()
            prune(dir.listFiles()?.toList().orEmpty(), KEEP_FILES - 1).forEach { it.delete() }
            val f = File(dir, "road-$stamp.csv")
            val w = f.bufferedWriter()
            w.write(HEADER); w.write("\n"); w.write(COLUMNS); w.write("\n")
            out = w; file = f; rows = 0; startedAt = now(); lastFlush = startedAt
            f
        }.getOrNull()
    }

    /** One sample (the poller thread). Stops by itself after [MAX_MS]. */
    fun onSample(s: RawSample) {
        synchronized(lock) {
            val w = out ?: return
            val t = now()
            if (t - startedAt >= MAX_MS) { stopLocked(); return }
            try {
                w.write(row(s, startedAt)); w.write("\n"); rows++
                if (t - lastFlush >= FLUSH_MS) { w.flush(); lastFlush = t }
            } catch (e: java.io.IOException) { stopLocked() }
        }
    }

    fun stop() { synchronized(lock) { stopLocked() } }

    /** Writes what was recorded so far to the file (the page went away; the recording goes on when it comes back). */
    fun flush() { synchronized(lock) { if (out != null && now() - startedAt >= MAX_MS) stopLocked() else runCatching { out?.flush() } } }

    private fun stopLocked() {
        val w = out ?: return
        out = null
        runCatching { w.flush(); w.close() }
    }

    companion object {
        const val MAX_MS = 180_000L
        const val FLUSH_MS = 1_000L
        const val KEEP_FILES = 10
        const val HEADER = "# driftwood road view raw samples, beta"
        const val COLUMNS = "t_ms,prop,id,raw,err,decoded"

        /** Pure: one CSV row (times relative to the start of the recording). */
        fun row(s: RawSample, startedAt: Long): String {
            val id = (org.oceanlive.nova.icc.VhalProps.adasViewByName[s.propName] ?: RoadProps.BLIND_SPOT.firstOrNull { it.name == s.propName })?.id?.toString() ?: ""
            return listOf((s.atMs - startedAt).toString(), s.propName, id, s.raw ?: "", s.err ?: "",
                RoadDecode.describe(s.propName, s.raw)).joinToString(",") { csv(it) }
        }

        /** Pure: a CSV field (quoted when it holds a comma, quote or line break). */
        fun csv(v: String): String {
            val t = v.replace('\n', ' ').replace('\r', ' ')
            return if (t.contains(',') || t.contains('"')) "\"" + t.replace("\"", "\"\"") + "\"" else t
        }

        /** Pure: the recordings in [files] to delete so at most [keep] are left (oldest first, by name). */
        fun prune(files: List<File>, keep: Int): List<File> {
            val ours = files.filter { it.name.startsWith("road-") && it.name.endsWith(".csv") }.sortedBy { it.name }
            return if (ours.size <= keep) emptyList() else ours.take(ours.size - keep.coerceAtLeast(0))
        }
    }
}
