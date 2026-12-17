package org.oceanlive.novaswitch.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FlowTest {
    private val testNova = Facts(novaPresent = true, novaPublic = false, novaSystem = false, canInstall = true, novaTest = true)
    private val noNova = testNova.copy(novaPresent = false, novaTest = false)
    private val publicNova = testNova.copy(novaPublic = true, novaTest = false)

    @Test fun happyPath() {
        var s = Step.NEW
        assertEquals(Action.WAIT_FOR_NOVA, Flow.next(s, testNova))
        s = Flow.onHandedOver(s); assertEquals(Step.READY, s)
        assertEquals(Action.REMOVE_TEST, Flow.next(s, testNova))
        s = Flow.onRemoveRequested(s); assertEquals(Step.REMOVING_TEST, s)
        s = Flow.reconcile(s, noNova); assertEquals(Step.TEST_REMOVED, s)
        assertEquals(Action.INSTALL_PUBLIC, Flow.next(s, noNova))
        s = Flow.onInstallStarted(s); assertEquals(Step.INSTALLING, s)
        s = Flow.reconcile(s, publicNova); assertEquals(Step.INSTALLED, s)
        assertTrue(Flow.canServe(s))
        assertEquals(Action.OPEN_NOVA, Flow.next(s, publicNova))
        s = Flow.onServed(s); assertEquals(Step.HANDED_OVER, s)
        assertFalse(Flow.canServe(s))
        assertEquals(Action.FINISH, Flow.next(s, publicNova))
        assertEquals(Step.DONE, Flow.onFinish(s))
    }

    @Test fun cancelledUninstallGoesBackToReady() {
        // only Android's answer says "cancelled"; seeing test Nova still there (the dialog is still up) doesn't
        assertEquals(Step.READY, Flow.onRemoveCancelled(Step.REMOVING_TEST))
        assertEquals(Step.TEST_REMOVED, Flow.onRemoveCancelled(Step.TEST_REMOVED))
    }

    @Test fun removingStaysWhileTheDialogIsUp() {
        // the screen re-renders behind Android's uninstall dialog, with test Nova still installed: stays REMOVING_TEST
        var s = Flow.onRemoveRequested(Step.READY)
        s = Flow.reconcile(s, testNova); assertEquals(Step.REMOVING_TEST, s)
        assertEquals(Action.REMOVE_TEST, Flow.next(s, testNova))   // the button stays, for the Settings-page fallback
        assertTrue(Flow.watch(s))                                   // the gap watch already runs
        // then the person taps OK: gone
        s = Flow.reconcile(s, noNova); assertEquals(Step.TEST_REMOVED, s)
        assertEquals(Action.INSTALL_PUBLIC, Flow.next(s, noNova))
    }

    @Test fun cancelledInstallCanBeRetried() {
        assertEquals(Step.TEST_REMOVED, Flow.onInstallFailed(Step.INSTALLING))
        assertEquals(Step.INSTALLING, Flow.reconcile(Step.INSTALLING, noNova))
        assertEquals(Action.INSTALL_PUBLIC, Flow.next(Step.INSTALLING, noNova))
    }

    @Test fun killedMidWayResumesFromWhatIsInstalled() {
        // killed after the uninstall dialog was opened, Nova removed meanwhile
        assertEquals(Step.TEST_REMOVED, Flow.reconcile(Step.REMOVING_TEST, noNova))
        // killed while Android's install screen was up, the install went through
        assertEquals(Step.INSTALLED, Flow.reconcile(Step.INSTALLING, publicNova))
        // public Nova removed again later: the kept APK can be installed again
        assertEquals(Step.TEST_REMOVED, Flow.reconcile(Step.INSTALLED, noNova))
    }

    @Test fun handoverOnlyBeforeAnythingWasRemoved() {
        assertTrue(Flow.acceptsHandover(Step.NEW))
        assertTrue(Flow.acceptsHandover(Step.READY))
        for (s in listOf(Step.REMOVING_TEST, Step.TEST_REMOVED, Step.INSTALLING, Step.INSTALLED, Step.HANDED_OVER, Step.DONE)) {
            assertFalse(s.name, Flow.acceptsHandover(s))
            assertEquals(s, Flow.onHandedOver(s))
        }
    }

    @Test fun stepsDontSkip() {
        assertEquals(Step.NEW, Flow.onRemoveRequested(Step.NEW))
        assertEquals(Step.READY, Flow.onInstallStarted(Step.READY))
        assertEquals(Step.TEST_REMOVED, Flow.onServed(Step.TEST_REMOVED))
        assertEquals(Step.HANDED_OVER, Flow.onServed(Step.HANDED_OVER))
    }

    @Test fun asksForInstallPermissionBeforeRemovingNova() {
        val noPerm = testNova.copy(canInstall = false)
        assertEquals(Action.ALLOW_INSTALLS, Flow.next(Step.READY, noPerm))
        // in the gap there is no Nova Back button: a different screen, and the gap watch brings the switch back
        assertEquals(Action.ALLOW_INSTALLS_IN_GAP, Flow.next(Step.TEST_REMOVED, noNova.copy(canInstall = false)))
        assertEquals(Action.ALLOW_INSTALLS_IN_GAP, Flow.next(Step.INSTALLING, noNova.copy(canInstall = false)))
    }

    @Test fun refusesAnUnpinnedNova() {
        val fork = testNova.copy(novaTest = false)     // not Ocean Live's, not signed with a pinned test certificate
        assertEquals(Action.BLOCKED_OTHER, Flow.next(Step.READY, fork))
        assertFalse(Flow.homeOn(Step.READY, fork))
    }

    @Test fun refusesSystemNova() =
        assertEquals(Action.BLOCKED_SYSTEM, Flow.next(Step.READY, testNova.copy(novaSystem = true)))

    @Test fun refusesAnotherNovaInTheGap() {
        val other = testNova   // present, not public: not ours to remove again
        assertEquals(Step.TEST_REMOVED, Flow.reconcile(Step.TEST_REMOVED, other))
        assertEquals(Action.BLOCKED_OTHER, Flow.next(Step.TEST_REMOVED, other))
    }

    @Test fun publicAlreadyThere() = assertEquals(Step.INSTALLED, Flow.reconcile(Step.READY, publicNova))

    @Test fun bootReopensInTheGapAndUntilPublicNovaStarted() {
        assertTrue(Flow.reopenAtBoot(Step.TEST_REMOVED))
        assertTrue(Flow.reopenAtBoot(Step.INSTALLING))
        // installed but never opened: still in Android's stopped state, so it is opened at the next start
        assertTrue(Flow.reopenAtBoot(Step.INSTALLED))
        for (s in listOf(Step.NEW, Step.READY, Step.REMOVING_TEST, Step.HANDED_OVER, Step.DONE)) assertFalse(Flow.reopenAtBoot(s))
    }

    @Test fun homeEntryOnlyFromHandOverUntilPublicNova() {
        assertTrue(Flow.homeOn(Step.READY, testNova))
        assertTrue(Flow.homeOn(Step.REMOVING_TEST, testNova))
        assertTrue(Flow.homeOn(Step.TEST_REMOVED, noNova))
        assertTrue(Flow.homeOn(Step.INSTALLING, noNova))
        for (s in listOf(Step.NEW, Step.INSTALLED, Step.HANDED_OVER, Step.DONE)) assertFalse(s.name, Flow.homeOn(s, publicNova))
        assertFalse(Flow.homeOn(Step.READY, testNova.copy(novaSystem = true)))
    }

    @Test fun gapWatch() {
        assertTrue(Flow.watch(Step.REMOVING_TEST)); assertTrue(Flow.watch(Step.TEST_REMOVED)); assertTrue(Flow.watch(Step.INSTALLING))
        for (s in listOf(Step.NEW, Step.READY, Step.INSTALLED, Step.HANDED_OVER, Step.DONE)) assertFalse(s.name, Flow.watch(s))
    }

    @Test fun parse() {
        assertEquals(Step.INSTALLING, Flow.parse("INSTALLING"))
        assertEquals(Step.NEW, Flow.parse(null))
        assertEquals(Step.NEW, Flow.parse("garbage"))
    }
}
