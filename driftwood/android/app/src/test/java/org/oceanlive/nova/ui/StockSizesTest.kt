package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.ui.StockSizes.Kind
import org.oceanlive.nova.ui.StockSizes.Slot

/** The Stock look's frame: its sizes on the car's screen, and nothing over anything else on any screen. */
class StockSizesTest {
    /** Car has the car itself over its page while CoastPlay isn't there; CoastPlay takes that place, and the page ends where it did. */
    @Test fun theCarStandsOverItsPage() {
        val base = StockSizes.of(1350f, 2400f, 8, StockSizes.slot(Tab.CAR)); val home = StockSizes.of(1350f, 2400f, 8, Slot.HOME)
        val target = base.projectedPage(Tab.CAR, home.withProjection(8, true)!!)!!
        val z = base.panelLayout(target, Tab.CAR, false, false, playing = false)
        assertEquals("as on Home", home.car, z.car); assertNull(z.map); assertTrue(z.page.y >= z.car!!.bottom)
        val beside = base.panelLayout(target, Tab.CAR, false, false, playing = true)
        assertNull(beside.car); assertEquals(z.page.bottom, beside.page.bottom, .01f)
    }

    @Test fun musicReclaimsOnlyItsOwnDuplicatePlayer() {
        for ((width, height) in listOf(1350f to 2400f, 2400f to 1350f, 780f to 960f)) {
            val base = StockSizes.of(width, height, 8, Slot.UNDER_MAP)
            val music = base.forPage(Tab.MEDIA)
            assertNull(music.media)
            assertEquals(base, base.forPage(Tab.CLIMATE))
            assertEquals(base.media!!.bottom, if (music.kind == Kind.TURNED) music.map!!.bottom else music.page.bottom, .01f)
            if (music.kind == Kind.UPRIGHT) {
                val home = StockSizes.of(width, height, 8, Slot.HOME).withProjection(8, true)!!
                val panel = music.projectedPage(Tab.MEDIA, home)!!
                assertEquals(home.map, panel.map)
                assertNull(panel.media)
                assertEquals(base.media.bottom, panel.page.bottom, .01f)
            }
        }
    }
    @Test fun portraitThemesKeepTheSameVideoRectangle() {
        val panel = portraitPanel(1350f, 2400f)!!
        assertEquals(64f, panel.y * .8f, .5f)
        assertEquals(0f, panel.x, 0f)
        assertEquals(1080f, panel.w * .8f, .5f)
        assertEquals(800f, panel.h * .8f, .5f)
        for (rhd in listOf(false, true)) for (lift in listOf(0f, 44f, 120f, 240f)) {
            for (height in listOf(2255f, 2400f)) {
                val base = StockSizes.of(1350f, height, 8, Slot.HOME, lift, rhd)
                val stock = base.withProjection(8, true)!!
                assertEquals(panel, stock.map)
                assertEquals(stock.status.bottom, panel.y, .01f)
                assertEquals(panel.bottom + StockSizes.GAP, stock.menu.y, .01f)
                assertEquals(stock.menu.y, stock.car!!.y, .01f)
                assertEquals(base.page.bottom, stock.page.bottom, .01f)
                assertFalse(panel.overlaps(stock.car!!))
                assertFalse(stock.car.overlaps(stock.page))
            }
        }
        assertEquals(setOf(Tab.HOME, Tab.SETTINGS, Tab.APPS, Tab.BATTERY, Tab.MEDIA, Tab.WATCH, Tab.CLIMATE, Tab.CAR, Tab.STORE, Tab.PHONE, Tab.STATUS),
            Tab.entries.filter { it.supportsPanel() }.toSet())
        assertNull(portraitPanel(2400f, 1350f))
        assertNull(portraitPanel(800f, 900f))
    }

