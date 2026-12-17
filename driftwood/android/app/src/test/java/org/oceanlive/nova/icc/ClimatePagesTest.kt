package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ClimatePages.Gate
import org.oceanlive.nova.icc.ClimatePages.Item
import org.oceanlive.nova.ui.BarSizes
import org.oceanlive.nova.ui.DockShortcuts
import org.oceanlive.nova.ui.RailSizes
import org.oceanlive.nova.ui.Shortcut
import org.oceanlive.nova.ui.ShortcutId
import org.oceanlive.nova.ui.ShortcutPlace

/** The climate display strip's two pages: swipes, the Shortcuts page's buttons, Park rules, the dock's strip default. */
class ClimatePagesTest {
    private val car = ShortcutPlace(fisker = true)
    private val box = ShortcutPlace(fisker = false)

    @Test fun aLongSwipeChangesThePageAShortOneDoesNot() {
        val t = ClimatePages.SWIPE_PX
        assertEquals(ClimatePages.SHORTCUTS, ClimatePages.afterSwipe(ClimatePages.CLIMATE, -t - 1))   // left: Shortcuts
        assertEquals(ClimatePages.CLIMATE, ClimatePages.afterSwipe(ClimatePages.SHORTCUTS, t + 1))     // right: Climate
        assertEquals(ClimatePages.CLIMATE, ClimatePages.afterSwipe(ClimatePages.CLIMATE, -t + 1))      // too short
        assertEquals(ClimatePages.SHORTCUTS, ClimatePages.afterSwipe(ClimatePages.SHORTCUTS, -t + 1))
        assertEquals(ClimatePages.CLIMATE, ClimatePages.afterSwipe(ClimatePages.CLIMATE, 0f))          // a tap
        // never past either end
        assertEquals(ClimatePages.CLIMATE, ClimatePages.afterSwipe(ClimatePages.CLIMATE, 500f))
        assertEquals(ClimatePages.SHORTCUTS, ClimatePages.afterSwipe(ClimatePages.SHORTCUTS, -500f))
        assertEquals(ClimatePages.SHORTCUTS, ClimatePages.flip(ClimatePages.CLIMATE))
        assertEquals(ClimatePages.CLIMATE, ClimatePages.flip(ClimatePages.SHORTCUTS))
        assertEquals("More", ClimatePages.switchLabel(ClimatePages.CLIMATE))
        assertEquals("Climate", ClimatePages.switchLabel(ClimatePages.SHORTCUTS))
    }

    @Test fun onlyAWholeSidewaysSwipeTakesTheGestureFromAButton() {
        val t = ClimatePages.SWIPE_PX
        assertTrue(ClimatePages.intercepts(-t, 4f))
        assertTrue(ClimatePages.intercepts(t + 20, 10f))
        assertFalse(ClimatePages.intercepts(t + 20, t + 40))            // more down than across
    }

    @Test fun aWobblingPressStillPressesTheButton() {
        // a finger that drifts in a moving car: well past touch slop (about 6 px here) but short of a swipe
        for (dx in listOf(0f, 7f, -7f, 20f, -40f, 60f, -79f, 79f)) {
            assertFalse("dx=$dx", ClimatePages.intercepts(dx, 3f))
            assertEquals(ClimatePages.CLIMATE, ClimatePages.afterSwipe(ClimatePages.CLIMATE, dx))
        }
    }

    @Test fun theShortcutsPageIsAutoThenTheOwnersChoiceThenChoose() {
        // the same saved text the dock reads (Settings, Dock shortcuts), not a list of its own
        val mine = DockShortcuts.parse("fipilot,look,app:com.example.music", car)
        val page = ClimatePages.shortcutsPage(mine, car)
        assertEquals(listOf(Item.Auto, Item.Short(Shortcut(ShortcutId.FIPILOT)), Item.Short(Shortcut(ShortcutId.LOOK)),
            Item.Short(Shortcut(ShortcutId.APP, "com.example.music")), Item.Choose), page)
        // never chosen: the dock's defaults
        val usual = ClimatePages.shortcutsPage(DockShortcuts.parse(null, car), car)
        assertEquals(listOf(Item.Auto) + DockShortcuts.defaults(car).map { Item.Short(it) } + Item.Choose, usual)
        // AUTO chosen as a shortcut too: shown once
        val twice = ClimatePages.shortcutsPage(DockShortcuts.parse("auto,dnd", car), car)
        assertEquals(1, twice.count { it == Item.Auto || (it is Item.Short && it.s.id == ShortcutId.CLIMATE_AUTO) })
        // an empty choice: AUTO and Choose
        assertEquals(listOf(Item.Auto, Item.Choose), ClimatePages.shortcutsPage(DockShortcuts.parse("", car), car))
    }

