package org.oceanlive.nova.ui

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.BackButtonService
import org.oceanlive.nova.icc.CampingMode
import org.oceanlive.nova.icc.DriveOverlay
import org.oceanlive.nova.icc.LiveCamera
import org.oceanlive.nova.icc.ProjectionFront
import org.oceanlive.nova.phone.CallRules
import org.oceanlive.nova.phone.CallRules.Show
import org.oceanlive.nova.phone.CallState
import org.oceanlive.nova.phone.Calls
import org.oceanlive.nova.phone.CallsUi
import org.oceanlive.nova.phone.PhoneCall
import org.oceanlive.nova.update.NovaFront

/**
 * A phone call over whatever is on screen: the card while it rings, the small pill while it runs (CallRules.show), in a window of
 * the buttons service, so also over the car's driving lock and Driftwood's own window. Touches beside it go to the app
 * below, and it never takes the keys. Nothing of it is there in Reverse: the camera has the screen, and the call goes on.
 * Main thread only.
 */
object CallWindow {
    private var service: AccessibilityService? = null
    private var follow: Job? = null
    private var view: ComposeView? = null
    private var owner: Owner? = null
    private var at = Show.NOTHING
    /** It rings: the window then wakes the screen and keeps it on. */
    private var rings = false
    /** What the window draws (Compose state). */
    private var drawn by mutableStateOf(Show.NOTHING)
    /** Android refused the window: Driftwood draws the same itself ([CallHere]), and it is tried again with the next call. */
    internal var refused by mutableStateOf(false)
        private set
    internal var installed by mutableStateOf(false)
        private set
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

    fun install(s: AccessibilityService) {
        uninstall()
        if (!Calls.OFFERED) return
        service = s
        installed = true
        follow = scope.launch {
            launch { Calls.ui.collect { look() } }
            // Reverse: gone at once, not at the next look
            launch { Hub.state.collect { if (at != Show.NOTHING || Calls.live) look() } }
            // what is in front has no one event of its own
            while (true) { delay(LOOK_MS); if (Calls.live) look() }
        }
    }

    fun uninstall() { follow?.cancel(); follow = null; set(Show.NOTHING); service = null; installed = false; refused = false }

    private const val LOOK_MS = 250L

    /** What is to be shown now, from what the car and the screen say. */
    internal fun now(ui: CallsUi): Show {
        val v = Hub.state.value.vehicle
        val front = BackButtonService.frontPackage
        val own = DriveOverlay.showing; val lock = BackButtonService.lockShowing()
        return CallRules.show(ui.calls, reverse = Driving.reversing(v), gearRead = Driving.gearRead(v),
            projection = !own && (BackButtonService.coastUp.value || ProjectionFront.isProjection(front) || front in org.oceanlive.nova.icc.CoastPlaySwap.PACKAGES),
            fiskerFront = !own && !lock && !BackButtonService.coastUp.value && front == BackButtonService.FISKER,
            pageSeen = pageSeen(OpenTab.flow.value, NovaFront.activityResumed, own, lock, LiveCamera.open.value, PhonePage.up))
    }

    /** Pure: the Phone page is what the driver sees: open and really [drawn] (its tab may be hidden), and in Driftwood's window ([own]) or its screen, not under the driving lock or a camera. */
    internal fun pageSeen(tab: Tab?, resumed: Boolean, own: Boolean, lock: Boolean, camera: Boolean, drawn: Boolean): Boolean = tab == Tab.PHONE && drawn && !camera && (own || (resumed && !lock))

    private fun look() { if (service != null) set(now(Calls.ui.value), Calls.ui.value.front?.rings == true); if (!Calls.live) refused = false }

    private fun set(s: Show, ring: Boolean = false) {
        if (s == at && ring == rings && (s == Show.NOTHING) == (view == null)) return
        // only a window that comes up wakes the screen, not one that is there and changes
        if (ring && !rings) remove()
        at = s; rings = ring
        if (s == Show.NOTHING) { remove(); return }
        drawn = s
        val v = view
        if (v == null) { if (!refused) add(raise = true) } else runCatching { v.context.getSystemService(WindowManager::class.java)?.updateViewLayout(v, place(v.context, s)) }
    }

    /** Pure: it never takes the keys; while it rings ([ring]) the screen comes on for it and stays on, afterwards it may sleep as ever. */
    internal fun flags(ring: Boolean): Int = WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or if (ring) WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON else 0

    private fun place(c: Context, s: Show): WindowManager.LayoutParams {
        val m = c.resources.displayMetrics
        val bar = c.resources.getIdentifier("status_bar_height", "dimen", "android").takeIf { it != 0 }?.let { runCatching { c.resources.getDimensionPixelSize(it) }.getOrNull() } ?: 0
        fun px(dp: Int) = (dp * m.density).toInt()
        val (w, h) = if (s == Show.RING_CARD) CARD else PILL
        return WindowManager.LayoutParams(minOf(px(w), m.widthPixels - px(24)), px(h), WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags(rings), PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = maxOf(bar, px(80)) + px(10); title = "Driftwood phone call" }
    }

