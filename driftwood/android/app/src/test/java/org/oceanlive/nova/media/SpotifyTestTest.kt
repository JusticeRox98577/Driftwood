package org.oceanlive.nova.media

import android.media.session.PlaybackState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SpotifyTestTest {
    private val page = listOf(SpotifyTest.Item("My private list", folder = true, playable = false), SpotifyTest.Item("A song", folder = false, playable = true))

    @Test fun itSaysWhatSpotifyAnswered() {
        assertTrue("isn't on this car" in SpotifyTest.words(SpotifyTest.Found(null, null), true))
        assertTrue("didn't answer" in SpotifyTest.words(SpotifyTest.Found("s", null), true))
        assertTrue("said no" in SpotifyTest.words(SpotifyTest.Found("s", false), true))
        val yes = SpotifyTest.words(SpotifyTest.Found("s", true, listOf("" to page, "My private list" to null), true, PlaybackState.ACTION_PLAY_FROM_SEARCH), true)
        assertTrue(yes, "said yes" in yes && "2 entries, 1 folders, 1 to play" in yes && "A song" in yes && "My private list: no answer" in yes)
        assertTrue(yes, "Play by search: yes" in yes && "Play an entry: no" in yes)
    }

    @Test fun theLogHasNoTitles() {
        val log = SpotifyTest.words(SpotifyTest.Found("s", true, listOf("" to page, "My private list" to page)), false)
        assertFalse(log, "private" in log || "song" in log); assertTrue(log, "2 entries" in log && "not known" in log)
    }

    /** On the owner's car only, and it never starts anything. */
    @Test fun itOnlyLooks() {
        val main = File("src/main/java/org/oceanlive/nova")
        assertTrue("if (org.oceanlive.nova.OwnerPreview.untriedCommands) Group(\"Spotify test\")" in File(main, "ui/CarProbeScreen.kt").readText())
        assertFalse("transportControls" in File(main, "media/SpotifyTest.kt").readText())
    }
}
