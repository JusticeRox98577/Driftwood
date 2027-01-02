package org.oceanlive.nova.ui

import android.app.ActivityManager
import android.graphics.Rect
import androidx.compose.ui.platform.LocalContext
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.BackButtonService
import org.oceanlive.nova.icc.CoastPlaySwap
import kotlin.math.roundToInt

// This tolerance is for layout only. Never use a near match for task commands.
internal fun fitsPlayer(dx: Int, dy: Int, right: Int, bottom: Int) =
    dx in -2..2 && dy in -2..2 && right in -2..2 && bottom in -2..2

// Oreo keeps covered tasks in the stack as visible. Check the focused application
// window itself. Inspect only a candidate's package, never its text or children.
internal suspend fun frontPlayer(target: Rect): Boolean = playerWindow(target, focused = true) == true

/** Whether CoastPlay has a window in [target], with the focus or without. Null: Android doesn't say. */
internal suspend fun playerSeen(target: Rect): Boolean? = playerWindow(target, focused = false)

private suspend fun playerWindow(target: Rect, focused: Boolean): Boolean? {
    val service = BackButtonService.overlayService() ?: return null
    return withContext(Dispatchers.IO) {
        runCatching {
            val windows = service.windows
            try {
                windows.any { w ->
                    if (focused && !w.isFocused || w.type != AccessibilityWindowInfo.TYPE_APPLICATION) return@any false
                    val b = Rect()
                    w.getBoundsInScreen(b)
                    if (!fitsPlayer(b.left - target.left, b.top - target.top,
                            b.right - target.right, b.bottom - target.bottom)) return@any false
                    val node = w.root ?: return@any false
                    try { node.packageName?.toString() in CoastPlaySwap.PACKAGES }
                    finally { node.recycle() }
                }
            } finally { windows.forEach { it.recycle() } }
        }.getOrNull()
    }
}

@Composable
internal fun ObservePlayer(host: PanelWindow, region: FrameBox, shown: Tab, adopt: (Rect) -> Unit) {
    // Measure exactly as ProjectionSlot does. The decor origin, status inset and
    // density can all change when Oreo moves Driftwood into freeform.
    var measured by remember { mutableStateOf<Rect?>(null) }
    Spacer(Modifier.absoluteOffset(region.x.dp, region.y.dp).size(region.w.dp, region.h.dp)
        .onGloballyPositioned { layout ->
            val pos = layout.positionOnScreen()
            val x = pos.x.roundToInt()
            val y = pos.y.roundToInt()
            measured = Rect(x, y, x + layout.size.width, y + layout.size.height)
        })
    val target = measured ?: return
    val context = LocalContext.current
    val window = LocalWindowInfo.current
    val focused = window.isWindowFocused
    val canShare = shown.supportsPanel()
    val dismissed = host.dismissed
    val onFound by rememberUpdatedState(adopt)
    if (focused && (!canShare || dismissed || !HomeProjection.localPanel())) return
    WhileShown(host, target, shown, focused, dismissed) {
        var attempts = 0
        var nextStackCheck = 0L
        while (host.slot == null && host.dismissed == dismissed && measured == target) {
            if (OreoPanel.entry() != OreoPanel.Entry.BLOCKED) {
                val now = android.os.SystemClock.elapsedRealtime()
                var left = false
                val detected = when {
                    !focused && frontPlayer(target) -> true
                    HomeProjection.localPanel() && now >= nextStackCheck -> {
                        // Never query ADB at the frequency of the focus-change retries.
                        nextStackCheck = now + 5000
                        // Our own launch may still stand in Android's default window: finish that one.
                        if (HomeProjection.unfinished != null && canShare && !dismissed && OreoPanel.usable()) {
                            val answer = OreoPanel.leftInDefault()
                            left = answer == true
                            if (answer == false) HomeProjection.unfinished = null
                        }
                        left || OreoPanel.visiblePanel(host.homeId, target, dismissed || !canShare)
                    }
                    else -> false
                }
                if (detected && measured == target && dismissed == host.dismissed &&
                    host.slot == null && !host.sheetVisible && window.isWindowFocused == focused) {
                    if (canShare) {
                        if (!left) HomeProjection.unfinished = null
                        onFound(target)
                        break
                    }
                    // Map and other full-page views have no cutout. Give a deliberate
                    // fullscreen launch time to expand before bringing our task forward.
                    delay(450)
                    if (!window.isWindowFocused && host.slot == null && !host.sheetVisible &&
                        (!HomeProjection.localPanel() || OreoPanel.parked()) &&
                        OreoPanel.entry() != OreoPanel.Entry.BLOCKED &&
                        (frontPlayer(target) || (HomeProjection.localPanel() &&
                            OreoPanel.visiblePanel(host.homeId, target, true))) &&
                        (!HomeProjection.localPanel() || OreoPanel.parked() && OreoPanel.mayFocus()) &&
                        OreoPanel.entry() != OreoPanel.Entry.BLOCKED) {
                        runCatching {
                            @Suppress("DEPRECATION")
                            context.getSystemService(ActivityManager::class.java).appTasks
                                .singleOrNull { it.taskInfo.id == host.homeId }?.moveToFront()
                        }
                        break
                    }
                }
            }
            delay(if (focused) 5000L else if (++attempts < 4) 220L else 1000L)
        }
    }
}
