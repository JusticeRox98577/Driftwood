package org.oceanlive.nova.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.oceanlive.nova.Hub
import org.oceanlive.nova.NovaService
import org.oceanlive.nova.Prefs
import org.oceanlive.nova.media.Media

/** The box's home screen (it is the launcher, so Home always comes back here). */
class MainActivity : ComponentActivity() {
    private var started = false

    override fun attachBaseContext(newBase: android.content.Context) {
        Lang.load(newBase)
        super.attachBaseContext(Lang.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // start-up marks for Settings, Developer tools, Performance (perf/Perf.kt)
        org.oceanlive.nova.perf.Perf.createStarted(this)
        super.onCreate(savedInstanceState)
        // one main screen only: a HOME that made a new task closes the old ones (the driving lock's pile-up, icc/MainTasks.kt)
        runCatching { org.oceanlive.nova.icc.MainTasks.onCreate(this) }
        org.oceanlive.nova.LaunchRaceGuard.ensure()   // the Android 8.1 launch race net still in place (CrashGuard.kt)
        org.oceanlive.nova.car.Driving.load(this)   // the owner's "Fisker's updater while driving" setting
        enableEdgeToEdge()
        // The chosen look (Settings, Theme), read before anything draws (the climate strip, the cluster, the first frame).
        // Public Nova just moved in from a test build (docs/nova-switch.md): the carried-over settings first, so the look
        // and the first driver profile start from them. One package lookup when Nova Switch isn't there.
        runCatching { org.oceanlive.nova.handover.SwitchIn.onStart(this) }
        // Driver profiles (profile/Profiles.kt): the first run makes today's settings the first driver's.
        org.oceanlive.nova.profile.Profiles.init(this)
        Themes.load(this)
        Themes.paint(window)
        org.oceanlive.nova.CarSource.init(this)
        NovaService.start(this)
        // the driver display, when SuperNova's second output is there (cluster/ClusterDisplay.kt)
        org.oceanlive.nova.cluster.ClusterDisplay.start(this)
        // Without Nova hardware (the Ocean's ICC) the app updates itself here (icc/AppUpdates.kt).
        val platform = org.oceanlive.nova.Platform.get(this)
        // An AI box: its own Android and Play Store; Nova only keeps itself up to date there (public channel).
        if (platform == org.oceanlive.nova.Platform.AI_BOX) StartupChores.scheduleBox(this)
        if (platform == org.oceanlive.nova.Platform.ICC) {
            // Straight away: what the owner sees and uses.
            // (Setup tour not finished: Driftwood claims the home screen in onResume, icc/HomeRecovery.kt)
            org.oceanlive.nova.icc.Grants.ensure(this)   // an update can drop the ADB-granted permissions
            org.oceanlive.nova.icc.DriveSide.init(this)
            // Nova's turn-by-turn on the car's own driver display (clears a turn left by a Nova that died mid-trip)
            org.oceanlive.nova.icc.IccClusterNav.init(this)
            // (also in a safe start after repeated crashes: it is the car's only climate strip, CrashGuard.kt)
            org.oceanlive.nova.icc.ClimateOverlay.start(this)
            // the floating mini radar, when switched on (off by default)
            runCatching { org.oceanlive.nova.icc.MiniRadarOverlay.start(this) }
            // driver profiles' auto-apply on key fob (icc/CarProfiles.kt): reads the car only while a profile has it on
            org.oceanlive.nova.icc.CarProfiles.startWatch(this)
            // re-assert the chosen "off" states for warning-only driver aids each drive, in Permanent mode (icc/DriverWarnings.kt)
            org.oceanlive.nova.icc.DriverWarnings.start(this)
            // phone calls on this screen, where the page is offered and switched on
            org.oceanlive.nova.phone.Calls.start(this)
            // GPS only once the first frame is up (the Navigate card asks for it itself when it shows)
            val app = applicationContext
            org.oceanlive.nova.perf.Perf.afterFirstFrame { org.oceanlive.nova.nav.LiveMap.start(app) }
            // the car drawing's two files are read and parsed here, so the first look at the Car screen doesn't wait for them
            org.oceanlive.nova.perf.Perf.afterFirstFrame {
                kotlin.concurrent.thread(isDaemon = true, name = "nova-car-shapes") { runCatching { OceanOutline.parts(app); Ocean3D.segments(app) } }
            }
            // Chores wait, spread over the first minutes: the car's own software loads on the same chip when it starts.
            StartupChores.schedule(this)
        }
        noteHomeIntent(intent)
        val freeform = HomeProjection.freeform(this)
        if (freeform) {
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            window.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
        }
        setContent { NovaTheme {
            if (!freeform) WindowFollowsLook(window)
            UnlessCovered { PanelHost(this@MainActivity) { NovaApp() } }
        } }
        org.oceanlive.nova.icc.KeyFocus.watch(window.decorView)
        if (platform == org.oceanlive.nova.Platform.ICC) page?.let { org.oceanlive.nova.icc.QuietKeyboard.hold(it) }
        org.oceanlive.nova.perf.Perf.createEnded(this)
    }

    /**
     * The car's hardware keys (icc/CarKeys.kt: the volume roller, the left scroll wheel, the wheel presses) while
     * Driftwood is in front, on the Ocean's ICC: only keys the owner's map gives an action are taken
     * (CarButtonsRunner.onKey); every other key goes on as usual. Another app in front: the car's log (icc/CarKeyLog.kt).
     */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (icc == null) icc = runCatching { org.oceanlive.nova.Platform.get(this) == org.oceanlive.nova.Platform.ICC }.getOrDefault(false)
        val down = event.action == android.view.KeyEvent.ACTION_DOWN
        if (icc == true && (down || event.action == android.view.KeyEvent.ACTION_UP) &&
            runCatching { org.oceanlive.nova.icc.CarButtonsRunner.onKey(this, event.keyCode, down, event.repeatCount, eventTime = event.eventTime) }.getOrDefault(false)) return true
        return super.dispatchKeyEvent(event)
    }
    private var icc: Boolean? = null

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        noteHomeIntent(intent)
        page?.let { org.oceanlive.nova.icc.QuietKeyboard.rest(it) }
    }
    /** What the whole page stands in. */
    private val page: android.view.ViewGroup? get() = findViewById(android.R.id.content)

    /**
     * Started by Android's HOME (Home pressed and Driftwood picked in the chooser, or Driftwood is the default home):
     * automatic raises may go (icc/NovaLaunch.auto). Driftwood's own launches use the launcher intent, never HOME.
     */
    private fun noteHomeIntent(i: android.content.Intent?) {
        if (i?.hasCategory(android.content.Intent.CATEGORY_HOME) == true)
            runCatching { org.oceanlive.nova.icc.NovaLaunch.homeIntentArrived(this) }
    }

    /** Any touch on Nova's screen (Nova's restart after a compile waits for a quiet screen, icc/Grants.kt). */
    override fun onUserInteraction() {
        super.onUserInteraction()
        org.oceanlive.nova.perf.Perf.touched()
    }

    // The OBD source follows Ocean Live's rules: reading starts when the app comes on screen, and stops
    // after 10 minutes parked with it in the background (obd/SleepPolicy.kt).
    override fun onStart() {
        super.onStart()
        started = true
        org.oceanlive.nova.nav.LiveMap.hold(this, "home", true)
        // after the first frame: connecting to an adapter is no reason to hold up the start (and is quick later)
        org.oceanlive.nova.perf.Perf.afterFirstFrame { if (started) org.oceanlive.nova.obd.Obd.setForeground(true) }
    }

    override fun onDestroy() {
        org.oceanlive.nova.icc.MainTasks.onDestroy(this)
        super.onDestroy()
    }

    override fun onPause() {
        org.oceanlive.nova.update.NovaFront.activityResumed = false
        super.onPause()
    }

    override fun onStop() {
        org.oceanlive.nova.profile.Profiles.flushOnExit()
        started = false
        page?.let { org.oceanlive.nova.icc.QuietKeyboard.rest(it) }   // back here later, no field is waiting for the keyboard
        org.oceanlive.nova.nav.LiveMap.hold(this, "home", false)
        org.oceanlive.nova.obd.Obd.setForeground(false)
        super.onStop()
    }

    /** The BatteryBuddy dashboard (bb/) opens Android's pickers (a background picture, music, a presets file); their answers come back here. */
    @Deprecated("Activity result API", ReplaceWith(""))
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        if (!org.oceanlive.nova.bb.BbHost.onActivityResult(requestCode, resultCode, data)) super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onResume() {
        super.onResume()
        // automatic installs open Android's install screen only while Nova is in front (update/NovaFront)
        org.oceanlive.nova.update.NovaFront.activityResumed = true
        Media.checkAllowed(this)
        org.oceanlive.nova.media.BluetoothAudio.restore(this)
        org.oceanlive.nova.nav.NavNotifications.checkAccess(this)
        // On the Ocean's ICC: Nova gets the whole screen back each time it shows (no white strip at the bottom).
        if (org.oceanlive.nova.Platform.isIcc(this)) {
            org.oceanlive.nova.icc.AppMargin.novaInFront(this)
            // Setup tour not finished: Driftwood the home screen at once, each time it comes to the front (the very
            // first open, before Home is ever pressed, so Android's "Select a Home app" never comes up; and after
            // HomeRecovery brings an existing Driftwood back to the front, where onCreate doesn't run). Nothing once
            // the tour is done or Driftwood is home (icc/HomeRecovery.kt).
            runCatching { org.oceanlive.nova.icc.HomeRecovery.claimOnOpen(this) }
            // who the default home is now (the owner may just have picked one): read off the main thread
            runCatching { org.oceanlive.nova.icc.NovaLaunch.refreshHome(this) }
        }
    }
}

