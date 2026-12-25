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

    /** The car left Park while Android staged the APK (seconds): the screen waits on its card. A tap on Driftwood's own keeps its rule. */
    @Test fun aScreenThatComesUpOutOfParkIsHeld() {
        for (own in listOf(true, false)) for (tapped in listOf(true, false)) {
            // in Reverse never, whoever asked, also with the real gear behind the Demo car's P
            for (g in listOf(null, Gear.UNKNOWN, Gear.P, Gear.D, Gear.R, Gear.N)) for (speed in listOf(0, 2_000))
                assertTrue("$g own=$own tapped=$tapped", screenWaitsForPark(own, tapped, g, speed, reversing = true))
            for (g in listOf(Gear.P, Gear.UNKNOWN, null)) assertFalse("$g", screenWaitsForPark(own, tapped, g, 0, reversing = false))
            // the owner's tap on Driftwood's own: a Park that reads as D or N still opens it
            val waits = !(own && tapped)
            for (g in listOf(Gear.D, Gear.N)) assertEquals("$g own=$own tapped=$tapped", waits, screenWaitsForPark(own, tapped, g, 0, reversing = false))
            assertEquals(waits, screenWaitsForPark(own, tapped, Gear.UNKNOWN, 120, reversing = false))
        }
    }

    private val updater = java.io.File("src/main/java/org/oceanlive/nova/update/Updater.kt").readText()

    /** Only the owner's tap counts as one, and an install nothing can hold ends: CoastPlay gets its answer for the update it carried. */
    @Test fun anInstallWithNoCardToWaitOnEnds() {
        val result = updater.substringAfter("class InstallResult : BroadcastReceiver()").substringBefore("PackageInstaller.STATUS_SUCCESS ->")
        assertTrue("waitsForPark(context, job, tapped = !auto && bridge == null)" in result)
        val end = result.indexOf("if (parkWait && (bridge != null || job == null || InstallCenter.job(job) == null)) {")
        assertTrue("before anything opens or is held", end in 0 until minOf(result.indexOf("held[job] = h"), result.indexOf("openConfirm(")))
        assertTrue("endOutOfPark(context, session, job, bridge, text(" in result.substring(end))
        val ends = updater.substringAfter("private fun endOutOfPark(").substringBefore("\n        }\n")
        val quiet = ends.indexOf("abandoned += session")
        assertTrue("its own end isn't reported as a failure", quiet in 0 until ends.indexOf("abandonSession(session)"))
        assertTrue("forgetUpdating(context)" in ends)
        assertTrue("UpdateBridge.installFailed(context, bridgeId, \"the car left Park\")" in ends)
        assertTrue("the card's Install asks again", "if (waitsForPark(context, job, tapped = true)) {" in updater.substringAfter("private fun openHeld("))
    }

    /** The card that holds the screen keeps its Install through a drive: "Waiting for Park" would take the button away for good. */
    @Test fun aHeldScreensCardKeepsItsButton() {
        assertFalse(parkWaitApplies(InstallPhase.ReadyToInstall, held = true))
        assertTrue(parkWaitApplies(InstallPhase.ReadyToInstall, held = false))
        for (h in listOf(true, false)) {
            assertTrue(parkWaitApplies(InstallPhase.Queued, held = h))        // (a new download on that card since)
            assertFalse(parkWaitApplies(InstallPhase.WaitingForYou, held = h))
        }
        assertEquals("every place that says Waiting for Park", 3, Regex("""InstallPhase\.WaitingForPark\(""").findAll(
            updater.substringBefore("companion object Installer")).count())
        assertEquals(3, Regex("""parkWaitApplies\([^\n]*held\.containsKey""").findAll(updater).count())
        // and the installer that handed the app to Android doesn't say "Tap Install on Android's screen" over it
        val board = InstallBoard({ 0L }, { _, _ -> })
        val job = board.start("App", InstallKind.STORE_APP, id = "store:a.b", phase = InstallPhase.Installing)
        var opened = 0
        board.ready("store:a.b") { opened++ }
        job.waitingForYou()
        assertEquals(InstallPhase.ReadyToInstall, board.job("store:a.b")!!.phase)
        board.retry("store:a.b"); assertEquals(1, opened)
        job.waitingForYou(); assertEquals(InstallPhase.WaitingForYou, board.job("store:a.b")!!.phase)
        job.done(); job.waitingForYou(); assertTrue(board.job("store:a.b")!!.phase is InstallPhase.Done)
    }

    /** The held card's Install in Drive: the card goes on waiting (InstallResult puts it back), and the next tap can still open it. */
    @Test fun aHeldCardSurvivesATapOutOfPark() {
        val board = InstallBoard({ 0L }, { _, _ -> })
        board.start("CoastPlay", InstallKind.COAST_PLAY, id = "coastplay", detail = "Version 5.1")
        var parked = false; var opened = 0
        fun tap() { if (!parked) board.ready("coastplay") { tap() } else { opened++; board.phase("coastplay", InstallPhase.WaitingForYou) } }
        board.ready("coastplay") { tap() }
        board.retry("coastplay")
        assertEquals(InstallPhase.ReadyToInstall, board.job("coastplay")!!.phase)
        assertEquals(0, opened)
        parked = true
        board.retry("coastplay")
        assertEquals(1, opened)
        assertEquals(InstallPhase.WaitingForYou, board.job("coastplay")!!.phase)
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
