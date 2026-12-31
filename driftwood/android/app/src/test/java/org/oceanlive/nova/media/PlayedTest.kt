package org.oceanlive.nova.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.media.Played.Song
import org.oceanlive.nova.media.Played.State

/** The songs played last, the favorites, the sleep timer, and how a song from the list is played again. */
class PlayedTest {
    private val spotify = "com.spotify.music"; private val phone = "com.android.bluetooth"
    private fun song(title: String, artist: String = "Band", playing: Boolean = true, length: Long = 200_000, pkg: String = spotify, at: Long = 0L, boot: Long = 0L) =
        NowPlaying(title, artist, if (pkg == spotify) "Spotify" else "Phone", pkg, playing, at, boot, 1f, length, null)

    private var boot = 1_000L; private var now = 1_000_000L
    private var s = State()
    private fun hear(n: NowPlaying?, after: Long = 0L, id: String? = null) { boot += after; now += after; s = Played.heard(s, n, id, boot, now) }
    private fun last() = s.last.map { it.title }

    @Test fun theNewestFirst() {
        hear(song("One")); assertEquals("there at once, so that it can get its star", listOf("One"), last())
        hear(song("Two"), 60_000); hear(song("Three"), 60_000)
        assertEquals(listOf("Three", "Two", "One"), last())
        // the same song again, from the phone and in capitals: the same one, on top, and where it was heard last
        hear(song("ONE", "BAND", pkg = phone), 60_000)
        assertEquals(listOf("ONE", "Three", "Two"), last()); assertEquals(phone, s.last.first().pkg)
    }

    /** CarPlay and Android Auto take no song by name: theirs are in neither list, also those kept before. */
    @Test fun nothingFromCoastPlayIsListed() {
        val coast = "com.coastplay"
        hear(song("One")); hear(song("Theirs", pkg = coast), 60_000); hear(song("One", pkg = coast), 60_000)
        assertEquals(listOf("One"), last()); assertEquals("it stays the app's own", spotify, s.last.single().pkg)
        // what it said while the phone played isn't time spent with the song before
        hear(song("Two"), 60_000); hear(song("Theirs", pkg = coast), 5_000); hear(song("Three"), 3_600_000)
        assertEquals(listOf("Three", "One"), last())
        val old = State(listOf(Song("Old", "", "CoastPlay", coast, 5L, star = 6L), Song("Mine", "", "Spotify", spotify, 4L, star = 3L)))
        assertEquals(listOf("Mine"), old.last.map { it.title }); assertEquals(listOf("Mine"), old.stars.map { it.title })
        // what isn't shown gives neither its star nor its app's own name for the song to another app, and takes no room from the others
        s = State(listOf(Song("Old", "Band", "CoastPlay", coast, 5L, star = 6L, id = "77"))); hear(song("Old"), 60_000)
        assertFalse(s.last.single().starred); assertNull(s.last.single().id)
        s = State((1..60).map { Song("C$it", "", "CoastPlay", coast, 1_000L + it) }); repeat(Played.MOST) { hear(song("S$it"), 60_000) }
        assertEquals(Played.MOST, s.last.size)
    }

    @Test fun aSkippedOneIsNotKept() {
        hear(song("One")); hear(song("Skipped"), 60_000); hear(song("Two"), 9_000)
        assertEquals(listOf("Two", "One"), last())
        // skipped on the way, one from before keeps its old place
        hear(song("One"), 60_000); hear(song("Three"), 5_000)
        assertEquals(listOf("Three", "Two", "One"), last())
        // paused after a moment and left there for an hour: the hour wasn't listening
        hear(song("Four"), 60_000); hear(song("Four", playing = false), 4_000); hear(song("Four", playing = false), 3_600_000); hear(song("Five"))
        assertEquals(listOf("Five", "Three", "Two", "One"), last())
        // paused and gone on counts together
        hear(song("Five", playing = false), 8_000); hear(song("Five"), 60_000); hear(song("Six"), 8_000)
        assertEquals("Five", last()[1])
    }

    @Test fun whatIsNoSong() {
        hear(null); hear(song("")); hear(song("  ")); hear(song("Advertisement")); hear(song("Paused", playing = false))
        assertEquals(State(), s)
        // a station that plays on through its adverts is one entry
        hear(song("Coast FM", "", length = 0)); hear(song("Advertisement"), 60_000); hear(song("Coast FM", "", length = -1), 30_000)
        assertEquals(listOf("Coast FM"), last()); assertTrue(s.last.single().station)
        assertEquals("Station, Spotify", Played.line(s.last.single()))
    }

