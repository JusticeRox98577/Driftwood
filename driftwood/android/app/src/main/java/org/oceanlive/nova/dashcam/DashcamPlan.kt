package org.oceanlive.nova.dashcam

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Dashcam decisions, kept pure so they can be tested without a car: clip names, which loop clips to delete,
 * which clips a "save" keeps, which camera and size to record. The recorder and the store only carry them out.
 *
 * Rules: loop clips are deleted oldest first, never the two newest; saved clips are never deleted by the loop.
 * No audio, ever. Nothing is shown on screen while recording. Records only in Drive.
 */
object DashcamPlan {
    const val PREFIX = "NOVA_"
    const val EXT = ".mp4"
    /** Exactly our names, nothing else: "NOVA_yyyyMMdd_HHmmss.mp4". */
    private val NAME = Regex("""^NOVA_\d{8}_\d{6}\.mp4$""")

    /** How long each loop clip is, and the choices offered in Settings. */
    val CLIP_MINUTES = listOf(1, 2, 3, 5)
    const val DEFAULT_CLIP_MINUTES = 2

    /** A clip on the stick: [startMs] comes from its name, so sorting needs no file dates. */
    data class Clip(val name: String, val sizeBytes: Long, val startMs: Long)

    private fun format(): SimpleDateFormat =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    /** "NOVA_20261209_142501.mp4" for a clip starting at [startMs] (UTC, so the loop order survives time zones). */
    fun clipName(startMs: Long): String = PREFIX + format().format(Date(startMs)) + EXT

    /** The start time in a clip's name, or null if it isn't one of ours. */
    fun startOf(name: String): Long? {
        if (!NAME.matches(name)) return null
        return runCatching { format().apply { isLenient = false }.parse(name.removePrefix(PREFIX).removeSuffix(EXT))?.time }.getOrNull()
    }

    /** Our clips among [files] (name to size), oldest first. Other files are ignored and never touched. */
    fun clips(files: Map<String, Long>): List<Clip> =
        files.mapNotNull { (n, s) -> startOf(n)?.let { Clip(n, s, it) } }.sortedBy { it.startMs }

    /**
     * Loop clips to delete, oldest first, so that the loop uses at most [budgetBytes] and the stick keeps at least
     * [reserveBytes] free ([freeBytes] null = unknown, then only the budget counts). The [keepNewest] newest clips
     * are never deleted (the one being written and the one before it).
     */
    fun toDelete(loop: List<Clip>, budgetBytes: Long, freeBytes: Long?, reserveBytes: Long, keepNewest: Int = 2): List<Clip> {
        val sorted = loop.sortedBy { it.startMs }
        val deletable = sorted.dropLast(keepNewest.coerceAtLeast(0))
        var used = sorted.sumOf { it.sizeBytes }
        var free = freeBytes
        val out = ArrayList<Clip>()
        for (c in deletable) {
            val overBudget = used > budgetBytes
            val lowSpace = free != null && free < reserveBytes
            if (!overBudget && !lowSpace) break
            out += c
            used -= c.sizeBytes
            if (free != null) free += c.sizeBytes
        }
        return out
    }

    /** Loop clips a save keeps: every clip that overlaps the last [windowMs] before [nowMs] (the current one too). */
    fun toSave(loop: List<Clip>, nowMs: Long, windowMs: Long, clipMs: Long): List<Clip> =
        loop.filter { it.startMs <= nowMs && it.startMs + clipMs > nowMs - windowMs }.sortedBy { it.startMs }

    /** A camera as the recorder sees it: id, which way it faces (camera2 LENS_FACING_*), sizes it can record. */
    data class Cam(val id: String, val facing: Int?, val sizes: List<Pair<Int, Int>>)

    const val FACING_FRONT = 0
    const val FACING_BACK = 1
    const val FACING_EXTERNAL = 2

