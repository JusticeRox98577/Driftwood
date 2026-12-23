package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeSetupTest {
    @Test fun parsesTheServersUpdateReply() {
        val info = BridgeSetup.parse(
            """{"update":{"id":7,"target":"app-bridge","version":2,"label":"x","size":945342,
               "sha256":"a206e4e15134cb62d102d6b002ad8865c38c5467981e4dfbfcb43090399ac253","url":"/api/updates/file/7"}}""")
        assertEquals("/api/updates/file/7", info?.url)
        assertEquals(2, info?.version)
        assertEquals(945342L, info?.size)
        assertEquals("a206e4e15134cb62d102d6b002ad8865c38c5467981e4dfbfcb43090399ac253", info?.sha256)
    }

    @Test fun noUpdateMeansNoDownload() {
        assertNull(BridgeSetup.parse("""{"update":null}"""))
        assertNull(BridgeSetup.parse("{}"))
        assertNull(BridgeSetup.parse(""))
        assertNull(BridgeSetup.parse(null))
        assertNull(BridgeSetup.parse("not json"))
        // an entry with no download address is no use
        assertNull(BridgeSetup.parse("""{"update":{"version":1,"url":""}}"""))
    }

    @Test fun onlyANewerBridgeIsAnUpdate() {
        fun info(v: Int) = BridgeSetup.Info("/api/updates/file/9", "ab".repeat(32), v, 0)
        assertFalse(BridgeSetup.isNewer(null, 1))
        assertFalse(BridgeSetup.isNewer(info(1), 1))    // same version
        assertFalse(BridgeSetup.isNewer(info(1), 2))    // the car already has a newer one
        assertTrue(BridgeSetup.isNewer(info(2), 1))     // newer on the server
        assertTrue(BridgeSetup.isNewer(info(1), 0))     // 0 = not installed
    }

    @Test fun theDownloadAddressIsMadeAbsolute() {
        assertEquals("${BridgeSetup.BASE}/api/updates/file/7",
            BridgeSetup.fullUrl(BridgeSetup.Info("/api/updates/file/7", "", 1, 0)))
        // an absolute URL is left as it is
        assertEquals("https://cdn.example.com/b.apk",
            BridgeSetup.fullUrl(BridgeSetup.Info("https://cdn.example.com/b.apk", "", 1, 0)))
    }

    @Test fun startingWithDriftwoodStopsAtTheFirstAnswerAndGivesUpAfterTheLastTry() {
        var starts = 0; var pauses = 0
        assertTrue(BridgeSetup.startWithRetries(3, { true }, { ++starts == 2 }, { pauses++ }))
        assertEquals(2, starts); assertEquals(1, pauses)
        starts = 0; pauses = 0
        assertFalse(BridgeSetup.startWithRetries(3, { true }, { starts++; false }, { pauses++ }))
        assertEquals(3, starts); assertEquals(2, pauses)
        starts = 0
        assertFalse(BridgeSetup.startWithRetries(3, { false }, { starts++; true }, {}))
        assertEquals(0, starts)
    }
}