    @Test fun theShortcutsPageFitsItsSlots() {
        val full = DockShortcuts.parse("fipilot,look,dnd,settings", car)
        val page = ClimatePages.shortcutsPage(full, car)
        assertEquals(ClimatePages.SLOTS, page.size)                    // AUTO, 4 shortcuts and Choose: 6
        assertTrue(DockShortcuts.MAX + 1 <= ClimatePages.SLOTS)        // the owner's whole choice always fits
        val small = ClimatePages.shortcutsPage(full, car, slots = 3)
        assertEquals(3, small.size)
        assertFalse(Item.Choose in small)
        // away from Fisker's app there is no AUTO
        assertFalse(Item.Auto in ClimatePages.shortcutsPage(DockShortcuts.parse(null, box), box))
    }

    @Test fun pagesSplitEitherSideOfTheMiddle() {
        val (l, r) = ClimatePages.sides(listOf(Item.Auto, Item.Choose))
        assertEquals(3, l.size); assertEquals(3, r.size)
        assertEquals(listOf(Item.Auto, Item.Choose, null), l)
        assertTrue(r.all { it == null })
    }

    @Test fun parkRulesAreTheDocksAndAnUnknownGearIsNotPark() {
        val fipilot = Item.Short(Shortcut(ShortcutId.FIPILOT))
        val look = Item.Short(Shortcut(ShortcutId.LOOK))
        // Fisker UI automation: Park only (parked = false also for an unknown gear: car/Driving.parked)
        assertEquals(Gate.PARK_ONLY, ClimatePages.gate(fipilot, parked = false, autoLearned = true))
        assertEquals(Gate.RUN, ClimatePages.gate(fipilot, parked = true, autoLearned = false))
        assertEquals(Gate.PARK_ONLY, ClimatePages.gate(Item.Auto, parked = false, autoLearned = true))
        assertEquals(Gate.TEACH, ClimatePages.gate(Item.Auto, parked = true, autoLearned = false))
        assertEquals(Gate.RUN, ClimatePages.gate(Item.Auto, parked = true, autoLearned = true))
        // the rest work any time
        assertEquals(Gate.RUN, ClimatePages.gate(look, parked = false, autoLearned = false))
        assertEquals(Gate.RUN, ClimatePages.gate(Item.Choose, parked = false, autoLearned = false))
        assertEquals(Gate.PARK_ONLY, ClimatePages.gate(Item.Short(Shortcut(ShortcutId.CLIMATE_AUTO)), parked = false, autoLearned = true))
        assertTrue(org.oceanlive.nova.car.Driving.parked(null).not())
    }

    @Test fun theDocksStripIsOffByDefaultWhileTheClimateDisplayHasTheShortcuts() {
        assertFalse(ClimatePages.dockStripOn(saved = null, climateDisplay = true))
        assertTrue(ClimatePages.dockStripOn(saved = null, climateDisplay = false))    // an AI box, a phone, or turned off
        // climateDisplay is whether the strip is really up on display 1 (ClimateOverlay.shown), not its switch: a car
        // where display 1 or the overlay permission is missing keeps the dock's strip, so the shortcuts are somewhere
        assertTrue(ClimatePages.dockStripOn(saved = null, climateDisplay = false))
        assertTrue(ClimatePages.dockStripOn(saved = true, climateDisplay = true))     // the owner's choice wins
        assertFalse(ClimatePages.dockStripOn(saved = false, climateDisplay = false))
    }

    @Test fun aDockWithoutTheStripGivesTheRoomToTheKeys() {
        val with = RailSizes.of(690f, 5)
        val without = RailSizes.of(690f, 5, strip = false)
        assertEquals(0, without.slots)
        assertEquals(0f, without.foot)
        assertTrue(without.key >= with.key)
        val bar = BarSizes.of(652f, 5, strip = false)
        assertEquals(0, bar.slots)
        assertEquals(0f, bar.strip)
    }
}
