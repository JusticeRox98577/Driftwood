package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which apps stand in Media's row: the ones that offer music by themselves, and the driver's own from the first change on. */
class MusicRowTest {
    private val installed = listOf("a.maps", "b.music", "c.video", "com.coastplay", "com.spotify.music", "d.podcasts")
    private val music = MusicRow.KNOWN + setOf("b.music", "d.podcasts", "not.here")

    @Test fun fillsItselfUntilTheDriverChangesIt() {
        assertEquals("A to Z, and only what is on the car", listOf("b.music", "com.spotify.music", "d.podcasts"), MusicRow.row(installed, music, null))
        assertEquals("a new one comes by itself", listOf("b.music", "com.spotify.music", "d.podcasts", "e.radio"), MusicRow.row(installed + "e.radio", music + "e.radio", null))
        val own = listOf("d.podcasts", "a.maps")
        assertEquals("their order, any kind of app", own, MusicRow.row(installed, music, own))
        assertEquals("a new one only comes through +", own, MusicRow.row(installed + "e.radio", music + "e.radio", own))
        assertEquals("every one taken off", emptyList<String>(), MusicRow.row(installed, music, emptyList()))
        assertEquals("two icons of one app are one tile", listOf("b.music"), MusicRow.row(listOf("b.music", "b.music"), music, null))
    }

    @Test fun plusHasAllTheOthersMusicFirst() {
        assertEquals(listOf("b.music", "com.spotify.music", "a.maps", "c.video", "com.coastplay"), MusicRow.more(installed, music, listOf("d.podcasts")))
        assertEquals(emptyList<String>(), MusicRow.more(installed, music, installed))
    }

    @Test fun movesToAPlace() {
        val row = listOf("a", "b", "c", "d")
        assertEquals(listOf("b", "c", "a", "d"), MusicRow.move(row, "a", 2)); assertEquals(listOf("d", "a", "b", "c"), MusicRow.move(row, "d", 0))
        assertEquals(row, MusicRow.move(row, "b", 1)); assertEquals(listOf("b", "c", "d", "a"), MusicRow.move(row, "a", 99)); assertEquals(row, MusicRow.move(row, "x", 0))
        // three abreast, seven of them, each 100 x 150
        fun at(x: Float, y: Float) = MusicRow.place(x, y, 100f, 150f, 3, 7)
        assertEquals(listOf(0, 2, 4, 6), listOf(at(50f, 75f), at(250f, 10f), at(150f, 200f), at(20f, 320f)))
        assertEquals("beside and beyond them: the nearest", listOf(0, 2, 6, 6), listOf(at(-40f, -40f), at(900f, 0f), at(250f, 320f), at(0f, 9000f)))
        assertEquals(0, MusicRow.place(0f, 0f, 100f, 150f, 3, 0))
    }

    @Test fun goneAppsLeaveNoGap() {
        val own = listOf("d.podcasts", "gone", "a.maps")
        assertEquals(listOf("d.podcasts", "a.maps"), MusicRow.row(installed, music, own))
        assertEquals(listOf("d.podcasts", "a.maps"), MusicRow.clean(own, installed.toSet()))
        assertEquals("the last one gone: still the driver's own", emptyList<String>(), MusicRow.clean(listOf("gone"), installed.toSet()))
        assertNull(MusicRow.clean(null, installed.toSet()))
        assertEquals("the list couldn't be read: nothing is forgotten", own, MusicRow.clean(own, emptySet()))
    }

    @Test fun keptAsText() {
        for (own in listOf(null, emptyList(), listOf("a"), listOf("b", "a"))) assertEquals(own, MusicRow.read(MusicRow.write(own)))
        assertNull(MusicRow.write(null)); assertEquals("", MusicRow.write(emptyList()))
        assertEquals(listOf("a", "b"), MusicRow.read("a,,b,a"))
    }
}
