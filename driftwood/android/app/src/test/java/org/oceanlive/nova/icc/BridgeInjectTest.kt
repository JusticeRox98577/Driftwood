package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Test

class BridgeInjectTest {
    /** The Home key asked "Select a Home app" on a car without a default one (2026-12-29). */
    @Test fun afterTheUpdaterDriftwoodItselfComesBack() {
        assertEquals("am start --activity-no-animation -n org.oceanlive.nova/org.oceanlive.nova.ui.MainActivity",
            BridgeInject.backCommand("org.oceanlive.nova"))
        assertEquals(false, BridgeInject.busy.value)
    }
}
