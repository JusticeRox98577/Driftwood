package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.nav.map.MapTheme

/** Which signs stand before the settings (ui/SettingSigns.kt). */
class SettingSignsTest {
    private val source by lazy { java.io.File("src/main/java/org/oceanlive/nova").walk().filter { it.extension == "kt" && it.name != "SettingSigns.kt" }.joinToString("\n") { it.readText() } }

    @Test fun `every name in the table is a setting's`() {
        val gone = SETTING_SIGNS.keys.filter { "\"$it\"" !in source }
        assertTrue("renamed or gone: $gone", gone.isEmpty())
    }

    @Test fun `a part of another setting has none, and neither has an unknown name`() {
        for (t in listOf("Theme Android Settings", "Motion effects", "Keys over AutoKit", "Car data goes to", "No such setting")) assertNull(t, signOf(t))
    }

    @Test fun `the names every look has carry the same sign as their page`() {
        assertEquals(Sign.Line(NovaIcon.WIFI), signOf("Wi-Fi"))
        assertEquals(Sign.Line(NovaIcon.BLUETOOTH), signOf("Bluetooth"))
        assertEquals(Sign.Driftwood, signOf("This Driftwood"))
        assertEquals(Sign.CoastPlay, signOf("CoastPlay"))
    }

    @Test fun `most sections have a sign, and no page is a column of one`() {
        for (c in SettingsCategory.entries) {
            val signs = c.groups.mapNotNull(::signOf)
            assertTrue("${c.name}: ${c.groups.filter { signOf(it) == null }}", signs.size * 2 >= c.groups.size)
            if (c.groups.size > 2) assertTrue(c.name, signs.groupingBy { it }.eachCount().values.max() <= maxOf(2, c.groups.size / 2))
        }
    }

    @Test fun `day and night in the map's order`() {
        assertEquals(MapTheme.Mode.entries.size, DAY_SIGNS.size)
        assertEquals(Sign.Line(NovaIcon.SUN), DAY_SIGNS[MapTheme.Mode.DAY.ordinal])
        assertEquals(Sign.Line(NovaIcon.MOON), DAY_SIGNS[MapTheme.Mode.NIGHT.ordinal])
        assertNotNull(DAY_SIGNS[MapTheme.Mode.AUTO.ordinal])
    }
}
