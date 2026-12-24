package org.oceanlive.nova.ui

import java.io.File
import app.cash.paparazzi.Paparazzi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Platform
import org.oceanlive.nova.cluster.Telltale

class SettingsSearchTest {
    /** Tab and its icons need Android's graphics: this loads them, whichever test runs first. */
    @get:Rule val paparazzi = Paparazzi()

    private fun here(hardware: Boolean = false, icc: Boolean = true, dev: Boolean = false, obd: Boolean = false, box: Boolean = false, coastPlay: Boolean = false) =
        SettingsHere(hardware, icc, DockTabs.platformTabs(hardware, if (icc) Platform.ICC else Platform.AI_BOX), display = false, dev = dev, box = box, obd = obd, coastPlay = coastPlay)

    private fun titles(q: String, h: SettingsHere = here()) = SettingsSearch.find(q, h).map { it.title }

    @Test fun findsTitlesOtherWordsAndTexts() {
        for (q in listOf("wifi", "Wi-Fi", "wi fi", "WIFI", "wi-f")) assertEquals(q, "Wi-Fi", titles(q).first())
        for (q in listOf("Wi-Fi", "wi fi")) assertEquals(titles("wifi", here(dev = true)), titles(q, here(dev = true)))
        assertEquals("Turn-by-turn", titles("turn-by-turn", here(hardware = true, icc = false)).first())
        assertEquals("Map", titles("tomtom").first())
        assertEquals("Install CoastPlay", titles("carplay").first())
        assertEquals("Look up cover art online", titles("album").first())
        assertEquals("Reset tire pressures", titles("tpms reset").first())
        assertTrue("Show notifications" in titles("notifications"))
        assertTrue("12 V battery" in titles("12v") && "12 V battery" in titles("12 V"))
        assertTrue("Copilot" in titles("co-pilot"))
        // from the text under a row
        assertTrue("Dry mode" in titles("fogged"))
    }

    @Test fun ignoresCaseAndAccents() {
        assertEquals(titles("camera"), titles("CÁMERA"))
        assertEquals(titles("theme"), titles("Thème"))
        assertEquals("Camara", SettingsSearch.fold("Cámara"))
    }

    @Test fun everyWordCounts() {
        assertEquals("Beta updates (earlier, less tested)", titles("beta updates").first())
        assertTrue(titles("beta zebra").isEmpty())
        assertTrue(titles("").isEmpty())
        assertTrue(titles("  ?! ").isEmpty())
        assertTrue(titles("w").isEmpty())
    }

    @Test fun aSectionComesBeforeItsRowsAndDoesNotBringThemAll() {
        assertEquals("Camping mode", titles("camping").first())
        assertFalse("Quiet" in titles("camping"))
        assertEquals("Climate and comfort › Camping mode", SettingsSearch.find("quiet", here()).first().place)
    }

    @Test fun developerItemsOnlyWithDeveloperOptions() {
        assertTrue(titles("adb").none { it == "ADB on this car" })
        assertTrue("ADB on this car" in titles("adb", here(dev = true)))
        assertTrue(SettingsSearch.find("adb", here()).none { it.dev })
        assertTrue(titles("dashcam").isEmpty())
        assertEquals("Dashcam (test)", titles("dashcam", here(dev = true)).first())
        // without the car's own head unit there is no developer page, whatever was saved
        assertTrue(SettingsIndex.entries.filter { it.offered(here(icc = false, dev = true)) }.none { it.dev })
        assertEquals("Developer tools › Memory", SettingsSearch.find("free memory", here(dev = true)).first { it.dev && it.row != null }.place)
    }

    @Test fun onlyWhatThisCarOffers() {
        assertTrue("Camping mode" in titles("camping") && titles("camping", here(icc = false)).isEmpty())
        assertTrue(titles("demo mode").isEmpty())
        assertEquals("Demo mode", titles("demo mode", here(hardware = true, icc = false)).first())
        assertTrue("Adapter" !in titles("adapter") && "Adapter" in titles("adapter", here(obd = true)))
        assertTrue("Show on the car's screen" !in titles("cast") && "Show on the car's screen" in titles("cast", here(icc = false, box = true)))
        assertTrue(titles("share trips").isEmpty() && titles("share trips", here(coastPlay = true)).size == 1)
        assertTrue("Library ID" !in titles("library id") && "Library ID" in titles("library id", here().copy(beta = true)))
        val link = here(hardware = true, icc = false)
        assertTrue("Pair a phone" !in titles("pair", link) && "Pair a phone" in titles("pair", link.copy(product = "supernova")))
        assertTrue("Which screen is the driver display" !in titles("which screen", link) && "Which screen is the driver display" in titles("which screen", link.copy(displays = true)))
        assertTrue("Warning lights" !in titles("warning lights") && "Warning lights" in titles("warning lights", here(hardware = true, icc = false)))
    }

