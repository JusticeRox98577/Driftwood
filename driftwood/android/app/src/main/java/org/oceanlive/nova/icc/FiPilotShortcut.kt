package org.oceanlive.nova.icc

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.link.Gear

/**
 * Settings, "Open FiPilot's speed warning on start": when the car starts, Nova opens Fisker's
 * Settings, Driving Assistance, FiPilot page and stops at "Speed Limit Assistance", so switching the speed
 * warning off for this drive is one tap. Nova never taps the switch itself: the EU's speed assistant (ISA)
 * must come back on every drive and only the driver may turn it off.
 *
 * Fisker's app has no link to that page, so the Nova back button (an accessibility service) taps through
 * the menus by their labels. The labels are read from Fisker's own app, so they match the car's language.
 */
object FiPilotShortcut {
    private const val PREFS = "nova"
    private const val KEY = "openFiPilotOnStart"
    private const val KEY_BOOT = "openFiPilotBootId"
    const val FISKER = "com.tomtom.ivi.fisker.product.fiskerapp"

    fun enabled(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
    fun setEnabled(c: Context, on: Boolean) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()

    /** The menus to tap, in order; each step is one or more of Fisker's string names (the first found is used). */
    val STEPS = listOf(
        listOf("ttivi_vehicle_settings_menuitem_name", "menu_item_settings", "status_bar_settings", "options_panel_settings_button_text"),
        listOf("fsr_settings_driver_assistants_header"),
        listOf("fsr_settings_driving_assistance_fi_pilot_menu"),
    )
    /** Where it stops: brought on screen, never tapped. */
    val TARGET = listOf("fsr_settings_fi_pilot_speed_limit_control_header", "fsr_settings_driver_assistants_speed_limit_subheader")

    /** Fisker's text for each string name, in the car's language; missing names are left out. */
    fun labels(c: Context, names: List<String>): List<String> {
        val res = runCatching { c.packageManager.getResourcesForApplication(FISKER) }.getOrNull() ?: return emptyList()
        return names.mapNotNull { n ->
            val id = res.getIdentifier(n, "string", FISKER)
            if (id == 0) null else runCatching { res.getString(id) }.getOrNull()?.takeIf { it.isNotBlank() }
        }.distinct()
    }

    /** True when a node's text or description is exactly one of [labels] (case and spaces ignored). */
    fun matches(text: CharSequence?, labels: List<String>): Boolean {
        val t = text?.toString()?.trim()?.lowercase() ?: return false
        return labels.any { it.trim().lowercase() == t }
    }

    /** Pure: what one tick of a run does. */
    enum class Tick { GO, STOP_GEAR, STOP_TIMED_OUT }

    /**
     * Pure: a run taps through Fisker's menus only while the gear lets it ([mayGo]). Any other stops it at once, before
     * anything else; so does running out of time.
     */
    fun tick(gearOk: Boolean, timedOut: Boolean): Tick = when {
        !gearOk -> Tick.STOP_GEAR
        timedOut -> Tick.STOP_TIMED_OUT
        else -> Tick.GO
    }

    /**
     * Whether a run may go on: one the driver [asked] for in any gear but Reverse, where the camera shows; the one at the
     * car's start only in Park (gear P known).
     */
    private fun mayGo(asked: Boolean): Boolean =
        org.oceanlive.nova.Hub.state.value.vehicle.let { if (asked) !Driving.reversing(it) else Driving.parked(it) }

    private val main by lazy { Handler(Looper.getMainLooper()) }
    /** A run is going on (climate AUTO at start waits for it, and it for climate). */
    @Volatile var running = false
        private set

    /** Whether the page is still to be opened at this car start, as far as the settings say. */
    internal fun due(c: Context): Boolean = enabled(c) && BootId.now != c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_BOOT, null)

    /** Pure: at car start, whether to open the page now, wait for the gear, or not at all (already done, not in Park). */
    fun startCheck(enabled: Boolean, gearKnown: Boolean, parked: Boolean, bootId: String, lastBootId: String?, waitedMs: Long): Start = when {
        !enabled || bootId == lastBootId -> Start.SKIP
        !gearKnown -> if (waitedMs < ClimateAutoOnStart.GEAR_WAIT_MS) Start.WAIT else Start.SKIP
        !parked -> Start.SKIP
        else -> Start.RUN
    }
    enum class Start { RUN, WAIT, SKIP }

