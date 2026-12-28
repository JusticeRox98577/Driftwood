package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.FloatingGroup.Anchor
import org.oceanlive.nova.icc.FloatingGroup.Rect
import org.oceanlive.nova.icc.FloatingGroup.Side
import org.oceanlive.nova.ui.FrameBox
import org.oceanlive.nova.ui.StockSizes
import org.oceanlive.nova.ui.Tab

/** The floating buttons over OV Oops' own pages (FloatingGroup.besideMenu): never on its menu, upright and turned, either driving side. */
class ButtonsBesideMenuTest {
    private val density = .8f                                                    // the Ocean's own
    private fun px(b: FrameBox) = Rect((b.x * density).toInt(), (b.y * density).toInt(), (b.w * density).toInt(), (b.h * density).toInt())
    private val gw = 51; private fun gh(n: Int) = FloatingGroup.groupHeight(n, 51, 64)

    private fun each(go: (z: StockSizes, area: FloatingGroup.Area, rhd: Boolean, what: String) -> Unit) = eachTab { _, z, area, rhd, what -> go(z, area, rhd, what) }
    private fun eachTab(go: (t: Tab, z: StockSizes, area: FloatingGroup.Area, rhd: Boolean, what: String) -> Unit) {
        for ((w, h) in listOf(1080 to 1920, 1920 to 1080)) for (rhd in listOf(false, true)) for (t in Tab.entries) for (lift in listOf(0f, 44f, 160f))
            go(t, StockSizes.of(w / density, h / density, 8, StockSizes.slot(t), lift, rhd), FloatingGroup.Area(w, h, bottom = if (h > w) 60 else 0, margin = 10), rhd, "$w x $h rhd=$rhd $t lift=$lift")
    }

    @Test fun neverOnTheMenu() = each { z, area, rhd, what ->
        val menu = px(z.menu)
        for (n in 1..3) for (chosen in listOf(null) + Side.entries.flatMap { s -> (0 until FloatingGroup.SLOTS).map { Anchor(s, it) } }) {
            val (x, y) = FloatingGroup.besideMenu(chosen, area, menu, z.car?.let(::px), gw, gh(n), rhd)
            assertFalse("$what $chosen", menu.touches(x, y, gw, gh(n)))
            assertTrue("$what on the screen", x >= 0 && y >= 0 && x + gw <= area.w && y + gh(n) <= area.h)
            // the driver's own place is kept wherever it is clear of the menu
            if (chosen != null) { val own = FloatingGroup.anchorSpot(chosen, area, gw, gh(n)); if (!menu.touches(own.first, own.second, gw, gh(n))) assertEquals("$what $chosen", own, x to y) }
        }
    }

    /** With the screen turned these pages are a map or a picture themselves, and have no picture of the car beside them. */
    private val wide = setOf(Tab.NAVIGATE, Tab.ROUTE, Tab.CHARGE, Tab.ROAD)

    /** There the group lies on the page itself: at its right end, clear of the keys at its top and, on the map, of the speed limit. */
    @Test fun onAPageWithoutTheCar() {
        val without = HashSet<Tab>()
        eachTab { t, z, area, rhd, what ->
            if (z.car != null) return@eachTab
            without += t
            assertTrue("$what: only turned", area.w > area.h)
            val page = px(z.page)
            for (n in 1..3) {
                val (x, y) = FloatingGroup.besideMenu(null, area, px(z.menu), null, gw, gh(n), rhd, low = t == Tab.NAVIGATE)
                assertTrue("$what in the page's right end", x + gw <= page.x + page.w + area.margin && x > page.x + page.w * 9 / 10)
                // three round keys of the map, or a page's own, from the top; the speed limit in the middle, across from the driver
                val keys = page.y + ((18 + 3 * 68 + 2 * 12) * density).toInt(); val half = 38 * density; val middle = page.y + page.h / 2
                assertTrue("$what on the keys", y >= keys)
                if (t == Tab.NAVIGATE && !rhd) assertTrue("$what on the speed limit", y >= middle + half)
                assertTrue("$what over the page's foot", y + gh(n) < page.y + page.h - 80 * density)
            }
        }
        assertEquals(wide, without)
    }

    /** Beside the car's picture, clear of the car itself and its sensors' arcs, and of every card: on every other page ([onAPageWithoutTheCar]). */
    @Test fun theFreePlaceIsFree() = eachTab { t, z, area, rhd, what ->
        val car = z.car ?: return@eachTab assertTrue("$what has no car", t in wide && area.w > area.h)
        val (x, y) = FloatingGroup.besideMenu(null, area, px(z.menu), px(car), gw, gh(3), rhd)
        for (b in listOfNotNull(z.map, z.road, z.page, z.media, z.status)) assertFalse("$what on $b", px(b).touches(x, y, gw, gh(3)))
        val half = 125 * density + 30; val mid = (car.x + car.w / 2) * density
        assertTrue("$what on the car", x + gw <= mid - half || x >= mid + half)
        assertEquals("$what: on the driver's side", rhd, x > area.w / 2 && x > mid)
    }

    @Test fun aDragNeverEndsOnTheMenu() = each { z, area, _, what ->
        val menu = px(z.menu)
        for (x in 0..area.w step 90) for (y in 0..area.h step 90) {
            val a = FloatingGroup.nearestAnchor(x, y, area, gw, gh(3), menu)
            val (ax, ay) = FloatingGroup.anchorSpot(a, area, gw, gh(3))
            assertFalse("$what $a", menu.touches(ax, ay, gw, gh(3)))
        }
    }

    @Test fun homeIsLeftOutTheRestStays() {
        assertEquals(setOf("home_"), FloatingGroup.LEFT_OUT); assertTrue(FloatingGroup.LEFT_OUT.all { it in FloatingGroup.ORDER })
    }
}
