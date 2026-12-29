package org.oceanlive.nova.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HelpContentTest {
    private val sample = """
        {"version":1,"title":"Driftwood guide","sections":[
         {"id":"voice","title":"Voice commands","entries":[
          {"id":"v","title":"Voice commands","lines":["Switch on Settings → Voice and download the voice model.","• Tap the mic and speak."],
           "actions":[{"id":"settings:Voice","label":"Voice settings"},{"id":"do:try_voice","label":"Try a command"}]},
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

    /** What only the owner's own car has so far isn't in anybody else's guide. */
    @Test fun whatOnlyTheOwnerHasStaysThere() {
        val json = File("src/main/assets/help/nova_help.json").readText()
        val only = HelpContent.parse(json, owners = true).sections.flatMap { s -> s.entries.map { it.title } } - HelpContent.parse(json, owners = false).sections.flatMap { s -> s.entries.map { it.title } }.toSet()
        assertEquals(listOf("Side cameras while driving"), only)
        for (w in listOf("Side cameras while driving", "also open while you drive", "emergency braking")) assertFalse(w, HelpContent.parse(json, owners = false).sections.any { s -> s.entries.any { e -> e.lines.any { w in it } } })
        // what every car has now, and that it is new, each once
        val all = HelpContent.parse(json, owners = false).sections.flatMap { it.entries }
        for (t in listOf("Sound: equalizer, and where it plays", "Charge in the cheap hours", "Screen sleep time", "Turn signal camera")) assertTrue(t, all.filter { it.title == t }.maxBy { it.lines.size }.lines.count { "New, not tried in every car yet" in it } == 1)
        assertTrue(all.single { it.title == "Climate power, SYNC and the rear seats" }.lines.any { "haven't been tried in every car yet" in it })
    }

    /** A key may pick the driver too, and the guide says what nobody has seen yet; the phone's and the climate's own entries promise nothing of it. */
    @Test fun theKeySaysWhatNobodyHasSeen() {
        val json = File("src/main/assets/help/nova_help.json").readText()
        fun titles(preview: Boolean) = HelpContent.parse(json, preview = preview, owners = false).sections.flatMap { it.entries }
        assertTrue(titles(false).first { it.title == "Knows you by your key" }.lines.any { "marked unconfirmed: nobody has seen yet whether two keys really read differently" in it })
        for (t in listOf("Knows you by your phone", "My climate")) assertFalse(t, titles(false).first { it.title == t }.lines.any { Regex("""\bkeys?\b""").containsMatchIn(it) })
        // "Go now" starts by itself, like the tiles for Home and Work
        val home = titles(false).filter { e -> e.lines.any { "Go now" in it } }
        assertTrue(home.isNotEmpty()); for (l in home.flatMap { it.lines }.filter { "Go now" in it }) { assertTrue(l, "Cancel stops it" in l); assertFalse(l, "tap Start there" in l) }
    }

    @Test fun brokenJsonGivesAnEmptyGuide() {
        assertTrue(HelpContent.parse("not json").sections.isEmpty())
        assertTrue(HelpContent.parse("{}").sections.isEmpty())
    }

    @Test fun actionTargets() {
        assertEquals(HelpTarget.Settings("Voice"), HelpContent.target("settings:Voice"))
        assertEquals(HelpTarget.Settings("Route planner"), HelpContent.target("settings:Route planner"))
        assertEquals(HelpTarget.Settings("Voice", then = "test_mic"), HelpContent.target("do:test_mic"))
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
        assertTrue("батарея" in HelpContent.tokens("Батарея і запас ходу"))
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
        val r = SettingsFocus.request("Voice", then = "test_mic", now = 1_000)
        assertTrue(SettingsFocus.isFor(r, "voice", now = 2_000))
        assertFalse(SettingsFocus.isFor(r, "Updates", now = 2_000))
        assertFalse(SettingsFocus.isFor(r, "Voice", now = 1_000 + SettingsFocus.FRESH_MS + 1))
        assertFalse(SettingsFocus.takeThen("Updates", "test_mic", now = 2_000))
        assertTrue(SettingsFocus.takeThen("Voice", "test_mic", now = 2_000))
        assertFalse(SettingsFocus.takeThen("Voice", "test_mic", now = 2_000))      // once only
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
        val buttons = g.sections.first { it.id == "spaces" }.entries.first { it.title == "The floating buttons" }
        assertTrue("do:buttons" in buttons.actions.map { it.id })
    }

    /** The list of looks in Help is the picker's, and Stock, whose Settings has other names, is explained. */
    @Test fun theLooksAreTheOnesInThePicker() {
        val g = HelpContent.parse(File("src/main/assets/help/nova_help.json").readText())
        val line = g.sections.first { it.id == "settings" }.entries.first { it.title == "Theme" }.lines.first { it.startsWith("Look: ") }
        for (l in NovaLooks.all) assertTrue(l.title, l.title in line)
        assertTrue(line, "(${NovaLooks.all.size - 1} more)" in line)
        val stock = g.sections.first { it.id == "spaces" }.entries.first { it.title == "The OV Oops look" }.lines.joinToString("\n")
        for (n in StockName.entries) assertTrue(n.label, n.label in stock)
        assertEquals("The OV Oops look", HelpContent.search(g, "ov oops").first().title)
    }

    /** Camping mode's entry comes from tools/help/nova-help-extra.json, so making the guide again keeps it; it names nothing the public build doesn't have. */
    @Test fun theCampingEntryIsInTheGuideAndInItsSource() {
        val text = File("src/main/assets/help/nova_help.json").readText()
        val e = HelpContent.parse(text).sections.first { it.id == "climate" }.entries.first { it.title == "Camping mode" }
        assertEquals(listOf("settings:Camping mode"), e.actions.map { it.id })
        for (s in listOf("about 10 minutes, and Driftwood can't stop that", "children or pets", "12 V", "The climate stays on as it is")) assertTrue(s, e.lines.any { s in it })
        val extra = File("../../tools/help/nova-help-extra.json").readText()
        for (l in e.lines) assertTrue(l, l.replace("\"", "\\\"") in extra)
        for (s in listOf("Workshop Mode", "Keep the car on")) for (t in listOf(text, extra)) assertFalse(s, t.contains(s, ignoreCase = true))
    }

    /** What came with the testers' builds first is explained in everybody's guide now, and nothing there waits for a test build. */
    @Test fun theGuideIsTheSameInEveryBuildButTheOwners() {
        val json = File("src/main/assets/help/nova_help.json").readText()
        val new = listOf("While the car charges", "Trips without an adapter", "What is open, and which tire", "Car health and service reminders", "The line with what matters now",
            "Knows you by your key", "The speed limit the car reads", "Warm me up: your seat")
        fun titles(json: String, preview: Boolean) = HelpContent.parse(json, preview, owners = false).sections.flatMap { s -> s.entries.map { it.title } }
        assertTrue(titles(json, false).containsAll(new)); assertEquals(titles(json, true), titles(json, false)); assertFalse("\"preview\":true" in org.json.JSONObject(json).toString())
        // one marked so would still be kept from the public build
        val marked = """{"sections":[{"id":"a","title":"A","entries":[{"id":"x","title":"X","lines":["x"]},{"id":"y","title":"Y","lines":["y"],"preview":true}]}]}"""
        assertEquals(listOf("X"), titles(marked, false)); assertEquals(listOf("X", "Y"), titles(marked, true))
    }

    /** Every "settings:" button in the guide names a real section: renaming a Group fails the build, not the car. */
    @Test fun guideSectionsMatchTheRealSettingsGroups() {
        val groups = File("src/main/java").walkTopDown().filter { it.extension == "kt" }
            .flatMap { f -> Regex("""\bGroup\("([^"]+)"""").findAll(f.readText()).map { it.groupValues[1] } }.toSet()
        assertTrue(groups.size >= 15)
        val g = HelpContent.parse(File("src/main/assets/help/nova_help.json").readText())
        for (s in g.sections) for (e in s.entries) for (a in e.actions) {
            val t = HelpContent.target(a.id) as? HelpTarget.Settings ?: continue
            assertTrue("${a.id} has no Group(\"${t.group}\")", t.group in groups)
        }
        // and the platform rules only name real sections
        for (t in SettingsSections.ICC_ONLY + SettingsSections.NO_HARDWARE_ONLY + SettingsSections.WITH_TAB.keys) assertTrue(t, t in groups)
    }

    @Test fun helpLeavesOutSectionsThisNovaDoesntDraw() {
        val all = Tab.entries
        // the head unit: its own sections, not hardware ones
        assertTrue(SettingsSections.shown("Wi-Fi", hardware = false, icc = true, platformTabs = all))
        assertTrue(SettingsSections.shown("Driving side", hardware = false, icc = true, platformTabs = all))
        // an AI box: no head-unit sections
        assertFalse(SettingsSections.shown("Driftwood while driving", hardware = false, icc = false, platformTabs = all))
        assertFalse(SettingsSections.shown("Dock position", hardware = false, icc = false, platformTabs = all))
        // Nova hardware: no Driving side or Motion effects
        assertFalse(SettingsSections.shown("Motion effects", hardware = true, icc = false, platformTabs = all))
        // tab sections follow the tabs
        assertFalse(SettingsSections.shown("Route planner", hardware = false, icc = false, platformTabs = all - Tab.ROUTE))
        assertTrue(SettingsSections.shown("Map", hardware = false, icc = false, platformTabs = listOf(Tab.NAVIGATE)))
        assertTrue(SettingsSections.shown("Road view", hardware = false, icc = true, platformTabs = DockTabs.platformTabs(false, org.oceanlive.nova.Platform.ICC)))
        assertFalse(SettingsSections.shown("Road view", hardware = false, icc = false, platformTabs = DockTabs.platformTabs(false, org.oceanlive.nova.Platform.AI_BOX)))
        // everything else always
        assertTrue(SettingsSections.shown("Voice", hardware = true, icc = false, platformTabs = emptyList()))
        // the tour and the drive check only on the head unit
        assertFalse(SettingsSections.available(HelpTarget.Do("tour"), hardware = false, icc = false, platformTabs = all))
        assertTrue(SettingsSections.available(HelpTarget.Do("drive_check"), hardware = false, icc = true, platformTabs = all))
        // the words beside the floating buttons: only there are such buttons
        assertEquals(HelpTarget.Do("buttons"), HelpContent.target("do:buttons"))
        assertTrue(SettingsSections.available(HelpTarget.Do("buttons"), hardware = false, icc = true, platformTabs = all))
        assertFalse(SettingsSections.available(HelpTarget.Do("buttons"), hardware = false, icc = false, platformTabs = all))
        assertTrue(SettingsSections.available(HelpTarget.Do("try_voice"), hardware = true, icc = false, platformTabs = all))
    }

    @Test fun driverDisplayWhereThereIsOne() {
        val all = Tab.entries.toList()
        assertTrue(SettingsSections.shown("Driver display", hardware = true, icc = false, platformTabs = all))
        assertTrue(SettingsSections.shown("Driver display", hardware = false, icc = true, platformTabs = all))
        assertFalse(SettingsSections.shown("Driver display", hardware = false, icc = false, platformTabs = all))
        assertTrue(SettingsSections.shown("Driver display", hardware = false, icc = false, platformTabs = all, cluster = true))
    }
}
