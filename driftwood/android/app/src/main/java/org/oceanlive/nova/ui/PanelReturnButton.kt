package org.oceanlive.nova.ui

import android.graphics.PixelFormat
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import org.oceanlive.nova.icc.BackButtonService
import org.oceanlive.nova.icc.LiveCamera
import kotlin.math.roundToInt

internal fun returnButtonFits(left: Int, top: Int, right: Int, bottom: Int, panelTop: Int) =
    left >= 0 && top >= 0 && right > left && bottom > top && bottom <= panelTop

// Oreo uses the display density for its 30dp resize area. The cockpit may
// scale Compose separately. Round up and keep the last pixel inside Home.
internal fun returnButtonClearance(density: Float, protected: Boolean): Int =
    if (protected) 0 else kotlin.math.ceil(30f * density).toInt() + 1

// Oreo extends the freeform resize handle above the visible player. Put the
// button's exact touch bounds above it. Keep the original for accessibility
// and as a fallback when Driftwood has focus or overlays are unavailable.
@Composable
internal fun PanelReturnButton(
    label: String,
    before: (@Composable () -> Unit)? = null,
    after: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    var bounds by remember { mutableStateOf<Rect?>(null) }
    val source = LocalView.current
    val focused = LocalWindowInfo.current.isWindowFocused
    var service by remember { mutableStateOf(BackButtonService.overlayService()) }
    var unavailable by remember { mutableStateOf(false) }
    val clearance = returnButtonClearance(source.resources.displayMetrics.density, service != null && !unavailable)
    // Center the profile and button together above Oreo's resize strip.
    Row(Modifier.padding(bottom = with(LocalDensity.current) { clearance.toDp() }),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        before?.invoke()
        BigButton(label, true, Modifier.onGloballyPositioned {
            val p = it.positionOnScreen()
            if (p.isSpecified) {
                val x = p.x.roundToInt()
                val y = p.y.roundToInt()
                bounds = Rect(x, y, x + it.size.width, y + it.size.height)
            }
        }, height = 56.dp, onClick = onClick)
        after?.invoke()
    }
    val currentClick by rememberUpdatedState(onClick)
    val b = bounds ?: return
    val host = LocalPanelWindow.current ?: return
    val slot = host.exposedSlot ?: return
    val camera by LiveCamera.open.collectAsState()
    if (camera || host.dismissed || !returnButtonFits(b.left, b.top, b.right, b.bottom, slot.top)) return
    var player by remember(slot, focused) { mutableStateOf(false) }
    LaunchedEffect(slot, focused) {
        while (!focused) {
            val current = BackButtonService.overlayService()
            if (current !== service) { service = current; unavailable = false }
            player = current != null && frontPlayer(slot)
            kotlinx.coroutines.delay(500)
        }
    }
    if (!player || unavailable) return
    val overlay = service ?: return
    val wm = overlay.getSystemService(WindowManager::class.java) ?: return
    val parent = rememberCompositionContext()
    DisposableEffect(b, label, slot, overlay, source, parent) {
        val mirror = ComposeView(source.context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setViewTreeLifecycleOwner(source.findViewTreeLifecycleOwner())
            setViewTreeSavedStateRegistryOwner(source.findViewTreeSavedStateRegistryOwner())
            setParentCompositionContext(parent)
            setContent {
                CompositionLocalProvider(LocalDialogsAllowed provides false) {
                    BigButton(label, true, height = 56.dp) {
                        if (host.exposedSlot == slot && !host.dismissed && !LiveCamera.open.value &&
                            source.isShown && BackButtonService.overlayService() === overlay) currentClick()
                    }
                }
            }
        }
        val params = WindowManager.LayoutParams(b.width(), b.height(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = b.left
            y = b.top
            title = "Driftwood panel return"
        }
        runCatching { wm.addView(mirror, params) }.onFailure { unavailable = true; android.util.Log.w("DWPanel","Return overlay unavailable",it) }
        onDispose {
            if (mirror.parent != null) runCatching { wm.removeViewImmediate(mirror) }
            mirror.disposeComposition()
        }
    }
}
