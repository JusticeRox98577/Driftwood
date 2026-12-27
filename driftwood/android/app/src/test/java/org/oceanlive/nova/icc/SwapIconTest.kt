package org.oceanlive.nova.icc

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The icon the swap button wears (icc/SwapIcon.kt): its size, whether it has a ground, and what can be seen of it. */
class SwapIconTest {
    private val black = 0xFF000000.toInt(); private val white = 0xFFFFFFFF.toInt()

    @Test fun size() {
        assertEquals(47, SwapIcon.side(51, .8f))                                     // the Ocean's screen: 64 dp at 128 dpi
        assertEquals(122, SwapIcon.side(128, 1f)); assertEquals(1, SwapIcon.side(4, 1f))
    }

    @Test fun ground() {
        fun of(vararg px: Int) = SwapIcon.grounded(px) { true }
        assertTrue(of(white, 0xFF0B4F6C.toInt(), black))
        assertFalse("nothing on it", of(0, 0, 0)); assertFalse("a drawing", of(0, white, 0xFF7FD6CB.toInt())); assertFalse("half seen through", of(0x80FFFFFF.toInt()))
        assertTrue("open only outside the button's shape", SwapIcon.grounded(intArrayOf(0, white, white, 0)) { it in 1..2 })
    }

    @Test fun reach() {
        val px = IntArray(16); assertNull(SwapIcon.reach(px, 4))
        px[5] = white; px[10] = black; px[15] = 0x10000000                             // the last one is too faint to be seen
        assertArrayEquals(intArrayOf(1, 1, 3, 3), SwapIcon.reach(px, 4))
    }
}
