package org.oceanlive.nova.ui

import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.cluster.Telltale
import org.oceanlive.nova.icc.CampingMode
import org.oceanlive.nova.icc.CarWifi
import org.oceanlive.nova.icc.DrivingCameras
import org.oceanlive.nova.media.SoundRules
import org.oceanlive.nova.update.NrfLine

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
    /** The look is OV Oops, whose Settings has names, first views and "More" of its own (ui/StockFound.kt), or [list]: one list. */
    val oops: Boolean = false, val list: Boolean = false,
    /** The pages that aren't hidden in the dock. */
    val pages: Collection<Tab> = tabs,
    /** The car's sound can be set here (soundOffered); its cameras can be asked for; Fisker's own launcher is on it. */
    val sound: Boolean = false, val cameras: Boolean = false, val fisker: Boolean = false,
)

/** Something people look for in Settings that stands on another page: a result opens that page, or [part] of it (voice/VoiceNav.kt). */
class OtherPage(val tab: Tab, val part: String? = null)

/**
 * How OV Oops has a row of Settings: its [title] there, where it is another one, and its short [line]. [first]: the option
 * of its first view that this row already is, so it isn't in its section a second time (ui/StockFirst.kt, OnFirst);
 * [within]: it stands on the first view under its own name, inside that option. [rest]: what its section still has under
 * the same name then (how bright the light is, beside the switch on the first view). [tells]: where a first view has an option
 * of the same name too, what this one is there for besides; the search says it in place of the line, so that the two can be told apart.
 */
internal class InOops(val title: String?, val line: String?, val first: StockFirst?, val within: StockFirst?, val rest: String?, val tells: String?)

/**
 * One thing the settings search can find: a section ([row] null) or a row in it. [about] is the text under it on the
 * page, [words] are other words for it. [outer] is the section around this one (Adapter sits in Car data), [dev]: it's
 * on the Developer tools page, [page]: on another page altogether. [oops]: how OV Oops has it. An entry made for OV Oops
 * (ui/StockFound.kt) says itself [where] it stands, and [first]: it is, or is in, this option of the first view; [also]:
 * names and words of what it stands for there, which count less than its own.
 */
class SettingsEntry internal constructor(val section: String, val row: String?, val about: String, val words: String, val outer: String?, val dev: Boolean,
                    val page: OtherPage? = null, internal val oops: InOops? = null, private val also: String = "", private val where: String? = null, internal val first: StockFirst? = null,
                    private val only: SettingsHere.() -> Boolean) {
    val title: String get() = row ?: section
    /** Where it is, for a result: "Settings › Updates". */
    val place: String get() = where ?: listOfNotNull(if (dev) "Developer tools" else "Settings", outer, section.takeIf { row != null }).joinToString(" › ")

    /** Pure: this car, screen and build have it (Developer options' own only while those are on). */
    fun offered(here: SettingsHere): Boolean = (!dev || (here.icc && here.dev)) && (if (page != null) page.tab in here.pages
        else SettingsSections.shown(section, here.hardware, here.icc, here.tabs, here.display)) && here.only()

    private val titles = Words { title }
    private val places = Words { where ?: listOfNotNull(outer, section).joinToString(" ") }
    private val more = Words { words }
    private val alsos = Words { also }
    private val abouts = Words { about }
    internal val titleTokens get() = titles.now()
    internal val placeTokens get() = places.now()
    internal val wordTokens get() = more.now()
    internal val alsoTokens get() = alsos.now()
    internal val aboutTokens get() = abouts.now()
}

/**
 * Everything the settings search knows, in the order of the pages. A new section (Group) or row (RowTitle, settingsRow, or
 * the kit's SettingSwitch, SettingTitle, SettingPick ... in ui/Components.kt) needs its line here, with its name and line in
 * OV Oops where those are others: SettingsSearchTest reads the settings' sources and fails when one is missing or renamed.
 * Built on the first search only.
 */
object SettingsIndex {
    val entries: List<SettingsEntry> by lazy { build() }

    /** What there is to find [here], in the look that is on. */
    fun of(here: SettingsHere): List<SettingsEntry> = if (here.oops) StockFound.entries(here) else entries.filter { it.offered(here) }

    private const val HOME_WORK = "address places favorites navigate go take me home"
    private const val HELP = "guide manual how to questions"

    private class Rows(val section: String, val outer: String?, val dev: Boolean, val only: SettingsHere.() -> Boolean, val out: MutableList<SettingsEntry>) {
        fun row(title: String, about: String = "", words: String = "", oops: String? = null, line: String? = null, first: StockFirst? = null, within: StockFirst? = null,
                rest: String? = null, tells: String? = null, only: SettingsHere.() -> Boolean = { true }) {
            val ofSection = this.only
            out += SettingsEntry(section, title, about, words, outer, dev, oops = InOops(oops, line, first, within, rest, tells)) { ofSection() && only() }
        }
    }

