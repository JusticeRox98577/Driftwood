package org.oceanlive.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformTest {
    @Test fun tellsThemApart() {
        assertEquals(Platform.NOVA_HW, Platform.of(true, "anything", false))
        assertEquals(Platform.ICC, Platform.of(false, "titan_fisker_ed", false))
        assertEquals(Platform.ICC, Platform.of(false, "x86_64", true))      // Fisker's app present
        assertEquals(Platform.AI_BOX, Platform.of(false, "sm6125", false))  // a plug-in Android box
    }

    @Test fun emulatorCountsAsIccOnlyInDebugBuildsWithTheProperty() {
        assertTrue(Platform.simIcc(debugBuild = true, prop = "1"))
        assertTrue(Platform.simIcc(debugBuild = true, prop = " 1\n"))
        assertFalse(Platform.simIcc(debugBuild = false, prop = "1"))      // release, iccFast, iccPublic: never
        assertFalse(Platform.simIcc(debugBuild = true, prop = ""))
        assertFalse(Platform.simIcc(debugBuild = true, prop = "0"))
        assertFalse(Platform.simIcc(debugBuild = true, prop = null))
        assertEquals(Platform.ICC, Platform.of(false, "generic_x86_64", false, simIcc = true))
        assertEquals(Platform.AI_BOX, Platform.of(false, "generic_x86_64", false, simIcc = false))
        assertEquals(Platform.NOVA_HW, Platform.of(true, "generic_x86_64", false, simIcc = true))   // real hardware wins
        assertEquals(Platform.ICC, Platform.of(false, "titan_fisker_ed", false, simIcc = false))    // the car: unchanged
    }

    @Test fun boxDefaultsToRealData() {
        assertEquals(Source.OBD, CarSource.resolve(false, null, null, headUnit = false, box = true))
        assertEquals(Source.DEMO, CarSource.resolve(false, "demo", true, headUnit = false, box = true))   // the owner's choice stays
        assertEquals(Source.DEMO, CarSource.resolve(false, null, null, headUnit = false, box = false))
    }
}
