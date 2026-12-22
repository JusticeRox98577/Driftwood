package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.AppLibrary
import org.oceanlive.nova.icc.Grants
import org.oceanlive.nova.icc.HeadUnit
import org.oceanlive.nova.link.Gear

class DiagTextTest {
    @Test fun aLongLogIsShownInPieces() {
        assertEquals(listOf("a", "", "b"), LogLines.of("a\n\nb"))
        val one = LogLines.of("x".repeat(LogLines.PIECE * 2 + 1))
        assertEquals(listOf(LogLines.PIECE, LogLines.PIECE, 1), one.map { it.length })
        val long = LogLines.of("y".repeat(LogLines.MAX_CHARS + 7))
        assertTrue(long.last().contains("7 more"))
        assertEquals(LogLines.MAX_CHARS, long.dropLast(1).sumOf { it.length })
    }

    @Test fun theGearCheckNeedsAGear() {
        assertFalse(DriveCheck.gearKnown(null)); assertFalse(DriveCheck.gearKnown(Gear.UNKNOWN)); assertTrue(DriveCheck.gearKnown(Gear.P))
    }

    @Test fun theLibraryIdIsShownShort() {
        assertEquals("012345…", AppLibrary.short("0123456789abcdef0123456789abcdef"))
        assertEquals("", AppLibrary.short(""))
    }

    @Test fun compilingAllAppsLetsGoOfTheAdbConnection() {
        val c = Grants.compileAllCommand("/data/local/tmp/x")
        assertTrue(c.contains("</dev/null >\$L 2>&1 &")); assertTrue(c.startsWith("L=/data/local/tmp/x;"))
    }

    @Test fun theCarsTireWarningIsShown() {
        val on = mapOf(HeadUnit.TIRE_WARNING to 1.0); val off = mapOf(HeadUnit.TIRE_WARNING to 0.0)
        assertEquals(true, TireText.warning(on, linkUp = false)); assertEquals(false, TireText.warning(off, linkUp = true))
        assertEquals(null, TireText.warning(off, linkUp = false)); assertEquals(null, TireText.warning(emptyMap(), linkUp = true))
        assertEquals(TireText.CHECK, TireText.onCar(on))
        assertEquals(null, TireText.onCar(off))                              // the Ocean reports no pressures: no "Tires OK"
    }

    @Test fun quickSettingsListOnlyWhatCanBeCleared() {
        val summary = android.app.Notification.FLAG_GROUP_SUMMARY
        assertTrue(QuickNotes.listed(own = false, clearable = true, ongoing = false, flags = 0))
        assertFalse(QuickNotes.listed(own = true, clearable = true, ongoing = false, flags = 0))
        assertFalse(QuickNotes.listed(own = false, clearable = false, ongoing = false, flags = 0))
        assertFalse(QuickNotes.listed(own = false, clearable = true, ongoing = true, flags = 0))
        assertFalse(QuickNotes.listed(own = false, clearable = true, ongoing = false, flags = summary))
    }
}