    /** Title, artist, length and the app's own name for it come one after the other. */
    @Test fun saidPieceByPiece() {
        hear(song("One", "", length = 0)); hear(song("One", "Band", length = 0), 300); hear(song("One", "Band"), 200, id = "app:1")
        val one = s.last.single()
        assertEquals("Band", one.artist); assertFalse(one.station); assertEquals("app:1", one.id)
        assertEquals("Band, Spotify", Played.line(one)); assertEquals("Band, Phone", Played.line(one.copy(pkg = phone)))
        // a phone doesn't tell the length: no station for that
        hear(song("Two", length = 0, pkg = phone), 60_000); assertFalse(s.last.first().station)
    }

    @Test fun stars() {
        for (i in 1..60) hear(song("S$i"), 60_000)
        assertEquals(Played.MOST, s.last.size); assertEquals("S60", last().first())
        s = Played.star(s, s.last.last().key, 5L)!!; s = Played.star(s, s.last[3].key, 6L)!!
        assertEquals(listOf("S57", "S21"), s.stars.map { it.title })
        for (i in 61..120) hear(song("S$i"), 60_000)
        assertEquals("a star keeps it", listOf("S57", "S21"), s.stars.map { it.title })
        // its star away, and long gone from the last played: gone
        s = Played.star(s, s.stars.last().key, 7L)!!; assertEquals(listOf("S57"), s.stars.map { it.title }); assertFalse("S21" in s.songs.map { it.title })
        // a star on one that was only skipped into stays, though it isn't among the last played
        hear(song("Fresh"), 60_000); s = Played.star(s, Played.key("Fresh", "Band"), 8L)!!; hear(song("Next"), 2_000)
        assertFalse("Fresh" in last()); assertEquals("Fresh", s.stars.first().title)
        // cleared: the favorites stay
        s = Played.forget(s); assertEquals(listOf("Fresh", "S57"), s.stars.map { it.title }); assertTrue(s.last.isEmpty())
        val many = State((1..Played.MOST_STARS).map { Song("T$it", "", "", "", 1L, star = it.toLong()) } + Song("One more", "", "", "", 1L))
        assertNull(Played.star(many, Played.key("One more", ""), 9L)); assertEquals(many, Played.star(many, "nothing", 9L))
    }

    @Test fun keptAndReadAgain() {
        hear(song("One \"x\" \n", "Bänd"), id = "a:1"); hear(song("Coast FM", "", length = 0), 60_000); s = Played.star(s, s.last.first().key, 5L)!!
        assertEquals(s.songs, Played.decode(Played.encode(s.songs)))
        assertEquals(emptyList<Song>(), Played.decode(null)); assertEquals(emptyList<Song>(), Played.decode("nonsense")); assertEquals(emptyList<Song>(), Played.decode("[{},3,{\"a\":\"x\"}]"))
    }

    // ---- played again

    private val all = android.media.session.PlaybackState.ACTION_PLAY_FROM_MEDIA_ID or android.media.session.PlaybackState.ACTION_PLAY_FROM_SEARCH
    private val search = android.media.session.PlaybackState.ACTION_PLAY_FROM_SEARCH
    @Test fun asFarAsItsAppCan() {
        val one = Song("One", "Band", "Spotify", spotify, 1L, id = "a:1")
        assertEquals(listOf(PlayAgain.Way.ID, PlayAgain.Way.SEARCH), PlayAgain.ways(one, all, asks = true))
        assertEquals(listOf(PlayAgain.Way.SEARCH), PlayAgain.ways(one.copy(id = null), all, asks = true))
        assertEquals(listOf(PlayAgain.Way.SEARCH), PlayAgain.ways(one, search, asks = false))
        // its player takes neither, or isn't there: Android's request, else the app itself, alone and at once
        assertEquals(listOf(PlayAgain.Way.ASK), PlayAgain.ways(one, 4L, asks = true)); assertEquals(listOf(PlayAgain.Way.ASK), PlayAgain.ways(one, null, asks = true))
        assertEquals(listOf(PlayAgain.Way.OPEN), PlayAgain.ways(one, null, asks = false))
        // the phone's own music: nobody but the phone can choose it
        assertEquals(emptyList<PlayAgain.Way>(), PlayAgain.ways(one.copy(pkg = phone), all, asks = true))
        assertEquals("One Band", PlayAgain.query(one)); assertEquals("Coast FM", PlayAgain.query(one.copy(title = "Coast FM", artist = "")))
        assertTrue(PlayAgain.plays(song("One (Live)"), one)); assertFalse(PlayAgain.plays(song("One", playing = false), one)); assertFalse(PlayAgain.plays(song("One", pkg = phone), one))
        assertFalse(PlayAgain.plays(song(""), one)); assertFalse(PlayAgain.plays(null, one))
    }

