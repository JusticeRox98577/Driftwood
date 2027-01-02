package org.oceanlive.nova.ui

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.oceanlive.nova.BuildConfig
import org.oceanlive.nova.Platform
import org.oceanlive.nova.icc.CoastPlaySwap
import kotlin.math.roundToInt

/** The local ICC build never turns on freeform or falls back to split screen in the car. */
internal object HomeProjection {
    val emulator get() = Build.HARDWARE in setOf("ranchu", "goldfish")
    fun available(context: Context) = Platform.isIcc(context) &&
        ((BuildConfig.DEBUG && emulator) || CoastPlayWindowSetting.active(context))

    // In the car what counts is how this process started (localPanel): Android only reads its freeform setting at boot,
    // and one changed since must never lead to the split screen below.
    fun freeform(context: Context) = available(context) && (localPanel() || CoastPlayWindowSetting.freeform(context))
    fun localPanel() = CoastPlayWindowSetting.running && !emulator

    // DriveOverlay also hosts Home during the transition into Park, even when
    // "always on top" is off. Only the activity owns the Android panel.
    private val handoff = androidx.compose.runtime.mutableStateOf<Long?>(null)
    val pendingPanel get() = handoff.value
    /** What comes up is CoastPlay's tall window with the Return strip, not the panel: asked for, and then ready to be opened. */
    var tallAsked by mutableStateOf(false)
        private set
    /** The driver tapped for it, and is told when it doesn't come. */
    var byTap = false
        private set
    var tall by mutableStateOf(false)
    /** The split layout needs an upright screen. */
    fun upright(width: Int, height: Int) = height > width
    /** [tall]: CoastPlay comes up in the tall view, not in the page's window. */
    fun requestHost(toast: (String) -> Unit, tall: Boolean = false) {
        if (!OreoPanel.usable()) return
        val overlay = org.oceanlive.nova.icc.DriveOverlay
        val resume = overlay.needsPanel
        if (!overlay.showing || resume == null) {
            toast("CoastPlay window unavailable. Reopen Driftwood Home and retry.")
            return
        }
        hostComes(tall)
        byTap = true
        resume()
    }

    /** Driftwood's own screen is about to be seen again: it opens CoastPlay's window, if that isn't there already (main thread). */
    fun hostComes(tall: Boolean = false) { tallAsked = tall; byTap = tall; handoff.value = android.os.SystemClock.elapsedRealtime() }

    fun consumeHostRequest(request: Long): Boolean {
        if (handoff.value != request) return false
        handoff.value = null
        return OreoPanel.acceptHandoff(android.os.SystemClock.elapsedRealtime() - request, OreoPanel.entry())
    }

    /** A launch whose window was never seen in its place. Home finishes it once, on its next chance (main thread). */
    var unfinished: OreoPanel.FitAttempts? = null
    /** The placement that runs now. */
    var placing: kotlinx.coroutines.Job? = null

    /**
     * Whether the tall view can be left without a button of its own on it: by the floating buttons, or by the car's Home button
     * while Driftwood hears it and it means Home. Then CoastPlay gets the strip above it too, and the whole width with it.
     */
    fun wayBack(c: Context): Boolean = org.oceanlive.nova.icc.BackButtonService.buttonsLeadBack() || org.oceanlive.nova.icc.CarButtonsRunner.homeWorks(c)
    /** Where CoastPlay is on its way to from the tall view: the page stands round that place already, so it is there as CoastPlay gets smaller. */
    var arriving by mutableStateOf<Rect?>(null)
        private set
    /** It didn't get there: the page takes its place back. */
    var strayed by mutableStateOf(false)
    private val returns = kotlinx.coroutines.MainScope()
    private var readying: kotlinx.coroutines.Job? = null
    private var readiedAt = Long.MIN_VALUE / 2

