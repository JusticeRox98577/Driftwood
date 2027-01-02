package org.oceanlive.nova.icc

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import org.oceanlive.nova.ui.Text
import org.oceanlive.nova.ui.RowTitle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.ui.NovaColors
import org.oceanlive.nova.ui.NovaSwitch
import org.oceanlive.nova.ui.SettingStatus
import org.oceanlive.nova.ui.SettingSwitch
import org.oceanlive.nova.ui.SettingTitle
import org.oceanlive.nova.ui.Stock
import org.oceanlive.nova.ui.StockFirst
import org.oceanlive.nova.ui.kit.OutlinedButton
import org.oceanlive.nova.ui.leftOut
import java.lang.ref.WeakReference

/**
 * Settings, "Set climate to Auto at start": once per car start, in Park, Nova opens Fisker's climate screen, and
 * presses AUTO only when it can see that AUTO is off. Then it goes back to what was on screen before (or hands the
 * screen to the FiPilot shortcut, when that is on too: the two run one after the other, never on two timers).
 *
 * Fisker's app is not ours: the Nova back button (an accessibility service, BackButtonService.kt) only presses
 * Fisker's visible buttons, as a finger would. Buttons are found by Fisker's own view ids, or by Fisker's own
 * string names (read from Fisker's app, so they match the car's language), the same way as FiPilotShortcut.kt.
 *
 * Safety rules, all enforced in [decide] and [tap]:
 * - Park only (gear P from the supervisor; an unknown gear counts as not parked), checked before every step.
 * - AUTO is a toggle: it is pressed only when its state reads as off, never twice, never when the state can't be
 *   read. Nova may read "not marked" as off only after the owner taught it both states with Run now (AUTO on, Run
 *   now; AUTO off, Run now) on this version of Fisker's app ([Learn]). A press that doesn't show AUTO on forgets
 *   that and switches the start run off.
 * - Any notice, warning or confirm button in any window stops the run; Nova never confirms anything for the driver.
 * - An unexpected screen, or the driver using the screen, stops the run at once.
 * - At most once per car start, plus "Run now" in Settings; every step goes to DriveLog for the Drive check report.
 */
object ClimateAutoOnStart {
    private const val PREFS = "nova"
    private const val KEY = "climateAutoOnStart"
    private const val KEY_OLD_LEARNED = "climateAutoStateReadable"     // the first build's one-sided flag: no longer trusted
    private const val KEY_SAW_ON = "climateAutoSawOn"
    private const val KEY_SAW_OFF = "climateAutoSawOff"
    private const val KEY_VER = "climateAutoFiskerVer"
    private const val KEY_BOOT = "climateAutoBootId"
    private const val KEY_LAST = "climateAutoLast"
    const val FISKER = FiPilotShortcut.FISKER

