package org.oceanlive.nova.road.radar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The floating mini radar never covers the floating buttons, the status bar or the bottom band (MiniRadarPlace). */
class MiniRadarPlaceTest {
    private fun check(w: Int, h: Int, d: Float, top: Int, bottom: Int, left: Boolean, column: Int) {
        val s = MiniRadarPlace.spot(w, h, d, top, bottom, left, column)
        assertTrue("on screen: $s", s.x >= 0 && s.y >= 0 && s.x + s.w <= w && s.y + s.h <= h)
        assertTrue("a usable size: $s", s.w > 100 && s.h > 60)
        assertTrue("under the status bar: $s", s.y >= top)
        assertTrue("above the bottom band: $s", s.y + s.h <= h - bottom)
        val colX = if (left) 0 else w - column
        assertFalse("clear of the floating buttons' column: $s", s.overlaps(colX, 0, column, h))
        assertTrue("near the top", s.y < h / 3)
    }

    /** A touch on CoastPlay beside Driftwood's page pauses Driftwood, which is seen all the same. */
    @Test fun awayWhileDriftwoodIsSeen() {
        fun away(resumed: Boolean = false, overlay: Boolean = false, reverse: Boolean = false, coast: Boolean = false) =
            MiniRadarPlace.away(resumed, overlay, reverse, coast)
        org.junit.Assert.assertTrue(away(coast = true) && away(resumed = true) && away(overlay = true) && away(reverse = true))
        org.junit.Assert.assertFalse(away())
        for (p in listOf("com.android.packageinstaller", "com.android.settings", org.oceanlive.nova.BuildConfig.APPLICATION_ID)) org.junit.Assert.assertTrue(p, MiniRadarPlace.away(false, false, false, false, p))
        org.junit.Assert.assertTrue("the chooser", MiniRadarPlace.ofAndroid("android")); org.junit.Assert.assertFalse(MiniRadarPlace.ofAndroid(org.oceanlive.nova.BuildConfig.APPLICATION_ID))
        org.junit.Assert.assertFalse("another app", MiniRadarPlace.away(false, false, false, false, "com.spotify.music"))
    }

    @Test fun landscapeAndPortraitBothSides() {
        for (left in listOf(true, false)) {
            check(1920, 1080, 1.5f, 36, 0, left, 144)
            check(1080, 1920, 1.5f, 36, 150, left, 144)
        }
    }

    @Test fun aSmallScreenShrinksIt() {
        check(800, 480, 1.5f, 24, 0, true, 144)
        check(480, 800, 1.5f, 24, 120, false, 144)
    }

    @Test fun theOppositeEdge() {
        assertTrue(MiniRadarPlace.spot(1920, 1080, 1.5f, 36, 0, true, 144).x > 960)
        assertTrue(MiniRadarPlace.spot(1920, 1080, 1.5f, 36, 0, false, 144).x < 960)
    }

    /** Seen, but nobody said lately which app is in front: a tap there goes to what is under it. */
    @Test fun noTapOnAnOldAnswer() {
        assertEquals(listOf(true, true, false, false, false), listOf(MiniRadarPlace.takesTaps(false, 1_000, 1_000), MiniRadarPlace.takesTaps(false, 1_000, 2_000),
            MiniRadarPlace.takesTaps(false, 1_000, 3_000), MiniRadarPlace.takesTaps(false, null, 1_000), MiniRadarPlace.takesTaps(true, 1_000, 1_000)))
        // one that fails again and again leaves the last answer to grow old
        assertEquals(listOf(true, false, true), listOf(MiniRadarPlace.answers("a.b", true), MiniRadarPlace.answers(null, true), MiniRadarPlace.answers(null, false)))
    }
}
