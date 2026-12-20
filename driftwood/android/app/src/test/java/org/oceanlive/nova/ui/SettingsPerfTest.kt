package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsPerfTest {
    @Test fun throttleLetsTheFirstValueThroughAtOnce() {
        val t = Throttle(100)
        assertTrue(t.ready(5_000))
    }

    @Test fun throttleHoldsValuesInsideTheInterval() {
        val t = Throttle(100)
        assertTrue(t.ready(1_000))
        assertFalse(t.ready(1_016))   // 60 moves a second: most are held
        assertFalse(t.ready(1_099))
        assertTrue(t.ready(1_100))    // at most one every 100 ms
        assertFalse(t.ready(1_150))
        assertTrue(t.ready(1_250))
    }

    @Test fun aDragAt60HzPreviewsAboutTenTimesASecond() {
        val t = Throttle(DOCK_PREVIEW_MS)
        val passed = (0 until 60).count { t.ready(10_000L + it * 16L) }
        assertTrue("passed $passed", passed in 9..11)
    }

    @Test fun throttleResetLetsTheNextValueThrough() {
        val t = Throttle(100)
        assertTrue(t.ready(1_000))
        assertFalse(t.ready(1_010))
        t.reset()
        assertTrue(t.ready(1_020))
    }

    @Test fun throttleAtTimeZeroStillCounts() {
        val t = Throttle(100)
        assertTrue(t.ready(0))
        assertFalse(t.ready(50))
    }

    @Test fun warmUpNamesArePrefsFilesOnly() {
        assertEquals(listOf("nova", "back_button", "bb_prefs"),
            SettingsWarmUp.names(listOf("nova.xml", "back_button.xml", "nova.xml.bak", "bb_prefs.xml", "notes.txt", ".xml", "x.bak.xml")))
        assertEquals(emptyList<String>(), SettingsWarmUp.names(emptyList()))
    }
}
