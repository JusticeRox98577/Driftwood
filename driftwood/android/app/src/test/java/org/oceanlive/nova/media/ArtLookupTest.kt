package org.oceanlive.nova.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class ArtLookupTest {
    private fun r(artist: String, track: String, album: String, art: String) =
        """{"artistName":"$artist","trackName":"$track","collectionName":"$album","artworkUrl100":"https://x/$art/100x100bb.jpg"}"""

    @Test fun buildsTheSearch() {
        assertTrue(ArtLookup.searchUrl("Daft Punk", "One More Time (Radio Edit)").endsWith("term=Daft+Punk+one+more+time"))
    }

    @Test fun picksTheMatchingSongNotTheFirstResult() {
        val answer = """{"results":[${r("Some Karaoke Band", "Hello", "Karaoke Hits", "karaoke")},
            ${r("Adele", "Hello", "Hello - Single", "single")},${r("Adele", "Hello", "25", "album")}]}"""
        assertEquals("https://x/album/600x600bb.jpg", ArtLookup.artUrl(answer, "Adele", "Hello", "25"))
        assertEquals("https://x/single/600x600bb.jpg", ArtLookup.artUrl(answer, "Adele", "Hello", ""))
        assertNull(ArtLookup.artUrl(answer, "Lionel Richie", "Hello", ""))         // no right artist: no cover
    }

    @Test fun matchesAcrossFeatAndRemasterTags() {
        val answer = """{"results":[${r("Queen", "Bohemian Rhapsody (Remastered 2011)", "A Night at the Opera", "q")}]}"""
        assertEquals("https://x/q/600x600bb.jpg", ArtLookup.artUrl(answer, "Queen", "Bohemian Rhapsody - Remastered 2011", ""))
        assertEquals("one more time", ArtLookup.clean("One More Time (feat. Romanthony)"))
        assertNull(ArtLookup.artUrl("not json", "a", "b", ""))
    }

    @Test fun keepsLettersOfEveryScript() {
        assertEquals("夜に駆ける", ArtLookup.clean("夜に駆ける"))
        assertEquals("кино", ArtLookup.clean("Кино"))
        assertEquals("beyonce", ArtLookup.clean("Beyoncé"))
        val answer = """{"results":[${r("YOASOBI", "夜に駆ける", "THE BOOK", "y")}]}"""
        assertEquals("https://x/y/600x600bb.jpg", ArtLookup.artUrl(answer, "YOASOBI", "夜に駆ける", ""))
        assertTrue(ArtLookup.searchUrl("YOASOBI", "夜に駆ける").endsWith(java.net.URLEncoder.encode("夜に駆ける", "UTF-8")))
    }

    @Test fun neverTakesAnotherArtistsCover() {
        val answer = """{"results":[${r("The Other Band", "Hello", "X", "x")}]}"""
        assertNull(ArtLookup.artUrl(answer, "The Beatles", "Hello", ""))     // "the" is not a match
        assertNull(ArtLookup.artUrl(answer, "Кино", "Hello", ""))            // nor is a name in another script
        assertNull(ArtLookup.artUrl(answer, "!!!", "Hello", ""))             // nor one with no letters
        assertFalse(ArtLookup.artistMatches("Catherine", "Cat Stevens"))     // whole words only
        assertTrue(ArtLookup.artistMatches("Pharrell & Daft Punk", "Daft Punk, Pharrell"))
        assertTrue(ArtLookup.artistMatches("!!!", "!!!"))
    }
}
