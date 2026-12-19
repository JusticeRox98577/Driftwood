package org.oceanlive.nova.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which progress card (InstallCenter) each release target and install result reports to, and its wording. */
class UpdaterJobsTest {
    private val own = "org.oceanlive.nova"

    @Test fun oneCardPerTarget() {
        assertEquals(InstallJobRef("nova", InstallKind.NOVA_APP, "Driftwood app"), installJobFor("app"))
        assertEquals(InstallJobRef("nova", InstallKind.NOVA_APP, "Driftwood app"), installJobFor("app-icc"))
        assertEquals("nova", installJobFor("app-icc-public").id)
        assertEquals(InstallJobRef("coastplay", InstallKind.COAST_PLAY, "CoastPlay"), installJobFor("coastplay-icc"))
        assertEquals("coastplay", installJobFor("coastplay-box").id)
        assertEquals(InstallJobRef("android", InstallKind.ANDROID_OTA, "Android"), installJobFor("android"))
        assertEquals(InstallJobRef("firmware:supervisor", InstallKind.FIRMWARE, "Supervisor firmware"), installJobFor("supervisor"))
        assertEquals(InstallJobRef("firmware:card", InstallKind.FIRMWARE, "Video card firmware"), installJobFor("card"))
        assertEquals("firmware:nrf-nova", installJobFor("nrf-nova").id)
        assertEquals(InstallKind.FIRMWARE, installJobFor("nrf").kind)
    }

    @Test fun installResultsFindTheirCard() {
        assertEquals("nova", installJobId(own, own))
        assertEquals("coastplay", installJobId("com.coastplay", own))
        assertEquals("coastplay", installJobId("com.coastplay.hudtest", own))
        assertEquals("app:com.spotify.music", installJobId("com.spotify.music", own))
        assertNull(installJobId(null, own))
    }

    @Test fun releaseLabelsReadAsAVersion() {
        assertEquals("Version 0.1.42", releaseDetail("0.1.42"))
        assertEquals("Version 0.1.42", releaseDetail("v0.1.42"))
        assertEquals("Beta build", releaseDetail("beta"))
        assertEquals("Nightly", releaseDetail("Nightly"))
        assertNull(releaseDetail(" "))
    }

    @Test fun targetNamesStayAsTheStatusTextSaysThem() {
        assertEquals("Driftwood app", updateTargetName("app-icc"))
        assertEquals("CoastPlay", updateTargetName("coastplay-icc"))
        assertEquals("nRF9151 (Driftwood firmware)", updateTargetName("nrf-nova"))
        assertEquals("Android", updateTargetName("android"))
    }

    @Test fun updaterJobsAreKnown() {
        for (t in listOf("app-icc", "coastplay-icc", "android", "supervisor", "nrf-nova")) assertTrue(isUpdaterJob(installJobFor(t).id))
        assertFalse(isUpdaterJob("store:org.fdroid.fdroid"))
        assertFalse(isUpdaterJob("file:picking"))
    }

    @Test fun orphanedFollowedDownloadsAreCleanedUp() {
        val old = 10 * 60_000L
        assertTrue(orphanFollowed("coastplay-icc-follow-1a2b3c.apk", old, held = false))
        assertTrue(orphanFollowed("coastplay-icc-follow-1a2b3c.apk.part", old, held = false))
        assertFalse(orphanFollowed("coastplay-icc-follow-1a2b3c.apk", old, held = true))     // another Updater has it ready
        assertFalse(orphanFollowed("coastplay-icc-follow-1a2b3c.apk", 30_000, held = false)) // being written now
        assertFalse(orphanFollowed("coastplay-icc-120", old, held = false))                  // a release download: kept as before
        assertFalse(orphanFollowed("app-icc-126", old, held = false))
    }

    @Test fun theNextCheckSurvivesARestart() {
        val h = 3_600_000L
        assertEquals(5_000L + 2 * h, restoredCheckAt(storedWall = 100 * h, nowWall = 98 * h, nowElapsed = 5_000L))
        assertNull(restoredCheckAt(0, 98 * h, 5_000))            // nothing kept (or something was waiting to install)
        assertNull(restoredCheckAt(97 * h, 98 * h, 5_000))       // already due
        assertNull(restoredCheckAt(120 * h, 98 * h, 5_000))      // a wall clock that's off: check as usual
    }

    @Test fun eachUpdaterKeepsItsOwnNextCheck() {
        // AppUpdates' Updater (app, CoastPlay) and NovaService's (box firmware) don't share one key any more
        assertTrue(nextCheckKey("app") != nextCheckKey("box"))
        // nothing waiting anywhere in the process: the next check is kept; anything waiting: 0 (check soon after a restart)
        assertEquals(1_000L + 6 * 3_600_000L, keptNextCheck(anyWaiting = false, nowWall = 1_000L, delay = 6 * 3_600_000L))
        assertEquals(0L, keptNextCheck(anyWaiting = true, nowWall = 1_000L, delay = 6 * 3_600_000L))
        assertNull(restoredCheckAt(keptNextCheck(true, 1_000L, 6 * 3_600_000L), 2_000L, 5_000L))
    }
}
