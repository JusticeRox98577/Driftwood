package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.DriveConfirm
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.ProjectionFront.Route
import org.oceanlive.nova.icc.ProjectionFront.Step

class ProjectionFrontTest {
    private val autoKit = "cn.manstep.phonemirrorBox"
    private val nova = "org.oceanlive.nova"

    @Test fun autoKitIsAProjectionAppLikeCoastPlayButCoastPlayKeepsItsOwnPath() {
        assertTrue(ProjectionFront.isProjection(autoKit))
        assertFalse("CoastPlay has its own drive window", ProjectionFront.isProjection("com.coastplay"))
        assertFalse(ProjectionFront.isProjection("com.spotify.music"))
        assertFalse(ProjectionFront.isProjection(null))
        // every gate the launch paths use lets AutoKit through at any speed, and nothing covers it
        assertTrue(Driving.mayOpen(autoKit, null, false, emptyMap()))
        assertTrue(Driving.mayOpen(autoKit, null, false, mapOf(autoKit to org.oceanlive.nova.car.AppKinds.Kind.BROWSER)))
        assertFalse(DriveConfirm.blockedWhileDriving(autoKit, mapOf(autoKit to org.oceanlive.nova.car.AppKinds.Kind.CATEGORY_VIDEO), false))
        assertFalse(DriveConfirm.coverVideo(true, autoKit, overlayShowing = false, reverse = false,
            kinds = mapOf(autoKit to org.oceanlive.nova.car.AppKinds.Kind.BROWSER), updaterAllowed = false))
    }

    @Test fun theCarLeavingParkCountsTheOwnersOwnHomeLaterDoesNot() {
        // gear still P (it lags the window) or P read a moment ago: the car leaving Park
        assertTrue(ProjectionFront.coveredByCar(autoKit, asked = false, parkedNow = true, sinceParkedMs = null, sinceReturnMs = null))
        assertTrue(ProjectionFront.coveredByCar(autoKit, false, false, 2_000, null))
        assertTrue(ProjectionFront.coveredByCar(autoKit, false, false, ProjectionFront.LEFT_PARK_MS, null))
        // long after leaving Park: the owner pressed Home on purpose, AutoKit stays behind
        assertFalse(ProjectionFront.coveredByCar(autoKit, false, false, ProjectionFront.LEFT_PARK_MS + 1, null))
        assertFalse(ProjectionFront.coveredByCar(autoKit, false, false, null, null))
        // opened on purpose, or another app was in front
        assertFalse(ProjectionFront.coveredByCar(autoKit, asked = true, parkedNow = true, sinceParkedMs = 0, sinceReturnMs = null))
        assertFalse(ProjectionFront.coveredByCar("com.spotify.music", false, true, 0, null))
        assertFalse(ProjectionFront.coveredByCar("com.coastplay", false, true, 0, null))
        assertFalse(ProjectionFront.coveredByCar(null, false, true, 0, null))
    }

    @Test fun neverFightsACarThatRefusesTheApp() {
        assertFalse(ProjectionFront.coveredByCar(autoKit, false, false, 1_000, sinceReturnMs = 3_000))
        assertTrue(ProjectionFront.coveredByCar(autoKit, false, false, 1_000, sinceReturnMs = ProjectionFront.MIN_GAP_MS))
    }

    @Test fun stepsReopenOutOfParkWaitInReverseDropInPark() {
        assertEquals(Step.WAIT, ProjectionFront.step(100, parked = false, reverse = false, ownerMoved = false))
        assertEquals(Step.REOPEN, ProjectionFront.step(ProjectionFront.REOPEN_AFTER_MS, false, false, false))
        // gear lag: P still read for a moment, then D
        assertEquals(Step.WAIT, ProjectionFront.step(1_000, parked = true, reverse = false, ownerMoved = false))
        assertEquals(Step.REOPEN, ProjectionFront.step(1_400, parked = false, reverse = false, ownerMoved = false))
        // still P after the settle time: the car didn't leave Park
        assertEquals(Step.DROP, ProjectionFront.step(ProjectionFront.SETTLE_MS, parked = true, reverse = false, ownerMoved = false))
        // backing out: the camera first, then AutoKit in Drive
        assertEquals(Step.WAIT, ProjectionFront.step(20_000, parked = false, reverse = true, ownerMoved = false))
        assertEquals(Step.REOPEN, ProjectionFront.step(25_000, parked = false, reverse = false, ownerMoved = false))
        // R then back into P: stays behind
        assertEquals(Step.DROP, ProjectionFront.step(25_000, parked = true, reverse = false, ownerMoved = false))
        // the owner moved on, or far too long
        assertEquals(Step.DROP, ProjectionFront.step(800, false, false, ownerMoved = true))
        assertEquals(Step.DROP, ProjectionFront.step(ProjectionFront.GIVE_UP_MS, false, true, false))
    }

