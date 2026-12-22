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

    @Test fun onlyHttpsAlsoAfterARedirect() {
        assertEquals("https://x.org/a.apk", AppInstaller.httpsUrl(null, "https://x.org/a.apk").toString())
        val from = java.net.URL("https://x.org/dl/a.apk")
        assertEquals("https://x.org/dl/b.apk", AppInstaller.httpsUrl(from, "b.apk").toString())
        assertEquals("https://cdn.x.org/b.apk", AppInstaller.httpsUrl(from, "https://cdn.x.org/b.apk").toString())
        for (bad in listOf("http://x.org/b.apk", "ftp://x.org/b.apk", "file:///sdcard/b.apk"))
            org.junit.Assert.assertTrue(bad, runCatching { AppInstaller.httpsUrl(from, bad) }.isFailure)
        org.junit.Assert.assertTrue(runCatching { AppInstaller.httpsUrl(null, "http://x.org/a.apk") }.isFailure)
    }

    @Test fun onlyTheAppAndFileThatWereAskedFor() {
        val want = AppInstaller.Target(pkg = "org.videolan.vlc", sha256 = "AB")
        assertNull(AppInstaller.mismatch(want, "org.videolan.vlc", "ab"))
        assertEquals(true, AppInstaller.mismatch(want, "org.videolan.vlc", "ac")!!.contains("checksum"))
        assertEquals(true, AppInstaller.mismatch(want, "com.evil", "ab")!!.contains("com.evil"))
        assertEquals(true, AppInstaller.mismatch(want, null, "ab")!!.contains("not a readable app"))
        assertNull(AppInstaller.mismatch(AppInstaller.Target(pkg = "a.b", sha256 = ""), "a.b", "ab"))      // no checksum known
        assertNull(AppInstaller.mismatch(AppInstaller.Target(), "a.b", "ab"))                              // the owner's own link
    }

    @Test fun titleFromUrl() {
        assertEquals("org.videolan.vlc 13070200", AppInstaller.titleFromUrl("https://f-droid.org/repo/org.videolan.vlc_13070200.apk"))
        assertEquals("my app", AppInstaller.titleFromUrl("https://x.org/dl/my-app.apk?token=1#x"))
        assertEquals("App", AppInstaller.titleFromUrl("https://x.org/"))
        assertEquals("Nova Player", AppInstaller.titleFromUrl("https://x.org/Nova%20Player.apk"))
    }
}
