package org.oceanlive.nova.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.AppInstaller
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle

class InstallWayTest {
    @Test fun aRealParkOpensAndroidsInstallScreen() {
        assertEquals(AppInstallStep.PROMPT, appInstallWay(Gear.P))
    }

    @Test fun anUnknownGearOpensTheScreenWhenStanding() {
        // this ICC may never read P: a missing reading is never waited on
        assertEquals(AppInstallStep.PROMPT, appInstallWay(null))
        assertEquals(AppInstallStep.PROMPT, appInstallWay(Gear.UNKNOWN))
        assertEquals(AppInstallStep.PROMPT, appInstallWay(Gear.UNKNOWN, speedCentiKmh = 0))
        assertEquals(AppInstallStep.PROMPT, appInstallWay(null, speedCentiKmh = null))
        assertEquals(AppInstallStep.PROMPT, appInstallWay(Gear.P, speedCentiKmh = 0))
        assertEquals(listOf("PROMPT", "WAIT_PARK"), AppInstallStep.values().map { it.name })   // no WAIT_GEAR any more
    }

    @Test fun drivingAlwaysWaitsForPark() {
        // never a quiet install while driving: the update waits for Park and Android's Install screen
        for (g in listOf(Gear.D, Gear.R, Gear.N)) assertEquals("$g", AppInstallStep.WAIT_PARK, appInstallWay(g))
        for (g in listOf(Gear.D, Gear.R, Gear.N)) assertEquals("$g", AppInstallStep.WAIT_PARK, appInstallWay(g, speedCentiKmh = 0))
        assertFalse(AppInstallStep.values().any { it.name == "SILENT" })
    }

    @Test fun aSpeedAboveZeroWaitsForPark() {
        assertEquals(AppInstallStep.WAIT_PARK, appInstallWay(Gear.UNKNOWN, speedCentiKmh = 1))
        assertEquals(AppInstallStep.WAIT_PARK, appInstallWay(null, speedCentiKmh = 5_000))
        assertEquals(AppInstallStep.WAIT_PARK, appInstallWay(Gear.P, speedCentiKmh = 300))
    }

    @Test fun anAskedInstallOpensTheScreen() {
        // a Park misread as D (raw car values): the owner's tap still gets Android's screen, in any gear
        for (g in listOf(null, Gear.UNKNOWN, Gear.P, Gear.D, Gear.R, Gear.N)) {
            assertEquals("$g", AppInstallStep.PROMPT, appInstallWay(g, asked = true))
            assertEquals("$g moving", AppInstallStep.PROMPT, appInstallWay(g, asked = true, speedCentiKmh = 2_000))
        }
    }

    @Test fun knownDriving() {
        assertFalse(Driving.knownDriving(null, null))
        assertFalse(Driving.knownDriving(Gear.UNKNOWN, 0))
        assertFalse(Driving.knownDriving(Gear.P, null))
        assertTrue(Driving.knownDriving(Gear.D, null))
        assertTrue(Driving.knownDriving(Gear.UNKNOWN, 1))
        assertFalse(Driving.knownDriving(null as Vehicle?))
        assertFalse(Driving.knownDriving(Vehicle(Gear.UNKNOWN, 0, true)))
        assertTrue(Driving.knownDriving(Vehicle(Gear.N, 0, true)))
    }

    @Test fun cardsAndPartsMapBack() {
        assertEquals("app", targetOfJob("nova"))
        assertEquals("supervisor", targetOfJob("firmware:supervisor"))
        assertEquals("android", targetOfJob("android"))
        assertEquals(installJobFor("nrf-light").id, installJobFor(targetOfJob(installJobFor("nrf-light").id)).id)
        assertTrue(stalePart("app.apk.part", 11 * 60_000L))
        assertFalse(stalePart("app.apk.part", 30_000L))                        // the other Updater may be writing it
        assertFalse(stalePart("app.apk", 99 * 60_000L))
    }

    @Test fun theCardSaysWhatHappensNext() {
        assertEquals("Driftwood updates when the car is in Park: tap Install on Android's screen then",
            waitParkReason(AppInstallStep.WAIT_PARK))
    }

    @Test fun otherAppsOpenTheInstallScreenUnlessDriving() {
        assertTrue(AppInstaller.mayOpenInstaller(Gear.P))
        assertTrue(AppInstaller.mayOpenInstaller(null))                     // no car data: the owner who started it taps Install
        assertTrue(AppInstaller.mayOpenInstaller(Gear.UNKNOWN))
        assertTrue(AppInstaller.mayOpenInstaller(Gear.UNKNOWN, 0))
        for (g in listOf(Gear.D, Gear.R, Gear.N)) assertFalse("$g", AppInstaller.mayOpenInstaller(g))
        assertFalse(AppInstaller.mayOpenInstaller(Gear.UNKNOWN, 120))       // a speed is read: driving
        assertFalse(AppInstaller.mayOpenInstaller(Gear.P, 120))
    }
}
