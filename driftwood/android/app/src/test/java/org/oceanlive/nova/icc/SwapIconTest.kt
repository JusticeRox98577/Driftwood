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

    /** All white: drawn dark on a light page; all black: light on a dark one; anything with a colour stays as it is. */
    @Test fun oneToneIcons() {
        val clear = 0; val white = 0xFFFCFCFC.toInt(); val grey = 0xFFE6E6E6.toInt(); val black = 0xFF101010.toInt(); val blue = 0xFF4285F4.toInt()
        fun many(vararg c: Int) = IntArray(400) { c[it % c.size] }
        org.junit.Assert.assertEquals(listOf(1, 1, -1, 0, 0, 0, 0), listOf(many(clear, white), many(white, grey), many(black, clear), many(white, blue), many(white, black), many(clear), many(0x20FFFFFF)).map(SwapIcon::tone))
    }
}
