package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The ids of Settings' sections: Help's buttons, links and the search go by them. */
class SettingsSectionTest {
    /** Written out on purpose: a new title never touches this list, and a new section adds its id at the end. */
    private val ids = listOf(
        "demo", "screen", "driftwood-link", "this-driftwood", "car-data", "adapter",
        "obd-battery", "fault-codes", "driver-display", "driving", "start-with-car", "background-apps",
        "heated-seats", "camping", "car-buttons", "fisker-launcher", "charging", "tires",
        "abrp", "profiles", "theme", "motion", "road-view", "quick-settings",
        "media", "car-screen", "wifi", "driving-side", "dock-position", "dock-tabs",
        "dock-shortcuts", "battery-12v", "trips", "chargers", "voice", "copilot",
        "map", "route-planner", "updates", "about", "dashcam", "developer-tools",
        "remote-diagnostics", "adb-to-computer", "adb", "car-controls", "climate-check", "media-sources",
        "home-screen", "stream-test", "newer-android", "app-crashes", "memory", "app-library",
        "install-app", "commands", "boot-lock", "back-button", "system-screens", "network-check",
        "car-probe", "vhal", "performance",
    )

    @Test fun theIdsStayWhatTheyAre() = assertEquals(ids.sorted(), SettingsSection.entries.map { it.id }.sorted())

    @Test fun oneSectionForEachId() {
        assertEquals(SettingsSection.entries.size, SettingsSection.entries.distinctBy { it.id }.size)
        for (s in SettingsSection.entries) {
            assertEquals(s, SettingsSection.of(s.id))
            assertTrue(s.id, Regex("[a-z0-9]+(-[a-z0-9]+)*").matches(s.id))
        }
        assertNull(SettingsSection.of("no-such-section"))
    }

    /** Nothing goes by a section's title: the sources never look one up by it. */
    @Test fun noCodeNamesASectionByItsTitle() {
        val calls = Regex("(?:SettingsFocus\\.(?:request|isFor|isInside|takeThen)|SettingsSections\\.shown|(?<!\\w)Group|Tab\\.SETTINGS,)\\(?\\s*\"(?!help\")")
        val found = java.io.File("src/main/java").walkTopDown().filter { it.extension == "kt" }
            .flatMap { f -> f.readLines().filter { calls.containsMatchIn(it) }.map { "${f.name}: ${it.trim()}" } }.toList()
        assertEquals(emptyList<String>(), found)
    }
}