    /**
     * Brings [host]'s screen over to where CoastPlay's window stands, and asks for that window anew once it is there: the page can be made
     * again on the way, and what it was about to do with it. False: that was tried just now, so it is opened as it is (main thread).
     */
    fun readyFirst(host: PanelWindow): Boolean {
        if (readying?.isActive == true) return true
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - readiedAt < READY_AGAIN_MS) return false
        readiedAt = now
        readying = returns.launch { kotlinx.coroutines.withTimeoutOrNull(2_500) { OreoPanel.standBeside(host.homeId) }; openAsked = android.os.SystemClock.elapsedRealtime() }
        return true
    }
    private const val READY_AGAIN_MS = 15_000L
    /** CoastPlay was asked for, and is to be opened now that Driftwood is ready, or couldn't be: once, by the page that is there then. */
    var openAsked by mutableStateOf<Long?>(null)
        private set
    /** Whether [asked] is still to be done; it isn't any more from here on. */
    fun takeOpen(asked: Long?): Boolean {
        val due = openAsked
        openAsked = null
        return asked != null && due == asked && android.os.SystemClock.elapsedRealtime() - asked < READY_AGAIN_MS
    }

    /** From the tall view to [target] on [host]'s page (main thread). It outlives the tall view, which is gone at once. */
    fun arrive(host: PanelWindow, target: Rect, toast: (String) -> Unit) {
        placing?.cancel()                              // one way at a time
        arriving = target; strayed = false
        host.returned = target
        placing = returns.launch {
            val result = try { OreoPanel.fit(host.homeId, windowed = true, quick = true) { Rect(target) } } finally { if (arriving === target) arriving = null }
            if (result.bounds == null) { strayed = host.slot == target; toast("CoastPlay · ${result.reason}"); return@launch }
            host.requestPageFocus()
            OreoPanel.tidy(host.homeId, target) { host.slot == target }
        }
    }

    /** The tall place CoastPlay has grown to over the page, handed to the tall view that takes the page's place ([rememberGrow]). */
    var grown: Rect? = null
    /** While CoastPlay grows over a page: gives it back to the page (Home was pressed, or another page opened). */
    var stopGrowing: (() -> Unit)? = null

    /** The page to go to from the tall view, once CoastPlay is back in its place (the car's Home button; null: the page it was on). */
    var returnTo: Tab? = null

    /** CoastPlay is about to get the whole screen: nothing of its panel's placement may still bring Home forward (main thread). */
    fun leavePanel(): kotlinx.coroutines.Job? {
        home?.dropPageFocus()
        return placing?.also { it.cancel() }
    }

    /** CoastPlay has the whole screen as an ordinary app. The panel comes back with Home (main thread). */
    var full: Boolean
        get() = fullState
        set(v) { fullState = v; org.oceanlive.nova.icc.BackButtonService.overlayService()?.swapLabel() }
    private var fullState by mutableStateOf(false)
    /** The window of Home's own screen, while there is one (main thread). */
    var home: PanelWindow? = null
    /**
     * CoastPlay had the map's place when that was last seen, and nobody hid it: a page without that place only covers it. Driftwood's two screens
     * share it: on a page like the Road view the floating one takes over, and it came back to Home with the map (the owner, 2027-01-01). Main thread.
     */
    var kept = false
    /** Pure: whether the floating Driftwood, now on [page], asks for CoastPlay again: it comes [from] a page that had no place for it. */
    fun comesBack(from: Tab?, page: Tab, kept: Boolean) = kept && from != null && !from.supportsPanel() && page.supportsPanel()
    /** CoastPlay stands in Home's panel, whichever of the two was touched last. */
    val inPanel get() = localPanel() && !full && home?.slot != null
    /** Home is in front again: its panel takes the running CoastPlay back, without starting it anew. */
    var back by mutableStateOf(false)

    /** One pixel short: Android 8.1 drops a later resize to the bounds it was launched with. */
    fun launchBounds(bounds: Rect) = Rect(bounds).apply { bottom -= 1 }

    fun open(context: Context, bounds: Rect): Boolean {
        if (!available(context) || bounds.isEmpty) return false
        val pm = context.packageManager
        val pkg = CoastPlaySwap.installed(pm) ?: return false
        val intent = pm.getLaunchIntentForPackage(pkg) ?: return false
        intent.setClassName(pkg, "com.shilapi.xcertplay.CarPlayHostActivity")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        return runCatching {
            if (freeform(context)) {
                // On Oreo the launcher and projection must share the freeform stack.
                // Oreo can record the requested bounds while drawing a default centered task.
                // The local build fits the tasks after launch. The AVD can use the external helper.
                val initial = launchBounds(bounds)
                val options = ActivityOptions.makeBasic().setLaunchBounds(initial).toBundle()
                options.putInt("android.activity.launchStackId", 2)
                context.startActivity(intent, options)
                if (emulator) android.util.Log.i("DWPanel", bounds.flattenToString())
            } else if (Build.VERSION.SDK_INT == 27) {
                // Oreo groups freeform tasks over the wallpaper. Use the two split-screen
                // stacks and give the secondary half to Driftwood instead of Recents.
                fun stack(id: Int) = ActivityOptions.makeBasic().toBundle().apply {
                    putInt("android.activity.launchStackId", id)
                }
                context.startActivity(intent, stack(3))
                val lower = Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    runCatching { context.startActivity(lower, stack(1)) }
                }, 650L)
            } else {
                val options = ActivityOptions.makeBasic().setLaunchBounds(bounds).toBundle()
                options.putInt("android.activity.windowingMode", 5) // WINDOWING_MODE_FREEFORM
                context.startActivity(intent, options)
            }
        }.isSuccess
    }
}

