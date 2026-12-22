package org.oceanlive.nova.icc

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import org.oceanlive.nova.car.Driving

/**
 * The dock strip's Climate and Defrost buttons (ui/DockStrip.kt), in Park: Fisker's app comes to the front and the
 * Driftwood back button (BackButtonService.kt) taps Fisker's own Climate button once, so Fisker's climate screen with
 * the real controls shows. Nothing else is tapped: the driver presses AUTO, defrost or the temperature there.
 *
 * Same rules as climate AUTO at start (ClimateAutoOnStart.kt): Park only (gear P known), checked before the tap;
 * never while another run is going; a button whose text is on the forbidden list (notices, drive modes, driver
 * assistance) is never tapped; gives up quietly after a few seconds.
 */
object FiskerClimateOpen {
    @Volatile var running = false
        private set

    private const val BUDGET_MS = 6_000L

    /** Pure: one look at Fisker's screen. */
    enum class Step { WAIT, TAP_MENU, DONE, STOP }

    /**
     * Pure: what to do on one look. [panelShowing]: Fisker's climate screen is up (AUTO, SYNC or A/C on screen);
     * [menuFound]: its Climate button is on screen.
     */
    fun step(parked: Boolean, fiskerFront: Boolean, panelShowing: Boolean, menuFound: Boolean, tapped: Boolean, timedOut: Boolean): Step = when {
        !parked -> Step.STOP
        fiskerFront && panelShowing -> Step.DONE
        timedOut -> Step.STOP
        fiskerFront && menuFound && !tapped -> Step.TAP_MENU
        else -> Step.WAIT
    }

    /** Starts one run: [open] brings Fisker's app to the front. False when it can't start. */
    fun run(svc: AccessibilityService, open: () -> Unit): Boolean {
        if (running || ClimateAutoOnStart.running || FiPilotShortcut.running || FiskerCameraTap.running) return false
        if (!parked()) return false
        val menu = FiPilotShortcut.labels(svc, ClimateAutoOnStart.MENU_LABEL)
        val panel = FiPilotShortcut.labels(svc, ClimateAutoOnStart.AUTO_LABEL + ClimateAutoOnStart.SYNC_LABEL + ClimateAutoOnStart.AC_LABEL)
        // no Climate or panel label read from Fisker's app (not on this car, or hidden): nothing to look for, so no 6 s wait
        if (menu.isEmpty() && panel.isEmpty()) return false
        val forbidden = FiPilotShortcut.labels(svc, ClimateAutoOnStart.FORBIDDEN_LABEL)
        running = true
        DriveLog.add("dock Climate: open Fisker's climate screen")
        val oldInfo = runCatching { svc.serviceInfo }.getOrNull()
        val oldFlags = oldInfo?.flags
        runCatching { oldInfo?.let { it.flags = it.flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS; svc.serviceInfo = it } }
        open()
        val start = SystemClock.elapsedRealtime()       // not the clock: the car may set it meanwhile
        val worker = AutomationThread.handler
        var tapped = false
        fun end(why: String) {
            running = false
            runCatching { if (oldInfo != null && oldFlags != null) { oldInfo.flags = oldFlags; svc.serviceInfo = oldInfo } }
            DriveLog.add("dock Climate: $why")
        }
        val tick = object : Runnable {
            override fun run() {
                val root = runCatching { svc.rootInActiveWindow }.getOrNull()
                try {
                    val front = root?.packageName?.toString() == ClimateAutoOnStart.FISKER
                    val panelUp = root != null && front && (byId(root, ClimateAutoOnStart.ID_AUTO) != null || byText(root, panel) != null)
                    val menuNode = if (root != null && front) byId(root, ClimateAutoOnStart.ID_MENU_CLIMATE) ?: byText(root, menu) else null
                    when (step(parked(), front, panelUp, menuNode != null, tapped, SystemClock.elapsedRealtime() - start > BUDGET_MS)) {
                        Step.DONE -> { end("climate screen showing"); return }
                        Step.STOP -> { end(if (!parked()) "stopped: not in Park" else "gave up: no Climate button"); return }
                        Step.TAP_MENU -> {
                            if (menuNode != null && !ClimateAutoOnStart.isForbidden(menuNode.text, menuNode.contentDescription, forbidden) && click(menuNode)) tapped = true
                            else { end("the Climate button didn't take the press"); return }
                        }
                        Step.WAIT -> {}
                    }
                } finally {
                    runCatching { root?.recycle() }
                }
                worker.postDelayed(this, 500)
            }
        }
        worker.postDelayed(tick, 900)
        return true
    }

    private fun parked() = Driving.parked(org.oceanlive.nova.Hub.state.value.vehicle)

    private fun byId(root: AccessibilityNodeInfo, id: String): AccessibilityNodeInfo? =
        runCatching { root.findAccessibilityNodeInfosByViewId(id) }.getOrNull()?.firstOrNull { it.isVisibleToUser }

    private fun byText(root: AccessibilityNodeInfo, labels: List<String>): AccessibilityNodeInfo? {
        for (l in labels) {
            runCatching { root.findAccessibilityNodeInfosByText(l) }.getOrNull()
                ?.firstOrNull { it.isVisibleToUser && (FiPilotShortcut.matches(it.text, labels) || FiPilotShortcut.matches(it.contentDescription, labels)) }
                ?.let { return it }
        }
        return null
    }

    /** Taps the node, or the nearest parent that takes taps, in Park only. */
    private fun click(n: AccessibilityNodeInfo): Boolean {
        if (!parked()) return false
        var x: AccessibilityNodeInfo? = n
        repeat(6) {
            val cur = x ?: return false
            if (cur.isClickable) return parked() && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)   // the walk up can take a while
            x = cur.parent
        }
        return false
    }
}