    /**
     * The car started (the Driftwood back button did): opens the page once per car start, as soon as the gear is known
     * and it is Park. Returns whether it started right now; with the gear not known yet it looks again each second.
     * [alive]: the service is still the running one.
     */
    fun atStart(svc: AccessibilityService, alive: () -> Boolean, since: Long = SystemClock.elapsedRealtime(), open: () -> Unit): Boolean {
        if (!alive()) return false
        val v = org.oceanlive.nova.Hub.state.value.vehicle
        val prefs = svc.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return when (startCheck(enabled(svc), v != null && v.gear != Gear.UNKNOWN, Driving.parked(v), BootId.now, prefs.getString(KEY_BOOT, null),
            SystemClock.elapsedRealtime() - since)) {
            Start.WAIT -> { main.postDelayed({ atStart(svc, alive, since, open) }, 1_000); false }
            // the last of the start's runs: once it is left out or has begun, nothing more is to come (icc/StartRuns.kt)
            Start.SKIP -> { StartRuns.over(); false }
            Start.RUN -> run(svc, asked = false, open).also { if (it) prefs.edit().putString(KEY_BOOT, BootId.now).apply(); StartRuns.over() }
        }
    }

    /**
     * Runs once: [open] brings Fisker's app up, then each menu is tapped as it appears (checked every 0.5 s,
     * up to 25 s in all). Gives up quietly if a label never shows up. Returns whether it started (never while
     * climate AUTO at start, ClimateAutoOnStart.kt, is running: that one hands over to this one when it is done).
     * [asked]: by the driver's own tap ([mayGo]).
     */
    fun run(svc: AccessibilityService, asked: Boolean, open: () -> Unit): Boolean {
        if (running || ClimateAutoOnStart.running || FiskerClimateOpen.running || FiskerCameraTap.running) return false
        if (!mayGo(asked)) return false
        val steps = STEPS.map { labels(svc, it) }
        val target = labels(svc, TARGET)
        if (steps.any { it.isEmpty() } || target.isEmpty()) return false      // not Fisker's app as we know it
        running = true
        DriveLog.add("FiPilot shortcut: start")
        open()
        var step = 0
        val deadline = SystemClock.elapsedRealtime() + 25_000       // not the clock: the car sets it while starting
        val worker = AutomationThread.handler
        val tick = object : Runnable {
            override fun run() {
                when (tick(mayGo(asked), SystemClock.elapsedRealtime() > deadline)) {
                    Tick.STOP_GEAR -> { running = false; DriveLog.add("FiPilot shortcut: stopped, ${if (asked) "Reverse" else "not in Park"} (step $step)"); return }
                    Tick.STOP_TIMED_OUT -> { running = false; DriveLog.add("FiPilot shortcut: gave up (step $step)"); return }
                    Tick.GO -> {}
                }
                val root = runCatching { svc.rootInActiveWindow }.getOrNull()
                if (root != null && root.packageName?.toString() == FISKER) {
                    if (step < steps.size) {
                        // a later menu already showing (the app remembered where it was): skip ahead
                        val later = (steps.size - 1 downTo step).firstOrNull { find(root, steps[it]) != null && it > step }
                        if (find(root, target) != null) step = steps.size
                        else if (later != null) step = later
                        val n = if (step < steps.size) find(root, steps[step]) else null
                        if (n != null && click(n, asked)) step++
                    }
                    if (step >= steps.size) {
                        val t = find(root, target)
                        if (t != null && mayGo(asked)) { t.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id); running = false; DriveLog.add("FiPilot shortcut: at Speed Limit Assistance"); return }
                        scrollAny(root, asked)
                    }
                }
                worker.postDelayed(this, 500)
            }
        }
        worker.postDelayed(tick, 1500)
        return true
    }

    private fun find(root: AccessibilityNodeInfo, labels: List<String>): AccessibilityNodeInfo? {
        for (l in labels) {
            root.findAccessibilityNodeInfosByText(l)?.firstOrNull { matches(it.text, labels) || matches(it.contentDescription, labels) }
                ?.let { return it }
        }
        return null
    }

    /** Taps the node, or the nearest parent that takes taps (list rows usually do). */
    private fun click(n: AccessibilityNodeInfo, asked: Boolean): Boolean {
        if (!mayGo(asked)) return false
        var x: AccessibilityNodeInfo? = n
        repeat(6) {
            val cur = x ?: return false
            if (cur.isClickable) return mayGo(asked) && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)   // the walk up can take a while
            x = cur.parent
        }
        return false
    }

    /** Scrolls Fisker's list on. */
    private fun scrollAny(root: AccessibilityNodeInfo, asked: Boolean) {
        if (!mayGo(asked)) return
        val q = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        var seen = 0
        while (q.isNotEmpty() && seen < 400) {
            val n = q.removeFirst(); seen++
            if (n.isScrollable) { if (mayGo(asked)) n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD); return }
            for (i in 0 until n.childCount) n.getChild(i)?.let { q.add(it) }
        }
    }
}
