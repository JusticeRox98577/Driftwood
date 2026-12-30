package org.oceanlive.nova.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.BuildConfigInfo
import org.oceanlive.nova.CarSource
import org.oceanlive.nova.Source
import org.oceanlive.nova.Hub
import org.oceanlive.nova.NovaService
import org.oceanlive.nova.Prefs
import org.oceanlive.nova.readsObd
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.OutlinedButton

@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val hardware = LocalHardware.current
    val icc = LocalPlatform.current == org.oceanlive.nova.Platform.ICC
    val platformTabs = DockTabs.platformTabs(hardware, LocalPlatform.current)
    // the sections drawn below (and Help's buttons to them) follow the same rules: ui/HelpContent.kt
    val source by CarSource.current.collectAsState()
    val cluster by org.oceanlive.nova.cluster.ClusterDisplay.present.collectAsState()
    val display = cluster != null || source == Source.DEMO
    fun shows(title: String) = SettingsSections.shown(title, hardware, icc, platformTabs, display)
    // Opening a section reads its settings file; the first read of a file not loaded yet waits on the main thread
    // until its XML is parsed. Load every prefs file off the main thread as Settings opens (sections start closed).
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { SettingsWarmUp.prefs(context) } }
    val dev by DevMode.flow(context).collectAsState()

    // saveable: the floating Nova, made again after a hide, comes back on the same page
    // the page of a category, by a section on it; null: the start page (ui/SettingsStart.kt)
    val place = rememberSaveable { mutableStateOf(SettingsFocus.flow.value?.takeIf { SettingsFocus.isFor(it, it.group) && !it.dev && !Stock.on }?.let { SettingsCategory.asked(it) }) }
    var devPage by rememberSaveable { mutableStateOf(false) }
    var drivePage by rememberSaveable { mutableStateOf(false) }
    var helpPage by rememberSaveable { mutableStateOf(false) }
    val search = rememberSettingsSearch()
    val settingsPanel = LocalPanelWindow.current
    var wasSearching by remember(search) { mutableStateOf(false) }
    LaunchedEffect(search.open, settingsPanel) {
        if (wasSearching && !search.open) settingsPanel?.requestPageFocus()
        wasSearching = search.open
    }
    // "help" / "open help", said to Nova (voice/VoiceCommands.kt): Settings opens on the Help page
    val voice by org.oceanlive.nova.voice.VoiceNav.pending.collectAsState()
    LaunchedEffect(voice) {
        val r = voice ?: return@LaunchedEffect
        if (r.tab == Tab.SETTINGS && r.page == "help" && org.oceanlive.nova.voice.VoiceNav.fresh(r)) {
            helpPage = true; drivePage = false; devPage = false; search.close()
            org.oceanlive.nova.voice.VoiceNav.pendingTaken(r.id)
        }
    }
    // asked for a section from elsewhere (a shortcut, the quick settings): a page left open over the sections closes, and
    // the section's own opens (OV Oops finds it itself: ui/StockSettings.kt)
    val focus by SettingsFocus.flow.collectAsState()
    LaunchedEffect(focus) {
        val r = focus ?: return@LaunchedEffect
        if (SettingsFocus.isFor(r, r.group)) {
            helpPage = false; drivePage = false; devPage = r.dev; search.close()
            if (!r.dev && !Stock.on) place.value = SettingsCategory.asked(r)
        }
    }
    if (helpPage) {
        val openTab = LocalOpenTab.current
        val toast = LocalToast.current
        HelpScreen(onBack = { helpPage = false }, available = { SettingsSections.available(it, hardware, icc, platformTabs, display) }) { target ->
            when (target) {
                is HelpTarget.Settings -> { helpPage = false; SettingsFocus.request(target.group, target.then) }
                is HelpTarget.OpenTab -> Tab.entries.firstOrNull { it.name == target.tab }?.let { openTab(it) }
                is HelpTarget.Do -> when (target.what) {
                    "check_updates" -> {
                        if (!hardware) { org.oceanlive.nova.icc.AppUpdates.checkNow(context); toast("Checking for updates…") }
                        else toast("Driftwood checks for updates by itself on this box")
                        helpPage = false; SettingsFocus.request("Updates")
                    }
                    "tour" -> Tour.replay(context)
                    "drive_check" -> { helpPage = false; drivePage = true }
                    "whos_driving" -> org.oceanlive.nova.profile.Profiles.showPicker()
                    "try_voice" -> VoiceUi.open(context)
                    "buttons" -> org.oceanlive.nova.icc.BackButtonService.explainButtons()?.let { toast(it) }
                }
            }
        }
        return
    }
    if (drivePage) {
        if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler { drivePage = false }
        Column(Modifier.fillMaxSize().glass().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 8.dp)) {
            DriveCheckPage(onBack = { drivePage = false })
            Spacer(Modifier.height(24.dp))
        }
        return
    }
    val box = LocalPlatform.current == org.oceanlive.nova.Platform.AI_BOX
    // read only once the search is open (ui/SettingsSearch.kt)
    val sound = soundOffered()
    val pages = LocalTabs.current
    val here = { SettingsHere(hardware, icc, platformTabs, display, dev, box, source.readsObd,
        beta = prefs.channel == "beta", displays = org.oceanlive.nova.cluster.ClusterDisplay.all.value.size > 1, product = prefs.product,
        oops = Stock.on, list = StockSettingsLayout.isList, pages = pages, sound = sound) }
    if (devPage) {
        SettingsPage("Developer tools", search, here, toDev = { devPage = it }, onBack = { devPage = false }, icon = NovaIcon.WRENCH) {
            AdbSettings()
            CarProbeSettings()
            VhalSettings()
            CameraTestSettings()
            PerformancePanel()
            Spacer(Modifier.height(24.dp))
        }
        return
    }
    SettingsFrame(search, here, toDev = { devPage = it }, onHelp = { helpPage = true }, place) {
        // The Nova guide inside Nova (ui/HelpScreen.kt), with buttons back to the right setting. On Stock it stands under
        // Software, like every other section under its name (ui/StockSettings.kt); elsewhere it is the start page's first row.
        if (Stock.on) Group("Help") {
            StockSetting("Help", "Every page, voice command and setting explained") { StockButton("Open the guide") { helpPage = true } }
        }
        if (hardware) {
            Group("Demo") {
            SettingSwitch("Demo mode", "Sample car data on the screens, for trying Driftwood without Driftwood hardware. Nothing is sent to a car, " +
                "and what waits for Park (video, games, browsers) stays closed.", source == Source.DEMO,
                { CarSource.choose(context, if (it) Source.DEMO else Source.NOVA) }, line = "Sample car data; nothing is sent to a car", stockTitle = "Demo")
            }
            // The takeover, the supervisor link, which Nova this is and phones paired with SuperNova.
            HardwareSettings(prefs)
        } else {
            // A box without Nova hardware: where the car data comes from (ui/ObdSettings.kt).
            CarDataSettings(source)
        }

        // Look up what a fault code means (car/FaultDescriptions.kt); lookup only, nothing is read from the car.
        FaultLookupSettings()

        // The driver display (instrument cluster): SuperNova's second video output, or a preview in demo mode.
        // On the Ocean's ICC only Nova's directions on the car's own driver display (icc/IccClusterNav.kt): Android's
        // second screens there aren't the driver display (ClusterDisplay.possible).
        if (icc) IccDriverDisplaySettings(prefs, dev)
        else if (hardware || source == Source.DEMO || cluster != null) DriverDisplaySettings(prefs)

        // On the Ocean's ICC: regen braking level, applied on every car start (icc/RegenLevel.kt).
        if (shows("Regenerative braking")) RegenSettings()

        // On the Ocean's ICC: Nova while driving, and where the dock sits. The test tools are under Developer options.
        if (shows("Driftwood while driving")) DriveSettings()

        // On the Ocean's ICC: turn the warning-only driver aids (ISA chime, blind-spot, driver-attention …)
        // off through the VHAL bridge (icc/DriverWarnings.kt). Warnings and chimes, never braking or steering.
        if (shows("Driver warnings")) Group("Driver warnings") {
            org.oceanlive.nova.icc.DriverWarningsSettings()
        }

        // On the Ocean's ICC: the car's side camera with the turn signal (icc/TurnCamera.kt); off by default.
        if (shows("Turn signal camera")) Group("Turn signal camera") {
            TurnCameraSettings()
        }

        // On the Ocean's ICC: the owner's apps started at car start, in order (icc/StartWithCar.kt); all off by default.
        if (shows("Start with the car")) Group("Start with the car") {
            StartWithCarSettings()
        }

        // On the Ocean's ICC: apps left in the background closed after a while (icc/BackgroundCloser.kt); off by default.
        if (shows("Close apps in the background")) Group("Close apps in the background") {
            BackgroundCloseSettings()
        }

        // On the Ocean's ICC: seat heating on by itself on cold starts (icc/AutoSeatHeat.kt); off by default.
        if (shows("Automatic heated seats")) Group("Automatic heated seats") {
            AutoSeatHeatSettings()
        }

        // On the Ocean's ICC: camping mode (icc/CampingMode.kt): Park only, behind its agreement; off until started.
        if (shows("Camping mode")) Group("Camping mode") {
            CampingModeSettings()
        }

        // On the Ocean's ICC: the car's hardware buttons, now that Fisker's home app is disabled (icc/CarButtons.kt).
        if (shows("Car buttons")) Group("Car buttons") {
            CarButtonsSettings()
        }

        // On the Ocean's ICC: take Fisker's home app off the screen, or bring it back (icc/FiskerLauncher.kt).
        if (shows("Fisker's launcher")) Group("Fisker's launcher") {
            FiskerLauncherSettings()
        }

        // On the Ocean's ICC: charge rate and limit, and the tire pressure reset (icc/ChargeTire.kt); untested signals,
        // every change checks itself. Park only.
        if (shows("Charging")) Group("Charging") {
            ChargingSettings()
        }
        if (shows("Tires")) Group("Tires") {
            TiresSettings()
        }

        if (shows("ABRP live data")) Group("ABRP live data") {
            val a = org.oceanlive.nova.icc.AbrpLink
            var on by remember { mutableStateOf(a.enabled(context)) }
            // drafts: kept over a floating Nova made again, but a code saved since (in the real Nova) wins
            var token by rememberDraft(a.token(context))
            var key by rememberDraft(a.apiKey(context))
            var st by remember { mutableStateOf(a.status) }
            WhileShown { while (true) { st = a.status; kotlinx.coroutines.delay(2000) } }
            SettingNote("Sends the car's battery %, range, speed, power, charging, odometer and temperatures to A Better " +
                "Routeplanner (Iternio) while this is on, so it plans with real data. " +
                "Your token: ABRP, car settings, Live data, Generic.", line = "A Better Routeplanner then plans with your car's real data")
            androidx.compose.material3.OutlinedTextField(value = token, onValueChange = { token = it }, singleLine = true,
                label = { Text("Your ABRP token") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).settingsRow("Your ABRP token"))
            androidx.compose.material3.OutlinedTextField(value = key, onValueChange = { key = it }, singleLine = true,
                label = { Text("Iternio API key (from Ocean Live)") }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp).settingsRow("Iternio API key (from Ocean Live)"))
            // the first view has the switch once there is a code
            OnFirst(StockFirst.ABRP, so = remember { a.token(context).isNotBlank() }) { SettingSwitch("Send live data", null, on, { on = it; a.save(context, it, token, key) }, Modifier.padding(top = 6.dp)) }
            var position by remember { mutableStateOf(a.position(context)) }
            SettingSwitch("Send the position too", "Where the car is, so ABRP can follow the trip. Off: ABRP gets the battery and the rest, not the position.",
                position, { position = it; a.setPosition(context, it) }, Modifier.padding(top = 6.dp))
            if (on) OutlinedButton(onClick = { a.save(context, true, token, key) }) { Text("Save codes") }
            SettingStatus(st, Modifier.padding(top = 6.dp))
        }

        // Who drives this car: each driver's look, places, route settings and media (profile/Profiles.kt).
        Group("Profiles", open = true) {        // alone on its page
            ProfileSettings()
        }

        Group("Theme") {
            ThemePicker()
            FontSetting()
            AndroidSettingsRow()
            // the seasonal space look over the owner's own (ui/Galaxy.kt); on Stock behind the picker's "More"
            if (!Stock.on) GalaxySettings()
        }
        Group("Language") { LanguageSettings() }
        // Stock has it beside the theme, as the car's own page does; it is the same choice as Map's colours
        if (Stock.on) Group("Appearance") { StockDayNight() }

        // the roof of the car (ui/CarPaint.kt)
        Group("Roof") {
            val glass by CarPaint.glass(context).collectAsState()
            if (!Stock.on) SettingNote("The roof your car has. BigSky is one pane of dark glass that doesn't open: its readings and the SolarSky page aren't shown.")
            SettingPick("Roof", listOf("BigSky", "SolarSky"), if (glass) 0 else 1, line = "The roof your car has", stockOnly = true) { CarPaint.setGlass(context, it == 0) }
        }

        if (shows("Motion effects")) Group("Motion effects") {
            val motion by Motion.flow(context, default = false).collectAsState()
            SettingSwitch("Moving background and animations", "Off keeps Driftwood fastest on this car: the background, wheels, equalizer and art stay still. " +
                "Screen changes still animate.", motion, { Motion.set(context, it) }, line = "Moving glow and animations", stockTitle = "Motion effects")
        }

        // On the Ocean's ICC: how long the centre screen stays ready after the driver left (icc/ScreenSleep.kt)
        if (shows("Screen sleep time")) Group("Screen sleep time") {
            if (!Stock.on) SettingNote(ScreenSleepText.WHAT + ". The car keeps this time itself.")
            ScreenSleepControl()
        }

        // The Road view (beta): its small card on Home, where the Road tab is offered (the ICC)
        if (shows("Road view")) Group("Road view") {
            val roadCard by RoadCardPref.flow(context).collectAsState()
            OnFirst(StockFirst.ROAD) { SettingSwitch("Road view card on Home (Beta)", "What driver assist sees around the car: lanes, other cars and their brake lights, drawn calmly. " +
                "Read only, for information only. Needs the vehicle-data bridge. The full view is in Car, Road.",
                roadCard, { RoadCardPref.set(context, it) }, line = "Shows the lanes and cars around you on Home", stockTitle = "Road view on Home") }
            val mini by MiniRadarPref.flow(context).collectAsState()
            SettingSwitch("Floating mini radar (Beta)", "A small Road view over other apps, on the edge opposite the floating buttons, never over the climate bar. " +
                "Hidden while Driftwood or its drive screen is in front and in Reverse. Display only.",
                mini, { MiniRadarPref.set(context, it) }, Modifier.padding(top = 12.dp), line = "A small road view over other apps", stockTitle = "Floating mini radar")
            // for a car that has its sides the other way round (road/RoadDecode.kt)
            val swapped by RoadSidesPref.flow(context).collectAsState()
            SettingSwitch("Swap left and right", "Only if the Road view draws a car on your right on the left: it then draws the cars on the other side. The lane lines stay as they are.",
                swapped, { RoadSidesPref.set(context, it) }, Modifier.padding(top = 12.dp), line = "Only if cars on your right are drawn on your left")
        }

        // The swipe down from the top edge (ui/QuickSettings.kt; over other apps: icc/QuickStrip.kt)
        Group("Quick settings") {
            QuickSettingsSettings(icc)
        }

        Group("Media") {
            var art by remember { mutableStateOf(org.oceanlive.nova.media.ArtLookup.load(context)) }
            SettingSwitch("Look up cover art online", "For songs without a picture (Bluetooth sends none): their artist and title are sent to Apple's public music search.",
                art, { art = it; org.oceanlive.nova.media.ArtLookup.setEnabled(context, it) }, line = "Finds a song's picture; artist and title go to Apple",
                stockTitle = "Cover art")
        }

        // the car's own sound, where Driftwood can set it (ui/SoundPage.kt)
        if (shows("Sound") && sound) Group("Sound") {
            SoundSettings()
        }

        if (LocalPlatform.current == org.oceanlive.nova.Platform.AI_BOX) Group("Show on the car's screen", open = true) {
            NovaLinkPanel()
        }

        if (shows("Wi-Fi")) Group("Wi-Fi") {
            WifiPanel()
        }

        // the hotspot the car's own modem joins, which Android's Wi-Fi knows nothing about (icc/CarWifi.kt)
        if (icc && org.oceanlive.nova.icc.CarWifi.offered && shows("Car's internet")) Group("Car's internet") {
            CarWifiPanel()
        }

        // calls on the car's screen (phone/Calls.kt), in a build that has the page
        if (shows("Phone")) Group("Phone") {
            PhoneSettings()
        }

        if (shows("Driving side")) Group("Driving side") {
            OnFirst(StockFirst.SIDE) { DriveSidePicker() }
            if (icc) {
                if (Stock.on) SettingTitle("Floating buttons", line = "Drag one to move them all; they snap to the edge")
                SettingNote("Drag any floating button to move them all; they snap to the nearest spot on the left or right edge.", Modifier.padding(top = 12.dp))
                OutlinedButton(onClick = { org.oceanlive.nova.icc.BackButtonService.resetFloatingPosition(context) },
                    modifier = Modifier.padding(top = 6.dp)) { RowTitle("Reset floating buttons position") }
            }
        }

        if (shows("Dock position")) Group("Dock position") {
            SettingNote("Move the menu bar up or down until it sits just above the climate buttons. It moves as you slide.",
                line = "How high the page ends above the climate buttons")
            DockLiftSlider()   // saved when the drag ends, not on every move
            SettingNote("Other apps (maps, ABRP, Firefox) end at the bottom of this dock too, so nothing hides behind the climate strip.", Modifier.padding(top = 10.dp))
        }

        Group("Dock tabs") {
            DockTabsPanel()
        }

        // The shortcuts on the climate display strip's second page (icc/ClimateOverlay.kt) and the dock's strip, if on (ui/DockStrip.kt)
        Group("Dock shortcuts") {
            DockShortcutsSettings()
        }

        Group("12 V battery") {
            val alerts by V12AlertsSetting.flow(context).collectAsState()
            SettingSwitch("12 V battery alerts", "A message and a highlighted card on Home when the 12 V battery's grade gets worse. The guard keeps " +
                "watching either way (Battery, Details).", alerts, { V12AlertsSetting.set(context, it) }, line = "Tells you when the 12 V battery gets weaker",
                stockTitle = "12 V battery")
            val v12 by org.oceanlive.nova.car.Battery12VGuard.state.collectAsState()
            if (v12.lastAt == null && v12.verdict.health == org.oceanlive.nova.car.V12Health.Unknown) {
                SettingStatus(V12_NO_SOURCE, Modifier.padding(top = 8.dp), NovaColors.Warn, NovaType.Body)
            }
        }

        // Worn pads, broken lights and the next service (car/CarHealth.kt), and what was left open (icc/OpenWatch.kt)
        if (shows("Car health")) Group("Car health") { CarHealthLink() }
        if (shows("Tell me what's open")) Group("Tell me what's open") {
            val tell by org.oceanlive.nova.icc.OpenWatch.tell.collectAsState()
            SettingSwitch("Tell me what's open", "One card as you get out, when a window or the trunk is still open. In Park, once per stop; not in camping or dog mode.",
                tell, { org.oceanlive.nova.icc.OpenWatch.setTell(context, it) }, line = "One card as you get out, if a window or the trunk is open")
        }

        Group("Trips") {
            TripsSettingsPanel()
        }

        if (shows("Chargers")) Group("Chargers") {
            ChargersSettingsPanel()
        }

        // Voice commands: model, microphone, spoken replies, what you can say (ui/VoiceSettings.kt)
        VoiceSettings()

        // The voice copilot: opt-in, privacy, the Ocean Live account link (ui/CopilotSettings.kt)
        Group("Copilot") {
            CopilotSettings()
        }

        // The Navigate map's Day / Night colours (ui/NavMapSettings.kt), where the Navigate tab is offered
        if (shows("Map")) Group("Map") {
            NavMapSettings()
        }

        // The energy-aware route planner (ui/RouteSettings.kt), where the Route tab is offered
        if (shows("Route planner")) Group("Route planner") {
            RoutePlannerSettings()
        }

        Group("Updates") {
        var auto by remember { mutableStateOf(prefs.autoUpdate) }
        var beta by remember { mutableStateOf(prefs.channel == "beta") }
        val updateStatus by Hub.updateStatus.collectAsState()
        OnFirst(StockFirst.AUTO_UPDATE) { SettingSwitch("Automatic updates", "Firmware and the Driftwood app install in Park (for the Driftwood app, tap Install on Android's screen); Android installs in the background and starts next time.",
            auto, { auto = it; prefs.autoUpdate = it }, line = "In Park, as soon as they are out") }
        if (!hardware) {
            var coast by remember { mutableStateOf(org.oceanlive.nova.icc.CoastPlayInstall.enabled(context)) }
            val hadBeta = remember { org.oceanlive.nova.icc.CoastPlayInstall.hadBeta(context) }
            val coastInstalled = remember { org.oceanlive.nova.icc.CoastPlaySwap.installed(context.packageManager) != null }
            // the "CoastPlay beta" switch was here: whoever had it on finds where that choice is now
            SettingSwitch("Install CoastPlay", "CarPlay and Android Auto, as a separate app next to Driftwood. It comes from fiskercharm.com, CoastPlay's " +
                "own site, and installs in Park. CoastPlay gets its own updates, on the track chosen in CoastPlay; Driftwood " +
                "asks it to check when Driftwood checks." + if (hadBeta) "\n$COASTPLAY_BETA_MOVED" else "", coast,
                { coast = it; org.oceanlive.nova.icc.CoastPlayInstall.setEnabled(context, it) }, Modifier.padding(top = 8.dp),
                line = "CarPlay and Android Auto, as an app of its own that updates itself")
            if (hadBeta && Stock.on) SettingStatus(COASTPLAY_BETA_MOVED)
            OnFirst(StockFirst.COASTPLAY) { OutlinedButton(onClick = { coast = true; org.oceanlive.nova.icc.AppUpdates.installCoastPlayNow(context) }, modifier = Modifier.padding(top = 8.dp)) {
                Text(if (coastInstalled) "Update CoastPlay now" else "Install CoastPlay now")
            } }
            OnFirst(StockFirst.COASTPLAY) { CoastPlayOffButton(coastInstalled) }
        }
        OnFirst(StockFirst.BETA) {
            SettingSwitch("Beta updates (earlier, less tested)", null, beta, { beta = it; prefs.channel = if (it) "beta" else "stable" }, Modifier.padding(top = 8.dp),
                line = "Driftwood's newest builds first, less tested", stockTitle = "Beta updates")
            LibraryIdRow(beta)
        }
        // the small app the car's data comes through (icc/BridgeSetup.kt): the car's own screen only
        if (icc) OnFirst(StockFirst.BRIDGE) { BridgeRow(Modifier.padding(top = 12.dp)) }
        // Installs show as the same jobs (with real bars) as the floating card (which Settings doesn't draw). The status
        // line stays for everything else ("Up to date", CoastPlay's answer, a Store install's jobs aside); it's
        // left out only while one of the updater's own jobs says the same thing with a bar.
        val installJobs by org.oceanlive.nova.update.InstallCenter.jobs.collectAsState()
        if (installJobs.none { org.oceanlive.nova.update.isUpdaterJob(it.id) && !it.phase.finished }) OnFirst(StockFirst.VERSION) { Fact("Status", updateStatus, live = isDownload(updateStatus)) }
        if (installJobs.isNotEmpty()) InstallJobsPanel(Modifier.padding(top = 12.dp))
        if (!hardware) OnFirst(StockFirst.VERSION) { OutlinedButton(onClick = { org.oceanlive.nova.icc.AppUpdates.checkNow(context) }, modifier = Modifier.padding(top = 8.dp)) {
            RowTitle("Check for updates now")
        } }
        OnFirst(StockFirst.VERSION) { WhatsNewButton() }
        // The owner's test build only: the start of this car's id on the private channel, the same as /admin shows next to
        // each car, so the owner can find their own car there (the full id isn't shown, sent anywhere else, or logged).
        if (org.oceanlive.nova.BuildConfig.NOVA_ICC_TEST) {
            val shown = remember { org.oceanlive.nova.update.deviceIdShown(org.oceanlive.nova.update.ownDeviceHash(context)) }
            if (shown.isNotEmpty()) Fact("Device ID (private channel)", shown)
        }
        }

        Group("About") {
        // two getPackageInfo calls into the system: once, not on every recomposition of About
        val appVersion = remember { "${BuildConfigInfo.version(context)} (build ${BuildConfigInfo.versionCode(context) % 1000})" }
        Fact("Driftwood app", appVersion)
        SettingNote("Driftwood is the new name of Nova, the car-screen launcher from Ocean Live. Your settings, profiles and updates carry on as before.",
            Modifier.padding(top = 8.dp))
        SettingStatus("Independent and owner-made. Not affiliated with or endorsed by Fisker, Harman or TomTom.", Modifier.padding(top = 8.dp))
        val credits = "Car drawing from \"Fisker Ocean (low-poly)\" by LagzDesign (sketchfab.com/LagzDesign), CC BY 4.0, " +
            "changed: drawn as lines. Car from above: Fisker Ocean 3D by CoastPlay (github.com/cariacou/fisker-ocean-3d), pictures CC BY 4.0, " +
            "adapted from fisker-ocean-3d-model by jdebardi and contributors, based on \"Fisker Ocean (low-poly)\" by LagzDesign, both CC BY 4.0; " +
            "changed: rendered to pictures, the roof made solid. " +
            "Fonts: Sora, Nunito Sans, Space Grotesk and Inter, SIL Open Font License 1.1."
        val dashboard = "Battery dashboard from BatteryBuddy by DarrenHD23 (MIT)"
        if (Stock.on) StockReadAll("Credits", "$credits\n\n$dashboard")
        else {
            Text(credits, color = NovaColors.Dim, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 8.dp, bottom = 16.dp))
            Text(dashboard, color = NovaColors.Dim, fontSize = NovaType.Secondary, modifier = Modifier.padding(bottom = 16.dp))
        }
        if (icc) OnFirst(StockFirst.TOUR) { OutlinedButton(onClick = { Tour.replay(context) }, modifier = Modifier.padding(bottom = 16.dp)) {
            RowTitle("Show the tour again")
        } }
        if (icc) OutlinedButton(onClick = { drivePage = true }, modifier = Modifier.padding(bottom = 16.dp)) {
            RowTitle("Drive check (Driftwood and CoastPlay while driving)")
        }
        // off ends every way in from outside too: remote diagnostics and the ADB bridges (icc/RemoteAccess.kt)
        if (icc) SettingSwitch("Developer options", "ADB tools, car checks, tests and uploads.", dev, {
            DevMode.set(context, it)
            if (it) org.oceanlive.nova.icc.RemoteAccess.resume(context) else org.oceanlive.nova.icc.RemoteAccess.stopAll(context)
            // the dashcam records only while this is on (DashcamSettings.enabled): it follows at once, not after a restart
            if (it) org.oceanlive.nova.dashcam.DashcamService.startIfEnabled(context)
            else org.oceanlive.nova.dashcam.DashcamService.send(context, org.oceanlive.nova.dashcam.DashcamService.ACTION_STOP)
        })
        // what the switch is for, right under it (its own section below stands on another page in the OV Oops look)
        if (icc && dev) Button(onClick = { devPage = true }, modifier = Modifier.padding(top = 8.dp)) { Text("Open developer tools") }
        if (icc && dev) {
            var open by remember { mutableStateOf<List<String>>(emptyList()) }
            WhileShown { while (true) { open = withContext(Dispatchers.IO) { org.oceanlive.nova.icc.RemoteAccess.on(context) }; kotlinx.coroutines.delay(2000) } }
            if (open.isNotEmpty()) SettingStatus("On now, giving a computer or Ocean Live access to this car's ADB: ${open.joinToString()}. " +
                "Switching Developer options off ends it.", Modifier.padding(top = 6.dp), NovaColors.Warn)
        }
        }

        // Developer tools on a page of their own (only built while it's open), not under the settings.
        // Dashcam: for testing only until it's proven on a car. Its only camera shares the video input with Fisker's
        // camera system (reverse and 360 views), so it stays off for everyone else (dashcam/DashcamService.kt).
        if (icc && dev) Group("Dashcam (test)") {
            DashcamPanel()
        } else if (icc) DashcamLeftover()

        if (icc && dev) Group("Developer tools") {
            SettingNote("ADB tools, car checks, tests and uploads.", line = "ADB tools, car checks, tests and uploads")
            Button(onClick = { devPage = true }, modifier = Modifier.padding(top = 8.dp)) { RowTitle("Open developer tools") }
            // The owner's test build only: a second guard, on the owner's own car, against an offer to move to public Nova
            // (handover/SwitchOut.kt). The update server decides first; this only hides the offer on this car.
            if (org.oceanlive.nova.BuildConfig.NOVA_ICC_TEST) {
                var mine by remember { mutableStateOf(org.oceanlive.nova.handover.SwitchOut.ownerOverride(context)) }
                SettingSwitch("This is the owner's car", "Never offer the move to the public Driftwood on this car. Updates still need this car on the private list.",
                    mine, { mine = it; org.oceanlive.nova.handover.SwitchOut.setOwnerOverride(context, it) }, Modifier.padding(top = 12.dp))
            }
        }
        if (Stock.on) FiskerSettingsLink()
        Spacer(Modifier.height(24.dp))
    }
}