    // ---- the sleep timer

    private val T = SleepTimer.Choice.entries
    @Test fun inSoManyMinutes() {
        assertEquals(listOf(0, 15, 30, 60, 0), T.map { it.minutes })
        val s = SleepTimer.chosen(SleepTimer.Choice.M15, null, 1_000)!!
        assertEquals(1_000L + 900_000, s.ends); assertEquals("Pauses in 15 min", SleepTimer.line(s, 1_000))
        assertEquals("Pauses in 14 min", SleepTimer.line(s, 1_000 + 70_000)); assertEquals("Pauses in 1 min", SleepTimer.line(s, 1_000 + 899_000)); assertEquals(1, SleepTimer.minutesLeft(s, 2_000_000))
        // other songs come and go: it runs on
        assertEquals(false to s, SleepTimer.heard(s, song("Two"), 5_000)); assertEquals(SleepTimer.State(), SleepTimer.chosen(SleepTimer.Choice.OFF, null, 5))
    }

    @Test fun atTheEndOfTheSong() {
        val n = song("One", at = 50_000, boot = 1_000)
        val s = SleepTimer.chosen(SleepTimer.Choice.SONG, n, 11_000)!!
        assertEquals("140 s are left", 11_000L + 140_000 - SleepTimer.LEAD_MS, s.ends)
        // jumped ahead, paused, gone on: worked out again each time
        assertEquals(20_000L + 20_000 - SleepTimer.LEAD_MS, SleepTimer.heard(s, song("One", at = 180_000, boot = 20_000), 20_000).second.ends)
        val still = SleepTimer.heard(s, song("One", playing = false), 20_000); assertFalse(still.first); assertNull(still.second.ends); assertEquals(SleepTimer.Choice.SONG, still.second.choice)
        // the next one began all the same (skipped, or its length was wrong): now, and the timer is off
        assertEquals(true to SleepTimer.State(), SleepTimer.heard(s, song("Two"), 30_000))
        assertFalse("shown but not playing yet", SleepTimer.heard(s, song("Two", playing = false), 30_000).first)
        // a station has no end, and nothing playing has none either
        assertNull(SleepTimer.chosen(SleepTimer.Choice.SONG, song("Coast FM", length = 0), 5)); assertNull(SleepTimer.chosen(SleepTimer.Choice.SONG, null, 5))
        assertEquals("Play a song first", SleepTimer.noSong(null)); assertTrue("minutes" in SleepTimer.noSong(song("Coast FM", length = 0)))
    }

    /** It hears of every change from Media alone: no loop, and nothing of it in a log or an account. */
    @Test fun nothingOfItLeavesTheCar() {
        val src = java.io.File("src/main/java/org/oceanlive/nova")
        val media = java.io.File(src, "media/Media.kt").readText().substringAfter("private fun publish()").substringBefore("private fun same(")
        assertTrue(media.indexOf("if (!changed(prev, next)) return") in 0 until media.indexOf("PlayedStore.heard("))
        for (f in listOf("media/Played.kt", "media/PlayAgain.kt", "media/SleepTimer.kt", "ui/PlayedPage.kt")) {
            val c = java.io.File(src, f).readText()
            for (w in listOf("Log.", "DriveLog", "Timer(", "scheduleWithFixedDelay", "http")) assertFalse("$f: $w", w in c)
        }
        for (f in listOf("profile/ProfileModel.kt", "profile/ProfileSync.kt", "icc/RemoteDiag.kt", "copilot/Copilot.kt")) java.io.File(src, f).takeIf { it.exists() }?.let { assertFalse(f, "Played" in it.readText()) }
    }
}