    fun enabled(c: Context) = prefs(c).getBoolean(KEY, false)
    fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY, on).apply()
    /** True once the owner taught Nova both of AUTO's states on this version of Fisker's app. */
    fun learned(c: Context): Boolean { syncVersion(c); return learn(c).readable }
    private fun learn(c: Context) = Learn(prefs(c).getBoolean(KEY_SAW_ON, false), prefs(c).getBoolean(KEY_SAW_OFF, false))
    private fun saveLearn(c: Context, l: Learn) = prefs(c).edit().putBoolean(KEY_SAW_ON, l.sawOn).putBoolean(KEY_SAW_OFF, l.sawOff).apply()
    private fun forget(c: Context) = saveLearn(c, Learn(false, false))
    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** What Nova learned is for one version of Fisker's app: an update forgets it. */
    private fun syncVersion(c: Context) {
        val ver = fiskerVersion(c) ?: return
        val p = prefs(c)
        if (p.getString(KEY_VER, null) != ver || p.contains(KEY_OLD_LEARNED)) {
            if (p.getString(KEY_VER, null) != null || p.contains(KEY_OLD_LEARNED)) DriveLog.add("climate AUTO: Fisker's app changed, Nova must learn AUTO again")
            p.edit().putString(KEY_VER, ver).remove(KEY_OLD_LEARNED).putBoolean(KEY_SAW_ON, false).putBoolean(KEY_SAW_OFF, false).apply()
        }
    }
    @Suppress("DEPRECATION")
    private fun fiskerVersion(c: Context): String? =
        runCatching { c.packageManager.getPackageInfo(FISKER, 0).let { "${it.versionCode}/${it.versionName}" } }.getOrNull()

    // ---- what to look for (Fisker's view ids and string names) ----

    /** The side menu's Climate button (an ImageButton without text: found by id; the label is a fallback). */
    const val ID_MENU_CLIMATE = "$FISKER:id/bClimate"
    val MENU_LABEL = listOf("menu_item_climate")
    /** The climate screen (layout fisker_climate_panel): AUTO, SYNC and A/C in one window. */
    const val ID_AUTO = "$FISKER:id/hvac_auto_button"
    const val ID_SYNC = "$FISKER:id/hvac_sync_button"
    const val ID_AC = "$FISKER:id/hvac_ac_button"
    val AUTO_LABEL = listOf("fisker_hvac_airconditioning_mode_auto", "fisker_hvac_auto_button_text", "ttivi_hvac_toggle_airconditioning_auto")
    val SYNC_LABEL = listOf("fisker_hvac_airconditioning_mode_sync")
    val AC_LABEL = listOf("fisker_hvac_airconditioning_button_text")
    /** On screen = stop at once: a notice, a confirm button, or the panel's "Press brake pedal to activate". */
    val NOTICE_LABEL = listOf(
        "message_press_brake_pedal", "fsr_settings_driving_hyper_drive_mode",
        "confirm", "ttivi_common_action_confirm", "fsr_settings_connectivity_btn_confirm", "fsr_settings_connectivity_confirm",
        "ttivi_common_action_agreement_positive", "fsr_settings_privacy_safety_accept", "zxing_button_ok", "yes",
        "alexa_alert_dialog_yes_button", "suggestion_dialog_positive_button", "text_continue",
    )
    val FORBIDDEN_LABEL = NOTICE_LABEL + listOf(
        "fsr_settings_driving_rb_hyper", "fsr_settings_driving_rb_earth", "fsr_settings_driving_rb_fun",
        "fsr_settings_driving_header", "fsr_settings_driver_assistants_header", "fsr_settings_driving_assistance_fi_pilot_menu",
        "fsr_settings_fi_pilot_speed_limit_control_header", "fsr_settings_driver_assistants_speed_limit_subheader",
    )

    // ---- timings ----

    /** After the service starts (the car started): the same moment the FiPilot shortcut used to open Fisker's app. */
    const val START_DELAY_MS = 8_000L
    /** How long to wait for the car's gear at start before giving up for this drive. */
    const val GEAR_WAIT_MS = 15_000L
    /** The whole run, from opening Fisker's app to AUTO showing. */
    const val BUDGET_MS = 12_000L
    /** After pressing AUTO: how long it may take to show as on (not cut short by [BUDGET_MS]). */
    const val AUTO_CONFIRM_MS = 3_000L
    /** Looks after pressing Climate before a screen without the climate panel or the menu counts as unexpected. */
    const val GRACE_LOOKS = 3

    // ---- pure step logic (unit-tested) ----

    /** What accessibility says about the AUTO button. */
    data class AutoNode(
        val selected: Boolean, val checked: Boolean, val checkable: Boolean,
        val clickable: Boolean, val enabled: Boolean, val text: String? = null, val desc: String? = null,
    ) {
        val marked get() = checked || selected
    }

    enum class AutoState { ON, OFF, UNKNOWN }

    /**
     * What the owner taught Nova with Run now: AUTO seen marked while on ([sawOn]), and after that seen unmarked
     * ([sawOff]). Only with both does "not marked" mean off.
     */
    data class Learn(val sawOn: Boolean, val sawOff: Boolean) {
        val readable get() = sawOn && sawOff
    }

    /**
     * Pure: what one look at AUTO teaches. Only during the owner's Run now (at start nothing is learned), and only
     * from a button that isn't a real checkable one (that one reports its state anyway). Off counts only after on.
     */
    fun learnFrom(l: Learn, n: AutoNode, ownerRun: Boolean): Learn = when {
        !ownerRun || n.checkable -> l
        n.marked -> l.copy(sawOn = true)
        l.sawOn -> l.copy(sawOff = true)
        else -> l
    }

    /**
     * Whether AUTO is on. Fisker draws the state as an underline image accessibility can't see, so only the node's
     * own checked/selected flags count. "Not marked" means off only if the node is checkable, or the owner taught
     * Nova both states ([readable]); otherwise the state is unknown and AUTO is never pressed.
     */
    fun autoState(n: AutoNode, readable: Boolean): AutoState = when {
        n.marked -> AutoState.ON
        n.checkable || readable -> AutoState.OFF
        else -> AutoState.UNKNOWN
    }

    /** What one look at the screen found. */
    data class Seen(
        val parked: Boolean,
        val fiskerInFront: Boolean,
        /** The text of a notice, confirm/OK button or the brake-pedal message showing in any window, or null. */
        val notice: String?,
        /** The side menu's Climate button is visible. */
        val menuButton: Boolean,
        /** SYNC, A/C and AUTO are visible in the same window (the climate screen). */
        val panel: Boolean,
        /** The AUTO button, when [panel]. */
        val auto: AutoNode?,
        /** Another app than Fisker's, Nova or the one in front before came to the front: the driver took over. */
        val takenOver: Boolean = false,
    )

    enum class Phase { OPENING, MENU_TAPPED, AUTO_TAPPED }

    /** How a stop ends: back to the screen from before, or the screen left as it is. */
    enum class StopKind { RESTORE, LEAVE_SCREEN, UNREADABLE, PRESS_DIDNT_SHOW }

    sealed class Act {
        object Wait : Act()
        object TapMenu : Act()
        object TapAuto : Act()
        data class Finish(val why: String) : Act()
        data class Stop(val why: String, val kind: StopKind = StopKind.RESTORE) : Act()
        override fun toString(): String = javaClass.simpleName
    }

    const val UNREADABLE_MSG = "Driftwood can't tell from Fisker's screen whether AUTO is on, so it didn't press it. If AUTO is off, " +
        "turn it on yourself and tap Run now, then turn it off and tap Run now again, so Driftwood learns to read it. If AUTO is " +
        "on right now and this keeps showing, this car's software doesn't show AUTO to Driftwood and this setting can't work yet."
    const val PRESS_DIDNT_SHOW_MSG = "Driftwood pressed AUTO but couldn't see it change, so it has stopped doing this at start. " +
        "Check that AUTO is on."

    /**
     * The next step. Never presses AUTO twice ([Phase.AUTO_TAPPED] only waits to see it on), never presses anything
     * when not parked, with a notice showing or after the driver took over, and stops at an unexpected screen.
     * [looksInPhase] counts the looks since the phase began; [timedOut] is the phase's own time limit.
     */
    fun decide(phase: Phase, s: Seen, readable: Boolean, timedOut: Boolean, looksInPhase: Int = 0): Act {
        if (!s.parked) return Act.Stop("not in Park", StopKind.LEAVE_SCREEN)
        if (s.notice != null) return Act.Stop("Fisker shows \"${s.notice}\"; Driftwood never confirms or bypasses that")
        if (s.takenOver) return Act.Stop("you took over the screen, so Driftwood stopped", StopKind.LEAVE_SCREEN)
        val state = if (s.panel && s.auto != null) autoState(s.auto, readable) else null
        if (phase == Phase.AUTO_TAPPED) return when {
            state == AutoState.ON -> Act.Finish("AUTO is on now")
            timedOut -> Act.Stop(PRESS_DIDNT_SHOW_MSG, StopKind.PRESS_DIDNT_SHOW)
            else -> Act.Wait
        }
        if (state != null) return when (state) {
            AutoState.ON -> Act.Finish("AUTO was already on")
            AutoState.UNKNOWN -> Act.Stop(UNREADABLE_MSG, StopKind.UNREADABLE)
            AutoState.OFF -> if (s.auto!!.enabled) Act.TapAuto else Act.Stop("AUTO is greyed out on Fisker's screen")
        }
        if (phase == Phase.MENU_TAPPED && looksInPhase >= GRACE_LOOKS && !s.panel && (!s.fiskerInFront || !s.menuButton))
            return Act.Stop("Fisker showed a different screen than the climate screen")
        if (timedOut) return Act.Stop(when {
            !s.fiskerInFront -> "Fisker's app didn't come to the front"
            s.panel -> "AUTO button not found on the climate screen"
            phase == Phase.MENU_TAPPED -> "the climate screen didn't open"
            else -> "the Climate button wasn't found"
        })
        if (!s.fiskerInFront) return Act.Wait
        if (phase == Phase.OPENING && s.menuButton) return Act.TapMenu
        return Act.Wait
    }

    /** One level from a node up to its parents: whether it takes taps, and its area on screen. */
    data class Level(val clickable: Boolean, val area: Int)

    /**
     * Which level to tap: the node itself or a near parent that takes taps, but only a parent about the button's own
     * size (at most [maxGrow] times its area), never a row or panel behind it. Null = nothing safe to tap.
     */
    fun pickTap(levels: List<Level>, maxGrow: Int = 2, maxUp: Int = 3): Int? {
        val own = levels.firstOrNull()?.area ?: return null
        if (own <= 0) return null
        levels.take(maxUp + 1).forEachIndexed { i, l ->
            if (l.area > own.toLong() * maxGrow) return null
            if (l.clickable) return i
        }
        return null
    }

    /** True when a node with this text or description is on the given list. */
    fun isForbidden(text: CharSequence?, desc: CharSequence?, forbidden: List<String>): Boolean =
        FiPilotShortcut.matches(text, forbidden) || FiPilotShortcut.matches(desc, forbidden)

    /** At car start: whether to run now, wait for the gear, or skip this drive (with the reason, null = say nothing). */
    sealed class StartCheck {
        object Run : StartCheck()
        object WaitForGear : StartCheck()
        data class Skip(val why: String?) : StartCheck()
    }

    fun startCheck(enabled: Boolean, learned: Boolean, gearKnown: Boolean, parked: Boolean,
                   bootId: String?, lastBootId: String?, waitedMs: Long): StartCheck = when {
        !enabled -> StartCheck.Skip(null)
        bootId != null && bootId == lastBootId -> StartCheck.Skip(null)        // already ran this car start
        !learned -> StartCheck.Skip("not run at start: Driftwood can't read AUTO yet (teach it with Run now in Settings)")
        !gearKnown -> if (waitedMs < GEAR_WAIT_MS) StartCheck.WaitForGear else StartCheck.Skip("skipped: Driftwood didn't get the gear from the car in time")
        !parked -> StartCheck.Skip("not run at start: not in Park")
        else -> StartCheck.Run
    }

    // ---- the run (on the car) ----

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val _running = MutableStateFlow(false)
    /** A run is going on (Settings greys out Run now; BackButtonService leaves the screen alone). */
    val runningFlow: StateFlow<Boolean> = _running
    val running: Boolean get() = _running.value
    /** Window changes caused by the run arrive a little after it ends: the service ignores them until then. */
    @Volatile private var quietUntil = 0L
    /** True while BackButtonService must not react to window changes (the run, and a moment after it). */
    fun busy(): Boolean = running || SystemClock.elapsedRealtime() < quietUntil

    @Volatile private var svcRef: WeakReference<AccessibilityService>? = null
    @Volatile private var launchFisker: (() -> Unit)? = null
    @Volatile private var restoreScreen: ((before: String?, openedPanel: Boolean) -> String)? = null
    private val _status = MutableStateFlow<String?>(null)
    /** The last plain result for Settings (navigation details go to DriveLog only). */
    val status: StateFlow<String?> = _status
    /** The last result saved, with its time, so it survives Nova restarting. */
    fun savedResult(c: Context): String? = prefs(c).getString(KEY_LAST, null)

    /**
     * Called by BackButtonService when it starts. [launch] brings Fisker's app up without changing what the owner
     * chose; [restore] puts back what was in front before (it does nothing while not in Park) and says what it did.
     */
    fun attach(svc: AccessibilityService, launch: () -> Unit, restore: (before: String?, openedPanel: Boolean) -> String) {
        svcRef = WeakReference(svc); launchFisker = launch; restoreScreen = restore
    }

    /** [svc] is going: its [attach] ends (the two callbacks hold on to it), unless a newer service already took over. */
    fun detach(svc: AccessibilityService) {
        if (svcRef?.get() !== svc) return
        svcRef = null; launchFisker = null; restoreScreen = null
    }

    /** How long the run at car start waits for another run in Fisker's app to end. */
    private const val BUSY_WAIT_MS = 60_000L

    /**
     * BackButtonService just started (the car started): runs once if switched on, learned and parked. [next] runs
     * after it (the FiPilot shortcut) and returns true when it took the screen; it also runs when climate is skipped.
     */
    fun atStart(svc: AccessibilityService, next: (() -> Boolean)?) {
        val started = SystemClock.elapsedRealtime()
        var busySince = 0L
        val check = object : Runnable {
            override fun run() {
                if (svcRef?.get() !== svc) return
                val v = org.oceanlive.nova.Hub.state.value.vehicle
                val boot = bootId()
                when (val c = startCheck(enabled(svc), learned(svc), v != null && v.gear != Gear.UNKNOWN, Driving.parked(v),
                    boot, prefs(svc).getString(KEY_BOOT, null), SystemClock.elapsedRealtime() - started)) {
                    is StartCheck.WaitForGear -> main.postDelayed(this, 1_000)
                    is StartCheck.Skip -> { c.why?.let { log(it); setStatus(svc, it) }; next?.invoke() }
                    is StartCheck.Run -> {
                        val now = SystemClock.elapsedRealtime()
                        if (busySince == 0L) busySince = now
                        when {
                            // done for this car start only once it really ran
                            run(ownerRun = false, next = next) -> boot?.let { prefs(svc).edit().putString(KEY_BOOT, it).apply() }
                            now - busySince < BUSY_WAIT_MS -> main.postDelayed(this, 2_000)
                            else -> { log("not run at start: Driftwood stayed busy in Fisker's app"); next?.invoke() }
                        }
                    }
                }
            }
        }
        main.postDelayed(check, START_DELAY_MS)
    }

    /** Whether the run at this car start is still to come, as far as the settings say. */
    internal fun due(c: Context): Boolean = enabled(c) && learned(c) && bootId().let { it == null || it != prefs(c).getString(KEY_BOOT, null) }

    /** Settings, "Run now" (for testing, and to teach Nova AUTO's states). Returns why it didn't start, or null. */
    fun runNow(c: Context): String? {
        if (!BackButtonService.isRunning() || svcRef?.get() == null) return "Turn on the Driftwood back button first"
        val v = org.oceanlive.nova.Hub.state.value.vehicle
        if (v == null || v.gear == Gear.UNKNOWN) return "Driftwood doesn't know the gear yet; wait a moment"
        if (!Driving.parked(v)) return "Only in Park (gear ${v.gear.letter})"
        if (running) return "Already running"
        if (FiPilotShortcut.running) return "The FiPilot shortcut is running; try again in a moment"
        if (FiskerClimateOpen.running) return "Fisker's climate screen is opening; try again in a moment"
        if (FiskerCameraTap.running) return "Fisker's camera view is opening; try again in a moment"
        _status.value = "Running… Fisker's climate screen opens for a few seconds, then Driftwood comes back"
        main.post { run(ownerRun = true, next = null) }
        return null
    }

    private fun log(s: String) = DriveLog.add("climate AUTO: $s")
    private fun setStatus(c: Context, s: String) {
        val stamp = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
        val line = "$stamp: ${org.oceanlive.nova.ui.Lang.t(s)}"
        _status.value = line
        prefs(c).edit().putString(KEY_LAST, line).apply()
    }

    /** Returns whether it started (or already said why it can't); false: another run is going, or no service. */
    private fun run(ownerRun: Boolean, next: (() -> Boolean)?): Boolean {
        val svc = svcRef?.get() ?: return false
        if (running || FiPilotShortcut.running || FiskerClimateOpen.running || FiskerCameraTap.running) return false
        syncVersion(svc)
        val ok = runCatching { svc.getString(android.R.string.ok) }.getOrNull()
        val L = Labels(
            menu = FiPilotShortcut.labels(svc, MENU_LABEL),
            auto = FiPilotShortcut.labels(svc, AUTO_LABEL),
            sync = FiPilotShortcut.labels(svc, SYNC_LABEL),
            ac = FiPilotShortcut.labels(svc, AC_LABEL),
            notice = FiPilotShortcut.labels(svc, NOTICE_LABEL) + listOfNotNull(ok),
            forbidden = FiPilotShortcut.labels(svc, FORBIDDEN_LABEL) + listOfNotNull(ok),
        )
        if (L.auto.isEmpty() || L.sync.isEmpty() || L.ac.isEmpty()) {
            val why = "Fisker's app isn't the one Driftwood knows (its climate texts are missing). After a car software update this " +
                "setting may stop working until Driftwood is updated."
            log("stopped: climate strings missing"); setStatus(svc, why)
            next?.invoke()
            return true
        }
        _running.value = true
        val before = BackButtonService.frontPackage
        val oldInfo = runCatching { svc.serviceInfo }.getOrNull()
        val oldFlags = oldInfo?.flags
        // view ids (Fisker's buttons have no text) and all windows (the climate panel or a notice may be its own window)
        runCatching {
            oldInfo?.let { it.flags = it.flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS; svc.serviceInfo = it }
        }
        val lang = runCatching { svc.packageManager.getResourcesForApplication(FISKER).configuration.locales[0].toLanguageTag() }.getOrNull()
        log("start (${if (ownerRun) "Run now" else "car start"}; in front: ${before ?: "unknown"}; learned: ${learn(svc)}; " +
            "Fisker ${fiskerVersion(svc) ?: "?"}, language $lang; labels AUTO=${L.auto.firstOrNull()} SYNC=${L.sync.firstOrNull()} " +
            "A/C=${L.ac.firstOrNull()} menu=${L.menu.firstOrNull() ?: "-"}; ${L.notice.size} notice texts)")
        var phase = Phase.OPENING
        var looksInPhase = 0
        var looks = 0
        var openedPanel = false
        var done = false
        val start = SystemClock.elapsedRealtime()
        var phaseStart = start
        if (before != FISKER) launchFisker?.invoke()
        val worker = AutomationThread.handler       // the looks and presses; the screen changes go back to the main thread

        fun finish(outcome: String, kind: StopKind?, detail: String?) {
            if (done) return
            done = true
            quietUntil = SystemClock.elapsedRealtime() + 1_500
            _running.value = false
            runCatching { if (oldInfo != null && oldFlags != null) { oldInfo.flags = oldFlags; svc.serviceInfo = oldInfo } }
            val ms = SystemClock.elapsedRealtime() - start
            log((if (kind != null) "stopped: " else "done: ") + outcome.take(80) + " [${ms} ms${detail?.let { "; $it" } ?: ""}]")
            if (kind == StopKind.PRESS_DIDNT_SHOW) {
                forget(svc); setEnabled(svc, false)
                log("forgot how to read AUTO and switched the start run off")
            }
            setStatus(svc, outcome)
            val parked = Driving.parked(org.oceanlive.nova.Hub.state.value.vehicle)
            if (kind == StopKind.LEAVE_SCREEN || !parked) { log("-> screen left as it is"); if (!ownerRun) StartRuns.over(); return }
            // the FiPilot shortcut comes next: Fisker's app stays in front, the climate screen is closed first
            if (next != null && FiPilotShortcut.enabled(svc)) {
                if (openedPanel && fiskerActive(svc)) svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                quietUntil = SystemClock.elapsedRealtime() + 1_500
                main.postDelayed({
                    if (next()) log("-> FiPilot shortcut next")
                    else restoreScreen?.invoke(before, false)?.let { log("-> $it") }
                }, 800)
                return
            }
            main.post { restoreScreen?.invoke(before, openedPanel)?.let { log("-> $it") } }
        }

        val tick = object : Runnable {
            override fun run() {
                if (done) return
                if (svcRef?.get() !== svc || !BackButtonService.isRunning()) {
                    done = true; _running.value = false
                    log("stopped: the Nova back button restarted during the run (screen left as it is)")
                    return
                }
                val now = SystemClock.elapsedRealtime()
                // after pressing AUTO, its own time to show as on; otherwise the whole budget
                val timedOut = if (phase == Phase.AUTO_TAPPED) now - phaseStart > AUTO_CONFIRM_MS else now - start > BUDGET_MS
                val bag = Bag()
                try {
                    val look = runCatching { look(svc, L, before, looks, bag) }.getOrNull()
                    looks++; looksInPhase++
                    if (look == null) {
                        if (timedOut) finish("couldn't read the screen", StopKind.RESTORE, null) else worker.postDelayed(this, 500)
                        return
                    }
                    var readable = learn(svc).readable
                    if (phase != Phase.AUTO_TAPPED && look.seen.auto != null) {
                        val was = learn(svc)
                        val l = learnFrom(was, look.seen.auto, ownerRun)
                        if (l != was) {
                            saveLearn(svc, l)
                            log("learned: AUTO ${if (l.sawOff != was.sawOff) "unmarked when off" else "marked when on"} (${look.autoDump})")
                        }
                        readable = l.readable
                    }
                    when (val act = decide(phase, look.seen, readable, timedOut, looksInPhase)) {
                        is Act.Wait -> worker.postDelayed(this, 500)
                        is Act.TapMenu -> {
                            if (tap(look.menuNode, L.forbidden, bag)) {
                                log("pressed Climate (found by ${if (look.menuById) "view id" else "label"})")
                                phase = Phase.MENU_TAPPED; phaseStart = now; looksInPhase = 0; openedPanel = true
                                worker.postDelayed(this, 700)
                            } else finish("the Climate button didn't take the press", StopKind.RESTORE, look.where)
                        }
                        is Act.TapAuto -> {
                            log("AUTO reads off (${look.autoDump}): pressing it once")
                            if (tap(look.autoNode, L.forbidden, bag)) {
                                phase = Phase.AUTO_TAPPED; phaseStart = now; looksInPhase = 0; worker.postDelayed(this, 700)
                            } else finish("AUTO didn't take the press, so Driftwood left it", StopKind.RESTORE, look.autoDump)
                        }
                        is Act.Finish -> {
                            val taught = if (ownerRun && !learn(svc).readable && look.seen.auto?.marked == true)
                                " Now turn AUTO off yourself and tap Run now again, so Driftwood learns both states." else ""
                            finish(act.why + taught, null, look.autoDump)
                        }
                        is Act.Stop -> finish(act.why, act.kind, listOfNotNull(look.where, look.autoDump).joinToString("; "))
                    }
                } finally {
                    bag.recycle()
                }
            }
        }
        worker.postDelayed(tick, if (before == FISKER) 300 else 1_200)
        return true
    }

    private fun fiskerActive(svc: AccessibilityService): Boolean {
        val r = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return false
        return try { r.packageName?.toString() == FISKER } finally { runCatching { r.recycle() } }
    }

    private class Labels(
        val menu: List<String>, val auto: List<String>, val sync: List<String>, val ac: List<String>,
        val notice: List<String>, val forbidden: List<String>,
    )

    private class Look(
        val seen: Seen, val menuNode: AccessibilityNodeInfo?, val menuById: Boolean,
        val autoNode: AccessibilityNodeInfo?, val autoDump: String?, val where: String,
    )

    /** Every node and window obtained during one look, recycled together at its end (Android 8.1 pools them). */
    private class Bag {
        private val nodes = java.util.IdentityHashMap<AccessibilityNodeInfo, Unit>()
        private val windows = mutableListOf<AccessibilityWindowInfo>()
        fun <T : AccessibilityNodeInfo?> node(n: T): T { if (n != null) nodes[n] = Unit; return n }
        fun list(l: List<AccessibilityNodeInfo>?): List<AccessibilityNodeInfo> = l.orEmpty().onEach { nodes[it] = Unit }
        fun window(w: AccessibilityWindowInfo) { windows += w }
        fun recycle() {
            nodes.keys.forEach { runCatching { it.recycle() } }; nodes.clear()
            windows.forEach { runCatching { it.recycle() } }; windows.clear()
        }
    }

    private fun look(svc: AccessibilityService, L: Labels, before: String?, looks: Int, bag: Bag): Look {
        val parked = Driving.parked(org.oceanlive.nova.Hub.state.value.vehicle)
        val active = bag.node(svc.rootInActiveWindow)
        val activePkg = active?.packageName?.toString()
        val fiskerFront = activePkg == FISKER
        val all = (runCatching { svc.windows.onEach { bag.window(it) }.mapNotNull { bag.node(it.root) } }.getOrNull().orEmpty() + listOfNotNull(active))
        val roots = all.filter { it.packageName?.toString() == FISKER }
        // notices: every window that isn't Nova's own (Fisker's, a system dialog)
        val notice = all.filter { it.packageName?.toString() != svc.packageName }
            .firstNotNullOfOrNull { r -> find(r, L.notice, bag)?.let { (it.text ?: it.contentDescription)?.toString()?.trim() } }
        var autoNode: AccessibilityNodeInfo? = null
        var menuNode: AccessibilityNodeInfo? = null
        var menuById = false
        for (r in roots) {
            if (autoNode == null) {
                val byId = bag.list(r.findAccessibilityNodeInfosByViewId(ID_AUTO)).firstOrNull { it.isVisibleToUser }
                val panel = byId != null ||
                    (find(r, L.sync, bag) != null && find(r, L.ac, bag) != null) ||
                    bag.list(r.findAccessibilityNodeInfosByViewId(ID_SYNC)).any { it.isVisibleToUser }
                if (panel) autoNode = byId ?: find(r, L.auto, bag)
            }
            if (menuNode == null) {
                menuNode = bag.list(r.findAccessibilityNodeInfosByViewId(ID_MENU_CLIMATE)).firstOrNull { it.isVisibleToUser }
                menuById = menuNode != null
                if (menuNode == null) menuNode = L.menu.takeIf { it.isNotEmpty() }?.let { find(r, it, bag) }
            }
        }
        val auto = autoNode?.let {
            AutoNode(it.isSelected, it.isChecked, it.isCheckable, it.isClickable, it.isEnabled, it.text?.toString(), it.contentDescription?.toString())
        }
        val dump = auto?.let { "selected=${it.selected} checked=${it.checked} checkable=${it.checkable} clickable=${it.clickable} enabled=${it.enabled} desc=${it.desc ?: "-"}" }
        // the driver opened something else (Fisker's launching counts only after a couple of looks)
        val takenOver = looks >= 2 && activePkg != null && activePkg != FISKER && activePkg != svc.packageName &&
            activePkg != before && activePkg != "com.android.systemui"
        val where = "active ${activePkg ?: "none"}/${DriveLog.short(active?.className?.toString())}, ${roots.size} Fisker windows"
        return Look(Seen(parked, fiskerFront, notice, menuNode != null, autoNode != null, auto, takenOver), menuNode, menuById, autoNode, dump, where)
    }

    private fun find(root: AccessibilityNodeInfo, labels: List<String>, bag: Bag): AccessibilityNodeInfo? {
        for (l in labels) {
            bag.list(root.findAccessibilityNodeInfosByText(l))
                .firstOrNull { it.isVisibleToUser && (FiPilotShortcut.matches(it.text, labels) || FiPilotShortcut.matches(it.contentDescription, labels)) }
                ?.let { return it }
        }
        return null
    }

    /** The node and everything under it (at most [max] nodes). */
    private fun subtree(n: AccessibilityNodeInfo, bag: Bag, max: Int = 60): List<AccessibilityNodeInfo> {
        val out = mutableListOf<AccessibilityNodeInfo>()
        val q = ArrayDeque<AccessibilityNodeInfo>().apply { add(n) }
        while (q.isNotEmpty() && out.size < max) {
            val x = q.removeFirst(); out += x
            for (i in 0 until x.childCount) bag.node(x.getChild(i))?.let { q.add(it) }
        }
        return out
    }

    /**
     * Presses the node or a parent about its size ([pickTap]) that holds no other text or button; refuses anything
     * [forbidden], in the node, its parents or under the node that would take the press.
     */
    private fun tap(n: AccessibilityNodeInfo?, forbidden: List<String>, bag: Bag): Boolean {
        n ?: return false
        if (!Driving.parked(org.oceanlive.nova.Hub.state.value.vehicle)) return false
        val chain = generateSequence(n) { bag.node(it.parent) }.take(4).toList()
        if (chain.any { isForbidden(it.text, it.contentDescription, forbidden) }) { log("refused to press a forbidden button"); return false }
        val levels = chain.map { val r = Rect(); it.getBoundsInScreen(r); Level(it.isClickable && it.isEnabled, r.width() * r.height()) }
        val i = pickTap(levels) ?: run { log("no safe spot to press (${levels.joinToString { "${it.clickable}/${it.area}" }})"); return false }
        val target = chain[i]
        val under = subtree(target, bag)
        if (under.any { isForbidden(it.text, it.contentDescription, forbidden) }) { log("refused: a forbidden label is inside the press target"); return false }
        if (i > 0) {
            // node infos are equal when they stand for the same view (a fresh copy each time they are fetched)
            val ownSubtree = subtree(n, bag).toHashSet()
            // the parent must be just this button: no other label or tappable control inside it
            val others = under.filter { it !in ownSubtree && it != target && (!it.text.isNullOrBlank() || !it.contentDescription.isNullOrBlank() || it.isClickable) }
            if (others.isNotEmpty()) { log("refused: the tappable parent holds other controls"); return false }
        }
        // the searches above can take a while: Park is asked again right before the press
        return Driving.parked(org.oceanlive.nova.Hub.state.value.vehicle) && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun bootId(): String? =
        runCatching { java.io.File("/proc/sys/kernel/random/boot_id").readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
}

/** Settings row: "Set climate to Auto at start", with "Run now" for testing and teaching in Park. */
@Composable
fun ClimateAutoSetting() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(ClimateAutoOnStart.enabled(context)) }
    val status by ClimateAutoOnStart.status.collectAsState()
    val running by ClimateAutoOnStart.runningFlow.collectAsState()
    var note by remember { mutableStateOf<String?>(null) }
    // a new result replaces an older refusal note; the switch follows a run that turned itself off
    LaunchedEffect(status) { note = null; on = ClimateAutoOnStart.enabled(context) }
    val learned = remember(status, running) { ClimateAutoOnStart.learned(context) }
    if (Stock.on) {
        // the switch itself is on the first view; how it went and the try-out are only here
        val out = leftOut(StockFirst.AUTO_CLIMATE)
        if (out) SettingTitle("Climate on Auto at start")
        else SettingSwitch("Set climate to Auto at start", null, on, { on = it; ClimateAutoOnStart.setEnabled(context, it) }, line = "Presses AUTO on Fisker's climate screen, once per start, in Park")
        SettingStatus((note ?: status ?: ClimateAutoOnStart.savedResult(context)) ?: "Driftwood can read AUTO: ${if (learned) "yes" else "not yet"}")
        OutlinedButton(onClick = { note = ClimateAutoOnStart.runNow(context) }, enabled = !running, modifier = Modifier.padding(top = 12.dp)) { Text(if (running) "Running…" else "Run now") }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
        Column(Modifier.weight(1f)) {
            RowTitle("Set climate to Auto at start", fontSize = 16.sp)
            Text("Once per car start, in Park: Driftwood opens Fisker's climate screen for a few seconds and presses AUTO if it is " +
                "off, then brings back what you had. It stops at any notice and never confirms one. Needs the Driftwood back button. " +
                "This may not work on every car software version. Teach it first: turn AUTO on and tap Run now, then turn AUTO " +
                "off and tap Run now again.",
                color = NovaColors.Muted, fontSize = 15.sp)
            Text("Driftwood can read AUTO: ${if (learned) "yes" else "not yet"}", color = NovaColors.Muted, fontSize = 14.sp,
                modifier = Modifier.padding(top = 4.dp))
            (note ?: status ?: ClimateAutoOnStart.savedResult(context))?.let {
                Text(it, color = NovaColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
            }
            OutlinedButton(onClick = { note = ClimateAutoOnStart.runNow(context) }, enabled = !running,
                modifier = Modifier.padding(top = 4.dp)) { Text(if (running) "Running…" else "Run now") }
        }
        NovaSwitch(checked = on, onCheckedChange = { on = it; ClimateAutoOnStart.setEnabled(context, it) })
    }
}
