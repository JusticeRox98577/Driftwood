package org.oceanlive.nova.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.BackButtonService
import org.oceanlive.nova.icc.ClimateAutoOnStart
import org.oceanlive.nova.icc.LiveCamera
import org.oceanlive.nova.ui.kit.TextButton

/*
 * The climate strip at the foot of the dock (landscape) and at the end of the bottom bar (portrait), in place of the
 * cabin temperature's − and +, which Driftwood can't send to the car yet. Two pages, swiped or switched with a tap on
 * the page switch (easier while driving): Climate (Fisker's climate screen, AUTO, defrost) and the owner's Shortcuts.
 * A long press or Settings, Dock shortcuts, chooses the shortcuts. The pure parts are DockStripLogic.kt.
 *
 * Fisker's app is only ever driven by the Driftwood back button pressing its visible buttons: in Park only AUTO
 * (ClimateAutoOnStart.kt) and the tap on Fisker's Climate button (FiskerClimateOpen.kt), which show "Park only" outside it
 * and do nothing; in any gear but Reverse the FiPilot page (FiPilotShortcut.kt, never its switch).
 */

/** The owner's shortcuts, saved in the "nova" preferences ([DockShortcuts.KEY]); null until first chosen. */
object DockShortcutsStore {
    private var flow: MutableStateFlow<String?>? = null
    private fun p(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    fun raw(c: Context): StateFlow<String?> = flow ?: MutableStateFlow(runCatching { p(c).getString(DockShortcuts.KEY, null) }.getOrNull())
        .also { flow = it }

    /**
     * Saves [list], the shortcuts [place] offers, in order. Saved ones this screen doesn't offer now (the dashcam with
     * Developer options off) are kept after them ([DockShortcuts.merge]).
     */
    fun save(c: Context, list: List<Shortcut>, place: ShortcutPlace) {
        val s = DockShortcuts.encode(DockShortcuts.merge(raw(c).value, list, place))
        p(c).edit().putString(DockShortcuts.KEY, s).apply()
        (raw(c) as MutableStateFlow).value = s
    }

    /** Back to the defaults. */
    fun reset(c: Context) {
        p(c).edit().remove(DockShortcuts.KEY).apply()
        (raw(c) as MutableStateFlow).value = null
    }

    /** For the screenshot tests. */
    internal fun setForPreview(s: String?) { (flow ?: MutableStateFlow(s).also { flow = it }).value = s }
}

/**
 * Whether the dock shows its strip ("dockStrip" in the "nova" preferences; null until the owner chooses). Unchosen,
 * it is off on the car while the climate display strip is on (that strip has the same shortcuts on its second page,
 * icc/ClimatePages.kt) and on everywhere else ([org.oceanlive.nova.icc.ClimatePages.dockStripOn]).
 */
object DockStripPref {
    const val KEY = "dockStrip"
    private var flow: MutableStateFlow<Boolean?>? = null
    private fun p(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    fun saved(c: Context): StateFlow<Boolean?> = flow ?: MutableStateFlow(runCatching {
        p(c).let { if (it.contains(KEY)) it.getBoolean(KEY, true) else null }
    }.getOrNull()).also { flow = it }

    fun set(c: Context, on: Boolean) {
        p(c).edit().putBoolean(KEY, on).apply()
        (saved(c) as MutableStateFlow).value = on
    }
}

/** Whether this screen's dock shows the strip, live (always in previews and screenshot tests). */
@Composable
internal fun rememberDockStripOn(): Boolean {
    val context = LocalContext.current
    if (LocalInspectionMode.current) return true
    val saved by DockStripPref.saved(context).collectAsState()
    // the climate strip really up on display 1 (not just switched on): otherwise the dock keeps the shortcuts
    val climate by org.oceanlive.nova.icc.ClimateOverlay.shown.collectAsState()
    val icc = LocalPlatform.current == org.oceanlive.nova.Platform.ICC
    return org.oceanlive.nova.icc.ClimatePages.dockStripOn(saved, icc && climate)
}

/** What this screen offers: Fisker's app on the Ocean's own screen, the dashcam with Developer options on. */
@Composable
internal fun shortcutPlace(): ShortcutPlace {
    val context = LocalContext.current
    val icc = LocalPlatform.current == org.oceanlive.nova.Platform.ICC && !LocalHardware.current
    // Fisker's launcher hidden by the owner: no Fisker-only shortcuts, and Climate opens Driftwood's own page
    val launcher by org.oceanlive.nova.icc.ClimateOverlay.launcher.collectAsState()
    val openable = if (!icc || LocalInspectionMode.current) null
        else remember(launcher) { org.oceanlive.nova.icc.BackButtonService.fiskerOpenable(context) }
    val fisker = FiskerPlace.here(icc, false, launcher, openable)
    val dev = if (LocalInspectionMode.current) false else DevMode.flow(context).collectAsState().value
    return ShortcutPlace(fisker = fisker, devMode = dev, car = icc)
}

/** The owner's shortcuts on this screen, live. */
@Composable
internal fun rememberShortcuts(): List<Shortcut> {
    val context = LocalContext.current
    val raw by DockShortcutsStore.raw(context).collectAsState()
    val place = shortcutPlace()
    return remember(raw, place) { DockShortcuts.parse(raw, place) }
}

/** The system switches the shortcuts show (Do not disturb, driver display), read off the main thread while shown. */
internal data class StripStates(val dnd: Boolean? = null, val driverDisplay: Boolean? = null, val dashcam: Boolean = false)

/** Reads [StripStates] now (quick: a system flag and preferences). The strip polls it; a tap reads it again first. */
internal fun readStates(c: Context) = StripStates(QuickControls.dndOn(c), QuickControls.driverDisplay(c),
    runCatching { org.oceanlive.nova.dashcam.DashcamSettings.enabled(c) }.getOrDefault(false))

/** An app's name for its shortcut (the end of the package name if it can't be read). */
@Composable
internal fun shortcutAppName(pkg: String?): String {
    val context = LocalContext.current
    if (pkg == null) return "App"
    if (LocalInspectionMode.current) return pkg.substringAfterLast('.')
    // PackageManager reads the other app's resources: off the main thread, and once per app for the whole process
    val name by androidx.compose.runtime.produceState(AppNames.cached(pkg) ?: pkg.substringAfterLast('.'), pkg) {
        // always set: another shortcut in this place would otherwise keep the last app's name
        value = AppNames.cached(pkg) ?: withContext(Dispatchers.IO) { AppNames.load(context, pkg) }
    }
    return name
}

/** Apps' names (the dock shortcuts, the quick settings' notifications), read once per app (off the main thread) and kept for the process. */
internal object AppNames {
    private val names = java.util.concurrent.ConcurrentHashMap<String, String>()
    fun cached(pkg: String): String? = names[pkg]
    fun load(c: Context, pkg: String): String = names.getOrPut(pkg) {
        runCatching { c.packageManager.let { pm -> pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: pkg.substringAfterLast('.')
    }
}

private fun iconOf(id: ShortcutId, look: QsLook): NovaIcon = when (id) {
    ShortcutId.CLIMATE_AUTO -> NovaIcon.AUTO
    ShortcutId.FIPILOT -> NovaIcon.GAUGE
    ShortcutId.DRIVER_DISPLAY -> NovaIcon.SCREEN
    ShortcutId.LOOK -> when (look) { QsLook.DAY -> NovaIcon.SUN; QsLook.NIGHT -> NovaIcon.MOON; QsLook.AUTO -> NovaIcon.DAY_NIGHT }
    ShortcutId.DND -> NovaIcon.MOON
    ShortcutId.DASHCAM -> NovaIcon.CAMERA
    ShortcutId.FISKER -> NovaIcon.CAR
    ShortcutId.SURROUND_VIEW -> NovaIcon.CAMERA
    ShortcutId.VIEW_3D -> NovaIcon.ROTATE
    ShortcutId.LEFT_CAMERA, ShortcutId.RIGHT_CAMERA, ShortcutId.CAMERAS -> NovaIcon.CAMERA
    ShortcutId.SETTINGS -> NovaIcon.TUNE
    ShortcutId.APP -> NovaIcon.APPS
}

/** A tap and a long press, with the same small press-in as [press]. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.pressLong(onLongClick: () -> Unit, role: Role = Role.Button, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    return this.scale(if (pressed) .94f else 1f).combinedClickable(source, indication = null, role = role, onLongClick = onLongClick, onClick = onClick)
}

/**
 * The strip: [slots] buttons a page. [across]: the portrait bar (the page switch on the left, buttons side by side,
 * each [buttonWidth] wide); otherwise the landscape dock (the page switch on top, buttons stacked, full width).
 */
@Composable
internal fun DockStrip(c: DockColours, slots: Int, across: Boolean, modifier: Modifier = Modifier, buttonWidth: Dp = 68.dp) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val openTab = LocalOpenTab.current
    val tabs = LocalTabs.current
    val preview = LocalInspectionMode.current
    val state by Hub.state.collectAsState()
    val parked = Driving.parked(state.vehicle)
    val place = shortcutPlace()
    val shortcuts = rememberShortcuts()
    var page by rememberSaveable { mutableIntStateOf(0) }
    var picker by remember { mutableStateOf(false) }
    var teach by remember { mutableStateOf(false) }
    val lookMode by org.oceanlive.nova.nav.map.MapTheme.mode.collectAsState()
    val look = QuickControls.lookOf(lookMode)
    var states by remember { mutableStateOf(StripStates()) }
    // a dialog only in Driftwood's own activity (ui/SafeDialogs.kt); the floating Driftwood (icc/DriveOverlay.kt) uses Settings
    val dialogs = dialogsAllowed()
    if (!preview) WhileShown(page, shortcuts) {
        while (page == 1) {
            states = withContext(Dispatchers.IO) { readStates(context) }
            delay(2000)
        }
    }

    fun go(tab: Tab, focus: String?) { if (focus != null) SettingsFocus.request(focus); openTab(tab) }
    fun customise() {
        if (dialogs) picker = true else go(Tab.SETTINGS, "Dock shortcuts")
    }
    fun fiskerClimate(defrost: Boolean) {
        when (StripRules.climateOpen(place.fisker, parked)) {
            StripRules.ClimateOpen.DRIFTWOOD -> DockTabs.firstShown(tabs, Tab.CLIMATE, Tab.CAR)?.let { openTab(it) }
                ?: toast("Switch on Climate or Car in Settings, Dock tabs")
            StripRules.ClimateOpen.TAP_MENU, StripRules.ClimateOpen.APP_ONLY -> {
                val tapping = parked
                if (!BackButtonService.openFiskerClimate() && !openFiskerApp(context)) { toast("Fisker's app didn't open"); return }
                toast(when {
                    defrost && tapping -> "Press defrost on Fisker's climate screen"
                    defrost -> "Tap Climate on Fisker's screen, then defrost"
                    tapping -> "Fisker's climate screen"
                    else -> "Tap Climate on Fisker's screen"
                })
            }
        }
    }
    // the actions themselves are shared with the climate display strip's Shortcuts page (StripActions, below)
    val host = StripHost(context, toast, go = { t, f -> go(t, f) }, teachAuto = {
        if (dialogs) teach = true else { toast("Teach Driftwood AUTO first, in Settings"); go(Tab.SETTINGS, "Driftwood while driving") }
    })
    fun auto() = StripActions.auto(host, parked)
    fun run(s: Shortcut) { states = StripActions.run(host, s, parked, state.vehicle, look, states) }

    if (picker && dialogs) NovaDialog(onDismissRequest = { picker = false }) {
        val pal = LocalNovaLook.current.palette
        Column(Modifier.background(pal.deep.copy(alpha = 1f), rounded(28.dp)).padding(22.dp).heightIn(max = 620.dp)) {
            Text("Dock shortcuts", fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 24.sp, color = pal.ink)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) { DockShortcutsPicker(slots) }
            ChoiceChip("Done", on = true, Modifier.padding(top = 12.dp)) { picker = false }
        }
    }
    if (teach && dialogs) NovaAlertDialog(
        onDismissRequest = { teach = false },
        title = { Text("Teach Driftwood AUTO first") },
        text = {
            Text("Driftwood presses AUTO only when it can tell AUTO is off. Teach it once, in Park: in Settings, Driftwood " +
                "while driving, Set climate to Auto at start, turn AUTO on in Fisker's climate screen and tap Run now. Then " +
                "turn AUTO off and tap Run now again.")
        },
        confirmButton = { TextButton(onClick = { teach = false; go(Tab.SETTINGS, "Driftwood while driving") }) { Text("Open Settings") } },
        dismissButton = { TextButton(onClick = { teach = false }) { Text("Not now") } },
    )