/** Said where the "CoastPlay beta" switch was, to whoever had it on, until CoastPlay was updated from here. */
internal const val COASTPLAY_BETA_MOVED = "You had CoastPlay beta on: choose the beta track in CoastPlay now."

/**
 * Under "Beta updates" while it is on ([beta]): this car's Library ID, cut short until it is asked for. A tester's car:
 * Ocean Live puts the ID on its list, and the car gets the test builds while Beta updates are on (update/Updater.kt
 * libraryHeaders). The owner's own build has its own channel, and a box with Nova hardware none of this.
 */
@Composable
internal fun LibraryIdRow(beta: Boolean) {
    if (!beta || LocalHardware.current || org.oceanlive.nova.BuildConfig.NOVA_ICC_TEST) return
    val context = LocalContext.current
    val libId = remember { org.oceanlive.nova.icc.AppLibrary.id(context) }
    var fullId by remember { mutableStateOf(false) }
    Fact("Library ID", if (fullId) libId else org.oceanlive.nova.icc.AppLibrary.short(libId))
    SettingStatus(if (fullId) "It works like a password. Send it to Ocean Live only, and keep it out of public screenshots."
        else "Testing new things for Ocean Live? Send them this ID and this car gets the test builds.",
        color = if (fullId) NovaColors.Warn else NovaColors.Muted)
    OutlinedButton(onClick = { fullId = !fullId }, modifier = Modifier.padding(top = 6.dp).settingsRow("Library ID")) { Text(if (fullId) "Hide the ID" else "Show full ID") }
}

