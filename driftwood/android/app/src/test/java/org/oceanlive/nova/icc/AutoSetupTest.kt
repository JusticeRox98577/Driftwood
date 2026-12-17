package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Test

class AutoSetupTest {
    @Test fun doesWhatsMissingOnce() {
        assertEquals(listOf("voice", "backButton", "media"), AutoSetup.todo(emptySet(), emptyMap()))
        // the owner switched the buttons off after they were done once: left alone
        assertEquals(listOf("voice"), AutoSetup.todo(setOf("backButton", "media"), mapOf("backButton" to false, "media" to true)))
        // already on: nothing to do
        assertEquals(emptyList<String>(), AutoSetup.todo(emptySet(), mapOf("voice" to true, "backButton" to true, "media" to true)))
    }
}
