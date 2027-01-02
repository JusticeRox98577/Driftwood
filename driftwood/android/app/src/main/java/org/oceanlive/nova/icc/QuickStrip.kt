package org.oceanlive.nova.icc

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.oceanlive.nova.ui.LocalHardware
import org.oceanlive.nova.ui.NovaTheme
import org.oceanlive.nova.ui.OpenTab
import org.oceanlive.nova.ui.QsController
import org.oceanlive.nova.ui.QsGesture
import org.oceanlive.nova.ui.QuickNotes
import org.oceanlive.nova.ui.QuickSettingsLive
import org.oceanlive.nova.ui.QuickSettingsPrefs
import org.oceanlive.nova.ui.Themes

/**
 * Quick settings over other apps on the Ocean's ICC (no SystemUI, so no shade of its own): a thin invisible strip along
 * the middle of the top edge, in the buttons service's own window (BackButtonService, like its floating buttons and the
 * drive overlay). A pull down from it opens Driftwood's quick settings sheet (ui/QuickSettings.kt) over whatever app
 * is in front. Everything else that starts on the strip (a tap, a long press, a sideways swipe) is given back to the app
 * underneath: the strip steps aside for a moment and the same touch is played again with Android's accessibility
 * gestures (dispatchGesture), so the apps' own buttons near the top still work.
 *
 * Not while Driftwood itself is in front or floating (its own swipe band does it there), not in Reverse (the camera must
 * show, as for the drive overlay: the gear is watched, so the sheet goes the moment R is engaged), not over the car's
 * driving lock (Driftwood's drive overlay is what shows through the lock, with its own band), not over CoastPlay or
 * another projection app such as AutoKit (CarPlay and Android Auto need every touch live, at once), and only while Settings,
 * Quick settings, "Swipe down" and "Over other apps" are on.
 *
 * It must never swallow an app's taps: without the gesture capability (Android 8.1 can keep the service's old info
 * until it is turned off and on) it is never put up, and once a played-again touch fails (Android refuses it, or cancels
 * two in a row) it comes down until the service restarts, with a line in the drive log. So a broken replay costs one tap.
 * Touches that start on the strip reach the app when the finger lifts (a long press or a drag there plays back then).
 */
object QuickStrip {
    /** The strip's height: thin, so taps near the top of apps still land on them (they're played again anyway). */
    const val STRIP_DP = 20
    /** Its width: the middle of the top edge, clear of the corners where apps keep Back and menus. */
    const val WIDTH_SHARE = .5f
    const val MIN_WIDTH_DP = 320

    /**
     * Pure: whether the strip is up. [lock]: the car's driving lock is in front. [gestures]: the service can play
     * touches again (and none has failed yet). [coast]: CoastPlay is in front, chosen or showing its drive window:
     * never over CarPlay or Android Auto, whose screen needs every touch live (and CoastPlay has its own way back).
     */
    fun wanted(swipe: Boolean, overApps: Boolean, novaInFront: Boolean, overlayShowing: Boolean, reverse: Boolean, sheetOpen: Boolean,
               lock: Boolean = false, gestures: Boolean = true, coast: Boolean = false): Boolean =
        swipe && overApps && !novaInFront && !overlayShowing && !reverse && !sheetOpen && !lock && gestures && !coast

    /**
     * Pure: whether the strip gives up after a played-again touch: Android refused it ([sent] false), or cancelled
     * [cancelsInARow] of them in a row (one cancel is normal: a real touch arriving cancels an injected one).
     */
    fun replayBroken(sent: Boolean, cancelsInARow: Int): Boolean = !sent || cancelsInARow >= 2

    /** Pure: the strip's width in px on a screen [screenPx] wide. */
    fun widthPx(screenPx: Int, density: Float): Int =
        maxOf((screenPx * WIDTH_SHARE).toInt(), (MIN_WIDTH_DP * density).toInt()).coerceAtMost(screenPx)

