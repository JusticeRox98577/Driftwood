package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.oceanlive.nova.icc.AppInstaller.Follow

class AppInstallerTest {
    @Test fun followsAndroidsInstallScreen() {
        val since = 1_000L
        // still on Android's screen
        assertEquals(Follow.WAIT, AppInstaller.follow(null, since, sessionOpen = true, goneForMs = 0, elapsedMs = 5_000))
        // an old install of the same app doesn't count
        assertEquals(Follow.WAIT, AppInstaller.follow(500, since, sessionOpen = true, goneForMs = 0, elapsedMs = 5_000))
        // (re)installed after the hand-off
        assertEquals(Follow.DONE, AppInstaller.follow(1_200, since, sessionOpen = false, goneForMs = 10_000, elapsedMs = 5_000))
        // session gone: wait out the grace (the package broadcast can lag), then "not installed"
        assertEquals(Follow.WAIT, AppInstaller.follow(500, since, sessionOpen = false, goneForMs = 1_000, elapsedMs = 5_000))
        assertEquals(Follow.NOT_INSTALLED, AppInstaller.follow(500, since, sessionOpen = false, goneForMs = AppInstaller.GONE_GRACE_MS, elapsedMs = 5_000))
        // screen left open (Home): given up after the timeout
        assertEquals(Follow.TIMED_OUT, AppInstaller.follow(null, since, sessionOpen = true, goneForMs = 0, elapsedMs = AppInstaller.FOLLOW_TIMEOUT_MS))
    }

    @Test fun titleFromUrl() {
        assertEquals("org.videolan.vlc 13070200", AppInstaller.titleFromUrl("https://f-droid.org/repo/org.videolan.vlc_13070200.apk"))
        assertEquals("my app", AppInstaller.titleFromUrl("https://x.org/dl/my-app.apk?token=1#x"))
        assertEquals("App", AppInstaller.titleFromUrl("https://x.org/"))
        assertEquals("Nova Player", AppInstaller.titleFromUrl("https://x.org/Nova%20Player.apk"))
    }
}
