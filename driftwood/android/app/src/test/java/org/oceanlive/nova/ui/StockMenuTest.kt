package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.Platform

/** The Stock look's menu: its keys, and how every page of Driftwood is reached from them. */
class StockMenuTest {
    private val all = Tab.entries.toList()
    private val icc = DockTabs.platformTabs(false, Platform.ICC)

    @Test fun energyIsTheBatteryDestination() {
        val pages = StockMore.of(Tab.BATTERY, icc)
        assertTrue(pages.containsAll(listOf(StockMore.DASH, StockMore.TRIPS, StockMore.V12)))
        assertEquals("Energy", Tab.BATTERY.label)
        assertTrue(pages.none { it.page == "energy" })
        assertNull(energyDetail(null))
        assertNull(energyDetail("energy"))
        for (page in listOf("trips", "details", "cheap", "dash", "12v")) assertEquals(page, energyDetail(page))
    }

    @Test fun everyTabIsInExactlyOneKey() {
        for (t in Tab.entries) assertEquals("$t", 1, StockKey.entries.count { t in it.tabs })
        assertEquals(Tab.entries.toSet(), StockKey.entries.flatMap { it.tabs }.toSet())
        for (t in Tab.entries) assertTrue(t in StockMenu.of(t).tabs)
    }

    @Test fun theStockKeysInTheStockOrder() {
        assertEquals(listOfNotNull("Home", "Map", "Media", "Phone".takeIf { org.oceanlive.nova.phone.Calls.OFFERED }, "Car", "Energy", "Apps", "CoastPlay", "Climate", "Settings"), StockMenu.keys(icc, coastPlay = true).map { it.label })
        // CoastPlay's key only where CoastPlay is
        assertEquals(StockMenu.keys(icc, true) - StockKey.COASTPLAY, StockMenu.keys(icc, false))
        // no phone key where there is no Phone page
        assertEquals(listOf("Home", "Map", "Media", "Car", "Energy", "Apps", "CoastPlay", "Climate", "Settings"), StockMenu.keys(DockTabs.platformTabs(false, Platform.ICC, phone = false), coastPlay = true).map { it.label })
    }

    /** Installed or removed while Driftwood is open: the key comes and goes, and Settings' button with it. */
    @Test fun coastPlaysKeyFollowsWhatIsInstalled() {
        val was = coastPlaySeen
        try {
            // one answer for all who ask, and whoever draws from it is told when it changes
            val told = mutableSetOf<Any>()
            fun drawn() = androidx.compose.runtime.snapshots.Snapshot.observeForTest(told) { StockKey.COASTPLAY in StockMenu.keys(icc, coastPlaySeen != null) }
            coastPlaySeen = null; assertFalse(drawn()); assertEquals("its change is seen", 1, told.size)
            coastPlaySeen = "com.coastplay"; assertTrue(drawn())
            coastPlaySeen = null; assertFalse(drawn())
        } finally { coastPlaySeen = was }
        val src = java.io.File("src/main/java/org/oceanlive/nova/ui")
        val asks = java.io.File(src, "StockMenu.kt").readText().substringAfter("internal fun rememberCoastPlay()").substringBefore("\n}\n")
        assertTrue("asked again when an app comes or goes", "OnAppsChanged { apps++ }" in asks && "LaunchedEffect(apps)" in asks)
        val watch = java.io.File(src, "WatchScreen.kt").readText().substringAfter("internal fun OnAppsChanged(").substringBefore("\n}\n")
        for (a in listOf("ACTION_PACKAGE_ADDED", "ACTION_PACKAGE_REMOVED", "ACTION_PACKAGE_REPLACED", "OnResume")) assertTrue(a, a in watch)
        for (f in listOf("StockFrame.kt", "StockFirst.kt")) assertTrue(f, "rememberCoastPlay()" in java.io.File(src, f).readText())
    }

