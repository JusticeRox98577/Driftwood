package org.oceanlive.nova.ui

import org.oceanlive.nova.cluster.Telltale

/** What this Driftwood offers, for the settings search: the same facts Settings draws its sections by. */
data class SettingsHere(
    val hardware: Boolean, val icc: Boolean, val tabs: Collection<Tab>,
    /** A second display is there, or the demo car runs (SettingsSections.shown). */
    val display: Boolean,
    /** Developer options are on. */
    val dev: Boolean,
    val box: Boolean = false, val obd: Boolean = false, val coastPlay: Boolean = false,
    /** Beta updates are on; more than one second display; the Driftwood product chosen (Prefs.product). */
    val beta: Boolean = false, val displays: Boolean = false, val product: String = "",
)

/**
 * One thing the settings search can find: a section ([row] null) or a row in it. [about] is the text under it on the
 * page, [words] are other words for it.
 */
class SettingsEntry(val section: SettingsSection, val row: String?, val about: String, val words: String,
                    private val only: SettingsHere.() -> Boolean) {
    val title: String get() = row ?: section.title
    val dev: Boolean get() = section.category == SettingsCategory.DEVELOPER
    /** Where it is, for a result: its page, then its section ("Climate and comfort › Camping mode"). */
    val place: String get() = listOfNotNull(section.category.title, section.outer?.title, section.title.takeIf { row != null }).joinToString(" › ")

    /** Pure: this car, screen and build have it (Developer options' own only while those are on). */
    fun offered(here: SettingsHere): Boolean =
        (!dev || (here.icc && here.dev)) && SettingsSections.shown(section, here.hardware, here.icc, here.tabs, here.display) && here.only()

    internal val titleTokens by lazy { SettingsSearch.tokens(title) }
    internal val placeTokens by lazy { SettingsSearch.tokens(listOfNotNull(section.outer?.title, section.title).joinToString(" ")) }
    internal val wordTokens by lazy { SettingsSearch.tokens(words) }
    internal val aboutTokens by lazy { SettingsSearch.tokens(about) }
}

/**
 * Everything the settings search knows, in the order of the pages. A new section (Group) or row (RowTitle, settingsRow)
 * needs its line here: SettingsSearchTest reads the settings' sources and fails when one is missing or renamed.
 * Built on the first search only.
 */
object SettingsIndex {
    val entries: List<SettingsEntry> by lazy { build() }

    private class Rows(val section: SettingsSection, val only: SettingsHere.() -> Boolean, val out: MutableList<SettingsEntry>) {
        fun row(title: String, about: String = "", words: String = "", only: SettingsHere.() -> Boolean = { true }) {
            val ofSection = this.only
            out += SettingsEntry(section, title, about, words) { ofSection() && only() }
        }
    }

