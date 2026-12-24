package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.update.InstallBoard
import org.oceanlive.nova.update.InstallKind
import org.oceanlive.nova.update.InstallPhase

/** A Store row's button and words: on the Store tab they are all there is of the install (the floating card isn't shown). */
class StoreRowTest {
    private val board = InstallBoard({ 0L }, { _, _ -> })
    private fun action(have: Long? = null, version: Long = 5) = storeAction(board.job("store:a.b"), have, version)

    @Test fun withoutAnInstallItFollowsWhatIsThere() {
        assertEquals(StoreAction.INSTALL, action(have = null))
        assertEquals(StoreAction.UPDATE, action(have = 4))
        assertEquals(StoreAction.OPEN, action(have = 5))
        assertEquals(StoreAction.OPEN, action(have = 6))
    }

    @Test fun whileItInstallsOnlyWhatStillHelpsCanBeTapped() {
        var again = 0
        val job = board.start("App", InstallKind.STORE_APP, id = "store:a.b", cancel = {}, retry = { again++ })
        assertEquals(StoreAction.CANCEL, action())
        job.downloading(1, 10); assertEquals(StoreAction.CANCEL, action())
        job.verifying(); assertEquals(StoreAction.INSTALLING, action()); assertFalse(action().enabled)
        job.waitingForPark("In Park"); assertEquals(StoreAction.INSTALLING, action())
        job.waitingForYou(); assertEquals(StoreAction.WAITING, action(have = 4)); assertFalse(action().enabled)
        job.fail("declined"); assertEquals(StoreAction.RETRY, action(have = 4)); assertTrue(action().enabled)
    }

    /** The car left Park while Android read the app: back in Park the row's button opens the screen that is held. */
    @Test fun aHeldInstallScreenCanBeOpenedFromTheRow() {
        val job = board.start("App", InstallKind.STORE_APP, id = "store:a.b", phase = InstallPhase.Installing)
        var opened = 0
        job.detail("Android's install screen opens in Park")
        board.ready("store:a.b") { opened++ }
        for (have in listOf(null, 4L)) { assertEquals(StoreAction.OPEN_INSTALLER, action(have)); assertTrue(action(have).enabled) }
        assertEquals("Ready – tap to install · Android's install screen opens in Park", storeProgressText(board.job("store:a.b")!!))
        board.retry("store:a.b")                                        // the row's tap
        assertEquals(1, opened)
        assertEquals("the second tap finds nothing to do", StoreAction.INSTALLING, action())
        // the button does that tap, and not the download again
        val row = java.io.File("src/main/java/org/oceanlive/nova/ui/StoreScreen.kt").readText()
        assertTrue("StoreAction.RETRY, StoreAction.OPEN_INSTALLER -> InstallCenter.retry(Store.jobId(r.pkg))" in row)
        assertTrue("== StoreAction.OPEN_INSTALLER) { InstallCenter.retry(id); return }" in row.substringAfter("fun install(r: Row) {").substringBefore("thread("))
    }

    @Test fun theBarsWordsStayAsTheyWere() {
        val job = board.start("App", InstallKind.STORE_APP, id = "store:a.b", detail = "Version 5")
        assertEquals("Waiting to start", storeProgressText(board.job("store:a.b")!!))
        job.downloading(5_000_000, 10_000_000)
        assertEquals("Downloading · 50% · 5.0 of 10.0 MB", storeProgressText(board.job("store:a.b")!!))
    }
}