    private fun add(raise: Boolean) {
        val s = service ?: return
        val wm = s.getSystemService(WindowManager::class.java) ?: return
        val o = Owner().also { owner = it }
        Themes.load(s)
        val v = ComposeView(s).apply {
            setViewTreeLifecycleOwner(o); setViewTreeSavedStateRegistryOwner(o); setViewTreeViewModelStoreOwner(o)
            setContent { NovaTheme { androidx.compose.runtime.CompositionLocalProvider(LocalDialogsAllowed provides false) { val u by Calls.ui.collectAsState(); CallOver(u, drawn, Modifier.fillMaxSize()) } } }
        }
        runCatching { wm.addView(v, place(s, at)) }.onSuccess { view = v; o.resume(); if (raise) BackButtonService.raiseOverCall() }
            .onFailure { owner = null; refused = true }
    }

    /** Driftwood's own window came up over it: back on top, under the floating buttons (BackButtonService.raiseButtons). */
    fun again() {
        val v = view ?: return
        val wm = v.context.getSystemService(WindowManager::class.java) ?: return
        runCatching { wm.removeViewImmediate(v) }
        // removing it ends its composition; a new one is made
        view = null; owner?.destroy(); owner = null
        if (at != Show.NOTHING) add(raise = false)
    }

    private fun remove() {
        val v = view ?: return
        view = null; owner?.destroy(); owner = null
        runCatching { v.context.getSystemService(WindowManager::class.java)?.removeViewImmediate(v) }
    }

    /** What Compose needs from an activity, for a window that has none. */
    private class Owner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this).also { it.performRestore(null) }
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
        override val viewModelStore = ViewModelStore()
        fun resume() { registry.currentState = Lifecycle.State.RESUMED }
        fun destroy() { registry.currentState = Lifecycle.State.DESTROYED; viewModelStore.clear() }
    }

    internal val CARD = 1151 to 240
    internal val PILL = 720 to 84
}

/** The card or the pill, as [show] says; its keys count once it has been there for a moment, and again after each change of the calls. */
@Composable
internal fun CallOver(u: CallsUi, show: Show, modifier: Modifier = Modifier) {
    val c = u.front ?: return
    Steady(show to keysOf(u.calls)) { when (show) { Show.RING_CARD -> CallCard(u, c, modifier); Show.PILL -> CallPill(u, c, modifier); Show.NOTHING -> Unit } }
}

private val ground get() = if (Stock.on) Stock.colours.body else NovaColors.Panel

@Composable
internal fun CallCard(u: CallsUi, c: PhoneCall, modifier: Modifier = Modifier) =
    Row(modifier.background(ground, RoundedCornerShape(30.dp)).padding(horizontal = 36.dp, vertical = 20.dp), Arrangement.spacedBy(24.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Assertive }) {
            PhoneWords(callName(u, c), 40.sp, bold = true)
            PhoneQuiet("Incoming call" + if (u.phones.size > 1) phoneName(c.phone)?.let { ", $it" }.orEmpty() else "", lines = 1)
            if (CampingMode.active && org.oceanlive.nova.voice.VoiceTts.quiet) PhoneQuiet("The car is muted (camping mode)", lines = 1)
        }
        RingKeys(u, c, Modifier.size(270.dp, 100.dp))
    }

/** A tap on its name opens the page. While the sound is on the phone, the key that fetches it stands in place of mute. */
@Composable
internal fun CallPill(u: CallsUi, c: PhoneCall, modifier: Modifier = Modifier) = CallBar(u, c, modifier.background(ground, RoundedCornerShape(42.dp)).padding(horizontal = 26.dp, vertical = 8.dp))

@Composable
internal fun CallBar(u: CallsUi, c: PhoneCall, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Row(modifier.height(68.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f).press { openDriftwoodAt(context, Tab.PHONE, null) }.semantics { contentDescription = "Open the call" }) {
            PhoneWords(callName(u, c), StockType.Body, bold = true)
            PhoneWords(u.note ?: u.sound ?: CallState(u, c), StockType.Small)
        }
        if (c.rings) { RingKeys(u, c, Modifier.size(180.dp, 64.dp)); return@Row }
        val muted = u.muted == true
        if (u.soundInCar == false && c.state == CallState.ACTIVE && c.id !in u.emergencies) CallKey("Use the car", null, Modifier.size(170.dp, 64.dp), wide = true) { Calls.useCar(true) }
        else CallKey("", if (muted) NovaIcon.MIC_OFF else NovaIcon.MIC, Modifier.size(90.dp, 64.dp), if (muted) CallText.RED else null, u.muted != null, says = if (muted) "Microphone off, tap to turn it on" else "Turn the microphone off", wide = true) { Calls.mute(!muted) }
        HangUpKey(u, c, Modifier.widthIn(min = 100.dp).height(64.dp), short = true)
    }
}

/** The same inside Driftwood, only while the buttons service can't show it in a window of its own. */
@Composable
internal fun CallHere(modifier: Modifier = Modifier) {
    if (CallWindow.installed && !CallWindow.refused) return
    val u by Calls.ui.collectAsState()
    val tab by OpenTab.flow.collectAsState()
    val state by Hub.state.collectAsState()
    if (u.calls.isEmpty() || (tab == Tab.PHONE && PhonePage.up) || Driving.reversing(state.vehicle)) return
    val show = CallRules.show(u.calls, reverse = false, gearRead = Driving.gearRead(state.vehicle), projection = false, fiskerFront = false, pageSeen = false)
    val (w, h) = if (show == Show.RING_CARD) CallWindow.CARD else CallWindow.PILL
    Box(modifier.padding(horizontal = 12.dp).widthIn(max = w.dp).height(h.dp)) { CallOver(u, show, Modifier.fillMaxSize()) }
}