    @Test fun aResultIsForItsOwnRowAndExpires() {
        val t = SettingsFound.Target(SettingsSection.UPDATES, "Install CoastPlay", 1_000)
        assertTrue(SettingsFound.isFor(t, SettingsSection.UPDATES, "Install CoastPlay", 2_000))
        assertFalse(SettingsFound.isFor(t, SettingsSection.MEDIA, "Install CoastPlay", 2_000))
        assertFalse(SettingsFound.isFor(t, SettingsSection.UPDATES, null, 2_000))
        assertFalse(SettingsFound.isFor(t, null, "Install CoastPlay", 2_000))
        assertFalse(SettingsFound.isFor(t, SettingsSection.UPDATES, "Install CoastPlay", 1_000 + SettingsFocus.FRESH_MS + 1))
        val r = SettingsFocus.request(SettingsSection.ADAPTER, now = 1_000)
        assertTrue(SettingsFocus.isInside(r, SettingsSection.CAR_DATA, 2_000) && !SettingsFocus.isInside(r, SettingsSection.MEDIA, 2_000))
        SettingsFocus.done(r)
    }

    @Test fun aRowThatIsNotOnThePageLightsUpItsSection() {
        SettingsFound.open(SettingsIndex.entries.first { it.row == "Survey values" })
        SettingsFound.rowMissing(SettingsSection.MEDIA)
        assertEquals("Survey values", SettingsFound.target?.row)
        SettingsFound.rowMissing(SettingsSection.ADAPTER)
        assertTrue(SettingsFound.isFor(SettingsFound.target, SettingsSection.ADAPTER, null))
        // a row that is there keeps its light
        SettingsFound.open(SettingsIndex.entries.first { it.row == "Clear history" })
        SettingsFound.target!!.taken = true
        SettingsFound.rowMissing(SettingsSection.TRIPS)
        assertEquals("Clear history", SettingsFound.target?.row)
        SettingsFound.done(SettingsFound.target!!)
        SettingsFocus.done(SettingsFocus.request(SettingsSection.TRIPS))
    }

    // ---------------------------------------------------------------- the index against the settings' sources

    private val main = File("src/main/java/org/oceanlive/nova")
    private val sources = main.walk().filter { it.name.endsWith(".kt") && it.name != "SettingsIndex.kt" }.associate { it.name to it.readText().replace("\r\n", "\n") }

    /** Without comments and without the brackets inside texts (a text's own "${...}" stays), so the code's can be counted. */
    private fun bare(code: String): String = buildString {
        val templates = ArrayDeque<Int>()        // the open brackets inside each "${...}" being read
        var text = false
        var i = 0
        while (i < code.length) {
            val c = code[i]
            if (text) when {
                c == '\\' -> { append(code.substring(i, i + 2).filter { it != '{' && it != '}' }); i++ }
                c == '"' -> { append(c); text = false }
                code.startsWith("\${", i) -> { append("\${"); templates.addLast(0); text = false; i++ }
                c != '{' && c != '}' -> append(c)
            } else when {
                code.startsWith("//", i) -> { i = code.indexOf('\n', i).let { if (it < 0) code.length else it }; continue }
                code.startsWith("/*", i) -> { i = code.indexOf("*/", i).let { if (it < 0) code.length else it + 2 }; continue }
                c == '\'' -> { i = code.indexOf('\'', if (code[i + 1] == '\\') i + 3 else i + 2) + 1; continue }
                c == '"' -> { append(c); text = true }
                c == '{' -> { append(c); if (templates.isNotEmpty()) templates.addLast(templates.removeLast() + 1) }
                c == '}' && templates.lastOrNull() == 0 -> { append(c); templates.removeLast(); text = true }
                c == '}' -> { append(c); if (templates.isNotEmpty()) templates.addLast(templates.removeLast() - 1) }
                else -> append(c)
            }
            i++
        }
    }

    private class Fn(val file: String, val name: String, val code: String, val hidden: Boolean)

    /** The files' top-level functions, by name. */
    private val functions: Map<String, List<Fn>> = sources.flatMap { (file, text) ->
        text.split(Regex("\n(?=(?:private |internal )?(?:@|fun |object |class |data class |val |const |/\\*\\*))"))
            .mapNotNull { part -> FUN.find(part)?.let { Fn(file, it.groupValues[1], bare(part), "private" in it.value) } }
    }.groupBy { it.name }

    /** What a call of [name] in [file] runs: its own function first (several files have a private Choice or SwitchRow). */
    private fun called(name: String, file: String): List<Fn> {
        val all = functions[name].orEmpty()
        return all.filter { it.file == file }.ifEmpty { all.filter { !it.hidden } }
    }

    /** The text between the brackets that open at the first [open] from [from]. */
    private fun block(s: String, from: Int, open: Char = '{', close: Char = '}'): IntRange {
        val a = s.indexOf(open, from)
        var depth = 0
        for (i in a until s.length) { if (s[i] == open) depth++ else if (s[i] == close && --depth == 0) return a..i }
        error("no end: " + s.substring(from).take(80))
    }

    private data class Drawn(val section: SettingsSection, val outer: SettingsSection?, val rows: MutableSet<String> = sortedSetOf(), val code: MutableList<String> = mutableListOf())

