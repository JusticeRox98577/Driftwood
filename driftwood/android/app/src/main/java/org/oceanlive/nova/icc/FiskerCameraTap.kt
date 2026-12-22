package org.oceanlive.nova.icc

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.oceanlive.nova.car.Driving

/**
 * The dock strip's Surround view and 3D view shortcuts (ui/DockStrip.kt; also on the climate display strip's second
 * page), in Park only: Fisker's app comes to the front on the main screen and the Driftwood back button
 * (BackButtonService.kt) taps one of the two small buttons at the top right of Fisker's home screen, beside the car
 * picture, once. Fisker's home screen is drawn by its map engine, not as views, so the spot is tapped by position.
 *
 * Rules: Park only (gear P known), checked on every look and again right before the tap; never while another run
 * through Fisker's app is going; only on a main screen shaped like the Ocean's (1080 x 1920, or the same shape
 * scaled); only once Fisker's app has been in front for a moment with its home screen (FiskerActivity: the last window
 * Fisker's app showed, so not another of its activities, a dialog or a popup), with no window over the spot except
 * Driftwood's own floating buttons (taken off the spot for the tap) and no button or text of Fisker's own views at it
 * (a menu or settings page open there). A page Fisker's map engine draws inside its home screen can't be seen. One tap, nothing else; gives up quietly after a few seconds.
 */
object FiskerCameraTap {
    /** The buttons, on the Ocean's 1080 x 1920 main screen (screenshot of Fisker's home screen). */
    enum class Target(val x: Int, val y: Int, val what: String) {
        /** The camera icon: Fisker's surround view. */
        SURROUND(1018, 447, "surround view"),
        /** The circular arrows under it: Fisker's 3D car view. */
        VIEW_3D(1018, 525, "3D view"),
    }

    const val REF_W = 1080
    const val REF_H = 1920
    /** Looks at Fisker's screen in a row with it in front before the tap. */
    const val FRONT_LOOKS = 3
    const val LOOK_MS = 400L
    const val BUDGET_MS = 6_000L
    /** Room around a floating button that still counts as over the spot (px on the reference screen). */
    const val BUTTON_MARGIN = 24

    @Volatile var running = false
        private set

    private val main by lazy { Handler(Looper.getMainLooper()) }

    /**
     * Pure: where [t] is on a main screen [w] x [h] px, or null on a screen of another shape (or turned sideways),
     * where Fisker's layout isn't known. The Ocean's own size gives the reference spot exactly.
     */
    fun spot(t: Target, w: Int, h: Int): Pair<Int, Int>? {
        if (w <= 0 || h <= 0 || w >= h) return null
        // same shape as 1080 x 1920 within 1 %
        val a = w.toLong() * REF_H; val b = h.toLong() * REF_W
        if (kotlin.math.abs(a - b) * 100 > b) return null
        if (w == REF_W && h == REF_H) return t.x to t.y
        return Math.round(t.x.toDouble() * w / REF_W).toInt() to Math.round(t.y.toDouble() * h / REF_H).toInt()
    }

    /** What to do on one look. */
    enum class Step { WAIT, TAP, STOP_NOT_PARKED, GIVE_UP }

    /**
     * Pure: [frontLooks]: looks in a row with Fisker's app in front; [clear]: nothing over the spot and none of Fisker's
     * own buttons or text at it.
     */
    fun step(parked: Boolean, frontLooks: Int, clear: Boolean, timedOut: Boolean): Step = when {
        !parked -> Step.STOP_NOT_PARKED
        timedOut -> Step.GIVE_UP
        frontLooks >= FRONT_LOOKS && clear -> Step.TAP
        else -> Step.WAIT
    }

    /** A box on screen (px). [interactive]: a node that takes taps or shows text; for windows, unused. */
    data class Box(val l: Int, val t: Int, val r: Int, val b: Int, val interactive: Boolean = false) {
        fun has(x: Int, y: Int) = x in l until r && y in t until b
        val area: Long get() = (r - l).coerceAtLeast(0).toLong() * (b - t).coerceAtLeast(0)
    }

    /**
     * Pure: one of Fisker's own views at the spot ([nodes], visible nodes of its window) that takes taps or shows text,
     * so something other than the home screen's car picture is there (a menu, a settings page). Big boxes (a quarter
     * of the screen [screenArea] or more) are the containers the picture sits in and don't count.
     */
    fun spotTaken(x: Int, y: Int, screenArea: Long, nodes: List<Box>): Boolean =
        nodes.any { it.interactive && it.has(x, y) && it.area * 4 < screenArea }

