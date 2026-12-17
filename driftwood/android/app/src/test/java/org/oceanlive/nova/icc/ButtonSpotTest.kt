package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Test

class ButtonSpotTest {
    @Test fun portraitSpotBelowLandscapeEdgeComesBackOnScreen() {
        // saved in portrait (1200 x 1920) low on the screen, then shown in landscape (1920 x 1200)
        assertEquals(24 to 1200 - 128, clampSpot(24, 1500, 128, 1920, 1200))
    }

    @Test fun spotOnScreenStays() {
        assertEquals(24 to 600, clampSpot(24, 600, 128, 1920, 1200))
    }

    @Test fun offTheLeftOrTopEdgeComesBack() {
        assertEquals(0 to 0, clampSpot(-50, -10, 128, 1920, 1200))
        assertEquals(1920 - 128 to 0, clampSpot(5000, -10, 128, 1920, 1200))
    }
}

class AppMarginOrientationTest {
    @Test fun marginOnlyInPortrait() {
        assertEquals(96, AppMargin.marginFor("com.abetterrouteplanner", "org.oceanlive.nova", landscape = false, px = 96))
        assertEquals(0, AppMargin.marginFor("com.abetterrouteplanner", "org.oceanlive.nova", landscape = true, px = 96))
        assertEquals(0, AppMargin.marginFor("org.oceanlive.nova", "org.oceanlive.nova", landscape = false, px = 96))
    }
}