    @Test fun samePlayerAcrossPagesWithoutCoveringTheirContent() {
        for (rhd in listOf(false, true)) for (keys in 7..9) for (lift in listOf(2f, 120f)) {
            fun layout(slot: Slot) = StockSizes.of(1350f, 2400f, keys, slot, lift, rhd)
            val home = layout(Slot.HOME).withProjection(keys, true)!!
            for (tab in listOf(Tab.SETTINGS, Tab.MEDIA, Tab.WATCH, Tab.APPS, Tab.CLIMATE, Tab.BATTERY, Tab.CAR, Tab.STORE, Tab.PHONE, Tab.STATUS)) {
                val base = layout(if (tab == Tab.BATTERY) Slot.WIDE else Slot.UNDER_MAP)
                val z = base.projectedPage(tab, home)!!
                assertEquals(home.map, z.map)
                assertEquals(home.menu, z.menu)
                assertNull(z.car)
                assertNull(z.road)
                assertEquals(base.media, z.media)
                assertFalse(z.map!!.overlaps(z.page))
                assertFalse(z.menu.overlaps(z.page))
                assertFalse(z.media!!.overlaps(z.page))
                assertTrue(z.page.h > 800f)
            }
            for (tab in listOf(Tab.NAVIGATE, Tab.ROUTE, Tab.ROAD)) assertNull(layout(Slot.WIDE).projectedPage(tab, home))
        }
    }

    @Test fun dockedOverviewGainsTheEntireDividerChange() {
        for (rhd in listOf(false, true)) {
            fun split(topPx: Int) = StockSizes.of(1350f, (1920 - topPx - 8 - 38) / .8f,
                8, Slot.HOME, rhd = rhd).withDockedOverview()
            val before = split(943)
            val after = split(802)
            assertEquals(141f, (after.car!!.h - before.car!!.h) * .8f, .5f)
            assertEquals(before.page.h, after.page.h, .5f)
            assertEquals(before.page.y * .8f + 943, after.page.y * .8f + 802, .5f)
            assertFalse(after.car!!.overlaps(after.page))
            assertNull(after.map)
        }
    }

    private fun StockSizes.parts(): Map<String, FrameBox> = listOfNotNull("status" to status, "menu" to menu, car?.let { "car" to it }, map?.let { "map" to it },
        road?.let { "road" to it }, "page" to page, media?.let { "media" to it }).toMap()

    /** 1350 x 2400 dp are the whole of the Ocean's screen. */
    @Test fun theStockSizesOnTheWholeScreen() {
        val z = StockSizes.of(1350f, 2400f, 8, Slot.UNDER_MAP)
        assertEquals(Kind.UPRIGHT, z.kind)
        assertEquals(80f, z.status.h, 0f)
        assertEquals(640.5f, z.car!!.h, .01f)
        assertEquals(300f, z.map!!.h, .01f)
        assertEquals(1086f, z.page.h, .01f)
        assertEquals(192f, z.media!!.h, .01f)
        assertEquals(62.5f, 2400f - z.media!!.bottom, .01f)
        // at the car's .8 px a dp each card starts on a whole pixel (map 576, page 832, media 1716)
        assertEquals(listOf(576, 832, 1716), listOf(z.map!!, z.page, z.media!!).map { Math.round(it.y * .8f) })
        assertEquals(20f, z.page.y - z.map!!.bottom, .01f)
        assertEquals(19f, z.media!!.y - z.page.bottom, .01f)
        // the cards from the menu to 19 dp off the edge; the car in the middle of the screen
        assertEquals(180f, z.page.x, .01f)
        assertEquals(1151f, z.page.w, .01f)
        assertEquals(675f, z.car!!.x + z.car!!.w / 2, .01f)
        // the menu's keys start level with the map, a stock key each
        assertEquals(z.map!!.y, z.menu.y, 0f)
        assertEquals(110f, z.keyW, 0f)
        assertEquals(140f, z.keyH, 0f)
        assertEquals(1f, z.icon, 0f)
        assertFalse(z.scrolls(8, true))
    }

