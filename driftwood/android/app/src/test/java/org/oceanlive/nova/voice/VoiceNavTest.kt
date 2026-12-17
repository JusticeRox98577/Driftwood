package org.oceanlive.nova.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.ui.DriveCheck
import org.oceanlive.nova.ui.Tab

class VoiceNavTest {
    private val r = VoiceNav.Request(Tab.CHARGE, dcFast = true, id = 5, at = 1_000L)

    @Test fun freshForAFewSeconds() {
        assertTrue(VoiceNav.fresh(r, 1_000L))
        assertTrue(VoiceNav.fresh(r, 1_000L + VoiceNav.FRESH_MS))
        assertFalse(VoiceNav.fresh(r, 1_001L + VoiceNav.FRESH_MS))
        assertFalse(VoiceNav.fresh(r, 999L))           // a clock that went back
    }

    @Test fun eachHostActsOnceOnARequest() {
        assertEquals(r, VoiceNav.take(r, handled = 0, now = 2_000L))
        assertEquals(r, VoiceNav.take(r, handled = 4, now = 2_000L))   // the other host, which hasn't seen it yet
        assertNull(VoiceNav.take(r, handled = 5, now = 2_000L))       // already acted on
        assertNull(VoiceNav.take(null, handled = 0, now = 2_000L))
    }

    @Test fun aHostComposedLaterDoesNotReplayAnOldRequest() {
        assertNull(VoiceNav.take(r, handled = 0, now = 60_000L))
    }

    @Test fun driveCheckMicrophoneLine() {
        val notAllowed = DriveCheck.micLine(false, null)
        assertEquals(false, notAllowed.ok)
        assertTrue(notAllowed.fix.isNotEmpty())
        assertNull(DriveCheck.micLine(true, null).ok)
        val good = DriveCheck.micLine(true, MicTest(true, .3f, .05f, "VOICE_RECOGNITION", "The microphone works."))
        assertEquals(true, good.ok)
        assertTrue(good.value, good.value.startsWith("The microphone works.") && good.value.contains("VOICE_RECOGNITION"))
        val busy = DriveCheck.micLine(true, MicTest(false, 0f, 0f, "", "The microphone could not be opened."))
        assertEquals(false, busy.ok)
        assertEquals("The microphone could not be opened.", busy.value)
    }
}