enum class Tab(val label: String, val icon: NovaIcon) {
    HOME("Home", NovaIcon.HOME), MEDIA("Media", NovaIcon.MUSIC), WATCH("Watch", NovaIcon.TV), PHONE("Phone", NovaIcon.PHONE), CAR("Car", NovaIcon.CAR), BATTERY("Energy", NovaIcon.BOLT),
    CHARGE("Charge", NovaIcon.PLUG), ROUTE("Route", NovaIcon.ROUTE), NAVIGATE("Navigate", NovaIcon.NAVIGATE),
    CLIMATE("Climate", NovaIcon.CLIMATE), APPS("Apps", NovaIcon.APPS), STORE("Store", NovaIcon.STORE), STATUS("Status", NovaIcon.PULSE), ROAD("Road", NovaIcon.ROAD), SETTINGS("Settings", NovaIcon.SETTINGS),
}

/** Shows a short message at the top of the screen. */
val LocalToast = staticCompositionLocalOf<(String) -> Unit> { {} }
/** The tabs in the dock now (platform rules and the owner's choice). */
val LocalTabs = staticCompositionLocalOf<List<Tab>> { Tab.entries }

/** Where Nova runs (Platform.kt): the ICC-only and box-only parts follow it. */
val LocalPlatform = staticCompositionLocalOf { org.oceanlive.nova.Platform.ICC }

