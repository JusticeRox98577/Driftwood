package org.oceanlive.nova.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaPauserTest {
    private fun s(key: String, playing: Boolean) = PauseBook.Session(key, playing)

    @Test fun pausesWhatPlaysAndResumesOnlyThat() {
        val b = PauseBook()
        assertEquals(listOf("bt", "spotify"), b.toPause(listOf(s("bt", true), s("spotify", true), s("radio", false))))
        // a second pause (the mic reopened) doesn't add what is paused already
        assertEquals(emptyList<String>(), b.toPause(listOf(s("bt", false), s("spotify", false), s("radio", false))))
        // the radio was never playing: not resumed
        assertEquals(listOf("bt", "spotify"), b.toResume(listOf(s("bt", false), s("spotify", false), s("radio", false))))
        // forgotten after one resume
        assertEquals(emptyList<String>(), b.toResume(listOf(s("bt", false))))
    }

    @Test fun leavesAloneWhatPlaysAgainOrHasGone() {
        val b = PauseBook()
        b.toPause(listOf(s("bt", true), s("app", true), s("gone", true)))
        // the driver started the app again ("play"), and one session ended
        assertEquals(listOf("bt"), b.toResume(listOf(s("bt", false), s("app", true))))
    }

    @Test fun nothingPlayingMeansNothingTouched() {
        val b = PauseBook()
        assertEquals(emptyList<String>(), b.toPause(listOf(s("bt", false))))
        assertEquals(emptyList<String>(), b.toResume(listOf(s("bt", false))))
        assertFalse(b.pauseByKey(musicActive = false))
        assertFalse(b.resumeByKey(musicActiveNow = false))
    }

    @Test fun pauseKeyWithoutSessions() {
        val b = PauseBook()
        assertTrue(b.pauseByKey(musicActive = true))
        assertFalse(b.pauseByKey(musicActive = true))           // sent once
        assertTrue(b.resumeByKey(musicActiveNow = false))
        assertFalse(b.resumeByKey(musicActiveNow = false))      // forgotten
        // something plays again by itself: no play key
        val c = PauseBook()
        c.pauseByKey(true)
        assertFalse(c.resumeByKey(musicActiveNow = true))
    }

    @Test fun noKeyWhenTheSessionsCouldBeListed() {
        // Sessions were listed but none played (say, sound without a session): no pause key, so no play key later
        // that could start a player that was never playing.
        val b = PauseBook()
        assertFalse(b.pauseByKey(musicActive = true, listed = true))
        assertFalse(b.resumeByKey(musicActiveNow = false))
    }

    @Test fun clearForgetsEverything() {
        val b = PauseBook()
        b.toPause(listOf(s("bt", true)))
        b.pauseByKey(true)
        b.clear()
        assertEquals(emptyList<String>(), b.toResume(listOf(s("bt", false))))
        assertFalse(b.resumeByKey(false))
    }

    @Test fun aSlowPlayerThatPausesAfterTheResumeIsResumedLate() {
        val b = PauseBook()
        b.toPause(listOf(s("bt", true), s("app", true)))
        assertEquals(listOf("app"), b.toResume(listOf(s("bt", true), s("app", false)), justPaused = true))
        assertTrue(b.waiting)
        assertEquals(emptyList<String>(), b.toResumeLate(listOf(s("bt", true), s("app", true))))
        assertEquals(listOf("bt"), b.toResumeLate(listOf(s("bt", false), s("app", true))))
        assertFalse(b.waiting)
        // paused long ago: a session that plays was started by the driver, and stays out of the book
        b.toPause(listOf(s("bt", true)))
        assertEquals(emptyList<String>(), b.toResume(listOf(s("bt", true))))
        assertFalse(b.waiting)
    }
}