internal val LocalPanelPreview = staticCompositionLocalOf<ProjectionPanel?> { null }

/** The layout supplies a region and its usual content. No theme or Road View assumptions. */
internal class ProjectionPanel(
    val bounds: Rect,
    val restoring: Boolean,
    val open: () -> Unit,
)

@Composable
internal fun rememberHomeProjection(
    enabled: Boolean, active: Boolean, restore: Boolean, onRestoreChange: (Boolean) -> Unit,
    expanded: Boolean = false,
): ProjectionPanel? {
    val context = LocalContext.current
    if (!enabled || !HomeProjection.available(context)) return null
    val bounds = remember { Rect() }
    val host = LocalPanelWindow.current
    val toast = LocalToast.current
    val here = rememberHere()
    val window = LocalWindowInfo.current
    val scope = key(active) { rememberCoroutineScope() }
    fun place(host: PanelWindow, target: Rect, launch: OreoPanel.FitAttempts) = scope.launch {
        // Entering freeform changes the decor insets on the ICC. Use the new
        // on-screen coordinates once both tasks have joined the same stack.
        val result = if (expanded && turnedNow(context)) OreoPanel.wide(host.homeId) { Rect(bounds) } else OreoPanel.fit(host.homeId, windowed = !expanded, attempted = launch,
            placed = { if (host.slot == target) { host.requestPageFocus(); scope.launch { host.wake(target) } } }) { Rect(bounds) }
        val placed = result.bounds
        if (placed != null) HomeProjection.unfinished = null
        if (placed != null && host.slot == target) {
            host.slot = placed
            if (!expanded) { host.requestPageFocus(); host.wake(placed) }
        }
        if (placed == null && host.slot == target) {
            host.slot = null
            HomeProjection.kept = false
            onRestoreChange(false)
            toast("CoastPlay · ${result.reason}")
        }
    }.also { HomeProjection.placing = it }
    // Moving Home into the freeform stack can replace this screen and cancel the placement
    // it had just started. Go on with that launch: CoastPlay is running and has the focus.
    fun finish(): Boolean {
        if (expanded || host == null || host.dismissed || bounds.isEmpty ||
            !HomeProjection.localPanel() || !OreoPanel.usable()) return false
        val launch = HomeProjection.unfinished ?: return false
        HomeProjection.unfinished = null
        launch.resume()
        val target = Rect(bounds)
        host.slot = target
        place(host, target, launch)
        return true
    }
    fun begin(host: PanelWindow, target: Rect) {
        // one still on its way from the tall view would size it for the other place
        if (HomeProjection.arriving != null) HomeProjection.placing?.cancel()
        HomeProjection.strayed = false
        val launch = OreoPanel.FitAttempts(OreoPanel.area(HomeProjection.launchBounds(target)))
        HomeProjection.unfinished = launch.takeUnless { expanded }
        place(host, target, launch)
    }
    fun openNow() = run open@{
        HomeProjection.takeOpen(null)
        if (!active || bounds.isEmpty) return@open
        if (HomeProjection.localPanel() && !carShowsNothing()) {
            // nothing came into the full screen: the page is back, not an empty frame
            if (expanded && host?.slot == null) onRestoreChange(false)
            return@open
        }
        val target = Rect(bounds)
        if (HomeProjection.localPanel() && !OreoPanel.reachable(host)) {
            if (OreoPanel.entry() != OreoPanel.Entry.BLOCKED) {
                CoastPlaySwap.installed(context.packageManager)?.let { CoastPlayKey.tap(context, it, here) }
            }
            if (expanded && host?.slot == null) onRestoreChange(false)
            return@open
        }
        if (HomeProjection.localPanel() && host == null) {
            HomeProjection.requestHost(toast)
            onRestoreChange(false)
            return@open
        }
        val opened = HomeProjection.open(context, target)
        if (opened) host?.let { it.dismissed = false; it.slot = target }
        if (opened && !expanded) host?.requestPageFocus(opening = true)
        if (opened && host != null && HomeProjection.localPanel()) {
            begin(host, target)
        }
        onRestoreChange(opened)
        if (!opened) toast("Could not open CoastPlay")
    }
    val open: () -> Unit = open@{
        // the first time after a start, before Driftwood got ready for it by itself (PanelHost): that first, or this page sleeps behind it
        if (!active || host == null || expanded || !HomeProjection.localPanel() || host.activity.isInMultiWindowMode || !OreoPanel.parked() || !OreoPanel.mayFocus() ||
            !HomeProjection.readyFirst(host)) openNow()
    }
    val asked = HomeProjection.openAsked
    if (asked != null && active && host != null && !expanded) LaunchedEffect(asked) {
        fun here() = !bounds.isEmpty && window.isWindowFocused
        withTimeoutOrNull(3_000) { while (!here()) kotlinx.coroutines.delay(50) }
        // (who went elsewhere meanwhile isn't called back)
        if (HomeProjection.takeOpen(asked) && here()) openNow()
    }
    // Keep the cutout through supported page changes. Clear it when the frame exits.
    // Capture the outgoing theme's slot before Compose disposes its layout.
    val priorSlot = remember(host, active) {
        if (active && restore && !expanded) host?.slot?.let { Rect(it) } else null
    }
    DisposableEffect(host, active) {
        onDispose {
            // A confirmed or in-flight return owns the next cutout. Clearing it here
            // would bring Driftwood to the front for a frame during the resize.
            if (host != null) host.slot = if (expanded) host.returned else HomeProjection.grown
        }
    }
    // Restore once on entry, never just because the window was closed or Home recomposed.
    var restoring by remember(active) { mutableStateOf(active && restore && !HomeProjection.back) }
    LaunchedEffect(active) {
        if (restoring) {
            withTimeoutOrNull(800) {
                while (bounds.isEmpty) withFrameNanos { }
            }
            // An independent launch already has a live player. Adopt it without
            // refocusing, restarting or resizing it, even while Home is paused.
            val observed = host?.observed
            host?.observed = null
            if (!expanded && observed != null && observed == bounds &&
                OreoPanel.entry() != OreoPanel.Entry.BLOCKED) {
                if (!finish()) host.slot = Rect(observed)
                restoring = false
                return@LaunchedEffect
            }
            val returned = host?.returned ?: priorSlot
            host?.returned = null
            val target = Rect(bounds)
            // grown over the page already, and seen there: nothing to start or to size
            val grown = HomeProjection.grown
            HomeProjection.grown = null
            if (host != null && expanded && grown == target) {
                host.slot = target
                restoring = false
                return@LaunchedEffect
            }
            // on its way here from the tall view: its place is kept, and nothing else is started for it
            if (host != null && !expanded && returned == target && HomeProjection.arriving == target) {
                val from = host.opening
                host.slot = target
                restoring = false
                if (from != null) { host.slide(from, target); host.opening = null }
                return@LaunchedEffect
            }
            host?.opening = null
            // A saved slot describes the last layout, not Android's current task.
            // Verify a fullscreen return before trusting it, even with matching bounds.
            val local = HomeProjection.localPanel()
            val reuse = returned != null && returned == target
            if (host != null && reuse && !local) {
                host.slot = target
            } else if (host != null && local && (reuse || (!expanded && !OreoPanel.parked())) &&
                OreoPanel.ready(host.homeId, target) && target == bounds &&
                OreoPanel.entry() != OreoPanel.Entry.BLOCKED) {
                host.slot = target
            } else if (HomeProjection.localPanel() && !OreoPanel.usable()) {
                onRestoreChange(false)
            } else if (!bounds.isEmpty && (window.isWindowFocused || withTimeoutOrNull(600) {
                    snapshotFlow { window.isWindowFocused }.first { it }
                } == true)) {
                open()
                // Reveal the normal controls if Android declines to bring the task forward.
                withTimeoutOrNull(1500) { snapshotFlow { window.isWindowFocused }.first { !it } }
            } else if (expanded && local && host != null && host.slot == null) {
                // something of the car's own took the front meanwhile: the page is back, not an empty frame
                onRestoreChange(false)
            } else if (!finish() && !expanded && HomeProjection.localPanel()) {
                // Home was made again behind CoastPlay: its panel comes back when Home is in front.
                OreoPanel.note("restoring · waits for Home to be in front")
                HomeProjection.full = true
            }
            restoring = false
        }
    }
    LaunchedEffect(active, HomeProjection.strayed) {
        if (!HomeProjection.strayed || !active || expanded || host == null) return@LaunchedEffect
        HomeProjection.strayed = false
        host.slot = null
        onRestoreChange(false)
    }
    // CoastPlay ended by itself, or was started anew outside its place: the place isn't kept open for nobody, and the floating
    // Driftwood isn't kept away for it. Android's own list of windows is asked first, which costs nothing.
    val held = host?.slot
    if (host != null && held != null && active && HomeProjection.localPanel()) LaunchedEffect(host, held, active) {
        var gone = 0
        while (gone < 2) {
            // without the buttons service only Android's list says it, asked less often
            val blind = org.oceanlive.nova.icc.BackButtonService.overlayService() == null
            kotlinx.coroutines.delay(if (gone > 0) 1500 else if (blind) 20_000 else 5000)
            val still = HomeProjection.placing?.isActive == true || HomeProjection.full || HomeProjection.back || !OreoPanel.usable()
            gone = if (!still && playerSeen(held) != true && OreoPanel.gone() == true) gone + 1 else 0
        }
        if (host.slot != held) return@LaunchedEffect
        OreoPanel.note("CoastPlay isn't in its window any more: closed")
        host.slot = null
        HomeProjection.kept = false
        onRestoreChange(false)
    }
    LaunchedEffect(active, HomeProjection.back) {
        if (!HomeProjection.back || !active || expanded || host == null) return@LaunchedEffect
        withTimeoutOrNull(800) { while (bounds.isEmpty) withFrameNanos { } }
        if (!bounds.isEmpty && OreoPanel.usable()) {
            val target = Rect(bounds)
            host.slot = target
            begin(host, target)
        } else {
            host.slot = null
            onRestoreChange(false)
            OreoPanel.note("back from full screen · no place for it, or a camera is open")
        }
        HomeProjection.back = false
    }
    return ProjectionPanel(bounds, restoring, open)
}

