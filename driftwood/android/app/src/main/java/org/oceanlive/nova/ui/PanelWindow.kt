package org.oceanlive.nova.ui

import android.app.Activity
import android.app.ActivityManager
import android.graphics.Rect
import android.graphics.Region
import android.view.ViewTreeObserver
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import org.oceanlive.nova.icc.LiveCamera
import java.lang.reflect.Proxy

/** Only used in the API 27 freeform test. Keep the Home card transparent to both paint and input
 * when a tap elsewhere brings the launcher above CoastPlay in the freeform stack. */
internal class PanelWindow(val activity: Activity) {
    val homeId = activity.taskId
    // One-shot handoff to Home after verifying the existing player was resized.
    var returned: Rect? = null
    var observed: Rect? = null
    // Android may still list a covered freeform task as visible after Hide CoastPlay.
    var dismissed by mutableStateOf(false)
    fun dismiss(close: (Boolean) -> Unit) {
        observed = null
        dismissed = true
        returned = null
        org.oceanlive.nova.icc.BackButtonService.panelDismissed()
        close(false)
    }
    // A freeform player is a separate Android task. Removing the hole alone
    // cannot put our other pages above it if the player still has focus.
    // Explicit handoffs take the fast path. Later focus changes need evidence of video overflow.
    var focusRequest by mutableStateOf(0L)
        private set
    fun requestPageFocus() { focusRequest++ }
    /** Driftwood's task in front of CoastPlay's in the stack they share. */
    fun comeForward(): Boolean = runCatching {
        @Suppress("DEPRECATION")
        activity.getSystemService(ActivityManager::class.java).appTasks.singleOrNull { it.taskInfo.id == homeId }?.moveToFront() != null
    }.getOrDefault(false)
    /** CoastPlay gets the whole screen now: the page no longer takes the focus back. */
    fun dropPageFocus() { focusRequest = 0L }
    var wasVisible = false
    /** Whether Home's window has the focus. */
    @Volatile var focused = true
    var slot by mutableStateOf<Rect?>(null)
    var sheetVisible by mutableStateOf(false)
    val exposedSlot get() = slot.takeUnless { sheetVisible }
    /** The opening as it is drawn while it gets wider or narrower ([slide]); null: [slot]. */
    var opening by mutableStateOf<Rect?>(null)
    suspend fun slide(from: Rect, to: Rect) = try {
        androidx.compose.animation.core.animate(0f, 1f, animationSpec = androidx.compose.animation.core.tween(SLIDE_MS)) { at, _ -> opening = between(from, to, at) }
    } catch (e: kotlinx.coroutines.CancellationException) { opening = null; throw e }
    var origin by mutableStateOf(Offset.Zero)
    /** Driftwood's cards over the player: touches there are Driftwood's. */
    val over = OverPanel()

    fun frame(modifier: Modifier) = modifier.onGloballyPositioned { origin = it.positionOnScreen() }
        .drawWithContent {
            drawContent()
            exposedSlot?.let { cutOut(opening ?: it, origin, over.onPage) }
        }
    internal companion object {
        const val SLIDE_MS = 320
        fun between(a: Rect, b: Rect, at: Float): Rect {
            fun i(x: Int, y: Int): Int = x + Math.round((y - x) * at)
            return Rect(i(a.left, b.left), i(a.top, b.top), i(a.right, b.right), i(a.bottom, b.bottom))
        }
    }
}
/** The opening CoastPlay is seen through, but for the page's own [cards] over it. */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.cutOut(slot: Rect, origin: Offset, cards: List<Rect>) {
    val card = cards.firstOrNull() ?: return drawRect(Color.Transparent, Offset(slot.left.toFloat(), slot.top.toFloat()) - origin,
        Size(slot.width().toFloat(), slot.height().toFloat()), blendMode = BlendMode.Clear)
    clipRect(card.left - origin.x, card.top - origin.y, card.right - origin.x, card.bottom - origin.y,
        androidx.compose.ui.graphics.ClipOp.Difference) { cutOut(slot, origin, cards.drop(1)) }
}
/** Whether CoastPlay stands in a window of Driftwood's own screen. The service asks before it opens CoastPlay's driving window. */
internal object HeldPanel {
    private var by: Any? = null
    val held: Boolean get() = by != null
    fun take(owner: Any) { by = owner }
    /** A screen that was replaced never lets go of the window its successor holds. */
    fun release(owner: Any) { if (by === owner) by = null }
}
internal val LocalPanelWindow = staticCompositionLocalOf<PanelWindow?> { null }

