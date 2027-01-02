package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp

/**
 * Line icons on a 24-unit grid, drawn with round 1.8-unit strokes (the same set as the launcher mock-up).
 * [filled] icons (media buttons) are drawn solid; [wound]: their parts may lie over each other, and the openings run the other way round.
 */
enum class NovaIcon(d: String, val filled: Boolean = false, private val wound: Boolean = false) {
    HOME("M3 11.5 12 4l9 7.5M5.5 9.8V20h13V9.8M10 20v-5.5h4V20"),
    NAVIGATE("M12 2.8 19.5 21 12 16.8 4.5 21z"),
    MUSIC("M9 18V5l11-2v13M9 18a3 3 0 1 1-6 0a3 3 0 1 1 6 0M20 16a3 3 0 1 1-6 0a3 3 0 1 1 6 0"),
    CAR(CarIcons.CAR, filled = true),
    APPS("M6.2 4h2.1a2.2 2.2 0 0 1 2.2 2.2v2.1a2.2 2.2 0 0 1-2.2 2.2H6.2A2.2 2.2 0 0 1 4 8.3V6.2A2.2 2.2 0 0 1 6.2 4zM15.7 4h2.1A2.2 2.2 0 0 1 20 6.2v2.1a2.2 2.2 0 0 1-2.2 2.2h-2.1a2.2 2.2 0 0 1-2.2-2.2V6.2A2.2 2.2 0 0 1 15.7 4zM6.2 13.5h2.1a2.2 2.2 0 0 1 2.2 2.2v2.1A2.2 2.2 0 0 1 8.3 20H6.2A2.2 2.2 0 0 1 4 17.8v-2.1a2.2 2.2 0 0 1 2.2-2.2zM15.7 13.5h2.1a2.2 2.2 0 0 1 2.2 2.2v2.1a2.2 2.2 0 0 1-2.2 2.2h-2.1a2.2 2.2 0 0 1-2.2-2.2v-2.1a2.2 2.2 0 0 1 2.2-2.2z"),
    /** Calls (ui/PhoneScreen.kt): a handset, its two ends and the grip between them. */
    PHONE("M5.2 3.6h2.6a1.4 1.4 0 0 1 1.35 1l.85 2.9a1.4 1.4 0 0 1-.36 1.4L8.3 10.2a13 13 0 0 0 5.5 5.5l1.3-1.34a1.4 1.4 0 0 1 1.4-.36l2.9.85a1.4 1.4 0 0 1 1 1.35v2.6a1.6 1.6 0 0 1-1.6 1.6A15.2 15.2 0 0 1 3.6 5.2 1.6 1.6 0 0 1 5.2 3.6z"),
    /** Hanging up: the same handset lying down. */
    HANG_UP("M3.2 14.6v-1.8a1.9 1.9 0 0 1 1-1.7 16.6 16.6 0 0 1 15.6 0 1.9 1.9 0 0 1 1 1.7v1.8a1.2 1.2 0 0 1-1.5 1.16l-3-.8a1.2 1.2 0 0 1-.9-1.16v-1.7a12 12 0 0 0-6.8 0v1.7a1.2 1.2 0 0 1-.9 1.16l-3 .8A1.2 1.2 0 0 1 3.2 14.6z", filled = true),
    MIC("M12 3.5a3 3 0 0 1 3 3v5a3 3 0 0 1-6 0v-5a3 3 0 0 1 3-3zM5.8 11.2a6.2 6.2 0 0 0 12.4 0M12 17.4v3.1"),
    MIC_OFF("M12 3.5a3 3 0 0 1 3 3v5a3 3 0 0 1-6 0v-5a3 3 0 0 1 3-3zM5.8 11.2a6.2 6.2 0 0 0 12.4 0M12 17.4v3.1M4.5 4l15 16"),
    KEYPAD("M7 5.5a1 1 0 1 1-2 0a1 1 0 1 1 2 0M13 5.5a1 1 0 1 1-2 0a1 1 0 1 1 2 0M19 5.5a1 1 0 1 1-2 0a1 1 0 1 1 2 0M7 12a1 1 0 1 1-2 0a1 1 0 1 1 2 0M13 12a1 1 0 1 1-2 0a1 1 0 1 1 2 0M19 12a1 1 0 1 1-2 0a1 1 0 1 1 2 0M7 18.5a1 1 0 1 1-2 0a1 1 0 1 1 2 0M13 18.5a1 1 0 1 1-2 0a1 1 0 1 1 2 0M19 18.5a1 1 0 1 1-2 0a1 1 0 1 1 2 0"),
    /** Which way a call went: an arrow in, an arrow out. */
    CALL_IN("M18.5 5.5 6 18M6 9v9h9"),
    CALL_OUT("M5.5 18.5 18 6M9 6h9v9"),
    PULSE("M3 12h4l2.5-6 5 12 2.5-6h4"),
    ROAD("M8.5 3 4 21M15.5 3 20 21M12 4v3M12 10.5v3M12 17v3"),
    TV("M5 5h14a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2zM8.5 21h7M10 8.8v5.4l4.6-2.7z"),
    SETTINGS("M15 12a3 3 0 1 1-6 0a3 3 0 1 1 6 0M12 2v3M12 19v3M4.9 4.9 7 7M17 17l2.1 2.1M2 12h3M19 12h3M4.9 19.1 7 17M17 7l2.1-2.1"),
    CLIMATE("M12 2v20M4.9 6l14.2 12M4.9 18 19.1 6"),
    SUN("M16 12a4 4 0 1 1-8 0a4 4 0 1 1 8 0M12 2v2M12 20v2M4.9 4.9l1.4 1.4M17.7 17.7l1.4 1.4M2 12h2M20 12h2M4.9 19.1l1.4-1.4M17.7 6.3l1.4-1.4"),
    TAILGATE(CarIcons.TRUNK, filled = true),
    SCREEN("M3.5 5h17a1.5 1.5 0 0 1 1.5 1.5v9a1.5 1.5 0 0 1-1.5 1.5h-17A1.5 1.5 0 0 1 2 15.5v-9A1.5 1.5 0 0 1 3.5 5zM8 21h8M12 17v4"),
    LOCK(CarIcons.LOCK, filled = true),
    UNLOCK(CarIcons.UNLOCK, filled = true),
    WINDOWS(CarIcons.WINDOW, filled = true),
    BOLT("M13 2 5 14h6l-1 8 8-12h-6z"),
    /** A charging plug and its cable: the Charge tab, distinct from Battery's bolt. */
    PLUG(CarIcons.PLUG, filled = true),
    /** A route between two points: the Route planner tab. */
    ROUTE("M7.5 18.5a2 2 0 1 1-4 0a2 2 0 1 1 4 0M20.5 5.5a2 2 0 1 1-4 0a2 2 0 1 1 4 0M7.5 18.5h8a3.25 3.25 0 0 0 0-6.5h-7a3.25 3.25 0 0 1 0-6.5h8"),
    SEARCH("M18 11a7 7 0 1 1-14 0a7 7 0 1 1 14 0M20 20l-4-4"),
    STORE("M5 8h14l-1.2 11.2a1 1 0 0 1-1 .8H7.2a1 1 0 0 1-1-.8zM9 8V6.5a3 3 0 0 1 6 0V8"),
    TURN_RIGHT("M7 20v-7a4 4 0 0 1 4-4h7M14 5l4 4-4 4"),
    PLAY("M7 4v16l13-8z", filled = true),
    PAUSE("M7 5h3.5v14H7zM13.5 5H17v14h-3.5z", filled = true),
    PREV("M6 5h2v14H6zM20 5v14L9 12z", filled = true),
    NEXT("M16 5h2v14h-2zM4 5v14l11-7z", filled = true),
    /** Quick settings (ui/QuickSettings.kt): Wi-Fi, Bluetooth, Do not disturb, media volume. */
    WIFI("M2.5 9.2a14 14 0 0 1 19 0M5.6 12.6a9.5 9.5 0 0 1 12.8 0M8.8 16a5 5 0 0 1 6.4 0M12 19.6v.1"),
    BLUETOOTH("M7 7.5l10 9-5 4.5V3l5 4.5-10 9"),
    MOON("M20 14.5A8.5 8.5 0 1 1 9.5 4a6.8 6.8 0 0 0 10.5 10.5z"),
    VOLUME("M4 9.5h3.5L12 5.5v13l-4.5-4H4zM15.5 9a4 4 0 0 1 0 6M18.5 6.5a7.5 7.5 0 0 1 0 11"),
    /** Quick settings' "Appearance" on Auto: a disc half shaded (by the sun). */
    DAY_NIGHT("M21 12a9 9 0 1 1-18 0a9 9 0 1 1 18 0M12 3v18M12 7h7M12 11h9M12 15h8"),
    /** Quick settings' Settings tile: sliders, clearly not the brightness sun at tile size. */
    TUNE("M3 6h11M18 6h3M3 12h3M10 12h11M3 18h13M20 18h1M16 3.5v5M8 9.5v5M18 15.5v5"),
    /** The dock strip (ui/DockStrip.kt): climate AUTO (an "A" over a small fan arc). */
    AUTO("M6 18 12 5l6 13M8.4 13h7.2M5 21h14"),
    /** The dock strip: defrost. */
    DEFROST(CarIcons.FRONT_DEFROST, filled = true),
    /** The dock strip: FiPilot's speed warning (a gauge). */
    GAUGE("M4 17a8 8 0 1 1 16 0M12 17l3.5-4.5M7.5 12.5l-1-.8M12 9V8M16.5 12.5l1-.8"),
    /** The dock strip: the dashcam (a camera). */
    CAMERA("M4 7.5h3l1.5-2h7l1.5 2h3a1 1 0 0 1 1 1V18a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V8.5a1 1 0 0 1 1-1zM15.5 13a3.5 3.5 0 1 1-7 0a3.5 3.5 0 1 1 7 0"),
    /** Apps, "Arrange" (ui/AppsArrange.kt): an app that comes first, and one that is shown or hidden. */
    STAR("M12 3.4l2.7 5.5 6 .9-4.4 4.2 1.1 6L12 17.1 6.6 20l1.1-6-4.4-4.2 6-.9z"),
    STAR_ON("M12 3l2.8 5.7 6.3.9-4.6 4.4 1.1 6.3L12 17.3 6.4 20.3l1.1-6.3-4.6-4.4 6.3-.9z", filled = true),
    EYE("M2.5 12Q7 5.5 12 5.5T21.5 12Q17 18.5 12 18.5T2.5 12M15 12a3 3 0 1 1-6 0a3 3 0 1 1 6 0"),
    EYE_OFF("M2.5 12Q7 5.5 12 5.5T21.5 12Q17 18.5 12 18.5T2.5 12M5.5 4l13 16"),
    /** Media's music apps (ui/MusicAppsRow.kt): add one, take one off. */
    PLUS("M12 4.5v15M4.5 12h15"),
    CLOSE("M6.5 6.5l11 11M17.5 6.5l-11 11"),
    /** The dock strip: Fisker's 3D car view (two circular arrows). */
    ROTATE("M4.5 11a7.5 7.5 0 0 1 13.4-3.8M19.5 13a7.5 7.5 0 0 1-13.4 3.8M18.5 3.5v4h-4M5.5 20.5v-4h4"),
    /** Settings' start page (ui/SettingsStart.kt), drawn for it: the SVGs are in android/icons/settings (CC0 1.0). */
    HELP("M21 12A9 9 0 1 1 3 12A9 9 0 0 1 21 12Z M9.4 8.5C9.4 7.05 10.5 6.2 12 6.2C13.6 6.2 14.7 7.15 14.7 8.55C14.7 10.6 12 10.7 12 12.9 M12 16.5v.06"),
    LOOK("M7.5 3H16.5A2 2 0 0 1 18.5 5V19A2 2 0 0 1 16.5 21H7.5A2 2 0 0 1 5.5 19V5A2 2 0 0 1 7.5 3Z M13.8 7.15C10.5 6.9 8.2 9.1 8.2 12.05C8.2 15 10.6 17 13.4 16.7C14.6 16.55 15.5 15.95 16.05 15.05C12.65 15.55 10.7 12.5 11.8 9.55C12.2 8.5 12.9 7.75 13.8 7.15Z"),
    DOCK("M7.5 8.5H16.5A4.5 4.5 0 0 1 16.5 17.5H7.5A4.5 4.5 0 0 1 7.5 8.5Z M7.5 11.5V14.5M12 11.5V14.5M16.5 11.5V14.5"),
    SEAT("M16.2 4H18.8Q21 4 20.4 6.2L17.4 18.9Q16.95 21 14.9 21H5.6A2.6 2.6 0 0 1 5.6 15.8H11.7L14.1 5.8Q14.5 4 16.2 4Z M8 3.2C11 5.8 5.2 7.6 7.8 10.4L8.5 11.2"),
    WHEEL(CarIcons.WHEEL, filled = true),
    ROUTE_CHARGE("M6.7 19A1.8 1.8 0 1 1 3.1 19A1.8 1.8 0 0 1 6.7 19Z M6.7 19H11.9C15.6 19 15.6 13.7 11.9 13.7H8.6C5.1 13.7 5.1 8.4 8.6 8.4H10.6 M18.8 3 13.7 10H17.5L16.5 15 21 7.9H17.8L18.8 3Z"),
    VOICE("M9 5A3 3 0 0 1 12 8V13A3 3 0 0 1 6 13V8A3 3 0 0 1 9 5Z M3 11.5V13A6 6 0 0 0 15 13V11.5M9 19V21M6 21H12 M18.2 3.2Q18.6 5.6 21 6Q18.6 6.4 18.2 8.8Q17.8 6.4 15.4 6Q17.8 5.6 18.2 3.2Z"),
    PERSON("M16.2 7.5A4.2 4.2 0 1 1 7.8 7.5A4.2 4.2 0 0 1 16.2 7.5Z M3.8 21V19.6C3.8 15.9 7 14 12 14S20.2 15.9 20.2 19.6V21Z"),
    /** The car from the front (OV Oops' menu); [CAR_SIGNAL] is the same with its waves. */
    CAR_FRONT("M5 11 6.9 6.6Q7.3 5.6 8.4 5.6H15.6Q16.7 5.6 17.1 6.6L19 11 M6.3 11H17.7A3.3 3.3 0 0 1 21 14.3V18Q21 19 20 19H18Q17 19 17 18V17.1H7V18Q7 19 6 19H4Q3 19 3 18V14.3A3.3 3.3 0 0 1 6.3 11Z M6.4 14.2H8.2M15.8 14.2H17.6"),
    CAR_SIGNAL("M7.4 4.9Q12 1.1 16.6 4.9M9.6 7.1Q12 5.2 14.4 7.1 M5 13 6.7 10.8Q7.1 10 8.2 10H15.8Q16.9 10 17.3 10.8L19 13 M6.3 13H17.7A3.3 3.3 0 0 1 21 16.3V20Q21 21 20 21H18Q17 21 17 20V19.1H7V20Q7 21 6 21H4Q3 21 3 20V16.3A3.3 3.3 0 0 1 6.3 13Z"),
    UPDATE("M20.8 14A9 9 0 1 1 19.6 7.1L20.1 8.3 M15.4 6.1 20.1 8.3 21 3.3 M12 8v.06M12 11.2V16"),
    WRENCH("M20.2 4.4 17.3 7.3Q16.2 8.4 15.1 7.3L14.7 6.9Q13.6 5.8 14.7 4.7L16.3 3.1C12.4 2.3 9.3 5.4 10.1 9.1L3.8 15.4A3.3 3.3 0 0 0 8.5 20.1L14.8 13.8C18.5 14.6 21.6 11.5 20.8 7.6Z"),
    CHEVRON_LEFT("M15.5 5.5 9 12 15.5 18.5"),
    CHEVRON_RIGHT("M8.5 5.5 15 12 8.5 18.5"),
    /** Short messages (message/MessageRules.kt): something to know, something that worked, something that didn't; camping mode; a file or an update. */
    INFO("M21 12a9 9 0 1 1-18 0a9 9 0 1 1 18 0M12 11.2v5.3M12 7.7v.1"),
    CHECK("M4.5 12.8l4.8 4.7L19.5 7"),
    DONE("M21 12a9 9 0 1 1-18 0a9 9 0 1 1 18 0M7.8 12.4l3 3 5.6-6"),
    WARNING("M12 4 21 19.5H3zM12 10v4.3M12 16.9v.1"),
    TENT("M12 5.5 3 19.5h18zM12 12.5 8.2 19.5M12 12.5l3.8 7M12 5.5l-1.4-2.2M12 5.5l1.4-2.2"),
    DOWNLOAD("M12 3.5v11.5M7.2 10.4 12 15l4.8-4.6M4.5 19.8h15"),
    /** What is paired over Bluetooth (ui/BluetoothPanel.kt): any phone, an iPhone, one with Android, a screen in a car. */
    MOBILE("M8 2.5h8a2 2 0 0 1 2 2v15a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2v-15a2 2 0 0 1 2-2zM11 18.6h2"),
    MOBILE_IPHONE("M8 2.5h8a2 2 0 0 1 2 2v15a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2v-15a2 2 0 0 1 2-2zM10.8 5.2h2.4a.4.4 0 0 1 0 .8h-2.4a.4.4 0 0 1 0-.8zM9.8 18.8h4.4"),
    MOBILE_ANDROID("M8 2.5h8a2 2 0 0 1 2 2v15a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2v-15a2 2 0 0 1 2-2zM9 14a3 3 0 0 1 6 0zM10.2 11.4 9.3 9.8M13.8 11.4l.9-1.6"),
    /** Pulse, the screen: its square wave, always yellow. */
    PULSE_UNIT("M0.00 11.34L6.98 11.34L6.98 4.64L14.49 4.64L14.49 16.75L16.74 16.75L16.74 11.34L23.97 11.34L23.97 13.94L19.35 13.94L19.35 19.36L11.88 19.36L11.88 7.25L9.58 7.25L9.58 13.94L0.00 13.94z", filled = true),
    CAR_UNIT("M4.5 4h15A1.5 1.5 0 0 1 21 5.5V18.5A1.5 1.5 0 0 1 19.5 20H4.5A1.5 1.5 0 0 1 3 18.5V5.5A1.5 1.5 0 0 1 4.5 4zM7.5 15.5V12.5L9 8.5h6l1.5 4v3zM7.5 12.5h9M9 15.5v1.300M15 15.5v1.300"),
    RESTART("M19.5 12a7.5 7.5 0 1 1-2.2-5.3L19.5 9M19.5 4.5V9H15"),
    /** Before the names in Settings (ui/SettingSigns.kt), drawn for them. */
    POWER("M12 3.5v8M7.2 6.6a7.5 7.5 0 1 0 9.6 0"),
    BATTERY("M5 7.5h11.5a2 2 0 0 1 2 2v5a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-5a2 2 0 0 1 2-2zM21.3 10.8v2.4M7 10.8v2.4M10.8 10.8v2.4"),
    BATTERY_12V("M5 8h14a1.5 1.5 0 0 1 1.5 1.5V17.5A1.5 1.5 0 0 1 19 19H5A1.5 1.5 0 0 1 3.5 17.5V9.5A1.5 1.5 0 0 1 5 8zM6 8V5.5H9.5V8M14.5 8V5.5H18V8M6.5 13.5H10M14 13.5H17.5M15.75 11.75V15.25"),
    TIRE("M6.5 4.5C3.8 8.5 3.8 13 6.5 17H17.5C20.2 13 20.2 8.5 17.5 4.5M12 5.5V10.8M12 13.9v.1M8.5 17V19.8M12 17V19.8M15.5 17V19.8"),
    GLOBE("M21 12a9 9 0 1 1-18 0a9 9 0 1 1 18 0M3.5 9.2H20.5M3.5 14.8H20.5M12 3C7.2 8 7.2 16 12 21C16.8 16 16.8 8 12 3"),
    MAP("M3.5 6.5 9 4 15 6.5 20.5 4V17.5L15 20 9 17.5 3.5 20zM9 4V17.5M15 6.5V20"),
    PIN("M12 21C7.5 16 5.2 12.7 5.2 9.8a6.8 6.8 0 0 1 13.6 0C18.8 12.7 16.5 16 12 21zM14.5 9.8a2.5 2.5 0 1 1-5 0a2.5 2.5 0 1 1 5 0"),
    PALETTE("M12 3a9 9 0 0 0 0 18C13.5 21 14.2 20 13.8 18.7C13.3 17.1 14.2 15.8 15.9 15.8H18.2C19.9 15.8 21 14.4 21 12.3C21 7 17 3 12 3zM7.3 12.6v.1M9.3 8.2v.1M14 7.3v.1M17.2 10.9v.1"),
    FONT("M2.8 18.5 7.8 6 12.8 18.5M4.6 14.2H11M20.8 12V18.5M20.8 15.25a2.9 3.25 0 1 1-5.8 0a2.9 3.25 0 1 1 5.8 0"),
    RULER("M3.5 8H20.5A.5.5 0 0 1 21 8.5V15.5A.5.5 0 0 1 20.5 16H3.5A.5.5 0 0 1 3 15.5V8.5A.5.5 0 0 1 3.5 8zM6.6 8V11M10.2 8V12.3M13.8 8V11M17.4 8V12.3"),
    CLOCK("M21 12a9 9 0 1 1-18 0a9 9 0 1 1 18 0M12 7V12.2L15.5 14.2"),
    KEY_LIGHT("M9.5 8h5a1.5 1.5 0 0 1 1.5 1.5v5a1.5 1.5 0 0 1-1.5 1.5h-5A1.5 1.5 0 0 1 8 14.5v-5A1.5 1.5 0 0 1 9.5 8zM12 2.5V4.5M12 19.5V21.5M2.5 12H4.5M19.5 12H21.5M5 5 6.2 6.2M17.8 17.8 19 19M5 19 6.2 17.8M17.8 6.2 19 5"),
    LAMP("M9 17V15.8C9 14.8 8.4 14.1 7.7 13.3a6 6 0 1 1 8.6 0C15.6 14.1 15 14.8 15 15.8V17zM9.8 20.5H14.2"),
    PRICE("M3.5 4.5V11.3L12.3 20.1a1.4 1.4 0 0 0 2 0L20.1 14.3a1.4 1.4 0 0 0 0-2L11.3 3.5H4.5a1 1 0 0 0-1 1zM8 8v.1"),
    IMAGE("M5 4.5H19A1.5 1.5 0 0 1 20.5 6V18A1.5 1.5 0 0 1 19 19.5H5A1.5 1.5 0 0 1 3.5 18V6A1.5 1.5 0 0 1 5 4.5zM3.8 16.5 8.5 11.8 12.5 15.8 15.2 13.3 20.2 17.8M15.8 8.7v.1"),
    GIFT("M4.8 11.5V20H19.2V11.5M3.5 7.5H20.5V11.5H3.5zM12 7.5V20M12 7.5C9 7.5 6.9 6 7.6 4.3S11 3.6 12 7.5C13 3.6 15.7 2.6 16.4 4.3S15 7.5 12 7.5"),
    FILE("M6.5 3H14L18.5 7.5V19A2 2 0 0 1 16.5 21H6.5A2 2 0 0 1 4.5 19V5A2 2 0 0 1 6.5 3zM14 3V7.5H18.5M11.5 17.5V11.8M8.9 14.2 11.5 11.6 14.1 14.2"),
    SIGNAL("M5 19V16M9.7 19V12.8M14.3 19V9.3M19 19V5.5"),
    /** The car from above, its glass roof in the middle. */
    ROOF("M8.8 2.8H15.2A3.2 3.2 0 0 1 18.4 6V18A3.2 3.2 0 0 1 15.2 21.2H8.8A3.2 3.2 0 0 1 5.6 18V6A3.2 3.2 0 0 1 8.8 2.8zM9 8.5H15V16.5H9zM5.6 7.5 3.8 8.5M18.4 7.5 20.2 8.5"),
    LIST("M8.5 6H20.5M8.5 12H20.5M8.5 18H20.5M4 6v.1M4 12v.1M4 18v.1"),
    BELL("M6.5 16.5V10.3a5.5 5.5 0 0 1 11 0V16.5L19 18H5zM10.3 21H13.7M12 4.8V3"),
    CHAT("M5.5 4.5H18.5A2 2 0 0 1 20.5 6.5V14.5A2 2 0 0 1 18.5 16.5H11L6.5 20.5V16.5H5.5A2 2 0 0 1 3.5 14.5V6.5A2 2 0 0 1 5.5 4.5z"),
    SPARK("M12 3Q12.9 11.1 21 12Q12.9 12.9 12 21Q11.1 12.9 3 12Q11.1 11.1 12 3z"),
    FLASK("M9.3 3.5H14.7M10.3 3.5V9.5L5 18.7a1.4 1.4 0 0 0 1.2 2.1H17.8A1.4 1.4 0 0 0 19 18.7L13.7 9.5V3.5M7.8 15.3H16.2"),
    /** The car's radio, and only that: a station without a logo. */
    RADIO("M4.95,7.83L17.35,2.33A0.625,0.625 0 0 1 17.85,3.47L5.45,8.97A0.625,0.625 0 0 1 4.95,7.83ZM3.9,8H18.9A2.5,2.5 0 0 1 21.4,10.5V19.1A2.5,2.5 0 0 1 18.9,21.6H3.9A2.5,2.5 0 0 1 1.4,19.1V10.5A2.5,2.5 0 0 1 3.9,8ZM21.4,10.4A1.2,1.2 0 0 1 22.6,11.6V13.6A1.2,1.2 0 0 1 21.4,14.8ZM7.1,11.7A1.5,1.5 0 0 0 4.1,11.7A1.5,1.5 0 0 0 7.1,11.7ZM10.4,10.3A1.4,1.4 0 0 0 10.4,13.1H13.4V10.3ZM14.6,10.3V13.1H18.2A1.4,1.4 0 0 0 18.2,10.3ZM4.8,15A0.7,0.7 0 0 0 4.1,15.7V18.7A0.7,0.7 0 0 0 4.8,19.4H4.8A0.7,0.7 0 0 0 5.5,18.7V15.7A0.7,0.7 0 0 0 4.8,15ZM7.5,15A0.7,0.7 0 0 0 6.8,15.7V18.7A0.7,0.7 0 0 0 7.5,19.4H7.5A0.7,0.7 0 0 0 8.2,18.7V15.7A0.7,0.7 0 0 0 7.5,15ZM10.2,15A0.7,0.7 0 0 0 9.5,15.7V18.7A0.7,0.7 0 0 0 10.2,19.4H10.2A0.7,0.7 0 0 0 10.9,18.7V15.7A0.7,0.7 0 0 0 10.2,15ZM18.9,17.2A2.5,2.5 0 0 0 13.9,17.2A2.5,2.5 0 0 0 18.9,17.2Z", filled = true, wound = true),
    ;

