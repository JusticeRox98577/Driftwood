package org.oceanlive.nova.ui

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView
import org.oceanlive.nova.icc.BackButtonService
import org.oceanlive.nova.icc.CoastPlaySwap

/** Main-thread registration for the currently composed Activity, never the driving overlay. */
internal class PanelShortcut {
    class Action(val expanded: Boolean, val available: () -> Boolean, val click: () -> Unit)
    private var active: Action? = null
    fun attach(action: Action) { active = action }
    fun detach(action: Action) { if (active === action) active = null }
    fun expanded(): Boolean? = active?.takeIf { it.available() }?.expanded

    fun tap(returnOnly: Boolean): Boolean {
        val action = active ?: return false
        if ((returnOnly && !action.expanded) || !action.available()) return false
        action.click()
        return true
    }

    companion object {
        val current = PanelShortcut()

        /** Pure: there is a way out of full screen also while the gear isn't read; into it only with one. Neither in Reverse nor with a camera open. */
        fun answers(expanded: Boolean, entry: OreoPanel.Entry): Boolean =
            if (expanded) entry != OreoPanel.Entry.BLOCKED else entry == OreoPanel.Entry.PANEL

        /**
         * Pure: whether Driftwood's screen with CoastPlay's window in it is what the driver sees, whichever of the two has the focus.
         * [front]: the app whose screen came up last. A CoastPlay that ran already and only got the focus, or another size, says
         * nothing, so Driftwood still counts as that one: the floating Driftwood button did nothing in the tall view (2026-12-30).
         * Null: the buttons service, which would know, doesn't run; the caller has looked that this screen isn't covered.
         */
        fun ours(slot: Boolean, front: String?, nova: String): Boolean = slot && (front == null || front == nova || front in CoastPlaySwap.PACKAGES)
    }
}

@Composable
internal fun BindPanelShortcut(host: PanelWindow, expanded: Boolean, onTap: () -> Unit) {
    val view = LocalView.current
    val activity = host.activity
    val click by rememberUpdatedState(onTap)
    val hasSlot = host.exposedSlot != null
    DisposableEffect(host, expanded, view, hasSlot) {
        val action = PanelShortcut.Action(expanded, {
            val ours = PanelShortcut.ours(host.exposedSlot != null, BackButtonService.frontPackage, activity.packageName)
            activity.taskId == host.homeId && !activity.isFinishing && !activity.isDestroyed &&
                view.isShown && view.windowVisibility == View.VISIBLE && !host.sheetVisible &&
                (view.hasWindowFocus() || ours) &&
                PanelShortcut.answers(expanded, OreoPanel.entry())
        }) { click() }
        PanelShortcut.current.attach(action)
        BackButtonService.panelChanged()
        onDispose {
            PanelShortcut.current.detach(action)
            BackButtonService.panelChanged()
        }
    }
}
