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
}
