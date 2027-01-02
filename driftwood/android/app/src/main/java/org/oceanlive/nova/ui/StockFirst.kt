package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.BuildConfigInfo
import org.oceanlive.nova.CarSource
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.Prefs
import org.oceanlive.nova.Source
import org.oceanlive.nova.car.Battery12VGuard
import org.oceanlive.nova.car.TripLog
import org.oceanlive.nova.cluster.ClusterConfig
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.copilot.Copilot
import org.oceanlive.nova.icc.AbrpLink
import org.oceanlive.nova.icc.AmbientLightRunner
import org.oceanlive.nova.icc.AppUpdates
import org.oceanlive.nova.icc.AutoSeatHeatRunner
import org.oceanlive.nova.icc.BackgroundClose
import org.oceanlive.nova.icc.BackgroundCloser
import org.oceanlive.nova.icc.BackButtonService
import org.oceanlive.nova.icc.ButtonLightsRunner
import org.oceanlive.nova.icc.CarButtonsRunner
import org.oceanlive.nova.icc.CoastPlayInstall
import org.oceanlive.nova.icc.ClimateAutoOnStart
import org.oceanlive.nova.icc.ClimateBar
import org.oceanlive.nova.icc.ClimateOverlay
import org.oceanlive.nova.icc.DriveOverlay
import org.oceanlive.nova.icc.DriveSide
import org.oceanlive.nova.icc.HeadUnit
import org.oceanlive.nova.icc.IccClusterNav
import org.oceanlive.nova.icc.ProjectionKeys
import org.oceanlive.nova.icc.ScreenAtStart
import org.oceanlive.nova.icc.ScreenAtStartRunner
import org.oceanlive.nova.icc.Wifi
import org.oceanlive.nova.media.ArtLookup
import org.oceanlive.nova.media.BluetoothAudio
import org.oceanlive.nova.media.BtDevices
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.nav.phone.PhoneTripPoll
import org.oceanlive.nova.profile.Profile
import org.oceanlive.nova.profile.Profiles
import org.oceanlive.nova.route.RoutePrefs
import org.oceanlive.nova.update.InstallCenter
import org.oceanlive.nova.update.InstallJob
import org.oceanlive.nova.update.InstallPhase
import org.oceanlive.nova.update.NEWEST_APP
import org.oceanlive.nova.voice.CloudVoice
import org.oceanlive.nova.voice.VoiceCommands
import org.oceanlive.nova.voice.VoiceEngine
import org.oceanlive.nova.voice.VoiceModel
import org.oceanlive.nova.voice.WakeListener

/**
 * The first view of each of the nine settings names on Stock (ui/StockSettings.kt): the options people look for, one
 * under the other as on the car's own settings page. Every other setting is behind "More" there, in the [group] an option
 * comes from; a button here opens it. Each option uses the very same store as its section, so both always agree.
 *
 * [group]: the section of Settings it belongs to (null: none has it). [whole]: the option is all there is in that
 * section, so "More" doesn't show it again; the part of a longer section that an option already is stands in
 * [OnFirst]. [tab]: the page its button opens: the option is only there while that page is.
 */
internal enum class StockFirst(val title: String, val under: StockName, val group: String?, val whole: Boolean = false, val tab: Tab? = null) {
    SIDE("Driving side", StockName.GENERAL, "Driving side"),
    COLUMN("Steering wheel", StockName.GENERAL, "Steering wheel", whole = true),
    QUICK("Quick settings", StockName.GENERAL, "Quick settings"),
    UNITS("Units", StockName.GENERAL, "Driver display"),
    CLOSE("Close background apps", StockName.GENERAL, "Close background apps"),
    MOTION("Motion effects", StockName.GENERAL, "Motion effects", whole = true),
    START("Start with the car", StockName.GENERAL, "Start with the car"),
    BUTTONS("Button actions", StockName.GENERAL, "Car buttons"),
    LIGHTS("Button lights", StockName.GENERAL, "Car buttons"),
    AMBIENT("Ambient lighting", StockName.GENERAL, "Car buttons"),

    WARN("Driver warnings", StockName.DRIVING, "Driver warnings"),
    STAY("Stay on screen while driving", StockName.DRIVING, "Driftwood while driving"),
    TURN("Turn signal camera", StockName.DRIVING, "Turn signal camera", whole = true),
    LIMIT("Charge limit", StockName.DRIVING, "Charging"),
    RESERVE("Battery at arrival", StockName.DRIVING, "Route planner"),
    STOPS("Battery at charging stops", StockName.DRIVING, "Route planner"),
    MIN_KW("Minimum charger power", StockName.DRIVING, "Route planner"),
    PRICE("Electricity price", StockName.DRIVING, "Trips"),
    /** Its section has the floating mini radar and the switch for swapped sides beside it. */
    ROAD("Road view on Home", StockName.DRIVING, "Road view"),
    HISTORY("Trip history", StockName.DRIVING, "Trips", tab = Tab.BATTERY),

    FROM("Music source", StockName.AUDIO, "Media"),
    COVER("Cover art", StockName.AUDIO, "Media", whole = true),
    KARAOKE("Karaoke", StockName.AUDIO, "Media"),
    PAUSE("Pause music while you talk", StockName.AUDIO, "Voice"),
    /** The switch for all of the car's buttons, so its line names them all. */
    KEYS("Use the car's buttons", StockName.AUDIO, "Car buttons"),
    AUTOKIT("Keys over AutoKit", StockName.AUDIO, "Car buttons"),
    SOUND("Sound", StockName.AUDIO, "Sound"),
    PLAYING("Now playing", StockName.AUDIO, "Media", tab = Tab.MEDIA),

