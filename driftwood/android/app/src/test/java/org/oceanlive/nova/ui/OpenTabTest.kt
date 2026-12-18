package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class OpenTabTest {
    private val all = Tab.entries.toList()

    @Test fun aNovaThatComesBackOpensOnTheLastTab() {
        assertEquals(Tab.SETTINGS, OpenTab.startTab(Tab.SETTINGS, Tab.HOME, all))            // the floating Nova after the keyboard
        assertEquals(Tab.HOME, OpenTab.startTab(Tab.SETTINGS, Tab.HOME, all - Tab.SETTINGS))  // hidden from the dock since
        assertEquals(Tab.STATUS, OpenTab.startTab(null, Tab.STATUS, all))                     // nothing opened yet
        assertEquals(Tab.HOME, OpenTab.startTab(null, Tab.WATCH, all - Tab.WATCH))            // the start isn't offered here
        assertEquals(Tab.ROAD, OpenTab.startTab(Tab.ROAD, Tab.HOME, all))                      // the Road view (beta) comes back too
        assertEquals(Tab.HOME, OpenTab.startTab(Tab.ROAD, Tab.HOME, all - Tab.ROAD))          // not on this platform
    }
}
