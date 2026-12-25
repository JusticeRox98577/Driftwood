package org.oceanlive.nova.ui

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.oceanlive.nova.BuildConfig
import org.oceanlive.nova.Platform
import org.oceanlive.nova.icc.CoastPlaySwap
import kotlin.math.roundToInt

/** Emulator experiment. Android owns the freeform task and may ignore launch bounds. */
internal object HomeProjection {
    fun available(context: Context) = BuildConfig.DEBUG &&
        Build.HARDWARE in setOf("ranchu", "goldfish") && Platform.isIcc(context)

    fun open(context: Context, bounds: Rect): Boolean {
        if (!available(context) || bounds.isEmpty) return false
        val pm = context.packageManager
        val pkg = CoastPlaySwap.installed(pm) ?: return false
        val intent = pm.getLaunchIntentForPackage(pkg) ?: return false
        intent.setClassName(pkg, "com.shilapi.xcertplay.CarPlayHostActivity")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        return runCatching {
            if (Build.VERSION.SDK_INT == 27) {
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

/** The layout supplies a region and its usual content. No theme or Road View assumptions. */
internal class ProjectionPanel(
    val bounds: Rect,
    val restoring: Boolean,
    val open: () -> Unit,
)

@Composable
internal fun rememberHomeProjection(
    enabled: Boolean, active: Boolean, restore: Boolean, onRestoreChange: (Boolean) -> Unit,
): ProjectionPanel? {
    val context = LocalContext.current
    if (!enabled || !HomeProjection.available(context)) return null
    val bounds = remember { Rect() }
    val toast = LocalToast.current
    val window = LocalWindowInfo.current
    val open: () -> Unit = {
        val opened = HomeProjection.open(context, Rect(bounds))
        onRestoreChange(opened)
        if (!opened) toast("Could not open CoastPlay on the emulator")
    }
    // Restore once on entry, never just because the window was closed or Home recomposed.
    var restoring by remember(active) { mutableStateOf(active && restore) }
    LaunchedEffect(active) {
        if (restoring) {
            if (bounds.isEmpty) withFrameNanos { }
            if (!bounds.isEmpty && window.isWindowFocused) {
                open()
                // Reveal the normal controls if Android declines to bring the task forward.
                withTimeoutOrNull(1500) { snapshotFlow { window.isWindowFocused }.first { !it } }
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
        if (!panel.restoring) content()
    }
}