    WIFI("Wi-Fi", StockName.CONNECTIVITY, "Wi-Fi"),
    BLUETOOTH("Bluetooth", StockName.CONNECTIVITY, null, tab = Tab.MEDIA),
    PHONE_TRIPS("Trips from your phone", StockName.CONNECTIVITY, "Copilot"),
    COASTPLAY("CoastPlay", StockName.CONNECTIVITY, "Updates"),
    ABRP("ABRP live data", StockName.CONNECTIVITY, "ABRP live data"),
    SEND("Files from your phone", StockName.CONNECTIVITY, null),

    THEME("Theme", StockName.DISPLAY, "Theme", whole = true),
    DAY_NIGHT("Appearance", StockName.DISPLAY, "Appearance", whole = true),
    LANGUAGE("Language", StockName.DISPLAY, "Language", whole = true),
    ROOF("Roof", StockName.DISPLAY, "Roof", whole = true),
    BRIGHTNESS("Automatic brightness", StockName.DISPLAY, "Quick settings"),
    /** This very page: nine pages, or one list (ui/StockSettingsList.kt). */
    LAYOUT("Settings layout", StockName.DISPLAY, null),
    DIRECTIONS("Directions on the driver display", StockName.DISPLAY, "Driver display"),
    SCREEN("Screen orientation", StockName.DISPLAY, "Car buttons"),
    SLEEP("Screen sleep time", StockName.DISPLAY, "Screen sleep time", whole = true),
    STRIP("Climate bar", StockName.DISPLAY, "Driftwood while driving"),
    ADJUST_PAGE("Show Adjust on the climate bar", StockName.DISPLAY, null),
    PAGES("Pages", StockName.DISPLAY, "Dock tabs"),
    SHORTCUTS("Shortcuts", StockName.DISPLAY, "Dock shortcuts"),

    DRIVER("Driver", StockName.PROFILE, "Profiles"),
    ASK("Ask who is driving", StockName.PROFILE, "Profiles"),
    PICTURE("Your picture", StockName.PROFILE, "Profiles"),
    ADD("Add a driver", StockName.PROFILE, "Profiles"),
    MY_CLIMATE("My climate", StockName.PROFILE, null, tab = Tab.CLIMATE),
    PLACES("Favorite places", StockName.PROFILE, null, tab = Tab.ROUTE),
    ACCOUNT("Ocean Live account", StockName.PROFILE, "Copilot"),

    COMMANDS("Voice commands", StockName.VOICE, "Voice"),
    MODEL("Voice model", StockName.VOICE, "Voice"),
    MICROPHONE("Microphone", StockName.VOICE, "Voice"),
    WAKE("Hey Nova", StockName.VOICE, "Voice"),
    REPLIES("Speak replies", StockName.VOICE, "Voice"),
    NATURAL("Natural voice", StockName.VOICE, "Voice"),
    COPILOT("Copilot", StockName.VOICE, "Copilot"),
    SAY("What you can say", StockName.VOICE, "Voice"),

    /** Always at the top of Software: its heading is Driftwood and the version that is installed. */
    VERSION("Driftwood", StockName.SOFTWARE, "Updates"),
    AUTO_UPDATE("Automatic updates", StockName.SOFTWARE, "Updates"),
    BETA("Beta updates", StockName.SOFTWARE, "Updates"),
    BRIDGE("Car data bridge", StockName.SOFTWARE, "Updates"),
    HELP("Help", StockName.SOFTWARE, "Help", whole = true),
    TOUR("Take the tour again", StockName.SOFTWARE, "About"),
    LAUNCHER("Fisker's launcher", StockName.SOFTWARE, "Fisker's launcher"),
    CHARGER_KEY("Charger status key", StockName.SOFTWARE, "Chargers"),
    DEVELOPER("Developer options", StockName.SOFTWARE, "About"),

    V12("12 V battery", StockName.VEHICLE, "12 V battery", whole = true),
    SEATS("Automatic heated seats", StockName.VEHICLE, "Automatic heated seats"),
    TIRES("Tire pressures", StockName.VEHICLE, "Tires"),
    CAMPING("Camping mode", StockName.VEHICLE, "Camping mode"),
    CAR_DATA("Car data source", StockName.VEHICLE, "Car data"),
    AUTO_CLIMATE("Climate on Auto at start", StockName.VEHICLE, "Driftwood while driving"),
    CODES("Fault codes", StockName.VEHICLE, "Fault code descriptions"),
    FISKER("Fisker's own settings", StockName.VEHICLE, "Fisker's own settings", whole = true);

    companion object {
        /** On the head unit only, though the section they are in is elsewhere too. */
        private val ICC = setOf(WARN, KEYS, AUTOKIT, SCREEN, BRIGHTNESS, STRIP, ADJUST_PAGE, AMBIENT, AUTO_CLIMATE, LIGHTS, TOUR, DEVELOPER, DIRECTIONS, BRIDGE)

        /** In the one list (ui/StockSettingsList.kt): what no section has, over the sections of its name and under them. The rest of the options is in the sections. */
        val TOP = setOf(VERSION, FROM, KARAOKE, PLAYING, LAYOUT)
        val END = setOf(STRIP, ADJUST_PAGE, HISTORY, BLUETOOTH, SEND, COASTPLAY, PICTURE, MY_CLIMATE, PLACES)

        /** Pure: the options under [name] on this device, whose pages are [tabs]; [shows]: whether a section is there (ui/HelpContent.kt). */
        fun of(name: StockName, icc: Boolean, tabs: Collection<Tab>, shows: (String) -> Boolean): List<StockFirst> =
            entries.filter { it.under == name && (icc || it !in ICC) && (it.tab == null || it.tab in tabs) && (it.group == null || shows(it.group)) }

        /** Pure: whether the first view has all of the section [group] (then "More" leaves it out). */
        fun covers(group: String): Boolean = entries.any { it.whole && it.group.equals(group, ignoreCase = true) }

        /** Pure: the option a link to Settings means: the one it names (the search), or the one that is all there is in its section. */
        fun meant(r: SettingsFocus.Request): StockFirst? =
            if (r.option != null) entries.firstOrNull { it.name == r.option } else entries.firstOrNull { it.whole && it.group.equals(r.group, ignoreCase = true) }

        /** Pure: whether "More" has anything for [name], of the sections [shown] here. */
        fun more(name: StockName, shown: Collection<String>): Boolean = shown.any { StockName.of(it) == name && !covers(it) }
    }
}

