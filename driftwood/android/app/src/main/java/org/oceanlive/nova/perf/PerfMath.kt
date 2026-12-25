package org.oceanlive.nova.perf

/**
 * The pure parts of Nova's speed measurements (docs/speed-plan.md, Phase 0): start-up phases, frame statistics,
 * the compile state Android reports, and the saved history of starts. No Android here, so all of it is unit-tested.
 */
object PerfMath {

    /** A frame longer than this missed a 60 Hz vsync ("janky"). */
    const val JANK_MS = 16.7f
    /** A frame longer than this missed two vsyncs: a visible stutter. */
    const val BAD_MS = 33.4f
    /** More than this from process start to MainActivity: something else started the process ([StartMarks.processEarly]). */
    const val PROCESS_EARLY_MS = 1_500L

    /**
     * The marks of one start, as SystemClock.elapsedRealtime() in ms (-1: not reached yet). [process] is when Android
     * forked the process, [createIn] / [createOut] MainActivity.onCreate's entry and exit, [firstFrame] the first draw of
     * its window, [fullyDrawn] the first frame with Home on it.
     */
    data class StartMarks(
        val process: Long = -1, val createIn: Long = -1, val createOut: Long = -1,
        val firstFrame: Long = -1, val fullyDrawn: Long = -1,
    ) {
        /**
         * True when the process was started well before MainActivity (by Nova's service, the boot receiver or the
         * back-button service): that wait isn't start-up time, so the start is counted from onCreate instead and kept
         * out of the history and its median.
         */
        val processEarly: Boolean get() = (span(process, createIn) ?: 0) > PROCESS_EARLY_MS
        private val from: Long get() = if (processEarly) createIn else process
        /** Process start (or onCreate, see [processEarly]) to first frame: the cold start the plan's 2 s target is about. */
        val coldMs: Long? get() = span(from, firstFrame)
        /** Process start (or onCreate) to Home drawn. */
        val fullMs: Long? get() = span(from, fullyDrawn)

        /** Each step, in order, with how long it took: before onCreate, onCreate, to the first frame, to Home drawn. */
        fun phases(): List<Pair<String, Long?>> = listOf(
            "process → onCreate" to span(process, createIn),
            "onCreate" to span(createIn, createOut),
            "onCreate → first frame" to span(createOut, firstFrame),
            "first frame → Home drawn" to span(firstFrame, fullyDrawn),
        )
    }

    /** Pure: [to] - [from] when both are known and in order, else null. */
    fun span(from: Long, to: Long): Long? = if (from < 0 || to < 0 || to < from) null else to - from

    /** Frame statistics over a set of frame times. */
    data class FrameSummary(
        val frames: Int, val jankPct: Float, val badPct: Float,
        val p50: Float, val p90: Float, val p99: Float,
    ) {
        /** One line for the panel and the log: "412 frames, 4.1% janky, 0.5% > 33 ms, p50 9 / p90 15 / p99 31 ms". */
        fun line(): String = if (frames == 0) "no frames yet" else
            "$frames frames, ${pct(jankPct)} janky, ${pct(badPct)} > 33 ms, p50 ${ms(p50)} / p90 ${ms(p90)} / p99 ${ms(p99)} ms"
    }

    /** Pure: the statistics of the frame times [ms] (only the first [count] values are used). */
    fun frames(ms: FloatArray, count: Int = ms.size): FrameSummary {
        val n = count.coerceIn(0, ms.size)
        if (n == 0) return FrameSummary(0, 0f, 0f, 0f, 0f, 0f)
        val sorted = ms.copyOf(n).also { it.sort() }
        val jank = sorted.count { it > JANK_MS }
        val bad = sorted.count { it > BAD_MS }
        return FrameSummary(n, 100f * jank / n, 100f * bad / n, percentile(sorted, 50), percentile(sorted, 90), percentile(sorted, 99))
    }