    @Test fun homeHasTheBigMapAndNoMediaBar() {
        val z = StockSizes.of(1350f, 2400f, 8, Slot.HOME)
        assertEquals(880f, z.map!!.h, .01f)
        assertEquals(717f, z.page.h, .01f)
        assertNull(z.media)
        assertNull(z.road)
        // the car and the map's top stay where they are on every page
        val page = StockSizes.of(1350f, 2400f, 8, Slot.UNDER_MAP)
        assertEquals(page.car, z.car)
        assertEquals(page.map!!.y, z.map!!.y, 0f)
        // the Road card, when the owner has it on Home, comes off the map and never off the car
        val road = StockSizes.of(1350f, 2400f, 8, Slot.HOME, road = true)
        assertEquals(z.car, road.car)
        assertEquals(z.page, road.page)
        assertEquals(380f, road.road!!.h, .01f)
        assertEquals(z.map!!.h, road.map!!.h + 20f + road.road!!.h, .01f)
    }

    @Test fun theMapPagesTakeTheMapsPlaceToo() {
        val z = StockSizes.of(1350f, 2400f, 8, Slot.WIDE)
        assertNull(z.map)
        assertEquals(1406f, z.page.h, .01f)
        assertNotNull(z.media)
        assertNotNull(z.car)
        for (t in Tab.entries) assertEquals("$t", when (t) {
            Tab.HOME -> Slot.HOME
            Tab.NAVIGATE, Tab.ROUTE, Tab.CHARGE, Tab.ROAD -> Slot.WIDE
            Tab.SETTINGS, Tab.CAR -> Slot.TALL
            else -> Slot.UNDER_MAP
        }, StockSizes.slot(t))
    }

    /** Settings has the map's room, between the same car and media bar; on its side the car has it, beside the page. */
    @Test fun settingsTakesTheMapsRoom() {
        for (h in listOf(2400f, 2255f)) {
            val z = StockSizes.of(1350f, h, 8, Slot.TALL); val other = StockSizes.of(1350f, h, 8, Slot.UNDER_MAP)
            assertNull(z.map); assertEquals(other.map!!.y, z.page.y, 0f); assertEquals(other.page.bottom, z.page.bottom, .01f)
            assertEquals(other.car, z.car); assertEquals(other.media, z.media)
        }
        val z = StockSizes.of(2400f, 1205f, 8, Slot.TALL); val other = StockSizes.of(2400f, 1205f, 8, Slot.UNDER_MAP)
        assertNull(z.map); assertEquals(other.page, z.page); assertEquals(other.media, z.media); assertEquals(other.map!!.bottom, z.car!!.bottom, .01f)
        for ((w, h) in listOf(1024f to 600f, 800f to 480f)) assertEquals(StockSizes.of(w, h, 8, Slot.UNDER_MAP), StockSizes.of(w, h, 8, Slot.TALL))
    }

    @Test fun withoutTheStripsHeightTheCarGivesItUp() {
        val z = StockSizes.of(1350f, 2255f, 8, Slot.UNDER_MAP)
        assertEquals(495.5f, z.car!!.h, .01f)
        assertEquals(1086f, z.page.h, .01f)
        // a higher Dock position lifts the media bar, and too little room for the car goes to the page
        assertEquals(162.5f, 2255f - StockSizes.of(1350f, 2255f, 8, Slot.UNDER_MAP, lift = 144f).media!!.bottom, .01f)
        val low = StockSizes.of(1350f, 1900f, 8, Slot.UNDER_MAP)
        assertNull(low.car)
        assertEquals(1226.5f, low.page.h, .01f)
    }

