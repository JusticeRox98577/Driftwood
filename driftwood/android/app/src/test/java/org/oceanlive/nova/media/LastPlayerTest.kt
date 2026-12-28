package org.oceanlive.nova.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whose the track buttons are while nothing plays: the app that played last, not the phone that happens to be connected. */
class LastPlayerTest {
    private val music = "com.apple.android.music"; private val phone = "com.android.bluetooth"; private val kit = "cn.manstep.phonemirrorBox"
    private val all = 32L or 16L or 512L
    private fun LastPlayer.plays(pkg: String, titled: Boolean = true, state: Int = 3, actions: Long = all) = isNow(pkg, state, actions, watched = true) { titled }

    @Test fun theOneThatBeganToPlayLast() {
        val l = LastPlayer()
        assertNull(l.player.value)
        assertTrue(l.plays(phone)); assertTrue(l.plays(music))
        assertEquals(LastPlayer.Player(music, session = true, takesTracks = true), l.player.value)
        // AutoKit says it plays with nothing on; once it has a song it counts
        assertFalse(l.plays(kit, titled = false)); assertEquals(music, l.player.value?.pkg)
        assertTrue(l.plays(kit)); assertEquals(kit, l.player.value?.pkg)
        // the last one itself needs no song (between two of them it may have none), nor does a paused one that was sent "play"
        assertTrue(l.plays(kit, titled = false)); assertTrue(l.isNow(music, 2, all, watched = true) { error("asked") })
        assertEquals(music, l.player.value?.pkg)
    }

    @Test fun itsSessionComesAndGoes() {
        val l = LastPlayer()
        l.sessions(listOf(music to { all })); assertNull(l.player.value)                 // there, but it never played
        l.plays(music)
        l.changed(phone, 0L); assertTrue(l.player.value!!.takesTracks)                   // somebody else's
        l.changed(music, 4L); assertFalse(l.player.value!!.takesTracks)
        l.sessions(listOf(phone to { all }, music to { all })); assertTrue(l.player.value!!.takesTracks)
        l.sessions(listOf(phone to { all })); assertEquals(LastPlayer.Player(music, session = false, takesTracks = true), l.player.value)
        l.sessions(listOf(music to { 0L })); assertEquals(LastPlayer.Player(music, session = true, takesTracks = false), l.player.value)
        // nobody watches the sessions: it counts, but not as one that is there
        l.isNow(phone, 3, all, watched = false) { true }; assertFalse(l.player.value!!.session)
        l.isOwn("org.oceanlive.nova"); assertEquals(LastPlayer.Player("org.oceanlive.nova", session = false, takesTracks = true), l.player.value)
        l.forget(); assertNull(l.player.value)
    }

    /** Media tells it of every session, playing already or not, and CarButtonsRunner of every button sent. */
    @Test fun itIsTold() {
        val media = java.io.File("src/main/java/org/oceanlive/nova/media/Media.kt").readText()
        assertTrue(media.contains("private var noSong = playing && !lastIs(c)") && media.contains("if (turned && now) noSong = !lastIs(c)"))
        assertTrue(media.contains("for (c in want.asReversed())") && media.contains("lastPlayer.sessions(") && media.contains("lastPlayer.forget()"))
        val runner = java.io.File("src/main/java/org/oceanlive/nova/icc/CarButtonsRunner.kt").readText()
        assertTrue(runner.contains("Media.lastIs(m)") && runner.contains("Media.lastIsOwn(c.packageName)"))
    }
}
