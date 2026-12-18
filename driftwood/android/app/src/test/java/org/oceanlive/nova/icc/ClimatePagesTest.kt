package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ClimatePages.Ctl
import org.oceanlive.nova.icc.ClimatePages.Gate
import org.oceanlive.nova.icc.ClimatePages.Item
import org.oceanlive.nova.ui.BarSizes
import org.oceanlive.nova.ui.DockShortcuts
import org.oceanlive.nova.ui.RailSizes
import org.oceanlive.nova.ui.Shortcut
import org.oceanlive.nova.ui.ShortcutId
import org.oceanlive.nova.ui.ShortcutPlace

/** The climate display strip's pages: swipes, the Climate and Heat pages, the Shortcuts page's buttons, Park rules, sizes. */
class ClimatePagesTest {
    private val car = ShortcutPlace(fisker = true)
    private val box = ShortcutPlace(fisker = false)

    @Test fun aLongSwipeChangesThePageAShortOneDoesNot() {
        val t = ClimatePages.SWIPE_PX
        assertEquals(ClimatePages.HEAT, ClimatePages.afterSwipe(ClimatePages.CLIMATE, -t - 1))         // left: the next page
        assertEquals(ClimatePages.AIR, ClimatePages.afterSwipe(ClimatePages.HEAT, -t - 1))
        assertEquals(ClimatePages.SHORTCUTS, ClimatePages.afterSwipe(ClimatePages.AIR, -t - 1))
        assertEquals(ClimatePages.AIR, ClimatePages.afterSwipe(ClimatePages.SHORTCUTS, t + 1))          // right: the one before
        assertEquals(ClimatePages.HEAT, ClimatePages.afterSwipe(ClimatePages.AIR, t + 1))
        assertEquals(ClimatePages.CLIMATE, ClimatePages.afterSwipe(ClimatePages.HEAT, t + 1))
        assertEquals(ClimatePages.CLIMATE, ClimatePages.afterSwipe(ClimatePages.CLIMATE, -t + 1))      // too short
        assertEquals(ClimatePages.SHORTCUTS, ClimatePages.afterSwipe(ClimatePages.SHORTCUTS, -t + 1))
        assertEquals(ClimatePages.CLIMATE, ClimatePages.afterSwipe(ClimatePages.CLIMATE, 0f))          // a tap
        // never past either end
        assertEquals(ClimatePages.CLIMATE, ClimatePages.afterSwipe(ClimatePages.CLIMATE, 500f))
        assertEquals(ClimatePages.SHORTCUTS, ClimatePages.afterSwipe(ClimatePages.SHORTCUTS, -500f))
        // the page switch goes round
        assertEquals(ClimatePages.HEAT, ClimatePages.flip(ClimatePages.CLIMATE))
        assertEquals(ClimatePages.AIR, ClimatePages.flip(ClimatePages.HEAT))
        assertEquals(ClimatePages.SHORTCUTS, ClimatePages.flip(ClimatePages.AIR))
        assertEquals(ClimatePages.CLIMATE, ClimatePages.flip(ClimatePages.SHORTCUTS))
        assertEquals("Heat", ClimatePages.switchLabel(ClimatePages.CLIMATE))
        assertEquals("Air", ClimatePages.switchLabel(ClimatePages.HEAT))
        assertEquals("More", ClimatePages.switchLabel(ClimatePages.AIR))
        assertEquals("Climate", ClimatePages.switchLabel(ClimatePages.SHORTCUTS))
        // every page is reached by the switch, and every switch word fits its narrow button (76 px at 17 px)
        assertEquals((0 until ClimatePages.PAGES).toSet(), generateSequence(0) { ClimatePages.flip(it) }.take(ClimatePages.PAGES).toSet())
        for (p in 0 until ClimatePages.PAGES) assertTrue(ClimatePages.switchLabel(p).length * 17 * 0.56f <= ClimatePages.Sizes.SWITCH_W - 8)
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
            assertEquals(ClimatePages.HEAT, ClimatePages.afterSwipe(ClimatePages.HEAT, dx))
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

    // ---- the Climate and Heat pages ----

    private fun all(p: Pair<List<Ctl?>, List<Ctl?>>) = (p.first + p.second).filterNotNull()

    @Test fun theClimatePageHasFiskersButtonsAndRecirculation() {
        val (l, r) = ClimatePages.climatePage()
        assertEquals(3, l.size); assertEquals(3, r.size)
        val page = all(ClimatePages.climatePage())
        assertTrue(Ctl.Recirc in page)
        // Link on the driver's side, Passenger on the far side, as on Fisker's strip
        assertEquals(Ctl.Fisker(ClimateStrip.Button.LINK), l.first())
        assertEquals(Ctl.Fisker(ClimateStrip.Button.PASSENGER_UNLINK), r.last())
        for (b in listOf(ClimateStrip.Button.FRONT_DEFROST, ClimateStrip.Button.REAR_DEFROST, ClimateStrip.Button.MUTE))
            assertTrue(b.name, Ctl.Fisker(b) in page)
        // A/C moved to the Heat page: not twice on the strip
        assertFalse(Ctl.Fisker(ClimateStrip.Button.AC) in page)
        assertFalse(Ctl.Ac in page)
    }

    @Test fun acIsOnTheHeatPageWithTheHeatedFunctions() {
        val (l, r) = ClimatePages.heatPage()
        assertEquals(3, l.size); assertEquals(3, r.size)
        val page = all(ClimatePages.heatPage())
        assertEquals(listOf(Ctl.Seat(driver = true), Ctl.Wheel, Ctl.Ac, Ctl.Seat(driver = false)), page)
        // each seat in front of its own person: the driver's at the driver's edge, the passenger's at the far edge
        assertEquals(Ctl.Seat(driver = true), l.first())
        assertEquals(Ctl.Seat(driver = false), r.last())
        // no heated-mirrors button anywhere on the strip (not a confirmed function), and no vents yet
        val labels = (all(ClimatePages.climatePage()) + page).map { it.toString().lowercase() }
        assertTrue(labels.none { "mirr" in it || "vent" in it || "outl" in it })
    }

    @Test fun theBridgeButtonsUseClimateControlOnlyAndAcIsFiskersButton() {
        assertEquals(ClimateControl.Control.RECIRC, ClimatePages.control(Ctl.Recirc))
        assertEquals(ClimateControl.Control.WHEEL_HEAT, ClimatePages.control(Ctl.Wheel))
        assertEquals(ClimateControl.Control.DRIVER_SEAT_HEAT, ClimatePages.control(Ctl.Seat(true)))
        assertEquals(ClimateControl.Control.PASSENGER_SEAT_HEAT, ClimatePages.control(Ctl.Seat(false)))
        // A/C: Fisker's own A/C button underneath, as the strip always pressed, and labelled just that
        assertEquals(null, ClimatePages.control(Ctl.Ac))
        assertEquals(ClimateStrip.Button.AC, ClimatePages.fiskerButton(Ctl.Ac))
        assertEquals(ClimateStrip.Button.MUTE, ClimatePages.fiskerButton(Ctl.Fisker(ClimateStrip.Button.MUTE)))
        assertEquals(null, ClimatePages.fiskerButton(Ctl.Recirc))
        // every button is one or the other, and every value sent is one ClimateControl allows
        for (c in all(ClimatePages.climatePage()) + all(ClimatePages.heatPage())) {
            assertTrue(c.toString(), (ClimatePages.control(c) == null) != (ClimatePages.fiskerButton(c) == null))
            val ctl = ClimatePages.control(c) ?: continue
            for (level in listOf(null, 0, 1, 2, 3))
                assertEquals(null, ClimateControl.check(ctl, ClimatePages.valueFor(c, level), demo = false))
        }
    }

    @Test fun seatHeatGoesRoundItsLevelsAndTogglesSendOne() {
        assertEquals(1, ClimatePages.seatNext(null))       // not known: taken as off
        assertEquals(1, ClimatePages.seatNext(0))
        assertEquals(2, ClimatePages.seatNext(1))
        assertEquals(3, ClimatePages.seatNext(2))
        assertEquals(0, ClimatePages.seatNext(3))
        assertEquals(0, ClimatePages.seatNext(9))          // out of range: 3, then off
        assertEquals(2, ClimatePages.valueFor(Ctl.Seat(true), 1))
        assertEquals(1, ClimatePages.valueFor(Ctl.Recirc, 2))
        assertEquals(1, ClimatePages.valueFor(Ctl.Wheel))
    }

    @Test fun recirculationShowsTheCarsStateOrANeutralIcon() {
        assertEquals(true, ClimatePages.onOff("1"))
        assertEquals(false, ClimatePages.onOff(" 0 "))
        assertEquals(true, ClimatePages.onOff("1.0"))
        assertEquals(null, ClimatePages.onOff(null))
        assertEquals(null, ClimatePages.onOff("ERR not available"))
        assertEquals(null, ClimatePages.onOff("2"))
        val on = ClimatePages.recircLook(true)
        val off = ClimatePages.recircLook(false)
        val unknown = ClimatePages.recircLook(null)
        assertTrue(on.lit && on.known)
        assertTrue(!off.lit && off.known)
        assertTrue(!unknown.lit && !unknown.known)           // neutral: neither lit nor drawn as off
        assertEquals(ClimatePages.RECIRC_GLYPH, unknown.glyph)
        assertTrue("not known" in unknown.description)
        assertTrue(listOf(on, off, unknown).map { it.description }.distinct().size == 3)
    }

    @Test fun heatButtonsSayTheirLevel() {
        assertEquals("Seat", ClimatePages.seatLook(true, null).label)
        assertFalse(ClimatePages.seatLook(true, null).known)
        assertEquals("Seat", ClimatePages.seatLook(true, 0).label)
        assertFalse(ClimatePages.seatLook(true, 0).lit)
        assertEquals("Seat 2", ClimatePages.seatLook(false, 2).label)
        assertTrue(ClimatePages.seatLook(false, 2).lit)
        assertEquals("Passenger seat heat level 2 of 3. Tap for level 3", ClimatePages.seatLook(false, 2).description)
        assertEquals("Driver seat heat level 3 of 3. Tap to turn off", ClimatePages.seatLook(true, 3).description)
        assertTrue(ClimatePages.wheelLook(true).lit)
        assertFalse(ClimatePages.wheelLook(null).known)
        assertEquals("A/C", ClimatePages.acLook().label)
        assertFalse("max" in ClimatePages.acLook().description.lowercase())
    }

    @Test fun liveReadingsOnlyWhilePollingAndRecent() {
        assertEquals(true, ClimatePages.liveOnOff("1", polling = true, ageMs = 500))
        assertEquals(false, ClimatePages.liveOnOff("0", polling = true, ageMs = ClimatePages.LIVE_MAX_AGE_MS))
        // the polling stopped: its last map is kept, but not used (the strip reads the bridge)
        assertNull(ClimatePages.liveOnOff("1", polling = false, ageMs = 500))
        // too old, or no age
        assertNull(ClimatePages.liveOnOff("1", polling = true, ageMs = ClimatePages.LIVE_MAX_AGE_MS + 1))
        assertNull(ClimatePages.liveOnOff("1", polling = true, ageMs = null))
        assertNull(ClimatePages.liveOnOff(null, polling = true, ageMs = 0))
    }

    @Test fun theStripIsReadableAndItsButtonsAreAtLeast48dp() {
        val z = ClimatePages.Sizes
        val min = z.minTouchPx()                              // 48 dp at 128 dpi: 39 px
        assertEquals(39, min)
        assertTrue(z.cellH() >= min)
        assertTrue(z.cellW() >= min)
        assertTrue(z.SWAP >= min)
        assertTrue(z.SWITCH_W >= min)
        assertTrue(z.cellH() <= z.STRIP_H)
        // the whole row fits the display
        assertTrue(ClimatePages.SLOTS * (z.cellW() + 2 * z.CELL_MARGIN) + z.MIDDLE_W + 2 * z.ROW_PAD_H <= z.WIDTH + 0.01f)
        // the glyph and the word fit the button's height
        assertTrue(z.GLYPH_PX <= z.cellH() && z.LABEL_PX <= z.cellH())
        // words at least 4.5 mm tall on the display (about 13 pt): readable at a glance
        assertTrue(z.mm(z.LABEL_PX) >= 4.5f)
        // every fixed word on the Climate and Heat pages fits without "…"
        val words = listOf("Link", "Recirc", "Front", "Rear", "Mute", "Passenger", "Seat 3", "Wheel", "A/C")
        for (w in words) assertTrue("$w: ${z.needed(w)} > ${z.cellW()}", z.needed(w) <= z.cellW())
    }

    @Test fun theAirPageStepsTemperaturesAndFanAtTheRightEdges() {
        val (l, r) = ClimatePages.airPage()
        assertEquals(3, l.size); assertEquals(3, r.size)
        assertEquals(listOf(Ctl.Temp(true, -1), Ctl.Temp(true, 1), Ctl.Fan(-1)), l)
        assertEquals(listOf(Ctl.Fan(1), Ctl.Temp(false, -1), Ctl.Temp(false, 1)), r)
        // they go through the shared steps (CarButtonsRunner), never a Fisker button or a lone control
        for (c in all(ClimatePages.airPage())) {
            assertNull(ClimatePages.control(c)); assertNull(ClimatePages.fiskerButton(c)); assertNull(ClimatePages.bridgeFallback(c))
        }
        assertEquals("Air", ClimatePages.title(ClimatePages.AIR))
    }

    @Test fun airLooksShowTheReadingsOrNeutral() {
        assertEquals("21.5°", ClimatePages.tempLook(true, 1, 21.5).label)
        assertEquals("Cooler", ClimatePages.tempLook(true, -1, 21.5).label)
        assertFalse(ClimatePages.tempLook(false, 1, null).known)
        assertEquals("Passenger", ClimatePages.tempLook(false, 1, null).label)
        assertEquals("Fan 3", ClimatePages.fanLook(1, 3).label)
        assertFalse(ClimatePages.fanLook(-1, null).known)
        assertEquals(21.5, ClimatePages.tempOf(" 21.5 ")!!, 0.0)
        assertNull(ClimatePages.tempOf("327.67")); assertNull(ClimatePages.tempOf(null)); assertNull(ClimatePages.tempOf("x"))
        for (l in listOf(ClimatePages.tempLook(true, -1, 21.5), ClimatePages.tempLook(false, 1, 32.0), ClimatePages.fanLook(1, 7)))
            assertTrue(l.label, ClimatePages.Sizes.needed(l.label) <= ClimatePages.Sizes.cellW())
    }

    @Test fun fiskerButtonsWithAClimateControlGoThroughTheBridgeWhenItAnswers() {
        assertEquals(ClimateControl.Control.AC, ClimatePages.bridgeFallback(Ctl.Ac))
        assertEquals(ClimateControl.Control.FRONT_DEFROST, ClimatePages.bridgeFallback(Ctl.Fisker(ClimateStrip.Button.FRONT_DEFROST)))
        assertEquals(ClimateControl.Control.REAR_DEFROST, ClimatePages.bridgeFallback(Ctl.Fisker(ClimateStrip.Button.REAR_DEFROST)))
        assertNull(ClimatePages.bridgeFallback(Ctl.Fisker(ClimateStrip.Button.LINK)))
        assertNull(ClimatePages.bridgeFallback(Ctl.Fisker(ClimateStrip.Button.MUTE)))
        assertNull(ClimatePages.bridgeFallback(Ctl.Fisker(ClimateStrip.Button.PASSENGER_UNLINK)))
        assertNull(ClimatePages.bridgeFallback(Ctl.Recirc))
    }
}
