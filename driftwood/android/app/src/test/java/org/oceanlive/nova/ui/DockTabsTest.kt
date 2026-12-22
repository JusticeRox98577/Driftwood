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

    @Test fun roadIsOnlyOnTheIcc() {
        // the Road view (beta) reads driver assist through the head unit's vehicle-data bridge
        assertTrue(Tab.ROAD in DockTabs.platformTabs(false, org.oceanlive.nova.Platform.ICC))
        assertTrue(Tab.ROAD in DockTabs.hideable(DockTabs.platformTabs(false, org.oceanlive.nova.Platform.ICC)))
        assertFalse(Tab.ROAD in DockTabs.platformTabs(false, org.oceanlive.nova.Platform.AI_BOX))
        assertFalse(Tab.ROAD in DockTabs.platformTabs(false, org.oceanlive.nova.Platform.NOVA_HW))
        for (p in org.oceanlive.nova.Platform.entries) assertFalse(Tab.ROAD in DockTabs.platformTabs(true, p))
    }

    @Test fun aScreenOpensOnlyWhereItsTabIs() {
        val tabs = listOf(Tab.HOME, Tab.NAVIGATE, Tab.SETTINGS)
        assertEquals(Tab.NAVIGATE, DockTabs.firstShown(tabs, Tab.ROUTE, Tab.NAVIGATE))
        assertEquals(null, DockTabs.firstShown(tabs, Tab.ROUTE, Tab.CHARGE))
    }
}
