package org.oceanlive.nova.perf

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.ViewTreeObserver
import android.view.Window
import java.io.File
import java.lang.ref.WeakReference

/**
 * Nova's own speed measurements (docs/speed-plan.md, Phase 0), app-wide so they outlive the screens:
 *  - start-up marks: process start, MainActivity.onCreate in and out, the first frame, Home drawn ([PerfMath.StartMarks]);
 *  - frame times of MainActivity's window (FrameMetrics), per frame, measured for the first minutes after a start and
 *    while the Performance panel asks for it;
 *  - memory (PSS, Java heap, native heap, graphics) and the APK and voice model sizes, read on demand.
 * Once per start (a minute after Home is drawn) one line with all of it is logged under [TAG], and the start is kept in
 * a short history (SharedPreferences "perf"). The panel is in Settings, Developer tools (ui/PerformancePanel.kt).
 *
 * It also holds the start queue: work that waits for the first frame and an idle main thread ([afterFirstFrame]).
 */
object Perf {
    const val TAG = "NovaPerf"
    /** Frames are measured this long after each start without being asked (the start and the first look at Home). */
    private const val FRAMES_AT_START_MS = 180_000L
    /** The once-per-start line is logged this long after Home is drawn (so it holds some frames and settled memory). */
    private const val LOG_AFTER_MS = 60_000L
    /** Queued start work runs at the latest this long after the process started, first frame or not. */
    private const val QUEUE_FALLBACK_MS = 15_000L

    @Volatile var marks = PerfMath.StartMarks(); private set
    private val main = Handler(Looper.getMainLooper())
    private var activity: WeakReference<Activity>? = null
    private val queue = StartQueue<() -> Unit>()
    @Volatile private var fallbackPosted = false

    // ---- start-up marks ----

    /** MainActivity.onCreate's first line. Also arms the start queue's fallback. */
    fun createStarted(a: Activity) {
        activity = WeakReference(a)
        val now = SystemClock.elapsedRealtime()
        if (marks.createIn < 0) marks = marks.copy(process = processStart(), createIn = now)
        armFallback()
    }

    /** MainActivity.onCreate's last line: watches for the window's first frame, and starts measuring frames. */
    fun createEnded(a: Activity) {
        if (marks.createOut < 0) marks = marks.copy(createOut = SystemClock.elapsedRealtime())
        watchFirstFrame(a.window)
        if (SystemClock.elapsedRealtime() - processStart().coerceAtLeast(0) < FRAMES_AT_START_MS) startFrames(a.window, FRAMES_AT_START_MS)
    }

    /** The first frame with Home on it (HomeScreen calls it after its first frame): reports "fully drawn" to Android. */
    fun homeDrawn() {
        if (marks.fullyDrawn >= 0 || marks.firstFrame < 0) return
        marks = marks.copy(fullyDrawn = SystemClock.elapsedRealtime())
        // shows as "Fully drawn" in the system log next to "Displayed"
        activity?.get()?.let { runCatching { it.reportFullyDrawn() } }
        val app = activity?.get()?.applicationContext ?: return
        main.postDelayed({ logStart(app) }, LOG_AFTER_MS)
    }

    private fun processStart(): Long = runCatching { android.os.Process.getStartElapsedRealtime() }.getOrDefault(-1L)

    private fun watchFirstFrame(window: Window) {
        if (marks.firstFrame >= 0) return
        val view = window.decorView
        val app = window.context.applicationContext
        val listener = object : ViewTreeObserver.OnDrawListener {
            override fun onDraw() {
                if (marks.firstFrame < 0) {
                    marks = marks.copy(firstFrame = SystemClock.elapsedRealtime())
                    // a start that never shows Home (back on another tab) is still logged once, without "Home drawn"
                    main.postDelayed({ if (marks.fullyDrawn < 0) logStart(app) }, LOG_AFTER_MS + 30_000)
                }
                val me = this
                // a draw listener can't be removed while it is being called
                main.post { runCatching { view.viewTreeObserver.removeOnDrawListener(me) } }
                // the start queue opens once the main thread has nothing left to do after this frame
                main.post { Looper.myQueue().addIdleHandler { main.postDelayed({ openQueue() }, 300); false } }
            }
        }
        view.viewTreeObserver.addOnDrawListener(listener)
    }

