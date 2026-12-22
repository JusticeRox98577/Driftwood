package org.oceanlive.nova.car

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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

    @Test fun theDemoCarsParkIsNoPark() {
        val p = org.oceanlive.nova.link.Vehicle(org.oceanlive.nova.link.Gear.P, 0, true)
        assertTrue(Driving.parked(p, sampleGear = false))
        assertFalse(Driving.parked(p, sampleGear = true))
        assertFalse(Driving.parked(null, sampleGear = false))
    }

    @Test fun drivingAppsStillOpen() {
        assertTrue(Driving.mayOpen("com.spotify.music", moving, updaterAllowed = false))
    }
}