    /** Pure: the [p]th percentile of already sorted values (nearest rank). */
    fun percentile(sorted: FloatArray, p: Int): Float {
        if (sorted.isEmpty()) return 0f
        val rank = kotlin.math.ceil(p / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    /**
     * A fixed-size ring of frame times (ms): the newest [size] frames, overwritten in turn. Not thread-safe by itself:
     * [Perf] guards it.
     */
    class FrameRing(val size: Int = 600) {
        private val data = FloatArray(size)
        private var next = 0
        /** How many frames are held (up to [size]). */
        var count = 0; private set
        /** Every frame added since the last [clear], also those overwritten. */
        var total = 0L; private set
        /** Of [total], how many were janky. */
        var totalJank = 0L; private set

        fun add(ms: Float) {
            data[next] = ms
            next = (next + 1) % size
            if (count < size) count++
            total++
            if (ms > JANK_MS) totalJank++
        }

        fun clear() { next = 0; count = 0; total = 0; totalJank = 0 }

        /** The frames held, oldest first. */
        fun snapshot(): FloatArray {
            val out = FloatArray(count)
            val start = if (count < size) 0 else next
            for (i in 0 until count) out[i] = data[(start + i) % size]
            return out
        }

        fun summary(): FrameSummary = frames(snapshot())
    }

    /**
     * Pure: the compile filter Android reports for [pkg] in `dumpsys package dexopt`, or null when it can't be found.
     * Android 8 prints "x86_64: /data/app/…/base.odex[status=kOatUpToDate, compilation_filter=speed]"; Android 9 and
     * newer print "x86_64: [status=speed] [reason=cmdline]". The first instruction set listed for the package is used.
     */
    fun compileFilter(dump: String, pkg: String): String? {
        val section = packageSection(dump, pkg) ?: return null
        Regex("""compilation_filter=([A-Za-z-]+)""").find(section)?.let { return it.groupValues[1] }
        // the newer form; skip Android 8's "kOat…" status words
        return Regex("""\[status=([A-Za-z-]+)]""").findAll(section).map { it.groupValues[1] }.firstOrNull { !it.startsWith("kOat") }
    }

    /** Pure: the reason Android gives for the package's current compile (Android 9+: "[reason=cmdline]"), or null. */
    fun compileReason(dump: String, pkg: String): String? =
        packageSection(dump, pkg)?.let { Regex("""\[reason=([A-Za-z-]+)]""").find(it)?.groupValues?.get(1) }

    /** Pure: the lines of `dumpsys package dexopt` that belong to [pkg] (from "[pkg]" to the next "[other.package]"). */
    fun packageSection(dump: String, pkg: String): String? {
        val lines = dump.lines()
        val from = lines.indexOfFirst { it.trim() == "[$pkg]" }
        if (from < 0) return null
        val rest = lines.drop(from + 1)
        val end = rest.indexOfFirst { val t = it.trim(); t.startsWith("[") && t.endsWith("]") && !t.contains('=') && !t.contains(' ') }
        return (if (end < 0) rest else rest.take(end)).joinToString("\n")
    }

    /** Pure: whether a compile filter means fully compiled ahead of time. */
    fun fullyCompiled(filter: String?): Boolean = filter == "speed" || filter == "everything"

    /** One saved start: the app version, the cold start (process to first frame) and to Home drawn, ms (-1: unknown). */
    data class StartRecord(val version: Long, val coldMs: Long, val fullMs: Long, val compiled: Boolean, val atMs: Long)

    /** Pure: one record as a line for SharedPreferences ("version,cold,full,compiled,at"). */
    fun encode(r: StartRecord): String = "${r.version},${r.coldMs},${r.fullMs},${if (r.compiled) 1 else 0},${r.atMs}"

    /** Pure: the records saved as lines; lines that don't read are skipped. */
    fun decode(text: String?): List<StartRecord> = text.orEmpty().lines().mapNotNull { l ->
        val p = l.split(',')
        if (p.size != 5) return@mapNotNull null
        val v = p[0].toLongOrNull(); val c = p[1].toLongOrNull(); val f = p[2].toLongOrNull(); val at = p[4].toLongOrNull()
        if (v == null || c == null || f == null || at == null) null else StartRecord(v, c, f, p[3] == "1", at)
    }

    /** Pure: the history with [r] added, newest last, at most [keep] records. */
    fun addRecord(text: String?, r: StartRecord, keep: Int = 10): String =
        (decode(text) + r).takeLast(keep).joinToString("\n") { encode(it) }

    /** Pure: the median cold start of the records of [version] (the plan says: use the median of several starts). */
    fun medianCold(records: List<StartRecord>, version: Long): Long? {
        val v = records.filter { it.version == version && it.coldMs >= 0 }.map { it.coldMs }.sorted()
        return if (v.isEmpty()) null else v[(v.size - 1) / 2]
    }

    /** Pure: bytes as "41.8 MB" (or "–" when not known). */
    fun mb(bytes: Long?): String = if (bytes == null || bytes < 0) "–" else String.format(java.util.Locale.US, "%.1f MB", bytes / 1_000_000.0)

    /** Pure: kB (as Android's memory stats give them) as "123.4 MB". */
    fun mbFromKb(kb: Long?): String = if (kb == null || kb < 0) "–" else mb(kb * 1024)

    /**
     * Pure: the one line logged once per start under [Perf.TAG], so a logcat from the car has the numbers without
     * opening the panel.
     */
    fun logLine(
        version: Long, marks: StartMarks, compiled: Boolean, frames: FrameSummary,
        pssKb: Long?, javaKb: Long?, nativeKb: Long?, graphicsKb: Long?, apkBytes: Long?, modelBytes: Long?,
    ): String = buildString {
        append("start v").append(version)
        append(" cold=").append(marks.coldMs ?: "?").append("ms")
        append(" home=").append(marks.fullMs ?: "?").append("ms")
        if (marks.processEarly) append(" (process started earlier: from onCreate)")
        append(" [").append(marks.phases().joinToString(", ") { (n, v) -> "$n ${v ?: "?"}" }).append("]")
        append(" compiled=").append(if (compiled) "speed" else "no")
        append(" | frames: ").append(frames.line())
        append(" | pss=").append(mbFromKb(pssKb)).append(" java=").append(mbFromKb(javaKb))
        append(" native=").append(mbFromKb(nativeKb)).append(" graphics=").append(mbFromKb(graphicsKb))
        append(" | apk=").append(mb(apkBytes)).append(" voice model=").append(mb(modelBytes))
    }

    private fun pct(v: Float) = String.format(java.util.Locale.US, "%.1f%%", v)
    private fun ms(v: Float) = String.format(java.util.Locale.US, "%.0f", v)
}

/**
 * Pure: when Nova's after-update compile may start, and when Nova may restart once to use it (icc/Grants.kt).
 */
object CompilePolicy {
    /** Slower than this (km/h) counts as standing still. */
    const val STILL_KMH = 3.0
    /** The screen must have been left alone this long before Nova restarts itself. */
    const val IDLE_MS = 120_000L

    /** The car must have stood (see [stillNow]) this long without a break before the compile starts. */
    const val QUIET_MS = 180_000L

    /** Whether the car stands now: parked, or with no gear known, standing still. */
    fun stillNow(parked: Boolean, gearKnown: Boolean, speedKmh: Double?): Boolean =
        parked || (!gearKnown && (speedKmh ?: 0.0) < STILL_KMH)

    /**
     * Whether to start the compile now: not yet done for this [version], and the car has stood ([stillNow]) for
     * [QUIET_MS] without a break ([stillForMs]), so the car's own software isn't busy with a drive. The compile
     * (dex2oat, minutes on the Atom) can't be stopped once it runs: started the moment a restart read P (right after
     * a self-update, 15 Dec), it was still loading the CPU and storage when the car went into D a minute later.
     */
    fun mayStart(compiledVersion: Int, version: Int, parked: Boolean, gearKnown: Boolean, speedKmh: Double?,
                 stillForMs: Long = QUIET_MS): Boolean =
        compiledVersion != version && stillNow(parked, gearKnown, speedKmh) && stillForMs >= QUIET_MS

    /**
     * Whether Nova may restart itself now so the freshly compiled code is used (Android only loads it in a new process).
     * Only at a quiet moment (Home blinks back within seconds; nothing is cut off): parked, Nova on screen but untouched for [IDLE_MS], and nothing that a restart
     * would cut off (the dashcam recording, the driving overlay, guidance, the voice panel, an install, Nova's own
     * radio or music playing, a phone call, camping or dog mode: [staying], someone sleeps or waits in the car).
     */
    fun mayRestart(
        parked: Boolean, novaInFront: Boolean, idleMs: Long, dashcamRecording: Boolean, overlayShowing: Boolean,
        guiding: Boolean, voiceOpen: Boolean, installing: Boolean, audioPlaying: Boolean = false,
        staying: Boolean = false, inCall: Boolean = false,
    ): Boolean = parked && novaInFront && idleMs >= IDLE_MS && !dashcamRecording && !overlayShowing && !guiding && !voiceOpen &&
        !installing && !audioPlaying && !staying && !inCall
}

/**
 * Work that waits until the first frame is on screen and the main thread has nothing else to do, so it doesn't slow
 * the start the owner sees (docs/speed-plan.md, Phase 1). Pure bookkeeping: [Perf] opens it and runs what it hands back.
 */
class StartQueue<T> {
    private val waiting = ArrayList<T>()
    /** True once the first frame was drawn and the main thread went idle (or the fallback time passed). */
    var open = false; private set

    /** Adds [task]; returns true when it should run right away (the queue is already open). */
    @Synchronized
    fun add(task: T): Boolean {
        if (open) return true
        waiting += task
        return false
    }

    /** Opens the queue; returns what waited, in the order it was added (empty when already open). */
    @Synchronized
    fun openNow(): List<T> {
        if (open) return emptyList()
        open = true
        return waiting.toList().also { waiting.clear() }
    }
}
