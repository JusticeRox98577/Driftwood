package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceTest {
    @Test fun replacesOnlyFiskersLockedVoice() {
        assertEquals("com.reecedunn.espeak", Grants.voiceToUse("com.aws.pollyttsengine", setOf("com.reecedunn.espeak")))
        assertEquals(null, Grants.voiceToUse("com.aws.pollyttsengine", emptySet()))            // nothing to switch to
        assertEquals(null, Grants.voiceToUse("com.reecedunn.espeak", setOf("com.reecedunn.espeak")))
        assertEquals(null, Grants.voiceToUse("com.google.android.tts", setOf("com.reecedunn.espeak"))) // owner's choice stays
    }

    @org.junit.Test fun otherLockedEnginesToo() {
        // OS 2.0 / ICC47 ships a different locked engine than Polly: still switched to the free one
        assertEquals("com.reecedunn.espeak", Grants.voiceToUse("com.cerence.tts.engine", setOf("com.reecedunn.espeak")))
        assertEquals("com.reecedunn.espeak", Grants.voiceToUse(null, setOf("com.reecedunn.espeak")))
        assertEquals(null, Grants.voiceToUse("com.cerence.tts.engine", emptySet()))
    }
}
