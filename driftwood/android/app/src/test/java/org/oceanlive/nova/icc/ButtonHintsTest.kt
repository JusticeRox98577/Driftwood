package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.FloatingGroup.Anchor
import org.oceanlive.nova.icc.FloatingGroup.Rect
import org.oceanlive.nova.icc.FloatingGroup.Side

/** When the words beside the floating buttons come up, what they say and where they stand (icc/ButtonHints.kt). */
class ButtonHintsTest {
    private val fine = ButtonHints.Look(ocean = true, awake = true, parked = true, reverse = false, lock = false, camera = false, call = false,
        question = false, own = true, busy = false, still = true)

    @Test fun onlyInParkAndOverNothingElse() {
        assertTrue(ButtonHints.clear(fine))
        for (l in listOf(fine.copy(ocean = false), fine.copy(awake = false), fine.copy(parked = false), fine.copy(reverse = true), fine.copy(lock = true),
            fine.copy(camera = true), fine.copy(call = true), fine.copy(question = true), fine.copy(own = false), fine.copy(busy = true), fine.copy(still = false)))
            assertFalse("$l", ButtonHints.clear(l))
    }

    @Test fun onceEverythingIsCalm() {
        val o = ButtonHints.Once()
        fun due(at: Long, clear: Boolean = true, seen: Boolean = false, left: Boolean = false) = o.due(clear, seen, left, at)
        assertFalse(due(0)); assertFalse(due(1_500)); assertFalse("something came up", due(1_900, clear = false))
        assertFalse(due(2_000)); assertFalse(due(3_900)); assertTrue(due(4_000))
        o.shown()
        assertFalse("not again in this Park", due(9_000)); assertFalse("a gear that isn't read is no drive", due(9_500, clear = false)); assertFalse(due(20_000))
        assertFalse(due(30_000, clear = false, left = true))
        assertFalse(due(40_000)); assertTrue("at the next Park", due(42_000))
        assertFalse("seen", due(50_000, seen = true)); assertFalse(due(60_000, seen = true))
    }

    @Test fun words() {
        assertEquals(listOf("Voice", "Back", "Driftwood", "CoastPlay"), FloatingGroup.ORDER.map { ButtonHints.word(it, toDriftwood = false) })
        assertEquals("Driftwood", ButtonHints.word("swap_", toDriftwood = true)); assertNull(ButtonHints.word("other", false))
        val fisker = "Hold any of them for Fisker's screen"; val voice = "Hold Voice for Driftwood's Settings"
        assertEquals(listOf(fisker), ButtonHints.holds(listOf("", "home_"), fisker = true))
        assertEquals(listOf(voice, "Hold any other for Fisker's screen"), ButtonHints.holds(FloatingGroup.ORDER, fisker = true))
        assertEquals("no Fisker's screen on this car", listOf(voice), ButtonHints.holds(FloatingGroup.ORDER, fisker = false))
        assertTrue(ButtonHints.holds(listOf("", "home_"), fisker = false).isEmpty())
    }

    /** On every spot the buttons can stand on, either way the screen is turned: all of it is on the screen, clear of the bars, and nothing lies on anything. */
    @Test fun roomEverywhere() {
        val size = 51; val step = 64; val gap = 9
        for ((w, h, bottom) in listOf(Triple(1080, 1804, 35), Triple(1080, 1920, 35), Triple(1920, 1080, 0), Triple(1804, 1080, 0), Triple(800, 480, 0))) for (n in 1..4) for (side in Side.entries) for (slot in 0 until FloatingGroup.SLOTS) {
            val area = FloatingGroup.Area(w, h, top = 24, bottom = bottom, margin = 9)
            val (x, y) = FloatingGroup.anchorSpot(Anchor(side, slot), area, size, FloatingGroup.groupHeight(n, size, step))
            val buttons = FloatingGroup.buttonSpots(x, y, n, step).map { (bx, by) -> Rect(bx, by, size, size) }
            val p = ButtonHints.place(buttons, List(n) { 150 to 40 }, 340 to 75, area, gap)
            val what = "$w x $h, $n at $side $slot: $p"
            val all = buttons + p.words + p.note!!
            for ((i, a) in all.withIndex()) {
                assertTrue(what, a.x >= 0 && a.x + a.w <= w && a.y >= area.top && a.y + a.h <= h - bottom)
                for (b in all.drop(i + 1)) assertFalse(what, a.touches(b.x, b.y, b.w, b.h))
            }
            p.words.zip(buttons) { r, b ->
                assertEquals(what, b.y + b.h / 2, r.y + r.h / 2)
                assertEquals(what, gap, if (side == Side.LEFT) r.x - (b.x + b.w) else b.x - (r.x + r.w))
            }
        }
    }

    @Test fun noteFollowsTheStack() {
        val area = FloatingGroup.Area(1080, 1804, top = 24, bottom = 35, margin = 9)
        fun note(y: Int, x: Int = 9) = ButtonHints.place(listOf(Rect(x, y, 51, 51)), listOf(100 to 40), 300 to 70, area, 9).note!!
        assertEquals(Rect(9, 569, 300, 70), note(500))                             // under it
        assertEquals(Rect(9, 1700 - 18 - 70, 300, 70), note(1700))                  // over it, at the foot of the screen
        assertEquals("to the buttons' own edge", 1080 - 9 - 300, note(500, 1020).x)
        assertNull(ButtonHints.place(listOf(Rect(9, 500, 51, 51)), listOf(100 to 40), null, area, 9).note)
        assertTrue(ButtonHints.place(emptyList(), emptyList(), 300 to 70, area, 9).words.isEmpty())
    }
}
