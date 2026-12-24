package org.oceanlive.nova.ui

import androidx.compose.runtime.mutableStateOf
import app.cash.paparazzi.Paparazzi
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Platform

/** Settings' start page and its categories: every section on one page, and every way into a section ends there. */
class SettingsPagesTest {
    /** Tab and the icons need Android's graphics: this loads them, whichever test runs first. */
    @get:Rule val paparazzi = Paparazzi()

    private val icc = SettingsHere(false, true, DockTabs.platformTabs(false, Platform.ICC), display = false, dev = false)
    private val box = SettingsHere(false, false, DockTabs.platformTabs(false, Platform.AI_BOX), display = false, dev = false, box = true)
    private val hardware = SettingsHere(true, false, DockTabs.platformTabs(true, Platform.NOVA_HW), display = false, dev = false)
    private val platforms = listOf(icc, icc.copy(dev = true), icc.copy(obd = true), box, box.copy(display = true), box.copy(obd = true), hardware)

    private fun pages(h: SettingsHere) = SettingsSections.categories(h.hardware, h.icc, h.tabs, h.display, h.dev)
    private fun shown(s: SettingsSection, h: SettingsHere) = SettingsSections.shown(s, h.hardware, h.icc, h.tabs, h.display)
    private fun place() = SettingsPlace(mutableStateOf(null), mutableStateOf(false), mutableStateOf(false))

    /** The page a request for [s] opens; null: the start page. */
    private fun opened(s: SettingsSection, h: SettingsHere) =
        place().also { it.show(s, h.dev, pages(h).map { p -> p.first }) }.page

    @Test fun theCategoriesOnEachPlatform() {
        val all = SettingsCategory.entries - SettingsCategory.DEVELOPER
        assertEquals(all, pages(icc).map { it.first })
        assertEquals(all + SettingsCategory.DEVELOPER, pages(icc.copy(dev = true)).map { it.first })
        // nothing of these two is for a box, and only the climate page is missing with Driftwood hardware
        assertEquals(all - SettingsCategory.CLIMATE - SettingsCategory.DRIVING, pages(box.copy(dev = true)).map { it.first })
        assertEquals(all - SettingsCategory.CLIMATE, pages(hardware.copy(dev = true)).map { it.first })
        assertEquals("Theme, road view, cover art, map colours",
            SettingsSections.categories(true, false, listOf(Tab.NAVIGATE, Tab.ROAD), false, false).first().second)
    }

    @Test fun everySectionIsOnOnePageAndNoPageIsEmpty() {
        for (h in platforms) {
            val here = SettingsIndex.entries.filter { it.row == null && it.offered(h) }.map { it.section }
            for (s in here) assertEquals("$s", SettingsSections.page(s, h.dev), opened(s, h))
            for ((c, says) in pages(h)) {
                assertTrue("$c", here.any { SettingsSections.page(it, h.dev) == c && it.outer == null })
                assertTrue("$c", says.isNotBlank())
            }
        }
        for (s in SettingsSection.entries) s.outer?.let { assertEquals("$s sits in $it", it.category, s.category) }
    }

    /** SettingsScreen draws a section only where [SettingsSections] says, so it can't be on two pages or on none. */
    @Test fun everySectionIsDrawnByThePagesRule() {
        val code = File("src/main/java/org/oceanlive/nova/ui/SettingsScreen.kt").readText()
        val ownPage = SettingsSection.entries.filter { it.outer == null && (it.category != SettingsCategory.DEVELOPER || it == SettingsSection.DASHCAM) }
        assertEquals(emptyList<SettingsSection>(), ownPage.filter { s -> Regex("shows\\(SettingsSection\\.$s\\)").findAll(code).count() != 1 })
        for (l in code.lines()) Regex("(?<!\\w)Group\\(SettingsSection\\.(\\w+)").find(l)?.let { m ->
            assertTrue(l.trim(), "shows(SettingsSection.${m.groupValues[1]})" in l || m.groupValues[1] == "DASHCAM")
        }
    }

    @Test fun everyHelpButtonOpensItsPage() {
        val guide = HelpContent.parse(File("src/main/assets/help/nova_help.json").readText())
        val targets = guide.sections.flatMap { it.entries }.flatMap { it.actions }.mapNotNull { HelpContent.target(it.id) as? HelpTarget.Settings }
        assertTrue(targets.size > 50)
        for (h in platforms) for (t in targets) if (SettingsSections.available(t, h.hardware, h.icc, h.tabs, h.display))
            assertEquals("${t.section}", t.section.category, opened(t.section, h))
        // on the car every button is there
        for (t in targets) assertTrue("${t.section}", shown(t.section, icc))
    }

