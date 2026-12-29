package org.oceanlive.nova.ui

import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ProgressBar
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.oceanlive.nova.icc.BackButtonService
import org.oceanlive.nova.icc.LiveCamera

// Home and expanded are separate compositions. Own the fade above both, and
// never capture the phone screen. Only explicit resizes of an existing panel.
@Composable
internal fun PanelResizeEffect(panel: PanelWindow, root: View) {
    val scope = rememberCoroutineScope()
    DisposableEffect(panel, root) {
        var job: Job? = null
        panel.resize = { change ->
            if (job?.isActive != true) {
                val old = panel.slot
                if (old == null) change()
                else job = scope.launch { transition(panel, root, old, change) }
            }
        }
        onDispose {
            job?.cancel()
            panel.resize = { it() }
        }
    }
}

private suspend fun transition(panel: PanelWindow, root: View, old: Rect, change: () -> Unit) {
    val service = BackButtonService.overlayService() ?: return change()
    val wm = service.getSystemService(WindowManager::class.java) ?: return change()
    fun allowed() = root.isShown && !panel.sheetVisible && !panel.dismissed &&
        !LiveCamera.open.value && BackButtonService.overlayService() === service &&
        (if (HomeProjection.localPanel()) OreoPanel.parked() else OreoPanel.entry() != OreoPanel.Entry.BLOCKED)
    if (!allowed() || old.isEmpty) return change()
    val xy = IntArray(2)
    root.getLocationOnScreen(xy)
    val height = xy[1] + root.height - old.top
    if (height < old.height() || old.left < xy[0] || old.right > xy[0] + root.width) return change()
    val cover = FrameLayout(service).apply {
        setBackgroundColor(Color.BLACK)
        alpha = 0f
        isClickable = true // Consume touches while video and input coordinates disagree.
        addView(ProgressBar(service), FrameLayout.LayoutParams(64, 64, Gravity.CENTER))
    }
    val params = WindowManager.LayoutParams(old.width(), height,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        x = old.left
        y = old.top
        title = "Driftwood CoastPlay resize"
    }
    try {
        wm.addView(cover, params)
    } catch (e: RuntimeException) {
        android.util.Log.w("DWResize", "Fade unavailable", e)
        return change()
    }
    android.util.Log.i("DWResize", "Fade from ${old.flattenToString()}")
    try {
        coroutineScope {
            val up = SystemClock.elapsedRealtime()
            // From its first frame on, so that Reverse or a camera takes it away at once, also while it still fades in.
            // The bounds query below can be blocked in Android: the cover goes without waiting for it.
            val watch = launch {
                while (allowed() && SystemClock.elapsedRealtime() - up < COVER_MOST_MS) delay(COVER_LOOK_MS)
                runCatching { wm.removeViewImmediate(cover) }
            }
            try {
                cover.animate().alpha(1f).setDuration(100).start()
                delay(130)
                if (!allowed() || panel.slot != old) return@coroutineScope
                val start = SystemClock.elapsedRealtime()
                change()
                // Accessibility can report bounds nearly a second late. Count that time
                // toward the video handoff. A real first-frame event should replace this.
                withTimeoutOrNull(1750) {
                    while (allowed() && cover.isAttachedToWindow) {
                        val next = panel.slot
                        if (next != null && next != old && frontPlayer(next) && panel.slot == next) {
                            android.util.Log.i("DWResize", "Window confirmed ${next.flattenToString()}")
                            if (next.height() < height && next.top == old.top && cover.isAttachedToWindow) {
                                params.height = next.height()
                                runCatching { wm.updateViewLayout(cover, params) }
                            }
                            delay(remainingFadeWait(SystemClock.elapsedRealtime() - start))
                            break
                        }
                        delay(60)
                    }
                }
                if (allowed() && cover.isAttachedToWindow) {
                    cover.animate().alpha(0f).setDuration(210).start()
                    delay(220)
                }
            } finally { watch.cancel() }
        }
    } finally {
        android.util.Log.i("DWResize", "Fade complete")
        cover.animate().cancel()
        if (cover.parent != null) runCatching { wm.removeViewImmediate(cover) }
    }
}

/** The cover never stays longer than this, whatever Android answers. */
private const val COVER_MOST_MS = 2_130L
/** How often it is asked whether the cover may still stand: not in Reverse, over a camera or out of Park. */
private const val COVER_LOOK_MS = 40L

internal fun remainingFadeWait(elapsedMs: Long) = (1400L - elapsedMs).coerceIn(0L, 1400L)
