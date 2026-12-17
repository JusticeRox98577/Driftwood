package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class DraftTest {
    @Test fun aKeySavedElsewhereWinsOverAnOldDraft() {
        assertEquals("new-typing", Draft.shown("new-typing", "key1", "key1"))   // still typing over the same saved key
        assertEquals("key2", Draft.shown("old-draft", "key1", "key2"))          // saved in the real Nova since: not written back
        assertEquals("key1", Draft.shown("", null, "key1"))                      // first read
    }
}
