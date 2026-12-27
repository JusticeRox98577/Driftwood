package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The icon the swap button wears (icc/SwapIcon.kt): its size, and what goes under one that can be seen through. */
class SwapIconTest {
    private val black = 0xFF000000.toInt(); private val white = 0xFFFFFFFF.toInt()

    @Test fun size() {
        assertEquals(43, SwapIcon.side(51, .8f))                                     // the Ocean's screen: 64 dp at 128 dpi
        assertEquals(118, SwapIcon.side(128, 1f)); assertEquals(1, SwapIcon.side(4, 1f))
    }

    @Test fun ground() {
        fun of(vararg px: Int) = SwapIcon.ground(px) { true }
        assertNull("it has a ground", of(white, 0xFF0B4F6C.toInt(), black))
        assertNull("nothing on it", of(0, 0, 0))
        assertEquals("a light drawing", black, of(0, white, 0xFF7FD6CB.toInt()))
        assertEquals("a dark drawing", white, of(0, black, 0xFF0B4F6C.toInt()))
        assertEquals("half seen through counts too", black, of(0x80FFFFFF.toInt(), 0x80FFFFFF.toInt()))
        assertNull("only outside the button's shape", SwapIcon.ground(intArrayOf(0, white, white, 0)) { it in 1..2 })
    }
}
