package org.oceanlive.nova.media

import android.media.session.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Test

class CoastPlayStartTest {
    @Test fun playTargetsOnlyIdleCoastPlayAndFallsBackIfRejected() {
        fun press(pkg: String, state: Int?, title: Boolean, accepted: Boolean = true): String {
            var sent = ""
            Media.playRequest(pkg, state, title, { sent += "key"; accepted }, { sent += "play" })
            return sent
        }
        assertEquals("key", press("com.coastplay", null, false))
        assertEquals("key", press("com.coastplay", PlaybackState.STATE_PAUSED, false))
        assertEquals("key", press("com.coastplay", PlaybackState.STATE_STOPPED, true))
        assertEquals("keyplay", press("com.coastplay", PlaybackState.STATE_NONE, false, false))
        assertEquals("play", press("com.coastplay", PlaybackState.STATE_PAUSED, true))
        assertEquals("play", press("other", PlaybackState.STATE_NONE, false))
    }
}