    @Test fun ownerMovedOnlyForAnotherAppOrSomethingAskedFor() {
        assertFalse(ProjectionFront.ownerMoved(nova, autoKit, nova, asked = false))            // Driftwood's home came up
        assertFalse(ProjectionFront.ownerMoved(BackButtonService.FISKER, autoKit, nova, false)) // Fisker's home
        assertFalse(ProjectionFront.ownerMoved("com.android.camera2", autoKit, nova, false))    // the car's own screens
        assertFalse(ProjectionFront.ownerMoved(autoKit, autoKit, nova, false))
        assertFalse(ProjectionFront.ownerMoved(null, autoKit, nova, false))
        assertTrue(ProjectionFront.ownerMoved("com.spotify.music", autoKit, nova, false))
        assertTrue(ProjectionFront.ownerMoved(nova, autoKit, nova, asked = true))
    }

    @Test fun keyWindowOnlyOverAProjectionApp() {
        assertTrue(ProjectionFront.keysWanted(true, true, autoKit, overlayShowing = false, reverse = false, aside = false))
        assertFalse("setting off", ProjectionFront.keysWanted(false, true, autoKit, false, false, false))
        assertFalse("car buttons off", ProjectionFront.keysWanted(true, false, autoKit, false, false, false))
        assertFalse("Driftwood's window has the keys", ProjectionFront.keysWanted(true, true, autoKit, true, false, false))
        assertFalse("Reverse", ProjectionFront.keysWanted(true, true, autoKit, false, true, false))
        assertFalse("stepping aside for Back", ProjectionFront.keysWanted(true, true, autoKit, false, false, true))
        assertFalse(ProjectionFront.keysWanted(true, true, "com.spotify.music", false, false, false))
        assertFalse(ProjectionFront.keysWanted(true, true, "com.coastplay", false, false, false))
        assertFalse(ProjectionFront.keysWanted(true, true, nova, false, false, false))
    }

    @Test fun keysOverAutoKitGoWhereTheyBelong() {
        assertEquals(Route.DRIFTWOOD, ProjectionFront.route(true, CarKeys.VOLUME_UP))
        assertEquals(Route.DRIFTWOOD, ProjectionFront.route(true, CarKeys.MEDIA_NEXT))   // remapped by the owner
        assertEquals(Route.MEDIA, ProjectionFront.route(false, CarKeys.MEDIA_NEXT))      // CarPlay's next track
        assertEquals(Route.MEDIA, ProjectionFront.route(false, CarKeys.MEDIA_PLAY_PAUSE))
        assertEquals(Route.BACK, ProjectionFront.route(false, ProjectionFront.KEYCODE_BACK))
        assertEquals(Route.DROP, ProjectionFront.route(false, CarKeys.RIGHT_WHEEL_PRESS))
    }

    @Test fun defaultsSendMediaKeysOnAndTakeVolume() {
        val cfg = CarKeys.Config()
        // a media key doing its own thing is not taken: it goes on to CarPlay through the media session
        assertEquals(CarKeys.Decision.PASS, CarKeys.decide(CarKeys.MEDIA_NEXT, cfg, mediaToInApp = false))
        assertEquals(Route.MEDIA, ProjectionFront.route(false, CarKeys.MEDIA_NEXT))
        // the volume roller is Driftwood's
        assertEquals(CarKeys.Decision.CONSUME, CarKeys.decide(CarKeys.VOLUME_UP, cfg, false))
    }

    @Test fun quickStripNeverOverAutoKit() {
        val coast = ProjectionFront.isProjection(autoKit)
        assertFalse(QuickStrip.wanted(true, true, false, false, false, false, coast = coast))
    }
}