    // ---- the start queue ----

    /**
     * Runs [task] on the main thread once the first frame is on screen and the main thread went idle; right away (posted)
     * when that already happened. If Nova's window never draws (Nova started by a service with another app in front),
     * it runs [QUEUE_FALLBACK_MS] after the process started.
     */
    fun afterFirstFrame(task: () -> Unit) {
        armFallback()
        if (queue.add(task)) main.post { runCatching(task).onFailure { Log.w(TAG, "start task", it) } }
    }

    private fun armFallback() {
        if (fallbackPosted) return
        fallbackPosted = true
        val start = processStart().takeIf { it >= 0 } ?: SystemClock.elapsedRealtime()
        val wait = (start + QUEUE_FALLBACK_MS - SystemClock.elapsedRealtime()).coerceIn(1_000L, QUEUE_FALLBACK_MS)
        main.postDelayed({ openQueue() }, wait)
    }

    private fun openQueue() {
        for (t in queue.openNow()) runCatching(t).onFailure { Log.w(TAG, "start task", it) }
    }

    // ---- frames ----

    private val ring = PerfMath.FrameRing()
    private var framesThread: HandlerThread? = null
    private var framesWindow: WeakReference<Window>? = null
    private var framesListener: Window.OnFrameMetricsAvailableListener? = null
    private var stopFramesAt = 0L
    /** While true the panel keeps frame measuring on (until switched off or Nova restarts). */
    @Volatile var keepMeasuring = false; private set

    /** Frame statistics of the newest frames measured (up to 600). */
    fun frameSummary(): PerfMath.FrameSummary = synchronized(ring) { ring.summary() }

    /** Whether frames are being measured right now. */
    val measuring: Boolean get() = framesListener != null

    fun resetFrames() = synchronized(ring) { ring.clear() }

    /** The panel's switch: keeps measuring frames on MainActivity's window until switched off. */
    fun setKeepMeasuring(on: Boolean) {
        keepMeasuring = on
        val w = activity?.get()?.window
        if (on && w != null) startFrames(w, 0) else if (!on) main.post { if (SystemClock.elapsedRealtime() >= stopFramesAt) stopFrames() }
    }