    /** Runs [block] and notes in [read] every state it reads. */
    private fun <T> androidx.compose.runtime.snapshots.Snapshot.Companion.observeForTest(read: MutableSet<Any>, block: () -> T): T {
        val s = takeSnapshot { read += it }
        return try { s.enter(block) } finally { s.dispose() }
    }

    @Test fun oneDividerOverTheLowerGroup() {
        val keys = StockMenu.keys(icc, true)
        assertEquals(listOf(StockKey.APPS), keys.filter { StockMenu.dividerOver(it, keys) })
        // Apps hidden by the owner: the line moves on to the next key
        val less = StockMenu.keys(icc - Tab.APPS - Tab.STORE, false)
        assertEquals(listOf(StockKey.CLIMATE), less.filter { StockMenu.dividerOver(it, less) })
        // everything hidden that can be: Home, the line, Settings
        val least = StockMenu.keys(DockTabs.ALWAYS, false)
        assertEquals(listOf(StockKey.HOME, StockKey.SETTINGS), least)
        assertEquals(listOf(StockKey.SETTINGS), least.filter { StockMenu.dividerOver(it, least) })
    }

    @Test fun aKeyOpensItsPlainPage() {
        for ((key, tab) in mapOf(StockKey.HOME to Tab.HOME, StockKey.NAV to Tab.NAVIGATE, StockKey.MUSIC to Tab.MEDIA, StockKey.PHONE to Tab.PHONE, StockKey.CAR to Tab.CAR, StockKey.ENERGY to Tab.BATTERY,
                StockKey.APPS to Tab.APPS, StockKey.CLIMATE to Tab.CLIMATE, StockKey.SETTINGS to Tab.SETTINGS)) assertEquals(tab, StockMenu.entry(key, all))
        assertNull(StockMenu.entry(StockKey.COASTPLAY, all))
        // the owner hid it: the key's next page, and no key once all are hidden
        assertEquals(Tab.CHARGE, StockMenu.entry(StockKey.ENERGY, all - Tab.BATTERY)); assertEquals(Tab.STATUS, StockMenu.entry(StockKey.CAR, all - Tab.CAR))
        // the car has a key of its own: Energy is never lit for its pages
        for (t in listOf(Tab.CAR, Tab.STATUS, Tab.ROAD)) assertEquals(StockKey.CAR, StockMenu.of(t))
        assertEquals(Tab.ROUTE, StockMenu.entry(StockKey.NAV, all - Tab.NAVIGATE))
        assertFalse(StockKey.NAV in StockMenu.keys(all - Tab.NAVIGATE - Tab.ROUTE, false))
    }

    @Test fun homesMoreIsItsOwnExtrasOnTheCar() {
        assertEquals(StockMore.of(Tab.HOME, icc), StockMenu.homeExtras(icc, carPicture = true))
        assertEquals(listOf("Trips", "Chargers", "Trip planner", "Road view", "Cameras", "Files from your phone", "Help"), StockMenu.homeExtras(icc, carPicture = true).map { it.title })
        assertEquals("Car has its own key, with its picture or without", StockMenu.homeExtras(icc, carPicture = true), StockMenu.homeExtras(icc, carPicture = false))
    }

    /** Whatever the owner hides, on every kind of device: each page offered is one or two taps away. */
    @Test fun everyPageOfferedCanBeReached() {
        for (hardware in listOf(false, true)) for (p in Platform.entries) {
            val here = DockTabs.platformTabs(hardware, p)
            val hideable = DockTabs.hideable(here)
            for (bits in 0 until (1 shl hideable.size)) for (car in listOf(false, true)) {
                val hidden = hideable.filterIndexed { i, _ -> bits shr i and 1 == 1 }.toSet()
                val tabs = here - hidden
                val reached = StockMenu.reached(tabs, car) + StockMenu.homeExtras(tabs, car).map { it.tab }
                assertEquals("$p hidden $hidden", tabs.toSet(), reached.toSet())
            }
        }
    }
}