/** The page round the sections, with their search: the start page or the sections of the open category; Stock's own is in ui/StockSettings.kt. */
@Composable
private fun SettingsFrame(search: SettingsSearchState, here: () -> SettingsHere, toDev: (Boolean) -> Unit, onHelp: () -> Unit, place: MutableState<String?>, sections: @Composable () -> Unit) {
    if (Stock.on) { StockSettingsFrame(search, here, toDev, place, sections = sections); return }
    val now = here()
    val pages = remember(now) { SettingsCategory.listed(now) }
    val open = place.value?.let { SettingsCategory.of(it) }?.takeIf { it in pages }
    SettingsPage(open?.label ?: "Settings", search, here, toDev, onBack = { place.value = null }.takeIf { open != null }, icon = open?.icon) {
        if (open != null) CompositionLocalProvider(LocalSettingsCategory provides open) { sections() }
        else SettingsStart(buildList {
            add(StartRow(NovaIcon.HELP, "Help", onHelp))
            for (c in pages) add(StartRow(c.icon, c.label) { place.value = c.groups.first() })
            if (now.icc && now.dev) add(StartRow(NovaIcon.WRENCH, "Developer tools") { toDev(true) })
        })
    }
}

/** Show Nova at start, the supervisor UART, which Nova this is and phone pairing: only with Nova hardware. */
@Composable
private fun HardwareSettings(prefs: Prefs) {
    var atStart by remember { mutableStateOf(prefs.novaAtStart) }
    var uart by remember { mutableStateOf(prefs.uart) }
    Group("Screen") {
        SettingSwitch("Show Driftwood when the car starts", "Off: the factory screen stays until you choose Show Driftwood.", atStart,
            { atStart = it; prefs.novaAtStart = it })
        SettingNote("Reverse always shows the factory camera, and the video card's DIP switch 4 turns the takeover off " +
            "completely. Those are in the hardware and can't be changed here.", Modifier.padding(top = 12.dp))
    }

    Group("Driftwood link") {
        OutlinedTextField(uart, { uart = it }, label = { Text("Supervisor UART") }, singleLine = true, modifier = Modifier.fillMaxWidth().settingsRow("Supervisor UART"))
        Row(Modifier.padding(top = 10.dp)) {
            OutlinedButton(onClick = { prefs.uart = uart; Hub.command(NovaService.Command.Reopen) }) { Text("Save and reconnect") }
        }
        SettingNote("${Prefs.BAUD} baud. The Driftwood system image links the right port to ${Prefs.DEFAULT_UART}.", Modifier.padding(top = 8.dp))
    }

    Group("This Driftwood") {
        var product by remember { mutableStateOf(prefs.product.ifEmpty { "flare" }) }
        val products = listOf("flare" to "Driftwood Flare", "quasar" to "Driftwood Quasar", "supernova" to "Driftwood Harbor")
        SettingChoices(products.map { it.second }, products.indexOfFirst { it.first == product }) { product = products[it].first; prefs.product = product }
        if (org.oceanlive.nova.update.NrfLine.of(product) == null) {
            SettingNote("Your Driftwood Buoy is a separate box. It runs the Driftwood firmware too and checks in to the same server.", Modifier.padding(top = 8.dp))
        } else {
            SettingTitle("Phones (remote commands from the Driftwood Harbor inside)", Modifier.padding(top = 12.dp), 20.sp)
            var pairing by remember { mutableStateOf(false) }
            var sure by remember { mutableStateOf(false) }
            var unpairs by remember { mutableStateOf(0) }
            var unpairMsg by remember { mutableStateOf("") }
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pairing = true }) { RowTitle("Pair a phone") }
                OutlinedButton(onClick = {
                    if (!sure) { sure = true; unpairMsg = "This ends every paired phone's commands. Tap again to unpair." }
                    else { sure = false; unpairs++; Hub.command(NovaService.Command.Pair(ByteArray(0))) }
                }) { Text(if (sure) "Tap again to unpair all" else "Unpair all phones") }
            }
            // how it went: the module inside reports how many phones it still takes commands from
            LaunchedEffect(sure) { if (sure) { kotlinx.coroutines.delay(5_000); if (sure) { sure = false; unpairMsg = "" } } }
            LaunchedEffect(unpairs) {
                if (unpairs == 0) return@LaunchedEffect
                unpairMsg = "Unpairing…"
                val done = kotlinx.coroutines.withTimeoutOrNull(15_000) { Hub.nrfState.first { it.nrf?.phones == 0 } } != null
                unpairMsg = if (done) "Unpaired: no phone can send commands any more." else "No answer from the Driftwood Harbor. Check that it's connected and try again."
            }
            if (unpairMsg.isNotEmpty()) SettingStatus(unpairMsg, Modifier.padding(top = 6.dp))
            // a matter of who sees the car: said in every look
            SettingStatus("Unpairing stops the phones' commands. A phone can still see the car's check-ins, its position too, until you ask " +
                "for it to be deleted: justice@oceanlive.org.", Modifier.padding(top = 8.dp))
            if (pairing) PairDialog { pairing = false }
        }
    }
}

