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
}
