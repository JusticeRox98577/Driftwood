package org.oceanlive.nova.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaChangeTest {
    private fun np(title: String = "Song", playing: Boolean = true, pos: Long = 10_000, at: Long = 100_000) =
        NowPlaying(title, "Artist", "Bluetooth", "com.android.bluetooth", playing, pos, at, 1f, 200_000, null)

    @Test fun ignoresTheEverySecondPositionTick() {
        val a = np(pos = 10_000, at = 100_000)
        assertFalse(Media.changed(a, np(pos = 11_000, at = 101_000)))     // just time passing
        assertTrue(Media.changed(a, np(pos = 60_000, at = 101_000)))      // a seek
        assertTrue(Media.changed(a, np(title = "Next song")))
        assertTrue(Media.changed(a, np(playing = false)))
        assertTrue(Media.changed(null, a))
    }
}
