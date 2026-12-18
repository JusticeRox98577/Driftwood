package org.oceanlive.nova.road

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadProjectionTest {
    // the ICC in portrait: the canvas is about 1000 x 1500 px under the page's title
    private val page = RoadProjection.page(1000f, 1500f)
    private val card = RoadProjection.compact(1000f, 200f)

    @Test fun ourCarSitsAtTheBottomCentre() {
        for (p in listOf(page, card)) {
            val (x, y) = p.toScreen(0f, 0f)!!
            assertEquals(p.widthPx / 2f, x, 0.01f)
            assertTrue("$y", y > p.heightPx * .6f && y < p.heightPx)
            // its rear bumper is still on screen
            val (_, yr) = p.toScreen(0f, -2.4f)!!
            assertTrue("$yr", yr <= p.heightPx * 1.02f)
        }
    }

    @Test fun fartherIsHigherAndSmaller() {
        var lastY = Float.MAX_VALUE
        var lastScale = Float.MAX_VALUE
        for (long in listOf(-5f, 0f, 10f, 30f, 60f, 89f, 149f)) {
            val (_, y) = page.toScreen(0f, long)!!
            val s = page.scaleAt(long)
            assertTrue("$long m: $y", y < lastY)
            assertTrue(s < lastScale)
            assertTrue(y > page.horizonY)
            lastY = y; lastScale = s
        }
    }

    @Test fun leftIsLeftOnScreen() {
        val (xl, _) = page.toScreen(1.8f, 20f)!!     // + lat = to the left
        val (xr, _) = page.toScreen(-1.8f, 20f)!!
        assertTrue(xl < page.widthPx / 2f && xr > page.widthPx / 2f)
        assertEquals(page.widthPx / 2f - xl, xr - page.widthPx / 2f, 0.01f)
        // a lane is a sensible width on the page near the car
        val lane = (xr - xl) / page.scaleAt(20f)
        assertEquals(3.6f, lane, 0.01f)
    }

    @Test fun outsideTheRangeIsNotDrawn() {
        assertNull(page.toScreen(0f, 155f))
        assertNull(page.toScreen(0f, -9f))
        assertNull(card.toScreen(0f, 61f))
        assertNull(page.toScreenUp(0f, 160f, 1f))
        assertEquals(0f, RoadProjection(100f, 100f, camBackM = 1f, minLongM = -50f).scaleAt(-5f), 0f)
    }

    @Test fun boxTopsAreAboveTheirBase() {
        val (_, y0) = page.toScreenUp(0f, 20f, 0f)!!
        val (_, y1) = page.toScreenUp(0f, 20f, 1.5f)!!
        assertTrue(y1 < y0)
        assertEquals(page.toScreen(0f, 20f)!!.second, y0, 0.001f)
    }

    @Test fun bendFollowsCurvature() {
        assertEquals(0f, RoadProjection.bend(0.001f, 0f), 0f)
        assertEquals(0f, RoadProjection.bend(0.001f, -10f), 0f)
        assertEquals(1.25f, RoadProjection.bend(0.001f, 50f), 1e-4f)
        assertEquals(-1.25f, RoadProjection.bend(-0.001f, 50f), 1e-4f)
    }

    @Test fun landscapeKeepsSensibleProportions() {
        val wide = RoadProjection.page(1900f, 900f)
        val (x, y) = wide.toScreen(0f, 0f)!!
        assertEquals(950f, x, 0.01f)
        assertTrue(y in 450f..900f)
    }
}