@Composable
internal fun ProjectionSlot(
    modifier: Modifier, panel: ProjectionPanel, content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.onGloballyPositioned { layout ->
        val pos = layout.positionOnScreen()
        val x = pos.x.roundToInt()
        val y = pos.y.roundToInt()
        panel.bounds.set(x, y, x + layout.size.width, y + layout.size.height)
    }) {
        if (!panel.restoring && LocalPanelWindow.current?.sheetVisible != true) content()
    }
}

/** Only a deliberate tap can open the standard CoastPlay activity while driving. */
@Composable
internal fun rememberPanelRequest(open: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val host = LocalPanelWindow.current
    val here = rememberHere()
    val toast = LocalToast.current
    return {
        if (!HomeProjection.localPanel()) open()
        else when (OreoPanel.entry()) {
            OreoPanel.Entry.BLOCKED -> Unit
            OreoPanel.Entry.STANDARD -> CoastPlaySwap.installed(context.packageManager)?.let {
                CoastPlayKey.tap(context, it, here)
            }
            OreoPanel.Entry.PANEL -> if (host != null) open()
                else if (OreoPanel.reachable(null)) HomeProjection.requestHost(toast)
                else CoastPlaySwap.installed(context.packageManager)?.let { CoastPlayKey.tap(context, it, here) }
        }
    }
}

