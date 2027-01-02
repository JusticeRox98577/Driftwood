package org.oceanlive.nova.icc

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.oceanlive.nova.ui.ChargeAsk
import org.oceanlive.nova.ui.ChargeAskModal
import org.oceanlive.nova.ui.NovaTheme
import org.oceanlive.nova.ui.OreoPanel
import org.oceanlive.nova.ui.Themes

/**
 * "Charging started" (ui/ChargeAsk.kt) in a window of its own over whatever is on the screen, CoastPlay too. In Park only, and never over
 * the car's camera or its lock: it waits for those, and goes when they come. Main thread.
 */
internal object ChargeCard {
    private var service: AccessibilityService? = null
    private var scope: CoroutineScope? = null
    private var view: ComposeView? = null
    private var owner: QuickStrip.Owner? = null

    fun install(s: AccessibilityService) {
        uninstall()
        service = s
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { it.launch {
            ChargeAsk.due.collectLatest { due ->
                hide()          // another charge, another card
                if (due == null) return@collectLatest
                var idle: Long? = null
                while (true) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    idle = if (ChargeAsk.charging() == false) idle ?: now else null
                    // driven off, unplugged, or nobody answered: it doesn't come back later
                    if (ChargeAsk.over(due.since, now, ChargeAsk.stands(), idle?.let { now - it } ?: 0)) { ChargeAsk.done(due); break }
                    if (may()) show(due) else hide()
                    delay(LOOK_MS)
                }
            }
        }
            // the gear, the speed and Driftwood's own camera at once, not at the next look
            it.launch { org.oceanlive.nova.Hub.state.collect { if (view != null && !may()) hide() } }
            it.launch { LiveCamera.open.collect { open -> if (open) hide() } }
            it.launch { SteeringAdjustRunner.session.collect { s -> if (s.active) hide() } }
            it.launch { org.oceanlive.nova.ui.WheelBack.busyState.collect { busy -> if (busy) hide() } }
        }
    }

    fun uninstall() { scope?.cancel(); scope = null; hide(); service = null }

    /** Never over the camera, the lock, or the Stop of a wheel that moves. */
    private fun may() = ChargeAsk.stands() && !LiveCamera.open.value && !OreoPanel.carShowsCamera() && !BackButtonService.lockShowing() &&
        !SteeringAdjustRunner.session.value.active && SteeringAdjustRunner.recallProgress.value == null && !org.oceanlive.nova.ui.WheelBack.busy

    private fun show(ask: ChargeAsk.Ask) {
        val s = service ?: return
        if (view != null) return
        val wm = s.getSystemService(WindowManager::class.java) ?: return
        val o = QuickStrip.Owner()
        Themes.load(s)
        val v = ComposeView(s).apply {
            setViewTreeLifecycleOwner(o); setViewTreeSavedStateRegistryOwner(o); setViewTreeViewModelStoreOwner(o)
            setContent { NovaTheme { androidx.compose.runtime.CompositionLocalProvider(org.oceanlive.nova.ui.LocalDialogsAllowed provides false) { ChargeAskModal(ask.plug) { ChargeAsk.done(ask) } } } }
        }
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT)
        runCatching { wm.addView(v, lp) }.onSuccess { view = v; owner = o; o.resume() }.onFailure { DriveLog.add("charging card: ${it.javaClass.simpleName}") }
    }

    private fun hide() {
        val v = view ?: return
        view = null
        owner?.destroy(); owner = null
        runCatching { service?.getSystemService(WindowManager::class.java)?.removeView(v) }
    }

    private const val LOOK_MS = 150L
}
