package org.oceanlive.nova.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HelpContentTest {
    /** Tab and its icons need Android's graphics: this loads them, whichever test runs first. */
    @get:org.junit.Rule val paparazzi = app.cash.paparazzi.Paparazzi()

    private val sample = """
        {"version":1,"title":"Driftwood guide","sections":[
         {"id":"voice","title":"Voice commands","entries":[
          {"id":"v","title":"Voice commands","lines":["Switch on Settings → Voice and download the voice model.","• Tap the mic and speak."],
           "actions":[{"id":"settings:voice","label":"Voice settings"},{"id":"do:try_voice","label":"Try a command"}]},
          {"id":"mic","title":"Testing the microphone","lines":["Test microphone checks the way Driftwood opens the car's microphone."],
           "actions":[{"id":"do:test_mic","label":"Test microphone"},{"id":"do:fly","label":"Unknown in this app"}]}
         ]},
         {"id":"navigate","title":"Navigate","entries":[
          {"id":"stops","title":"Arrival battery and charging stops","lines":["If the trip needs charging, Driftwood finds charging stops along the route."],"actions":[]},
          {"id":"eco","title":"Fastest or Eco","lines":["Eco keeps to a lower top speed to save battery."],"actions":[{"id":"tab:NAVIGATE","label":"Open Navigate"}]}
         ]},
         {"id":"wifi","title":"Settings reference","entries":[
          {"id":"w","title":"Wi-Fi","lines":["Join a phone hotspot or home Wi-Fi for video and downloads."],"actions":[]},
          {"id":"empty","title":"No lines","lines":[],"actions":[]}
         ]},
         {"id":"blank","title":"","entries":[{"id":"x","title":"x","lines":["y"]}]}
        ]}
    """.trimIndent()

    private val doc = HelpContent.parse(sample)

    @Test fun parsesSectionsEntriesAndActions() {
        assertEquals(listOf("Voice commands", "Navigate", "Settings reference"), doc.sections.map { it.title })
        assertEquals(5, doc.entryCount)                       // the entry with no lines and the untitled section are skipped
        val v = doc.sections[0].entries[0]
        assertEquals(listOf("Voice settings", "Try a command"), v.actions.map { it.label })
        assertEquals("• Tap the mic and speak.", v.lines[1])
        // an action this app doesn't know is dropped, not shown as a dead button
        assertEquals(listOf("do:test_mic"), doc.sections[0].entries[1].actions.map { it.id })
    }

    @Test fun brokenJsonGivesAnEmptyGuide() {
        assertTrue(HelpContent.parse("not json").sections.isEmpty())
        assertTrue(HelpContent.parse("{}").sections.isEmpty())
    }

    @Test fun actionTargets() {
        assertEquals(HelpTarget.Settings(SettingsSection.VOICE), HelpContent.target("settings:voice"))
        assertEquals(HelpTarget.Settings(SettingsSection.ROUTE_PLANNER), HelpContent.target("settings:route-planner"))
        assertEquals(HelpTarget.Settings(SettingsSection.VOICE, then = "test_mic"), HelpContent.target("do:test_mic"))
        assertEquals(HelpTarget.OpenTab("NAVIGATE"), HelpContent.target("tab:NAVIGATE"))
        assertEquals(HelpTarget.Do("check_updates"), HelpContent.target("do:check_updates"))
        assertNull(HelpContent.target("do:unlock_doors"))
        assertNull(HelpContent.target("tab:navigate"))
        assertNull(HelpContent.target("settings:"))
        assertNull(HelpContent.target("nonsense"))
    }

    @Test fun searchFindsByPrefixAndRanksTitlesFirst() {
        val mic = HelpContent.search(doc, "mic")
        assertEquals("Testing the microphone", mic.first().title)      // "mic" -> microphone, in the title
        assertTrue(mic.any { it.title == "Voice commands" })            // and "the mic" in a line
        val stops = HelpContent.search(doc, "charging stops")
        assertEquals("Arrival battery and charging stops", stops.first().title)
        assertEquals("Navigate", stops.first().sectionTitle)
    }

    @Test fun searchNeedsEveryWord() {
        assertTrue(HelpContent.search(doc, "eco microphone").isEmpty())
        assertEquals(listOf("Fastest or Eco"), HelpContent.search(doc, "eco battery").map { it.title })
    }

    @Test fun searchHandlesHyphensPluralsAndFiller() {
        assertEquals("Wi-Fi", HelpContent.search(doc, "wifi").first().title)
        assertEquals("Wi-Fi", HelpContent.search(doc, "Wi-Fi").first().title)
        assertTrue(HelpContent.search(doc, "how do I test the microphones?").any { it.title == "Testing the microphone" })
        assertTrue(HelpContent.search(doc, "").isEmpty())
        assertTrue(HelpContent.search(doc, "  ?! ").isEmpty())
        assertTrue(HelpContent.search(doc, "zebra").isEmpty())
    }

    @Test fun snippetIsTheMatchingLineCutAroundTheWord() {
        val e = HelpEntry("x", "T", listOf("First line.", "A".repeat(200) + " microphone " + "B".repeat(200)), emptyList())
        val s = HelpContent.snippet(e, listOf("microphone"))
        assertTrue(s.contains("microphone"))
        assertTrue(s.startsWith("…") && s.endsWith("…"))
        assertTrue(s.length <= 145)
        assertEquals("First line.", HelpContent.snippet(e, listOf("first")))
    }

    @Test fun lineMarkers() {
        assertEquals("•" to "Tap the mic.", HelpText.marker("• Tap the mic."))
        assertEquals("2." to "Type the code.", HelpText.marker("2. Type the code."))
        assertNull(HelpText.marker("Plain text 2. not a step"))
    }

    @Test fun settingsFocusIsForOneSectionAndExpires() {
        val r = SettingsFocus.request(SettingsSection.VOICE, then = "test_mic", now = 1_000)
        assertTrue(SettingsFocus.isFor(r, SettingsSection.VOICE, now = 2_000))
        assertFalse(SettingsFocus.isFor(r, SettingsSection.UPDATES, now = 2_000))
        assertFalse(SettingsFocus.isFor(r, SettingsSection.VOICE, now = 1_000 + SettingsFocus.FRESH_MS + 1))
        assertFalse(SettingsFocus.takeThen(SettingsSection.UPDATES, "test_mic", now = 2_000))
        assertTrue(SettingsFocus.takeThen(SettingsSection.VOICE, "test_mic", now = 2_000))
        assertFalse(SettingsFocus.takeThen(SettingsSection.VOICE, "test_mic", now = 2_000))      // once only
        SettingsFocus.done(r)
        assertNull(SettingsFocus.flow.value)
    }

    /** The bundled guide (tools/help/make_help.py): it reads, and the topics the car needs are all there. */
    @Test fun bundledGuideParsesAndCoversTheNewFeatures() {
        val f = File("src/main/assets/help/nova_help.json")
        assertTrue("run tools/help/make_help.py", f.exists())
        val g = HelpContent.parse(f.readText())
        assertTrue(g.sections.size >= 10)
        assertTrue(g.entryCount >= 60)
        val ids = g.sections.map { it.id }
        for (id in listOf("start", "navigate", "profiles", "voice", "settings", "updates", "trouble")) assertTrue(id, id in ids)
        // every button in the asset is one this app can follow
        for (s in g.sections) for (e in s.entries) for (a in e.actions) assertTrue(a.id, HelpContent.target(a.id) != null)
        fun first(q: String) = HelpContent.search(g, q).firstOrNull()?.title
        assertEquals("\"Hey Nova\"", first("hey nova"))
        assertEquals("Fastest or Eco", first("eco"))
        assertEquals("Who's driving?", first("who's driving"))
        assertTrue(HelpContent.search(g, "natural voice").any { it.title == "Natural voice" })
        assertTrue(HelpContent.search(g, "bluetooth pause").any { it.title == "Music pauses while you talk" })
        assertTrue(HelpContent.search(g, "test microphone").any { e -> e.title == "Testing the microphone" })
        // the website's old "Update while driving" switch is gone from the in-car guide
        assertFalse(g.sections.any { s -> s.entries.any { e -> e.lines.any { "Update while driving" in it } } })
        // the mic test entry carries its button
        val mic = g.sections.first { it.id == "voice" }.entries.first { it.title == "Testing the microphone" }
        assertEquals(listOf("do:test_mic"), mic.actions.map { it.id })
    }

    /** Camping mode's entry comes from tools/help/nova-help-extra.json, so making the guide again keeps it; it names nothing the public build doesn't have. */
    @Test fun theCampingEntryIsInTheGuideAndInItsSource() {
        val text = File("src/main/assets/help/nova_help.json").readText()
        val e = HelpContent.parse(text).sections.first { it.id == "climate" }.entries.first { it.title == "Camping mode" }
        assertEquals(listOf("settings:camping"), e.actions.map { it.id })
        for (s in listOf("about 10 minutes, and Driftwood can't stop that", "children or pets", "12 V", "The climate stays on as it is")) assertTrue(s, e.lines.any { s in it })
        val extra = File("../../tools/help/nova-help-extra.json").readText()
        for (l in e.lines) assertTrue(l, l.replace("\"", "\\\"") in extra)
        for (s in listOf("Workshop Mode", "Keep the car on")) for (t in listOf(text, extra)) assertFalse(s, t.contains(s, ignoreCase = true))
    }

    /** Every "settings:" button in the guide names a real section by its id, and Settings draws every section: a slip fails the build, not the car. */
    @Test fun guideSectionsMatchTheRealSettingsGroups() {
        val text = File("src/main/assets/help/nova_help.json").readText()
        val buttons = Regex("\"id\": \"settings:([^\"]*)\"").findAll(text).map { it.groupValues[1] }.toList()
        assertTrue(buttons.size > 50)
        assertEquals(emptyList<String>(), buttons.filter { SettingsSection.of(it) == null })
        // one Group for each; "Driver display" has two (the car's own, ours) and "Dashcam" its leftover clips
        val groups = File("src/main/java").walkTopDown().filter { it.extension == "kt" }
            .flatMap { f -> Regex("""\bGroup\(SettingsSection\.(\w+)""").findAll(f.readText()).map { SettingsSection.valueOf(it.groupValues[1]) } }.toList()
        assertEquals(SettingsSection.entries, groups.toSet().sorted())
        assertEquals(setOf(SettingsSection.DRIVER_DISPLAY, SettingsSection.DASHCAM), groups.groupBy { it }.filter { it.value.size > 1 }.keys)
    }

    @Test fun theFormerTitlesAreNotIds() {
        assertNull(HelpContent.target("settings:Voice"))
        assertNull(HelpContent.target("settings:Route planner"))
    }

    @Test fun helpLeavesOutSectionsThisNovaDoesntDraw() {
        val all = Tab.entries
        // the head unit: its own sections, not hardware ones
        assertTrue(SettingsSections.shown(SettingsSection.WIFI, hardware = false, icc = true, platformTabs = all))
        assertTrue(SettingsSections.shown(SettingsSection.DRIVING_SIDE, hardware = false, icc = true, platformTabs = all))
        // an AI box: no head-unit sections
        assertFalse(SettingsSections.shown(SettingsSection.DRIVING, hardware = false, icc = false, platformTabs = all))
        assertFalse(SettingsSections.shown(SettingsSection.DOCK_POSITION, hardware = false, icc = false, platformTabs = all))
        // Nova hardware: no Driving side or Motion effects
        assertFalse(SettingsSections.shown(SettingsSection.MOTION, hardware = true, icc = false, platformTabs = all))
        // tab sections follow the tabs
        assertFalse(SettingsSections.shown(SettingsSection.ROUTE_PLANNER, hardware = false, icc = false, platformTabs = all - Tab.ROUTE))
        assertTrue(SettingsSections.shown(SettingsSection.MAP, hardware = false, icc = false, platformTabs = listOf(Tab.NAVIGATE)))
        assertTrue(SettingsSections.shown(SettingsSection.ROAD_VIEW, hardware = false, icc = true, platformTabs = DockTabs.platformTabs(false, org.oceanlive.nova.Platform.ICC)))
        assertFalse(SettingsSections.shown(SettingsSection.ROAD_VIEW, hardware = false, icc = false, platformTabs = DockTabs.platformTabs(false, org.oceanlive.nova.Platform.AI_BOX)))
        // everything else always
        assertTrue(SettingsSections.shown(SettingsSection.VOICE, hardware = true, icc = false, platformTabs = emptyList()))
        // the tour and the drive check only on the head unit
        assertFalse(SettingsSections.available(HelpTarget.Do("tour"), hardware = false, icc = false, platformTabs = all))
        assertTrue(SettingsSections.available(HelpTarget.Do("drive_check"), hardware = false, icc = true, platformTabs = all))
        assertTrue(SettingsSections.available(HelpTarget.Do("try_voice"), hardware = true, icc = false, platformTabs = all))
    }

    @Test fun driverDisplayWhereThereIsOne() {
        val all = Tab.entries.toList()
        assertTrue(SettingsSections.shown(SettingsSection.DRIVER_DISPLAY, hardware = true, icc = false, platformTabs = all))
        assertTrue(SettingsSections.shown(SettingsSection.DRIVER_DISPLAY, hardware = false, icc = true, platformTabs = all))
        assertFalse(SettingsSections.shown(SettingsSection.DRIVER_DISPLAY, hardware = false, icc = false, platformTabs = all))
        assertTrue(SettingsSections.shown(SettingsSection.DRIVER_DISPLAY, hardware = false, icc = false, platformTabs = all, cluster = true))
    }
}
