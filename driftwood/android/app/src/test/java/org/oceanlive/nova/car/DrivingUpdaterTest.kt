package org.oceanlive.nova.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.Gear

class DrivingUpdaterTest {
    private val moving: org.oceanlive.nova.link.Vehicle? = null   // no car data counts as not parked

    @Test fun updaterGreyedWhileDrivingByDefault() {
        assertFalse(Driving.mayOpen(Driving.FISKER_UPDATER, moving, updaterAllowed = false))
    }

    @Test fun updaterOpensWhileDrivingWhenTheOwnerAllowsIt() {
        assertTrue(Driving.mayOpen(Driving.FISKER_UPDATER, moving, updaterAllowed = true))
    }

    @Test fun theSettingOpensOnlyTheUpdaterNotOtherApps() {
        assertFalse(Driving.mayOpen("com.netflix.mediaclient", moving, updaterAllowed = true))
        assertFalse(Driving.mayOpen("com.fisker.fiskerotainstallerX", moving, updaterAllowed = true))
        assertFalse(Driving.mayOpen("com.fisker.other", moving, updaterAllowed = true))
    }

    /** Every window over the camera asks [Driving.reversing], which also knows the real Reverse behind the Demo car. */
    @Test fun windowsAskOnePlaceForReverse() {
        val r = org.oceanlive.nova.link.Vehicle(Gear.R, 200, true)
        assertTrue(Driving.reversing(r))
        for (g in listOf(Gear.P, Gear.N, Gear.D, Gear.UNKNOWN)) assertFalse(Driving.reversing(r.copy(gear = g)))
        assertFalse(Driving.reversing(null))
        val src = java.io.File("src/main/java/org/oceanlive/nova")
        for (f in listOf("icc/BackButtonService.kt", "icc/CoastPlaySwap.kt", "icc/QuickStrip.kt", "icc/MiniRadarOverlay.kt",
                "ui/VoiceOverlay.kt", "voice/VoiceActions.kt", "nav/NavHandoff.kt", "icc/StartWithCar.kt", "icc/UpdatedReceiver.kt",
                "copilot/CopilotCarAndroid.kt", "icc/Grants.kt")) {
            val c = src.resolve(f).readText()
            assertTrue(f, "Driving.reversing(" in c)
            assertFalse(f, Regex("""\bGear\.R\b""").containsMatchIn(c))
        }
    }

    @Test fun theDemoCarsParkIsNoPark() {
        val p = org.oceanlive.nova.link.Vehicle(org.oceanlive.nova.link.Gear.P, 0, true)
        assertTrue(Driving.parked(p, sampleGear = false))
        assertFalse(Driving.parked(p, sampleGear = true))
        assertFalse(Driving.parked(null, sampleGear = false))
    }

    @Test fun aRefusalSaysWhenTheGearIsTheReason() {
        fun v(g: Gear) = org.oceanlive.nova.link.Vehicle(g, 0, true)
        for (none in listOf(null, v(Gear.UNKNOWN))) {                       // an AI box or an adapter alone; a gear not read
            assertFalse(Driving.mayOpen("com.netflix.mediaclient", none, updaterAllowed = false, kinds = emptyMap()))
            assertEquals("${Driving.PARK_ONLY}. ${Driving.NO_GEAR}", Driving.parkOnly(none))
        }
        assertEquals("${Driving.PARK_ONLY}.", Driving.parkOnly(v(Gear.D)))
        assertTrue(Driving.mayOpen("com.netflix.mediaclient", v(Gear.P), updaterAllowed = false, kinds = emptyMap()))
    }

    @Test fun drivingAppsStillOpen() {
        assertTrue(Driving.mayOpen("com.spotify.music", moving, updaterAllowed = false))
    }
}
