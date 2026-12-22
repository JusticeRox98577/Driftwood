package org.oceanlive.nova.media

import org.junit.Assert.assertEquals
import org.junit.Test
import org.oceanlive.nova.media.Media.Candidate

class MediaPickTest {
    @Test fun autokitsFakePlayingNeverWinsOverARealSession() {
        val autokit = Candidate(playing = true, hasTitle = false)
        val radio = Candidate(playing = false, hasTitle = true)
        val bt = Candidate(playing = true, hasTitle = true)
        assertEquals(1, Media.best(listOf(autokit, radio)))
        assertEquals(2, Media.best(listOf(autokit, radio, bt)))
        assertEquals(1, Media.best(listOf(autokit, Candidate(false, false))))
        assertEquals(0, Media.best(listOf(autokit)))
        assertEquals(null, Media.best(emptyList()))
    }

    @Test fun staysOnTheSessionShownUntilAnotherReallyPlays() {
        val paused = Candidate(playing = false, hasTitle = true)
        val playing = Candidate(playing = true, hasTitle = true)
        val fake = Candidate(playing = true, hasTitle = false)
        assertEquals(1, Media.choose(listOf(paused, paused), 1))        // the one shown was paused: it stays
        assertEquals(0, Media.choose(listOf(playing, paused), 1))       // another one started
        assertEquals(1, Media.choose(listOf(playing, playing), 1))
        assertEquals(1, Media.choose(listOf(fake, paused), 1))
        assertEquals(0, Media.choose(listOf(paused, fake), 1))          // nothing worth keeping
        assertEquals(0, Media.choose(listOf(paused, paused), null))
        assertEquals(null, Media.choose(emptyList(), 0))
    }
}