    /** What Settings draws: every Group, with the rows of its own code and of the functions it calls. */
    private val drawn: List<Drawn> by lazy {
        val out = ArrayList<Drawn>()
        fun read(code: String, file: String, into: Drawn?, seen: Set<String>) {
            var rest = code
            while (true) {
                val g = GROUP.find(rest) ?: break
                val body = block(rest, g.range.last)
                val d = Drawn(SettingsSection.valueOf(g.groupValues[1]), into?.section)
                out += d
                read(rest.substring(body), file, d, seen)
                rest = rest.substring(0, g.range.first) + rest.substring(body.last + 1)
            }
            into?.code?.add(rest)
            into?.rows?.addAll(ROW.findAll(rest).map { it.groupValues[1].replace("\\\"", "\"") })
            for (c in CALL.findAll(rest)) {
                val name = c.groupValues[1]
                if (name in seen || name in NOT_SETTINGS) continue
                for (f in called(name, file)) read(f.code.substringAfter("fun "), f.file, into, seen + name)
            }
        }
        for (f in functions.getValue("SettingsScreen")) read(f.code, f.file, null, setOf("SettingsScreen"))
        out
    }

    @Test fun everySectionAndRowIsInTheSearch() {
        assertTrue("read ${drawn.size} sections", drawn.size > 55)
        val index = SettingsIndex.entries.groupBy({ it.section }, { it.row })
        val missing = drawn.flatMap { d ->
            val rows = index[d.section] ?: return@flatMap listOf("section ${d.section}")
            d.rows.filter { it !in rows && it != d.section.title }.map { "\"$it\" in ${d.section}" }
        }
        assertEquals("add these to SettingsIndex", emptyList<String>(), missing)
        for (d in drawn) assertEquals(d.section.outer, d.outer)
        assertEquals("sections that are never drawn", emptyList<SettingsSection>(), SettingsSection.entries - drawn.map { it.section }.toSet())
    }

    @Test fun theSearchHasNothingThatIsGone() {
        val bySection = drawn.groupBy({ it.section }, { it.rows }).mapValues { (_, r) -> r.flatten().toSet() }
        val made = Telltale.entries.map { it.label } + "Charge limit"            // titles that come from a list, not from the drawing code
        val gone = SettingsIndex.entries.filter { e -> e.section !in bySection || (e.row != null && e.row !in made && e.row !in bySection.getValue(e.section)) }
        assertEquals(emptyList<String>(), gone.map { it.place + " › " + it.title })
        assertEquals(SettingsIndex.entries.size, SettingsIndex.entries.distinctBy { it.section to it.row }.size)
    }

    /** The texts in the index are the ones on the page, word for word. */
    @Test fun theTextsAreTheOnesOnThePage() {
        val said = sources.values.joinToString("\n") { it.replace(Regex("\"\\s*\\+\\s*\""), "").replace("\\\"", "\"") }
        assertEquals(emptyList<String>(), SettingsIndex.entries.filter { it.about !in said }.map { it.title })
    }

    /** A switch or a title added the old way, with a plain Text, wouldn't be found: it has to be a RowTitle. */
    @Test fun everySwitchHasATitleTheSearchFinds() {
        val bad = ArrayList<String>()
        for (d in drawn) for (code in d.code) {
            val lines = code.lines()
            var last = -1        // the switch before: a title belongs to one switch only
            lines.forEachIndexed { i, l ->
                if ("NovaSwitch(" in l) {
                    if (lines.subList(maxOf(0, i - 24, last + 1), minOf(lines.size, i + 3)).none { "RowTitle(" in it || "settingsRow(" in it }) bad += "${d.section.title}: ${l.trim()}"
                    last = i
                }
                if (Regex("(?<!\\w)Text\\(\"[^\"$]+\", fontSize = 20\\.sp").containsMatchIn(l)) bad += "${d.section.title}: ${l.trim()}"
            }
        }
        // one switch for each app or tab, the network list's own switch, and the section's single switch
        val fine = setOf("Start with the car", "Dock tabs", "Wi-Fi", "ADB to my computer")
        assertEquals(emptyList<String>(), bad.filter { b -> fine.none { b.startsWith("$it: ") } })
    }

    private companion object {
        val FUN = Regex("(?:^|\n)(?:private |internal )?fun (?:<[^>]+> )?(\\w+)\\(")
        val GROUP = Regex("(?<!\\w)Group\\(SettingsSection\\.(\\w+)")
        val ROW = Regex("(?<!\\w)(?:RowTitle|settingsRow|row|SwitchRow|SubTitle|Choice|NavAccessRow)\\(\\s*\"((?:[^\"\\\\]|\\\\.)*)\"(?!\\s*\\+)")
        val CALL = Regex("(?:(?<![\\w.])|org\\.oceanlive\\.nova\\.icc\\.)([A-Z]\\w+)\\(")
        /** Pages of their own, and building blocks. */
        val NOT_SETTINGS = setOf("HelpScreen", "DriveCheckPage", "SettingsStart", "Group", "RowTitle", "SettingsPage", "Text", "NovaSwitch")
    }
}
