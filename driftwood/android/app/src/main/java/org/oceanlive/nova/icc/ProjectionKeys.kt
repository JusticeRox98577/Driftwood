package org.oceanlive.nova.icc

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.FrameLayout

/**
 * The car's keys over a projection app (AutoKit): a 1 x 1, invisible, untouchable window of the buttons service that
 * holds the key focus while such an app is in front, so the keys the car sends to the focused window reach Driftwood
 * (the rules and why: ProjectionFront.kt). Touches never stop at it. Settings, Car buttons, "Keys over AutoKit" (on
 * by default) switches it off. Main thread only.
 */
object ProjectionKeys {
    const val PREF = "projectionKeys"

    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)
    fun enabled(c: Context): Boolean = prefs(c).getBoolean(PREF, true)
    fun setEnabled(c: Context, on: Boolean) { prefs(c).edit().putBoolean(PREF, on).apply() }

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var view: KeyWindow? = null
    /** Until when the window stays away for a Back (elapsedRealtime). */
    private var asideUntil = 0L

    val showing: Boolean get() = view != null

    /** The owner's Back reached the key window (a key, not the floating button): the service hears of it (ownerTapped). */
    var onOwnerBack: (() -> Unit)? = null

    /** Whether it is stepping aside for a Back now. */
    fun aside(): Boolean = SystemClock.elapsedRealtime() < asideUntil

    /** Puts the window up ([want]) or takes it away; called on every front change and from the service's 500 ms watch. */
    fun update(service: AccessibilityService, want: Boolean) {
        if (want && view == null) add(service) else if (!want && view != null) remove(service)
    }

    /**
     * Back while the window has the focus (the floating Back's global action lands on it): the window goes for
     * [ProjectionFront.ASIDE_MS], the app gets the focus back, and [back] (the global Back) runs once it has.
     * Returns false when the window isn't up (the caller does Back itself, as always).
     */
    fun backPast(service: AccessibilityService, back: () -> Unit): Boolean {
        if (view == null) return false
        asideUntil = SystemClock.elapsedRealtime() + ProjectionFront.ASIDE_MS
        remove(service)
        main.postDelayed({ runCatching(back) }, ProjectionFront.BACK_AFTER_MS)
        return true
    }

    /** The service stops: the next one (maybe with other rights) may ask for the window at once. */
    fun stop(service: AccessibilityService) { remove(service); refusedUntil = 0L; refusedLogged = false }

    /** How long after Android refused the window it isn't asked for again. */
    private const val REFUSED_WAIT_MS = 30_000L
    private var refusedUntil = 0L
    private var refusedLogged = false

    private fun add(service: AccessibilityService) {
        // refused a moment ago: asked again only now and then (the service calls every 500 ms), and logged once
        val now = SystemClock.elapsedRealtime()
        if (now < refusedUntil) return
        val wm = service.getSystemService(WindowManager::class.java) ?: return
        val v = KeyWindow(service)
        val lp = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or   // focusable (no FLAG_NOT_FOCUSABLE): the key focus is the point; never a touch
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 0; y = 0; title = "Driftwood car keys over AutoKit" }
        runCatching { wm.addView(v, lp) }
            .onSuccess { view = v; refusedUntil = 0L; refusedLogged = false; DriveLog.add("car keys over the projection app: on (Driftwood holds the key focus, touches go to the app)") }
            .onFailure {
                refusedUntil = now + REFUSED_WAIT_MS
                if (!refusedLogged) {
                    refusedLogged = true
                    DriveLog.add("car keys over the projection app: window refused (${it.javaClass.simpleName}); trying again every ${REFUSED_WAIT_MS / 1000} s")
                }
            }
    }

    private fun remove(service: AccessibilityService) {
        val v = view ?: return
        view = null
        runCatching { service.getSystemService(WindowManager::class.java)?.removeView(v) }
    }

    /** The window's root: the car's keys first through CarButtonsRunner (CarKeyFrame.handle), then by ProjectionFront.route. */
    private class KeyWindow(private val service: AccessibilityService) : FrameLayout(service) {
        init { KeyFocus.watch(this) }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            val taken = CarKeyFrame.handle(context, event, "over AutoKit")
            return when (ProjectionFront.route(taken, event.keyCode)) {
                ProjectionFront.Route.DRIFTWOOD -> true
                ProjectionFront.Route.MEDIA -> {
                    // the app's media session (CarPlay / Android Auto's next, previous, play / pause), as before the window
                    runCatching {
                        (context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager)?.dispatchMediaKeyEvent(KeyEvent(event))
                    }
                    true
                }
                ProjectionFront.Route.BACK -> {
                    if (event.action == KeyEvent.ACTION_UP) {
                        runCatching { onOwnerBack?.invoke() }
                        backPast(service) { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
                    }
                    true
                }
                ProjectionFront.Route.DROP -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                        CarButtonsRunner.keyLog("over AutoKit: key ${event.keyCode} not mapped, dropped")
                    super.dispatchKeyEvent(event)
                }
            }
        }
    }
}