    // a swipe either way changes the page (left: Shortcuts, right: Climate)
    var dragged by remember { mutableStateOf(0f) }
    val swipe = Modifier.pointerInput(Unit) {
        detectHorizontalDragGestures(onDragStart = { dragged = 0f }, onDragEnd = {
            if (kotlin.math.abs(dragged) > 40.dp.toPx()) page = if (dragged < 0) 1 else 0
        }) { change, dx -> dragged += dx; change.consume() }
    }
    val flip = { page = 1 - page }

    @Composable fun pageSwitch(m: Modifier) {
        val name = if (page == 0) "Climate" else "Shortcuts"
        Box(m.pressLong(onLongClick = { customise() }, role = Role.Tab, onClick = flip)
            .semantics { contentDescription = "$name, page ${page + 1} of 2. Tap for ${if (page == 0) "shortcuts" else "climate"}" },
            contentAlignment = Alignment.Center) {
            @Composable fun dots() {
                for (i in 0..1) Box(Modifier.size(9.dp).background(if (i == page) c.onWell else c.onWell.copy(alpha = .3f), CircleShape))
            }
            if (across) Column(verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) { dots() }
            else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(name, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Label, color = c.label, maxLines = 1)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { dots() }
            }
        }
    }

    @Composable fun button(label: String, spoken: String, icon: NovaIcon?, m: Modifier, lit: Boolean = false, parkOnly: Boolean = false,
                           switch: Boolean? = null, onClick: () -> Unit) {
        val fg = if (lit) c.onKey else c.onWell
        Box(m.pressLong(onLongClick = { customise() }, role = if (switch != null) Role.Switch else Role.Button, onClick = onClick)
            .background(if (lit) c.key else c.button, rounded(18.dp))
            .semantics {
                contentDescription = if (parkOnly) "$spoken, Park only" else spoken
                if (switch != null) stateDescription = if (switch) "On" else "Off"
            }, contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.padding(horizontal = 4.dp)) {
                if (icon != null) Icon(icon, fg, 22.dp, Modifier.alpha(if (parkOnly) .5f else 1f))
                Text(if (parkOnly) "Park only" else label, fontFamily = Body, fontWeight = FontWeight.Bold,
                    fontSize = if (across) NovaType.Caption else NovaType.Label, color = if (parkOnly) c.label else fg,
                    maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
        }
    }

    // each page's buttons, in order, as (composable taking its modifier)
    val items: List<@Composable (Modifier) -> Unit> = if (page == 0) {
        val climate = StripRules.climatePage(place.fisker, slots)
        // no Defrost button (a short page): Climate says defrost is on Fisker's climate screen
        val climateSpoken = when {
            !place.fisker -> "Climate"
            StripRules.ClimateButton.DEFROST in climate -> "Fisker's climate screen"
            else -> "Fisker's climate screen, with defrost"
        }
        if (CabinTemp.canSend) emptyList() else climate.map { b ->
            val item: @Composable (Modifier) -> Unit = when (b) {
                StripRules.ClimateButton.CLIMATE -> { m -> button("Climate", climateSpoken, NovaIcon.CLIMATE, m) { fiskerClimate(defrost = false) } }
                StripRules.ClimateButton.AUTO -> { m -> button("AUTO", "Climate AUTO", NovaIcon.AUTO, m, parkOnly = !parked) { auto() } }
                StripRules.ClimateButton.DEFROST -> { m -> button("Defrost", "Defrost: opens Fisker's climate screen", NovaIcon.DEFROST, m) { fiskerClimate(defrost = true) } }
            }
            item
        }
    } else {
        val shown = DockShortcuts.shown(shortcuts, slots)
        if (shown.isEmpty()) listOf<@Composable (Modifier) -> Unit>({ m -> button("Choose", "Choose shortcuts", NovaIcon.TUNE, m) { customise() } })
        else shown.map { s ->
            val on: Boolean? = when (s.id) {
                ShortcutId.DND -> states.dnd
                ShortcutId.DRIVER_DISPLAY -> states.driverDisplay
                ShortcutId.DASHCAM -> states.dashcam
                else -> null
            }
            val label = if (s.id == ShortcutId.APP) shortcutAppName(s.pkg) else s.id.short
            val spoken = if (s.id == ShortcutId.APP) "Open $label" else s.id.label
            val item: @Composable (Modifier) -> Unit = { m ->
                button(label, spoken, iconOf(s.id, look), m, lit = on == true, parkOnly = StripRules.gate(s.id, parked) == StripGate.PARK_ONLY,
                    switch = on) { run(s) }
            }
            item
        }
    }
    // Driftwood Harbor: the cabin temperature's − and + come back on the Climate page once they reach the car
    val temp = page == 0 && CabinTemp.canSend

    if (across) Row(modifier.background(c.well, rounded(24.dp)).then(swipe).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        pageSwitch(Modifier.width(56.dp).fillMaxHeight())
        if (temp) CabinTempControl(c, tall = false, Modifier.width((slots * (buttonWidth.value + 4f) - 4f).dp), across = true)
        else for (i in 0 until slots) {
            val m = Modifier.width(buttonWidth).fillMaxHeight()
            items.getOrNull(i)?.invoke(m) ?: Spacer(m)
        }
    } else Column(modifier.background(c.well, rounded(24.dp)).then(swipe).padding(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        pageSwitch(Modifier.fillMaxWidth().height(56.dp))
        if (temp) CabinTempControl(c, tall = false, Modifier.fillMaxWidth().height(RailSizes.pageRoom(slots).dp))
        else for (i in 0 until slots) {
            val m = Modifier.fillMaxWidth().height(56.dp)
            items.getOrNull(i)?.invoke(m) ?: Spacer(m)
        }
    }
}

/**
 * Where a strip button's action reports back: the dock (Driftwood's toast, its tabs, the teach dialog) or the climate
 * display strip (icc/ClimateOverlay.kt: a note on the strip, Driftwood brought up on the main screen).
 */
internal class StripHost(val context: Context, val toast: (String) -> Unit, val go: (Tab, String?) -> Unit, val teachAuto: () -> Unit)

/**
 * What the strip's buttons do, shared by the dock's strip and the climate display strip, so both follow the same
 * rules: what taps through Fisker's screens only in Park (StripRules), FiPilot in any gear and only its page, apps by Driving.mayOpen.
 * Activities open on the main screen (display 0), never on the climate display ([openApp]).
 */
internal object StripActions {
    /** Climate AUTO: Fisker's AUTO pressed by the Driftwood back button, in Park and once taught. */
    fun auto(h: StripHost, parked: Boolean) {
        when (StripRules.auto(parked, ClimateAutoOnStart.learned(h.context))) {
            StripRules.Auto.PARK_ONLY -> h.toast("AUTO works in Park only")
            StripRules.Auto.TEACH -> h.teachAuto()
            StripRules.Auto.RUN -> h.toast(ClimateAutoOnStart.runNow(h.context) ?: "Driftwood presses AUTO if it's off, then comes back")
        }
    }

    /** Runs shortcut [s]; [last] is what the switches showed. Returns what they show now. */
    fun run(h: StripHost, s: Shortcut, parked: Boolean, vehicle: org.oceanlive.nova.link.Vehicle?, look: QsLook, last: StripStates): StripStates {
        val context = h.context
        val toast = h.toast
        if (StripRules.gate(s.id, parked) == StripGate.PARK_ONLY) { toast("${s.id.label}: Park only"); return last }
        // Fisker's screen comes to the front: a side camera is closed first, or its late close would end a view opened there
        if (StripRules.opensFisker(s.id)) LiveCamera.leave()
        // the switches act on their state now, not on the last poll (none yet, or a tap ago)
        val now = if (s.id == ShortcutId.DND || s.id == ShortcutId.DRIVER_DISPLAY || s.id == ShortcutId.DASHCAM) readStates(context) else last
        val tile = s.id.qsTile
        if (tile != null) {
            val ok = QsTileActions.run(context, tile, QsInputs(dndOn = now.dnd, look = look, driverDisplay = now.driverDisplay), h.go)
            if (!ok) { toast(if (s.id == ShortcutId.DND) "Do not disturb needs Driftwood's notification access" else "Not on this screen"); return now }
            // shown at once; the next poll reads it back
            return when (s.id) {
                ShortcutId.DND -> now.copy(dnd = now.dnd?.not())
                ShortcutId.DRIVER_DISPLAY -> now.copy(driverDisplay = now.driverDisplay?.not())
                else -> now
            }
        }
        when (s.id) {
            ShortcutId.CLIMATE_AUTO -> auto(h, parked)
            ShortcutId.FIPILOT -> if (BackButtonService.openFiPilot()) toast("FiPilot's speed warning page. You turn it off; Driftwood never does")
                else if (!BackButtonService.fiskerOpenable(context)) toast(BackButtonService.FISKER_MISSING)
                else toast(if (Driving.reversing(vehicle)) "That waits until you're out of Reverse." else "Turn on the Driftwood back button first")
            ShortcutId.FISKER -> if (!BackButtonService.showFisker() && !openFiskerApp(context)) toast("Fisker's app didn't open")
            // Park only (the gate above): Fisker's home screen, and Driftwood taps that camera button there once
            ShortcutId.SURROUND_VIEW, ShortcutId.VIEW_3D -> {
                val t = if (s.id == ShortcutId.SURROUND_VIEW) org.oceanlive.nova.icc.FiskerCameraTap.Target.SURROUND
                    else org.oceanlive.nova.icc.FiskerCameraTap.Target.VIEW_3D
                toast(BackButtonService.openFiskerCamera(t) ?: "Fisker's ${t.what}")
            }
            // the page has its own rule (parking speed, not in reverse) and says so itself; a camera that is open closes
            // (from the climate display's strip Driftwood comes to the front first, on the tab it was on)
            ShortcutId.LEFT_CAMERA, ShortcutId.RIGHT_CAMERA, ShortcutId.CAMERAS -> {
                val view = when (s.id) { ShortcutId.LEFT_CAMERA -> LiveCamera.View.LEFT; ShortcutId.RIGHT_CAMERA -> LiveCamera.View.RIGHT; else -> null }
                if (view != null && LiveCamera.shows(view)) LiveCamera.leave()
                else { h.go(OpenTab.flow.value ?: Tab.HOME, null); LiveCamera.open(context, view) }
            }
            ShortcutId.DASHCAM -> return now.copy(dashcam = toggleDashcam(context, now.dashcam, toast) { h.go(Tab.SETTINGS, "Dashcam (test)") })
            ShortcutId.APP -> {
                val pkg = s.pkg ?: return now
                if (!Driving.mayOpen(pkg, vehicle)) toast("${appName(context, pkg)}: ${Driving.PARK_ONLY.replaceFirstChar { it.lowercase() }}")
                else { LiveCamera.leave(); if (!openApp(context, pkg)) toast("That app isn't installed any more") }
            }
            else -> {}
        }
        return now
    }
}

internal fun appName(c: Context, pkg: String): String = runCatching {
    c.packageManager.let { pm -> pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }
}.getOrNull()?.takeIf { it.isNotBlank() } ?: pkg.substringAfterLast('.')

/**
 * Starts [i] on the main screen (display 0) from any context: the climate display strip's views live on display 1,
 * and an app must never open there. The application context, with the main display asked for outright.
 */
internal fun startOnMainDisplay(c: Context, i: Intent): Boolean = runCatching {
    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (android.os.Build.VERSION.SDK_INT >= 26) {
        val o = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY)
        c.applicationContext.startActivity(i, o.toBundle())
    } else c.applicationContext.startActivity(i)
}.isSuccess

private fun openApp(c: Context, pkg: String): Boolean {
    // CoastPlay the way every other path into it goes: an app in Park, its drive window while driving (CoastPlaySwap)
    if (pkg in org.oceanlive.nova.icc.CoastPlaySwap.PACKAGES && c.packageManager.getLaunchIntentForPackage(pkg) != null &&
        org.oceanlive.nova.icc.CoastPlaySwap.openFromNova(c.applicationContext, pkg)) return true
    val i = c.packageManager.getLaunchIntentForPackage(pkg) ?: return false
    return startOnMainDisplay(c, i)
}

/** Fisker's app without the Driftwood back button (it isn't running): just its launcher screen. */
internal fun openFiskerApp(c: Context): Boolean = openApp(c, BackButtonService.FISKER)

/**
 * Driftwood on the main screen at [tab] (and Settings' section [focus]), from outside its window (the climate display
 * strip): the shared open tab (OpenTab) and Settings' focus, then Driftwood to the front the way the quick settings
 * sheet does (the app in Park, its drive overlay while driving), or its launcher activity on display 0.
 */
internal fun openDriftwoodAt(c: Context, tab: Tab, focus: String?) {
    LiveCamera.leave()                                          // the Cameras page lies over every tab
    if (focus != null) SettingsFocus.request(focus)
    // Driftwood is in front already, but CoastPlay fills it: first back into its place, then the page (the car's Home button did nothing there)
    if (PanelShortcut.current.expanded() == true) {
        HomeProjection.returnTo = tab
        // (with the gear unread CoastPlay gets no place in the page, and the page has to come forward by itself)
        val placed = OreoPanel.usable()
        if (PanelShortcut.current.tap(returnOnly = true) && placed) return
        HomeProjection.returnTo = null
    }
    HomeProjection.stopGrowing?.invoke()                        // on its way to the full screen: the driver wants the page
    OpenTab.flow.value = tab
    if (BackButtonService.showNovaAnywhere("climate display strip")) return
    if (org.oceanlive.nova.car.Driving.reversing(org.oceanlive.nova.Hub.state.value.vehicle)) return      // never over the camera, also without that service
    val i = c.packageManager.getLaunchIntentForPackage(c.packageName) ?: return
    org.oceanlive.nova.icc.NovaLaunch.start(c, i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT), mainDisplay = true)
}

/**
 * The dashcam on or off (Developer options; dashcam/DashcamService.kt): off at once; on only with the camera allowed
 * already, otherwise [settings] opens Settings, Dashcam, where the camera is asked for. Returns the new state.
 */
private fun toggleDashcam(c: Context, on: Boolean, toast: (String) -> Unit, settings: () -> Unit): Boolean {
    val d = org.oceanlive.nova.dashcam.DashcamSettings
    val svc = org.oceanlive.nova.dashcam.DashcamService
    if (on) { d.setEnabled(c, false); svc.send(c, org.oceanlive.nova.dashcam.DashcamService.ACTION_STOP); toast("Dashcam off"); return false }
    val camera = androidx.core.content.ContextCompat.checkSelfPermission(c, android.Manifest.permission.CAMERA) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED
    if (!camera) { settings(); return false }
    d.setEnabled(c, true); svc.startIfEnabled(c); toast("Dashcam on (records in Drive)")
    return true
}

/**
 * Choosing the strip's shortcuts: the catalog with a switch each, the chosen ones in order with ↑ and ↓, and an app
 * from the installed ones for "A favourite app". [slots]: how many this screen's dock shows (null in Settings, where
 * the screen size isn't known). Saved as it changes.
 */
@Composable
fun DockShortcutsPicker(slots: Int? = null) {
    val context = LocalContext.current
    val place = shortcutPlace()
    val chosen = rememberShortcuts()
    var apps by remember { mutableStateOf(false) }
    fun save(l: List<Shortcut>) = DockShortcutsStore.save(context, l, place)
    if (!Stock.on) Text("Up to ${DockShortcuts.MAX}, " +
        "on the dock's second page (swipe the strip or tap its dots). " +
        (if (slots != null) "This screen shows the first $slots. "
            else "The car's screen shows the first 3. ") +
        "AUTO works in Park only. Driftwood only opens FiPilot's page; you turn the speed warning off yourself.",
        fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted, modifier = Modifier.padding(top = 6.dp))
    if (apps) {
        // add only: an app already on the dock stays (✕ in the list takes it off)
        AppChoice(chosen = chosen.mapNotNull { it.pkg }.toSet(),
            onPick = { pkg -> save(DockShortcuts.add(chosen, Shortcut(ShortcutId.APP, pkg))); apps = false }, onBack = { apps = false })
        return
    }
    if (Stock.on) { StockShortcutRows(chosen, place, ::save) { apps = true }; return }
    if (chosen.isNotEmpty()) {
        Text("On the dock, in order", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Label, color = NovaColors.Muted,
            modifier = Modifier.padding(top = 12.dp))
        chosen.forEachIndexed { i, s ->
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${i + 1}. " + Lang.t(if (s.id == ShortcutId.APP) "App: ${shortcutAppName(s.pkg)}" else s.id.label), fontFamily = Body,
                    fontSize = NovaType.Body, color = NovaColors.Ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                SmallSquare("↑", "Move up", enabled = i > 0) { save(DockShortcuts.move(chosen, i, up = true)) }
                SmallSquare("↓", "Move down", enabled = i < chosen.size - 1) { save(DockShortcuts.move(chosen, i, up = false)) }
                SmallSquare("✕", "Remove") { save(DockShortcuts.toggle(chosen, s)) }
            }
        }
    }
    Text("Add", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Label, color = NovaColors.Muted,
        modifier = Modifier.padding(top = 12.dp))
    val full = chosen.size >= DockShortcuts.MAX
    for (id in DockShortcuts.available(place)) {
        val already = id != ShortcutId.APP && chosen.any { it.id == id }
        if (already) continue
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).press(enabled = !full) {
            if (id == ShortcutId.APP) apps = true else save(DockShortcuts.toggle(chosen, Shortcut(id)))
        }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("+", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 22.sp, color = if (full) NovaColors.Muted else NovaColors.Ink)
            Text(Lang.t(id.label) + if (StripRules.parkOnly(id)) Lang.t(" (Park only)") else "", fontFamily = Body, fontSize = NovaType.Body,
                color = if (full) NovaColors.Muted else NovaColors.Ink, modifier = Modifier.weight(1f))
        }
    }
    if (full) Text("The dock is full: remove one to add another.", fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
    ChoiceChip("Back to the usual shortcuts", on = false, Modifier.padding(top = 8.dp)) { DockShortcutsStore.reset(context) }
}