/** What the Stock menu's CoastPlay key does: the tall view, the panel, or CoastPlay as an app of its own. */
internal enum class CoastPlayKeyWay { TALL, PANEL, APP;
    companion object {
        /**
         * Pure: [turned]: the screen lies on its side, where only Driftwood's own window ([local]) has a place for it. As an app of its own
         * CoastPlay didn't come to be seen there, tap after tap (in a car, 2027-01-01).
         */
        fun of(turned: Boolean, host: Boolean, target: Boolean, local: Boolean) = when { turned && !local -> APP; host -> TALL; target || turned -> PANEL; else -> APP }
    }
}

internal fun turnedNow(context: Context): Boolean = runCatching {
    val p = android.graphics.Point()
    @Suppress("DEPRECATION") context.getSystemService(android.hardware.display.DisplayManager::class.java)!!
        .getDisplay(android.view.Display.DEFAULT_DISPLAY).getRealSize(p)
    p.x > 0 && p.y > 0 && !HomeProjection.upright(p.x, p.y)
}.getOrDefault(false)

/** Neither the car's camera nor its lock is on the screen. */
private fun carShowsNothing() = !OreoPanel.carShowsCamera() && !org.oceanlive.nova.icc.BackButtonService.lockShowing()

/** Whether the car's screen lies on its side now. Driftwood's own window may keep its upright size in the freeform stack, so the screen itself is asked. */
@Composable
internal fun rememberTurned(): Boolean {
    val context = LocalContext.current
    fun now(): Boolean = turnedNow(context)
    var turned by remember { mutableStateOf(now()) }
    DisposableEffect(context) {
        val displays = runCatching { context.getSystemService(android.hardware.display.DisplayManager::class.java) }.getOrNull()
        val listener = object : android.hardware.display.DisplayManager.DisplayListener {
            override fun onDisplayChanged(id: Int) { if (id == android.view.Display.DEFAULT_DISPLAY) turned = now() }
            override fun onDisplayAdded(id: Int) {}
            override fun onDisplayRemoved(id: Int) {}
        }
        val heard = displays != null && runCatching { displays.registerDisplayListener(listener, android.os.Handler(android.os.Looper.getMainLooper())) }.isSuccess
        turned = now()                                 // turned before the listener was there
        onDispose { if (heard) runCatching { displays!!.unregisterDisplayListener(listener) } }
    }
    return turned
}

