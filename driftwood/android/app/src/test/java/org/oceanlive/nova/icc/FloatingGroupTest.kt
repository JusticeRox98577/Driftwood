package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.FloatingGroup.Anchor
import org.oceanlive.nova.icc.FloatingGroup.Area
import org.oceanlive.nova.icc.FloatingGroup.Release
import org.oceanlive.nova.icc.FloatingGroup.Side

class FloatingGroupTest {
    // the ICC in portrait at density 2: 128 px buttons, 160 px apart, 4 buttons
    private val portrait = Area(1080, 1920, top = 48, bottom = 192, margin = 24)
    private val size = 128
    private val gh = FloatingGroup.groupHeight(4, size, 160)

    @Test fun groupHeight() {
        assertEquals(608, gh)
        assertEquals(128, FloatingGroup.groupHeight(1, 128, 160))
        assertEquals(0, FloatingGroup.groupHeight(0, 128, 160))
    }

    @Test fun buttonsKeepTheirPlaceInTheStack() {
        assertEquals(listOf(24 to 100, 24 to 260, 24 to 420), FloatingGroup.buttonSpots(24, 100, 3, 160))
        assertEquals(emptyList<Pair<Int, Int>>(), FloatingGroup.buttonSpots(0, 0, 0, 160))
    }

    @Test fun dragMovesTheWholeGroupAndStaysOnScreen() {
        assertEquals(124 to 350, FloatingGroup.dragTo(24, 400, 100f, -50f, size, gh, 1080, 1920))
        assertEquals(1080 - 128 to 1920 - 608, FloatingGroup.dragTo(24, 400, 5000f, 5000f, size, gh, 1080, 1920))
        assertEquals(0 to 0, FloatingGroup.dragTo(24, 400, -500f, -900f, size, gh, 1080, 1920))
    }

    @Test fun clampGroupTallerThanScreen() {
        assertEquals(50 to 0, FloatingGroup.clampGroup(50, 50, 128, 2000, 1080, 1920))
    }

    @Test fun anchorSpotsAreOnTheEdgeInsideTheClearBand() {
        assertEquals(24 to 48 + 24, FloatingGroup.anchorSpot(Anchor(Side.LEFT, 0), portrait, size, gh))
        assertEquals(1080 - 128 - 24 to (1920 - 608) / 2, FloatingGroup.anchorSpot(Anchor(Side.RIGHT, 2), portrait, size, gh))
        // bottom: above the climate strip / dock with the margin
        assertEquals(24 to 1920 - 192 - 24 - 608, FloatingGroup.anchorSpot(Anchor(Side.LEFT, 4), portrait, size, gh))
        for (side in Side.values()) for (slot in 0 until FloatingGroup.SLOTS) {
            val (x, y) = FloatingGroup.anchorSpot(Anchor(side, slot), portrait, size, gh)
            assertTrue(x >= 0 && x + size <= 1080 && y >= 72 && y + gh <= 1920 - 192 - 24)
        }
    }

    @Test fun anchorsStayOnScreenInLandscapeAndWhenTheBandIsTooSmall() {
        val land = Area(1920, 1080, top = 48, bottom = 0, margin = 24)
        val (x, y) = FloatingGroup.anchorSpot(Anchor(Side.RIGHT, 4), land, size, gh)
        assertEquals(1920 - 128 - 24, x); assertEquals(1080 - 24 - 608, y)
        val tiny = Area(400, 500, top = 200, bottom = 200, margin = 24)
        val (_, ty) = FloatingGroup.anchorSpot(Anchor(Side.LEFT, 0), tiny, size, gh)
        assertEquals(0, ty)          // taller than the screen: from the top
    }

    @Test fun nearestAnchor() {
        assertEquals(Anchor(Side.LEFT, 0), FloatingGroup.nearestAnchor(10, 10, portrait, size, gh))
        assertEquals(Anchor(Side.RIGHT, 2), FloatingGroup.nearestAnchor(900, 640, portrait, size, gh))
        assertEquals(Anchor(Side.RIGHT, 4), FloatingGroup.nearestAnchor(1000, 1900, portrait, size, gh))
        // just left of the middle of the screen goes left
        assertEquals(Side.LEFT, FloatingGroup.nearestAnchor(400, 640, portrait, size, gh).side)
        // a dropped group's anchor gives back the same anchor
        for (side in Side.values()) for (slot in listOf(0, 2, 4)) {
            val a = Anchor(side, slot); val (x, y) = FloatingGroup.anchorSpot(a, portrait, size, gh)
            assertEquals(a, FloatingGroup.nearestAnchor(x, y, portrait, size, gh))
        }
    }