/** Whether this box has Nova hardware (the supervisor UART). Without it the Nova-only parts are hidden. */
val LocalHardware = staticCompositionLocalOf { true }

/** Opens another tab (the home screen's car opens Battery). */
val LocalOpenTab = staticCompositionLocalOf<(Tab) -> Unit> { {} }

internal val LocalRestartDriftwood = staticCompositionLocalOf<() -> Unit> { {} }

@Composable
fun NovaApp(start: Tab = Tab.HOME, hardware: Boolean? = null) {
    var generation by remember { mutableStateOf(0) }
    val restart: () -> Unit = remember {
        {
            if (!org.oceanlive.nova.icc.LiveCamera.open.value &&
                !org.oceanlive.nova.car.Driving.reversing(org.oceanlive.nova.Hub.state.value.vehicle)) {
                OpenTab.flow.value = Tab.HOME
                generation += 1
            }
        }
    }
    CompositionLocalProvider(LocalRestartDriftwood provides restart) {
        androidx.compose.runtime.key(generation) {
            NovaContent(if (generation == 0) start else Tab.HOME, hardware)
        }
    }
}

@Composable
private fun NovaContent(start: Tab, hardware: Boolean?) {
    val context = LocalContext.current
    val hw = hardware ?: remember { org.oceanlive.nova.Demo.hardwarePresent(context) }
    val platform = remember { org.oceanlive.nova.Platform.get(context) }
    // The platform rules (DockTabs.platformTabs), then the owner's choice (Settings, Dock), applied live.
    val hiddenTabs by DockTabs.flow(context).collectAsState()
    val sharedTab by OpenTab.flow.collectAsState()
    val hiddenNow = DockTabs.forCall(hiddenTabs, rememberInCall(), sharedTab)
    val stock = Stock.on
    val tabs = remember(hw, platform, hiddenNow, stock) { DockTabs.filter(DockTabs.platformTabs(hw, platform), hiddenNow, stock) }
    // The last tab opened in either Nova (the real one or the floating one, which is made again each time it comes
    // back): a new one opens on it, and each follows the other's changes (OpenTab.kt).
    var tab by rememberSaveable { mutableStateOf(OpenTab.startTab(OpenTab.flow.value, start, tabs)) }
    LaunchedEffect(sharedTab) { sharedTab?.let { if (it != tab && it in tabs) tab = it } }
    LaunchedEffect(tab) { OpenTab.flow.value = tab; if (tab != Tab.SETTINGS) SettingsKept.forget(); if (tab != Tab.BATTERY) EnergyKept.forget(); PageKept.shown(tab) }
    // the segment last open in each space, so a tap on the space in the dock comes back to it
    val lastInSpace = remember { mutableMapOf<Space, Tab>() }
    LaunchedEffect(tab) { lastInSpace[Spaces.of(tab)] = tab }
    // The open tab was hidden (or isn't offered here): Home at once in this very frame (so the dock bubble doesn't
    // jump to the first key first), and saved as the open tab.
    val shown = if (tab in tabs) tab else Tab.HOME
    var restorePanel by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(tabs) { if (tab !in tabs) tab = Tab.HOME }
    // "Open the battery tab" and friends, said to Nova (voice/VoiceNav.kt): this screen and the driving overlay's each act once
    val navRequest by org.oceanlive.nova.voice.VoiceNav.requests.collectAsState()
    var navHandled by remember { mutableStateOf(0L) }
    LaunchedEffect(navRequest) {
        org.oceanlive.nova.voice.VoiceNav.take(navRequest, navHandled)?.let { r -> navHandled = r.id; if (r.tab in tabs) tab = r.tab }
    }
    var toast by remember { mutableStateOf<String?>(null) }
    var toastId by remember { mutableStateOf(0) }
    LaunchedEffect(toastId) { if (toast != null) { delay(2600); toast = null } }

    // Always-on animation (drifting backdrop, spinning wheels, equalizer, swirl) redraws every frame: off by default on
    // the Ocean's ICC (an Atom), with a switch in Settings; screen-to-screen transitions stay.
    val motion by Motion.flow(context, default = hw).collectAsState()
    val jobsShown = remember { InstallJobsShown() }
    CompositionLocalProvider(LocalToast provides { msg: String -> toast = msg; toastId++ }, LocalInstallJobsShown provides jobsShown, LocalHardware provides hw, LocalPlatform provides platform, LocalMotion provides motion,
        LocalOpenTab provides { t: Tab -> if (t in tabs) tab = t }, LocalTabs provides tabs) {
        // Swipe down from the top edge: the quick settings sheet over everything (ui/QuickSettings.kt)
        QuickSettingsHost(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
        Box(LocalPanelWindow.current?.frame(Modifier.fillMaxSize()) ?: Modifier.fillMaxSize()) {
            Backdrop()
            // The IME belongs to the lower page. Shrinking the outer frame can drop
            // the projection slot while the independent Android player stays visible.
            val keepPanel = LocalPanelWindow.current != null && restorePanel && shown.supportsPanel()
            val frameInsets = if (keepPanel) Modifier.systemBarsPadding().displayCutoutPadding()
                else Modifier.safeDrawingPadding()
            BoxWithConstraints(Modifier.fillMaxSize().then(frameInsets)) {
                // The Ocean's screen turns (Revolve): the dock is on the left in landscape, at the bottom in portrait.
                val landscape = maxWidth > maxHeight
                val stock = LocalNovaLook.current.stock
                val host = LocalPanelWindow.current
                val preview = if (LocalInspectionMode.current) LocalPanelPreview.current else null
                val region = if (!landscape && (preview != null || HomeProjection.available(context)))
                    portraitPanel(maxWidth.value, maxHeight.value) else null
                if (host != null && (region != null || HomeProjection.tallAsked) && HomeProjection.localPanel()) {
                    val request = HomeProjection.pendingPanel
                    val window = androidx.compose.ui.platform.LocalWindowInfo.current
                    LaunchedEffect(request, shown) {
                        if (request == null) return@LaunchedEffect
                        while (android.os.SystemClock.elapsedRealtime() - request < OreoPanel.HANDOFF_MS &&
                            (!window.isWindowFocused || org.oceanlive.nova.icc.DriveOverlay.showing)) delay(80)
                        val tall = HomeProjection.tallAsked
                        val inTime = HomeProjection.consumeHostRequest(request) && window.isWindowFocused
                        if (!inTime && HomeProjection.byTap && host.slot == null) { toast = "CoastPlay didn't open. Tap it again"; toastId++ }
                        if (tall) {
                            if (!inTime || org.oceanlive.nova.icc.DriveOverlay.showing || org.oceanlive.nova.SafeStart.paused) return@LaunchedEffect
                            // something of Driftwood's lies open over the page: CoastPlay as before
                            if (host.sheetVisible) { org.oceanlive.nova.icc.BackButtonService.openCoastPlayWhole(); return@LaunchedEffect }
                            host.dismissed = false
                            HomeProjection.tall = true
                            if (!shown.supportsPanel()) tab = Tab.HOME
                        } else if (inTime &&
                            !org.oceanlive.nova.icc.DriveOverlay.showing && shown.supportsPanel() &&
                            !org.oceanlive.nova.SafeStart.paused && !host.sheetVisible) {
                            host.dismissed = false
                            restorePanel = true
                        }
                    }
                }
                if (host != null && region != null && HomeProjection.localPanel())
                    BackFromFullScreen(host) { restorePanel = it }
                if (host == null && region != null && HomeProjection.localPanel()) {
                    val before = remember { arrayOfNulls<Tab>(1) }
                    LaunchedEffect(shown) {
                        val from = before[0]; before[0] = shown
                        if (!HomeProjection.comesBack(from, shown, HomeProjection.kept)) return@LaunchedEffect
                        // (under the car's lock it waits for the end of that, as long as this page is there and nobody hides CoastPlay)
                        while (HomeProjection.kept && (org.oceanlive.nova.icc.BackButtonService.lockShowing() || !OreoPanel.reachable(null))) delay(500)
                        if (HomeProjection.kept) HomeProjection.requestHost({})
                    }
                }
                if (region != null && HomeProjection.localPanel())
                    HomeMapFollowsSession(host, restorePanel, shown == Tab.HOME) { restorePanel = it }
                if (host != null && region != null &&
                    !org.oceanlive.nova.SafeStart.paused && !host.sheetVisible &&
                    host.slot == null && (!restorePanel || !shown.supportsPanel())) {
                    ObservePlayer(host, region, shown) { bounds ->
                        if (!restorePanel && host.slot == null && !host.sheetVisible &&
                            OreoPanel.entry() != OreoPanel.Entry.BLOCKED) {
                            host.dismissed = false
                            host.observed = bounds
                            restorePanel = true
                        }
                    }
                }
                var expanded by remember(shown, stock, host) { mutableStateOf(false) }
                if (!stock && host != null && (region != null || landscape) && HomeProjection.tall && shown.supportsPanel())
                    LaunchedEffect(shown) { HomeProjection.tall = false; expanded = true }
                val turned = rememberTurned()
                if (!stock && expanded && host != null) {
                    ExpandedCoastPlay(host, region, region?.y ?: 80f, turned = turned) { restore ->
                        if (restore == true) HomeProjection.returnTo?.takeIf { it in tabs }?.let { tab = it }
                        HomeProjection.returnTo = null
                        if (restore != null) restorePanel = restore
                        expanded = false
                    }
                    return@BoxWithConstraints
                }
                val panel = when {
                    stock || region == null || !shown.supportsPanel() -> null
                    preview != null -> preview
                    restorePanel -> rememberHomeProjection(true, true, true, { restorePanel = it })
                    else -> null
                }
                val grow = rememberGrow(host.takeIf { !stock && panel != null }, shown, region?.y ?: 0f, null) { expanded = true }
                if (!stock && host != null && region != null && (panel != null || shown == Tab.HOME)) {
                    BindPanelShortcut(host, expanded = false, onTap = grow)
                }
                val requestPanel = if (!stock && region != null && shown == Tab.HOME)
                    rememberPanelRequest { restorePanel = true } else null
                val pages: @Composable (Modifier) -> Unit = { m -> Box(m) {
                    AnimatedContent(
                        shown, Modifier.fillMaxSize(), label = "tab",
                        transitionSpec = {
                            if (targetState == Tab.HOME && restorePanel && !landscape)
                                fadeIn(tween(120)).togetherWith(fadeOut(tween(100)))
                            else (fadeIn(tween(420)) + slideInVertically(tween(520)) { it / 30 } + scaleIn(tween(520), initialScale = .985f))
                                .togetherWith(fadeOut(tween(220)))
                        },
                    ) { t ->
                        val page = if (keepPanel) Modifier.fillMaxSize().imePadding() else Modifier.fillMaxSize()
                        Box(page) {
                            when (t) {
                                Tab.HOME -> HomeScreen(panel != null, panel?.open ?: requestPanel)
                                Tab.MEDIA -> MusicAppsPage { MediaScreen() }
                                Tab.CAR -> CarScreen()
                                Tab.BATTERY -> BatteryScreen()
                                Tab.CHARGE -> ChargersScreen()
                                Tab.ROUTE -> RouteScreen()
                                Tab.NAVIGATE -> org.oceanlive.nova.nav.ui.NavigateScreen()
                                Tab.APPS -> AppsScreen()
                                Tab.WATCH -> WatchScreen()
                                Tab.PHONE -> PhoneScreen()
                                Tab.STORE -> StoreScreen()
                                Tab.CLIMATE -> ClimateScreen()
                                Tab.STATUS -> StatusScreen()
                                Tab.ROAD -> RoadScreen()
                                Tab.SETTINGS -> SettingsScreen()
                            }
                        }
                    }
                    // Galaxy: a brief light streak over the page as the tab changes (Park only, ui/Galaxy.kt)
                    if (LocalNovaLook.current.background == BackgroundStyle.GALAXY) GalaxyTabStreak(shown, Modifier.matchParentSize())
                } }
                // The Stock look has a frame of its own in place of the dock and the header (ui/StockFrame.kt).
                if (stock) {
                    val lift by DockLift.flow(context).collectAsState()
                    val rhd by org.oceanlive.nova.icc.DriveSide.flow(context).collectAsState()
                    StockFrame(shown, tabs, rhd == true, if (platform == org.oceanlive.nova.Platform.ICC) lift else 2, onPick = { tab = it }, restorePanel = restorePanel, onRestore = { restorePanel = it }, pages = pages)
                    return@BoxWithConstraints
                }
                // The five spaces (Spaces.kt): the tall dock on the left in landscape, a bar at the bottom in portrait
                // (Revolve). A space opens on the segment last used there.
                val space = Spaces.of(shown)
                val spaces = Spaces.visible(tabs)
                val segments = Spaces.segments(space, tabs)
                val pickSpace: (Space) -> Unit = { sp -> tab = Spaces.entry(sp, tabs, lastInSpace[sp]) }
                val railWidth = if (maxWidth < 900.dp) 108.dp else 120.dp
                if (landscape) {
                    Row(Modifier.fillMaxSize()) {
                        // narrower on small screens (an AI box inside CarPlay, 800 x 480)
                        SpaceRail(space, spaces, Modifier.fillMaxHeight().width(railWidth), pickSpace)
                        Column(Modifier.weight(1f).padding(start = 22.dp, end = 26.dp, top = 14.dp, bottom = 20.dp)) {
                            SpaceHeader(space, segments, shown, brand = false) { tab = it }
                            Spacer(Modifier.height(14.dp))
                            pages(Modifier.weight(1f).fillMaxWidth())
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        if (panel != null && region != null) {
                            DockedCoastPlay(region, panel) {
                                SpaceHeader(space, segments, shown, brand = true, onHideCoastPlay = {
                                    host?.dismiss { restorePanel = it } ?: run { restorePanel = false }
                                }) { tab = it }
                            }
                        }
                        // Only CoastPlay reaches the screen edges. Keep the original page and dock margins.
                        Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp)) {
                            Spacer(Modifier.height(18.dp))
                            if (panel == null || region == null) {
                                SpaceHeader(space, segments, shown, brand = true) { tab = it }
                                Spacer(Modifier.height(14.dp))
                            } else if (segments.size > 1) {     // the header is over CoastPlay, its chips stay with their page
                                SegmentChips(segments, shown) { tab = it }
                                Spacer(Modifier.height(14.dp))
                            }
                            pages(Modifier.weight(1f).fillMaxWidth())
                            // On the Ocean's screen the owner sets how high the bar sits (Settings, Dock position),
                            // so it lands just above Fisker's climate buttons.
                            val lift by DockLift.flow(context).collectAsState()
                            // Right-hand drive: the bar runs the other way, so Home is nearest the driver.
                            val rhd by org.oceanlive.nova.icc.DriveSide.flow(context).collectAsState()
                            SpaceBar(space, spaces, rhd == true, Modifier.fillMaxWidth()
                                .padding(top = 18.dp, bottom = if (platform == org.oceanlive.nova.Platform.ICC) lift.dp else 20.dp), pickSpace)
                        }
                    }
                }
            }
        }
            ToastBar(toast, Modifier.align(Alignment.TopCenter))
            // Safe start after repeated crashes (CrashGuard.kt): what is paused, and Resume
            Column(Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = 72.dp).overPanel(), verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally) { SafeStartNotice(); ColorInversionNotice() }
            // Whether trips are shared with CoastPlay: asked once, in Park, in the real Driftwood only (TripsSharedHint.kt).
            // Under the panels below ("Who's driving?", the voice, the tour): it waits for an answer, so it can wait behind them.
            if (LocalDialogsAllowed.current && !LocalInspectionMode.current)
                TripsSharedHint(Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = 150.dp).overPanel(),
                    tourShowing = platform == org.oceanlive.nova.Platform.ICC && Tour.flow(context).collectAsState().value != false)
            // The 12 V battery guard's alerts: a toast and the Home card's highlight, once per worse grade.
            V12AlertHost()
            // Downloads and installs (update/InstallCenter.kt), on every tab and in the driving overlay; below the top bar,
            // clear of the dock, on the side away from the floating buttons. Settings lists the jobs itself (on Stock only its
            // section Updates does) and the Store shows its own installs on their rows, so those aren't drawn twice there.
            val rhdCard by org.oceanlive.nova.icc.DriveSide.flow(context).collectAsState()
            InstallProgressHost(
                Modifier.safeDrawingPadding(), rhd = rhdCard == true, closeKey = tab,
                hide = { j -> jobsShown.hidesCard(tab == Tab.SETTINGS) || (tab == Tab.STORE && org.oceanlive.nova.icc.Store.pkgOfJob(j.id) != null) },
            )
            // A phone call away from its page: here only when the buttons service can't show it in its own window (CallWindow.kt).
            if (!LocalInspectionMode.current && org.oceanlive.nova.phone.Calls.OFFERED) CallHere(Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = 80.dp).overPanel())
            // The voice panel (ui/VoiceOverlay.kt): drawn here only when the buttons service can't show it in its own window.
            if (!LocalInspectionMode.current) VoiceOverlay()
            // "Who's driving?" when Nova starts or the car wakes (more than one driver), or from the top bar's driver button.
            if (!LocalInspectionMode.current) ProfilePickerHost()
            if (!LocalInspectionMode.current) GuestSetupHost()
            // the steering wheel was moved: whether it is to be kept for the driver
            if (!LocalInspectionMode.current && platform == org.oceanlive.nova.Platform.ICC) { WheelSaveHost(knownPlace()); ChargeAskHost() }
            // who got in, when the car knew them by their phone or key (profile/WhoDrives.kt)
            if (!LocalInspectionMode.current) ProfileKnownHost(knownPlace().overPanel())
            // First start on the Ocean: the tour, over everything (Settings, About replays it).
            if (platform == org.oceanlive.nova.Platform.ICC) {
                val tour by Tour.flow(context).collectAsState()
                if (tour == true) Onboarding(onDone = { Tour.finish(context) })
                // Fisker's home (or nobody yet) is the default home: once, how to make it Driftwood (HomeHint.kt). Only
                // in the real Driftwood the owner opened, never in the floating window (no dialogs there either).
                if (LocalDialogsAllowed.current && !LocalInspectionMode.current)
                    HomeHint(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 110.dp).overPanel(), icc = true,
                        tourShowing = tour == true)
            }
            // The owner's test build on a car that isn't his (the update server says so): the move to public Nova, in Park only.
            if (!LocalInspectionMode.current) org.oceanlive.nova.handover.SwitchCardHost()
            // May 4 with Galaxy showing: the greeting card, once a year, in Park only, in the real Driftwood only
            if (!LocalInspectionMode.current && LocalDialogsAllowed.current) GalaxyIntroHost()
            // The driver display test (InlayTestPage.kt), on the owner's own car, in Park; under the cameras
            if (platform == org.oceanlive.nova.Platform.ICC) InlayTestHost()
            if (!LocalInspectionMode.current && platform == org.oceanlive.nova.Platform.ICC) WheelBackHost(knownPlace(), tab)
            // The car's cameras (LiveCameraPage.kt), over everything: here, so they are in the floating window while driving too
            if (platform == org.oceanlive.nova.Platform.ICC) LiveCameraHost()
        }
        }
    }
}

