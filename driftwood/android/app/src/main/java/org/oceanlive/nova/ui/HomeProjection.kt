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
    fun requestHost(toast: (String) -> Unit) {
        if (!OreoPanel.parked()) return
        val overlay = org.oceanlive.nova.icc.DriveOverlay
        val resume = overlay.needsActivity
        if (!overlay.showing || resume == null) {
            toast("CoastPlay window unavailable. Reopen Driftwood Home and retry.")
            return
        }
        handoff.value = android.os.SystemClock.elapsedRealtime()
        resume()
    }

    fun consumeHostRequest(request: Long): Boolean {
        if (handoff.value != request) return false
        handoff.value = null
        return OreoPanel.acceptHandoff(android.os.SystemClock.elapsedRealtime() - request, OreoPanel.entry())
    }

    /** A launch whose window was never seen in its place. Home finishes it once, on its next chance (main thread). */
    var unfinished: OreoPanel.FitAttempts? = null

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
        val result = OreoPanel.fit(host.homeId, windowed = !expanded, attempted = launch) { Rect(bounds) }
        val placed = result.bounds
        if (placed != null) HomeProjection.unfinished = null
        if (placed != null && host.slot == target) {
            host.slot = placed
            if (!expanded) host.requestPageFocus()
        }
        if (placed == null && host.slot == target) {
            host.slot = null
            onRestoreChange(false)
            toast("CoastPlay · ${result.reason}")
        }
    }
    // Moving Home into the freeform stack can replace this screen and cancel the placement
    // it had just started. Go on with that launch: CoastPlay is running and has the focus.
    fun finish(): Boolean {
        if (expanded || host == null || host.dismissed || bounds.isEmpty ||
            !HomeProjection.localPanel() || !OreoPanel.parked()) return false
        val launch = HomeProjection.unfinished ?: return false
        HomeProjection.unfinished = null
        launch.resume()
        val target = Rect(bounds)
        host.slot = target
        place(host, target, launch)
        return true
    }
    val open: () -> Unit = open@{
        if (!active || bounds.isEmpty) return@open
        val target = Rect(bounds)
        if (HomeProjection.localPanel() && !OreoPanel.parked()) {
            if (OreoPanel.entry() == OreoPanel.Entry.STANDARD) {
                CoastPlaySwap.installed(context.packageManager)?.let { CoastPlayKey.tap(context, it, here) }
            }
            return@open
        }
        if (HomeProjection.localPanel() && host == null) {
            HomeProjection.requestHost(toast)
            onRestoreChange(false)
            return@open
        }
        val opened = HomeProjection.open(context, target)
        if (opened) host?.let { it.dismissed = false; it.slot = target }
        if (opened && host != null && HomeProjection.localPanel()) {
            val launch = OreoPanel.FitAttempts(OreoPanel.area(HomeProjection.launchBounds(target)))
            HomeProjection.unfinished = launch.takeUnless { expanded }
            place(host, target, launch)
        }
        onRestoreChange(opened)
        if (!opened) toast("Could not open CoastPlay")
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
            if (host != null) host.slot = if (expanded) host.returned else null
        }
    }
    // Restore once on entry, never just because the window was closed or Home recomposed.
    var restoring by remember(active) { mutableStateOf(active && restore) }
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
            } else if (HomeProjection.localPanel() && !OreoPanel.parked()) {
                onRestoreChange(false)
            } else if (!bounds.isEmpty && (window.isWindowFocused || withTimeoutOrNull(600) {
                    snapshotFlow { window.isWindowFocused }.first { it }
                } == true)) {
                open()
                // Reveal the normal controls if Android declines to bring the task forward.
                withTimeoutOrNull(1500) { snapshotFlow { window.isWindowFocused }.first { !it } }
            } else if (!finish() && HomeProjection.localPanel()) {
                OreoPanel.note("restoring · Home has no place for it or isn't in front")
            }
            restoring = false
        }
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
                else HomeProjection.requestHost(toast)
        }
    }
}

/** A sibling of the header and page, outside AnimatedContent and all page scrolling. */
@Composable
internal fun DockedCoastPlay(region: FrameBox, panel: ProjectionPanel, expand: (() -> Unit)?, close: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(region.y.dp), contentAlignment = Alignment.Center) {
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            if (expand != null) BigButton("Full screen", false, height = 56.dp, onClick = expand)
            BigButton("Hide CoastPlay", true, height = 56.dp, onClick = close)
        }
    }
    ProjectionSlot(Modifier.fillMaxWidth().height(region.h.dp), panel) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            BigButton("Open CoastPlay here", true, onClick = panel.open)
        }
    }
}

/** Both layouts keep the same header and measure the return slot in screen coordinates.
 * null leaves the previous layout choice intact if launch fails. */
@Composable
internal fun ExpandedCoastPlay(host: PanelWindow, home: FrameBox?, header: Float, finish: (Boolean?) -> Unit) {
    val context = LocalContext.current
    val lift by DockLift.flow(context).collectAsState()
    val bottom = if (LocalPlatform.current == Platform.ICC) lift.coerceIn(0, 240).dp else 0.dp
    val full = rememberHomeProjection(true, true, true, { if (!it) finish(null) }, expanded = true) ?: return
    val scope = rememberCoroutineScope()
    val toast = LocalToast.current
    var returning by remember { mutableStateOf(false) }
    val destination = remember { ProjectionPanel(Rect(), false) {} }
    Box(Modifier.fillMaxSize()) {
        if (home != null) ProjectionSlot(Modifier.absoluteOffset(home.x.dp, home.y.dp).size(home.w.dp, home.h.dp), destination) {}
        Box(Modifier.fillMaxWidth().height(header.dp), contentAlignment = Alignment.Center) {
            PanelReturnButton(if (returning) "Returning…" else "Return to Driftwood") {
                when {
                    returning -> Unit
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
                    !OreoPanel.parked() -> finish(false)
                    home == null || destination.bounds.isEmpty -> toast("Return needs upright Driftwood")
                    else -> {
                        returning = true
                        scope.launch {
                            try {
                                val result = OreoPanel.fit(host.homeId, windowed = true, returning = true) { Rect(destination.bounds) }
                                if (result.bounds == null) toast("CoastPlay · ${result.reason}")
                                else {
                                    host.returned = result.bounds
                                    host.requestPageFocus()
                                    finish(true)
                                }
                            } finally { returning = false }
                        }
                    }
                }
            }
        }
        ProjectionSlot(Modifier.fillMaxSize().padding(top = header.dp, bottom = bottom), full) {}
    }
}
