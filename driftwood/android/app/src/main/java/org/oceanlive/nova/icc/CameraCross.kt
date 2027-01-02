package org.oceanlive.nova.icc

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.message.MessageIcon
import org.oceanlive.nova.message.Messages

/**
 * The X in the car's own camera picture. The car opens a view by itself too (something is close), draws it above every app with
 * its name and an X at the top right (icc/CameraPlace.kt), and leaves the taps to Fisker's launcher. Where that launcher is
 * gone, or another app is in front of it, nobody took them. So while the car sends such a view, a place of Driftwood's lies over
 * the X: nothing is drawn, only that place takes touches, over every app and over Driftwood's own windows ([CameraCrossRunner.again]).
 * A tap ends the view, whoever opened it ([SideCamera.cross]), and Driftwood's Cameras page with it; if the car doesn't follow,
 * a word says so. It never opens anything.
 *
 * The rules are pure (CameraCrossTest); [CameraCrossRunner] looks at the car and has the window.
 */
object CameraCross {
    /** The outer top right corner of the picture, in the screen's own pixels: the X and room for a finger. The picture covers what is under it anyway. */
    const val WIDTH = 150
    const val HEIGHT = 120

    /** Pure: the X's top left corner on the screen; the X is at the right in a right-hand-drive car too. */
    fun place(rhd: Boolean): CameraPlace.Spot = CameraPlace.onScreen(rhd).let { CameraPlace.Spot(it.left + CameraPlace.WIDTH - WIDTH, it.top) }

    /** The views the X is taken for: front, left, right, two at once, cross traffic in front, all round. */
    val VIEWS = setOf(1, 2, 3, 5, 6, 8)
    /** The rear camera's. In reverse nothing touches them; out of it one that stays up has its X too, after [REAR_MS]: the gear may only be on its way. */
    val REAR = setOf(4, 7)
    const val REAR_MS = 1_500L

    /**
     * What one look says. [view]: what the car sends ([GatedWrites.viewSent]); [reverse]: by any reading; [gear]: it is known;
     * [sends]: a close could go out now; [free]: nobody else takes the taps ([free]); [rearFor]: how long the gear has been known not to be
     * reverse, look after look.
     */
    data class Look(val view: Int?, val reverse: Boolean, val gear: Boolean, val sends: Boolean, val free: Boolean, val upright: Boolean, val rearFor: Long = 0)

    /** Pure: whether the place is there. One reading that is missing takes it away. */
    fun shows(l: Look): Boolean = (l.view in VIEWS || (l.view in REAR && l.rearFor >= REAR_MS)) && !l.reverse && l.gear && l.sends && l.free && l.upright

    /**
     * Pure: whether the taps on the X are nobody else's: Fisker's launcher is gone, or it isn't what is on the screen: another app is
     * in [front] (null: not known), or Driftwood's or CoastPlay's floating window ([over]) lies on it.
     */
    fun free(launcher: FiskerLauncher.State?, front: String?, over: Boolean): Boolean =
        launcherGone(launcher) || over || (front != null && front != BackButtonService.FISKER)

    /** Pure: whether Fisker's launcher is known to be gone (not looked for yet, or not known: it may take the tap itself). */
    fun launcherGone(s: FiskerLauncher.State?): Boolean = s == FiskerLauncher.State.REMOVED || s == FiskerLauncher.State.UNINSTALLED || s == FiskerLauncher.State.DISABLED

    /** So long the car has to follow a tap before the word. */
    const val FOLLOWS_MS = 3_000L
    const val STILL = "The car keeps its camera open. Tap the X to try once more."

