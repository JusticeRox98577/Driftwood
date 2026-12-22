package org.oceanlive.nova.icc

import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test fun onlySecureLinksAreDownloaded() {
        assertTrue(AppInstaller.secure("https://f-droid.org/repo/a.apk"))
        assertTrue(AppInstaller.secure(" HTTPS://f-droid.org/repo/a.apk "))
        for (bad in listOf("http://f-droid.org/repo/a.apk", "ftp://x.org/a.apk", "file:///sdcard/a.apk", "https:///a.apk", "a.apk", ""))
            assertFalse(bad, AppInstaller.secure(bad))
    }

    @Test fun theDownloadMustBeWhatWasTapped() {
        val sha = "ab".repeat(32)
        assertNull(AppInstaller.mismatch(null, "any.app", sha))                                  // a link the owner typed: no promise
        assertNull(AppInstaller.mismatch(AppInstaller.Expect("org.videolan.vlc", sha.uppercase()), "org.videolan.vlc", sha))
        assertNull(AppInstaller.mismatch(AppInstaller.Expect("org.videolan.vlc"), "org.videolan.vlc", sha))
        assertEquals(AppInstaller.WRONG_FILE, AppInstaller.mismatch(AppInstaller.Expect("org.videolan.vlc", "cd".repeat(32)), "org.videolan.vlc", sha))
        assertTrue(AppInstaller.mismatch(AppInstaller.Expect("org.videolan.vlc", sha), "evil.app", sha)!!.contains("evil.app"))
        assertNotNull(AppInstaller.mismatch(AppInstaller.Expect("org.videolan.vlc", sha), null, sha))
    }

    @Test fun oneInstallOfAnAppAtATime() {
        val first = AtomicBoolean(); val second = AtomicBoolean()
        assertTrue(AppInstaller.claim("t:one", first))
        assertFalse(AppInstaller.claim("t:one", second))                                         // a second tap changes nothing
        assertTrue(AppInstaller.claim("t:two", AtomicBoolean()))
        first.set(true)                                                                          // cancelled: a new one may start
        assertTrue(AppInstaller.claim("t:one", second))
        AppInstaller.release("t:one", first)                                                     // the old one ending leaves the new one
        assertFalse(AppInstaller.claim("t:one", AtomicBoolean()))
        AppInstaller.release("t:one", second)
        assertTrue(AppInstaller.claim("t:one", AtomicBoolean()))
    }
}