    private fun build(): List<SettingsEntry> = ArrayList<SettingsEntry>().apply {
        fun section(title: String, about: String = "", words: String = "", outer: String? = null, dev: Boolean = false, line: String? = null, tells: String? = null,
                    only: SettingsHere.() -> Boolean = { true }, rows: Rows.() -> Unit = {}) {
            add(SettingsEntry(title, null, about, words, outer, dev, oops = InOops(null, line, null, null, null, tells), only = only))
            Rows(title, outer, dev, only, this).rows()
        }
        fun elsewhere(title: String, about: String, words: String, page: OtherPage, only: SettingsHere.() -> Boolean = { true }) {
            add(SettingsEntry(title, null, about, words, null, false, page, where = page.tab.label, only = only))
        }

        // ---------------------------------------------------------------- Settings
        section("Demo", only = { hardware }) {
            row("Demo mode", "Sample car data on the screens, for trying Driftwood without Driftwood hardware.", "sample test", oops = "Demo", line = "Sample car data; nothing is sent to a car")
        }
        section("Screen", words = "display start boot", only = { hardware }) {
            row("Show Driftwood when the car starts", "Off: the factory screen stays until you choose Show Driftwood.", "boot autostart takeover")
        }
        section("Driftwood link", words = "serial connection", only = { hardware }) {
            row("Supervisor UART", words = "serial port baud reconnect")
        }
        section("This Driftwood", words = "product model harbor buoy", only = { hardware }) {
            row("Phones (remote commands from the Driftwood Harbor inside)", words = "pairing remote unpair", only = { NrfLine.of(product) != null })
            row("Pair a phone", words = "pairing qr code unpair", only = { NrfLine.of(product) != null })
        }
        section("Car data", words = "source obd bluetooth demo sample head unit")
        section("Adapter", words = "obd bluetooth vlinker obdlink dongle",
            outer = "Car data", only = { !hardware && obd }) {
            row("Choose an adapter", "Bluetooth LE adapters such as vLinker MC+ or OBDLink CX work.", "obd pair find connect", line = "Bluetooth LE adapters such as vLinker MC+ or OBDLink CX")
            row("Find modules (read-only)", words = "ecu control units scan")
            row("Survey values", "Reads every value in these ranges from the chosen modules so more of the car can be shown.", "did report ecu", line = "Reads more of the car's values, only while parked")
        }
        section("Battery", words = "pack size capacity kwh obd", outer = "Car data", line = "For the range estimate, shown with ≈", only = { !hardware && obd })
        section("Fault code descriptions", "Type a fault code you saw (in Ocean Live, on the car's screen or on a service report) to see what it means, " +
            "likely causes and what to do.", "dtc error trouble obd codes lookup",
            line = "Type a code you saw to read what it means")
        section("Driver display", words = "instrument cluster dashboard speedometer gauges speed behind the wheel") {
            row("Show Driftwood on driver display", words = "cluster instrument on off", only = { !icc })
            row("Which screen is the driver display", words = "cluster second display output", only = { !icc && displays })
            row("Layout", "Speed, gear, battery and warning lights stay in every one.", "calm map music gauges style cluster", only = { !icc })
            row("Not for the road yet", words = "missing legal park", line = "In Park, in the Demo and as a preview only", only = { !icc })
            row("Units", words = "miles kilometers km mi mph metric imperial distance speed", first = StockFirst.UNITS, only = { oops })
            row("Turn-by-turn", "The next turn from Google Maps or Waze shows while they navigate.", "navigation directions notification access", only = { !icc })
            row("Warning lights", "Lights you switch off here stay off on the driver display. Safety lights can't be switched off.",
                "telltales indicators icons", line = "Safety lights can't be switched off, moved or covered", only = { !icc })
            for (t in Telltale.entries) row(t.label, words = "warning light", only = { !icc })
            row("Directions on the car's driver display", words = "navigation turns arrows cluster", oops = "Directions", line = "Shows your next turn behind the wheel",
                first = StockFirst.DIRECTIONS, only = { icc })
            row("Google Maps and Waze", "While they guide, Driftwood's voice stays quiet.", "navigation notification access",
                line = "Lets Driftwood's voice stay quiet while they guide", only = { icc })
            row("Car test: turn codes", words = "u-turn roundabout exit arrows", only = { icc && dev })
        }
        section("Driftwood while driving", words = "drive overlay lock park gear") {
            row("Keep Driftwood on screen in Drive", "The car blocks apps that aren't Fisker's once it leaves Park. With this on, Driftwood comes back over that lock " +
                "(needs the Driftwood back button turned on in Android's Accessibility settings).", "overlay driving blocked",
                line = "Driftwood stays when you drive off", first = StockFirst.STAY)
            row("Allow Fisker's updater while driving", "For the vehicle-data bridge, which runs inside Fisker's updater app: lets you open it from the app menu outside Park.", "ota bridge",
                line = "For the vehicle-data bridge. Don't install updates while driving.")
            row("Keep Driftwood on top in every gear", "Driftwood floats over the car's screen in Park too, so changing gear never flashes Fisker's screen.", "overlay always park reverse",
                line = "Changing gear never flashes Fisker's screen")
            row("Open Driftwood instead of Fisker's home", "When the car starts or Fisker's home comes up by itself, Driftwood opens.", "launcher default home start",
                line = "When the car starts, Driftwood opens")
            row("Free memory when Driftwood starts", "Once per car start, in Park: closes the background processes of apps you installed (never Fisker's or the car's own), " +
                "so Driftwood and your apps run smoother.", "ram slow speed clean", line = "Closes apps you left open, once per start")
            row("Open FiPilot's speed warning on start", "When the car starts, Driftwood opens Fisker's Settings, Driving Assistance, FiPilot at Speed Limit Assistance, " +
                "so you can switch the speed warning off for this drive with one tap.", "speeding chime beep limit isa",
                line = "Opens its page, so you can switch it off with one tap")
            row("Set climate to Auto at start", "Once per car start, in Park: Driftwood opens Fisker's climate screen for a few seconds and presses AUTO if it is off, " +
                "then brings back what you had.", "ac air conditioning hvac",
                line = "Presses AUTO on Fisker's climate screen, once per start, in Park", first = StockFirst.AUTO_CLIMATE)
            row("Climate on Auto at start", words = "ac air conditioning hvac try run now learn", tells = "How it went the last time, and Run now", only = { oops && !list })
            row("Open the vents again when the car starts", "For a vent that stays shut after the start although it says it is open: Driftwood closes it and opens it again as it was", "air vent closed stuck",
                line = "For a vent that stays shut although it says it is open")
            row("Which vents", words = "air vent left right center")
            row("Driftwood climate strip", "Driftwood's own climate strip on the climate display", "bar temperature fan bottom lower screen display",
                line = "Driftwood's own strip on the climate display")
        }
        section("Driver warnings", words = "isa speed limit adas blind spot traffic light door exit driver attention drowsiness warning chime tsr turn off",
            line = "Turn off the ISA chime and the other alert-only driver warnings")
        section("Regenerative braking", words = "regen recuperation one pedal braking level coast off low normal high",
            line = "Set again at every start, in Park") {
            row("Level at start", "Driftwood sets your level again at every start, in Park. If you drive off at once, it waits for the next time you park.", "regen recuperation braking",
                line = "The car goes back to High at every start")
        }
        section("Turn signal camera", words = "cameras side camera blinker indicator blind spot left right parking view",
            line = "Signal below 14 km/h (9 mph) and that side's camera opens") {
            row("Open that side when I signal", "Signal left or right below 14 km/h (9 mph) and that side's camera opens over Driftwood.", "cameras blinker indicator blind spot",
                line = "Signal below 14 km/h (9 mph) and that side's camera opens", first = StockFirst.TURN)
            row(DrivingCameras.TITLE, "Left and Right also open above 14 km/h (9 mph): by hand for 30 seconds at most, with the signal for 15.", "speed highway road blind spot cameras",
                line = "Left and Right work at any forward speed, by hand and with the signal", within = StockFirst.TURN, only = { DrivingCameras.offeredHere })
        }
        section("Start with the car", "Apps that start when the car starts, top first", "autostart auto start boot launch apps",
            line = "Apps that open when the car starts, the top one first") {
            row("Run now (in Park)", words = "start apps test")
        }
        section("Close apps in the background", words = "kill recent memory ram", tells = "Which apps always stay open") {
            row("Close apps left in the background", "An app you leave is closed once it has stayed in the background for the time below; switch back in time and it stays open.", "kill memory",
                oops = "Close apps in the background", line = "Closes an app you left after a while", first = StockFirst.CLOSE)
            row("Close after", words = "minutes delay time", first = StockFirst.CLOSE)
            row("Keep apps that are playing or navigating", "Music or video playing, navigation or another ongoing notification, or a phone call: the app stays open.", "music call",
                line = "Music, video, navigation and calls stay open")
            row("Never close these apps", words = "exceptions add app")
        }
        section("Automatic heated seats", "Once per car start, when it's cold outside, Driftwood turns the seat heating on for you.", "seat heater heating warm winter", line = "Warms your seat when it is cold outside",
            tells = "How warm, which seats, and from which temperature") {
            row("Turn on below", words = "temperature cold degrees", line = "The temperature outside")
            row("Driver seat", words = "heating level")
            row("Passenger seat", words = "heating level occupied")
            row("Also heat the steering wheel", "Only when the car reads it as off.", "warm heated wheel", oops = "Steering wheel too")
            row("Step down", "Like Tesla: your level for 10 minutes, then 2, then 1 after 20 minutes, off after 30 (the wheel too).", "level timer minutes",
                line = "Your level for 10 minutes, then less, off after 30")
        }
        section("Camping mode", "For resting or sleeping in your parked car", "camp sleep nap overnight tent keep climate on",
            line = "For a rest in the parked car. The car may power down by itself.") {
            row("Turn off at battery", words = "minimum percent charge limit")
            row("Turn off after", words = "hours timer")
            row("Keep the car on", words = "workshop mode", only = { CampingMode.canKeepOn })
            row("Screen off", "The centre screen goes black at its lowest backlight. Touch it to wake it for 30 seconds.", "dark night backlight")
            row("Quiet", words = "mute voice music chimes sound silent", line = "Mutes the car and Driftwood; safety warnings may still sound")
            row("Lights off", "Ambient lighting off and the interior lamps on their shortest timer.", "ambient interior lamps dark", line = "Ambient lighting and cabin lamps off")
            row("Keep fresh air", "Checks the air setting every few seconds and asks for outside air if the car recirculates.", "recirculation ventilation",
                line = "Asks for outside air. Keep a window slightly open too.")
            row("Dry mode", "Runs the A/C against fogged windows.", "ac air conditioning fog humidity dehumidify windshield", line = "Runs the A/C against fogged windows")
            row("Read the agreement again", words = "terms")
        }
        section("Car buttons", words = "steering wheel keys volume knob hardware physical shortcut") {
            row("Use the car's buttons", "The volume roller and the steering-wheel scroll wheel (keys), and temperature, fan and Home under the climate display.", "knob",
                line = "Volume, temperature, fan, Home and the scroll wheel", first = StockFirst.KEYS)
            row("Keys over other apps", words = "spotify apple music steering wheel volume roller next previous")
            row("Accessibility key service", words = "keypad usb", line = "Only for a keypad plugged into the car. The car's own keys don't need it")
            row("Keys over AutoKit", "The car sends its keys to the app in front, so over AutoKit they never reached Driftwood.", "dongle steering wheel",
                line = "The car's keys work while AutoKit is in front", first = StockFirst.AUTOKIT)
            row("Press a button", "Learn mode: press any button in the car and give it an action here.", "assign map customize",
                line = "Press any button in the car, then give it an action here")
            row("Keys", words = "actions assign steering wheel media next previous")
            row("Buttons", words = "actions assign rocker flip temperature fan volume")
            row("Back to the defaults", words = "reset restore")
            row("Button lights", "The backlight of the floating buttons.", "brightness backlight", first = StockFirst.LIGHTS, rest = "How bright they are")
            row("Ambient lighting", "Fisker's launcher used to switch the ambient lighting on; Driftwood does now.", "cabin interior lamps brightness colour color",
                line = "The coloured light in the cabin", first = StockFirst.AMBIENT, rest = "How bright it is")
            row("Screen orientation", "The car turns the centre screen back toward portrait when it starts.", "when at start orientation landscape portrait rotate turn revolve",
                line = "How the screen stands when the car has started", first = StockFirst.SCREEN)
            row("Picture upside down in landscape?", words = "turn it round flip rotate right-hand drive wrong way up")
        }
        section("Fisker's launcher", "Hides Fisker's own home app for this profile, so only Driftwood is left, or brings it back.", "home app hide remove disable restore original",
            line = "Hides Fisker's own home app, or brings it back")
        section("Charging", words = "charge amps plug") {
            row("Charge rate", words = "ac amps current speed 8 a 16 a 32 a")
            row("Charge limit", words = "percent soc maximum target", first = StockFirst.LIMIT)
            row("Charging now", words = "start stop")
            row(StockMore.OFF_PEAK.title, words = "night rate off peak tariff schedule timer cheap electricity")
            row("Starts at", words = "night rate cheap hours charging time", line = "When your night rate begins")
            row("Ends at", words = "night rate cheap hours charging time", line = "The car stops charging then")
        }
        section("Tires", words = "tyres wheels pressure tpms", line = "Starts measuring the tire pressures anew. Set them right first.") {
            row("Calibration", words = "tpms tire tyre pressure")
            row("Reset tire pressures", words = "tpms tyre calibrate")
        }
        section("ABRP live data", "Sends the car's battery %, range, speed, power, charging, odometer and temperatures to A Better Routeplanner (Iternio) while this is on",
            "a better route planner telemetry",
            line = "A Better Routeplanner then plans with your car's real data") {
            row("Your ABRP token", words = "code a better route planner generic")
            row("Iternio API key (from Ocean Live)", words = "code")
            row("Send live data", words = "telemetry on off share", first = StockFirst.ABRP)
            row("Send the position too", "Where the car is, so ABRP can follow the trip.", "location gps privacy")
        }
        section("Profiles", "Each driver's look and dock, floating buttons, map day/night, units, places, route planner settings and media source.", "users accounts family rename link delete who is driving picture initials",
            line = "Each driver's look, places and settings") {
            row("Add a driver", words = "new user person")
            row("Ask who's driving at start", "Off: Driftwood carries on with the last driver when it starts or the car wakes.", "don't ask question",
                line = "Off carries on with the last driver", first = StockFirst.ASK)
            row("Knows you by your phone", words = "phone key fob recognise recognize bluetooth automatic driver", line = "Picks you by itself when you get in, by your phone or your key")
            row("My climate", words = "temperature driver saved own hvac", only = { !oops && Tab.CLIMATE in pages })
            row("What each driver keeps", words = "profile own theme units apps shown first", line = "As it is for the one who drives now", only = { oops })
            row("Places and the trip planner's choices", words = "favorites home work saved", line = "Saved for each driver too", only = { oops })
        }
        section("Theme", "The whole look: background, cards, corners, dock, fonts and colours.", "colors appearance style skin dark light night wallpaper look how your screen looks") {
            row("Font", "The letters of OV Oops", "letters type typeface fisker inter nunito sans text", within = StockFirst.THEME, only = { oops })
            row("Android Settings match the theme", "Dark when your theme is dark, light when it's light", "dark light night black white system", within = StockFirst.THEME, only = { icc })
            row("Galaxy theme", "Deep space, drifting stars and glowing energy accents.", "may 4 stars space", line = "Deep space and drifting stars, for May 4 or any day", within = StockFirst.THEME)
            row("Make your own theme", "Start from the theme that is on, then change its colors, background, cards, corners and fonts.", "custom personal personalize design create", within = StockFirst.THEME)
            // the page of a theme of one's own (ui/MyLookEditor.kt)
            row("Theme name", words = "rename custom", only = { !oops })
            row("Accent color", words = "colour custom highlight", only = { !oops })
            row("Background color", words = "colour custom", only = { !oops })
            row("Other colors at night", "After sunset, by the same sun as the map", "colours dark evening custom", only = { !oops })
            row("Accent color at night", words = "colour custom dark", only = { !oops })
            row("Background color at night", words = "colour custom dark", only = { !oops })
            row("Background artwork", words = "pattern grid stars custom", only = { !oops })
            row("Background picture", "A photo of your own from a USB stick or this screen's storage.", "wallpaper image custom", only = { !oops })
            row("Cards", words = "frosted solid outlined glass custom", only = { !oops })
            row("Glow around cards", words = "halo custom", only = { !oops })
            row("Round corners", words = "square sharp radius custom", only = { !oops })
            row("Pixel corners", "Corners in steps, as on an 8-bit screen.", "custom retro", only = { !oops })
            row("Round buttons", "Off: buttons and switches get the corners of the cards.", "pills square custom", only = { !oops })
            row("Dock style", words = "menu bar pill bar floating custom", only = { !oops })
            row("Heading font", words = "typeface letters custom", only = { !oops })
            row("Text font", words = "typeface letters custom", only = { !oops })
            row("Text size", words = "larger bigger letters custom", only = { !oops })
            row("Bar design", words = "climate bar small screen lower strip style eclipse ridge index journey slate nocturne beam custom", only = { !oops })
            row("Bar fill", words = "climate bar small screen lower strip gradient black custom", only = { !oops })
            row("Bar color", words = "climate bar small screen lower strip colour custom", only = { !oops })
            row("Highlight", words = "climate bar small screen lower strip colour custom", only = { !oops })
            row("Icon color", words = "climate bar small screen lower strip colour icons custom", only = { !oops })
            row("Bar font", words = "climate bar small screen lower strip typeface letters custom", only = { !oops })
            row("Bar text color", words = "climate bar small screen lower strip colour words numbers letters custom", only = { !oops })
            row("Bar text size", words = "climate bar small screen lower strip larger bigger words numbers letters custom", only = { !oops })
            row("Bar corners", words = "climate bar small screen lower strip round square custom", only = { !oops })
            row("Rim of light", "A thin glowing line in the highlight's color.", "climate bar small screen lower strip rim neon custom", only = { !oops })
        }
        section("Language", "The words on Driftwood's screens", "translation " + Tongue.entries.joinToString(" ") { "${it.name.lowercase()} ${it.label}" })
        section("Appearance", words = "day or night dark mode light bright theme sun automatic auto colors", line = "Follows the sun, or stays how you like it", only = { oops })
        section("Roof", "The roof your car has. BigSky is one pane of dark glass that doesn't open: its readings and the SolarSky page aren't shown.", "sunroof solar panel glass car picture 3d top view solarsky bigsky",
            line = "The roof your car has")
        section("Motion effects", words = "animation performance slow") {
            row("Moving background and animations", "Off keeps Driftwood fastest on this car: the background, wheels, equalizer and art stay still.", "slow smooth lag", oops = "Motion effects", line = "Moving glow and animations")
        }
        section("Screen sleep time", "How long the center screen stays ready after you leave", "timeout standby lock awake off turn off display seconds minutes hours")
        section("Road view", words = "adas driver assist lanes radar") {
            row("Road view card on Home (Beta)", "What driver assist sees around the car: lanes, other cars and their brake lights, drawn calmly.", "adas radar camera",
                oops = "Road view on Home", line = "Shows the lanes and cars around you on Home", first = StockFirst.ROAD)
            row("Floating mini radar (Beta)", "A small Road view over other apps", "adas", oops = "Floating mini radar", line = "A small road view over other apps")
            row("Swap left and right", "Only if the Road view draws a car on your right on the left", "swapped mirrored mirror wrong side", line = "Only if cars on your right are drawn on your left")
        }
        section("Quick settings", words = "control center shade panel pull down", tells = "Where the swipe works, and your notifications") {
            row("Swipe down for quick settings", "Pull down from the very top of the screen for Wi-Fi, Bluetooth, brightness, volume, appearance and more.", "gesture control center",
                line = "Pull down from the top edge of the screen", first = StockFirst.QUICK)
            row("Over other apps", "The same swipe over maps, music and other apps, through Driftwood's buttons service (Accessibility).", "swipe gesture",
                line = "The same swipe over maps, music and other apps", only = { icc })
            row("Automatic brightness", "The center screen follows the light outside.", "bright dim auto light sensor day night screen display",
                line = "The center screen follows the light outside", first = StockFirst.BRIGHTNESS, only = { icc })
            row("Show notifications", "The latest notifications under the buttons, with the notification access Driftwood already has.", "messages alerts",
                line = "The latest ones under the buttons, never saved or sent")
        }
        section("Media", words = "music songs audio player") {
            row("Look up cover art online", "For songs without a picture (Bluetooth sends none): their artist and title are sent to Apple's public music search.", "album artwork itunes music picture",
                oops = "Cover art", line = "Finds a song's picture; artist and title go to Apple", first = StockFirst.COVER)
        }
        section("Sound", words = "equalizer audio speakers music tone eq loudness", only = { sound }) {
            row("Equalizer", words = "eq tones presets sliders bass treble loudness music sound audio " + SoundRules.Preset.entries.joinToString(" ") { it.label })
            for (t in SoundRules.Tone.entries) row(t.label, words = "equalizer eq tone sound audio")
            row("Where it plays", words = "balance fade fader front back driver passenger speakers sound", line = "Drag the point, or tap a place")
            row("Surround", words = "3d sound speakers", line = "Sound from all around you. In Park only")
        }
        section("Show on the car's screen", "Shows this box on the Ocean's screen, with Driftwood there too, over the same Wi-Fi (your phone's hotspot or home Wi-Fi).",
            "cast mirror link touch stream", line = "On the car: Watch, AI box, Show here", only = { box }) {
            row("Open Accessibility", words = "touch taps link")
        }
        section("Wi-Fi", "Use your phone's hotspot or home Wi-Fi, for video and downloads without the car's own data.", "wireless network internet hotspot password wlan") {
            row("Android's Wi-Fi settings", words = "wireless network system")
        }
        section("Car's internet", "The hotspot the car itself uses for its internet. It isn't the screen's own Wi-Fi.", "hotspot modem tbox network password connection ssid",
            line = "The hotspot the car itself uses", only = { CarWifi.offered })
        section("Phone", "Calls, contacts and recent calls of the phone that is connected by Bluetooth.", "call dial telephone contacts recents handsfree hands-free bluetooth mobile cell") {
            row("Calls on this screen", "Calls, contacts and recent calls of the phone that is connected by Bluetooth. They stay in the car.", "phone dial contacts recents address book on off",
                line = "Your phone's calls, contacts and recent calls")
            row("Phone button on the wheel", "It answers and hangs up while Fisker's launcher is hidden.", "steering wheel answer hang up key 284",
                line = "Answers and hangs up. Check first that Car buttons calls it key 284")
        }
        section("Driving side", "Which side the steering wheel is on. The dock, the floating buttons and the climate controls move to the driver's side.",
            "left right hand rhd lhd uk steering wheel", line = "Which side the steering wheel is on") {
            row("Floating buttons", words = "home back bubble move drag", line = "Drag one to move them all; they snap to the edge", only = { oops && icc })
            row("Reset floating buttons position", "Drag any floating button to move them all; they snap to the nearest spot on the left or right edge.",
                "home back bubble move", only = { icc })
        }
        section("Dock position", "Move the menu bar up or down until it sits just above the climate buttons.", "height menu bar bottom",
            line = "How high the page ends above the climate buttons")
        section("Dock tabs", words = "menu bar pages hide show order " + Tab.entries.filter { it != Tab.PHONE || org.oceanlive.nova.phone.Calls.OFFERED }.joinToString(" ") { it.label },
            line = "Hide the pages you don't use") {
            row("Show all pages", words = "tabs unhide reset")
        }
        section("Dock shortcuts", "Shortcuts: the ones you choose here.", "buttons strip defrost camera surround view favorites",
            line = "On Home, behind More") {
            row("Climate strip on the dock too", "Climate, AUTO, defrost and these shortcuts at the foot of the dock.", "bar", only = { !oops })
            row("Your shortcuts", words = "yours in order chosen move remove", only = { oops })
            row("Add a shortcut", "AUTO and FiPilot work in Park only", "one more", only = { oops })
        }
        section("12 V battery", words = "12v low voltage") {
            row("12 V battery alerts", "A message and a highlighted card on Home when the 12 V battery's grade gets worse.", "12v warning low voltage notification",
                oops = "12 V battery", line = "Tells you when the 12 V battery gets weaker")
        }
        section("Car health", "Lights that don't work, worn brake pads, low coolant, a weak key battery, and when the next service job is due.",
            "service maintenance bulb brakes coolant repair wear", line = "Lights, brake pads, coolant and the next service")
        section("Tell me what's open", "One card as you get out, when a window or the trunk is still open.", "windows trunk hatch doors left open reminder warning forgot",
            line = "One card as you get out, if a window or the trunk is open")
        section("Trips", "Driftwood records trips and charging sessions by itself (Energy → Trips → Trip and charging history).", "log history journeys drives", line = "Records your trips and charging by itself") {
            row("Price per kWh", words = "cost electricity money tariff currency", first = StockFirst.PRICE)
            row("Share trips, routes, charges and 12V history with CoastPlay/CoastPilot", "CoastPlay reads the trips, charges and 12 V readings Driftwood has kept so far and every new one",
                "phone privacy", oops = "Share trips with CoastPlay",
                line = "Trips with their routes, charges and 12 V readings; off until you switch it on", only = { coastPlay })
            row("Clear history", words = "delete erase trips charges")
        }
        section("Chargers", "Optional: with a free Open Charge Map API key, the Charge tab also shows which chargers are working.", "charging stations map ocm", line = "With a free Open Charge Map key you also see which chargers work") {
            row("Open Charge Map key", words = "ocm api code charging stations")
            row("Ocean network", words = "share chargers worked broken speed community other cars privacy delete",
                line = "How fast chargers worked for other Oceans; off until you switch it on", only = { org.oceanlive.nova.network.OceanNetwork.available })
        }
        section("Voice", words = "speech assistant commands talk") {
            row("Voice commands", words = "speech assistant talk speak", first = StockFirst.COMMANDS)
            row("Voice model", words = "download english speech vosk language")
            row("Microphone", words = "mic mute permission")
            row("Test microphone", words = "mic check test all")
            row("While listening", words = "mic music", only = { !oops })
            row("Speak replies", "Say the answer aloud too. The answer is always on screen.", "tts talk aloud", first = StockFirst.REPLIES)
            row("Pause music while listening", "The car's microphone hears the speakers, so music makes commands harder to catch.", "mute duck",
                line = "So the microphone hears you, not the song", first = StockFirst.PAUSE)
            row("Climate", words = "temperature fan defrost voice", only = { icc && !oops })
            row("Climate by voice", "Understood on the car; Driftwood says what it did.", "ac air conditioning temperature fan defrost heat seat warm cold say speak",
                line = "\"Set it to 70\", \"fan to three\", \"warm up my seat\"", only = { icc })
            row("Driftwood's voice", words = "tts speech speaker", only = { !oops })
            row("Natural voice (online)", words = "tts ai speaker cloud", first = StockFirst.NATURAL)
            row("Natural voice", words = "tts ai speaker cloud choose other", line = "Which one speaks", only = { oops })
            row("Hey Nova", words = "wake word hands free", first = StockFirst.WAKE)
            row("Listen for \"Hey Nova\"", words = "wake word hands free always", first = StockFirst.WAKE)
            row("What can I say", words = "commands list examples phrases help", first = StockFirst.SAY)
        }
        section("Copilot", words = "ai assistant chat ocean live account sign in login email claude",
            line = "Answers your questions about the trip and the car", tells = "Your account, and what is sent") {
            row("Use the copilot", "Questions that aren't voice commands go to the copilot.", "ai assistant chat",
                line = "Needs the voice model and the internet", first = StockFirst.COPILOT)
            row("Trips from your phone", words = "sync account send destination", line = "A trip you send from your phone starts here", first = StockFirst.PHONE_TRIPS)
        }
        section("Map", "Auto shows the light map by day and the dark map at night", "navigate navigation tomtom", line = "Light by day, dark at night, or always the same") {
            row("Map colours", words = "colors day night dark light auto", oops = "Map", line = "Light by day, dark at night, or always the same")
            row("Home map", words = "automatic coastplay carplay android auto openstreetmap window panel split screen above", line = "Experimental · CoastPlay in its own window, in Park",
                only = { coastPlay && CoastPlayWindowSetting.offered(icc) })
        }
        section("Route planner", "Driftwood learns this car's consumption from your own drives (speed, temperature, wind, hills) and predicts the charge you'll arrive with.",
            "navigation navigate charging stops", line = "Plans with what your car really uses") {
            row("Battery at arrival", words = "arrive with at least arrival reserve percent battery", first = StockFirst.RESERVE)
            row("Battery at charging stops", words = "reach minimum percent battery reserve", first = StockFirst.STOPS)
            row("Minimum charger power", words = "chargers to plan with kw power fast minimum", first = StockFirst.MIN_KW)
            row("Plan for consumption", words = "careful average cautious efficiency")
            row("Units", words = "miles kilometres km mi metric imperial distance", first = StockFirst.UNITS)
        }
        section("Updates", words = "version upgrade software firmware") {
            row("Automatic updates", "Firmware and the Driftwood app install in Park", "automatic auto update by itself themselves", line = "In Park, as soon as they are out", first = StockFirst.AUTO_UPDATE)
            row("Install CoastPlay", "CarPlay and Android Auto, as a separate app next to Driftwood.", "carplay apple iphone android auto turn off on disable hide remove swap button",
                line = "CarPlay and Android Auto, as an app of its own that updates itself", only = { !hardware })
            row("Beta updates (earlier, less tested)", words = "channel preview early test", oops = "Beta updates",
                line = "Driftwood's newest builds first, less tested", first = StockFirst.BETA)
            row("Library ID", "Testing new things for Ocean Live? Send them this ID and this car gets the test builds.", "tester beta", within = StockFirst.BETA,
                only = { beta && !hardware && !org.oceanlive.nova.BuildConfig.NOVA_ICC_TEST })
            row("Car data bridge", "The small app that gives Driftwood the car's live data.", "vehicle data vhal injector version update install restart",
                line = "Its version, and a button to update it", first = StockFirst.BRIDGE, only = { icc })
            row("Check for updates now", words = "version upgrade refresh", first = StockFirst.VERSION, only = { !hardware })
            row("What's new", words = "release notes news changes version changelog", first = StockFirst.VERSION)
        }
        section("About", "Driftwood is the new name of Nova, the car-screen launcher from Ocean Live.", "version build licence license credits fonts") {
            row("Show the tour again", words = "tutorial welcome guide introduction", first = StockFirst.TOUR, only = { icc })
            row("Drive check (Driftwood and CoastPlay while driving)", words = "carplay test overlay", only = { icc })
            row("Developer options", "ADB tools, car checks, tests and uploads.", "debug advanced", only = { icc })
        }
        section("Help", "Every page, voice command and setting explained", HELP, only = { oops })
        section("Dashcam (test)", words = "camera recording video", line = "Records the car's camera while you drive. Check your local rules first.", only = { icc && dev }) {
            row("Record", words = "dashcam on off camera video")
            row("Record to", words = "dashcam usb stick storage")
            row("Clip length", words = "dashcam minutes")
            row("Space for the loop", words = "dashcam storage gb size")
            row("Camera", words = "dashcam")
        }
        section("Developer tools", "ADB tools, car checks, tests and uploads.", "debug advanced", only = { icc && dev }) {
            row("Open developer tools", words = "adb debug")
            row("This is the owner's car", "Never offer the move to the public Driftwood on this car.", only = { org.oceanlive.nova.BuildConfig.NOVA_ICC_TEST })
        }
        section("Fisker's own settings", "Lights, doors and more, on Fisker's screen", "car settings locks lights doors mirrors factory", only = { oops && fisker })

        // ---------------------------------------------------------------- on other pages, but looked for here
        // OV Oops saves the two and starts the way there behind Home's "More"; the other looks save them on Navigate
        elsewhere("Home and Work", "One tap, and the way there starts", HOME_WORK, OtherPage(Tab.HOME, StockMore.MORE), only = { oops })
        elsewhere("Home and Work", "Save them in Park; then one tap on Home starts the way", HOME_WORK, OtherPage(Tab.NAVIGATE), only = { !oops })
        elsewhere(StockMore.ARRANGE.title, StockMore.ARRANGE.line, "favorites favourite apps star arrange hide sort order", OtherPage(Tab.APPS, StockMore.ARRANGE.page))
        elsewhere("Sleep timer", "Pauses the music by itself", "music stop pause fall asleep", OtherPage(Tab.MEDIA, StockMore.MORE))
        elsewhere("Cameras", "The car's own side views", "camera left right side view parking", OtherPage(Tab.CAR), only = { icc && cameras })
        // over the sections in the other looks, where the open search stands in its place
        elsewhere("Help", "Every page, voice command and setting explained", HELP, OtherPage(Tab.SETTINGS, "help"), only = { !oops })

        // ---------------------------------------------------------------- Developer tools
        section("Driftwood World", "The 3D world, with a speed test that says how smoothly this screen draws it.", "3d speed test window demo", dev = true, only = { OwnTrial.there }) {
            row("Open the world", "In Park, about two minutes.", "3d speed test")
            row("Driver's window test", words = "window down body", only = { OwnTrial.window != null })
        }
        section("Driver display test", "Whether a picture of Driftwood's can be seen on the driver display, and where.", "cluster instrument inlay fields", dev = true, only = { OwnerPreview.untriedCommands }) {
            row("Open the driver display test", words = "cluster instrument inlay")
        }
        section("Remote diagnostics", words = "support help upload", dev = true) {
            row("Let Ocean Live run checks on this car remotely", "Driftwood asks hardware.oceanlive.org for a command every 20 s, runs it through this car's ADB and sends back the output.", "support adb")
            row("Keep it on", "No limit of 4 hours, also after the car was off.", "permanent always", line = "No limit of 4 hours, also after the car was off", only = { OwnerPreview.untriedCommands })
            row("Let it change car settings, too", "Off: it can't change the car's own settings (climate, lights and the like)", "support remote")
        }
        section("ADB to my computer", "Driftwood connects out to your computer and joins it to this car's ADB, so adb on the computer reaches the car directly.", "debug bridge pc laptop", dev = true)
        section("ADB on this car", words = "debug shell", dev = true) {
            row("Give Driftwood extra permissions", "Reading the system log, dumping services, changing secure settings", "grant access")
            row("Car data dump (uploads)", "What the car service and the log show about the car, uploaded to hardware.oceanlive.org for you.", "log report")
            row("Display check (uploads)", words = "screens cluster")
            row("Screen test", "Puts a big \"DISPLAY 1\" (blue) and \"DISPLAY 2\" (green) on the extra screens for 20 s.", "displays")
        }
        section("Car controls (test)", "Through Fisker's own Alexa car controls", "climate lock window", dev = true) {
            row("Check what Fisker did (uploads)", words = "alexa log")
        }
        section("Climate check", "With Fisker's climate buttons on screen, uploads how they're built", "ac hvac", dev = true) {
            row("Climate check (uploads)")
            row("Climate apps check (uploads)")
            row("Record climate touches (uploads)", words = "taps screen")
            row("Listen to climate buttons (uploads)", words = "physical temperature fan")
            row("Fisker car controls check (uploads)")
            row("Listen to cruise (uploads)", "Adaptive cruise: start this, then use the cruise as normal for 40 s (on, set, + and -, gap, cancel).", "acc")
            row("Blocked features check (uploads)", words = "locked")
        }
        section("Media sources check", "Uploads what the car's media service offers (Bluetooth, USB), the media sessions, which apps make sound now", "music", dev = true) {
            row("Media sources check (uploads)")
        }
        section("Home screen", "Which app the car's Home goes to and starts on.", "launcher default", dev = true) {
            row("Make Driftwood the home screen", words = "launcher default")
        }
        section("Stream test (Driftwood Box)", "Shows video from a computer running tools/stream-test/stream_server.py (port 80) and times each tap to the changed picture.", "latency", dev = true) {
            row("Start stream test")
        }
        section("Newer Android check", "Read-only: the kernel, partitions, A/B slots, vendor interfaces and HALs, uploaded so we can judge a newer Android.", "version treble", dev = true) {
            row("Newer Android check (uploads)")
        }
        section("App crashes", "After an app crashes, this uploads why: the crash log, the WebView and Google services versions, and memory.", "crash bug report log", dev = true) {
            row("Crash report (uploads)", words = "bug log")
        }
        section("Memory", "Closes the background processes of the apps you installed", "ram", dev = true) {
            row("Free memory", words = "ram clean close apps")
            row("Speed up all apps", words = "compile dex slow")
        }
        section("App library", "Apps chosen for this car on hardware.oceanlive.org.", "library id install", dev = true)
        section("Install an app", "From an https download link (the APK itself, not the web page) or a file on a USB stick.", "apk sideload download", dev = true)
        section("Commands", words = "adb shell terminal", dev = true) {
            row("Wi-Fi bridge for a computer", "Lets a computer on this Wi-Fi run adb", "network pc")
            row("Reverse bridge to a computer", "For when the computer can't reach the car (the car's firewall refuses incoming connections)", "relay network pc")
            row("Reconnect automatically", "Driftwood remembers the address that worked and connects by itself whenever the car can reach it", "bridge")
            row("Network over Bluetooth", "For when this car's Wi-Fi won't join anything.", "tethering hotspot pan internet phone")
        }
        section("Boot lock", "Whether this car's bootloader accepts Android images that aren't the car maker's.", "bootloader unlock fastboot", dev = true)
        section("Back button", "A floating Back button over every app, for screens without Android's navigation bar.", "accessibility home bubble", dev = true) {
            row("Open Accessibility settings", words = "service")
        }
        section("System screens", "Screens of the head unit that any app may open (from the car probe).", "hidden engineering menu", dev = true)
        section("Network check", "This unit's addresses, whether ADB answers on it, and whether your computer is reachable from here.", "ip wifi address", dev = true) {
            row("Run network check", words = "ip ping")
        }
        section("Car probe", "Lists what this head unit's car interface lets an app read (vehicle properties, sensors, services) and the installed apps, and saves a report.", "vhal report", dev = true)
        section("Car data (VHAL)", "The car's own property values through the VHAL bridge, if this car has it.", "properties signals", dev = true) {
            row("Settable", words = "properties writable set")
            row("Live (2 s)", words = "properties refresh")
        }
        section("Camera test", "Opens the left camera for a few seconds and says what the car answers.", "cameras side black", dev = true) {
            row("Test the left camera", words = "cameras side black")
        }
        section("Performance", words = "slow lag fps speed compile", dev = true) {
            row("Keep measuring frames (go to Home for 30 s, then come back)", words = "fps lag")
            row("Motion effects (to compare with and without)", words = "animation")
            row("Android's frame stats", words = "fps gfxinfo")
            row("Copy report", words = "clipboard")
        }
    }
}

/** The words of [text] that the search looks through: the English ones, and the other language's too while one is on. Each is worked out once. */
private class Words(private val text: () -> String) {
    private val english by lazy { SettingsSearch.tokens(text()) }
    private val both by lazy { english + SettingsSearch.tokens(Lang.t(text())) }
    fun now(): Set<String> = if (Lang.translated) both else english
}