    /** Pure: another window over Fisker's ([above]: the windows above it, without Driftwood's floating buttons) at the spot. */
    fun covered(x: Int, y: Int, above: List<Box>): Boolean = above.any { it.has(x, y) }

    /**
     * Pure: an accessibility overlay window at [w] is one of Driftwood's floating buttons ([mine], their boxes on
     * screen; within a few px). Any other overlay (the voice panel, quick settings, another service's) counts as covering.
     */
    fun isMine(w: Box, mine: List<Box>): Boolean = mine.any {
        kotlin.math.abs(it.l - w.l) <= 4 && kotlin.math.abs(it.t - w.t) <= 4 && kotlin.math.abs(it.r - w.r) <= 4 && kotlin.math.abs(it.b - w.b) <= 4
    }

    /** The class of Fisker's home screen activity. */
    const val HOME_CLASS = "FiskerActivity"

    /** Pure: [cls], the last window Fisker's app showed, is its home screen (not another activity, dialog or popup). */
    fun isHomeClass(cls: String?): Boolean = cls == HOME_CLASS || cls?.endsWith(".$HOME_CLASS") == true

    /** Pure: a floating button at ([left], [top]), [w] x [h] px, is over the spot (with [margin] px around it). */
    fun covers(left: Int, top: Int, w: Int, h: Int, x: Int, y: Int, margin: Int): Boolean =
        x >= left - margin && x < left + w + margin && y >= top - margin && y < top + h + margin

    /** Why it can't start now (shown to the owner), or null when it can. */
    fun refusal(w: Int, h: Int, t: Target): String? = when {
        running || ClimateAutoOnStart.running || FiPilotShortcut.running || FiskerClimateOpen.running ->
            "Driftwood is busy in Fisker's app; try again in a moment"
        spot(t, w, h) == null -> "Fisker's ${t.what} button isn't known on this screen"
        else -> null
    }

    /**
     * Starts one run on the main thread: [open] brings Fisker's app to the front (the owner's choice, so Driftwood
     * stays out of the way afterwards); [hide] takes Driftwood's floating buttons off the spot and returns what puts
     * them back. False when it can't start.
     */
    fun run(
        svc: AccessibilityService, t: Target, w: Int, h: Int, open: () -> Unit, hide: (x: Int, y: Int) -> (() -> Unit),
        fiskerClass: () -> String?, mine: () -> List<Box>,
    ): Boolean {
        val env = Env(fiskerClass, mine)
        if (refusal(w, h, t) != null || !parked()) return false
        val (x, y) = spot(t, w, h) ?: return false
        running = true
        DriveLog.add("dock ${t.what}: open Fisker's home screen, tap at $x,$y")
        open()
        val start = SystemClock.elapsedRealtime()       // not the clock: the car may set it meanwhile
        var frontLooks = 0
        var restore: (() -> Unit)? = null
        var done = false
        fun end(why: String) {
            if (done) return
            done = true
            running = false
            runCatching { restore?.invoke() }; restore = null
            DriveLog.add("dock ${t.what}: $why")
        }
        val tick = object : Runnable {
            override fun run() {
                if (done) return
                val self = this
                look(svc, env, x, y, w.toLong() * h) { look ->
                    if (done) return@look
                    frontLooks = if (look.front) frontLooks + 1 else 0
                    when (step(parked(), frontLooks, look.clear, SystemClock.elapsedRealtime() - start > BUDGET_MS)) {
                        Step.STOP_NOT_PARKED -> end("stopped: not in Park")
                        Step.GIVE_UP -> end(if (frontLooks == 0) "gave up: Fisker's app didn't come to the front" else "gave up: the spot wasn't clear")
                        Step.WAIT -> main.postDelayed(self, LOOK_MS)
                        Step.TAP -> {
                            restore = runCatching { hide(x, y) }.getOrNull()
                            // the buttons' windows need a moment to stop taking touches; then Park and the screen once more
                            main.postDelayed({ if (!done) tap(svc, env, x, y, w.toLong() * h, { done }, ::end) }, 150)
                        }
                    }
                }
            }
        }
        main.postDelayed(tick, 700)
        // whatever happens, the floating buttons come back and the run ends
        main.postDelayed({ end("ended: out of time") }, BUDGET_MS + 3_000L)
        return true
    }