/** The options of [name], as [options] has them. [more]: opens a section behind "More"; [placed]: where an option starts. */
@Composable
internal fun StockFirstView(options: List<StockFirst>, more: (String) -> Unit, placed: (StockFirst, Int) -> Unit = { _, _ -> }) {
    for (o in options) androidx.compose.runtime.key(o) {
        Column(Modifier.fillMaxWidth().onPlaced { placed(o, it.positionInParent().y.toInt()) }) {
            // the search finds it, and what stands in it, by the section it belongs to (ui/StockFound.kt)
            CompositionLocalProvider(LocalSettingsSection provides (o.group ?: o.title), LocalStockOption provides o) { FirstOption(o) { more(o.group!!) } }
        }
    }
}

/** A name, a line, a control: one option of the settings page. */
@Composable
private fun Option(o: StockFirst, line: String?, title: String = o.title, live: Boolean = false, control: @Composable () -> Unit) = StockSettingAs(o.title, title, line, page = true, live = live, control = control)

@Composable
private fun Switch(o: StockFirst, line: String, on: Boolean, set: (Boolean) -> Unit) =
    Option(o, line) { StockSwitch(on, set, Modifier.semantics { contentDescription = o.title }) }

@Composable
private fun Opens(o: StockFirst, line: String, button: String, onClick: () -> Unit) = Option(o, line) { StockButton(button, onClick = onClick) }

/** The driver's picture with "Change" beside it, and under the whole row what that opens. */
@Composable
internal fun StockYourPicture(p: Profile, line: String, opened: Boolean = false) {
    var picking by remember(p.id) { mutableStateOf(opened) }
    val title = StockFirst.PICTURE.title
    StockSettingAs(title, title, line, page = true, under = { if (picking) Box(Modifier.padding(top = 14.dp)) { ProfilePictureDialog(p) { picking = false } } }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            ProfileInitial(p, 70.dp)
            StockButton("Change") { picking = true }
        }
    }
}

/** Pure: [now]'s neighbour in [steps], up or down (one that isn't in the list starts from its nearest). */
internal fun <T : Comparable<T>> stockStep(steps: List<T>, now: T, up: Boolean): T =
    if (up) steps.firstOrNull { it > now } ?: steps.last() else steps.lastOrNull { it < now } ?: steps.first()

