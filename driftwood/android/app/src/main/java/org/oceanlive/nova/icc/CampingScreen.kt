package org.oceanlive.nova.icc

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import org.oceanlive.nova.link.Gear

/** The dark screen's timing, pure (CampingCarTest): awake for [AWAKE_MS] after the start, a touch or a warning. */
object CampingScreenLogic {
    const val AWAKE_MS = 30_000L
    fun awakeUntil(now: Long): Long = now + AWAKE_MS
    fun dark(now: Long, awakeUntil: Long): Boolean = now >= awakeUntil
    /** May the screen be black at all: only while camping mode runs, and only in known Park (never over a camera view). */
    fun allowed(active: Boolean, gear: Gear?): Boolean = active && gear == Gear.P
}

/**
 * Camping mode's dark centre screen (icc/CampingMode.kt): a black window over everything at the lowest backlight (over
 * the floating Driftwood and its buttons too while the buttons service runs: icc/CampingWindows.kt). The touch that wakes it is swallowed, so it can't press anything underneath; then the screen stays as it was for 30 s, and
 * longer while it is being used (CampingChip hears touches elsewhere). It looks at camping mode and the gear itself every
 * half second and goes away with either, whatever else went wrong. The head unit's screen isn't really switched off:
 * that isn't something an app can do here.
 */
object CampingScreen {
    private val main = Handler(Looper.getMainLooper())
    private const val TICK_MS = 500L
    private var on = false
    private var keepOn = true
    private var awakeUntil = 0L
    private var app: Context? = null
    private var view: View? = null

    private val tick = object : Runnable {
        override fun run() {
            if (!on) return
            if (!CampingMode.active) { end(); return }
            // a gear reading that is gone for a moment only lights the screen: it goes dark again with Park
            if (CampingScreenLogic.allowed(true, DogMode.gear()) && CampingScreenLogic.dark(SystemClock.elapsedRealtime(), awakeUntil)) attach()
            else detach()
            main.postDelayed(this, TICK_MS)
        }
    }

    /** [keepOn]: the window keeps the head unit's screen from its own time-out (not without the vehicle-data bridge). */
    fun start(context: Context, keepOn: Boolean) {
        main.post {
            app = context.applicationContext ?: context
            this.keepOn = keepOn
            on = true
            awakeUntil = CampingScreenLogic.awakeUntil(SystemClock.elapsedRealtime())
            app?.let { if (!CampingWindows.allowed(it)) DriveLog.add("Camping mode: no overlay permission, the screen can't go dark") }
            main.removeCallbacks(tick); main.post(tick)
        }
    }

    /** A touch, or something to read: the screen as it was for 30 s from now. */
    fun wake() {
        main.post {
            if (!on) return@post
            awakeUntil = CampingScreenLogic.awakeUntil(SystemClock.elapsedRealtime())
            detach()
        }
    }

    fun stop() { main.post { end() } }

    private fun end() { on = false; main.removeCallbacks(tick); detach() }

    private fun attach() {
        if (view != null) return
        val c = app ?: return
        if (!CampingWindows.allowed(c)) return
        val w = c.getSystemService(WindowManager::class.java) ?: return
        val size = DisplayMetrics().also { @Suppress("DEPRECATION") w.defaultDisplay.getRealMetrics(it) }
        val v = View(c).apply {
            setBackgroundColor(Color.BLACK)
            contentDescription = "Screen off for camping mode. Touch to wake it"
            setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) wake(); true }
        }
        val lp = WindowManager.LayoutParams(
            size.widthPixels, size.heightPixels,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,     // CampingWindows sets it
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_FULLSCREEN or
                (if (keepOn) WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON else 0),
            PixelFormat.OPAQUE,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF        // 0: the lowest backlight
            title = "Driftwood camping dark screen"
        }
        if (CampingWindows.add(c, v, lp, CampingWindows.Level.DARK)) view = v
    }

    private fun detach() {
        view?.let { CampingWindows.remove(it) }
        view = null
    }
}