/** Nova's background chores, started once per process, all 30 s after the first frame (perf/Perf.kt afterFirstFrame). */
object StartupChores {
    private var scheduled = false

    /** On an AI box: only Nova's own updates (the box has its own voice, settings and Play Store). */
    fun scheduleBox(context: android.content.Context) {
        if (scheduled) return
        scheduled = true
        val app = context.applicationContext
        org.oceanlive.nova.perf.Perf.afterFirstFrame {
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ org.oceanlive.nova.icc.AppUpdates.start(app) }, 30_000)
        }
    }
    fun schedule(context: android.content.Context) {
        if (scheduled) return
        scheduled = true
        val app = context.applicationContext
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        // The dashcam starts right away (also from BootReceiver): a recording that waits 30 s misses the drive out.
        org.oceanlive.nova.dashcam.DashcamService.startIfEnabled(app)
        // Everything together 30 s after launch (the owner's choice: all there soon, rather than spread out), counted from
        // the first frame so none of it competes with drawing the first screen. The compile then waits for Park itself.
        org.oceanlive.nova.perf.Perf.afterFirstFrame { h.postDelayed({
            kotlin.concurrent.thread(name = "install-cleanup", isDaemon = true) { runCatching { org.oceanlive.nova.icc.AppInstaller.cleanUp(app) } }
            org.oceanlive.nova.icc.AutoSetup.run(app)    // installs the voice, switches on what Nova needs (once each)
            org.oceanlive.nova.icc.Grants.ensureVoice(app)
            org.oceanlive.nova.icc.Grants.ensureMic(app)   // voice commands: the microphone, over ADB, once per version
            org.oceanlive.nova.icc.RemoteDiag.start(app)
            org.oceanlive.nova.icc.AdbBridge.start(app)
            org.oceanlive.nova.icc.AbrpLink.start(app)
            org.oceanlive.nova.nav.phone.PhoneTripPoll.start(app)   // trips planned on the phone start here by themselves
            org.oceanlive.nova.icc.AppUpdates.start(app)
            org.oceanlive.nova.icc.Grants.freeMemoryOnStart(app)
            org.oceanlive.nova.icc.Grants.compileOncePerVersion(app)
        }, 30_000) }
    }
}