/** The picker as one of the car's own lists: the chosen ones in order, then every other one with "Add". */
@Composable
private fun StockShortcutRows(chosen: List<Shortcut>, place: ShortcutPlace, save: (List<Shortcut>) -> Unit, onApps: () -> Unit) {
    val context = LocalContext.current
    @Composable fun name(s: Shortcut) = if (s.id == ShortcutId.APP) shortcutAppName(s.pkg) else Lang.t(s.id.label)
    StockSetting("Your shortcuts", if (chosen.isEmpty()) "None yet" else "${chosen.size} of ${DockShortcuts.MAX}", null)
    chosen.forEachIndexed { i, s ->
        val name = name(s)
        StockListRow(name) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StockButton("↑", Modifier.semantics { contentDescription = "Move $name up" }, filled = false, slim = true, enabled = i > 0) { save(DockShortcuts.move(chosen, i, up = true)) }
                StockButton("↓", Modifier.semantics { contentDescription = "Move $name down" }, filled = false, slim = true, enabled = i < chosen.size - 1) { save(DockShortcuts.move(chosen, i, up = false)) }
                StockButton("Remove", filled = false, slim = true) { save(DockShortcuts.toggle(chosen, s)) }
            }
        }
    }
    val full = chosen.size >= DockShortcuts.MAX
    StockSetting("Add a shortcut", if (full) "Remove one first: ${DockShortcuts.MAX} is the most" else "AUTO works in Park only", null)
    for (id in DockShortcuts.available(place)) {
        if (id != ShortcutId.APP && chosen.any { it.id == id }) continue
        StockListRow(id.label, if (StripRules.parkOnly(id)) "In Park only" else null) {
            StockButton(if (id == ShortcutId.APP) "Choose" else "Add", slim = true, enabled = !full) { if (id == ShortcutId.APP) onApps() else save(DockShortcuts.toggle(chosen, Shortcut(id))) }
        }
    }
    StockButton("Back to the usual shortcuts", Modifier.padding(top = 28.dp), filled = false) { DockShortcutsStore.reset(context) }
}

