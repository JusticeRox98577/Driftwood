package org.oceanlive.nova.icc

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import androidx.compose.ui.graphics.toArgb
import org.oceanlive.nova.road.RoadData
import org.oceanlive.nova.road.RoadSmoother
import org.oceanlive.nova.road.radar.MiniRadarPlace
import org.oceanlive.nova.road.radar.RadarTracks
import org.oceanlive.nova.road.radar.SensorHealth
import org.oceanlive.nova.ui.radar.RadarPalette
import org.oceanlive.nova.ui.radar.RadarRenderer

/**
 * The floating mini radar (off by default, switched in the Road view and Settings): the Road view drawn small in a window
 * over other apps on the main display. Display only:
 * it draws the scene the Road view already reads (RoadData, read-only; subscribing shares the one poller and its read
 * rate), never video, nothing to operate. A tap opens the full Road view.
 *
 * - Where: near the top of the edge opposite the floating buttons, clear of the status bar and the bottom band
 *   ([MiniRadarPlace]); the climate bar has its own display. Moved again when the screen turns.
 * - When: hidden while Driftwood itself is in front (it has the full view), over CoastPlay, on a page or the whole screen, while Driftwood's own drive overlay is up
 *   (it covers this window: no drawing or polling for nothing all drive long) and in Reverse (the camera shows; checked
 *   every frame, so it never sits over the camera).
 * - Cost: a hardware-accelerated window like the other overlays; drawn at most ~30 times a second and only when
 *   something in it would look different (ui/RoadFrames.kt), a look 10 times a second otherwise; nothing (and no
 *   polling) while the screen is off or it is hidden.
 */
object MiniRadarOverlay {
    private val main = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var view: MiniRadarView? = null

    /** Whether the driver switched it on. */
    fun wanted(c: Context): Boolean = org.oceanlive.nova.ui.MiniRadarPref.enabled(c) && !org.oceanlive.nova.SafeStart.paused

    /** Puts the window up or takes it away, as the setting says (any thread). */
    fun apply(context: Context) {
        val app = context.applicationContext ?: context
        main.post {
            if (wanted(app) && Settings.canDrawOverlays(app)) show(app) else remove()
        }
    }

    /** Call when Driftwood starts on the ICC. */
    fun start(context: Context) = apply(context)

    fun stop() = main.post { remove() }

    private fun remove() {
        view?.let { v -> runCatching { wm?.removeView(v) } }
        view = null
    }

    private fun show(c: Context) {
        if (view != null) return
        val w = c.getSystemService(WindowManager::class.java) ?: return
        wm = w
        val spot = spot(c)
        val lp = WindowManager.LayoutParams(
            spot.w, spot.h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; x = spot.x; y = spot.y; title = "Driftwood mini radar" }
        val v = MiniRadarView(c)
        if (runCatching { w.addView(v, lp) }.isSuccess) view = v
    }

    /**
     * Hidden (Driftwood in front, Reverse): the window lets every touch through to what is under it, so the corner it
     * sits in keeps working; shown again: it takes its taps (open the Road view).
     */
    internal fun setTouchable(on: Boolean) {
        val v = view ?: return
        val lp = v.layoutParams as? WindowManager.LayoutParams ?: return
        val flags = if (on) lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            else lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (flags == lp.flags) return
        lp.flags = flags
        runCatching { wm?.updateViewLayout(v, lp) }
    }

    /** The screen turned (or the floating buttons moved): back to its spot. */
    internal fun replace(c: Context) {
        val v = view ?: return
        val lp = v.layoutParams as? WindowManager.LayoutParams ?: return
        val s = spot(c)
        lp.x = s.x; lp.y = s.y; lp.width = s.w; lp.height = s.h
        runCatching { wm?.updateViewLayout(v, lp) }
    }

    private fun spot(c: Context): MiniRadarPlace.Spot {
        val m = c.resources.displayMetrics
        val landscape = m.widthPixels > m.heightPixels
        val sb = c.resources.getIdentifier("status_bar_height", "dimen", "android").takeIf { it != 0 }
            ?.let { runCatching { c.resources.getDimensionPixelSize(it) }.getOrNull() } ?: 0
        val bottom = if (landscape) 0 else runCatching { AppMargin.px(c) }.getOrDefault(0)
        // the floating buttons' edge: the saved anchor (BackButtonService), else the driver's edge
        val anchor = FloatingGroup.decode(c.getSharedPreferences("back_button", Context.MODE_PRIVATE)
            .getString(BackButtonService.ANCHOR, null)) ?: FloatingGroup.defaultAnchor(DriveSide.rhd)
        val column = Math.round(BUTTONS_COLUMN_DP * m.density)
        return MiniRadarPlace.spot(m.widthPixels, m.heightPixels, m.density, sb, bottom,
            buttonsOnLeft = anchor.side == FloatingGroup.Side.LEFT, buttonsColumnPx = column)
    }