/** Left- or right-hand drive: two big choices; everything with a side follows (icc/DriveSide.kt). */
@Composable
fun DriveSidePicker() {
    val context = LocalContext.current
    val rhd by org.oceanlive.nova.icc.DriveSide.flow(context).collectAsState()
    if (Stock.on) {
        SettingPick("Driving side", listOf("Left", "Right"), if (rhd == true) 1 else 0, line = "Which side the steering wheel is on") { if ((it == 1) != (rhd == true)) org.oceanlive.nova.icc.DriveSide.set(context, it == 1) }
        return
    }
    SettingNote("Which side the steering wheel is on. The dock, the floating buttons and the climate controls move to the driver's side.")
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(false to "Left-hand drive", true to "Right-hand drive").forEach { (r, label) ->
            val on = (rhd == true) == r
            if (on) Button(onClick = {}, Modifier.weight(1f).height(56.dp)) { Text(label, fontSize = NovaType.Lead) }
            else OutlinedButton(onClick = { org.oceanlive.nova.icc.DriveSide.set(context, r) }, Modifier.weight(1f).height(56.dp)) { Text(label, fontSize = NovaType.Lead) }
        }
    }
}

/** On an AI box: Nova Link, the box's screen on the Ocean's own screen (cast/). */
@Composable
fun NovaLinkPanel() {
    val context = LocalContext.current
    var status by remember { mutableStateOf(org.oceanlive.nova.cast.CastService.status) }
    var running by remember { mutableStateOf(org.oceanlive.nova.cast.CastService.on) }
    var asking by remember { mutableStateOf(org.oceanlive.nova.cast.CastService.asking) }
    var touch by remember { mutableStateOf(org.oceanlive.nova.cast.CastTouchService.on) }
    WhileShown { while (true) { kotlinx.coroutines.delay(1000)
        status = org.oceanlive.nova.cast.CastService.status; touch = org.oceanlive.nova.cast.CastTouchService.on
        running = org.oceanlive.nova.cast.CastService.on; asking = org.oceanlive.nova.cast.CastService.asking } }
    SettingNote("Shows this box on the Ocean's screen, with Driftwood there too, over the same Wi-Fi (your phone's hotspot or home Wi-Fi). " +
        "On the car: Driftwood → Watch → AI box → Show here.", line = "On the car: Watch, AI box, Show here")
    SettingStatus("Only on your own Wi-Fi: the picture isn't encrypted. This box asks you first about every device that wants to see it and tap on it.",
        Modifier.padding(top = 6.dp), NovaColors.Warn)
    SettingStatus("Now: $status", Modifier.padding(top = 10.dp), NovaColors.Ink, NovaType.Body)
    asking?.let { ip ->
        SettingStatus("$ip on this Wi-Fi asks to show and control this box. Allow only your own car.", Modifier.padding(top = 10.dp), NovaColors.Warn, NovaType.Body)
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { org.oceanlive.nova.cast.CastService.answer(context, true); asking = null }) { Text("Allow") }
            OutlinedButton(onClick = { org.oceanlive.nova.cast.CastService.answer(context, false); asking = null }) { Text("Block") }
        }
    }
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!running) Button(onClick = {
            context.startActivity(android.content.Intent(context, org.oceanlive.nova.cast.CastStartActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }) { Text("Start") }
        else OutlinedButton(onClick = { org.oceanlive.nova.cast.CastService.stop(context) }) { Text("Stop") }
    }
    SettingStatus(if (touch) "Taps from the car: on" else "Taps from the car: off. Switch on \"Driftwood Link touch\" in Accessibility (once).",
        Modifier.padding(top = 10.dp), if (touch) NovaColors.Good else NovaColors.Warn, NovaType.Body)
    if (!touch) OutlinedButton(onClick = {
        runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }, modifier = Modifier.padding(top = 6.dp)) { RowTitle("Open Accessibility") }
}

