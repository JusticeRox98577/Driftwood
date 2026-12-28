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

    @Test fun theHomeCommandAlwaysSaysHowItEnded() {
        assertEquals("cmd package set-home-activity org.oceanlive.nova/org.oceanlive.nova.ui.MainActivity 2>&1; echo \"exit \$?\"",
            Setup.homeCommand("org.oceanlive.nova"))
    }

    @Test fun aHomeScreenThatDidntChangeSaysWhyAndWhatToDo() {
        val silent = Setup.homeKept("exit 0")
        assertEquals("Android kept the old home screen and didn't say why (exit 0). " + Setup.PICK_HOME, silent)
        assertEquals("Android kept the old home screen and didn't say why. " + Setup.PICK_HOME, Setup.homeKept(""))
        assertEquals("Android kept the old home screen, though it said it changed. " + Setup.PICK_HOME, Setup.homeKept("Success\nexit 0"))
        assertEquals("Android kept the old home screen: cmd: Can't find service: package. " + Setup.PICK_HOME,
            Setup.homeKept("cmd: Can't find service: package\nexit 20"))
    }
}