    private fun build(): List<SettingsEntry> = ArrayList<SettingsEntry>().apply {
        fun section(section: SettingsSection, about: String = "", words: String = "",
                    only: SettingsHere.() -> Boolean = { true }, rows: Rows.() -> Unit = {}) {
            add(SettingsEntry(section, null, about, words, only))
            Rows(section, only, this).rows()
        }

        // ---------------------------------------------------------------- Settings
        section(SettingsSection.DEMO, only = { hardware }) {
            row("Demo mode", "Sample car data on the screens, for trying Driftwood without Driftwood hardware.", "sample test")
        }
        section(SettingsSection.SCREEN, words = "display start boot", only = { hardware }) {
            row("Show Driftwood when the car starts", "Off: the factory screen stays until you choose Show Driftwood.", "boot autostart takeover")
        }
        section(SettingsSection.DRIFTWOOD_LINK, words = "serial connection", only = { hardware }) {
            row("Supervisor UART", words = "serial port baud reconnect")
        }
        section(SettingsSection.THIS_DRIFTWOOD, words = "product model harbor buoy", only = { hardware }) {
            row("Phones (remote commands from the Driftwood Harbor inside)", words = "pairing remote unpair", only = { org.oceanlive.nova.update.NrfLine.of(product) != null })
            row("Pair a phone", words = "pairing qr code unpair", only = { org.oceanlive.nova.update.NrfLine.of(product) != null })
        }
        section(SettingsSection.CAR_DATA, words = "source obd bluetooth demo sample head unit") {}
        section(SettingsSection.ADAPTER, words = "obd bluetooth vlinker obdlink dongle", only = { !hardware && obd }) {
            row("Choose an adapter", "Bluetooth LE adapters such as vLinker MC+ or OBDLink CX work.", "obd pair find connect")
            row("Find modules (read-only)", words = "ecu control units scan")
            row("Survey values", "Reads every value in these ranges from the chosen modules so more of the car can be shown.", "did report ecu")
        }
        section(SettingsSection.OBD_BATTERY, words = "pack size capacity kwh obd", only = { !hardware && obd })
        section(SettingsSection.FAULT_CODES, "Type a fault code you saw (in Ocean Live, on the car's screen or on a service report) to see what it means, " +
            "likely causes and what to do.", "dtc error trouble obd codes lookup")
        section(SettingsSection.DRIVER_DISPLAY, words = "instrument cluster dashboard speedometer gauges") {
            row("Show Driftwood on driver display", words = "cluster instrument on off", only = { !icc })
            row("Which screen is the driver display", words = "cluster second display output", only = { !icc && displays })
            row("Turn-by-turn", "The next turn from Google Maps or Waze shows while they navigate.", "navigation directions notification access", only = { !icc })
            row("Warning lights", "Lights you switch off here stay off on the driver display. Safety lights can't be switched off.",
                "telltales indicators icons", only = { !icc })
            for (t in Telltale.entries) row(t.label, words = "warning light", only = { !icc })
            row("Directions on the car's driver display", words = "navigation turns arrows cluster", only = { icc })
            row("Google Maps and Waze", "While they guide, Driftwood's voice stays quiet.", "navigation notification access", only = { icc })
            row("Car test: turn codes", words = "u-turn roundabout exit arrows", only = { icc && dev })
        }
        section(SettingsSection.DRIVING, words = "drive overlay lock park gear") {
            row("Keep Driftwood on screen in Drive", "The car blocks apps that aren't Fisker's once it leaves Park. With this on, Driftwood comes back over that lock " +
                "(needs the Driftwood back button turned on in Android's Accessibility settings).", "overlay driving blocked")
            row("Allow Fisker's updater while driving", "For the vehicle-data bridge, which runs inside Fisker's updater app: lets you open it from the app menu outside Park.", "ota bridge")
            row("Keep Driftwood on top in every gear", "Driftwood floats over the car's screen in Park too, so changing gear never flashes Fisker's screen.", "overlay always park reverse")
            row("Open Driftwood instead of Fisker's home", "When the car starts or Fisker's home comes up by itself, Driftwood opens.", "launcher default home start")
            row("Free memory when Driftwood starts", "Once per car start, in Park: closes the background processes of apps you installed (never Fisker's or the car's own), " +
                "so Driftwood and your apps run smoother.", "ram slow speed clean")
            row("Open FiPilot's speed warning on start", "When the car starts, Driftwood opens Fisker's Settings, Driving Assistance, FiPilot at Speed Limit Assistance, " +
                "so you can switch the speed warning off for this drive with one tap.", "speeding chime beep limit isa")
            row("Set climate to Auto at start", "Once per car start, in Park: Driftwood opens Fisker's climate screen for a few seconds and presses AUTO if it is off, " +
                "then brings back what you had.", "ac air conditioning hvac")
            row("Driftwood climate strip", "Driftwood's own climate strip on the climate display: swipe it for its pages (Climate, Heat, Air).", "bar temperature fan bottom screen")
        }
        section(SettingsSection.START_WITH_CAR, "Apps that start when the car starts, top first", "autostart auto start boot launch apps") {
            row("Run now (in Park)", words = "start apps test")
        }
        section(SettingsSection.BACKGROUND_APPS, words = "kill recent memory ram") {
            row("Close apps left in the background", "An app you leave is closed once it has stayed in the background for the time below; switch back in time and it stays open.", "kill memory")
            row("Close after", words = "minutes delay time")
            row("Keep apps that are playing or navigating", "Music or video playing, navigation or another ongoing notification, or a phone call: the app stays open.", "music call")
            row("Never close these apps", words = "exceptions add app")
        }
        section(SettingsSection.HEATED_SEATS, "Once per car start, when it's cold outside, Driftwood turns the seat heating on for you.", "seat heater heating warm winter") {
            row("Turn on below", words = "temperature cold degrees")
            row("Driver seat", words = "heating level")
            row("Passenger seat", words = "heating level occupied")
            row("Also heat the steering wheel", "Only when the car reads it as off.", "warm heated")
            row("Step down", "Like Tesla: your level for 10 minutes, then 2, then 1 after 20 minutes, off after 30 (the wheel too).", "level timer minutes")
        }
        section(SettingsSection.CAMPING, "For resting or sleeping in your parked car", "camp sleep nap overnight tent keep climate on") {
            row("Turn off at battery", words = "minimum percent charge limit")
            row("Turn off after", words = "hours timer")
            row("Keep the car on", words = "workshop mode", only = { org.oceanlive.nova.icc.CampingMode.canKeepOn })
            row("Screen off", "The centre screen goes black at its lowest backlight. Touch it to wake it for 30 seconds.", "dark night backlight")
            row("Quiet", words = "mute voice music chimes sound silent")
            row("Lights off", "Ambient lighting off and the interior lamps on their shortest timer.", "ambient interior lamps dark")
            row("Keep fresh air", "Checks the air setting every few seconds and asks for outside air if the car recirculates.", "recirculation ventilation")
            row("Dry mode", "Runs the A/C against fogged windows.", "fog humidity dehumidify windshield")
            row("Read the agreement again", words = "terms")
        }
        section(SettingsSection.CAR_BUTTONS, words = "steering wheel keys volume knob hardware physical shortcut") {
            row("Use the car's buttons", "The volume roller and the steering-wheel scroll wheel (keys), and temperature, fan and Home under the climate display.", "knob")
            row("Keys over other apps", words = "accessibility service spotify steering wheel")
            row("Keys over AutoKit", "The car sends its keys to the app in front, so over AutoKit they never reached Driftwood.", "dongle steering wheel")
            row("Press a button", "Learn mode: press any button in the car and give it an action here.", "assign map customize")
            row("Keys", words = "actions assign steering wheel media next previous")
            row("Buttons", words = "actions assign rocker flip temperature fan volume")
            row("Back to the defaults", words = "reset restore")
            row("Button lights", "The backlight of the floating buttons.", "brightness backlight")
            row("Ambient lighting", "Fisker's launcher used to switch the ambient lighting on; Driftwood does now.", "cabin interior lamps brightness")
            row("Screen at start", "The car turns the centre screen back toward portrait when it starts.", "orientation landscape rotate turn revolve")
        }
        section(SettingsSection.FISKER_LAUNCHER, "Hides Fisker's own home app for this profile, so only Driftwood is left, or brings it back.", "home app remove disable restore original")
        section(SettingsSection.CHARGING, words = "charge ac amps plug") {
            row("Charge rate", words = "amps current speed 8 a 16 a 32 a")
            row("Charge limit", words = "percent soc maximum target")
            row("Charging now", words = "start stop")
        }
        section(SettingsSection.TIRES, words = "tyres wheels") {
            row("Calibration", words = "tpms tire tyre pressure")
            row("Reset tire pressures", words = "tpms tyre calibrate")
        }
        section(SettingsSection.ABRP, "Sends the car's battery %, range, speed, power, charging, odometer and temperatures to A Better Routeplanner (Iternio) while this is on",
            "a better route planner telemetry") {
            row("Your ABRP token", words = "code a better route planner generic")
            row("Iternio API key (from Ocean Live)", words = "code")
            row("Send live data", words = "telemetry on off share")
            row("Send the position too", "Where the car is, so ABRP can follow the trip.", "location gps privacy")
        }
        section(SettingsSection.PROFILES, "Each driver's look and dock, floating buttons, map day/night, units, places, route planner settings and media source.", "users accounts family rename link delete") {
            row("Add a driver", words = "new user person")
            row("Don't ask at start", "Driftwood carries on with the last driver when it starts or the car wakes.", "who's driving question")
        }
        section(SettingsSection.THEME, "The whole look: background, cards, corners, dock, fonts and colours.", "colors appearance style skin dark light night wallpaper") {
            row("Galaxy theme", "Deep space, drifting stars and glowing energy accents.", "may 4 stars space")
        }
        section(SettingsSection.MOTION, words = "animation performance slow") {
            row("Moving background and animations", "Off keeps Driftwood fastest on this car: the background, wheels, equalizer and art stay still.", "slow smooth lag")
        }
        section(SettingsSection.ROAD_VIEW, words = "adas driver assist lanes radar") {
            row("Road view card on Home (Beta)", "What driver assist sees around the car: lanes, other cars and their brake lights, drawn calmly.", "adas radar camera")
            row("Floating mini radar (owner preview)", "A small Road view over other apps", "adas", only = { org.oceanlive.nova.OwnerPreview.enabled })
        }
        section(SettingsSection.QUICK_SETTINGS, words = "control center shade panel pull down") {
            row("Swipe down for quick settings", "Pull down from the very top of the screen for Wi-Fi, Bluetooth, brightness, volume, day or night and more.", "gesture control center")
            row("Over other apps", "The same swipe over maps, music and other apps, through Driftwood's buttons service (Accessibility).", "swipe gesture", only = { icc })
            row("Show notifications", "The latest notifications under the buttons, with the notification access Driftwood already has.", "messages alerts")
        }
        section(SettingsSection.MEDIA, words = "music songs audio player") {
            row("Look up cover art online", "For songs without a picture (Bluetooth sends none): their artist and title are sent to Apple's public music search.", "album artwork itunes music")
        }
        section(SettingsSection.CAR_SCREEN, "Shows this box on the Ocean's screen, with Driftwood there too, over the same Wi-Fi (your phone's hotspot or home Wi-Fi).",
            "cast mirror link touch stream", only = { box }) {
            row("Open Accessibility", words = "touch taps link")
        }
        section(SettingsSection.WIFI, "Use your phone's hotspot or home Wi-Fi, for video and downloads without the car's own data.", "wireless network internet hotspot password wlan") {
            row("Android's Wi-Fi settings", words = "wireless network system")
        }
        section(SettingsSection.DRIVING_SIDE, "Which side the steering wheel is on. The dock, the floating buttons and the climate controls move to the driver's side.",
            "left right hand rhd lhd uk") {
            row("Reset floating buttons position", "Drag any floating button to move them all; they snap to the nearest spot on the left or right edge.",
                "home back bubble move", only = { icc })
        }
        section(SettingsSection.DOCK_POSITION, "Move the menu bar up or down until it sits just above the climate buttons.", "height menu bar bottom")
        section(SettingsSection.DOCK_TABS, words = "menu bar pages hide show order " + Tab.entries.joinToString(" ") { it.label }) {
            row("Show all pages", words = "tabs unhide reset")
        }
        section(SettingsSection.DOCK_SHORTCUTS, "Shortcuts: the ones you choose here.", "buttons strip defrost camera surround view") {
            row("Climate strip on the dock too", "Climate, AUTO, defrost and these shortcuts at the foot of the dock.", "bar")
        }
        section(SettingsSection.BATTERY_12V, words = "12v low voltage") {
            row("12 V battery alerts", "A message and a highlighted card on Home when the 12 V battery's grade gets worse.", "12v warning low voltage notification")
        }
        section(SettingsSection.TRIPS, "Driftwood records trips and charging sessions by itself (Battery, History).", "log history journeys drives") {
            row("Price per kWh", words = "cost electricity money tariff currency")
            row("Share trips, routes, charges and 12V history with CoastPlay/CoastPilot", "CoastPlay reads the trips, charges and 12 V readings Driftwood has kept so far and every new one",
                "phone privacy", only = { coastPlay })
            row("Clear history", words = "delete erase trips charges")
        }
        section(SettingsSection.CHARGERS, "Optional: with a free Open Charge Map API key, the Charge tab also shows which chargers are working.", "charging stations map ocm") {
            row("Open Charge Map key", words = "ocm api code charging stations")
        }
        section(SettingsSection.VOICE, words = "speech assistant commands talk") {
            row("Voice commands", words = "speech assistant talk speak")
            row("Voice model", words = "download english speech vosk language")
            row("Microphone", words = "mic mute permission")
            row("Test microphone", words = "mic check test all")
            row("While listening", words = "mic music")
            row("Speak replies", "Say the answer aloud too. The answer is always on screen.", "tts talk aloud")
            row("Pause music while listening", "The car's microphone hears the speakers, so music makes commands harder to catch.", "mute duck")
            row("Driftwood's voice", words = "tts speech speaker")
            row("Natural voice (online)", words = "tts ai speaker cloud")
            row("Hey Nova", words = "wake word hands free")
            row("Listen for \"Hey Nova\"", words = "wake word hands free always")
            row("What can I say", words = "commands list examples phrases help")
        }
        section(SettingsSection.COPILOT, words = "ai assistant chat ocean live account sign in login email") {
            row("Use the copilot", "Questions that aren't voice commands go to the copilot.", "ai assistant chat")
            row("Trips from your phone", words = "sync account")
        }
        section(SettingsSection.MAP, "Auto shows the light map by day and the dark map at night", "navigate navigation tomtom") {
            row("Map colours", words = "colors day night dark light auto")
        }
        section(SettingsSection.ROUTE_PLANNER, "Driftwood learns this car's consumption from your own drives (speed, temperature, wind, hills) and predicts the charge you'll arrive with.",
            "navigation navigate charging stops") {
            row("Arrive with at least", words = "arrival reserve percent battery")
            row("Reach each charging stop with", words = "minimum percent battery reserve")
            row("Chargers to plan with", words = "kw power fast minimum")
            row("Plan for consumption", words = "careful average cautious efficiency")
            row("Units", words = "miles kilometres km mi metric imperial distance")
        }
        section(SettingsSection.UPDATES, words = "version upgrade software firmware") {
            row("Install updates by themselves", "Firmware and the Driftwood app install in Park", "automatic auto update")
            row("Install CoastPlay", "CarPlay and Android Auto, as a separate app next to Driftwood.", "carplay apple iphone android auto", only = { !hardware })
            row("Beta updates (earlier, less tested)", words = "channel preview early test")
            row("Library ID", "Testing new things for Ocean Live? Send them this ID and this car gets the test builds.", "tester beta",
                only = { beta && !hardware && !org.oceanlive.nova.BuildConfig.NOVA_ICC_TEST })
            row("Check for updates now", words = "version upgrade refresh", only = { !hardware })
        }
        section(SettingsSection.ABOUT, "Driftwood is the new name of Nova, the car-screen launcher from Ocean Live.", "version build licence license credits fonts") {
            row("Show the tour again", words = "tutorial welcome guide introduction", only = { icc })
            row("Drive check (Driftwood and CoastPlay while driving)", words = "carplay test overlay", only = { icc })
            row("Developer options", "ADB tools, car checks, tests and uploads.", "debug advanced", only = { icc })
        }
        section(SettingsSection.DASHCAM, words = "camera recording video", only = { icc && dev }) {
            row("Record", words = "dashcam on off camera video")
            row("Record to", words = "dashcam usb stick storage")
            row("Clip length", words = "dashcam minutes")
            row("Space for the loop", words = "dashcam storage gb size")
            row("Camera", words = "dashcam")
        }
        section(SettingsSection.DEVELOPER_TOOLS, "ADB tools, car checks, tests and uploads.", "debug advanced", only = { icc && dev }) {
            row("Open developer tools", words = "adb debug")
            row("This is the owner's car", "Never offer the move to the public Driftwood on this car.", only = { org.oceanlive.nova.BuildConfig.NOVA_ICC_TEST })
        }

        // ---------------------------------------------------------------- Developer tools
        section(SettingsSection.REMOTE_DIAGNOSTICS, words = "support help upload") {
            row("Let Ocean Live run checks on this car remotely", "Driftwood asks hardware.oceanlive.org for a command every 20 s, runs it through this car's ADB and sends back the output.", "support adb")
            row("Let it change car settings, too", "Off: it can't change the car's own settings (climate, lights and the like)", "support remote")
        }
        section(SettingsSection.ADB_TO_COMPUTER, "Driftwood connects out to your computer and joins it to this car's ADB, so adb on the computer reaches the car directly.", "debug bridge pc laptop")
        section(SettingsSection.ADB, words = "debug shell") {
            row("Give Driftwood extra permissions", "Reading the system log, dumping services, changing secure settings", "grant access")
            row("Car data dump (uploads)", "What the car service and the log show about the car, uploaded to hardware.oceanlive.org for you.", "log report")
            row("Display check (uploads)", words = "screens cluster")
            row("Screen test", "Puts a big \"DISPLAY 1\" (blue) and \"DISPLAY 2\" (green) on the extra screens for 20 s.", "displays")
        }
        section(SettingsSection.CAR_CONTROLS, "Through Fisker's own Alexa car controls", "climate lock window") {
            row("Check what Fisker did (uploads)", words = "alexa log")
        }
        section(SettingsSection.CLIMATE_CHECK, "With Fisker's climate buttons on screen, uploads how they're built", "ac hvac") {
            row("Climate check (uploads)")
            row("Climate apps check (uploads)")
            row("Record climate touches (uploads)", words = "taps screen")
            row("Listen to climate buttons (uploads)", words = "physical temperature fan")
            row("Fisker car controls check (uploads)")
            row("Listen to cruise (uploads)", "Adaptive cruise: start this, then use the cruise as normal for 40 s (on, set, + and -, gap, cancel).", "acc")
            row("Blocked features check (uploads)", words = "locked")
        }
        section(SettingsSection.MEDIA_SOURCES, "Uploads what the car's media service offers (Bluetooth, USB) and the media sessions, to set up Bluetooth audio.", "music") {
            row("Media sources check (uploads)")
        }
        section(SettingsSection.HOME_SCREEN, "Which app the car's Home goes to and starts on.", "launcher default") {
            row("Make Driftwood the home screen", words = "launcher default")
        }
        section(SettingsSection.STREAM_TEST, "Shows video from a computer running tools/stream-test/stream_server.py (port 80) and times each tap to the changed picture.", "latency") {
            row("Start stream test")
        }
        section(SettingsSection.NEWER_ANDROID, "Read-only: the kernel, partitions, A/B slots, vendor interfaces and HALs, uploaded so we can judge a newer Android.", "version treble") {
            row("Newer Android check (uploads)")
        }
        section(SettingsSection.APP_CRASHES, "After an app crashes, this uploads why: the crash log, the WebView and Google services versions, and memory.", "crash bug report log") {
            row("Crash report (uploads)", words = "bug log")
        }
        section(SettingsSection.MEMORY, "Closes the background processes of the apps you installed", "ram") {
            row("Free memory", words = "ram clean close apps")
            row("Speed up all apps", words = "compile dex slow")
        }
        section(SettingsSection.APP_LIBRARY, "Apps chosen for this car on hardware.oceanlive.org.", "library id install")
        section(SettingsSection.INSTALL_APP, "From an https download link (the APK itself, not the web page) or a file on a USB stick.", "apk sideload download")
        section(SettingsSection.COMMANDS, words = "adb shell terminal") {
            row("Wi-Fi bridge for a computer", "Lets a computer on this Wi-Fi run adb", "network pc")
            row("Reverse bridge to a computer", "For when the computer can't reach the car (the car's firewall refuses incoming connections)", "relay network pc")
            row("Reconnect automatically", "Driftwood remembers the address that worked on each Wi-Fi and connects by itself when the car is on that Wi-Fi again", "bridge")
            row("Network over Bluetooth", "For when this car's Wi-Fi won't join anything.", "tethering hotspot pan internet phone")
        }
        section(SettingsSection.BOOT_LOCK, "Whether this car's bootloader accepts Android images that aren't the car maker's.", "bootloader unlock fastboot")
        section(SettingsSection.BACK_BUTTON, "A floating Back button over every app, for screens without Android's navigation bar.", "accessibility home bubble") {
            row("Open Accessibility settings", words = "service")
        }
        section(SettingsSection.SYSTEM_SCREENS, "Screens of the head unit that any app may open (from the car probe).", "hidden engineering menu")
        section(SettingsSection.NETWORK_CHECK, "This unit's addresses, whether ADB answers on it, and whether your computer is reachable from here.", "ip wifi address") {
            row("Run network check", words = "ip ping")
        }
        section(SettingsSection.CAR_PROBE, "Lists what this head unit's car interface lets an app read (vehicle properties, sensors, services) and the installed apps, and saves a report.", "vhal report")
        section(SettingsSection.VHAL, "The car's own property values through the VHAL bridge, if this car has it.", "properties signals") {
            row("Settable", words = "properties writable set")
            row("Live (2 s)", words = "properties refresh")
        }
        section(SettingsSection.PERFORMANCE, words = "slow lag fps speed compile") {
            row("Keep measuring frames (go to Home for 30 s, then come back)", words = "fps lag")
            row("Motion effects (to compare with and without)", words = "animation")
            row("Android's frame stats", words = "fps gfxinfo")
            row("Copy report", words = "clipboard")
        }
    }
}
