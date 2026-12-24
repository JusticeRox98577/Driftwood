package org.oceanlive.nova.ui

/**
 * Every section of Settings. [id] is its name for good: links, Help's buttons ("settings:wifi"), the search and what the
 * screen remembers go by it, so [title], the words on the screen, can change without breaking any of them. An id is
 * never changed or used again for something else (SettingsSectionTest has the list).
 * [outer]: the section this one sits in. [dev]: it is on the Developer tools page.
 */
enum class SettingsSection(val id: String, val title: String, val outer: SettingsSection? = null, val dev: Boolean = false) {
    // Settings
    DEMO("demo", "Demo"),
    SCREEN("screen", "Screen"),
    DRIFTWOOD_LINK("driftwood-link", "Driftwood link"),
    THIS_DRIFTWOOD("this-driftwood", "This Driftwood"),
    CAR_DATA("car-data", "Car data"),
    ADAPTER("adapter", "Adapter", outer = CAR_DATA),
    OBD_BATTERY("obd-battery", "Battery", outer = CAR_DATA),
    FAULT_CODES("fault-codes", "Fault code descriptions"),
    DRIVER_DISPLAY("driver-display", "Driver display"),
    DRIVING("driving", "Driftwood while driving"),
    START_WITH_CAR("start-with-car", "Start with the car"),
    BACKGROUND_APPS("background-apps", "Close apps in the background"),
    HEATED_SEATS("heated-seats", "Automatic heated seats"),
    CAMPING("camping", "Camping mode"),
    CAR_BUTTONS("car-buttons", "Car buttons"),
    FISKER_LAUNCHER("fisker-launcher", "Fisker's launcher"),
    CHARGING("charging", "Charging"),
    TIRES("tires", "Tires"),
    ABRP("abrp", "ABRP live data"),
    PROFILES("profiles", "Profiles"),
    THEME("theme", "Theme"),
    MOTION("motion", "Motion effects"),
    ROAD_VIEW("road-view", "Road view"),
    QUICK_SETTINGS("quick-settings", "Quick settings"),
    MEDIA("media", "Media"),
    CAR_SCREEN("car-screen", "Show on the car's screen"),
    WIFI("wifi", "Wi-Fi"),
    DRIVING_SIDE("driving-side", "Driving side"),
    DOCK_POSITION("dock-position", "Dock position"),
    DOCK_TABS("dock-tabs", "Dock tabs"),
    DOCK_SHORTCUTS("dock-shortcuts", "Dock shortcuts"),
    BATTERY_12V("battery-12v", "12 V battery"),
    TRIPS("trips", "Trips"),
    CHARGERS("chargers", "Chargers"),
    VOICE("voice", "Voice"),
    COPILOT("copilot", "Copilot"),
    MAP("map", "Map"),
    ROUTE_PLANNER("route-planner", "Route planner"),
    UPDATES("updates", "Updates"),
    ABOUT("about", "About"),
    DASHCAM("dashcam", "Dashcam (test)"),
    DEVELOPER_TOOLS("developer-tools", "Developer tools"),

    // Developer tools: on a page of their own
    REMOTE_DIAGNOSTICS("remote-diagnostics", "Remote diagnostics", dev = true),
    ADB_TO_COMPUTER("adb-to-computer", "ADB to my computer", dev = true),
    ADB("adb", "ADB on this car", dev = true),
    CAR_CONTROLS("car-controls", "Car controls (test)", dev = true),
    CLIMATE_CHECK("climate-check", "Climate check", dev = true),
    MEDIA_SOURCES("media-sources", "Media sources check", dev = true),
    HOME_SCREEN("home-screen", "Home screen", dev = true),
    STREAM_TEST("stream-test", "Stream test (Driftwood Box)", dev = true),
    NEWER_ANDROID("newer-android", "Newer Android check", dev = true),
    APP_CRASHES("app-crashes", "App crashes", dev = true),
    MEMORY("memory", "Memory", dev = true),
    APP_LIBRARY("app-library", "App library", dev = true),
    INSTALL_APP("install-app", "Install an app", dev = true),
    COMMANDS("commands", "Commands", dev = true),
    BOOT_LOCK("boot-lock", "Boot lock", dev = true),
    BACK_BUTTON("back-button", "Back button", dev = true),
    SYSTEM_SCREENS("system-screens", "System screens", dev = true),
    NETWORK_CHECK("network-check", "Network check", dev = true),
    CAR_PROBE("car-probe", "Car probe", dev = true),
    VHAL("vhal", "Car data (VHAL)", dev = true),
    PERFORMANCE("performance", "Performance", dev = true),
    ;

    companion object {
        private val byId = entries.associateBy { it.id }

        /** The section with this id; null when this version has none (its button is left out). */
        fun of(id: String): SettingsSection? = byId[id]
    }
}