@Composable
private fun FirstOption(o: StockFirst, more: () -> Unit) {
    val context = LocalContext.current
    val openTab = LocalOpenTab.current
    val toast = LocalToast.current
    when (o) {
        // ---- General
        StockFirst.SIDE -> {
            val rhd by DriveSide.flow(context).collectAsState()
            Option(o, "Puts the menu and the controls on your side") {
                StockChoices(listOf("Left", "Right"), setOf(if (rhd == true) 1 else 0)) { if ((it == 1) != (rhd == true)) DriveSide.set(context, it == 1) }
            }
        }
        StockFirst.QUICK -> {
            val on by QuickSettingsPrefs.swipe(context).collectAsState()
            Switch(o, "Swipe down from the top for quick buttons", on) { QuickSettingsPrefs.setSwipe(context, it) }
        }
        StockFirst.UNITS -> {
            LaunchedEffect(Unit) { withContext(Dispatchers.IO) { ClusterConfig.load(context) } }
            val units = ClusterConfig.settings.collectAsState().value.units
            Option(o, "For distance and speed, everywhere") {
                StockChoices(listOf("Miles", "Kilometers"), setOf(if (units == Units.MI) 0 else 1)) { ClusterConfig.setUnits(context, if (it == 0) Units.MI else Units.KM) }
            }
        }
        StockFirst.CLOSE -> {
            var c by remember { mutableStateOf(BackgroundCloser.load(context)) }
            Option(o, "Closes apps you have left") { BackgroundCloseButton(c) { c = it; BackgroundCloser.save(context, it) } }
        }
        StockFirst.MOTION -> {
            val on by Motion.flow(context, default = false).collectAsState()
            Switch(o, "Moving glow and animations", on) { Motion.set(context, it) }
        }
        StockFirst.COLUMN -> StockSettingAs(o.title, o.title, null, page = true, under = {
            // said aloud, not written: the keys say it themselves
            val says = Lang.t("Moves it up, down, in and out. In Park only")
            Box(Modifier.padding(start = 10.dp, top = 14.dp).semantics { contentDescription = says }) { SteeringWheelControls() }
        }, control = null)
        StockFirst.START -> Opens(o, "Opens your apps by itself when you get in", "Open", more)
        StockFirst.BUTTONS -> Opens(o, "Give a button another job", "Open", more)
        StockFirst.LIGHTS -> Option(o, "Light behind the floating buttons") { ButtonLightsButton() }

        // ---- Driving
        StockFirst.WARN -> Opens(o, "Turn off the ISA chime and the other alert-only driver warnings", "Open", more)
        StockFirst.STAY -> {
            var on by remember { mutableStateOf(DriveOverlay.enabled(context)) }
            Switch(o, "Keeps your pages usable out of Park", on) { on = it; DriveOverlay.setEnabled(context, it) }
        }
        StockFirst.TURN -> TurnCameraSwitch()
        StockFirst.LIMIT -> {
            var busy by remember { mutableStateOf(false) }
            val reads = rememberChargingReads(busy)
            if (reads.bridge == false) Opens(o, "Needs the vehicle-data bridge, which isn't answering", "Open", more)
            else StockChargeLimit(reads, page = true) { busy = it }
        }
        StockFirst.RESERVE, StockFirst.MIN_KW, StockFirst.STOPS -> {
            // read off the main thread, and again when another driver's settings were put in place
            val applied = Profiles.state.collectAsState().value.applied
            var reserve by remember { mutableStateOf(15) }
            var kw by remember { mutableStateOf(50) }
            var stop by remember { mutableStateOf(10) }
            LaunchedEffect(applied) {
                val (r, k, s) = withContext(Dispatchers.IO) { RoutePrefs(context).let { Triple(it.reservePct, it.minChargerKw, it.stopMinPct) } }
                reserve = r; kw = k; stop = s
            }
            fun save(block: (RoutePrefs) -> Unit) = Thread { block(RoutePrefs(context)) }.start()
            if (o == StockFirst.RESERVE) Option(o, "Battery left at the end of a trip") {
                val all = RouteSettingsText.RESERVE
                StockStepper("$reserve%", canLess = reserve > all.first(), canMore = reserve < all.last()) { up -> reserve = stockStep(all, reserve, up); val v = reserve; save { it.reservePct = v } }
            } else if (o == StockFirst.STOPS) Option(o, "Battery left when you get to a charger") {
                val all = RouteSettingsText.STOP_MIN
                StockStepper("$stop%", canLess = stop > all.first(), canMore = stop < all.last()) { up -> stop = stockStep(all, stop, up); val v = stop; save { it.stopMinPct = v } }
            } else Option(o, "The slowest charger a trip may use") {
                val all = RouteSettingsText.MIN_KW
                DropButton(o.title, all.map { "$it kW+" }, all.indexOf(kw).takeIf { it >= 0 }) { i -> kw = all[i]; save { it.minChargerKw = all[i] } }
            }
        }
        StockFirst.PRICE -> {
            val price by TripLog.pricePerKwh.collectAsState()
            Option(o, PRICE_LINE) { PriceField(price) }
        }
        StockFirst.ROAD -> {
            val on by RoadCardPref.flow(context).collectAsState()
            Switch(o, "The lanes and cars around you, on the home page", on) { RoadCardPref.set(context, it) }
        }
        StockFirst.HISTORY -> {
            val trips by TripLog.trips.collectAsState()
            val charges by TripLog.charges.collectAsState()
            Opens(o, if (trips.isEmpty() && charges.isEmpty()) "Trips and charges are kept here by themselves" else "${trips.size} trips and ${charges.size} charges, kept in the car", "Open") {
                openStockExtra(context, StockMore.TRIPS, Tab.SETTINGS, openTab)
            }
        }

        // ---- Audio
        StockFirst.FROM -> {
            val from by BluetoothAudio.source.collectAsState()
            Option(o, "The apps on this screen, or your phone") {
                StockChoices(listOf("Apps", "Bluetooth"), setOf(if (from == BluetoothAudio.Source.BLUETOOTH) 1 else 0), icons = listOf(Sign.Line(NovaIcon.APPS), Sign.Line(NovaIcon.BLUETOOTH))) {
                    BluetoothAudio.select(context, if (it == 1) BluetoothAudio.Source.BLUETOOTH else BluetoothAudio.Source.APPS)
                }
            }
        }
        StockFirst.COVER -> {
            var on by remember { mutableStateOf(ArtLookup.load(context)) }
            Switch(o, "Finds a song's picture; artist and title go to Apple", on) { on = it; ArtLookup.setEnabled(context, it) }
        }
        StockFirst.KARAOKE -> {
            val on by Karaoke.flow(context).collectAsState()
            Switch(o, "The words of the song in place of its cover", on) { Karaoke.set(context, it) }
        }
        StockFirst.PAUSE -> {
            var on by remember { mutableStateOf(VoiceEngine.pauseMedia(context)) }
            Switch(o, "Stops for a voice command, then carries on", on) { on = it; VoiceEngine.setPauseMedia(context, it) }
        }
        StockFirst.KEYS -> {
            var on by rememberCarButtonsOn()
            Switch(o, "Volume, temperature, fan, Home and the scroll wheel", on) { on = it; CarButtonsRunner.setEnabled(context, it) }
        }
        StockFirst.AUTOKIT -> {
            var on by remember { mutableStateOf(ProjectionKeys.enabled(context)) }
            Switch(o, "The car's keys work while AutoKit is in front", on) { on = it; ProjectionKeys.setEnabled(context, it) }
        }
        StockFirst.SOUND -> Opens(o, "Equalizer, and where it plays", "Open", more)
        StockFirst.PLAYING -> {
            val allowed by Media.allowed.collectAsState()
            Opens(o, if (allowed) "Driftwood can see the song and its keys" else "Needs Android's notification access", if (allowed) "Open Media" else "Allow") {
                if (allowed) openTab(Tab.MEDIA) else Media.askForAccess(context)
            }
        }

        // ---- Connectivity
        StockFirst.WIFI -> {
            var now by remember { mutableStateOf<String?>(null) }
            WhileShown {
                while (true) {
                    now = withContext(Dispatchers.IO) { runCatching { if (!Wifi.available(context) || !Wifi.isOn(context)) Wifi.offWords(Wifi.hotspotOn(context)) else org.oceanlive.nova.icc.WayOnline.words(Wifi.current(context), org.oceanlive.nova.icc.WayOnline.throughCar(context), "Not connected") { "Connected to $it" } }.getOrNull() }
                    delay(4_000)
                }
            }
            Opens(o, now ?: "Your phone's hotspot, or the network at home", "Open", more)
        }
        StockFirst.BLUETOOTH -> {
            LaunchedEffect(Unit) { BtDevices.start(context) }
            val phones by BtDevices.paired.collectAsState()
            Opens(o, phones.firstOrNull { it.audio }?.let { "${it.name} plays in the car" } ?: if (phones.isEmpty()) "Your phone, for music" else "${phones.size} paired, none connected", "Choose phone") {
                BluetoothAudio.select(context, BluetoothAudio.Source.BLUETOOTH); openTab(Tab.MEDIA)
            }
        }
        StockFirst.PHONE_TRIPS -> {
            LaunchedEffect(Unit) { withContext(Dispatchers.IO) { Copilot.load(context) } }
            val signedIn = Copilot.status.collectAsState().value.signedIn
            var on by remember { mutableStateOf(PhoneTripPoll.enabled(context)) }
            if (!signedIn) Opens(o, "Sign in, then a trip you send starts by itself", "Sign in", more)
            else Switch(o, "A trip you send starts by itself", on) { on = it; PhoneTripPoll.setEnabled(context, it) }
        }
        StockFirst.COASTPLAY -> {
            val there = rememberCoastPlay()
            val here = rememberHere()
            val power = rememberCoastPlayOff()
            val status by Hub.updateStatus.collectAsState()
            // its beta track is chosen in CoastPlay itself now: said until it is updated from here (CoastPlayInstall.hadBeta)
            var moved by remember { mutableStateOf(CoastPlayInstall.hadBeta(context)) }
            // what it answered to "Update now" stands here, beside the button
            val line = if (power.off) "Off: it neither shows nor starts" else if (moved) COASTPLAY_BETA_MOVED else StockVersion.coastPlay(status) ?: if (there == null) "CarPlay and Android Auto, not installed yet" else "CarPlay and Android Auto"
            Option(o, line, live = isDownload(status)) {
                StockPills {
                    if (power.off) { StockButton("Turn on", enabled = !power.busy) { power.set(false) }; return@StockPills }
                    if (there != null) StockButton("Open") { CoastPlayKey.tap(context, there, here) }
                    if (!LocalHardware.current) StockButton(if (there == null) "Install" else "Update now", filled = there == null) {
                        moved = false; AppUpdates.installCoastPlayNow(context); toast("Looking for the newest CoastPlay…")
                    }
                    if (there != null && power.offered) StockButton("Turn off", filled = false, enabled = !power.busy) { power.set(true) }
                }
            }
        }
        StockFirst.ABRP -> {
            var on by remember { mutableStateOf(AbrpLink.enabled(context)) }
            // its codes are typed in the section; without them there is nothing to switch on
            val ready = remember(on) { AbrpLink.token(context).isNotBlank() }
            if (!ready) Opens(o, "Battery and speed for A Better Routeplanner", "Set up", more)
            else Switch(o, "Battery and speed for A Better Routeplanner", on) { on = it; AbrpLink.save(context, it, AbrpLink.token(context), AbrpLink.apiKey(context)) }
        }
        StockFirst.SEND -> Opens(o, "Sends a file from your phone to this screen", "Open") { SendToCarActivity.open(context) }

        // ---- Display
        StockFirst.THEME -> { ThemePicker(page = true); FontSetting(page = true); MyColorsSetting(page = true); GalaxySettings(page = true); HolidaySetting(page = true); AndroidSettingsRow(page = true) }
        StockFirst.DAY_NIGHT -> StockDayNight(page = true)
        StockFirst.LANGUAGE -> Option(o, "The words on Driftwood's screens") { LanguageButton() }
        StockFirst.ROOF -> {
            val glass by CarPaint.glass(context).collectAsState()
            Option(o, "The roof your car has") { StockChoices(listOf("BigSky", "SolarSky"), setOf(if (glass) 0 else 1)) { CarPaint.setGlass(context, it == 0) } }
        }
        StockFirst.BRIGHTNESS -> {
            val s by org.oceanlive.nova.icc.ScreenLightRunner.shown.collectAsState()
            StockSettingAs(o.title, o.title, AutoBrightnessText.line(s),
                page = true, under = { BrightnessAccess(s); DriverDisplayFollows() }) {
                StockSwitch(s.on, { org.oceanlive.nova.icc.ScreenLightRunner.setOn(context, it) },
                    Modifier.semantics { contentDescription = o.title })
            }
        }
        StockFirst.LAYOUT -> {
            val list by StockSettingsLayout.flow(context).collectAsState()
            Option(o, "Nine pages, or all in one list to scroll") {
                StockChoices(listOf("Pages", "One list"), setOf(if (list) 1 else 0)) { StockSettingsLayout.set(context, it == 1) }
            }
        }
        StockFirst.DIRECTIONS -> {
            LaunchedEffect(Unit) { IccClusterNav.init(context) }
            var on by remember { mutableStateOf(Prefs(context).iccClusterNav) }
            Switch(o, "Your next turn behind the wheel", on) { on = it; IccClusterNav.setEnabled(context, it) }
        }
        StockFirst.SCREEN -> {
            var mode by remember { mutableStateOf(ScreenAtStartRunner.mode(context)) }
            val modes = ScreenAtStart.Mode.entries
            Option(o, "Which way it stands") { DropButton(o.title, modes.map { it.label }, mode.ordinal) { mode = modes[it]; ScreenAtStartRunner.setMode(context, modes[it]) } }
        }
        StockFirst.SLEEP -> ScreenSleepControl(page = true)
        StockFirst.STRIP -> {
            // the same choice as quick settings' "Climate bar" tile, by the same rules (icc/ClimateBar.kt)
            val choice by ClimateOverlay.choice(context).collectAsState()
            val launcher by ClimateOverlay.launcher.collectAsState()
            val up by ClimateOverlay.shown.collectAsState()
            val safe by org.oceanlive.nova.SafeStart.pausedFlow.collectAsState()
            var taps by remember { mutableIntStateOf(0) }
            // read afresh, as the tile does: it can have been hidden since, or an early read may have failed
            val preview = LocalInspectionMode.current
            LaunchedEffect(Unit) { if (!preview) ClimateOverlay.refreshLauncher(context) }
            val shown = remember(choice, launcher, up, safe, taps) { ClimateOverlay.decision(context).shown }
            Option(o, "Driftwood's looks like the car's own. Slide it sideways for more") {
                StockChoices(listOf("Driftwood", "Fisker"), StockStrip.lit(shown), icons = listOf(Sign.Driftwood, Sign.Line(NovaIcon.CAR))) { i -> ClimateOverlay.pick(context, fisker = i == 1)?.let { toast(it) }; taps++ }
            }
        }
        StockFirst.ADJUST_PAGE -> {
            var enabled by remember { mutableStateOf(ClimateOverlay.adjustPageEnabled(context)) }
            Switch(o, "Add a third page with touch controls for temperature, fan and volume", enabled) {
                ClimateOverlay.setAdjustPageEnabled(context, it)
                enabled = it
            }
        }
        StockFirst.AMBIENT -> {
            var s by remember { mutableStateOf(AmbientLightRunner.load(context)) }
            Switch(o, "The coloured light in the cabin", s.on) { s = s.copy(on = it); AmbientLightRunner.save(context, s) }
        }
        StockFirst.PAGES -> Opens(o, "Hide what you don't use", "Open", more)
        StockFirst.SHORTCUTS -> Opens(o, "Up to four of your own, on Home behind More", "Open", more)

        // ---- Profile
        StockFirst.DRIVER -> {
            val s by Profiles.state.collectAsState()
            Option(o, null) {
                val who = s.profiles + Profile.guest(stock = true)
                if (who.size > 1) DropButton(o.title, who.map { if (it.isGuest) Lang.t(it.name) else it.name }, who.indexOfFirst { it.id == s.active }.takeIf { it >= 0 }) { Profiles.choose(context, who[it].id) }
                else StockButton(s.current?.name ?: "Choose") { Profiles.showPicker() }
            }
        }
        StockFirst.ASK -> {
            val s by Profiles.state.collectAsState()
            Switch(o, "When the car starts", s.askAtStart) { Profiles.setAskAtStart(it) }
        }
        StockFirst.PICTURE -> {
            val p = Profiles.state.collectAsState().value.driver
            val line = "Letters, an icon or an emoji, in your color"
            if (p == null) Opens(o, line, "Choose") { Profiles.showPicker() } else StockYourPicture(p, line)
        }
        StockFirst.ADD -> Opens(o, "Own theme, places and settings", "Add", more)
        StockFirst.MY_CLIMATE -> MyClimate(onAll = { StockClimateAsk.drivers = true; openTab(Tab.CLIMATE) }) { line, buttons -> Option(o, line) { StockPills { buttons() } } }
        StockFirst.PLACES -> {
            val n by produceState<Int?>(null) { value = withContext(Dispatchers.IO) { runCatching { RoutePrefs(context).favourites.size }.getOrNull() } }
            Opens(o, if ((n ?: 0) == 0) "None yet: tap the star beside a place" else "$n saved", "Open") { openTab(Tab.ROUTE) }
        }
        StockFirst.ACCOUNT -> {
            LaunchedEffect(Unit) { withContext(Dispatchers.IO) { Copilot.load(context) } }
            val s = Copilot.status.collectAsState().value
            // (whose account it is, is nothing for a guest)
            val guest = Profiles.state.collectAsState().value.active == Profile.GUEST
            if (!guest) Opens(o, if (s.signedIn) "Signed in as ${s.email ?: "you"}" else "For maps, trips from your phone and the copilot", if (s.signedIn) "Open" else "Sign in", more)
        }

        // ---- Voice Assistant
        StockFirst.COMMANDS -> Switch(o, "Tap the microphone and talk", VoicePrefs.enabled(context)) { VoicePrefs.setEnabled(context, it) }
        StockFirst.WAKE -> {
            var on by remember { mutableStateOf(WakeListener.enabled(context)) }
            Switch(o, "Start by saying it, no tap needed", on) { on = it; WakeListener.setEnabled(context, it) }
        }
        StockFirst.REPLIES -> {
            var on by remember { mutableStateOf(VoicePrefs.speakReplies(context)) }
            Switch(o, "Says the answer out loud", on) { on = it; VoicePrefs.setSpeakReplies(context, it) }
        }
        StockFirst.NATURAL -> {
            var on by remember { mutableStateOf(CloudVoice.enabled(context)) }
            Option(o, NATURAL_LINE) { NaturalVoiceButton(on) { on = it } }
        }
        StockFirst.COPILOT -> {
            LaunchedEffect(Unit) { withContext(Dispatchers.IO) { Copilot.load(context) } }
            val s = Copilot.status.collectAsState().value
            // what it sends is said on its own page, before it is switched on for the first time
            if (!s.enabled) Opens(o, "Answers your questions about the trip and the car", "Set up", more)
            else Switch(o, "Answers your questions about the trip and the car", true) { Copilot.setEnabled(context, it) }
        }
        StockFirst.MODEL -> {
            val ready by produceState<Boolean?>(null) { value = withContext(Dispatchers.IO) { runCatching { VoiceModel.isReady(context) }.getOrDefault(false) } }
            Opens(o, if (ready == true) "Installed. Your words are understood in the car" else "Needed for voice commands, downloaded once", if (ready == true) "Open" else "Download", more)
        }
        StockFirst.MICROPHONE -> Opens(o, "Checks it in a few seconds", "Test") { SettingsFocus.request("Voice", "test_mic") }
        StockFirst.SAY -> Option(o, "Every voice command, in words") {
            StockReadAll("Show all", VoiceCommands.help(climateByVoice()).joinToString("\n\n") { (group, said) -> group + "\n" + said.joinToString("  ·  ") { VoiceUiText.quote(it) } }, top = 0.dp)
        }

        // ---- Software
        StockFirst.VERSION -> StockVersionOption(o, more)
        StockFirst.AUTO_UPDATE -> {
            val prefs = remember { Prefs(context) }
            var on by remember { mutableStateOf(prefs.autoUpdate) }
            Switch(o, "Gets new versions for you, in Park", on) { on = it; prefs.autoUpdate = it }
        }
        StockFirst.BETA -> {
            val prefs = remember { Prefs(context) }
            var on by remember { mutableStateOf(prefs.channel == "beta") }
            StockSettingAs(o.title, o.title, "New things early, less tested", page = true, under = { LibraryIdRow(on) }) {
                StockSwitch(on, { on = it; prefs.channel = if (it) "beta" else "stable" }, Modifier.semantics { contentDescription = o.title })
            }
        }
        StockFirst.BRIDGE -> {
            val b = rememberBridge()
            Option(o, b.line, live = b.busy) { StockPills {
                StockButton(b.button, filled = b.look?.installed == 0L, enabled = !b.busy) { b.update() }
                if (b.canStart) StockButton("Start", enabled = !b.busy) { b.start() }
            } }
            PulseCompanionSwitch()
        }
        StockFirst.HELP -> Opens(o, "Every page and setting explained", "Open") { org.oceanlive.nova.voice.VoiceNav.open(Tab.SETTINGS, "help") }
        StockFirst.TOUR -> Opens(o, "The first steps again", "Start") { Tour.replay(context) }
        StockFirst.LAUNCHER -> Opens(o, "Hides Fisker's own home app, or brings it back", "Open", more)
        StockFirst.CHARGER_KEY -> Opens(o, "From Open Charge Map, free: which chargers work", "Open", more)
        StockFirst.DEVELOPER -> Opens(o, "Tools for testing", "Open", more)

        // ---- Vehicle and Service
        StockFirst.V12 -> {
            val on by V12AlertsSetting.flow(context).collectAsState()
            val s by Battery12VGuard.state.collectAsState()
            Switch(o, stockV12(s) + ". Tells you when it gets weak", on) { V12AlertsSetting.set(context, it) }
        }
        StockFirst.SEATS -> {
            var s by remember { mutableStateOf(AutoSeatHeatRunner.load(context)) }
            Switch(o, "Warms your seat when it is cold outside", s.on) { s = s.copy(on = it); AutoSeatHeatRunner.save(context, s) }
        }
        StockFirst.TIRES -> Opens(o, "Use this after filling your tires. In Park only", "Open", more)
        StockFirst.CAMPING -> Opens(o, "For a night in the car. In Park only", "Open", more)
        StockFirst.CAR_DATA -> {
            val now by CarSource.current.collectAsState()
            val all = rememberCarSources()
            Option(o, StockCarSource.line(all, now)) { DropButton(o.title, all.map { CarSource.choiceName(it) }, all.indexOf(now).takeIf { it >= 0 }) { CarSource.choose(context, all[it]) } }
        }
        StockFirst.AUTO_CLIMATE -> {
            var on by remember { mutableStateOf(ClimateAutoOnStart.enabled(context)) }
            Switch(o, "Presses AUTO on Fisker's climate page once, in Park", on) { on = it; ClimateAutoOnStart.setEnabled(context, it) }
        }
        StockFirst.CODES -> Opens(o, "What a code means", "Open", more)
        StockFirst.FISKER -> {
            val there by produceState(false) { value = withContext(Dispatchers.IO) { runCatching { BackButtonService.fiskerOpenable(context) }.getOrDefault(false) } }
            if (there) Opens(o, "Lights, doors and the rest", "Open") {
                if (!BackButtonService.showFisker() && !openFiskerApp(context)) toast("Fisker's app didn't open")
            }
        }
    }
}

