package org.oceanlive.nova.icc

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeRecoveryTest {
    private val fisker = BackButtonService.FISKER

    @Test fun claimsHomeOnFirstOpenBeforeTheChooser() {
        // fresh install: no home set yet (Android's chooser) or Fisker's: Driftwood takes it at once
        assertTrue(HomeRecovery.claim(tourDone = false, isHome = false, adb = true, ownerChoseFisker = false, currentHome = "android"))
        assertTrue(HomeRecovery.claim(false, false, true, false, null))
        // the stuck owner: picked Fisker + Always in the chooser
        assertTrue(HomeRecovery.claim(false, false, true, false, fisker))
    }

    @Test fun claimLeavesTheHomeAloneOtherwise() {
        assertFalse(HomeRecovery.claim(tourDone = true, isHome = false, adb = true, ownerChoseFisker = false, currentHome = fisker))
        assertFalse(HomeRecovery.claim(false, isHome = true, adb = true, ownerChoseFisker = false, currentHome = "org.oceanlive.nova"))
        assertFalse(HomeRecovery.claim(false, false, adb = false, ownerChoseFisker = false, currentHome = fisker))
        assertFalse(HomeRecovery.claim(false, false, true, ownerChoseFisker = true, currentHome = fisker))
        // another launcher, or Driftwood Switch during a move: never taken over
        assertFalse(HomeRecovery.claim(false, false, true, false, "com.example.launcher"))
        assertFalse(HomeRecovery.claim(false, false, true, false, "org.oceanlive.novaswitch"))
    }

    @Test fun bringsAStuckOwnerBackOnceInPark() {
        assertTrue(HomeRecovery.decide(tourDone = false, isHome = false, parked = true, alreadyThisStart = false, ownerChoseFisker = false, currentHome = fisker))
    }

    @Test fun neverWhileDrivingOrGearUnknown() {
        // parked is false both while driving and when the gear can't be read
        assertFalse(HomeRecovery.decide(tourDone = false, isHome = false, parked = false, alreadyThisStart = false, ownerChoseFisker = false, currentHome = fisker))
    }

    @Test fun atMostOncePerCarStart() {
        assertFalse(HomeRecovery.decide(tourDone = false, isHome = false, parked = true, alreadyThisStart = true, ownerChoseFisker = false, currentHome = fisker))
    }

    @Test fun nothingOnceTheTourIsDoneOrDriftwoodIsHome() {
        assertFalse(HomeRecovery.decide(tourDone = true, isHome = false, parked = true, alreadyThisStart = false, ownerChoseFisker = false, currentHome = fisker))
        assertFalse(HomeRecovery.decide(tourDone = false, isHome = true, parked = true, alreadyThisStart = false, ownerChoseFisker = false, currentHome = fisker))
    }

    @Test fun respectsTheOwnersChoiceOfFiskersHome() {
        assertFalse(HomeRecovery.decide(tourDone = false, isHome = false, parked = true, alreadyThisStart = false, ownerChoseFisker = true, currentHome = fisker))
        assertFalse(HomeRecovery.decide(tourDone = true, isHome = false, parked = true, alreadyThisStart = false, ownerChoseFisker = true, currentHome = fisker))
    }

    @Test fun neverComesUpOverAnotherLauncher() {
        // the same rule as claim(): Fisker's home or Android's chooser only
        assertTrue(HomeRecovery.decide(false, false, parked = true, alreadyThisStart = false, ownerChoseFisker = false, currentHome = null))
        assertTrue(HomeRecovery.decide(false, false, parked = true, alreadyThisStart = false, ownerChoseFisker = false, currentHome = "android"))
        assertFalse(HomeRecovery.decide(false, false, parked = true, alreadyThisStart = false, ownerChoseFisker = false, currentHome = "com.example.launcher"))
        assertFalse(HomeRecovery.decide(false, false, parked = true, alreadyThisStart = false, ownerChoseFisker = false, currentHome = "org.oceanlive.novaswitch"))
    }

    @Test fun neverComesUpOverCoastPlay() {
        // CarPlay or Android Auto in front at car start: Driftwood stays behind it
        for (coast in CoastPlaySwap.PACKAGES)
            assertFalse(HomeRecovery.decide(false, false, parked = true, alreadyThisStart = false, ownerChoseFisker = false,
                currentHome = fisker, frontPkg = coast))
        // CoastPlay chosen or showing its drive window (the front app not known yet)
        assertFalse(HomeRecovery.decide(false, false, parked = true, alreadyThisStart = false, ownerChoseFisker = false,
            currentHome = fisker, frontPkg = null, coastActive = true))
        // Fisker's home in front, or nothing known yet: the stuck owner still gets back in
        assertTrue(HomeRecovery.decide(false, false, parked = true, alreadyThisStart = false, ownerChoseFisker = false,
            currentHome = fisker, frontPkg = fisker))
        assertTrue(HomeRecovery.decide(false, false, parked = true, alreadyThisStart = false, ownerChoseFisker = false,
            currentHome = fisker, frontPkg = null))
    }
}
