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

    @Test fun slowWindowConfirmationDoesNotAddAnotherFullDelay() {
        assertEquals(1400L, remainingFadeWait(0))
        assertEquals(250L, remainingFadeWait(1150))
        assertEquals(0L, remainingFadeWait(2000))
    }
}