/** Whether always-on animation is shown (Settings, Motion effects), applied live. */
object Motion {
    private var flow: kotlinx.coroutines.flow.MutableStateFlow<Boolean>? = null
    fun flow(context: android.content.Context, default: Boolean): kotlinx.coroutines.flow.StateFlow<Boolean> = flow
        ?: kotlinx.coroutines.flow.MutableStateFlow(context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE)
            .getBoolean("motion", default)).also { flow = it }
    fun set(context: android.content.Context, on: Boolean) {
        context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE).edit().putBoolean("motion", on).apply()
        flow?.value = on
    }
    /** For the screenshot tests: Motion effects [on] for this process, without the setting. */
    internal fun setForPreview(on: Boolean) { (flow ?: kotlinx.coroutines.flow.MutableStateFlow(on).also { flow = it }).value = on }
}

/** How far above the bottom the dock sits on the Ocean's screen (dp), set in Settings and applied live. */
object DockLift {
    const val DEFAULT = 44   // the owner's setting on a real Ocean: just above the climate strip
    private var flow: kotlinx.coroutines.flow.MutableStateFlow<Int>? = null
    fun flow(context: android.content.Context): kotlinx.coroutines.flow.StateFlow<Int> = flow ?: kotlinx.coroutines.flow.MutableStateFlow(
        context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE).getInt("dockLift", DEFAULT)).also { flow = it }
    fun set(context: android.content.Context, dp: Int) {
        context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE).edit().putInt("dockLift", dp).apply()
        (flow(context) as kotlinx.coroutines.flow.MutableStateFlow<Int>).value = dp
    }
    /** Reads the saved height again (a driver profile was just put in place, profile/Profiles.kt). */
    fun reload(context: android.content.Context) {
        (flow(context) as kotlinx.coroutines.flow.MutableStateFlow<Int>).value =
            context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE).getInt("dockLift", DEFAULT)
    }
}