@Composable
internal fun PanelHost(activity: Activity, content: @Composable () -> Unit) {
    if (!HomeProjection.freeform(activity)) { content(); return }
    val panel = remember(activity) { PanelWindow(activity) }
    // This effect belongs to the activity, outside the Home/Map branch which is
    // removed in compact mode. Never resize a user-selected window on another display.
    if (HomeProjection.localPanel()) {
        DisposableEffect(panel) {
            HomeProjection.home = panel
            onDispose { if (HomeProjection.home === panel) HomeProjection.home = null }
        }
        val width = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
        if (width < 900 && activity.isInMultiWindowMode) {
            LaunchedEffect(panel, width) {
                kotlinx.coroutines.delay(900)
                kotlinx.coroutines.withTimeoutOrNull(15000L) {
                    while (!OreoPanel.parked()) kotlinx.coroutines.delay(500)
                    if (activity.isInMultiWindowMode && !activity.isFinishing)
                        OreoPanel.recoverDefault(panel.homeId)
                }
            }
        }
    }
    // Home keeps its slot under a CoastPlay that has the whole screen as an app: that one isn't in the panel.
    val holding = panel.slot != null && HomeProjection.localPanel() && !HomeProjection.full
    DisposableEffect(panel, holding) {
        if (holding) { HeldPanel.take(panel); org.oceanlive.nova.icc.BackButtonService.panelTaken() }
        onDispose { HeldPanel.release(panel) }
    }
    val root = LocalView.current.rootView
    val focused = LocalWindowInfo.current.isWindowFocused
    SideEffect { panel.focused = focused }
    // Oreo recreates its caption on a stack change. Only hide our own maximize/close
    // strip, and only if the framework supplies the expected decor hierarchy.
    DisposableEffect(root, activity) {
        val id = activity.resources.getIdentifier("caption", "id", "android")
        val listener = android.view.ViewTreeObserver.OnGlobalLayoutListener {
            if (id != 0 && activity.isInMultiWindowMode) {
                val bar = root.findViewById<android.view.View>(id)
                if (bar != null && bar.visibility == android.view.View.VISIBLE &&
                    bar.parent?.javaClass?.name == "com.android.internal.widget.DecorCaptionView") {
                    bar.visibility = android.view.View.GONE
                }
            }
        }
        val observer = root.viewTreeObserver
        observer.addOnGlobalLayoutListener(listener)
        onDispose { if (observer.isAlive) observer.removeOnGlobalLayoutListener(listener) }
    }
    val cameraOpen = LiveCamera.open.collectAsState()
    val request = panel.focusRequest
    fun eligible(slot: Rect) = panel.focusRequest == request && panel.exposedSlot == slot &&
        !panel.dismissed && !cameraOpen.value && OreoPanel.parked() &&
        activity.isInMultiWindowMode && !activity.isFinishing && !activity.isDestroyed &&
        root.isShown && !root.hasWindowFocus() && slot.height() < root.height / 2

    suspend fun bringPageForward(slot: Rect) {
        if (!eligible(slot) || !frontPlayer(slot) || !eligible(slot)) return
        runCatching {
            @Suppress("DEPRECATION")
            activity.getSystemService(ActivityManager::class.java).appTasks
                .singleOrNull { it.taskInfo.id == panel.homeId }?.moveToFront()
        }.onFailure { android.util.Log.w("DWPanel", "Page focus failed", it) }
    }
    // Keep the fast handoff separate. Replaying it on every focus change would
    // pull ordinary touches away from the player.
    LaunchedEffect(panel, request) {
        if (request == 0L || !HomeProjection.localPanel()) return@LaunchedEffect
        kotlinx.coroutines.delay(350)
        panel.exposedSlot?.let { bringPageForward(it) }
    }
    // A reconnect or adopting a running player can bypass the handoff entirely.
    // One delayed check per loss of focus, cancelled when the panel goes away.
    val slot = panel.exposedSlot
    if (!focused && !cameraOpen.value && slot != null && HomeProjection.localPanel()) {
        LaunchedEffect(panel, slot, request) {
            kotlinx.coroutines.delay(1500)
            if (eligible(slot) && frontPlayer(slot) && eligible(slot) && OreoPanel.hasOverhang(panel.homeId, slot))
                bringPageForward(slot)
        }
    }
    DisposableEffect(root) {
        // Oreo's touchable region is local to the decor, including its caption.
        val type = Class.forName("android.view.ViewTreeObserver\$OnComputeInternalInsetsListener")
        val info = Class.forName("android.view.ViewTreeObserver\$InternalInsetsInfo")
        val mode = info.getMethod("setTouchableInsets", Int::class.javaPrimitiveType)
        val region = info.getField("touchableRegion")
        val location = IntArray(2)
        val listener = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, method, args ->
            when (method.name) {
                "equals" -> self === args?.get(0)
                "hashCode" -> System.identityHashCode(self)
                "toString" -> "CoastPlay panel"
                else -> {
                    // Camera controls sit above the projection. Keep the video slot, but
                    // let Driftwood receive Close and Retry until the camera is dismissed.
                    panel.exposedSlot?.takeUnless { cameraOpen.value }?.let { rect ->
                        root.getLocationOnScreen(location)
                        val data = args!![0]
                        mode.invoke(data, 3) // TOUCHABLE_INSETS_REGION
                        val area = region.get(data) as Region
                        area.set(0, 0, root.width, root.height)
                        area.op(rect.left-location[0], rect.top-location[1], rect.right-location[0],
                            rect.bottom-location[1], Region.Op.DIFFERENCE)
                        for (card in panel.over.areas) area.op(card.left-location[0], card.top-location[1],
                            card.right-location[0], card.bottom-location[1], Region.Op.UNION)
                    }
                    null
                }
            }
        }
        val observer = root.viewTreeObserver
        ViewTreeObserver::class.java.getMethod("addOnComputeInternalInsetsListener", type).invoke(observer, listener)
        onDispose {
            if (observer.isAlive) ViewTreeObserver::class.java.getMethod(
                "removeOnComputeInternalInsetsListener", type).invoke(observer, listener)
        }
    }
    // The touch area is only asked for as the window is laid out.
    LaunchedEffect(panel) { androidx.compose.runtime.snapshotFlow { panel.over.areas }.collect { root.requestLayout() } }
    LaunchedEffect(panel.slot, cameraOpen.value, panel.sheetVisible) {
        root.requestLayout()
        if (panel.slot != null) {
            panel.wasVisible = true
            if (panel.sheetVisible && !cameraOpen.value && !root.hasWindowFocus() &&
                activity.isInMultiWindowMode && root.isShown && OreoPanel.parked()) {
                runCatching {
                    @Suppress("DEPRECATION")
                    activity.getSystemService(ActivityManager::class.java).appTasks
                        .singleOrNull { it.taskInfo.id == panel.homeId }?.moveToFront()
                }.onFailure { android.util.Log.w("DWPanel", "Sheet focus failed", it) }
            }
        } else if (panel.wasVisible && !cameraOpen.value) {
            // Let an expanded/Home handoff attach its replacement first.
            withFrameNanos { }
            if (panel.slot == null && !activity.isFinishing && !activity.isDestroyed) {
                panel.wasVisible = false
                if (activity.isInMultiWindowMode && root.isShown &&
                    (!HomeProjection.localPanel() || OreoPanel.movable())) {
                    runCatching {
                        val manager = activity.getSystemService(ActivityManager::class.java)
                        @Suppress("DEPRECATION")
                        manager.appTasks.singleOrNull { it.taskInfo.id == panel.homeId }?.moveToFront()
                    }.onFailure { android.util.Log.w("DWPanel", "Page focus: ${it.javaClass.simpleName}") }
                }
            }
        }
    }
    CompositionLocalProvider(LocalPanelWindow provides panel, content = content)
}
