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

    /** Its start presses Home: never over the camera or another app, never on the road. */
    @Test fun itStartsByItselfOnlyUnderDriftwoodAndNotOnTheRoad() {
        assertTrue(BridgeSetup.mayStartByItself(inFront = true, driving = false, reverse = false, sampleGear = false))
        assertFalse(BridgeSetup.mayStartByItself(inFront = false, driving = false, reverse = false, sampleGear = false))
        assertFalse(BridgeSetup.mayStartByItself(inFront = true, driving = true, reverse = false, sampleGear = false))
        assertFalse(BridgeSetup.mayStartByItself(inFront = true, driving = false, reverse = true, sampleGear = false))
        assertFalse(BridgeSetup.mayStartByItself(inFront = true, driving = false, reverse = false, sampleGear = true))
    }

    @Test fun aCarThatIsNotReadyYetIsTriedAgain() {
        val slept = ArrayList<Long>()
        fun run(wanted: () -> Boolean = { true }, may: () -> Boolean = { true }, up: () -> Boolean = { false }, start: () -> Boolean): Int {
            slept.clear(); return BridgeSetup.tryToStart(wanted, may, up, start) { slept += it }
        }
        assertEquals("at once", 1, run { true }); assertEquals(emptyList<Long>(), slept)
        var n = 0
        assertEquals("the third time", 3, run { ++n == 3 }); assertEquals(listOf(20_000L, 60_000L), slept)
        assertEquals("it gives up", 5, run { false }); assertEquals(BridgeSetup.TRY_PAUSES_MS.drop(1), slept)
        assertEquals("up already", 0, run(up = { true }) { error("not started again") })
        // driving off, or another app in front: it waits, and starts when it may
        var looks = 0
        assertEquals(1, run(may = { ++looks > 4 }) { true }); assertEquals(List(4) { BridgeSetup.LOOK_MS }, slept)
        // the service ended while it waited
        var left = 3
        assertEquals(0, run(wanted = { left-- > 0 }, may = { false }) { error("nobody wants it") })
    }
}