/** Pure: which of the two names of the lower screen's climate bar is lit: none while Driftwood's strip is switched off, as only the display itself knows then. */
internal object StockStrip {
    fun lit(shown: ClimateBar.Shown): Set<Int> = when (shown) { ClimateBar.Shown.DRIFTWOOD -> setOf(0); ClimateBar.Shown.FISKER -> setOf(1); ClimateBar.Shown.OFF -> emptySet() }
}

/** Pure: the first option of Software: which Driftwood is installed, what the updater is doing, and what its button does. */
internal object StockVersion {
    enum class Does(val label: String) { CHECK("Check now"), INSTALL("Install"), NOTHING("Checking…") }

    /** "Driftwood 2.4.0", from the installed package's own version. */
    fun title(version: String): String = if (version.isBlank() || version == "?") "Driftwood" else "Driftwood $version"

    /** What the updater's status line says about CoastPlay: all of it, or what stands after Driftwood's own answer; null: nothing. */
    fun coastPlay(status: String): String? = status.removePrefix(NEWEST_APP).removePrefix(". ").takeIf { "CoastPlay" in it }

    private val AVAILABLE = Regex("""^Driftwood app (.+?) is available\. """)
    /** How the updater's lines about Driftwood itself, or a box's own parts, begin. */
    private val OURS = listOf("Driftwood app ", "Update check failed", "Couldn't check", "Checking", "Checked for updates", "Updates paused", "Download cancelled",
        "Downloading ", "Installing ", "Supervisor firmware ", "Video card firmware ", "nRF9151 ")