    private fun tap(svc: AccessibilityService, env: Env, x: Int, y: Int, area: Long, over: () -> Boolean, end: (String) -> Unit) {
        look(svc, env, x, y, area) { look ->
            when {
                over() -> {}                                   // out of time: the floating buttons are back over the spot
                !parked() -> end("stopped: not in Park")
                !look.front || !look.clear -> end("stopped: Fisker's home screen went")
                else -> send(svc, x, y, end)
            }
        }
    }

    private fun send(svc: AccessibilityService, x: Int, y: Int, end: (String) -> Unit) {
        val p = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 60)).build()
        val sent = runCatching {
            svc.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { main.postDelayed({ end("tapped") }, 300) }
                override fun onCancelled(d: GestureDescription?) { main.post { end("the tap was cancelled") } }
            }, main)
        }.getOrDefault(false)
        if (!sent) end("the tap couldn't be sent")
    }

    private class Look(val front: Boolean, val clear: Boolean)
    private class Env(val fiskerClass: () -> String?, val mine: () -> List<Box>)

    /**
     * Fisker's app is the active app window showing its home screen ([isHomeClass]), and the spot is clear (see
     * [covered], [isMine], [spotTaken]). Asked on the main thread, searched on [AutomationThread], [then] on the main
     * thread again.
     */
    private fun look(svc: AccessibilityService, env: Env, x: Int, y: Int, area: Long, then: (Look) -> Unit) {
        val home = isHomeClass(runCatching { env.fiskerClass() }.getOrNull())
        val mine = runCatching { env.mine() }.getOrDefault(emptyList())          // the buttons' views: main thread only
        AutomationThread.handler.post {
            val look = if (!home) Look(false, false) else runCatching { search(svc, mine, x, y, area) }.getOrDefault(Look(false, false))
            main.post { then(look) }
        }
    }

    private fun search(svc: AccessibilityService, mine: List<Box>, x: Int, y: Int, area: Long): Look {
        val windows = runCatching { svc.windows }.getOrNull().orEmpty()
        try {
            var fisker: AccessibilityWindowInfo? = null
            for (w in windows) {
                if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val r = runCatching { w.root }.getOrNull() ?: continue
                val isFisker = r.packageName?.toString() == ClimateAutoOnStart.FISKER
                runCatching { r.recycle() }
                if (isFisker && (fisker == null || w.layer > fisker.layer)) fisker = w
            }
            val f = fisker ?: return Look(false, false)
            val activeRoot = runCatching { svc.rootInActiveWindow }.getOrNull()
            val activeIsFisker = activeRoot?.packageName?.toString() == ClimateAutoOnStart.FISKER
            runCatching { activeRoot?.recycle() }
            if (!activeIsFisker) return Look(false, false)
            val above = windows.filter { it !== f && it.layer > f.layer }.mapNotNull { w ->
                val box = Rect().also { w.getBoundsInScreen(it) }.let { Box(it.left, it.top, it.right, it.bottom) }
                box.takeUnless { w.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && isMine(it, mine) }
            }
            if (covered(x, y, above)) return Look(true, false)
            val root = runCatching { f.root }.getOrNull() ?: return Look(true, false)
            val nodes = ArrayList<Box>()
            collect(root, nodes, 0, intArrayOf(0))
            return Look(true, !spotTaken(x, y, area, nodes))
        } finally {
            windows.forEach { runCatching { it.recycle() } }
        }
    }

    /** The visible nodes under [n] (at most 400, 30 deep); [n] is recycled. */
    private fun collect(n: AccessibilityNodeInfo, out: MutableList<Box>, depth: Int, count: IntArray) {
        try {
            if (count[0]++ > 400 || depth > 30) return
            if (n.isVisibleToUser) {
                val r = Rect(); n.getBoundsInScreen(r)
                val interactive = n.isClickable || n.isLongClickable || !n.text.isNullOrBlank() || !n.contentDescription.isNullOrBlank()
                out += Box(r.left, r.top, r.right, r.bottom, interactive)
            }
            for (i in 0 until n.childCount) {
                val c = runCatching { n.getChild(i) }.getOrNull() ?: continue
                collect(c, out, depth + 1, count)
            }
        } finally {
            runCatching { n.recycle() }
        }
    }

    private fun parked() = Driving.parked(org.oceanlive.nova.Hub.state.value.vehicle)
}
