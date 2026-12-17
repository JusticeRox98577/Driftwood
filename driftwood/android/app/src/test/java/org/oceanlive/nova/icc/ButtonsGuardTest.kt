package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ButtonsGuardTest {
    @Test fun rebindsOnlyASwitchedOnServiceThatIsNotRunning() {
        assertTrue(ButtonsGuard.shouldRebind(switchedOn = true, running = false, adbWorks = true))
        assertFalse(ButtonsGuard.shouldRebind(switchedOn = true, running = true, adbWorks = true))
        assertFalse(ButtonsGuard.shouldRebind(switchedOn = false, running = false, adbWorks = true))     // the owner's choice
        assertFalse(ButtonsGuard.shouldRebind(switchedOn = true, running = false, adbWorks = false))
    }

    @Test fun offHalfKeepsEveryOtherService() {
        val list = "com.vendor/.Outer\$Svc:org.oceanlive.nova/.icc.BackButtonService:com.other/.A"
        assertEquals("com.vendor/.Outer\$Svc:com.other/.A", ButtonsGuard.withoutBackButton(list))
        assertEquals("", ButtonsGuard.withoutBackButton("org.oceanlive.nova/org.oceanlive.nova.icc.BackButtonService"))
        assertEquals("", ButtonsGuard.withoutBackButton(null))
        // and the "on" half puts it back with the others
        assertTrue(Setup.hasBackButton(Setup.withBackButton(ButtonsGuard.withoutBackButton(list))))
        assertTrue(Setup.withBackButton(ButtonsGuard.withoutBackButton(list)).startsWith("com.vendor/.Outer\$Svc:com.other/.A:"))
    }
}