    /** The camera to record: the one asked for if it exists, else an external one, else a back-facing one, else the first. */
    fun pickCamera(cams: List<Cam>, wanted: String?): Cam? =
        cams.firstOrNull { it.id == wanted }
            ?: cams.firstOrNull { it.facing == FACING_EXTERNAL }
            ?: cams.firstOrNull { it.facing == FACING_BACK }
            ?: cams.firstOrNull()

    /** The largest size not above [maxW]x[maxH]; if all are larger, the smallest one. */
    fun pickSize(sizes: List<Pair<Int, Int>>, maxW: Int = 1920, maxH: Int = 1080): Pair<Int, Int>? {
        val fits = sizes.filter { (w, h) -> (w <= maxW && h <= maxH) || (w <= maxH && h <= maxW) }
        return (fits.ifEmpty { null } ?: sizes.sortedBy { it.first.toLong() * it.second }.take(1))
            .maxByOrNull { it.first.toLong() * it.second }
    }

    /** Video bitrate for a size: about 0.12 bits per pixel at 30 fps, kept between 2 and 10 Mbit/s. */
    fun bitrate(w: Int, h: Int): Int = (w.toLong() * h * 30 * 12 / 100).coerceIn(2_000_000, 10_000_000).toInt()

    /** How long the camera stays released after leaving Reverse. */
    const val REVERSE_HOLD_MS = 5_000L

    /**
     * Whether the dashcam may hold the camera: only in Drive, and not until [REVERSE_HOLD_MS] after Reverse. The only
     * camera Android offers shares its video input with Fisker's reverse and 360° views (Park and Reverse), which
     * must always win. Unknown gear counts as not Drive.
     */
    fun cameraAllowed(drive: Boolean, lastReverseMs: Long?, nowMs: Long): Boolean =
        drive && (lastReverseMs == null || nowMs - lastReverseMs >= REVERSE_HOLD_MS)

    /** Why the dashcam isn't recording, for Settings, or null when it may record. */
    /**
     * Pure: loop clips to delete (car's storage or USB stick) where this drive's clips count toward the budget too.
     * [session] is this drive's clip names in the order they were made; its last two (the one being written and the
     * one before) are never deleted, whatever the clock said when they were named. Older drives' clips go first
     * (oldest name first), then this drive's in the order they were made.
     */
    fun toDeleteInOrder(loop: List<Clip>, session: List<String>, budgetBytes: Long, freeBytes: Long?, reserveBytes: Long): List<Clip> {
        val keep = session.takeLast(2).toSet()
        val byName = loop.associateBy { it.name }
        val candidates = loop.filter { it.name !in session }.sortedBy { it.startMs } +
            session.filter { it !in keep }.mapNotNull { byName[it] }
        var used = loop.sumOf { it.sizeBytes }
        var free = freeBytes
        val out = ArrayList<Clip>()
        for (c in candidates) {
            if (used <= budgetBytes && (free == null || free >= reserveBytes)) break
            out += c; used -= c.sizeBytes; if (free != null) free += c.sizeBytes
        }
        return out
    }

    /** Pure: a name in Saved that doesn't replace [taken] ones: "NOVA_x.mp4", then "NOVA_x (1).mp4", … */
    fun freeName(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        var i = 1
        while (true) { val n = name.removeSuffix(EXT) + " ($i)" + EXT; if (!taken(n)) return n; i++ }
    }

    /** Pure: on the car's own storage, whether free space is below the reserve (unknown free space counts as too full). */
    fun tooFull(internal: Boolean, freeBytes: Long?, reserveBytes: Long): Boolean =
        internal && (freeBytes == null || freeBytes < reserveBytes)

    fun blocker(enabled: Boolean, hasStorage: Boolean, hasCameraPermission: Boolean, hasCamera: Boolean): String? = when {
        !enabled -> "Off"
        !hasCameraPermission -> "Needs the camera permission"
        !hasStorage -> "Choose a USB stick first, or record to the car's storage"
        !hasCamera -> "No camera that Driftwood can record"
        else -> null
    }
}