/** Nova's looks as miniatures (background, a card, the accent, the dock), in two rows: Classic and Fun. Tap one to use it, at once. */
@Composable
fun ThemePicker() {
    if (Stock.on) { StockThemePicker(); return }
    Text("The whole look: background, cards, corners, dock, fonts and colours. Driftwood is light by day and turns to the " +
        "deep sea at night, and OV Oops is light and dark with it, as the map is (Settings, Map: Auto, Day or Night); the others are dark at every hour. " +
        "Midnight is the calmest for night driving.", color = NovaColors.Muted, fontSize = NovaType.Secondary)
    LookRows()
    MyLookEditor()
}

/** Every look as a miniature, in the two rows, and over them the driver's own. */
@Composable
internal fun LookRows() {
    val context = LocalContext.current
    // read so the rows redraw on a change (chosenName is plain, and changes only together with Themes.current)
    Themes.current
    val mine = MyLooks.all
    Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f)) {
            RowTitle("Make your own theme", fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body, color = NovaColors.Ink)
            Text("Start from the theme that is on, then change its colors, background, cards, corners and fonts.", color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
        val toast = LocalToast.current
        OutlinedButton(onClick = {
            val stock = Stock.on
            if (MyLooks.make(context) == null) toast("That's ${MyLooks.MAX} themes. Delete one to make another.")
            // OV Oops has a Settings page of its own, which closes with it: the theme's opens instead
            else if (stock) SettingsFocus.request("Theme")
        }) { Text(if (Themes.chosenMine != null) "Copy this one" else "Make one") }
    }
    if (mine.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        for (m in mine) androidx.compose.runtime.key(m.id) {
            val whole = remember(m) { m.look() }
            LookTile(whole.at(Themes.hour).after(Themes.night), m.id == Themes.chosenMine) { Themes.set(context, whole) }
        }
    }
    for ((group, title) in listOf(LookGroup.CLASSIC to "Classic", LookGroup.FUN to "Fun")) {
        Text(title, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body, color = NovaColors.Ink,
            modifier = Modifier.padding(top = 14.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            for (base in NovaLooks.all) {
                if (base.group != group) continue
                // Themes.hour is Compose state: Night Sky's miniature follows the clock with the app
                val look = base.at(Themes.hour)
                // the owner's own look stays marked while Galaxy shows over it (it is what comes back)
                LookTile(look, base.name == Themes.chosenName) { Themes.set(context, base) }
            }
        }
    }
}

/** One look of the picker: its miniature, its name and a line about it. */
@Composable
private fun LookTile(look: NovaLook, on: Boolean, onPick: () -> Unit) {
    Column(Modifier.width(196.dp).press(role = androidx.compose.ui.semantics.Role.RadioButton, onClick = onPick)
        .semantics { contentDescription = "Theme ${look.title}"; selected = on }) {
        // the ring in the miniature's own frame, so ring and picture agree (Arcade's steps, Terminal's square)
        val frame = miniFrame(look)
        ThemeMiniature(look, Modifier.fillMaxWidth().height(116.dp)
            .edge(if (on) 3.dp else 1.dp, if (on) NovaColors.Cyan else NovaColors.Edge, frame).padding(if (on) 3.dp else 1.dp))
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(look.title, fontFamily = AppFonts.heading(look), fontWeight = FontWeight.SemiBold, fontSize = NovaType.Lead,
                color = if (on) NovaColors.Ink else NovaColors.Muted, modifier = Modifier.weight(1f), maxLines = 1)
            if (on) Text("✓ In use", color = NovaColors.Cyan, fontSize = NovaType.Body, fontWeight = FontWeight.SemiBold)
        }
        Text(look.description, color = NovaColors.Dim, fontSize = NovaType.Secondary, maxLines = 2, modifier = Modifier.padding(top = 2.dp))
    }
}