/** Home is in front again after full screen, whoever brought it there: the panel comes back on the page that is open. */
@Composable
internal fun BackFromFullScreen(host: PanelWindow, set: (Boolean) -> Unit) {
    val focused = LocalWindowInfo.current.isWindowFocused
    val change by rememberUpdatedState(set)
    LaunchedEffect(HomeProjection.full, focused) {
        if (!HomeProjection.full || !focused) return@LaunchedEffect
        while (!OreoPanel.reachable(host)) {
            host.slot = null
            kotlinx.coroutines.delay(500)
        }
        // Home that came up by itself (the lock went as the car parked) gives way: the service opens CoastPlay again.
        withTimeoutOrNull(3000) { while (org.oceanlive.nova.icc.BackButtonService.coastActive()) kotlinx.coroutines.delay(100) }
        if (OreoPanel.running() == false) {      // the phone went meanwhile
            host.slot = null
            CoastPlayWindowSetting.auto.lost()
            change(false)
        } else {
            host.dismissed = false
            HomeProjection.back = true
            change(true)
        }
        HomeProjection.full = false
    }
}

/** A sibling of the page, outside AnimatedContent and all page scrolling. The page's [header] stays at the top of the screen, over CoastPlay. */
@Composable
internal fun DockedCoastPlay(region: FrameBox, panel: ProjectionPanel, header: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().height(region.y.dp).padding(horizontal = 24.dp), contentAlignment = Alignment.Center) { header() }
    ProjectionSlot(Modifier.fillMaxWidth().height(region.h.dp), panel) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            BigButton("Open CoastPlay here", true, onClick = panel.open)
        }
    }
}

/** The gap under the tall view. [foot]: the one under the page it stands in place of, so that both end on the same line above the climate bar. */
@Composable
private fun tallFoot(foot: Float?): androidx.compose.ui.unit.Dp {
    val lift by DockLift.flow(LocalContext.current).collectAsState()
    return foot?.coerceAtLeast(0f)?.dp ?: if (LocalPlatform.current == Platform.ICC) lift.coerceIn(0, 240).dp else 0.dp
}

/** From CoastPlay's new size to the phone's picture for it (0.8 to 1.2 s after the resize was asked for, recorded in a car). */
private const val PICTURE_MS = 750L

