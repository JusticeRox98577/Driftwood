package org.oceanlive.nova.ui

/** The pages of Settings, in the order of its start page (ui/SettingsStart.kt). [id] never changes, [title] may. */
enum class SettingsCategory(val id: String, val title: String) {
    LOOK("look", "Look and screen"),
    DOCK("dock", "Dock and car buttons"),
    CLIMATE("climate", "Climate and comfort"),
    DRIVING("driving", "Driving and start-up"),
    NAVIGATION("navigation", "Navigation and charging"),
    VOICE("voice", "Voice and copilot"),
    DRIVERS("drivers", "Drivers"),
    CAR("car", "Car and connections"),
    UPDATES("updates", "Updates and about"),
    /** Last, and only while Developer options are on. */
    DEVELOPER("developer", "Developer tools"),
    ;

    companion object {
        fun of(id: String?): SettingsCategory? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Every section of Settings. [id] is its name for good: links, Help's buttons ("settings:wifi"), the search and what the
 * screen remembers go by it, so [title], the words on the screen, can change without breaking any of them. An id is
 * never changed or used again for something else (SettingsSectionTest has the list).
 * [category]: the page it is on, the same on every platform. [says]: what the start page says is in it, in the category's
 * line; empty when it needs no mention. [outer]: the section this one sits in.
 */
enum class SettingsSection(val id: String, val title: String, val category: SettingsCategory, val says: String = "",
                           val outer: SettingsSection? = null) {
    DEMO("demo", "Demo", SettingsCategory.CAR, "demo mode"),
    SCREEN("screen", "Screen", SettingsCategory.DRIVING, "what shows at start"),
    DRIFTWOOD_LINK("driftwood-link", "Driftwood link", SettingsCategory.CAR),
    THIS_DRIFTWOOD("this-driftwood", "This Driftwood", SettingsCategory.CAR, "this Driftwood"),
    CAR_DATA("car-data", "Car data", SettingsCategory.CAR, "car data"),
    ADAPTER("adapter", "Adapter", SettingsCategory.CAR, outer = CAR_DATA),
    OBD_BATTERY("obd-battery", "Battery", SettingsCategory.CAR, outer = CAR_DATA),
    FAULT_CODES("fault-codes", "Fault code descriptions", SettingsCategory.CAR, "fault codes"),
    DRIVER_DISPLAY("driver-display", "Driver display", SettingsCategory.NAVIGATION, "driver display"),
    DRIVING("driving", "Driftwood while driving", SettingsCategory.DRIVING, "staying on screen in Drive, climate strip"),
    START_WITH_CAR("start-with-car", "Start with the car", SettingsCategory.DRIVING, "apps at start"),
    BACKGROUND_APPS("background-apps", "Close apps in the background", SettingsCategory.DRIVING, "background apps"),
    HEATED_SEATS("heated-seats", "Automatic heated seats", SettingsCategory.CLIMATE, "heated seats"),
    CAMPING("camping", "Camping mode", SettingsCategory.CLIMATE, "camping mode"),
    CAR_BUTTONS("car-buttons", "Car buttons", SettingsCategory.DOCK, "car buttons"),
    FISKER_LAUNCHER("fisker-launcher", "Fisker's launcher", SettingsCategory.DRIVING, "Fisker's launcher"),
    CHARGING("charging", "Charging", SettingsCategory.NAVIGATION, "charging"),
    TIRES("tires", "Tires", SettingsCategory.CAR, "tires"),
    ABRP("abrp", "ABRP live data", SettingsCategory.NAVIGATION, "ABRP"),
    PROFILES("profiles", "Profiles", SettingsCategory.DRIVERS, "profiles, who's driving"),
    THEME("theme", "Theme", SettingsCategory.LOOK, "theme"),
    MOTION("motion", "Motion effects", SettingsCategory.LOOK, "moving background"),
    ROAD_VIEW("road-view", "Road view", SettingsCategory.LOOK, "road view"),
    QUICK_SETTINGS("quick-settings", "Quick settings", SettingsCategory.DOCK, "quick settings"),
    MEDIA("media", "Media", SettingsCategory.LOOK, "cover art"),
    CAR_SCREEN("car-screen", "Show on the car's screen", SettingsCategory.CAR),
    WIFI("wifi", "Wi-Fi", SettingsCategory.CAR, "Wi-Fi"),
    DRIVING_SIDE("driving-side", "Driving side", SettingsCategory.DOCK, "driving side"),
    DOCK_POSITION("dock-position", "Dock position", SettingsCategory.DOCK, "dock position"),
    DOCK_TABS("dock-tabs", "Dock tabs", SettingsCategory.DOCK, "dock tabs"),
    DOCK_SHORTCUTS("dock-shortcuts", "Dock shortcuts", SettingsCategory.DOCK, "shortcuts"),
    BATTERY_12V("battery-12v", "12 V battery", SettingsCategory.CAR, "12 V battery"),
    TRIPS("trips", "Trips", SettingsCategory.NAVIGATION, "trips"),
    CHARGERS("chargers", "Chargers", SettingsCategory.NAVIGATION, "chargers"),
    VOICE("voice", "Voice", SettingsCategory.VOICE, "voice commands, answers, microphone"),
    COPILOT("copilot", "Copilot", SettingsCategory.VOICE, "copilot"),
    MAP("map", "Map", SettingsCategory.LOOK, "map colours"),
    ROUTE_PLANNER("route-planner", "Route planner", SettingsCategory.NAVIGATION, "route planner"),
    UPDATES("updates", "Updates", SettingsCategory.UPDATES, "updates"),
    ABOUT("about", "About", SettingsCategory.UPDATES, "version, credits"),
    DASHCAM("dashcam", "Dashcam (test)", SettingsCategory.DEVELOPER, "dashcam"),
    DEVELOPER_TOOLS("developer-tools", "Developer tools", SettingsCategory.UPDATES),

    // Developer tools' own
    REMOTE_DIAGNOSTICS("remote-diagnostics", "Remote diagnostics", SettingsCategory.DEVELOPER, "ADB, car checks, tests and uploads"),
    ADB_TO_COMPUTER("adb-to-computer", "ADB to my computer", SettingsCategory.DEVELOPER),
    ADB("adb", "ADB on this car", SettingsCategory.DEVELOPER),
    CAR_CONTROLS("car-controls", "Car controls (test)", SettingsCategory.DEVELOPER),
    CLIMATE_CHECK("climate-check", "Climate check", SettingsCategory.DEVELOPER),
    MEDIA_SOURCES("media-sources", "Media sources check", SettingsCategory.DEVELOPER),
    HOME_SCREEN("home-screen", "Home screen", SettingsCategory.DEVELOPER),
    STREAM_TEST("stream-test", "Stream test (Driftwood Box)", SettingsCategory.DEVELOPER),
    NEWER_ANDROID("newer-android", "Newer Android check", SettingsCategory.DEVELOPER),
    APP_CRASHES("app-crashes", "App crashes", SettingsCategory.DEVELOPER),
    MEMORY("memory", "Memory", SettingsCategory.DEVELOPER),
    APP_LIBRARY("app-library", "App library", SettingsCategory.DEVELOPER),
    INSTALL_APP("install-app", "Install an app", SettingsCategory.DEVELOPER),
    COMMANDS("commands", "Commands", SettingsCategory.DEVELOPER),
    BOOT_LOCK("boot-lock", "Boot lock", SettingsCategory.DEVELOPER),
    BACK_BUTTON("back-button", "Back button", SettingsCategory.DEVELOPER),
    SYSTEM_SCREENS("system-screens", "System screens", SettingsCategory.DEVELOPER),
    NETWORK_CHECK("network-check", "Network check", SettingsCategory.DEVELOPER),
    CAR_PROBE("car-probe", "Car probe", SettingsCategory.DEVELOPER),
    VHAL("vhal", "Car data (VHAL)", SettingsCategory.DEVELOPER),
    PERFORMANCE("performance", "Performance", SettingsCategory.DEVELOPER),
    ;

    companion object {
        private val byId = entries.associateBy { it.id }

        /** The section with this id; null when this version has none (its button is left out). */
        fun of(id: String): SettingsSection? = byId[id]
    }
}