    /** Whether the updater's [status] line is about Driftwood: it also tells how the install of any other app went ("Firefox installed"). */
    private fun ours(status: String): Boolean = OURS.any { status.startsWith(it) } ||
        (status.startsWith("Android ") && !status.endsWith(" installed") && "didn't install: " !in status)

    /** The updater's own card for Driftwood ([job]) first, else its status line; null: that speaks of another app. */
    fun state(job: InstallJob?, status: String): String? = when (val p = job?.phase) {
        null, is InstallPhase.Done, is InstallPhase.Failed -> when {
            status.startsWith(NEWEST_APP) -> "Up to date"
            coastPlay(status) != null -> null
            status.contains("up to date", ignoreCase = true) -> "Up to date"
            status.startsWith("Checking", ignoreCase = true) -> "Checking"
            status.isBlank() || status == "Not checked yet" -> "Not checked yet"
            AVAILABLE.containsMatchIn(status) -> "${AVAILABLE.find(status)!!.groupValues[1]} is available. Switch on Automatic updates to get it"
            ours(status) -> stockLine(status, 70)
            else -> null
        }
        InstallPhase.ReadyToInstall, InstallPhase.WaitingForYou, is InstallPhase.WaitingForPark -> "A new version is ready to install"
        InstallPhase.Checking, InstallPhase.Queued -> "Checking"
        InstallPhase.Installing -> "Installing the new version"
        else -> if (p is InstallPhase.Downloading) "Downloading the new version" else "Getting the new version ready"
    }