/** A small picture of [look], drawn with the look's own background, card, light bar and dock (not the current look). */
@Composable
fun ThemeMiniature(look: NovaLook, modifier: Modifier = Modifier) {
    if (look.stock) { StockMiniature(look, modifier.clip(miniFrame(look))); return }
    val p = look.palette
    val small = .34f
    Box(modifier.clip(miniFrame(look))) {
        Canvas(Modifier.matchParentSize()) {
            drawBackdrop(look, .3f, 1.dp.toPx() * small)
            val y = size.height * .13f
            val x0 = size.width * .2f; val x1 = size.width * .8f
            when (look.lightBar) {
                LightBarStyle.BAR -> {
                    drawLine(androidx.compose.ui.graphics.Brush.horizontalGradient(0f to Color.Transparent, .3f to p.accent, .5f to Color.White,
                        .7f to p.accent, 1f to Color.Transparent), Offset(size.width * .2f, y), Offset(size.width * .8f, y), 2.dp.toPx())
                }
                LightBarStyle.UNDERLINE -> drawLine(androidx.compose.ui.graphics.Brush.horizontalGradient(0f to Color.Transparent,
                    .5f to p.accent, 1f to Color.Transparent), Offset(size.width * .2f, y), Offset(size.width * .8f, y), 1.dp.toPx())
                LightBarStyle.NONE -> Unit
                LightBarStyle.NEON -> {
                    drawLine(p.accent.copy(alpha = .3f), Offset(x0, y), Offset(x1, y), 4.dp.toPx())
                    drawLine(p.accent, Offset(x0, y), Offset(x1, y), 1.5.dp.toPx())
                    drawLine(p.line.copy(alpha = .8f), Offset(x0 + 20.dp.toPx(), y + 3.dp.toPx()), Offset(x1 - 20.dp.toPx(), y + 3.dp.toPx()), 1.dp.toPx())
                }
                LightBarStyle.DASHED -> {
                    var x = x0
                    while (x < x1) { drawRect(p.accent, Offset(x, y - .5.dp.toPx()), androidx.compose.ui.geometry.Size(4.dp.toPx(), 1.dp.toPx())); x += 6.dp.toPx() }
                }
                LightBarStyle.PIXEL -> {
                    var x = x0
                    while (x < x1) { drawRect(p.accent, Offset(x, y - 1.dp.toPx()), androidx.compose.ui.geometry.Size(2.dp.toPx(), 2.dp.toPx())); x += 3.dp.toPx() }
                }
                LightBarStyle.BLADE -> {
                    drawLine(p.accent.copy(alpha = .3f), Offset(x0, y), Offset(x1, y), 4.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
                    drawLine(Color.White, Offset(x0, y), Offset(x1, y), 1.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
                    for ((i, c) in look.accents.drop(1).withIndex()) {
                        val a = x0 + (x1 - x0) * (if (i == 0) .05f else .55f)
                        drawLine(c, Offset(a, y + 3.dp.toPx()), Offset(a + (x1 - x0) * .4f, y + 3.dp.toPx()), 1.dp.toPx())
                    }
                }
                LightBarStyle.WAVE -> drawPath(wavePath(x0, x1, y, 2.dp.toPx(), 3f), p.accent,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
                LightBarStyle.CHECKER -> {
                    val sq = 2.dp.toPx()
                    var i = 0; var x = x0
                    while (x < x1) {
                        drawRect(if (i % 2 == 0) Color.White else Color.Black, Offset(x, y - sq), androidx.compose.ui.geometry.Size(sq, sq))
                        drawRect(if (i % 2 == 1) Color.White else Color.Black, Offset(x, y), androidx.compose.ui.geometry.Size(sq, sq))
                        x += sq; i++
                    }
                }
            }
        }
        // a card with a heading, a line of text and a lit control
        Column(Modifier.align(Alignment.TopStart).padding(start = 12.dp, top = 22.dp).width(118.dp)
            .glass(look, miniShape(look, 30.dp * small * 1.6f)).padding(horizontal = 9.dp, vertical = 7.dp)) {
            Text("Aa 72%", fontFamily = AppFonts.heading(look), fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body, color = p.ink, maxLines = 1)
            Box(Modifier.padding(top = 4.dp).width(70.dp).height(3.dp).background(p.muted.copy(alpha = .7f), RoundedCornerShape(2.dp)))
            Box(Modifier.padding(top = 6.dp).width(40.dp).height(12.dp)
                .background(p.accent, if (look.roundPills) CircleShape else miniShape(look, 30.dp * small)))
        }
        // the dock, in its style, with the lit key
        val dockShape = if (look.dock == DockStyle.SOLID_BAR) miniShape(look, 26.dp * small)
            else if (look.roundPills) CircleShape else miniShape(look, 30.dp * small)
        val dock = when (look.dock) {
            DockStyle.GLASS_PILL -> Modifier.glass(look, dockShape, p.dock)
            DockStyle.SOLID_BAR -> Modifier.background(p.dock, dockShape).edge(1.dp, p.edge, dockShape)
            DockStyle.FLOATING -> Modifier.edge(3.dp, p.accent.copy(alpha = .14f), dockShape).padding(1.dp)
                .background(p.dock, dockShape).edge(1.dp, p.accent.copy(alpha = .35f), dockShape)
        }
        Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp).then(dock).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            for (i in 0..4) Box(Modifier.size(10.dp).background(if (i == 0) p.accent else p.dim.copy(alpha = .6f),
                if (look.dock == DockStyle.SOLID_BAR || !look.roundPills) miniShape(look, 18.dp * small) else CircleShape))
        }
    }
}

/** A miniature's outer frame (and its selection ring): the look's own corners at 18 dp, at least 4 dp. */
private fun miniFrame(look: NovaLook): androidx.compose.ui.graphics.Shape {
    val r = look.corner(18.dp).coerceAtLeast(4.dp)
    return if (look.corners == CornerStyle.PIXEL) PixelShape(r, steps = 2) else RoundedCornerShape(r)
}

/** A miniature's corner: the look's own (rounded, or pixel steps), scaled down; identical to before for rounded looks. */
private fun miniShape(look: NovaLook, dp: androidx.compose.ui.unit.Dp): androidx.compose.ui.graphics.Shape =
    if (look.corners == CornerStyle.PIXEL) PixelShape(look.corner(dp), steps = 2) else RoundedCornerShape(look.corner(dp))

/**
 * Settings, Dock: a switch per page, under the space it lives in (Spaces.kt; Home and Settings always stay), and a
 * reset. A space whose pages are all hidden leaves the dock.
 */
@Composable
fun DockTabsPanel() {
    val context = LocalContext.current
    val hidden by DockTabs.flow(context).collectAsState()
    val offered = DockTabs.hideable(DockTabs.platformTabs(LocalHardware.current, LocalPlatform.current))
    SettingNote("Hide pages you don't use. A space with none left leaves the dock.", line = "Hide the pages you don't use")
    for (t in offered.sortedBy { Spaces.of(it).ordinal }) {
        if (Stock.on) { StockListRow(t.label) { NovaSwitch(t.name !in hidden, { DockTabs.setShown(context, t, it) }) }; continue }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(t.icon, NovaColors.Dim, 26.dp)
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(Spaces.of(t).let { sp -> if (sp.tabs.size > 1) "${sp.label} · ${Spaces.segmentLabel(t)}" else t.label }, fontSize = 20.sp)
                if (t == Tab.BATTERY) Text("Includes trip history, charging and 12 V details", color = NovaColors.Muted, fontSize = NovaType.Secondary)
            }
            NovaSwitch(checked = t.name !in hidden, onCheckedChange = { DockTabs.setShown(context, t, it) })
        }
    }
    if (hidden.isNotEmpty()) OutlinedButton(onClick = { DockTabs.reset(context) }, modifier = Modifier.padding(top = 12.dp)) {
        RowTitle("Show all pages")
    }
}
