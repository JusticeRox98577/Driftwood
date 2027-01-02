package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import androidx.compose.ui.unit.dp
import org.junit.Test
import java.io.File

/**
 * Settings in the Stock look: every section of Driftwood stands under one of the nine names, in the car's own words and
 * order, and draws only the look's own controls. A section added later fails here until it has its name.
 */
class StockSettingsTest {
    private val src = File("src/main/java/org/oceanlive/nova")
    private fun code(f: File) = f.readText().replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("""(?m)^\s*//.*$"""), "")
    private val files by lazy { src.walkTopDown().filter { it.extension == "kt" }.associateWith { code(it) } }

    /** On the page of developer tools, not on Settings' own (of AdbScreen.kt only "Driftwood while driving" is). */
    private val devPage = setOf("AdbScreen.kt", "CarProbeScreen.kt", "VhalScreen.kt", "PerformancePanel.kt")
    /** Inside "Car data". */
    private val inside = setOf("Adapter", "Battery")

    private fun titles(): Set<String> = files.flatMap { (f, c) ->
        Regex("""\bGroup\("([^"]+)"""").findAll(c).map { it.groupValues[1] }.filter { f.name !in devPage || it == "Driftwood while driving" }
    }.toSet() - inside

    @Test fun namesInTheCarsWordsAndOrder() {
        assertEquals(listOf("General", "Driving", "Audio", "Connectivity", "Display", "Profile", "Voice Assistant", "Software", "Vehicle and Service"),
            StockName.entries.map { it.label })
    }

    /** On a low screen the open name is always in the part of the list that shows. */
    @Test fun theOpenNameIsInView() {
        for (high in listOf(330f, 370f, 424f, 552f)) for (i in StockName.entries.indices) {
            val top = StockNames.EDGE + i * (StockNames.ROW + StockNames.GAP)
            // the list is as long as its names and the row "More"; it can't be scrolled past its end
            val all = 2 * StockNames.EDGE + (StockName.entries.size + 1) * (StockNames.ROW + StockNames.GAP) - StockNames.GAP
            val at = StockNames.scroll(i, high).coerceAtMost((all - high).coerceAtLeast(0f))
            assertTrue("$high ${StockName.entries[i]}", top - at >= 0f && top + StockNames.ROW - at <= high)
        }
    }

    /** The shortcuts are chosen in this look too: "Choose" in Settings and on Home leads to the list itself. */
    @Test fun theShortcutsCanBeChosen() {
        val c = files.entries.first { it.key.name == "DockStrip.kt" }.value.substringAfter("fun DockShortcutsSettings(")
        assertTrue(c.substringAfter("if (Stock.on) {").substringBefore("return").contains("DockShortcutsPicker()"))
    }

    @Test fun everySectionHasOneName() {
        val listed = StockName.entries.flatMap { it.groups.toList() }
        assertEquals("a section listed twice", listed.size, listed.toSet().size)
        val real = titles()
        assertTrue("the sections were found", real.size >= 30)
        assertEquals("sections with no name in StockName", emptySet<String>(), real - listed.toSet())
        assertEquals("names of sections that aren't there any more", emptySet<String>(), listed.toSet() - real)
        for (n in StockName.entries) for ((i, g) in n.groups.withIndex()) { assertEquals(n, StockName.of(g)); assertEquals(i, StockName.place(g)) }
        // one nobody listed is not lost: it stands last under the last name
        assertEquals(StockName.VEHICLE, StockName.of("Brand new")); assertEquals(99, StockName.place("Brand new"))
    }

    @Test fun aNameWithNothingHereIsNotListed() {
        assertEquals(StockName.entries.toList(), StockName.listed(emptyList()))        // before the sections have signed in
        assertEquals(listOf(StockName.GENERAL, StockName.DISPLAY), StockName.listed(listOf("Theme", "Quick settings", "Dock tabs")))
        // the head unit has something under each of the nine
        val icc = titles().filter { SettingsSections.shown(it, hardware = false, icc = true, platformTabs = Tab.entries) }
        assertEquals(StockName.entries.toList(), StockName.listed(icc))
    }

    /** Help, voice, the shortcuts and the tiles open a section by its title: each stands under a name, so the link opens it. */
    @Test fun everyLinkToASectionFindsItsName() {
        val listed = StockName.entries.flatMap { it.groups.toList() }
        val g = HelpContent.parse(File("src/main/assets/help/nova_help.json").readText())
        val fromHelp = g.sections.flatMap { s -> s.entries.flatMap { it.actions } }.mapNotNull { (HelpContent.target(it.id) as? HelpTarget.Settings)?.group }
        val fromCode = files.values.flatMap { c -> Regex("""(?:SettingsFocus\.request\(|go\(Tab\.SETTINGS, )"([^"]+)"""").findAll(c).map { it.groupValues[1] } }
        assertTrue(fromHelp.size > 10 && fromCode.size > 3)
        for (t in (fromHelp + fromCode).toSet()) assertTrue(t, listed.any { it.equals(t, ignoreCase = true) })
    }

    /** The files that draw Settings' sections: from SettingsScreen.kt on, every "...Settings", "...Panel", "...Picker" they call. */
    private fun sectionFiles(): Set<File> {
        val made = files.flatMap { (f, c) -> Regex("""\bfun (\w+(?:Settings|Setting|Panel|Picker|Rows))\(""").findAll(c).map { it.groupValues[1] to f } }.groupBy({ it.first }, { it.second })
        val found = linkedSetOf(files.keys.first { it.name == "SettingsScreen.kt" })
        val todo = ArrayDeque(found)
        while (todo.isNotEmpty()) {
            val c = files.getValue(todo.removeFirst())
            for (m in Regex("""\b(\w+(?:Settings|Setting|Panel|Picker|Rows))\(""").findAll(c)) for (f in made[m.groupValues[1]].orEmpty()) if (found.add(f)) todo.add(f)
        }
        return found
    }

    /**
     * No section draws a control of its own kind: a switch is NovaSwitch, a button, chip, tick box or slider is ui/kit's,
     * and a choice SettingChoices, all of which are the car's own bubbles on Stock. Two files keep a Material slider: the
     * quick settings sheet's own (not on this page), and the dock's height, which Stock draws as a number.
     */
    @Test fun noSectionDrawsAnOldControl() {
        val f = sectionFiles()
        for (n in listOf("AutoSeatHeatSettings.kt", "CampingModeSettings.kt", "ClusterSettings.kt", "VoiceSettings.kt", "WifiPanel.kt", "ButtonLightsSettings.kt",
            "ClimateAutoOnStart.kt", "ObdSettings.kt", "ChargeTireSettings.kt", "DashcamPanel.kt", "ProfileUi.kt")) assertTrue("$n was looked at", f.any { it.name == n })
        val old = Regex("""androidx\.compose\.material3\.(Button|OutlinedButton|FilledTonalButton|ElevatedButton|TextButton|FilterChip|AssistChip|InputChip|Checkbox|RadioButton|Switch|Slider|SegmentedButton)\b""")
        val may = mapOf("QuickSettings.kt" to setOf("Slider"), "SettingsPerf.kt" to setOf("Slider"))
        val bad = f.filter { it.name != "Components.kt" }.flatMap { x -> old.findAll(files.getValue(x)).map { it.groupValues[1] }.filter { it !in may[x.name].orEmpty() }.map { "${x.name}: $it" } }
        assertTrue("old-style controls: $bad", bad.isEmpty())
        // the dock's height: Stock's own drawing comes first
        val dock = files.entries.first { it.key.name == "SettingsPerf.kt" }.value.substringAfter("fun DockLiftSlider(")
        assertTrue(dock.indexOf("StockStepper(") in 1 until dock.indexOf("material3.Slider("))
    }

    /** The lines written for the Stock page are short, plain and one line long. */
    @Test fun shortPlainLines() {
        val lines = sectionFiles().flatMap { f -> Regex("""\bline = "([^"$]+)"""").findAll(files.getValue(f)).map { f.name to it.groupValues[1] } }
        assertTrue("${lines.size} lines", lines.size > 40)
        for ((f, l) in lines) {
            assertTrue("$f: too long: $l", l.length <= 90)
            for (w in listOf("VHAL", "ADB", " SH", "prefs", "raw ")) assertFalse("$f: a word for a workshop: $l", w in l && f != "SettingsScreen.kt")
        }
    }

    /** The one list: every section under its name in the table's order, what no section has over or under them, and a link's place. */
    @Test fun theOneList() {
        val icc = titles().filter { SettingsSections.shown(it, hardware = false, icc = true, platformTabs = Tab.entries) }
        val options = StockName.entries.flatMap { n -> StockFirst.of(n, icc = true, tabs = Tab.entries) { g -> icc.any { it.equals(g, true) } } }
        val rows = StockList.rows(icc.shuffled(), options)
        assertEquals("each section once", icc.toSet(), rows.filterIsInstance<StockList.Section>().map { it.title }.toSet()); assertEquals(icc.size, rows.count { it is StockList.Section })
        assertEquals(StockFirst.TOP + StockFirst.END, rows.filterIsInstance<StockList.Option>().map { it.option }.toSet())
        assertEquals("no two rows alike", rows.size, rows.map { it.key }.toSet().size)
        assertEquals("in the order of the names", StockName.entries.toList(), rows.map { it.name }.distinct())
        for (n in StockName.entries) {
            val of = rows.filter { it.name == n }
            assertTrue(of.first() is StockList.Name && of.count { it is StockList.Name } == 1)
            assertEquals(n.groups.filter { it in icc }, of.filterIsInstance<StockList.Section>().map { it.title })
            assertEquals(StockList.at(rows, n), rows.indexOf(of.first()))
        }
        assertEquals("the installed version first", StockFirst.VERSION, (rows[StockList.at(rows, StockName.SOFTWARE) + 1] as StockList.Option).option)
        // every link lands on its section; on the first of a name: with the name and what stands over it
        for (t in icc) {
            val r = rows[StockList.at(rows, t)]
            assertTrue(t, r == StockList.Section(StockName.of(t), t) || r == StockList.Name(StockName.of(t)) && rows.first { it is StockList.Section && it.name == r.name } == StockList.Section(r.name, t))
        }
        assertEquals(StockList.at(rows, "Voice"), StockList.at(rows, "voice")); assertEquals(-1, StockList.at(rows, "Not here"))
        // little on this device: no name without anything under it, and one nobody listed is there all the same
        assertEquals(listOf(StockName.DISPLAY, StockName.VEHICLE), StockList.rows(listOf("Theme", "Brand new"), emptyList()).map { it.name }.distinct())
        assertTrue(StockList.rows(emptyList(), emptyList()).isEmpty())
    }

    /** A section whose row takes its place as a heading really begins with the option of its own name. */
    @Test fun aSectionNamedAfterItsOption() {
        val all = files.filterKeys { it.name != "StockSettingsList.kt" }.values.joinToString("\n")
        for (t in StockList.ONE) {
            assertTrue(t, t in titles())
            assertTrue("$t has no option of that name", Regex("""(?:StockSetting|StockSettingAs|OneLine|SettingSwitch|SettingPick|StockOptionOr|SwitchRow)\((?:page, )?"${Regex.escape(t)}"|stockTitle = "${Regex.escape(t)}"""").containsMatchIn(all))
        }
    }

    /** A control and its name share a row of the list wherever the name keeps room to be read. */
    @Test fun nameAndControlInOneRow() {
        val switch = 180f; val stepper = 364f; val two = 2 * 155f; val three = 3 * 155f; val four = 4 * 155f
        // the page on the car, on a wide low screen and on the least one
        for ((width, fit) in listOf(760f to listOf(switch, stepper, two, three), 640f to listOf(switch, stepper, two), 500f to listOf(switch)))
            for (c in listOf(switch, stepper, two, three, four)) assertEquals("$c in $width", c in fit, besideFits(width, c))
        // a name with no line under it needs its own width only: "Theme" beside the names of four looks
        assertTrue(besideFits(784f, four, alone = 125f)); assertFalse(besideFits(784f, four)); assertFalse(besideFits(784f, four, alone = 200f))
        // the one list, with its smaller bubbles
        val room = 760f - 270f; assertTrue(besideFits(760f, room))
        for (items in listOf(listOf("5%", "10%", "15%", "20%", "25%"), listOf("Low", "Medium", "High", "Max"), listOf("Auto", "Day", "Night")))
            assertEquals("$items", 1, stockRows(items, room.dp, 30f, 6).size)
    }

    /** A note nobody wrote a line for is cut to its first sentence, without brackets, never in the middle of a word. */
    /** The tour and the trip sharing card send people to places in Settings by the names this look has for them. */
    @Test fun placesInSettingsAsStockNamesThem() {
        val texts = listOf("ui/Onboarding.kt", "ui/TripsSharedHint.kt").flatMap { f ->
            java.io.File("src/main/java/org/oceanlive/nova/$f").readText().replace("\" +\n", "").lines().filter { !it.trim().startsWith("*") && !it.trim().startsWith("//") && !it.trim().startsWith("/*") }
                .flatMap { Regex("""Settings, [A-Z][a-z]+(?: [a-z]+)?""").findAll(it).map { m -> m.value } }
        }.toSet()
        assertTrue("$texts", texts.size >= 4)
        for (t in texts) assertTrue("$t has no place on Stock", STOCK_PLACES.any { t.startsWith(it.first.substringBefore(", \"")) })
        for ((_, there) in STOCK_PLACES) assertTrue(there, StockName.entries.any { there.startsWith("Settings, ${it.label}") })
        for ((usual, there) in STOCK_PLACES) { assertEquals(there, inThisLook(usual, stock = true)); assertEquals(usual, inThisLook(usual, stock = false)) }
        assertTrue("Settings, ${StockName.of("Trips").label}, More, Trips." in inThisLook(TRIPS_SHARED_TEXT, stock = true))
        assertTrue("Settings, Driving, Trips." in inThisLook(TRIPS_SHARED_TEXT, stock = true, list = true))
        assertTrue(StockFirst.TOUR.title in STOCK_PLACES.first().second && StockFirst.TOUR.under == StockName.SOFTWARE)
    }

    @Test fun aNoteBecomesOneLine() {
        assertEquals("Only when the car reads it as off", stockLine("Only when the car reads it as off."))
        assertEquals("Say the answer aloud too", stockLine("Say the answer aloud too. The answer is always on screen."))
        assertEquals("The backlight of the floating buttons", stockLine("The backlight of the floating buttons. Fisker's launcher used to switch these on; Driftwood does now."))
        assertEquals("Reads at 4.5 km/h and below", stockLine("Reads at 4.5 km/h and below (or 2.8 mph). More."))
        val long = "Runs the A/C against fogged windows, for as long as you choose here, because the car has no sensor for the humidity of the air in the cabin at all"
        assertEquals("Runs the A/C against fogged windows, for as long as you choose here", stockLine(long))
        val words = "word ".repeat(60).trim()
        assertTrue(stockLine(words).let { it.length <= 100 && it.endsWith("word") })
        for (t in listOf("", "Short", "No dot at the end")) assertEquals(t, stockLine(t))
    }

    /** Where a sentence ends in each script, and where a dot only shortens a word. */
    @Test fun theFirstSentenceInEveryLanguage() {
        for ((text, first) in listOf(
            "Nur wenn nötig, z. B. Musik. Danach aus." to "Nur wenn nötig, z. B. Musik", "Nur z.\u00A0B. Musik. Danach." to "Nur z.\u00A0B. Musik",
            "Es kostet ca. 5 kWh. „Aus“ hilft." to "Es kostet ca. 5 kWh", "Nur in P. Das Auto steht." to "Nur in P", "Für 20 s. Nur in P." to "Für 20 s",
            "Ouvre une app, p. ex. Spotify. « Arrêt » la ferme." to "Ouvre une app, p. ex. Spotify", "Pourquoi ? Parce que." to "Pourquoi ?",
            "Solo en EE. UU. y Canadá. ¿Otro país?" to "Solo en EE. UU. y Canadá", "Musik, f.eks. Spotify. Kun i P." to "Musik, f.eks. Spotify",
            "Темно вночі. Вдень світло." to "Темно вночі", "Звук, т. е. музыка. Только в P." to "Звук, т. е. музыка",
            "画面を暗くします（夜だけ）。昼は明るくします。" to "画面を暗くします", "「オフにしますか？」と聞きます。次へ。" to "「オフにしますか？」と聞きます",
            "为什么？因为。" to "为什么？", "화면을 켭니다. 12V도 봅니다." to "화면을 켭니다", "يطفئ الشاشة (ليلًا). ثم يشغلها." to "يطفئ الشاشة", "هل تريد؟ نعم." to "هل تريد؟",
        )) assertEquals(first, FirstSentence.of(text))
    }

    /**
     * Another language shows a cut note too: the first sentence of the whole note's translation, or the words the table has for the
     * line itself. So for every note there is a translation of, in every language, and the same when it is looked up twice.
     */
    @Test fun aCutNoteIsTranslated() {
        val own = listOf(org.oceanlive.nova.Source.HEAD_UNIT, org.oceanlive.nova.Source.OBD, org.oceanlive.nova.Source.HEAD_UNIT_OBD, org.oceanlive.nova.Source.DEMO).map(::carDataHelp) +
            listOf(true, false).flatMap { listOf(VoiceUiText.commandsSub(it), VoiceUiText.wakeSub(it)) }
        val rows = Regex("""SettingSwitch\("[^"]*", "([^"$]+)",\s""").let { r -> java.io.File("src/main/java").walk().filter { it.extension == "kt" }.flatMap { r.findAll(it.readText()).map { m -> m.groupValues[1] } }.toSet() }
        assertTrue("${rows.size}", rows.size >= 7)
        try {
            for (t in Tongue.entries) if (t != Tongue.ENGLISH) {
                val json = java.io.File("src/main/assets/lang/${t.code}.json").readText(); val table = org.json.JSONObject(json)
                Lang.loadJson(json, code = t.code)
                val whole = table.keySet().filter { '{' !in it }
                for (n in own + rows) assertTrue("${t.code} lacks: $n", table.has(n) || table.has(stockLine(n)))
                for (n in whole) { val line = stockLine(n)
                    if (line == n || line.isEmpty()) continue
                    val said = table.optString(line).ifEmpty { if (table.getString(n) == n) line else FirstSentence.of(table.getString(n)).ifBlank { line } }
                    assertEquals("${t.code}: $n", said, Lang.t(line)); if (!table.has(said)) assertEquals("${t.code} twice: $n", said, Lang.t(said))
                }
                assertEquals("beside another", "${Lang.t(stockLine(UPDATES))}  ·  ${Lang.t("Build 55")}", Lang.t("${stockLine(UPDATES)}  ·  Build 55"))
            }
        } finally { Lang.loadJson("{}", translated = false) }
    }
    private val UPDATES = "ADB tools, car checks, tests and uploads."

    /** The one list draws the section's own version: it says when the picture goes away, as the page does. */
    @Test fun theListSaysWhenTheSideCameraCloses() {
        val code = java.io.File("src/main/java/org/oceanlive/nova/ui/TurnCameraSettings.kt").readText()
        assertTrue("if (Stock.on) SettingStatus(TurnCameraText.ends(driving)" in code.substringAfter("fun TurnCameraSettings()").substringBefore("fun TurnCameraSwitch()"))
        assertTrue("SettingStatus(TurnCameraText.ends(driving))" in code.substringAfter("fun TurnCameraSwitch()"))
    }

    /** Before the sections have signed in, for one frame: what this build doesn't have isn't there either. And a driver keeps no shortcuts of their own. */
    @Test fun nothingOfTheOwnersInTheFirstFrame() {
        val code = java.io.File("src/main/java/org/oceanlive/nova/ui/StockSettings.kt").readText()
        assertTrue("st.titles.isEmpty() && (sound || g != \"Sound\") && SettingsSections.shown(g, hardware, icc, platformTabs, cluster = true)" in code)
        val keeps = code.substringAfter("fun StockDriverKeeps()").substringBefore("StockSetting(\"Places and")
        assertFalse("Shortcuts" in keeps); assertFalse(org.oceanlive.nova.profile.ProfileKeys.ALL.any { it.toString().contains("dockShortcuts") })
    }
}
