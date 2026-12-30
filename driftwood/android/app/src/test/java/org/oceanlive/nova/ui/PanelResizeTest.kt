package org.oceanlive.nova.ui

import org.junit.Assert.*
import org.junit.Test

class PanelResizeTest {
    @Test fun reserveOreoResizeAreaWhenAccessibilityIsOff() {
        assertEquals(25, returnButtonClearance(0.8f, false))
        assertEquals(31, returnButtonClearance(1f, false))
        assertEquals(0, returnButtonClearance(0.8f, true))
        assertTrue(282 - returnButtonClearance(0.8f, false) < 258)
    }

    @Test fun publicWindowIsOptInOnOreoIccOnly() {
        val setting = CoastPlayWindowSetting
        for (build in listOf("iccPublic", "iccTester", "iccFast", "iccLocal")) {
            assertTrue(setting.eligible(27, true, build))
            assertFalse(setting.eligible(27, false, build))
            assertFalse(setting.eligible(28, true, build))
            assertEquals(build == "iccLocal", setting.defaultOn(build))
        }
        assertFalse(setting.eligible(27, true, "release"))
        assertFalse(setting.eligible(27, true, "debug"))
    }

    /** Android reads the setting when it boots: until the screen was restarted there are no windows, also after a restart of Driftwood alone. */
    @Test fun aSettingJustWrittenWaitsForTheNextBoot() {
        val setting = CoastPlayWindowSetting
        assertTrue(setting.waitsForBoot(writtenIn = 12, boot = 12))
        assertFalse(setting.waitsForBoot(writtenIn = 12, boot = 13))
        // it was on before Driftwood asked, or this Android doesn't count its boots
        assertFalse(setting.waitsForBoot(writtenIn = -1, boot = 12)); assertFalse(setting.waitsForBoot(writtenIn = -1, boot = -1))
    }

    @Test fun theSwitchFromBeforeIsKeptAsAChoice() {
        val setting = CoastPlayWindowSetting
        assertEquals(listOf("OpenStreetMap", "CoastPlay", "Automatic"), HomeMap.entries.map { it.label })
        for (build in listOf("iccPublic", "iccLocal")) {
            assertEquals(HomeMap.COASTPLAY, setting.choice(null, true, build))
            assertEquals(HomeMap.OPENSTREETMAP, setting.choice(null, false, build))
            for (map in HomeMap.entries) assertEquals(map, setting.choice(map.name, null, build))
        }
        // nothing saved yet
        assertEquals(HomeMap.OPENSTREETMAP, setting.choice(null, null, "iccPublic")); assertEquals(HomeMap.COASTPLAY, setting.choice(null, null, "iccLocal"))
        assertEquals("a word from a later Driftwood", HomeMap.OPENSTREETMAP, setting.choice("ELSE", null, "iccPublic"))
    }

    @Test fun returnButtonCanCoverTheResizeHandleButNeverThePlayer() {
        // Both measured buttons end inside the resize handle (y=59..82).
        assertTrue(returnButtonFits(470, 29, 611, 74, 83))
        assertTrue(returnButtonFits(442, 29, 639, 74, 83))
        assertFalse(returnButtonFits(442, 29, 639, 84, 83))
        assertFalse(returnButtonFits(442, 29, 442, 74, 83))
        assertFalse(returnButtonFits(442, -1, 639, 74, 83))
    }
}