    /** One tap, one close, and at most one word about it. Not thread safe: the runner's worker alone. */
    class Tap {
        private var view: Int? = null
        private var at = 0L
        /** A tap on [view]. False: the one before is still on its way. */
        fun begin(view: Int, now: Long): Boolean {
            if (this.view != null && now - at < FOLLOWS_MS) return false
            this.view = view; at = now
            return true
        }
        /** The car sends [sent] now: whether to say that it didn't follow. */
        fun look(sent: Int?, now: Long): Boolean {
            val v = view ?: return false
            if (sent != null && sent != v) { view = null; return false }
            if (now - at < FOLLOWS_MS) return false
            view = null
            return sent == v
        }
        val waits: Boolean get() = view != null
    }
}

/** Runs [CameraCross]: started with Driftwood's service, on the Ocean's own screen only. */
object CameraCrossRunner {
    /** Nothing is up: how often what the buttons' look says is looked at (a value in memory). */
    private const val IDLE_MS = 500L
    /** The place is up, or a tap waits: how often the car itself is asked. */
    private const val LOOK_MS = 300L
    /** The buttons' look brings nothing (they are switched off): the car is asked for the view this often. */
    private const val OWN_MS = 2_000L
    private const val FAR_MS = 3_000L
    /** How old the buttons' look may be. */
    private const val FRESH_MS = 2_500L

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val worker by lazy { java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "camera-cross-tap").apply { isDaemon = true } } }
    private val tap = CameraCross.Tap()
    private var thread: Thread? = null
    @Volatile private var view: Int? = null
    /** Counts the runs: one that was asking the car as it was stopped (a socket hears no interrupt) puts nothing up any more ([put]). */
    @Volatile private var generation = 0

    @Synchronized fun start(context: Context) {
        if (thread?.isAlive == true) return
        val c = context.applicationContext
        val gen = ++generation
        thread = Thread({
            while (!Thread.currentThread().isInterrupted && gen == generation) {
                val wait = runCatching { step(c, gen) }.getOrElse { put(c, null, gen); FAR_MS }
                try { Thread.sleep(wait) } catch (_: InterruptedException) { return@Thread }
            }
        }, "camera-cross").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    @Synchronized fun stop() { generation++; thread?.interrupt(); thread = null; hide() }

    /** The place is up for the view [sent], or gone (null), if the run [gen] is still the one that runs. */
    @Synchronized private fun put(c: Context, sent: Int?, gen: Int) {
        if (gen != generation) return
        if (sent == null) hide() else { view = sent; show(c) }          // (also once more, where Android refused it: [show] looks)
    }

    private var ownAt = Long.MIN_VALUE / 2
    private val props by lazy { listOf(GatedWrites.VIEW_SHOWN, GatedWrites.VIEW_STATUS).map { VhalProps.byName.getValue(it) } }

    /** Which view the car sends, without a question of its own as long as the buttons are looked at anyway. */
    private fun glance(): Int? {
        CarButtonsRunner.viewSent(FRESH_MS)?.let { return it }
        val now = SystemClock.elapsedRealtime()
        if (now - ownAt < OWN_MS || VhalBridge.availableCached() != true) return null
        ownAt = now
        val r = VhalBridge.readBatch(props).map { ClimatePages.intOf((it as? VhalBridge.Result.Ok)?.value, 0..255) }
        return GatedWrites.viewSent(r.getOrNull(0), r.getOrNull(1))
    }

    /** One look; how long until the next. */
    private fun step(c: Context, gen: Int): Long {
        // (without the buttons' service only Driftwood's own screen is known to be in front)
        val free = CameraCross.free(ClimateOverlay.launcher.value, BackButtonService.frontApp.value ?: c.packageName.takeIf { org.oceanlive.nova.update.NovaFront.activityResumed },
            DriveOverlay.showing || BackButtonService.coastUp.value)
        if (!free || VhalBridge.demo() || !CarButtonsRunner.carOn(c)) { put(c, null, gen); forwardAt = null; timing = false; return if (free) FAR_MS else IDLE_MS }
        // (a rear view that is being timed is looked at every time)
        if (view == null && !timing && synchronized(tap) { !tap.waits } && glance().let { it !in CameraCross.VIEWS && it !in CameraCross.REAR }) { forwardAt = null; return IDLE_MS }
        val (r, sent) = GatedWrites.readCamera()
        if (synchronized(tap) { tap.look(sent, SystemClock.elapsedRealtime()) }) { DriveLog.add("camera: the X was tapped, and the car still sends view $sent"); say(c, CameraCross.STILL) }
        val reverse = GatedWrites.inReverse(r) || Driving.reversing(org.oceanlive.nova.Hub.state.value.vehicle)
        val gear = GatedWrites.knownGear(r) != null
        val now = SystemClock.elapsedRealtime()
        forwardAt = if (reverse || !gear) null else forwardAt ?: now
        val look = CameraCross.Look(sent, reverse, gear, sends = GatedWrites.driven(r) || r.flashFlag.let { it == null || it == 0 },
            free = true, upright = LiveCamera.upright(c), rearFor = forwardAt?.let { now - it } ?: 0)
        put(c, sent.takeIf { CameraCross.shows(look) }, gen)
        timing = sent in CameraCross.REAR && forwardAt != null
        return if (view == null && !timing && synchronized(tap) { !tap.waits }) IDLE_MS else LOOK_MS
    }
    /** The rear camera's picture is up out of reverse, and its X waits for [CameraCross.REAR_MS]. */
    @Volatile private var timing = false
    /** The car sends a picture of its own, out of reverse. */
    internal val pictureUp: Boolean get() = view != null || timing
    /** Since when the gear has been known not to be reverse, while a view is looked at. */
    private var forwardAt: Long? = null

    private fun tapped(c: Context) {
        val v = view ?: return
        if (!synchronized(tap) { tap.begin(v, SystemClock.elapsedRealtime()) }) return
        // (a page that is on another view by now stays)
        if (LiveCamera.open.value && LiveCamera.state.value.view.let { it == null || it.side.value == v }) LiveCamera.end()          // Driftwood's page round the picture goes with it
        worker.execute {
            val why = runCatching { SideCamera.cross(v) }.getOrElse { it.message ?: "failed" }
            if (why != null && !why.endsWith(GatedWrites.LIVE_REVERSE)) say(c, "The camera couldn't be closed: ${why.removePrefix("refused: ")}.")
        }
    }

    private fun say(c: Context, words: String) = Messages.show(c, words, MessageIcon.CAMERA)

    // ---- the place itself (main thread) ----

    @Volatile private var window: Pair<WindowManager, View>? = null

    private fun hide() { if (view == null) return; view = null; main.post { drop() } }

    /** Another of Driftwood's windows came up: the place goes back on top of it (BackButtonService). Main thread. */
    fun again() {
        val was = window ?: return
        drop()
        view?.let { show(was.second.context.applicationContext ?: was.second.context) }
    }
    private fun drop() { window?.let { (wm, v) -> runCatching { wm.removeView(v) } }; window = null }

    @SuppressLint("ClickableViewAccessibility")
    private fun show(c: Context) { if (window == null) main.post {
        if (view == null || window != null) return@post
        // over other apps and Driftwood's own windows: in the floating buttons' service where that runs
        val service = BackButtonService.overlayService()
        if (service == null && !Settings.canDrawOverlays(c)) return@post
        val on: Context = service ?: c
        val wm = on.getSystemService(WindowManager::class.java) ?: return@post
        val at = CameraCross.place(DriveSide.rhd)
        val lp = WindowManager.LayoutParams(CameraCross.WIDTH, CameraCross.HEIGHT,
            if (service != null) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSPARENT).apply { gravity = Gravity.TOP or Gravity.START; x = at.left; y = at.top; title = "Driftwood: the X of the car's camera" }
        val v = View(on).apply {
            contentDescription = "Close the car's camera"
            setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_UP) tapped(c); true }
        }
        if (runCatching { wm.addView(v, lp) }.isSuccess) window = wm to v
    } }
}