/** So many tries to size a turned CoastPlay right away; after them every 3 s. */
private const val TURN_QUICK = 5

/**
 * To the tall view from a page with CoastPlay on it: CoastPlay gets its new size behind the page, then the opening in the page
 * widens over it, so the page stays as it is until it is covered; only then [done] puts the tall view in its place. Before, the page went first and left a black screen
 * (the owner, 2026-12-30). Anything in the way: [done] at once, and the tall view opens CoastPlay as ever.
 */
@Composable
internal fun rememberGrow(host: PanelWindow?, page: Tab, header: Float, foot: Float?, done: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val window = LocalWindowInfo.current
    val then by rememberUpdatedState(done)
    val goal = remember { ProjectionPanel(Rect(), true) {} }
    val toast = LocalToast.current
    var busy by remember { mutableStateOf(false) }
    DisposableEffect(host, page) { onDispose { HomeProjection.stopGrowing?.invoke() } }
    if (host != null && HomeProjection.localPanel()) {
        val strip = !HomeProjection.wayBack(context)
        ProjectionSlot(Modifier.fillMaxSize().padding(top = if (strip) header.dp else 0.dp, bottom = tallFoot(foot)), goal) {}
    }
    return grow@{
        if (busy) return@grow
        // the car shows its camera or its lock: nothing gets larger over that, and nothing is opened
        if (HomeProjection.localPanel() && !carShowsNothing()) return@grow
        val target = Rect(goal.bounds)
        HomeProjection.placing?.cancel()                 // one way at a time
        val place = host?.exposedSlot?.let { Rect(it) }
        if (host == null || place == null || target.isEmpty || !HomeProjection.localPanel() || !OreoPanel.movable()) { then(); return@grow }
        busy = true
        HomeProjection.grown = null
        val growing = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                // Driftwood stays in front of it: CoastPlay's window is black at its new size until the phone has sent the new
                // picture, and would cover the page with that. Taking the front is for Park; while driving CoastPlay comes up instead.
                val behind = window.isWindowFocused || OreoPanel.parked() && host.comeForward()
                val there = (behind || carShowsNothing() && HomeProjection.open(context, target)) && withTimeoutOrNull(4000) {
                    kotlinx.coroutines.delay(if (behind) 0 else 120)
                    OreoPanel.fit(host.homeId, windowed = false, quick = true,
                        attempted = OreoPanel.FitAttempts(OreoPanel.area(HomeProjection.launchBounds(target)))) { Rect(target) }.bounds
                } == target
                if (there && behind) {
                    kotlinx.coroutines.delay(PICTURE_MS)
                    host.slide(place, target)
                }
                HomeProjection.stopGrowing = null
                if (there) HomeProjection.grown = target
                if (there || carShowsNothing()) then()
            } finally { busy = false; HomeProjection.stopGrowing = null; host.opening = null }
        }
        HomeProjection.placing = growing
        HomeProjection.stopGrowing = {
            HomeProjection.stopGrowing = null
            growing.cancel()
            if (host.slot == place) HomeProjection.arrive(host, place, toast)
        }
        growing.start()
    }
}

/**
 * Full screen: Driftwood's own window. It ends above the climate bar (the owner's Dock position), which CoastPlay as an ordinary app
 * would run under, and it opens in any gear but Reverse.
 * Where nothing else leads back ([HomeProjection.wayBack]) a strip of Driftwood stays above CoastPlay.
 * Both layouts keep the same header and measure the return slot in screen coordinates.
 * null leaves the previous layout choice intact if launch fails. */