/** A 56 dp square button with a symbol ([text]) in the picker. */
@Composable
private fun SmallSquare(text: String, spoken: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.size(56.dp).press(enabled = enabled, onClick = onClick).background(NovaColors.haze(if (enabled) 0x1F else 0x0A), rounded(16.dp))
        .semantics { contentDescription = spoken }, contentAlignment = Alignment.Center) {
        Text(text, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 20.sp, color = if (enabled) NovaColors.Ink else NovaColors.Muted)
    }
}

/** The installed apps with a launcher icon (Driftwood itself left out), to pick one for the dock. */
@Composable
private fun AppChoice(chosen: Set<String>, onPick: (String) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    var list by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    LaunchedEffect(Unit) {
        list = withContext(Dispatchers.IO) {
            runCatching {
                val pm = context.packageManager
                pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                    .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                    .filter { it.first != context.packageName && !org.oceanlive.nova.icc.WorkshopTools.isOne(it.first) }.distinctBy { it.first }.sortedBy { it.second.lowercase() }
            }.getOrDefault(emptyList())
        }
    }
    ChoiceChip("‹  Back", on = false, Modifier.padding(top = 10.dp), onClick = onBack)
    val l = list
    if (l == null) Text("Finding apps…", fontFamily = Body, fontSize = NovaType.Body, color = NovaColors.Muted, modifier = Modifier.padding(top = 8.dp))
    else if (l.isEmpty()) Text("No apps found.", fontFamily = Body, fontSize = NovaType.Body, color = NovaColors.Muted, modifier = Modifier.padding(top = 8.dp))
    else for ((pkg, name) in l) {
        val on = pkg in chosen
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).press { if (on) onBack() else onPick(pkg) }, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(name, fontFamily = Body, fontSize = NovaType.Body, color = NovaColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false))
            if (on) Text("On the dock", fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted, maxLines = 1)
        }
    }
}

