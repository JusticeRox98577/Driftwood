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

    /** The ICC's sessions on 2026-12-29: Bluetooth's is always there, with no state and no song. */
    @Test fun bluetoothsEmptySessionIsNeverShown() {
        val bluetooth = Candidate(playing = false, hasTitle = false, idle = Media.idle(null))
        val radioOff = Candidate(playing = false, hasTitle = false, idle = Media.idle(1))
        val error = Candidate(playing = false, hasTitle = false, idle = Media.idle(7))
        val noTitleYet = Candidate(playing = true, hasTitle = false, idle = Media.idle(3))
        val all = listOf(noTitleYet, bluetooth, radioOff, error)
        assertEquals(0, Media.best(all))
        assertEquals(0, Media.choose(all, 0))
        assertEquals("nothing plays", null, Media.best(all.drop(1)))
        val paused = Candidate(playing = false, hasTitle = false, idle = Media.idle(2))
        assertEquals("paused, its song not known", 1, Media.best(listOf(bluetooth, paused)))
        assertEquals("stopped, its song still there", 1, Media.best(listOf(bluetooth, Candidate(false, true, Media.idle(1)))))
    }

    @Test fun aSilentBluetoothChoiceShowsWhatPlays() {
        val nothing = Candidate(playing = false, hasTitle = false, idle = true)
        val coast = Candidate(playing = true, hasTitle = true); val paused = Candidate(playing = false, hasTitle = true)
        assertEquals("CoastPlay plays", 1, Media.insteadOf(nothing, listOf(nothing, coast), null))
        assertEquals("and stays when paused", 1, Media.insteadOf(nothing, listOf(nothing, paused), 1))
        assertEquals("nothing has a song: the choice", null, Media.insteadOf(nothing, listOf(nothing, Candidate(true, false)), null))
        assertEquals("alone", null, Media.insteadOf(nothing, emptyList(), null))
        // Bluetooth is paused, with a song or without: what plays is what is heard, and it stays when paused
        for (p in listOf(paused, Candidate(playing = false, hasTitle = false, idle = false))) {
            assertEquals(0, Media.insteadOf(p, listOf(coast), null))
            assertEquals(0, Media.insteadOf(p, listOf(paused), 0))
            assertEquals("the choice, while nothing else was heard", null, Media.insteadOf(p, listOf(paused), null))
        }
        // Bluetooth plays a song: the driver's choice, whatever else says it does
        assertEquals(null, Media.insteadOf(Candidate(playing = true, hasTitle = true), listOf(coast), 0))
        // it only says that it plays, without a song: CoastPlay's song while that plays, else the choice
        val says = Candidate(playing = true, hasTitle = false)
        assertEquals(0, Media.insteadOf(says, listOf(coast), null))
        assertEquals(null, Media.insteadOf(says, listOf(paused), 0))
        assertEquals(null, Media.insteadOf(says, listOf(says), null))
    }

    @Test fun thePlaceholderOfTheCarsBluetoothIsNoSong() {
        for (t in listOf(null, "", " ", "Not Provided", "not provided ")) assertEquals(false, Media.realTitle(t))
        assertEquals(true, Media.realTitle("Daft Punk"))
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