@Composable
internal fun ExpandedCoastPlay(host: PanelWindow, home: FrameBox?, header: Float, turned: Boolean, foot: Float? = null, finish: (Boolean?) -> Unit) {
    val context = LocalContext.current
    val bottom = if (turned) 0.dp else tallFoot(foot)
    val full = rememberHomeProjection(true, true, true, { if (!it) finish(null) }, expanded = true) ?: return
    val toast = LocalToast.current
    var returning by remember { mutableStateOf(false) }
    val destination = remember { ProjectionPanel(Rect(), false) {} }
    Box(Modifier.fillMaxSize()) {
        if (home != null) ProjectionSlot(Modifier.absoluteOffset(home.x.dp, home.y.dp).size(home.w.dp, home.h.dp), destination) {}
        var strip by remember { mutableStateOf(!HomeProjection.wayBack(context)) }
        // The way back that was there can go while CoastPlay fills the screen (the buttons service ends, Home isn't heard any more).
        LaunchedEffect(Unit) {
            var none = 0
            while (!strip) {
                kotlinx.coroutines.delay(1500)
                none = if (HomeProjection.wayBack(context)) 0 else none + 1
                if (none >= 3) { strip = true }
            }
        }
        val top = if (!strip) 0.dp else if (turned) 80.dp else header.dp
        val topPx = with(androidx.compose.ui.platform.LocalDensity.current) { top.roundToPx() }
        // The display turns before either freeform task changes bounds. Keep the current cutout
        // and return shortcut until Android confirms the new size. Never launch on a turn.
        var fitted by remember { mutableStateOf<Pair<Boolean, Boolean>?>(turned to strip) }
        LaunchedEffect(turned, strip) {
            if (!HomeProjection.localPanel() || fitted == (turned to strip)) return@LaunchedEffect
            if (host.slot == null) return@LaunchedEffect
            fitted = null
            HomeProjection.leavePanel()?.join()
            var attempts = 0
            while (host.slot != null && !host.dismissed && !returning) {
                if (!OreoPanel.movable() || OreoPanel.carShowsCamera() || host.sheetVisible) {
                    kotlinx.coroutines.delay(650)
                    continue
                }
                attempts++
                val placed = OreoPanel.rotate(host.homeId, turned, topPx) { Rect(full.bounds) }
                if (placed != null) {
                    host.slot = placed
                    fitted = turned to strip
                    break
                }
                // as long as it has the wrong size: a turn can take the car a while, and nothing else would put it right
                if (attempts == TURN_QUICK) OreoPanel.note("turned · CoastPlay hasn't taken the new size yet")
                kotlinx.coroutines.delay(if (attempts < TURN_QUICK) 650 else 3_000)
            }
        }
        Box(if (top.value > 0f) Modifier.fillMaxWidth().height(top) else Modifier, contentAlignment = Alignment.Center) {
            val returnToPage: () -> Unit = {
                when {
                    returning -> Unit
                    HomeProjection.localPanel() && host.slot == null -> finish(null)      // CoastPlay never came
                    turned && HomeProjection.localPanel() -> {
                        if (OreoPanel.movable() && !OreoPanel.carShowsCamera() &&
                            PanelShortcut.ours(host.exposedSlot != null, org.oceanlive.nova.icc.BackButtonService.frontPackage, context.packageName)) {
                            host.dismiss { finish(false) }
                            host.comeForward()
                        }
                    }
                    !HomeProjection.localPanel() -> {
                        // Keep the player in front. Prepare Home underneath while the
                        // freeform window manager resizes the existing player task.
                        val target = Rect(destination.bounds)
                        if (home != null && !target.isEmpty && host.exposedSlot != null &&
                            OreoPanel.entry() != OreoPanel.Entry.BLOCKED &&
                            HomeProjection.freeform(context) && HomeProjection.open(context, target)) {
                            host.returned = target
                        }
                        finish(home != null)
                    }
                    OreoPanel.entry() == OreoPanel.Entry.BLOCKED -> Unit
                    !OreoPanel.usable() && OreoPanel.carShowsCamera() -> Unit
                    !OreoPanel.usable() -> {
                        finish(false)
                        // CoastPlay keeps its size while the gear isn't read, so the page has to come in front of it
                        if (OreoPanel.pageMayCome(OreoPanel.entry(), org.oceanlive.nova.icc.BackButtonService.lockShowing())) host.comeForward()
                    }
                    home == null || destination.bounds.isEmpty -> toast("Return needs upright Driftwood")
                    else -> {
                        returning = true
                        host.opening = host.slot?.let { Rect(it) }
                        HomeProjection.arrive(host, Rect(destination.bounds), toast)
                        finish(true)
                    }
                }
            }
            BindPanelShortcut(host, expanded = true, onTap = returnToPage)
            if (strip) PanelReturnButton(if (returning) "Returning…" else "Return to Driftwood", onClick = returnToPage)
        }
        ProjectionSlot(Modifier.fillMaxSize().padding(top = top, bottom = bottom), full) {}
    }
}
