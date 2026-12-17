package org.oceanlive.nova.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Automatic installs never open Android's install screen over another app; a tap always does. */
class NovaFrontTest {
    private val own = "org.oceanlive.nova"

    @Test fun novaIsInFrontOnlyWhenItReallyShows() {
        assertTrue(NovaFront.isFront(activityResumed = true, overlayShowing = false, front = null, own = own))
        assertTrue(NovaFront.isFront(false, true, own, own))                                  // floating overlay over Nova
        assertTrue(NovaFront.isFront(false, true, NovaFront.CAR_HOME, own))                   // ... or over the car's home
        assertFalse(NovaFront.isFront(false, true, "com.spotify.music", own))                 // another app in front
        assertFalse(NovaFront.isFront(false, true, "com.coastplay", own))
        assertFalse(NovaFront.isFront(false, true, null, own))                                // unknown isn't enough
        assertFalse(NovaFront.isFront(false, false, own, own))                                // Nova in the background
        assertFalse(NovaFront.isFront(false, false, "com.android.chrome", own))
    }

    @Test fun automaticInstallsWaitATapAlwaysOpens() {
        assertFalse(NovaFront.mayOpenInstaller(tapped = false, novaFront = false))            // automatic, other app: wait
        assertTrue(NovaFront.mayOpenInstaller(tapped = false, novaFront = true))              // automatic, Nova in front
        assertTrue(NovaFront.mayOpenInstaller(tapped = true, novaFront = false))              // the owner's tap: at once
        assertTrue(NovaFront.mayOpenInstaller(tapped = true, novaFront = true))
    }

    @Test fun readyCardWaitsForTheTapAndTheTapInstalls() {
        val board = InstallBoard({ 0L }, { _, _ -> })
        board.start("Nova app", InstallKind.NOVA_APP, id = "nova")
        var opened = 0
        val install = { opened++; board.phase("nova", InstallPhase.WaitingForYou) }
        board.ready("nova", install)
        assertEquals(InstallPhase.ReadyToInstall, board.job("nova")!!.phase)
        assertEquals(0, opened)                                                               // nothing opens by itself
        assertEquals("Update ready – tap to install", InstallText.phaseLabel(InstallPhase.ReadyToInstall, InstallKind.NOVA_APP))
        assertEquals(1f, InstallText.fraction(InstallPhase.ReadyToInstall))
        board.ready("nova", install)                                                          // the next tick: same card
        board.retry("nova")                                                                   // the card's Install
        assertEquals(1, opened)
        assertEquals(InstallPhase.WaitingForYou, board.job("nova")!!.phase)
        // a finished card isn't turned back into a ready one
        board.done("nova")
        board.ready("nova", install)
        assertTrue(board.job("nova")!!.phase is InstallPhase.Done)
        // a card that isn't there stays gone
        board.ready("gone", install)
        assertNull(board.job("gone"))
    }

    @Test fun readyCardsGiveWayToParkAndToACheck() {
        assertTrue(parkWaitApplies(InstallPhase.ReadyToInstall))                              // driving: "Waiting for Park"
        assertTrue(mayShowChecking(InstallPhase.ReadyToInstall))
        assertEquals(InstallPhase.ReadyToInstall, InstallText.headline(listOf(
            InstallJob("a", "A", InstallKind.STORE_APP, InstallPhase.Downloading(1, 2), 0, 5),
            InstallJob("nova", "Nova", InstallKind.NOVA_APP, InstallPhase.ReadyToInstall, 0, 1)))!!.phase)
    }
}