    @Test fun tapOrDrag() {
        val density = 2f   // 12 dp slop = 24 px
        assertFalse(FloatingGroup.startsDrag(10f, 10f, density))       // a bump: still a tap
        assertTrue(FloatingGroup.startsDrag(30f, 0f, density))         // past the slop
        assertFalse(FloatingGroup.startsDrag(30f, 0f, 3f))             // the same pixels are under 12 dp on a denser screen
        assertEquals(Release.TAP, FloatingGroup.release(false, 200))
        assertEquals(Release.LONG, FloatingGroup.release(false, 700))
        assertEquals(Release.DROP, FloatingGroup.release(true, 100))
        assertEquals(Release.DROP, FloatingGroup.release(true, 900))
    }

    /** Replays a press: the moves (dx, dy in px), then the release at [upMs]. */
    private fun press(density: Float, upMs: Long, vararg moves: Pair<Float, Float>): Release {
        var dragging = false
        for ((dx, dy) in moves) if (dragging || FloatingGroup.startsDrag(dx, dy, density)) dragging = true
        return FloatingGroup.release(dragging, upMs)
    }

    @Test fun longPressWithJitterStaysALongPress() {
        // held 900 ms in a bumpy car, wobbling up to 11 dp: still the long press, never a drag
        assertEquals(Release.LONG, press(2f, 900, 6f to 4f, -10f to 12f, 15f to -14f, 0f to 22f))
        assertEquals(Release.TAP, press(2f, 200, 8f to 8f))
    }

    @Test fun movingPastTheSlopDrags() {
        assertEquals(Release.DROP, press(2f, 900, 6f to 4f, 26f to 0f))   // a long hold, then 13 dp: a drag
        assertEquals(Release.DROP, press(2f, 120, 0f to 30f))
        assertEquals(Release.DROP, press(2f, 800, 30f to 0f, 2f to 0f))   // once dragging, coming back keeps dragging
    }

    @Test fun oldBackSpotMovesTheGroupSoBackStaysPut() {
        // the old Back button sat 2nd in the stack: the group's top goes one step up from it
        val step = 160
        val oldY = (1920 - 608) / 2 + step                                // Back where the middle group would have it
        assertEquals(Anchor(Side.RIGHT, 2), FloatingGroup.migrateOldSpot(900, oldY, 1, step, portrait, size, gh))
        // Back alone at the top of the stack: the spot is the group's top as it was
        assertEquals(Anchor(Side.LEFT, 0), FloatingGroup.migrateOldSpot(10, 72, 0, step, portrait, size, gh))
        // Back missing from the stack (-1): no shift
        assertEquals(FloatingGroup.nearestAnchor(10, 72, portrait, size, gh), FloatingGroup.migrateOldSpot(10, 72, -1, step, portrait, size, gh))
    }

    @Test fun anchorSavedAndRead() {
        val a = Anchor(Side.RIGHT, 3)
        assertEquals(a, FloatingGroup.decode(a.encode()))
        assertNull(FloatingGroup.decode(null))
        assertNull(FloatingGroup.decode("UP:2"))
        assertNull(FloatingGroup.decode("LEFT:9"))
        assertNull(FloatingGroup.decode("LEFT"))
    }

    @Test fun defaultAndMirror() {
        assertEquals(Anchor(Side.LEFT, 2), FloatingGroup.defaultAnchor(rhd = false))
        assertEquals(Anchor(Side.RIGHT, 2), FloatingGroup.defaultAnchor(rhd = true))
        assertEquals(Anchor(Side.RIGHT, 1), FloatingGroup.mirror(Anchor(Side.LEFT, 1)))
    }

    @Test fun stackOrder() {
        assertEquals(listOf("mic_", "", "home_", "swap_"), FloatingGroup.ordered(listOf("swap_", "", "mic_", "home_")))
        assertEquals(listOf("", "home_", "x_"), FloatingGroup.ordered(listOf("x_", "home_", "")))
    }
}
