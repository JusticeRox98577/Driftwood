package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.Platform
import org.oceanlive.nova.nav.NavPlace

/** The five spaces of the redesigned dock and how the old tabs map onto them. */
class SpacesTest {
    private val all = Tab.entries.toList()

    @Test fun everyTabIsInExactlyOneSpace() {
        for (t in Tab.entries) assertEquals("$t", 1, Space.entries.count { t in it.tabs })
        assertEquals(Tab.entries.toSet(), Space.entries.flatMap { it.tabs }.toSet())
    }

    @Test fun tabsLandInTheirSpaces() {
        assertEquals(Space.HOME, Spaces.of(Tab.HOME))
        for (t in listOf(Tab.NAVIGATE, Tab.ROUTE, Tab.CHARGE)) assertEquals(Space.DRIVE, Spaces.of(t))
        for (t in listOf(Tab.MEDIA, Tab.PHONE, Tab.WATCH)) assertEquals(Space.MEDIA, Spaces.of(t))
        for (t in listOf(Tab.CAR, Tab.BATTERY, Tab.CLIMATE, Tab.STATUS, Tab.ROAD)) assertEquals(Space.CAR, Spaces.of(t))
        for (t in listOf(Tab.APPS, Tab.STORE, Tab.SETTINGS)) assertEquals(Space.APPS, Spaces.of(t))
    }

    @Test fun fiveSpacesInDockOrder() =
        assertEquals(listOf("Home", "Drive", "Media", "Car", "Apps"), Spaces.visible(all).map { it.label })

    @Test fun segmentsKeepTheSpaceOrderAndOnlyOfferedTabs() {
        assertEquals(listOf(Tab.CAR, Tab.BATTERY, Tab.CLIMATE, Tab.STATUS, Tab.ROAD), Spaces.segments(Space.CAR, all))
        assertEquals(listOf(Tab.CAR, Tab.STATUS, Tab.ROAD), Spaces.segments(Space.CAR, all - Tab.BATTERY - Tab.CLIMATE))
        // the ICC: Road (beta) after Climate, Status isn't offered there
        val icc = DockTabs.platformTabs(false, Platform.ICC)
        assertEquals(listOf(Tab.CAR, Tab.BATTERY, Tab.CLIMATE, Tab.ROAD), Spaces.segments(Space.CAR, icc))
        assertEquals("Road", Spaces.segmentLabel(Tab.ROAD))
        assertEquals("Controls", Spaces.segmentLabel(Tab.CAR))
        assertEquals("Listen", Spaces.segmentLabel(Tab.MEDIA))
        assertEquals("Battery", Spaces.segmentLabel(Tab.BATTERY))
    }

    @Test fun aSpaceOpensOnItsLastSegmentElseTheFirstOffered() {
        assertEquals(Tab.NAVIGATE, Spaces.entry(Space.DRIVE, all, null))
        assertEquals(Tab.CHARGE, Spaces.entry(Space.DRIVE, all, Tab.CHARGE))
        // the last segment was hidden since: the first one left
        assertEquals(Tab.ROUTE, Spaces.entry(Space.DRIVE, all - Tab.NAVIGATE - Tab.CHARGE, Tab.CHARGE))
        // a remembered tab from another space is never used
        assertEquals(Tab.CAR, Spaces.entry(Space.CAR, all, Tab.MEDIA))
        // nothing of the space offered: Home
        assertEquals(Tab.HOME, Spaces.entry(Space.DRIVE, all - Tab.NAVIGATE - Tab.ROUTE - Tab.CHARGE, null))
    }

    @Test fun hiddenTabsHideTheirSpaceOnlyWhenAllAreHidden() {
        val hidden = setOf("NAVIGATE", "ROUTE")
        val tabs = DockTabs.filter(all, hidden)
        assertTrue(Space.DRIVE in Spaces.visible(tabs))            // Charge is still there
        assertEquals(listOf(Tab.CHARGE), Spaces.segments(Space.DRIVE, tabs))
        val none = DockTabs.filter(all, setOf("NAVIGATE", "ROUTE", "CHARGE"))
        assertFalse(Space.DRIVE in Spaces.visible(none))
        // Home and Apps always stay (Home and Settings can't be hidden)
        val everything = DockTabs.filter(all, Tab.entries.map { it.name }.toSet())
        assertEquals(listOf(Space.HOME, Space.APPS), Spaces.visible(everything))
    }

    @Test fun eachPlatformKeepsEveryOfferedTabReachable() {
        for (hw in listOf(true, false)) for (p in Platform.entries) {
            val tabs = DockTabs.platformTabs(hw, p)
            val reachable = Spaces.visible(tabs).flatMap { Spaces.segments(it, tabs) }
            assertEquals("$p hw=$hw", tabs.toSet(), reachable.toSet())
        }
        // an AI box: no Drive space (no Navigate, Route or Charge there), Car without its controls page
        val box = DockTabs.platformTabs(false, Platform.AI_BOX)
        assertFalse(Space.DRIVE in Spaces.visible(box))
        assertEquals(listOf(Tab.BATTERY), Spaces.segments(Space.CAR, box))
    }

    @Test fun deepLinksOpenTheirSegment() {
        // LocalOpenTab(Tab.BATTERY) from Home's battery card: the Car space with Battery chosen
        val open = Tab.BATTERY
        assertEquals(Space.CAR, Spaces.of(open))
        assertTrue(open in Spaces.segments(Spaces.of(open), all))
    }

