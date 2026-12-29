package org.oceanlive.nova.ui

import org.junit.Assert.*
import org.junit.Test

class PanelResizeTest {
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

    @Test fun slowWindowConfirmationDoesNotAddAnotherFullDelay() {
        assertEquals(1400L, remainingFadeWait(0))
        assertEquals(250L, remainingFadeWait(1150))
        assertEquals(0L, remainingFadeWait(2000))
    }
}
