package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.FiskerCameraTap.Box
import org.oceanlive.nova.icc.FiskerCameraTap.Step
import org.oceanlive.nova.icc.FiskerCameraTap.Target

/** The Surround view and 3D view shortcuts: where the tap lands, when it happens, and what keeps it from happening. */
class FiskerCameraTapTest {
    @Test fun theOceansScreenUsesTheSpotsAsMeasured() {
        assertEquals(1018 to 447, FiskerCameraTap.spot(Target.SURROUND, 1080, 1920))
        assertEquals(1018 to 525, FiskerCameraTap.spot(Target.VIEW_3D, 1080, 1920))
    }

    @Test fun theSameShapeScales() {
        assertEquals(679 to 298, FiskerCameraTap.spot(Target.SURROUND, 720, 1280))
        assertEquals(679 to 350, FiskerCameraTap.spot(Target.VIEW_3D, 720, 1280))
        assertEquals(1357 to 700, FiskerCameraTap.spot(Target.VIEW_3D, 1440, 2560))
    }

    @Test fun otherShapesAndSidewaysAreRefused() {
        assertNull(FiskerCameraTap.spot(Target.SURROUND, 1920, 1080))     // turned sideways
        assertNull(FiskerCameraTap.spot(Target.SURROUND, 1080, 2400))     // a taller phone
        assertNull(FiskerCameraTap.spot(Target.SURROUND, 1200, 1920))
        assertNull(FiskerCameraTap.spot(Target.SURROUND, 0, 0))
        assertNull(FiskerCameraTap.spot(Target.SURROUND, 1080, 1080))
        assertEquals("Fisker's surround view button isn't known on this screen", FiskerCameraTap.refusal(1920, 1080, Target.SURROUND))
        assertNull(FiskerCameraTap.refusal(1080, 1920, Target.VIEW_3D))
    }

    @Test fun parkFirstThenTimeThenASettledClearScreen() {
        // leaving Park stops it whatever else is true
        assertEquals(Step.STOP_NOT_PARKED, FiskerCameraTap.step(parked = false, frontLooks = 5, clear = true, timedOut = false))
        assertEquals(Step.STOP_NOT_PARKED, FiskerCameraTap.step(parked = false, frontLooks = 0, clear = false, timedOut = true))
        assertEquals(Step.GIVE_UP, FiskerCameraTap.step(parked = true, frontLooks = 5, clear = true, timedOut = true))
        // Fisker's app must have been in front for a few looks in a row
        assertEquals(Step.WAIT, FiskerCameraTap.step(parked = true, frontLooks = 0, clear = false, timedOut = false))
        assertEquals(Step.WAIT, FiskerCameraTap.step(parked = true, frontLooks = FiskerCameraTap.FRONT_LOOKS - 1, clear = true, timedOut = false))
        // and the spot clear
        assertEquals(Step.WAIT, FiskerCameraTap.step(parked = true, frontLooks = FiskerCameraTap.FRONT_LOOKS, clear = false, timedOut = false))
        assertEquals(Step.TAP, FiskerCameraTap.step(parked = true, frontLooks = FiskerCameraTap.FRONT_LOOKS, clear = true, timedOut = false))
    }

    @Test fun fiskersOwnButtonsOrTextAtTheSpotKeepItFromTapping() {
        val area = 1080L * 1920
        val full = Box(0, 0, 1080, 1920, interactive = true)           // the window's container: doesn't count
        val menuItem = Box(600, 400, 1080, 480, interactive = true)     // a settings row over the spot
        val label = Box(600, 400, 1080, 480, interactive = false)       // a plain view there: no button, no text
        val elsewhere = Box(0, 600, 140, 700, interactive = true)       // Fisker's left menu
        assertFalse(FiskerCameraTap.spotTaken(1018, 447, area, listOf(full, label, elsewhere)))
        assertTrue(FiskerCameraTap.spotTaken(1018, 447, area, listOf(full, menuItem)))
        assertFalse(FiskerCameraTap.spotTaken(1018, 525, area, listOf(full, menuItem)))
    }

    @Test fun anotherWindowOverTheSpotKeepsItFromTapping() {
        assertTrue(FiskerCameraTap.covered(1018, 447, listOf(Box(0, 0, 1080, 1920))))
        assertFalse(FiskerCameraTap.covered(1018, 447, listOf(Box(0, 1700, 1080, 1920))))
        assertFalse(FiskerCameraTap.covered(1018, 447, emptyList()))
    }

    @Test fun onlyDriftwoodsFloatingButtonsAreLeftOut() {
        val mic = Box(1013, 473, 1077, 537)
        assertTrue(FiskerCameraTap.isMine(Box(1013, 473, 1077, 537), listOf(mic)))
        assertTrue(FiskerCameraTap.isMine(Box(1011, 475, 1079, 535), listOf(mic)))
        // a full-screen overlay (voice panel, quick settings) is not one of them
        assertFalse(FiskerCameraTap.isMine(Box(0, 0, 1080, 1920), listOf(mic)))
        assertFalse(FiskerCameraTap.isMine(mic, emptyList()))
    }

    @Test fun onlyFiskersHomeScreenCounts() {
        assertTrue(FiskerCameraTap.isHomeClass("com.tomtom.ivi.fisker.product.fiskerapp.FiskerActivity"))
        assertFalse(FiskerCameraTap.isHomeClass("com.tomtom.ivi.fisker.product.fiskerapp.SafetyLockBlockingActivity"))
        assertFalse(FiskerCameraTap.isHomeClass("android.app.Dialog"))
        assertFalse(FiskerCameraTap.isHomeClass("com.tomtom.ivi.fisker.product.fiskerapp.settings.SettingsActivity"))
        assertFalse(FiskerCameraTap.isHomeClass(null))
    }

    @Test fun floatingButtonsOverTheSpot() {
        // the mic button (64 px at 1013,473) is over the 3D view button, not the surround view one
        assertTrue(FiskerCameraTap.covers(1013, 473, 64, 64, 1018, 525, 24))
        assertFalse(FiskerCameraTap.covers(1013, 540, 64, 64, 1018, 447, 24))
        // the margin counts
        assertTrue(FiskerCameraTap.covers(1013, 540, 64, 64, 1018, 520, 24))
        assertFalse(FiskerCameraTap.covers(1013, 540, 64, 64, 1018, 515, 24))
    }
}