@Composable
private fun ToastBar(msg: String?, modifier: Modifier) {
    val y = animateDpAsState(if (msg != null) 24.dp else (-90).dp, spring(dampingRatio = .6f, stiffness = Spring.StiffnessLow), label = "toast")
    var last by remember { mutableStateOf("") }
    if (msg != null) last = msg
    Text(
        last, fontFamily = Body, fontSize = NovaType.Label, color = NovaColors.Ink,
        modifier = modifier.offset { IntOffset(0, y.value.roundToPx()) }.glass(PillShape, NovaColors.Toast).padding(horizontal = 22.dp, vertical = 12.dp),
    )
}

/**
 * [content], unless the floating Nova (icc/DriveOverlay.kt, "always on top") is up: that window is opaque and covers
 * the whole screen but doesn't pause the activity, so the activity's own copy of every screen kept composing and drawing
 * underneath, unseen (twice the main thread and RenderThread work, measured on the car). While it is up the activity
 * shows nothing; when it goes, the activity's screens start again on the tab the floating Nova had open (OpenTab), the
 * way a new floating Nova opens on the activity's.
 */
@Composable
private fun UnlessCovered(content: @Composable () -> Unit) {
    val covered by org.oceanlive.nova.icc.DriveOverlay.showingFlow.collectAsState()
    if (!covered) content() else Box(Modifier.fillMaxSize())
}