    /** Made when it is first drawn: the plain unit tests name icons and tabs without Android's graphics. */
    val path: Path by lazy(LazyThreadSafetyMode.PUBLICATION) {
        PathParser().parsePathString(d).toPath().also {
            if (filled && !wound) it.fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
            // the Ocean is long and low: a little larger than the others, or it looks small beside them
            if (d == CarIcons.CAR) it.asAndroidPath().transform(android.graphics.Matrix().apply { setScale(1.22f, 1.22f, 12f, 12f) })
        }
    }
}

@Composable
fun Icon(icon: NovaIcon, color: Color, size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val s = this.size.minDimension / 24f
        drawPath(atSize(icon.path, s), color, style = if (icon.filled) Fill else Stroke(1.8f * s, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

private data class AtSize(val path: Path, val by: Float)
private val sized by lazy { android.util.LruCache<AtSize, Path>(128) }

/**
 * [path] made [by] times as large, kept for the next time. Android 8 makes pixels of a path at the size its own numbers have and then
 * stretches those by what the canvas is scaled: an icon of 24 units came out with steps at its edges. So the path itself is made as
 * large as it is seen, and the canvas isn't scaled.
 */
internal fun atSize(path: Path, by: Float): Path {
    if (by == 1f) return path
    val key = AtSize(path, by)
    return sized.get(key) ?: Path().also { to ->
        path.asAndroidPath().transform(android.graphics.Matrix().apply { setScale(by, by) }, to.asAndroidPath()); sized.put(key, to)
    }
}