    /** The floating buttons' column with its margins (dp): wider than the buttons themselves. */
    private const val BUTTONS_COLUMN_DP = 96
}

/** The mini radar's view: the shared renderer, compact, with a small sensor note when one isn't reporting. */
@SuppressLint("ViewConstructor")
internal class MiniRadarView(context: Context) : View(context), Choreographer.FrameCallback {
    private val renderer = RadarRenderer()
    private val tracks = RadarTracks()
    private val frames = org.oceanlive.nova.ui.RoadFrames(RoadSmoother(), tracks)
    private val health = SensorHealth.Tracker()
    private var healthNote: String? = null
    private var handle: AutoCloseable? = null
    private var running = false
    private var lastCheck = 0L
    /** CoastPlay is on this car; looked at again now and then, as it may come or go. */
    private var coastPlay = false
    private var coastAt: Long? = null
    private fun coastPlay(now: Long): Boolean {
        if (coastAt.let { it == null || now - it >= COAST_MS }) { coastAt = now; coastPlay = runCatching { CoastPlaySwap.installed(context.packageManager) }.getOrNull() != null }
        return coastPlay
    }
    /** The app in front; Android's chooser and its like are left out of [BackButtonService.frontApp], so the window in use is asked as well, now and then. */
    @Volatile private var used: String? = null
    private var usedAt: Long? = null
    /** When that was last answered. */
    @Volatile private var answeredAt: Long? = null
    private val asking = java.util.concurrent.atomic.AtomicBoolean(false)
    private fun front(now: Long): String? {
        if (usedAt.let { it == null || now - it >= FRONT_MS } && asking.compareAndSet(false, true)) {
            usedAt = now
            runCatching { LOOKS.execute { try {
                val said = BackButtonService.usedPackage(); used = said
                if (MiniRadarPlace.answers(said, BackButtonService.overlayService() != null)) answeredAt = RoadData.now()
            } finally { asking.set(false) } } }.onFailure { asking.set(false) }
        }
        return used?.takeIf { MiniRadarPlace.ofAndroid(it) } ?: BackButtonService.frontApp.value
    }
    /** What the last picture was drawn with, beside the road users. */
    private var drawnLanes: org.oceanlive.nova.road.Lanes? = null
    private var drawnNote: String? = null
    private var hiddenNow = false
    /** When it last had to be away: it comes back only once that is over for good, not between two screens. */
    private var awayAt = RoadData.now()
    private var paletteKey = 0L
    private val density = resources.displayMetrics.density
    private val note = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * density; isFakeBoldText = true }
    private val notePill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val guess = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10f * density }

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == Intent.ACTION_SCREEN_OFF) pause() else if (i.action == Intent.ACTION_SCREEN_ON) resume()
        }
    }

    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, 18f * density) }
        }
        clipToOutline = true
        elevation = 6f * density
        contentDescription = "Mini radar: what driver assist sees. Tap for the Road view"
        setOnClickListener {
            org.oceanlive.nova.ui.openDriftwoodAt(context, org.oceanlive.nova.ui.Tab.ROAD, null)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        runCatching { context.registerReceiver(screen, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) }) }
        val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        if (pm?.isInteractive != false) resume()
    }

    override fun onDetachedFromWindow() {
        pause()
        runCatching { context.unregisterReceiver(screen) }
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        post { MiniRadarOverlay.replace(context) }
    }

    /** Polling (shared) and frames on. */
    private fun resume() {
        if (running) return
        running = true
        org.oceanlive.nova.ui.RoadSidesPref.apply(context)
        if (handle == null && !hiddenNow) handle = RoadData.subscribe()
        Choreographer.getInstance().postFrameCallback(this)
    }

    /** Screen off or gone: no frames, no polling. */
    private fun pause() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
        handle?.close(); handle = null
        frames.clear(); health.reset()
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        val now = RoadData.now()
        // hidden (every frame: cheap) while Driftwood itself is in front (it has the full view), under Driftwood's own
        // drive overlay (an accessibility window above this one: it would draw and poll unseen all drive long) or in
        // Reverse (the camera shows)
        val away = MiniRadarPlace.away(org.oceanlive.nova.update.NovaFront.activityResumed, DriveOverlay.showing,
            org.oceanlive.nova.car.Driving.reversing(org.oceanlive.nova.Hub.state.value.vehicle),
            BackButtonService.panelInView() || BackButtonService.frontApp.value in CoastPlaySwap.PACKAGES ||
                // without the buttons service nobody says which app is in front: it might be CoastPlay
                BackButtonService.overlayService() == null && coastPlay(now), front(now))
        if (away) awayAt = now
        val hide = away || now - awayAt < SHOW_AFTER_MS
        if (hide != hiddenNow) {
            hiddenNow = hide
            visibility = if (hide) INVISIBLE else VISIBLE
            if (hide) { handle?.close(); handle = null; healthNote = null } else if (handle == null) handle = RoadData.subscribe()
        }
        // (no tap while nobody answers what is in front: it may be meant for Android's chooser)
        MiniRadarOverlay.setTouchable(MiniRadarPlace.takesTaps(hide, answeredAt, now))
        if (!hide && now - lastCheck >= CHECK_MS) {
            lastCheck = now
            val s = RoadData.scene.value
            healthNote = health.assess(RoadData.raw.value, s.status, s.lanes.valid, s.egoSpeedMps, now, RoadData.periods).note
        }
        if (!hiddenNow) {
            val scene = RoadData.scene.value
            frames.feed(scene, now)
            val moved = frames.step(now)
            if (moved || scene.lanes != drawnLanes || healthNote != drawnNote || lookKey() != paletteKey) invalidate()
            // while moving, the next look after about one 30 fps frame (not every 60 Hz vsync)
            if (frames.nextLookMs(moved) == org.oceanlive.nova.ui.RoadFrames.NEXT_MS) Choreographer.getInstance().postFrameCallbackDelayed(this, org.oceanlive.nova.ui.RoadFrames.NEXT_MS)
            else Choreographer.getInstance().postFrameCallbackDelayed(this, IDLE_MS)
        } else Choreographer.getInstance().postFrameCallbackDelayed(this, HIDDEN_MS)
    }

    /** The look's colours that the picture is painted in, as one number. */
    private fun lookKey(): Long {
        val look = org.oceanlive.nova.ui.Themes.current.palette
        return (look.accent.toArgb().toLong() shl 32) xor (look.warn.toArgb().toLong() shl 16) xor look.bad.toArgb().toLong() xor
            (if (look.light) 1L shl 62 else 0L)
    }

    override fun onDraw(canvas: Canvas) {
        val lanes = RoadData.scene.value.lanes
        drawnLanes = lanes; drawnNote = healthNote
        val key = lookKey()
        if (key != paletteKey) {
            paletteKey = key
            val look = org.oceanlive.nova.ui.Themes.current.palette
            renderer.setPalette(RadarPalette.of(look.light, look.accent.toArgb(), look.warn.toArgb(), look.bad.toArgb()))
        }
        renderer.draw(canvas, width.toFloat(), height.toFloat(), lanes, frames.shown, tracks, compact = true, density = density,
            leadLabel = frames.label)
        renderer.camera?.let { frames.focalPx = it.focalPx }
        healthNote?.let { t ->
            val pad = 6f * density
            val tw = note.measureText(t)
            notePill.color = renderer.palette.pill
            canvas.drawRoundRect(pad, pad, pad + tw + 2 * pad, pad + note.textSize * 1.6f, 9f * density, 9f * density, notePill)
            note.color = renderer.palette.amber
            canvas.drawText(t, 2 * pad, pad + note.textSize * 1.15f, note)
        }
        // small and quiet in the corner beside our car
        org.oceanlive.nova.ui.RoadText.GUESS?.let { t ->
            guess.color = renderer.palette.text
            canvas.drawText(t, width - 10f * density - guess.measureText(t), height - 9f * density, guess)
        }
    }

    companion object {
        const val IDLE_MS = 100L
        const val HIDDEN_MS = 500L
        const val SHOW_AFTER_MS = 1_000L
        /** The sensor note's assessment. */
        const val CHECK_MS = 500L
        const val COAST_MS = 15_000L
        const val FRONT_MS = 500L
        /** One at a time, and never the thread that draws. */
        val LOOKS: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "mini-radar-front").apply { isDaemon = true } }
    }
}
