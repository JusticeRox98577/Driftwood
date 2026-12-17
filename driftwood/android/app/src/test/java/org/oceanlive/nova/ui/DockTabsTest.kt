package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DockTabsTest {
    private val all = Tab.entries.toList()

    @Test fun nothingHiddenKeepsAll() = assertEquals(all, DockTabs.filter(all, emptySet()))

    @Test fun homeAndSettingsAlwaysStay() {
        val out = DockTabs.filter(all, Tab.entries.map { it.name }.toSet())
        assertEquals(listOf(Tab.HOME, Tab.SETTINGS), out)
    }

    @Test fun unknownNamesIgnored() =
        assertEquals(all - Tab.MEDIA, DockTabs.filter(all, setOf("MEDIA", "NOPE", "charge", "")))

    @Test fun orderPreserved() {
        val reversed = all.reversed()
        assertEquals(reversed - Tab.CAR - Tab.APPS, DockTabs.filter(reversed, setOf("APPS", "CAR")))
    }

    @Test fun onlyFiltersWhatThePlatformOffers() {
        val icc = DockTabs.platformTabs(false, org.oceanlive.nova.Platform.ICC)
        assertFalse(Tab.STATUS in icc)
        assertFalse(Tab.STATUS in DockTabs.filter(icc, emptySet()))
        assertTrue(DockTabs.hideable(icc).none { it in DockTabs.ALWAYS })
    }
}