    /** Measures frames on [window], for at least [forMs] (and for as long as [keepMeasuring] is on). */
    private fun startFrames(window: Window, forMs: Long) {
        main.post {
            stopFramesAt = maxOf(stopFramesAt, SystemClock.elapsedRealtime() + forMs)
            if (framesListener != null && framesWindow?.get() === window) return@post
            stopFrames()
            val t = framesThread ?: HandlerThread("perf-frames").also { it.start(); framesThread = it }
            val l = Window.OnFrameMetricsAvailableListener { _, m, _ ->
                // skip the frames Android marks as the first of a window (they include inflating it)
                if (m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return@OnFrameMetricsAvailableListener
                val ms = m.getMetric(FrameMetrics.TOTAL_DURATION) / 1_000_000f
                synchronized(ring) { ring.add(ms) }
                if (!keepMeasuring && SystemClock.elapsedRealtime() > stopFramesAt) main.post { if (!keepMeasuring) stopFrames() }
            }
            runCatching { window.addOnFrameMetricsAvailableListener(l, Handler(t.looper)) }.onSuccess {
                framesListener = l; framesWindow = WeakReference(window)
            }.onFailure { Log.w(TAG, "frame metrics", it) }
        }
    }

    private fun stopFrames() {
        val l = framesListener ?: return
        framesWindow?.get()?.let { w -> runCatching { w.removeOnFrameMetricsAvailableListener(l) } }
        framesListener = null; framesWindow = null
    }

    // ---- memory and sizes ----

    /** Nova's own memory in kB: total PSS, Java heap, native heap, graphics, code (Android's own summary numbers). */
    data class Memory(val pssKb: Long?, val javaKb: Long?, val nativeKb: Long?, val graphicsKb: Long?, val codeKb: Long?,
                      val systemAvailKb: Long?, val systemLow: Boolean)

    /** Reads Nova's memory (blocking, ~50-200 ms on the ICC: call off the main thread). */
    fun memory(context: Context): Memory {
        val mi = android.os.Debug.MemoryInfo()
        android.os.Debug.getMemoryInfo(mi)
        fun stat(k: String) = runCatching { mi.getMemoryStat(k)?.toLongOrNull() }.getOrNull()
        val am = context.getSystemService(android.app.ActivityManager::class.java)
        val sys = android.app.ActivityManager.MemoryInfo().also { runCatching { am?.getMemoryInfo(it) } }
        return Memory(stat("summary.total-pss") ?: mi.totalPss.toLong(), stat("summary.java-heap"), stat("summary.native-heap"),
            stat("summary.graphics"), stat("summary.code"), sys.availMem / 1024, sys.lowMemory)
    }

    /** The installed APK's size, bytes. */
    fun apkBytes(context: Context): Long? = runCatching { File(context.applicationInfo.sourceDir).length() }.getOrNull()

    /** The downloaded voice model's size on disk, bytes (0 when it isn't downloaded). */
    fun voiceModelBytes(context: Context): Long = runCatching {
        org.oceanlive.nova.voice.VoiceModel.dir(context).walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }.getOrDefault(0L)

    /** The ABI Android runs Nova with and whether native libraries were extracted from the APK. */
    fun abiLine(context: Context): String {
        val ai = context.applicationInfo
        val abi = runCatching { ai.javaClass.getField("primaryCpuAbi").get(ai) as String? }.getOrNull()
            ?: android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "?"
        val extracted = ai.flags and android.content.pm.ApplicationInfo.FLAG_EXTRACT_NATIVE_LIBS != 0
        return "$abi, native libraries ${if (extracted) "extracted" else "kept in the APK"}"
    }

    // ---- history and the once-per-start line ----

    fun version(context: Context): Long = org.oceanlive.nova.BuildConfigInfo.versionCode(context)

    /** Whether this version was fully compiled by Nova (icc/Grants.kt). */
    fun compiled(context: Context): Boolean =
        context.getSharedPreferences("nova", Context.MODE_PRIVATE).getInt("compiledVersion", -1).toLong() == version(context)

    fun history(context: Context): List<PerfMath.StartRecord> =
        PerfMath.decode(context.getSharedPreferences("perf", Context.MODE_PRIVATE).getString("starts", null))

    private var logged = false

    private fun logStart(app: Context) {
        if (logged) return
        logged = true
        kotlin.concurrent.thread(name = "perf-log", isDaemon = true, priority = Thread.MIN_PRIORITY) {
            val m = marks
            val v = version(app)
            val compiled = compiled(app)
            val mem = runCatching { memory(app) }.getOrNull()
            val line = PerfMath.logLine(v, m, compiled, frameSummary(), mem?.pssKb, mem?.javaKb, mem?.nativeKb, mem?.graphicsKb,
                apkBytes(app), voiceModelBytes(app))
            Log.i(TAG, line)
            // a start whose process was already running isn't a cold start: logged, not kept for the median
            if (m.processEarly || m.coldMs == null) return@thread
            val p = app.getSharedPreferences("perf", Context.MODE_PRIVATE)
            p.edit().putString("starts", PerfMath.addRecord(p.getString("starts", null),
                PerfMath.StartRecord(v, m.coldMs ?: -1, m.fullMs ?: -1, compiled, System.currentTimeMillis()))).apply()
        }
    }

    // ---- touches (for the safe restart after a compile) ----

    /** When the owner last touched Nova's screen (elapsedRealtime; MainActivity.onUserInteraction). */
    @Volatile var lastTouchAt = SystemClock.elapsedRealtime(); private set

    fun touched() { lastTouchAt = SystemClock.elapsedRealtime() }
}