    @Test fun turned() {
        val z = StockSizes.of(2400f, 1205f, 8, Slot.UNDER_MAP)
        assertEquals(Kind.TURNED, z.kind)
        assertEquals(FrameBox(760f, 80f, 1621f, 1106f), z.page)
        assertEquals(560f, z.map!!.w, 0f)
        assertEquals(300f, z.map!!.h, 0f)
        assertEquals(192f, z.media!!.h, 0f)
        assertEquals(z.page.bottom, z.media!!.bottom, .01f)
        assertFalse(z.scrolls(8, true))
        val map = StockSizes.of(2400f, 1205f, 8, Slot.WIDE)
        assertEquals(2201f, map.page.w, .01f)
        assertNull(map.car); assertNull(map.map); assertNull(map.media)
        val home = StockSizes.of(2400f, 1205f, 8, Slot.HOME)
        assertEquals(home.page.bottom, home.map!!.bottom, .01f)
        assertEquals(z.car, home.car)
    }

    @Test fun smallScreensKeepTheMenuAndThePage() {
        for ((w, h) in listOf(1024f to 600f, 800f to 480f, 1280f to 720f, 720f to 1280f)) {
            val z = StockSizes.of(w, h, 7, Slot.UNDER_MAP)
            assertEquals("$w x $h", Kind.SMALL, z.kind)
            assertNull(z.car); assertNull(z.map)
            assertTrue("$w x $h page ${z.page}", z.page.w >= 600f && z.page.h >= 400f)
            assertEquals("a media bar from 680 dp on", h >= 680f, z.media != null)
            assertNotNull(StockSizes.of(w, h, 7, Slot.HOME).map)
        }
        // eight keys at their least height just fit 800 x 480; on a lower screen they scroll rather than shrink
        val least = StockSizes.of(800f, 480f, 8, Slot.UNDER_MAP)
        assertEquals(52f, least.keyH, 0f)
        assertFalse(least.scrolls(8, true))
        val lower = StockSizes.of(800f, 440f, 8, Slot.UNDER_MAP)
        assertEquals(52f, lower.keyH, 0f)
        assertTrue(lower.scrolls(8, true))
    }

    /** Every screen, page, side, number of keys and Dock position: inside the screen, side by side, keys to hit. */
    @Test fun nothingOverlaps() {
        val screens = listOf(1350f to 2400f, 1350f to 2255f, 1350f to 1500f, 1080f to 1920f, 2400f to 1350f, 2400f to 1205f, 2255f to 1350f, 1920f to 964f,
            1280f to 720f, 1024f to 600f, 800f to 480f, 720f to 1280f, 480f to 800f)
        for ((w, h) in screens) for (slot in Slot.entries) for (rhd in listOf(false, true)) for (road in listOf(false, true)) for (keys in 2..8) for (lift in listOf(0f, 44f, 200f)) {
            val z = StockSizes.of(w, h, keys, slot, lift, rhd, road)
            val what = "$w x $h $slot rhd=$rhd road=$road keys=$keys lift=$lift"
            val parts = z.parts().entries.toList()
            for ((name, p) in parts) {
                assertTrue("$what: $name $p", p.x >= -.01f && p.y >= -.01f && p.right <= w + .01f && p.bottom <= h + .01f)
                assertTrue("$what: $name $p", p.w > 0f && p.h >= 48f)
            }
            for (i in parts.indices) for (j in i + 1 until parts.size)
                assertFalse("$what: ${parts[i]} over ${parts[j]}", parts[i].value.overlaps(parts[j].value))
            assertTrue("$what: key ${z.keyH}", z.keyH >= if (z.small) 52f else 64f)
            assertTrue(z.keyW <= z.menu.w)
        }
    }

    @Test fun theDriverOnTheRightHasEverythingMirrored() {
        for (slot in Slot.entries) {
            val l = StockSizes.of(1350f, 2255f, 8, slot); val r = StockSizes.of(1350f, 2255f, 8, slot, rhd = true)
            assertEquals(1350f, r.menu.right, .01f)
            for ((name, p) in l.parts()) assertEquals(name, p.copy(x = 1350f - p.right), r.parts()[name])
        }
    }