/**
 * Settings, Dock shortcuts: the shortcuts, which the climate display strip's second page (icc/ClimateOverlay.kt) and
 * the dock's strip share, and whether the dock shows its strip at all ([DockStripPref]).
 */
@Composable
fun DockShortcutsSettings() {
    // the car's own menu has no strip at its foot: they are behind Home's "More" there
    if (Stock.on) {
        StockSetting("Dock shortcuts", "On Home, behind More", null)
        DockShortcutsPicker()
        return
    }
    val context = LocalContext.current
    val icc = LocalPlatform.current == org.oceanlive.nova.Platform.ICC
    val climate by org.oceanlive.nova.icc.ClimateOverlay.shown.collectAsState()
    val dockOn = rememberDockStripOn()
    Text(if (icc && climate) "The climate display (the screen under this one) has Driftwood's climate strip with three pages " +
            "(swipe it): Climate, Heat and Air. The shortcuts you choose here are in the dock's strip, at its foot."
        else "The strip at the foot of the dock has two pages. Climate: Fisker's climate screen, AUTO and defrost. " +
            "Shortcuts: the ones you choose here. Long press the strip to change them there.",
        color = NovaColors.Muted, fontSize = NovaType.Secondary)
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            RowTitle("Climate strip on the dock too", fontSize = NovaType.Body, color = NovaColors.Ink)
            Text(if (icc && climate) "Off unless you turn it on: the climate display strip has these shortcuts already, and one place " +
                    "for them is less to look for. On: Climate, AUTO, defrost and the shortcuts at the foot of the dock as well."
                else "Climate, AUTO, defrost and these shortcuts at the foot of the dock.",
                color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
        NovaSwitch(checked = dockOn, onCheckedChange = { DockStripPref.set(context, it) })
    }
    if (icc) Text("Surround view and 3D view open Fisker's own camera views, at parking speeds: in Park, Driftwood brings up " +
            "Fisker's home screen and presses that button beside the car picture for you.",
        color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 8.dp))
    DockShortcutsPicker()
}