    fun does(job: InstallJob?): Does = when (job?.phase) {
        InstallPhase.ReadyToInstall, InstallPhase.WaitingForYou, is InstallPhase.WaitingForPark -> Does.INSTALL
        InstallPhase.Checking, InstallPhase.Queued, InstallPhase.Verifying, InstallPhase.Installing, is InstallPhase.Downloading -> Does.NOTHING
        else -> Does.CHECK
    }

    /** "Build 55", or in a test build (the owner's, the testers') "Build 56, test build". */
    fun build(code: Long, test: Boolean): String? = (code % 1000).takeIf { it > 0 }?.let { "Build $it" + if (test) ", test build" else "" }

    /** The notes of [version] in whats_new.txt (a line with the version, then its lines); null: that version isn't in it. */
    fun notes(file: String, version: String): String? {
        val lines = file.lines()
        val at = lines.indexOfFirst { it.trim() == version }.takeIf { it >= 0 } ?: return null
        return lines.drop(at + 1).takeWhile { !VERSION.matches(it.trim()) }.joinToString("\n").trim().ifEmpty { null }
    }
    private val VERSION = Regex("""\d+\.\d+\.\d+""")
}

@Composable
private fun StockVersionOption(o: StockFirst, more: () -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    // without Nova's own hardware (the car's screen, an AI box) Driftwood looks for its updates itself (icc/AppUpdates.kt)
    val hardware = LocalHardware.current
    // calls into the system: once
    val version = remember { BuildConfigInfo.version(context) }
    val build = remember { StockVersion.build(BuildConfigInfo.versionCode(context), org.oceanlive.nova.OwnerPreview.enabled) }
    val status by Hub.updateStatus.collectAsState()
    val jobs by InstallCenter.jobs.collectAsState()
    val job = jobs.firstOrNull { it.id == "nova" }
    val does = StockVersion.does(job)
    // the screen's own software, so that nobody mixes the two up
    val screen = remember { listOfNotNull(android.os.Build.VERSION.RELEASE?.let { "Android $it" }, android.os.Build.DISPLAY?.takeIf { it.isNotBlank() && it.length <= 40 }).joinToString(", ") }
    val notes = rememberWhatsNew()
    StockSettingAs(o.title, StockVersion.title(version), listOfNotNull(StockVersion.state(job, status), build).joinToString("  ·  "), page = true, live = isDownload(status),
        under = { if (screen.isNotEmpty()) SettingStatus("The screen's own software: $screen") }) {
        StockPills {
            StockButton(does.label, filled = does != StockVersion.Does.NOTHING) {
                when {
                    // the same as Install on the updater's own card; one that waits for Park says so there
                    job?.phase == InstallPhase.ReadyToInstall && job.retry != null -> InstallCenter.retry(job.id)
                    does == StockVersion.Does.INSTALL -> more()
                    does == StockVersion.Does.NOTHING -> {}
                    !hardware -> AppUpdates.checkNow(context)
                    else -> toast("Driftwood checks for updates by itself on this box")
                }
            }
            notes?.let { StockReadAll("What's new", it, top = 0.dp) { WhatsNew.seen(context) } }
        }
    }
}