    /** Pure: a played-again touch lasts as long as the real one did (a long press stays one), within Android's limits. */
    fun replayMs(heldMs: Long): Long = heldMs.coerceIn(1L, 5_000L)

    private var service: AccessibilityService? = null
    // lazy: the pure parts above are unit-tested without Android
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var strip: View? = null
    private var sheet: ComposeView? = null
    private var owner: Owner? = null
    private var controller: QsController? = null
    private var stepAside = false
    /** Counts the steps aside, so an old one's timer never ends a newer one. */
    private var stepAsides = 0
    /** Played-again touches Android cancelled since the last that completed. */
    private var cancelsInARow = 0
    /** A replay failed: no strip until the service restarts. */
    private var broken = false
    private var noGestureLogged = false
    private var scope: CoroutineScope? = null

    /** Call from the service's onServiceConnected (main thread). */
    fun install(s: AccessibilityService) {
        uninstall()
        service = s
        broken = false; cancelsInARow = 0; noGestureLogged = false
        QuickNotes.load(s)
        main.post(tick)
        // Reverse: the sheet and the strip go the moment R is engaged, not at the next tick (the camera must show)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { sc ->
            sc.launch {
                org.oceanlive.nova.Hub.state.map { org.oceanlive.nova.car.Driving.reversing(it.vehicle) }.distinctUntilChanged().collect { r ->
                    if (r) { hideSheet(); removeStrip() }
                }
            }
        }
    }

    /** Call when the service goes away. */
    fun uninstall() {
        main.removeCallbacks(tick)
        scope?.cancel(); scope = null
        hideSheet()
        removeStrip()
        dragging = false; stepAside = false
        service = null
    }

    /** Whether the running service may play touches (canPerformGestures, as Android has it now). */
    private fun canGesture(s: AccessibilityService): Boolean = runCatching {
        ((s.serviceInfo?.capabilities ?: 0) and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES) != 0
    }.getOrDefault(false)

    /** A played-again touch failed: the strip comes down for good (until the service restarts), so no more taps are lost. */
    private fun giveUp(why: String) {
        if (broken) return
        broken = true
        removeStrip()
        DriveLog.add("-> quick settings strip off over apps: $why (the pull from the top still works inside Driftwood)")
    }

    /** Whether the sheet is up over other apps (the floating Back closes it first). */
    fun sheetOpen(): Boolean = sheet != null

    /** Closes the sheet (the floating Back or Home). True when one was open. */
    fun close(): Boolean {
        val c = controller ?: return false
        main.post { c.close() }
        return true
    }

    private val tick = object : Runnable {
        override fun run() {
            val s = service ?: return
            val reverse = org.oceanlive.nova.car.Driving.reversing(org.oceanlive.nova.Hub.state.value.vehicle)
            // the camera must show: never over it
            if (reverse && sheet != null) hideSheet()
            val gestures = canGesture(s)
            if (!gestures && !noGestureLogged && QuickSettingsPrefs.overApps(s).value) {
                noGestureLogged = true
                DriveLog.add("quick settings strip: not over apps yet (the buttons service can't play touches; turn it off and on in Accessibility)")
            }
            val want = wanted(
                QuickSettingsPrefs.swipe(s).value, QuickSettingsPrefs.overApps(s).value,
                novaInFront = BackButtonService.frontPackage == s.packageName, overlayShowing = DriveOverlay.showing,
                reverse = reverse, sheetOpen = sheet != null,
                lock = BackButtonService.lockShowing(), gestures = gestures && !broken,
                // AutoKit (a projection app, ProjectionFront.kt) the same as CoastPlay: CarPlay needs every touch live
                coast = BackButtonService.frontPackage in CoastPlaySwap.PACKAGES || BackButtonService.coastActive() ||
                    ProjectionFront.isProjection(BackButtonService.frontPackage),
            )
            // a finger pulling the sheet keeps the strip, except in Reverse
            if (want && strip == null) addStrip(s) else if (!want && strip != null && (!dragging || reverse)) removeStrip()
            else strip?.let { v -> resize(s, v) }
            main.postDelayed(this, 1000)
        }
    }

    private var dragging = false

    private fun lp(s: AccessibilityService) = WindowManager.LayoutParams(
        widthPx(s.resources.displayMetrics.widthPixels, s.resources.displayMetrics.density),
        (STRIP_DP * s.resources.displayMetrics.density).toInt(),
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; x = 0; y = 0 }

    private fun resize(s: AccessibilityService, v: View) {
        val lp = v.layoutParams as? WindowManager.LayoutParams ?: return
        val w = widthPx(s.resources.displayMetrics.widthPixels, s.resources.displayMetrics.density)
        if (lp.width != w) { lp.width = w; runCatching { s.getSystemService(WindowManager::class.java)?.updateViewLayout(v, lp) } }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addStrip(s: AccessibilityService) {
        val wm = s.getSystemService(WindowManager::class.java) ?: return
        val density = s.resources.displayMetrics.density
        // a small faint pill at its middle shows where to pull (light with a dark edge: seen over maps and music alike)
        val v = object : View(s) {
            private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x8CFFFFFF.toInt() }
            private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40000000; style = Paint.Style.STROKE; strokeWidth = density }
            private val r = RectF()
            override fun onDraw(c: Canvas) {
                val w = 40 * density; val h = 4 * density
                r.set((width - w) / 2f, 6 * density, (width + w) / 2f, 6 * density + h)
                c.drawRoundRect(r, h / 2, h / 2, fill); c.drawRoundRect(r, h / 2, h / 2, line)
            }
        }.apply {
            contentDescription = "Swipe down for quick settings"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val g = QsGesture()
        // the touch so far, in screen px and ms, to play again when it isn't a pull down
        val xs = ArrayList<Float>(); val ys = ArrayList<Float>(); val ts = ArrayList<Long>()
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    xs.clear(); ys.clear(); ts.clear()
                    xs += e.rawX; ys += e.rawY; ts += e.eventTime
                    g.down(e.rawY / density, e.eventTime)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (xs.size < 64) { xs += e.rawX; ys += e.rawY; ts += e.eventTime }
                    val was = g.phase
                    val phase = g.move((e.rawX - xs[0]) / density, (e.rawY - ys[0]) / density, e.eventTime)
                    if (phase == QsGesture.Phase.DRAGGING) {
                        if (was != QsGesture.Phase.DRAGGING) { dragging = true; showSheet(s) }
                        controller?.follow(g.pullDp)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    xs += e.rawX; ys += e.rawY; ts += e.eventTime
                    val r = if (e.actionMasked == MotionEvent.ACTION_UP) g.up(e.eventTime) else g.cancel()
                    dragging = false
                    when (r) {
                        QsGesture.Release.OPEN -> { controller?.release(true); removeStrip() }
                        QsGesture.Release.FALL_BACK -> controller?.release(false)
                        QsGesture.Release.PASS -> if (e.actionMasked == MotionEvent.ACTION_UP) replay(s, v, xs.toList(), ys.toList(), ts.first(), ts.last())
                    }
                }
            }
            true
        }
        runCatching { wm.addView(v, lp(s)) }.onSuccess {
            strip = v
            // the floating Back, Home and the rest back above it: the owner may have dragged them to the top middle
            BackButtonService.raiseFloating()
        }
    }

    private fun removeStrip() {
        // a touch cut off by the removal never sends its cancel here
        dragging = false; stepAside = false
        val v = strip ?: return
        strip = null
        runCatching { service?.getSystemService(WindowManager::class.java)?.removeView(v) }
    }

    /**
     * Plays a touch the strip took (a tap, a long press, a swipe that wasn't a pull down) again on the app underneath:
     * the strip stops taking touches for the moment, the same path is sent as an accessibility gesture, then it takes
     * them again.
     */
    private fun replay(s: AccessibilityService, v: View, xs: List<Float>, ys: List<Float>, from: Long, to: Long) {
        if (stepAside) return
        val wm = s.getSystemService(WindowManager::class.java) ?: return
        val lp = v.layoutParams as? WindowManager.LayoutParams ?: return
        val path = Path().apply {
            moveTo(xs[0].coerceAtLeast(0f), ys[0].coerceAtLeast(0f))
            // a tap stays a tap: only a real movement becomes a stroke
            val moved = xs.indices.any { kotlin.math.abs(xs[it] - xs[0]) + kotlin.math.abs(ys[it] - ys[0]) > 2f }
            if (moved) for (i in 1 until xs.size) lineTo(xs[i].coerceAtLeast(0f), ys[i].coerceAtLeast(0f))
        }
        val ms = replayMs(to - from)
        stepAside = true
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        runCatching { wm.updateViewLayout(v, lp) }
        // for this touch only: a later touch's step aside is not ended by this one's timer
        val mine = ++stepAsides
        val back = Runnable {
            if (!stepAside || mine != stepAsides) return@Runnable
            stepAside = false
            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            if (strip === v) runCatching { wm.updateViewLayout(v, lp) }
        }
        // the window change reaches the input system a moment later: the touch is sent once it has, and the strip comes
        // back when Android says the touch is done (or after it at the latest)
        main.postDelayed({
            if (strip !== v) { main.post(back); return@postDelayed }
            val sent = runCatching {
                s.dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build(),
                    object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(d: GestureDescription?) { cancelsInARow = 0; main.post(back) }
                        override fun onCancelled(d: GestureDescription?) {
                            cancelsInARow++
                            main.post(back)
                            if (replayBroken(true, cancelsInARow)) giveUp("Android cancelled $cancelsInARow played-again touches in a row")
                        }
                    }, main)
            }.getOrDefault(false)
            main.postDelayed(back, if (sent) ms + 600 else 0)
            if (replayBroken(sent, cancelsInARow)) giveUp("Android refused to play a touch again")
        }, STEP_ASIDE_MS)
    }

    /** How long the strip waits after stepping aside before it plays a touch again. */
    const val STEP_ASIDE_MS = 50L

    /** The sheet's own full-screen window over everything (and the floating buttons back above it, so Back closes it). */
    private fun showSheet(s: AccessibilityService) {
        if (sheet != null) return
        val wm = s.getSystemService(WindowManager::class.java) ?: return
        val o = Owner().also { owner = it }
        Themes.load(s)
        val c = QsController(onClosed = { main.post { hideSheet() } })
        controller = c
        val hardware = org.oceanlive.nova.Demo.hardwarePresent(s)
        val v = ComposeView(s).apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setViewTreeViewModelStoreOwner(o)
            setContent {
                NovaTheme {
                    CompositionLocalProvider(LocalHardware provides hardware, org.oceanlive.nova.ui.LocalDialogsAllowed provides false) {
                        QuickSettingsLive(c) { tab ->
                            LiveCamera.leave()                  // the Cameras page lies over every tab
                            OpenTab.flow.value = tab
                            BackButtonService.showNovaAnywhere("quick settings: ${tab.label}")
                        }
                    }
                }
            }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        runCatching { wm.addView(v, lp) }.onSuccess {
            sheet = v; o.resume()
            // the floating buttons back above it, so Back closes it (the finger pulling it down stays with the strip)
            BackButtonService.raiseFloating()
        }.onFailure { owner = null; controller = null }
    }

    private fun hideSheet() {
        val v = sheet ?: return
        sheet = null; controller = null
        owner?.destroy(); owner = null
        runCatching { service?.getSystemService(WindowManager::class.java)?.removeView(v) }
    }

    /** What Compose needs from an activity, for a window that has none. */
    internal class Owner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this).also { it.performRestore(null) }
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
        override val viewModelStore = ViewModelStore()
        fun resume() { registry.currentState = Lifecycle.State.RESUMED }
        fun destroy() { registry.currentState = Lifecycle.State.DESTROYED; viewModelStore.clear() }
    }
}
