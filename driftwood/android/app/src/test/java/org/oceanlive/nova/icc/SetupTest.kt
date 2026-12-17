package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupTest {
    @Test fun findsBothForms() {
        assertTrue(Setup.hasBackButton("a/.X:org.oceanlive.nova/.icc.BackButtonService"))
        assertTrue(Setup.hasBackButton("org.oceanlive.nova/org.oceanlive.nova.icc.BackButtonService"))
        assertFalse(Setup.hasBackButton(null))
        assertFalse(Setup.hasBackButton("com.other/.Svc"))
    }

    @Test fun addsWithoutDroppingOthers() {
        assertEquals(Setup.BACK_BUTTON, Setup.withBackButton(null))
        assertEquals(Setup.BACK_BUTTON, Setup.withBackButton(""))
        assertEquals("com.other/.Svc:" + Setup.BACK_BUTTON, Setup.withBackButton("com.other/.Svc"))
        assertEquals("com.other/.Svc:" + Setup.BACK_BUTTON, Setup.withBackButton("com.other/.Svc:" + Setup.BACK_BUTTON))
    }

    @Test fun quotesTheListForTheShell() {
        assertEquals("settings put secure enabled_accessibility_services 'com.vendor/.Outer\$Svc:" + Setup.BACK_BUTTON + "'",
            Setup.putServicesCommand("com.vendor/.Outer\$Svc:" + Setup.BACK_BUTTON))
        assertEquals("settings put secure enabled_accessibility_services 'a'\\''b'", Setup.putServicesCommand("a'b"))
    }
}