/** The sources of car data offered on this device; on a picture of the Ocean its own ones, though the PC has no Car API. */
@Composable
internal fun rememberCarSources(): List<Source> {
    val ocean = LocalInspectionMode.current && LocalPlatform.current == Platform.ICC && !LocalHardware.current
    val head = ocean || remember { HeadUnit.available() }
    return remember(head) { CarSource.choices(hardware = false, headUnit = head) }
}

/** Pure: the line over the choice of a source: what there is to choose here, and the one in use when it isn't among them. */
internal object StockCarSource {
    fun line(offered: List<Source>, now: Source): String {
        val all = if (Source.HEAD_UNIT in offered) "The car itself, an adapter, or both" else "An adapter in the car, or sample data to try it"
        return if (now in offered) all else "Now ${CarSource.choiceName(now)}. " + all
    }
}

/** Pure: "12.6 V, healthy" as the guard reads it (car/Battery12VGuard.kt). */
internal fun stockV12(s: org.oceanlive.nova.car.V12UiState): String {
    val volts = s.verdict.restingV ?: s.lastVolts ?: return "No reading yet"
    val grade = when (s.verdict.health) {
        org.oceanlive.nova.car.V12Health.Unknown -> null
        else -> org.oceanlive.nova.car.V12Grade.label(s.verdict.health).lowercase()
    }
    return "%.1f V".format(java.util.Locale.US, volts) + (grade?.let { ", $it" } ?: "")
}

/** "My climate" asked for from Settings: the climate page opens on the drivers' saved climates, once. */
internal object StockClimateAsk {
    @Volatile var drivers = false
    fun take(): Boolean = drivers.also { drivers = false }
}
