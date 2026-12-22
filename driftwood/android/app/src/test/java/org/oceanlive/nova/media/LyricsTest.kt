package org.oceanlive.nova.media

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsTest {
    @Test fun parsesStampsInOrder() {
        val lines = Lyrics.parse("[ar: Someone]\n[00:12.34] Hello\n[00:05.5] First\n[01:00.123][02:00.00] Chorus\n[00:20.00]\nnot a line")
        assertEquals(listOf(5500L, 12340L, 20000L, 60123L, 120000L), lines.map { it.atMs })
        assertEquals(listOf("First", "Hello", "", "Chorus", "Chorus"), lines.map { it.text })
    }

    @Test fun findsTheLineBeingSung() {
        val lines = Lyrics.parse("[00:05.00] a\n[00:10.00] b\n[00:15.00] c")
        assertEquals(-1, Lyrics.lineAt(lines, 1000))
        assertEquals(0, Lyrics.lineAt(lines, 5000))
        assertEquals(1, Lyrics.lineAt(lines, 14999))
        assertEquals(2, Lyrics.lineAt(lines, 999_999))
        assertEquals(-1, Lyrics.lineAt(emptyList(), 5000))
    }

    @Test fun cleansTitles() {
        assertEquals("Here Comes the Sun", Lyrics.cleanTitle("Here Comes the Sun - Remastered 2009"))
        assertEquals("Song", Lyrics.cleanTitle("Song (feat. Someone)"))
        assertEquals("Song", Lyrics.cleanTitle("Song [Explicit]"))
        assertEquals("Love (Part 2)", Lyrics.cleanTitle("Love (Part 2)"))
    }

    @Test fun prefersTimedThenPlain() {
        assertTrue(Lyrics.fromJson(JSONObject("""{"instrumental":true}""")) is Lyrics.Result.Instrumental)
        assertTrue(Lyrics.fromJson(JSONObject("""{"syncedLyrics":"[00:01.00] hi","plainLyrics":"hi"}""")) is Lyrics.Result.Timed)
        assertTrue(Lyrics.fromJson(JSONObject("""{"syncedLyrics":null,"plainLyrics":"hi"}""")) is Lyrics.Result.Plain)
        assertTrue(Lyrics.fromJson(JSONObject("""{"syncedLyrics":null,"plainLyrics":null}""")) is Lyrics.Result.None)
    }

    @Test fun picksTimedClosestLength() {
        val list = JSONArray("""[{"id":1,"duration":200,"syncedLyrics":null},{"id":2,"duration":300,"syncedLyrics":"[00:01.00] x"},{"id":3,"duration":210,"syncedLyrics":"[00:01.00] x"}]""")
        assertEquals(3, Lyrics.pick(list, 205_000)!!.getInt("id"))
    }

    @Test fun anotherVersionOfASongHasItsOwnWords() {
        assertNotEquals(Lyrics.key("Queen", "Song", 200_000), Lyrics.key("Queen", "Song", 320_000))
        assertEquals(Lyrics.key(" Queen", "Song", 200_100), Lyrics.key("queen ", "song", 200_900))
    }

    @Test fun asksAgainAfterAFailure() {
        assertEquals(listOf(5_000L, 15_000L, 30_000L, 30_000L), (0..3).map { Lyrics.retryMs(it) })
    }
}
