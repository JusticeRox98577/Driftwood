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
import org.oceanlive.nova.road.RoadObject
import org.oceanlive.nova.road.RoadSmoother
import org.oceanlive.nova.road.RoadTrack
import org.oceanlive.nova.road.radar.MiniRadarPlace
import org.oceanlive.nova.road.radar.RadarTracks
import org.oceanlive.nova.road.radar.SensorHealth
import org.oceanlive.nova.ui.radar.RadarPalette
import org.oceanlive.nova.ui.radar.RadarRenderer

/**
 * The floating mini radar (owner build only: BuildConfig.OWNER_PREVIEW_FEATURES; off by default, switched in the Road
 * view and Settings): the owner's Road view drawn small in a window over other apps on the main display. Display only:
 * it draws the scene the Road view already reads (RoadData, read-only; subscribing shares the one poller and its read
 * rate), never video, nothing to operate. A tap opens the full Road view.
 *
 * - Where: near the top of the edge opposite the floating buttons, clear of the status bar and the bottom band
 *   ([MiniRadarPlace]); the climate bar has its own display. Moved again when the screen turns.
 * - When: hidden while Driftwood itself is in front (it has the full view), while Driftwood's own drive overlay is up
 *   (it covers this window: no drawing or polling for nothing all drive long) and in Reverse (the camera shows; checked
 *   every frame, so it never sits over the camera).
 * - Cost: a hardware-accelerated window like the other overlays; frames at most ~30 a second while anything moves,
 *   10 a second to look for new data otherwise; nothing (and no polling) while the screen is off or it is hidden.
 */
object MiniRadarOverlay {
    private val main = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var view: MiniRadarView? = null

    /** Whether the owner switched it on (and this is the owner's build). */
    fun wanted(c: Context): Boolean = org.oceanlive.nova.OwnerPreview.enabled && org.oceanlive.nova.ui.MiniRadarPref.enabled(c) &&
        !org.oceanlive.nova.SafeStart.paused

    /** Puts the window up or takes it away, as the setting says (any thread). */
    fun apply(context: Context) {
        val app = context.applicationContext ?: context
        main.post {
            if (wanted(app) && Settings.canDrawOverlays(app)) show(app) else remove()
        }
    }

    /** Call when Driftwood starts on the ICC. */
    fun start(context: Context) { if (org.oceanlive.nova.OwnerPreview.enabled) apply(context) }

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
    private val smoother = RoadSmoother()
    private val tracks = RadarTracks()
    private val leadSpeed = org.oceanlive.nova.ui.RoadText.LeadSpeed()
    private val label = org.oceanlive.nova.ui.LeadLabelCache()
    private val health = SensorHealth.Tracker()
    private var healthNote: String? = null
    private var handle: AutoCloseable? = null
    private var running = false
    private var lastObjects: List<RoadObject>? = null
    private var lastDraw = 0L
    private var lastCheck = 0L
    private var hiddenNow = false
    private var paletteKey = 0L
    private val density = resources.displayMetrics.density
    private val note = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * density; isFakeBoldText = true }
    private val notePill = Paint(Paint.ANTI_ALIAS_FLAG)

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
        if (handle == null && !hiddenNow) handle = RoadData.subscribe()
        Choreographer.getInstance().postFrameCallback(this)
    }

    /** Screen off or gone: no frames, no polling. */
    private fun pause() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
        handle?.close(); handle = null
        smoother.clear(); tracks.clear(); health.reset(); lastObjects = null
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        val now = RoadData.now()
        // hidden (every frame: cheap) while Driftwood itself is in front (it has the full view), under Driftwood's own
        // drive overlay (an accessibility window above this one: it would draw and poll unseen all drive long) or in
        // Reverse (the camera shows)
        val hide = org.oceanlive.nova.update.NovaFront.activityResumed || DriveOverlay.showing ||
            org.oceanlive.nova.car.Driving.reversing(org.oceanlive.nova.Hub.state.value.vehicle)
        if (hide != hiddenNow) {
            hiddenNow = hide
            visibility = if (hide) INVISIBLE else VISIBLE
            MiniRadarOverlay.setTouchable(!hide)
            if (hide) { handle?.close(); handle = null; healthNote = null } else if (handle == null) handle = RoadData.subscribe()
        }
        if (!hide && now - lastCheck >= CHECK_MS) {
            lastCheck = now
            val s = RoadData.scene.value
            healthNote = health.assess(RoadData.raw.value, s.status, s.lanes.valid, s.egoSpeedMps, now, RoadData.periods).note
        }
        var dirty = false
        if (!hiddenNow) {
            val scene = RoadData.scene.value
            if (scene.objects !== lastObjects) {
                lastObjects = scene.objects
                smoother.update(scene.objects, now, RoadTrack.roadFrame(scene.lanes), scene.accPrimaryId, scene.egoSpeedMps)
                dirty = true
            }
            val busy = smoother.busy()
            if (dirty || (busy && now - lastDraw >= FRAME_MS) || now - lastDraw >= REDRAW_MS) invalidate()
            // while moving, the next look after about one 30 fps frame (not every 60 Hz vsync)
            if (busy) Choreographer.getInstance().postFrameCallbackDelayed(this, BUSY_DELAY_MS)
            else Choreographer.getInstance().postFrameCallbackDelayed(this, IDLE_MS)
        } else Choreographer.getInstance().postFrameCallbackDelayed(this, HIDDEN_MS)
    }

    override fun onDraw(canvas: Canvas) {
        val now = RoadData.now()
        lastDraw = now
        val scene = RoadData.scene.value
        val look = org.oceanlive.nova.ui.Themes.current.palette
        val accent = look.accent.toArgb(); val warn = look.warn.toArgb(); val bad = look.bad.toArgb()
        val key = (accent.toLong() shl 32) xor (warn.toLong() shl 16) xor bad.toLong() xor (if (look.light) 1L shl 62 else 0L)
        if (key != paletteKey) { paletteKey = key; renderer.setPalette(RadarPalette.of(look.light, accent, warn, bad)) }
        val shown = smoother.frame(now)
        tracks.update(shown, scene.egoSpeedMps, now)
        var lead: RoadSmoother.Shown? = null
        for (i in shown.indices) if (shown[i].lead) { lead = shown[i]; break }
        val held = leadSpeed.update(lead?.slot, lead?.relSpeedKmh, now, confident = lead?.speedConfident == true)
        renderer.draw(canvas, width.toFloat(), height.toFloat(), scene.lanes, shown, tracks, compact = true, density = density,
            leadLabel = lead?.let { label.text(it.longM, held) })
        healthNote?.let { t ->
            val pad = 6f * density
            val tw = note.measureText(t)
            notePill.color = renderer.palette.pill
            canvas.drawRoundRect(pad, pad, pad + tw + 2 * pad, pad + note.textSize * 1.6f, 9f * density, 9f * density, notePill)
            note.color = renderer.palette.amber
            canvas.drawText(t, 2 * pad, pad + note.textSize * 1.15f, note)
        }
    }

    companion object {
        const val FRAME_MS = 33L
        const val IDLE_MS = 100L
        const val HIDDEN_MS = 500L
        /** The sensor note's assessment. */
        const val CHECK_MS = 500L
        /** The wait before the next frame callback while moving: with the vsync wait after it, about [FRAME_MS]. */
        const val BUSY_DELAY_MS = FRAME_MS - 16L
        /** Redrawn at least this often (the health note, a late scene) even with nothing moving. */
        const val REDRAW_MS = 1_000L
    }
}