    @Test fun railSizesFitTheScreen() {
        // the car (1280 x 720 dp, less the bars): names under the icons, the logo and the whole Climate page (3 buttons)
        val car = RailSizes.of(690f, 5)
        assertTrue(car.logo && car.key >= 60f)
        assertEquals(3, car.slots)
        // an AI box at 800 x 480: keys still 56 dp or more, no logo, everything fits
        val small = RailSizes.of(480f, 5)
        assertFalse(small.logo)
        assertTrue(small.key >= 56f)
        assertTrue(small.key * 5 + small.gap * 4 + 16f + small.foot <= 480f + 0.5f)
        // every tier: the logo, the keys and the climate strip (56 dp buttons) fit the dock's height
        for (h in listOf(480f, 560f, 600f, 690f, 720f, 780f, 860f, 1000f)) {
            val z = RailSizes.of(h, 5)
            val used = RailSizes.top(z.logo) + z.key * 5 + z.gap * 4 + z.foot
            assertTrue("dock at $h dp needs $used dp", used <= h + 0.5f)
            assertTrue(z.key >= 56f)
            assertTrue(z.slots in 1..DockShortcuts.MAX)
        }
    }

    @Test fun cabinTemperatureSteps() {
        // Fahrenheit: one degree a tap, shown whole
        val f = CabinTemp.step(21.0, up = true, fahrenheit = true)
        assertEquals("71°", CabinTemp.text(f, true))
        assertEquals("70°", CabinTemp.text(CabinTemp.step(f, up = false, fahrenheit = true), true))
        // Celsius: half a degree
        assertEquals(21.5, CabinTemp.step(21.0, up = true, fahrenheit = false), 1e-9)
        assertEquals("21.5°", CabinTemp.text(21.5, false))
        assertEquals("21°", CabinTemp.text(21.0, false))
        // held inside the car's range
        assertEquals(CabinTemp.MAX_C, CabinTemp.step(CabinTemp.MAX_C, up = true, fahrenheit = false), 1e-9)
        assertEquals(CabinTemp.MIN_C, CabinTemp.step(CabinTemp.MIN_C, up = false, fahrenheit = true), 1e-9)
        assertEquals("Cabin temperature 70 degrees", CabinTemp.spoken(21.1, true))
    }

    @Test fun homeSuggestsTheLatestTripButNotHome() {
        val home = NavPlace("Home", "", 33.6, -117.8)
        val cove = NavPlace("Crystal Cove", "", 33.57, -117.84)
        val pier = NavPlace("Pier", "", 33.6, -117.9)
        assertEquals(cove, HomeText.suggestion(listOf(home, pier), listOf(home, cove)))
        assertEquals(pier, HomeText.suggestion(listOf(home, pier), emptyList()))
        assertEquals(null, HomeText.suggestion(listOf(home), listOf(home)))
        assertEquals(home, HomeText.home(listOf(pier, home)))
        assertEquals(" HOME ", HomeText.home(listOf(NavPlace(" HOME ", "", 0.0, 0.0)))?.name)
        assertEquals(null, HomeText.home(listOf(pier)))
    }

    @Test fun homeRangeWordsAndDistance() {
        assertEquals("Charging now.", HomeText.rangeSentence(300.0, charging = true))
        assertEquals("Enough for today and back.", HomeText.rangeSentence(344.0, charging = false))
        assertEquals("Time to charge soon.", HomeText.rangeSentence(40.0, charging = false))
        // one degree of latitude is about 111 km
        assertEquals(111_195.0, HomeText.metres(0.0, 0.0, 1.0, 0.0), 50.0)
    }

    @Test fun appSearchMatchesWordStarts() {
        assertTrue(AppSearch.matches("YouTube Music", ""))
        assertTrue(AppSearch.matches("YouTube Music", "mus"))
        assertTrue(AppSearch.matches("Google Maps", "goo map"))
        assertFalse(AppSearch.matches("Spotify", "maps"))
        assertTrue(AppSearch.matches("PlugShare", "share"))   // inside a name, three letters or more
    }

    /** Home's Road card: a good third of what it shares with the beach on the car's tall screen, never under 200 dp. */
    @Test fun theRoadCardGrowsWithTheScreen() {
        val car = HomeSizes.roadCard(page = 2010f, tiles = 190f, gap = 18f, landscape = false)
        val beach = 2010f - 190f - HomeSizes.BATTERY - HomeSizes.PLAYING - 4 * 18f - car
        assertTrue("$car", car in 450f..560f)
        assertTrue("the beach stays the bigger one: $beach", beach > car * 1.5f)
        val turned = HomeSizes.roadCard(page = 1115f, tiles = 190f, gap = 18f, landscape = true)
        assertTrue("$turned", turned in 330f..420f)
        // small screens (an AI box; 1280 x 720 dp and upright): as before
        assertEquals(HomeSizes.ROAD_MIN, HomeSizes.roadCard(616f, 166f, 18f, true), 0f)
        assertEquals(HomeSizes.ROAD_MIN, HomeSizes.roadCard(1040f, 146f, 18f, false), 0f)
        assertEquals(HomeSizes.ROAD_MIN, HomeSizes.roadCard(300f, 88f, 12f, true), 0f)
    }
}
