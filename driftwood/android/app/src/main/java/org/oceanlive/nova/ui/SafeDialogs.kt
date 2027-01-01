package org.oceanlive.nova.ui

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogWindowProvider

/**
 * Dialogs that can never crash Driftwood.
 *
 * A Compose Dialog / AlertDialog (and a DropdownMenu's popup) is a window of its own. Android lets an app add one only
 * on top of one of its activities. Driftwood also draws Compose in windows that belong to no activity: the floating
 * Driftwood while driving (icc/DriveOverlay.kt, the whole NovaApp in an accessibility overlay), the quick settings
 * sheet (icc/QuickStrip.kt) and the voice panel (ui/VoiceOverlay.kt). A dialog opened from one of those has the
 * accessibility service's window token, Android refuses it ("Unable to add window -- token ... is not for an
 * application", BadTokenException) and, because Compose shows it inside a frame, the whole app went down.
 *
 * Every dialog in ui/ goes through [NovaAlertDialog], [NovaDialog] or [NovaDropdownMenu]: in an activity they are the
 * usual Material windows; anywhere else they are drawn inline, as a card in the screen itself (no window at all).
 * SafeDialogsTest fails the build if a screen calls Material's AlertDialog / Dialog / DropdownMenu directly.
 */

/** False in Compose hosted by a window that is not an activity's (the overlay hosts provide it). */
val LocalDialogsAllowed = staticCompositionLocalOf { true }

/** Pure: whether a real dialog window may open, or the inline card is drawn instead. */
object DialogPolicy {
    fun windowed(preview: Boolean, hostAllows: Boolean, activity: Boolean): Boolean = preview || (hostAllows && activity)
}

/**
 * Whether [c] is (or wraps) an activity, where a dialog window can open. False for a service's context (the floating
 * Driftwood, the quick settings sheet, the voice panel), whose window token is not an application's.
 */
internal fun hasActivity(c: Context): Boolean =
    generateSequence(c) { (it as? android.content.ContextWrapper)?.baseContext }.take(20).any { it is android.app.Activity }

/** Whether this composition may open dialog windows (see the file's note). */
@Composable
fun dialogsAllowed(): Boolean {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    val host = LocalDialogsAllowed.current
    val activity = remember(context) { hasActivity(context) }
    return DialogPolicy.windowed(preview, host, activity)
}

/** Material's AlertDialog in an activity; the same content as an inline card in an overlay window. */
@Composable
fun NovaAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) = AsRead {
    if (dialogsAllowed()) {
        AlertDialog(onDismissRequest = onDismissRequest, confirmButton = { CarKeysInDialog(); confirmButton() }, modifier = modifier,
            dismissButton = dismissButton, title = title, text = text)
    } else {
        InlineCard(modifier) {
            title?.let { ProvideTextStyle(MaterialTheme.typography.titleLarge) { it() } }
            // bounded: a scrolling text inside a scrolling screen needs a maximum height
            text?.let { Box(Modifier.padding(top = 10.dp).heightIn(max = 420.dp)) { ProvideTextStyle(MaterialTheme.typography.bodyMedium) { it() } } }
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically) {
                dismissButton?.invoke()
                confirmButton()
            }
        }
    }
}

/** Compose's Dialog in an activity ([fullScreen]: the whole screen wide); its content inline in an overlay window. */
@Composable
fun NovaDialog(onDismissRequest: () -> Unit, fullScreen: Boolean = false, content: @Composable () -> Unit) {
    if (dialogsAllowed()) {
        if (!fullScreen) Dialog(onDismissRequest = onDismissRequest) { CarKeysInDialog(); content() }
        else Dialog(onDismissRequest = onDismissRequest,
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) { CarKeysInDialog(); content() }
    } else Box(Modifier.padding(vertical = 8.dp).heightIn(max = 620.dp)) { content() }
}

/**
 * Called inside a dialog window's content: that window holds focus while open, so the car's keys (287/288, the volume
 * roller) reach it and not MainActivity.dispatchKeyEvent. Routes them through CarButtonsRunner first (icc/CarKeyFrame.kt).
 */
@Composable
private fun CarKeysInDialog() {
    if (LocalInspectionMode.current) return
    val view = LocalView.current
    DisposableEffect(view) {
        val w = (view as? DialogWindowProvider)?.window ?: (view.parent as? DialogWindowProvider)?.window
        org.oceanlive.nova.icc.CarKeyFrame.routeDialog(w, view.context, "dialog")
        onDispose { }
    }
}

/** Material's DropdownMenu (a popup window) in an activity; the items as an inline list in an overlay window. */
@Composable
fun NovaDropdownMenu(expanded: Boolean, onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) = AsRead {
    if (dialogsAllowed()) DropdownMenu(expanded = expanded, onDismissRequest = onDismissRequest, content = content)
    else if (expanded) InlineCard(Modifier.widthIn(max = 420.dp), padding = 6, content = content)
}

@Composable
private fun InlineCard(modifier: Modifier, padding: Int = 18, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier.padding(vertical = 8.dp),
        shape = RoundedCornerShape(20.dp),
        color = NovaColors.Panel.copy(alpha = 1f),
        border = BorderStroke(1.dp, NovaColors.EdgeHi),
        shadowElevation = 6.dp,
    ) {
        CompositionLocalProvider(LocalContentColor provides NovaColors.Ink) {
            Column(Modifier.padding(padding.dp), content = content)
        }
    }
}
