package org.oceanlive.nova.ui

import androidx.compose.runtime.mutableStateOf
import app.cash.paparazzi.Paparazzi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Platform
import java.io.File

/** Settings' start page (ui/SettingsStart.kt): every section is on exactly one page, in every look and on every kind of screen, and every link opens the right one. */
class SettingsStartTest {
    /** Tab and its icons need Android's graphics: this loads them, whichever test runs first. */
    @get:Rule val paparazzi = Paparazzi()

    private fun here(hardware: Boolean, icc: Boolean, dev: Boolean = false) = SettingsHere(hardware, icc, DockTabs.platformTabs(hardware, if (icc) Platform.ICC else Platform.AI_BOX),
        display = true, dev = dev, box = !hardware && !icc, obd = true, coastPlay = true, sound = icc, cameras = icc, fisker = icc)
    private val car = here(hardware = false, icc = true)
    /** The second one has every page there can be, the Phone page of the owner's build too. */
    private val screens = listOf(car, car.copy(dev = true, tabs = Tab.entries), here(hardware = false, icc = false), here(hardware = true, icc = false))

    /** Settings' own sections there are on [h], as the search knows them (SettingsSearchTest: it knows all there are). */
    private fun sections(h: SettingsHere) = SettingsIndex.entries.filter { it.row == null && it.outer == null && !it.dev && it.page == null && it.offered(h) }.map { it.section }

    @Test fun everySectionIsOnExactlyOnePage() {
        val listed = SettingsCategory.entries.flatMap { it.groups.toList() }
        assertEquals("a section on two pages", emptySet<String>(), listed.groupBy { it }.filterValues { it.size > 1 }.keys)
        assertEquals("every section, and none that isn't there any more", screens.flatMap { sections(it) }.toSet(), listed.toSet())
        for (h in screens) assertEquals(sections(h).sorted(), SettingsCategory.listed(h).values.flatten().sorted())
        // OV Oops has them under its nine names
        val names = StockName.entries.flatMap { it.groups.toList() }
        assertEquals(names.size, names.toSet().size)
        assertEquals(screens.flatMap { sections(it.copy(oops = true)) }.toSet(), names.toSet())
    }

    @Test fun aPageWithNothingOnItIsNotListed() {
        assertEquals(SettingsCategory.entries.toList(), SettingsCategory.listed(car).keys.toList())
        for (h in screens) assertTrue(SettingsCategory.listed(h).values.none { it.isEmpty() })
        assertFalse(SettingsCategory.CLIMATE in SettingsCategory.listed(here(hardware = true, icc = false)))
        assertFalse(SettingsCategory.DRIVING in SettingsCategory.listed(here(hardware = false, icc = false)))
        assertTrue(SettingsCategory.listed(car).values.flatten().none { it == "Developer tools" || it == "Dashcam (test)" })
    }

    /** Help's buttons, the shortcuts, the tiles and the search name a section: it is on a page there is. */
    @Test fun everyLinkOpensThePageOfItsSection() {
        val help = HelpContent.parse(File("src/main/assets/help/nova_help.json").readText()).sections.flatMap { s -> s.entries.flatMap { it.actions } }
            .mapNotNull { (HelpContent.target(it.id) as? HelpTarget.Settings)?.group }
        val code = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.flatMap { f ->
            Regex("""(?:SettingsFocus\.request\(|go\(Tab\.SETTINGS, )"([^"]+)"""").findAll(f.readText()).map { it.groupValues[1] } }.toList()
        assertTrue(help.size > 10 && code.size > 10)
        for (t in (help + code).toSet()) assertTrue(t, SettingsCategory.entries.count { c -> c.groups.any { it.equals(t, ignoreCase = true) } } == 1)
        for (h in screens) for (e in SettingsIndex.of(h)) if (!e.dev && e.page == null) {
            val section = e.outer ?: e.section
            assertTrue("$section / ${e.title}", section in SettingsCategory.listed(h)[SettingsCategory.of(section)].orEmpty())
        }
    }

    /** "More", then the name, then the start page, where Back isn't Settings' own; a page that was given none (a picture's) has no start page. */
    @Test fun backGoesToTheStartPageInOvOops() {
        val place = mutableStateOf<String?>(null)
        val st = StockSettingsState(StockName.GENERAL, place = place)
        assertTrue(st.start)
        st.show(StockName.DRIVING, more = true); assertFalse(st.start); assertEquals(StockName.DRIVING, StockName.of(place.value!!))
        st.back(); assertFalse(st.more); assertFalse(st.start)
        st.back(); assertTrue(st.start); assertNull(place.value)
        assertFalse(StockSettingsState().start || StockSettingsState().hasStart)
    }

    /** The open page is kept by a section on it, so choosing another look under Theme stays with the themes. */
    @Test fun anotherLookStaysOnTheThemes() {
        assertEquals(StockName.DISPLAY, StockName.of(SettingsCategory.LOOK.groups.first()))
        assertEquals(SettingsCategory.LOOK, SettingsCategory.of(StockName.DISPLAY.groups.first()))
        assertEquals("a link to Map opens the same page", "Theme", SettingsCategory.asked(SettingsFocus.Request("Map", 1, 0)))
        assertEquals("a section inside another", SettingsCategory.CAR.groups.first(), SettingsCategory.asked(SettingsFocus.Request("Adapter", 1, 0, outer = "Car data")))
    }

    @Test fun theLineNamesWhatFitsAndCutsNothing() {
        assertEquals("Voice, Copilot", startLine(listOf("Voice", "Copilot"), 40))
        assertEquals("One, Two, and more", startLine(listOf("One", "Two", "Three", "Four"), 18))
        assertEquals("", startLine(emptyList(), 18))
        for (h in screens) for (has in SettingsCategory.listed(h).values) assertTrue(startLine(has, 110).length <= 110)
    }
}
