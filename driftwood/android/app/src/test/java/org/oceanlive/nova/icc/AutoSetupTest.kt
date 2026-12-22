package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Test

class AutoSetupTest {
    @Test fun doesWhatsMissingOnce() {
        // the voice last: its download may take long
        assertEquals(listOf("backButton", "media", "voice"), AutoSetup.todo(emptySet(), emptyMap()))
        // the owner switched the buttons off after they were done once: left alone
        assertEquals(listOf("voice"), AutoSetup.todo(setOf("backButton", "media"), mapOf("backButton" to false, "media" to true)))
        // already on: nothing to do
        assertEquals(emptyList<String>(), AutoSetup.todo(emptySet(), mapOf("voice" to true, "backButton" to true, "media" to true)))
    }

    @Test fun onlyWhatWorkedCountsAsDone() {
        assertEquals(true, AutoSetup.finished("media", null))
        assertEquals(false, AutoSetup.finished("media", "no ADB"))
        assertEquals(true, AutoSetup.finished("voice", AppInstaller.OPENED))      // the owner decides on Android's screen
        assertEquals(false, AutoSetup.finished("voice", "HTTP 500"))
        assertEquals(false, AutoSetup.finished("backButton", AppInstaller.OPENED))
    }
}
