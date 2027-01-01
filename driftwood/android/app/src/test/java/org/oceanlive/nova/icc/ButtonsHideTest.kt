package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import org.oceanlive.nova.icc.ButtonsHide.ALWAYS
import org.oceanlive.nova.icc.ButtonsHide.DEFAULT
import org.oceanlive.nova.icc.ButtonsHide.OFF

/** When the floating buttons hide and what Off leaves (icc/ButtonsHide.kt). */
class ButtonsHideTest {
    @Test fun hiddenSoLongAfterTheLastTouch() {
        assertEquals(3, DEFAULT)
        assertEquals(3_000L, ButtonsHide.left(3, 0)); assertEquals(1L, ButtonsHide.left(3, 2_999))
        assertEquals(0L, ButtonsHide.left(3, 3_000)); assertEquals(0L, ButtonsHide.left(3, 60_000))
        assertEquals(0L, ButtonsHide.left(1, 1_000)); assertEquals(1_000L, ButtonsHide.left(9, 8_000))
    }

    @Test fun bothEnds() {
        for (since in listOf(0L, 2_000L, 1_000_000L)) {
            assertEquals("Off never shows", 0L, ButtonsHide.left(OFF, since))
            assertEquals("Always never hides", Long.MAX_VALUE, ButtonsHide.left(ALWAYS, since))
        }
        assertEquals(listOf("Off", "1s", "2s", "3s", "4s", "5s", "6s", "7s", "8s", "9s", "Always"), (OFF..ALWAYS).map(ButtonsHide::label))
    }

    @Test fun aValueThatMeansNothingIsTheDefault() {
        for (v in OFF..ALWAYS) assertEquals(v, ButtonsHide.clean(v))
        for (v in listOf(-1, 11, 3_000, Int.MIN_VALUE, Int.MAX_VALUE)) assertEquals(DEFAULT, ButtonsHide.clean(v))
    }

    @Test fun offKeepsHomeOnlyWhereNothingElseLeadsBack() {
        val tags = FloatingGroup.ORDER
        assertEquals(listOf(OFF, OFF, DEFAULT, OFF), tags.map { ButtonsHide.of(it, OFF, wayHome = false) })
        assertEquals(listOf(OFF, OFF, OFF, OFF), tags.map { ButtonsHide.of(it, OFF, wayHome = true) })
        for (way in listOf(true, false)) for (v in 1..ALWAYS) for (t in tags) assertEquals(v, ButtonsHide.of(t, v, way))
    }

    /** Hidden after a few seconds is not gone: CoastPlay's full-screen view must not change its size for that. Off is. */
    @Test fun hiddenButtonsStillLeadOutOfFullScreen() {
        for (after in 1..9) for (tag in listOf("home_", "swap_")) assertTrue(ButtonsHide.leadsBack(tag, after, leftOut = false))
        assertTrue(ButtonsHide.leadsBack("swap_", ButtonsHide.ALWAYS, leftOut = false))
        assertFalse(ButtonsHide.leadsBack("swap_", ButtonsHide.OFF, leftOut = false))
        assertFalse(ButtonsHide.leadsBack("home_", ButtonsHide.OFF, leftOut = false))
        assertFalse("OV Oops has no Home button", ButtonsHide.leadsBack("home_", 3, leftOut = true))
        assertFalse(ButtonsHide.leadsBack("mic_", 3, leftOut = false))
    }
}