    @Test fun everySearchResultOpensItsPage() {
        for (h in platforms) for (e in SettingsIndex.entries.filter { it.offered(h) }) {
            SettingsFound.open(e)
            val r = SettingsFocus.flow.value!!
            assertEquals(e.section, r.section)
            assertEquals(e.place, e.section.category, opened(r.section, h))
            assertTrue(e.place, e.place.startsWith(e.section.category.title + " › ") || (e.row == null && e.place == e.section.category.title))
            SettingsFocus.done(r)
            SettingsFound.done(SettingsFound.target!!)
        }
    }

    /** Every link in the code (the dock's shortcuts, the quick settings, Apps, the climate bar) is to a section the car has. */
    @Test fun everyLinkInTheAppOpensItsPage() {
        val link = Regex("(?:SettingsFocus\\.request\\(|Tab\\.SETTINGS, |SettingsRow\\([^\\n]*|SETTINGS_SECTION = org\\.oceanlive\\.nova\\.ui\\.)SettingsSection\\.(\\w+)")
        val linked = File("src/main/java").walkTopDown().filter { it.extension == "kt" }
            .flatMap { f -> link.findAll(f.readText()).map { SettingsSection.valueOf(it.groupValues[1]) } }.toSet()
        assertTrue("$linked", linked.containsAll(listOf(SettingsSection.THEME, SettingsSection.UPDATES, SettingsSection.WIFI, SettingsSection.CAR_DATA,
            SettingsSection.DOCK_SHORTCUTS, SettingsSection.DRIVING, SettingsSection.DASHCAM, SettingsSection.VOICE)))
        for (s in linked) {
            assertTrue("$s", shown(s, icc))
            for (h in listOf(icc, icc.copy(dev = true))) assertEquals("$s", SettingsSections.page(s, h.dev), opened(s, h))
        }
    }

    /** Without its section a request opens the start page, never an empty one. */
    @Test fun aSectionThisNovaHasNotOpensTheStartPage() {
        assertNull(opened(SettingsSection.CAMPING, box))
        assertNull(opened(SettingsSection.MEMORY, icc))
        assertEquals(SettingsCategory.DEVELOPER, opened(SettingsSection.MEMORY, icc.copy(dev = true)))
        // the dashcam's clips can be deleted under About after Developer options went off
        assertEquals(SettingsCategory.UPDATES, opened(SettingsSection.DASHCAM, icc))
        assertEquals(SettingsCategory.DEVELOPER, opened(SettingsSection.DASHCAM, icc.copy(dev = true)))
    }

    @Test fun backClosesOneThingAtATime() {
        val p = place()
        assertFalse(p.back())
        p.show(SettingsCategory.UPDATES)
        p.showDriveCheck()
        assertTrue(p.back() && !p.driveCheck)
        assertEquals(SettingsCategory.UPDATES, p.page)
        assertTrue(p.back())
        assertNull(p.page)
        assertFalse(p.back())
        // Help lies over the start page, and its button leads to a section's page
        p.showHelp()
        assertTrue(p.help && p.back() && !p.help)
        p.showHelp()
        p.show(SettingsSection.VOICE, false, SettingsCategory.entries)
        assertTrue(!p.help && p.page == SettingsCategory.VOICE)
        p.show(null as SettingsCategory?)
        assertNull(p.page)
    }

    @Test fun theCategoriesIdsStayWhatTheyAre() {
        assertEquals(listOf("look", "dock", "climate", "driving", "navigation", "voice", "drivers", "car", "updates", "developer"), SettingsCategory.entries.map { it.id })
        for (c in SettingsCategory.entries) assertEquals(c, SettingsCategory.of(c.id))
        assertNull(SettingsCategory.of(null))
    }

    /** The icons in the app are the SVGs in android/icons/settings. */
    @Test fun theIconsAreTheDrawings() {
        val code = File("src/main/java/org/oceanlive/nova/ui/Icons.kt").readText()
        val drawings = File("../icons/settings").listFiles { f -> f.extension == "svg" }.orEmpty()
        assertEquals(13, drawings.size)
        for (f in drawings) assertTrue(f.name, "(\"" + Regex(" d=\"([^\"]+)\"").findAll(f.readText()).joinToString(" ") { it.groupValues[1] } + "\")" in code)
        assertNotNull(NovaIcon.CHEVRON_LEFT.path)
    }
}