    @Test fun mapAndPlayerHaveIdenticalHomeLayoutAndLeaveDedicatedMapAlone() {
        for (rhd in listOf(false, true)) for (lift in listOf(0f, 98f, 160f)) {
            val base = StockSizes.of(1350f, 2400f, 8, Slot.HOME, lift, rhd)
            val target = requireNotNull(base.withProjection(8, true))
            val home = base.panelLayout(target, Tab.HOME, false, false, false)
            assertEquals(target, home)
            assertEquals(home, base.panelLayout(target, Tab.HOME, false, false, true))
            assertEquals(portraitPanel(1350f, 2400f), home.map)
            assertEquals(base, base.panelLayout(null, Tab.HOME, false, false, false))
            assertEquals(base, base.panelLayout(target, Tab.HOME, true, false, false))
            val map = StockSizes.of(1350f, 2400f, 8, Slot.WIDE, lift, rhd)
            assertEquals(map, map.panelLayout(target, Tab.NAVIGATE, false, false, false))
            assertNull(map.projectedPage(Tab.NAVIGATE, target))
        }
    }

    @Test fun mapReplacesThePlayerWithoutMovingTheControls() {
        for (rhd in listOf(false, true)) for (lift in listOf(0f, 98f, 200f)) for (height in listOf(2255f, 2400f)) {
            fun layout(slot: Slot) = StockSizes.of(1350f, height, 9, slot, lift, rhd)
            val home = requireNotNull(layout(Slot.HOME).withProjection(9, true))
            for (tab in listOf(Tab.MEDIA, Tab.APPS, Tab.CLIMATE, Tab.BATTERY, Tab.CAR, Tab.SETTINGS)) {
                val base = layout(if (tab == Tab.BATTERY) Slot.WIDE else StockSizes.slot(tab))
                val target = requireNotNull(base.projectedPage(tab, home))
                val hidden = base.panelLayout(target, tab, false, false, false)
                val playing = base.panelLayout(target, tab, false, false, true)
                assertEquals("the car itself over its own page alone", base.car.takeIf { tab == Tab.CAR }, hidden.car)
                assertNull(playing.car)
                assertEquals(base.media, hidden.media)
                assertEquals(home.map, playing.map)
                assertEquals(base, base.panelLayout(null, tab, false, false, false))
                if (tab in listOf(Tab.MEDIA, Tab.APPS, Tab.CLIMATE)) {
                    assertEquals(playing, hidden)
                    assertEquals(home.menu, hidden.menu)
                    assertTrue(hidden.page.y >= requireNotNull(hidden.map).bottom)
                } else {
                    assertNull(hidden.map)
                    assertTrue(hidden.page.h > playing.page.h)
                }
                assertFalse(hidden.menu.overlaps(hidden.page))
                assertFalse(hidden.media?.overlaps(hidden.page) == true)
            }
        }
    }

    /** Settings without CoastPlay's window: the page and the menu's column go up to the status bar, the keys stay in the middle of it. */
    @org.junit.Test fun theMenuStaysInTheMiddleOfAFullPage() {
        val keys = StockMenu.keys(Tab.entries, true); val divider = keys.any { StockMenu.dividerOver(it, keys) }
        val base = StockSizes.of(1350f, 2400f, keys.size, StockSizes.slot(Tab.SETTINGS), 44f, divider = divider)
        val target = StockSizes.of(1350f, 2400f, keys.size, StockSizes.Slot.HOME, 44f, divider = divider).withProjection(keys.size, divider)!!
            .let { base.projectedPage(Tab.SETTINGS, it)!! }
        val z = base.panelLayout(target, Tab.SETTINGS, false, false, false)
        org.junit.Assert.assertTrue(z.menuCentered); org.junit.Assert.assertFalse(z.scrolls(keys.size, divider))
        org.junit.Assert.assertFalse(base.panelLayout(target, Tab.SETTINGS, false, false, true).menuCentered)
    }
}
