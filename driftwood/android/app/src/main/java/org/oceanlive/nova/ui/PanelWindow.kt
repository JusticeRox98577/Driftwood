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
internal class PanelWindow(val activity: Activity, val homeId: Int = activity.taskId) {
    // One-shot handoff to Home after verifying the existing player was resized.
    var returned: Rect? = null
    var observed: Rect? = null
    // Android may still list a covered freeform task as visible after Hide CoastPlay. Kept for all of Driftwood: this window
    // is made anew each time the floating Driftwood goes (UnlessCovered), and would take the hidden player back otherwise.
    var dismissed: Boolean
        get() = hidden
        set(v) { hidden = v }
    fun dismiss(close: (Boolean) -> Unit) {
        observed = null
        dismissed = true
        HomeProjection.kept = false
        returned = null
        org.oceanlive.nova.icc.BackButtonService.panelDismissed()
        close(false)
    }
    // A freeform player is a separate Android task. Removing the hole alone
    // cannot put our other pages above it if the player still has focus.
    // Explicit handoffs take the fast path. Later focus changes need evidence of video overflow.
    var focusRequest by mutableStateOf(0L)
        private set
    /** [opening]: CoastPlay was only just asked for and is still to take the focus. */
    fun requestPageFocus(opening: Boolean = false) { focusOpens = opening; focusRequest++ }
    internal var focusOpens = false
        private set
    /** Driftwood's task in front of CoastPlay's in the stack they share. */
    fun comeForward(): Boolean = !OreoPanel.carShowsCamera() && !org.oceanlive.nova.icc.BackButtonService.lockShowing() && runCatching {
        @Suppress("DEPRECATION")
        activity.getSystemService(ActivityManager::class.java).appTasks.singleOrNull { it.taskInfo.id == homeId }?.moveToFront() != null
    }.getOrDefault(false)
    /** CoastPlay gets the whole screen now: the page no longer takes the focus back. */
    fun dropPageFocus() { focusRequest = 0L }
    var wasVisible = false
    /** Whether Home's window has the focus. */
    @Volatile var focused = true
    private var place by mutableStateOf<Rect?>(null)
    /** Where CoastPlay stands. Held from the moment it is asked for: Android can put this screen to sleep before it is drawn once more. */
    var slot: Rect?
        get() = place
        set(v) { place = v; if (v != null) HomeProjection.kept = true; if (v == null) HeldPanel.release(this) else if (HomeProjection.localPanel() && !HomeProjection.full) { HeldPanel.take(this); org.oceanlive.nova.icc.BackButtonService.panelTaken() } }
    /** This screen sleeps behind CoastPlay: nothing in it is drawn, or answers, before it is in front again. */
    private fun asleep() = (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) == false
    /**
     * CoastPlay has its place ([target]) beside a page that sleeps: after a start Driftwood stands in Android's full screen stack, and moving
     * over to CoastPlay's lets it sleep (in a car, 2027-01-01: the floating Driftwood then came up over CoastPlay). In front it wakes, with its opening.
     */
    suspend fun wake(target: Rect) {
        fun may() = asleep() && slot == target && !dismissed && OreoPanel.mayFocus()
        // only with CoastPlay in front of it: an app the driver went to meanwhile stays
        if (may() && frontPlayer(target) && may()) { android.util.Log.i("DWPanel", "Page asleep beside CoastPlay: woken"); comeForward() }
    }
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
        /** The driver hid CoastPlay, and nobody asked for it since. */
        private var hidden by mutableStateOf(false)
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

private const val HANDOFF_MS = 3_000L
private const val HANDOFF_LOOK_MS = 70L
private const val READY_MS = 4_000L
private const val READY_TRIES = 30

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
        // ready for CoastPlay's first window after every start, a moment after the driver has the page
        LaunchedEffect(panel) {
            repeat(READY_TRIES) {
                kotlinx.coroutines.delay(READY_MS)
                if (activity.isInMultiWindowMode || activity.isFinishing) return@LaunchedEffect
                if (activity.hasWindowFocus() && panel.slot == null && HomeProjection.placing?.isActive != true && !org.oceanlive.nova.SafeStart.paused) OreoPanel.standBeside(panel.homeId)
            }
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
        !panel.dismissed && !cameraOpen.value && OreoPanel.mayFocus() &&
        activity.isInMultiWindowMode && !activity.isFinishing && !activity.isDestroyed &&
        root.isShown && !root.hasWindowFocus() && slot.height() < root.height / 2

    suspend fun bringPageForward(slot: Rect): Boolean {
        if (!eligible(slot) || !frontPlayer(slot) || !eligible(slot)) return false
        return runCatching {
            @Suppress("DEPRECATION")
            activity.getSystemService(ActivityManager::class.java).appTasks
                .singleOrNull { it.taskInfo.id == panel.homeId }?.moveToFront() != null
        }.onFailure { android.util.Log.w("DWPanel", "Page focus failed", it) }.getOrDefault(false)
    }
    // Keep the fast handoff separate. Replaying it on every focus change would
    // pull ordinary touches away from the player.
    LaunchedEffect(panel, request) {
        if (request == 0L || !HomeProjection.localPanel()) return@LaunchedEffect
        // as soon as CoastPlay stands in its place: its black strip lay over the page for two seconds while a single try came too early
        // (Android tells the window's place a little later, seen in a car 2027-01-01). Once only, so a touch on CoastPlay later keeps it in front.
        var left = !panel.focusOpens
        kotlinx.coroutines.withTimeoutOrNull(HANDOFF_MS) {
            while (true) {
                if (root.hasWindowFocus()) { if (left) break } else { left = true; if (panel.exposedSlot?.let { bringPageForward(it) } == true) break }
                kotlinx.coroutines.delay(HANDOFF_LOOK_MS)
            }
        }
    }
    // A reconnect or adopting a running player can bypass the handoff entirely. Looked at while CoastPlay keeps the focus: a single
    // look fell into a touch or a half-read list now and then, and the black strip stayed until the page was tapped.
    val slot = panel.exposedSlot
    if (!focused && !cameraOpen.value && slot != null && HomeProjection.localPanel()) {
        LaunchedEffect(panel, slot, request) {
            repeat(8) { look ->
                kotlinx.coroutines.delay(if (look == 0) 1500 else 2500)
                if (eligible(slot) && frontPlayer(slot) && eligible(slot) && OreoPanel.hasOverhang(panel.homeId, slot))
                    bringPageForward(slot)
            }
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
                activity.isInMultiWindowMode && root.isShown && OreoPanel.parked() && OreoPanel.mayFocus()) {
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
                    (!HomeProjection.localPanel() || OreoPanel.mayFocus())) {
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
