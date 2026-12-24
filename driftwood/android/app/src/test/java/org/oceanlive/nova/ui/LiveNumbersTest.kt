package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveNumbersTest {
    private fun fixed(s: String): List<String> {
        val t = liveNumbers(s)
        assertEquals(s, t.text)                                   // the words and the order never change
        return t.spanStyles.map { assertEquals(LiveNumberStyle, it.item); t.text.substring(it.start, it.end) }
    }

    @Test fun onlyTheDigitsAreFixedWidth() {
        assertEquals(listOf("12", "3", "48", "2", "1", "17"), fixed("12.3 of 48 MB, 2.1 MB/s, 17 s left"))
        assertEquals(listOf("42"), fixed("42%"))
        assertEquals(listOf("3", "07"), fixed("3:07"))
        assertEquals(listOf("1", "250"), fixed("1,250 rows"))
        assertEquals(listOf("3", "912"), fixed("3.912 V"))
    }

    @Test fun textWithoutNumbersStaysAsItIs() {
        for (s in listOf("", "–", "Getting ready…", "…")) assertEquals(emptyList<String>(), fixed(s))
        assertEquals(emptyList<Any>(), liveNumbers("26.12.22", live = false).spanStyles)
    }
}
