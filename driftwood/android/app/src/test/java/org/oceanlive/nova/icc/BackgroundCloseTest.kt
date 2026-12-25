package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BackgroundCloseTest {
    private val nova = "org.oceanlive.nova"
    private val on = BackgroundClose.Config(on = true)
    private val userApp = BackgroundClose.AppInfo(system = false, persistent = false, sourceDir = "/data/app/com.spotify.music-1/base.apk")
    private fun facts(
        front: String? = "org.oceanlive.nova",
        app: BackgroundClose.AppInfo? = userApp,
        playing: Set<String>? = emptySet(),
        musicActive: Boolean = false,
        lastMedia: String? = null,
        ongoing: Set<String>? = emptySet(),
        inCall: Boolean = false,
        importance: Int? = null,
        home: String? = nova,
        imes: Set<String> = setOf("com.google.android.inputmethod.latin"),
        accessibility: Set<String> = setOf(nova),
        startWithCar: Set<String> = emptySet(),
    ) = BackgroundClose.Facts(nova, front, home, imes, accessibility, app, playing, musicActive, lastMedia, ongoing, inCall, startWithCar, importance)

    // ---- settings ----

    @Test fun defaultsOffThirtySecondsKeepPlaying() {
        val c = BackgroundClose.Config()
        assertFalse(c.on)
        assertEquals(30_000L, c.delayMs)
        assertTrue(c.keepPlaying)
        assertTrue(c.exceptions.isEmpty())
        assertEquals(BackgroundClose.Keep.OFF, BackgroundClose.keep("com.spotify.music", c, facts()))
    }

    @Test fun delayChoicesAndLabels() {
        assertEquals(listOf(10_000L, 30_000L, 120_000L), BackgroundClose.DELAYS_MS)
        assertEquals(listOf("10 s", "30 s", "2 min"), BackgroundClose.DELAYS_MS.map { BackgroundClose.delayLabel(it) })
        assertEquals(10_000L, BackgroundClose.delayOrDefault(10_000))
        assertEquals(120_000L, BackgroundClose.delayOrDefault(120_000))
        assertEquals(30_000L, BackgroundClose.delayOrDefault(0))
        assertEquals(30_000L, BackgroundClose.delayOrDefault(-5))
        assertEquals(30_000L, BackgroundClose.delayOrDefault(45_000))
    }

    @Test fun logLine() {
        assertEquals("Closed Spotify (in background 30 s)", BackgroundClose.closedLine("Spotify", 30_000))
        assertEquals("Closed Waze (in background 2 min)", BackgroundClose.closedLine("Waze", 120_000))
    }

    // ---- "Close" on an app's icon ----

    /** The driver asks for this very app: the timer's switch doesn't matter, nor that it plays; what must stay, stays, and says why. */
    @Test fun closeAsksWhatStays() {
        val off = BackgroundClose.Config()
        assertNull(BackgroundClose.staysOpen("com.spotify.music", off, facts()))
        assertNull("it plays", BackgroundClose.staysOpen("com.spotify.music", on, facts(playing = setOf("com.spotify.music"), musicActive = true)))
        assertNull("it shows the way", BackgroundClose.staysOpen("com.waze", on, facts(ongoing = setOf("com.waze"), importance = 125)))
        for (p in listOf(nova, BackgroundClose.OTA_UPDATER, "com.android.settings", "com.harman.carlauncher", "com.google.android.inputmethod.latin"))
            assertEquals(p, BackgroundClose.NEEDED, BackgroundClose.staysOpen(p, off, facts()))
        assertEquals(BackgroundClose.NEEDED, BackgroundClose.staysOpen("com.maker.app", off, facts(app = BackgroundClose.AppInfo(true, false, null))))
        assertEquals("It is on your list of apps that stay open", BackgroundClose.staysOpen("com.waze", off.copy(exceptions = setOf("com.waze")), facts()))
        assertEquals("It starts with the car and stays open", BackgroundClose.staysOpen("com.waze", off, facts(startWithCar = setOf("com.waze"))))
        assertEquals("It is on the screen right now", BackgroundClose.staysOpen("com.waze", off, facts(front = "com.waze")))
        assertEquals("It is on the screen right now", BackgroundClose.staysOpen("com.waze", off, facts(importance = BackgroundClose.IMPORTANCE_VISIBLE)))
        assertEquals("It isn't installed any more", BackgroundClose.staysOpen("com.waze", off, facts(app = null)))
        // a call keeps the app that has it, not every other one
        assertEquals("Not during a call", BackgroundClose.staysOpen("com.whatsapp", off, facts(inCall = true, ongoing = setOf("com.whatsapp"))))
        assertNull(BackgroundClose.staysOpen("com.spotify.music", off, facts(inCall = true)))
        assertEquals("Waze is closed", BackgroundClose.closedWords("Waze", true)); assertTrue(BackgroundClose.closedWords("Waze", false).startsWith("Waze is still running")); assertEquals("Waze was told to close", BackgroundClose.closedWords("Waze", null))
    }

    // ---- never closed ----

    @Test fun otaUpdaterNeverClosed() {
        val ota = "com.fisker.fiskerotainstaller"
        assertEquals(ota, BackgroundClose.OTA_UPDATER)
        assertTrue(BackgroundClose.neverByName(ota, nova))
        assertEquals(BackgroundClose.Keep.NAMED, BackgroundClose.keep(ota, on.copy(keepPlaying = false), facts(app = userApp)))
        // no timer is even started for it
        val b = BackgroundClose.Book()
        b.onFront(ota, 0, nova); assertNull(b.onFront(nova, 1, nova))
        assertFalse(b.pending(ota)); assertFalse(b.due(ota, 1_000_000, 10_000))
    }

    @Test fun driftwoodAndItsHelpersNeverClosed() {
        for (p in listOf(nova, "org.oceanlive.novaswitch", "org.oceanlive.nova.update", "org.oceanlive.anything")) {
            assertTrue(p, BackgroundClose.isDriftwood(p, nova))
            assertEquals(p, BackgroundClose.Keep.NAMED, BackgroundClose.keep(p, on.copy(keepPlaying = false), facts(front = "com.waze")))
        }
        val b = BackgroundClose.Book()
        b.onFront(nova, 0, nova)
        assertNull(b.onFront("com.waze", 1, nova))
        assertFalse(b.pending(nova))
        // a debug build under another id is still itself
        assertEquals(BackgroundClose.Keep.NAMED, BackgroundClose.keep("org.example.nova.debug",
            on, facts().copy(nova = "org.example.nova.debug")))
    }

    @Test fun carAndAndroidAppsNeverClosed() {
        for (p in listOf("android", "com.android.settings", "com.android.bluetooth", "com.android.server.telecom",
                "com.harman.carlauncher", "com.tomtom.ivi.fisker.product.fiskerapp", "")) {
            assertTrue(p, BackgroundClose.neverByName(p, nova))
            assertEquals(p, BackgroundClose.Keep.NAMED, BackgroundClose.keep(p, on.copy(keepPlaying = false), facts()))
        }
        assertFalse(BackgroundClose.neverByName("com.spotify.music", nova))
        assertFalse(BackgroundClose.neverByName("com.androidx.fake", nova))      // only com.android.* exactly
    }

    @Test fun ownerExceptions() {
        val c = on.copy(exceptions = setOf("com.waze"))
        assertEquals(BackgroundClose.Keep.NAMED, BackgroundClose.keep("com.waze", c, facts()))
        assertNull(BackgroundClose.keep("com.spotify.music", c, facts()))
        val b = BackgroundClose.Book()
        b.onFront("com.waze", 0, nova, c.exceptions)
        assertNull(b.onFront(nova, 1, nova, c.exceptions))
    }

    @Test fun systemAppsSkipped() {
        assertTrue(BackgroundClose.systemApp(true, false, "/data/app/x/base.apk"))         // updated system app
        assertTrue(BackgroundClose.systemApp(false, true, "/data/app/x/base.apk"))
        assertTrue(BackgroundClose.systemApp(false, false, "/system/priv-app/X/X.apk"))
        assertTrue(BackgroundClose.systemApp(false, false, "/system/app/X/X.apk"))
        assertTrue(BackgroundClose.systemApp(false, false, "/vendor/app/X/X.apk"))
        assertFalse(BackgroundClose.systemApp(false, false, "/data/app/x/base.apk"))
        assertFalse(BackgroundClose.systemApp(false, false, null))
        for (a in listOf(BackgroundClose.AppInfo(true, false, "/data/app/x"), BackgroundClose.AppInfo(false, true, null),
                BackgroundClose.AppInfo(false, false, "/system/app/Foo/Foo.apk"), BackgroundClose.AppInfo(false, false, "/vendor/app/Foo.apk")))
            assertEquals(BackgroundClose.Keep.SYSTEM, BackgroundClose.keep("com.vendor.thing", on.copy(keepPlaying = false), facts(app = a)))
    }

    @Test fun frontHomeKeyboardAccessibilityKept() {
        val p = "com.example.app"
        assertEquals(BackgroundClose.Keep.FRONT, BackgroundClose.keep(p, on, facts(front = p)))
        assertEquals(BackgroundClose.Keep.HOME, BackgroundClose.keep(p, on, facts(home = p)))
        assertEquals(BackgroundClose.Keep.KEYBOARD, BackgroundClose.keep(p, on, facts(imes = setOf(p))))
        assertEquals(BackgroundClose.Keep.ACCESSIBILITY, BackgroundClose.keep(p, on, facts(accessibility = setOf(p))))
        assertEquals(BackgroundClose.Keep.START_WITH_CAR, BackgroundClose.keep(p, on, facts(startWithCar = setOf(p))))
        assertEquals(BackgroundClose.Keep.NOT_INSTALLED, BackgroundClose.keep(p, on, facts(app = null)))
        // the same also with "keep playing" off: these never depend on it
        val off = on.copy(keepPlaying = false)
        assertEquals(BackgroundClose.Keep.FRONT, BackgroundClose.keep(p, off, facts(front = p)))
        assertEquals(BackgroundClose.Keep.HOME, BackgroundClose.keep(p, off, facts(home = p)))
        assertEquals(BackgroundClose.Keep.KEYBOARD, BackgroundClose.keep(p, off, facts(imes = setOf(p))))
        assertEquals(BackgroundClose.Keep.ACCESSIBILITY, BackgroundClose.keep(p, off, facts(accessibility = setOf(p))))
    }

    @Test fun ordinaryBackgroundAppIsClosed() {
        assertNull(BackgroundClose.keep("com.spotify.music", on, facts()))
        assertNull(BackgroundClose.keep("com.spotify.music", on, facts(importance = 400)))   // cached
        assertNull(BackgroundClose.keep("com.spotify.music", on, facts(importance = 300)))   // service
    }

    // ---- playing / navigating / call ----

    @Test fun playingMediaKept() {
        val p = "com.spotify.music"
        assertEquals(BackgroundClose.Keep.PLAYING, BackgroundClose.keep(p, on, facts(playing = setOf(p))))
        assertNull(BackgroundClose.keep(p, on, facts(playing = setOf("com.other"))))
        // keep-playing off: closed even while playing
        assertNull(BackgroundClose.keep(p, on.copy(keepPlaying = false), facts(playing = setOf(p))))
        assertTrue(BackgroundClose.Keep.PLAYING.log != null)
    }

    @Test fun playingWithoutSessionAccessFallsBackToMusicActive() {
        val p = "com.spotify.music"
        // sessions unreadable, music playing, last media known: only that app kept
        assertEquals(BackgroundClose.Keep.PLAYING, BackgroundClose.keep(p, on, facts(playing = null, musicActive = true, lastMedia = p)))
        assertNull(BackgroundClose.keep("com.other", on, facts(playing = null, musicActive = true, lastMedia = p)))
        // music playing from an unknown app: keep everything rather than stop the owner's music
        assertEquals(BackgroundClose.Keep.PLAYING, BackgroundClose.keep(p, on, facts(playing = null, musicActive = true, lastMedia = null)))
        // nothing playing: closed
        assertNull(BackgroundClose.keep(p, on, facts(playing = null, musicActive = false, lastMedia = p)))
    }

    @Test fun navigationAndForegroundNotificationsKept() {
        val p = "com.waze"
        assertEquals(BackgroundClose.Keep.NAVIGATING, BackgroundClose.keep(p, on, facts(ongoing = setOf(p))))
        assertNull(BackgroundClose.keep(p, on.copy(keepPlaying = false), facts(ongoing = setOf(p))))
        // without notification access, a foreground-service / perceptible process counts
        assertEquals(BackgroundClose.Keep.NAVIGATING, BackgroundClose.keep(p, on, facts(ongoing = null, importance = 125)))
        assertEquals(BackgroundClose.Keep.NAVIGATING, BackgroundClose.keep(p, on, facts(ongoing = null, importance = 230)))
        assertNull(BackgroundClose.keep(p, on, facts(ongoing = null, importance = 300)))
        assertNull(BackgroundClose.keep(p, on, facts(ongoing = null, importance = null)))
    }

    @Test fun ongoingNotificationKinds() {
        assertTrue(BackgroundClose.ongoingKeeps(foregroundService = true, ongoing = false, category = null))
        assertTrue(BackgroundClose.ongoingKeeps(false, true, "navigation"))
        assertTrue(BackgroundClose.ongoingKeeps(false, true, "transport"))
        assertTrue(BackgroundClose.ongoingKeeps(false, true, "call"))
        assertFalse(BackgroundClose.ongoingKeeps(false, false, "navigation"))   // a dismissible one isn't "still working"
        assertFalse(BackgroundClose.ongoingKeeps(false, true, "msg"))
        assertFalse(BackgroundClose.ongoingKeeps(false, false, null))
    }

    @Test fun callKeepsEverything() {
        assertEquals(BackgroundClose.Keep.CALL, BackgroundClose.keep("com.whatsapp", on, facts(inCall = true)))
        assertNull(BackgroundClose.keep("com.whatsapp", on.copy(keepPlaying = false), facts(inCall = true)))
    }

    @Test fun onScreenNeverClosedEvenWithKeepPlayingOff() {
        val off = on.copy(keepPlaying = false)
        assertEquals(BackgroundClose.Keep.ON_SCREEN, BackgroundClose.keep("com.coastplay", off, facts(importance = 100)))
        assertEquals(BackgroundClose.Keep.ON_SCREEN, BackgroundClose.keep("com.coastplay", off, facts(importance = 200)))
        assertNull(BackgroundClose.keep("com.coastplay", off, facts(importance = 230)))
        assertNull(BackgroundClose.keep("com.coastplay", off, facts(importance = 125)))   // a foreground service isn't on screen
    }

    // ---- timers ----

    @Test fun leavingStartsTimerAndItRunsOut() {
        val b = BackgroundClose.Book()
        assertNull(b.onFront("com.waze", 0, nova))                  // first app seen: nothing left yet
        assertEquals("com.waze", b.onFront(nova, 1_000, nova))
        assertTrue(b.pending("com.waze"))
        assertFalse(b.due("com.waze", 30_999, 30_000))
        assertTrue(b.due("com.waze", 31_000, 30_000))
        assertEquals(nova, b.front)
    }

    @Test fun quickSwitchBackCancels() {
        val b = BackgroundClose.Book()
        b.onFront("com.waze", 0, nova)
        b.onFront(nova, 1_000, nova)
        b.onFront("com.waze", 5_000, nova)                            // back within the delay
        assertFalse(b.pending("com.waze"))
        assertFalse(b.due("com.waze", 31_000, 30_000))                // the old timer finds nothing
        assertTrue(b.pending(nova).not())                             // Driftwood never gets one
    }

    @Test fun leavingAgainRestartsTheTimerFromTheNewTime() {
        val b = BackgroundClose.Book()
        b.onFront("com.waze", 0, nova)
        b.onFront(nova, 1_000, nova)
        b.onFront("com.waze", 5_000, nova)
        b.onFront(nova, 20_000, nova)
        assertFalse(b.due("com.waze", 31_000, 30_000))                // the first timer ran out: too early for the new one
        assertTrue(b.due("com.waze", 50_000, 30_000))
    }

    @Test fun appInFrontIsNeverDue() {
        val b = BackgroundClose.Book()
        b.onFront("com.waze", 0, nova)
        b.onFront("com.spotify.music", 1_000, nova)
        assertTrue(b.due("com.waze", 40_000, 30_000))
        assertFalse(b.due("com.spotify.music", 40_000, 30_000))
        b.onFront("com.spotify.music", 1_000, nova)                   // the same app again: no timer for itself
        assertFalse(b.pending("com.spotify.music"))
    }

    @Test fun switchingBetweenTwoAppsTimesEach() {
        val b = BackgroundClose.Book()
        b.onFront("a.one", 0, nova)
        assertEquals("a.one", b.onFront("b.two", 1_000, nova))
        assertEquals("b.two", b.onFront("a.one", 2_000, nova))
        assertFalse(b.pending("a.one"))
        assertTrue(b.due("b.two", 32_000, 30_000))
    }

    @Test fun rateLimitOneClosePerAppPerMinute() {
        val b = BackgroundClose.Book()
        assertTrue(b.allowed("com.waze", 0))
        b.closing("com.waze", 100_000)
        assertFalse(b.pending("com.waze"))
        assertFalse(b.allowed("com.waze", 100_001))
        assertFalse(b.allowed("com.waze", 159_999))
        assertTrue(b.allowed("com.waze", 160_000))
        assertTrue(b.allowed("com.other", 100_001))                  // per app
        assertTrue(b.allowed("com.waze", 50_000))                    // a clock reset never locks an app out for good
    }

    @Test fun neverLoops() {
        // an app that reopens itself and leaves again is closed at most once a minute, and a kept app's timer ends
        val b = BackgroundClose.Book()
        var closes = 0
        var t = 0L
        repeat(20) {
            b.onFront("com.bouncy", t, nova); b.onFront(nova, t + 10, nova)
            t += 10_010
            if (b.due("com.bouncy", t, 10_000) && b.allowed("com.bouncy", t)) { b.closing("com.bouncy", t); closes++ }
            else b.drop("com.bouncy")
        }
        assertTrue("closes=$closes", closes in 1..4)                  // ~200 s of bouncing: at most one a minute
        b.drop("com.bouncy")
        assertFalse(b.due("com.bouncy", t + 1_000_000, 10_000))      // a dropped timer never fires again
    }

    @Test fun clearDropsAllTimers() {
        val b = BackgroundClose.Book()
        b.onFront("a.one", 0, nova); b.onFront("b.two", 1, nova); b.onFront(nova, 2, nova)
        b.clear()
        assertFalse(b.pending("a.one")); assertFalse(b.pending("b.two"))
    }

    // ---- closing ----

    @Test fun afterKillSteps() {
        assertEquals(BackgroundClose.Next.DONE, BackgroundClose.afterKill(alive = false, adb = true))
        assertEquals(BackgroundClose.Next.DONE, BackgroundClose.afterKill(alive = false, adb = false))
        assertEquals(BackgroundClose.Next.FORCE_STOP, BackgroundClose.afterKill(alive = true, adb = true))
        assertEquals(BackgroundClose.Next.GIVE_UP, BackgroundClose.afterKill(alive = true, adb = false))
        assertEquals(BackgroundClose.Next.CHECK_WITH_ADB, BackgroundClose.afterKill(alive = null, adb = true))
        assertEquals(BackgroundClose.Next.DONE, BackgroundClose.afterKill(alive = null, adb = false))
    }

    @Test fun onlySafePackageNamesReachTheShell() {
        assertTrue(BackgroundClose.safePackage("com.spotify.music"))
        assertTrue(BackgroundClose.safePackage("com.app_name.x2"))
        for (bad in listOf("com.x; reboot", "com.x && pm uninstall y", "com.x\nreboot", "nodot", ".com.x", "com.x$(id)", "com.x y", ""))
            assertFalse(bad, BackgroundClose.safePackage(bad))
    }

    /** The closer only ever sends `am force-stop` (and a pidof check) to the car's ADB: never a pm command. */
    @Test fun closerNeverSendsPmCommands() {
        val src = File("src/main/java/org/oceanlive/nova/icc/BackgroundCloser.kt").readText()
        val cmds = Regex("""LocalAdb\.exec\("([^"$ ]+)""").findAll(src).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("am", "pidof"), cmds)
        assertFalse(Regex("""exec\("pm\b""").containsMatchIn(src))
        assertTrue("killBackgroundProcesses" in src)
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue("android.permission.KILL_BACKGROUND_PROCESSES" in manifest)
    }

    @Test fun hookedIntoTheFrontTracker() {
        val src = File("src/main/java/org/oceanlive/nova/icc/BackButtonService.kt").readText()
        assertTrue("BackgroundCloser.onFront(this, pkg)" in src)
        assertTrue("if (BackgroundClose.countsAsFront(pkg, cls)) BackgroundCloser.onFront(this, pkg)" in src)
    }

    // ---- windows that don't change the main screen ----

    private val fisker = "com.tomtom.ivi.fisker.product.fiskerapp"
    private val strip = "com.tomtom.ivi.fisker.product.fiskerapp.buttonbar.ButtonBarActivity"
    private val setup = "com.tomtom.ivi.platform.framework.api.product.debugpermissions.SetupActivity"

    @Test fun climateStripAndSetupWindowsDontCountAsFront() {
        assertFalse(BackgroundClose.countsAsFront(fisker, strip))
        assertFalse(BackgroundClose.countsAsFront(fisker, setup))
        assertFalse(BackgroundClose.countsAsFront("com.tomtom.ivi.platform.framework", setup))
        assertFalse(BackgroundClose.countsAsFront(fisker, "com.tomtom.ivi.fisker.product.fiskerapp.SomePanel"))   // no Activity
        assertFalse(BackgroundClose.countsAsFront(null, "x.Activity"))
        assertFalse(BackgroundClose.countsAsFront("com.waze", null))
        assertTrue(BackgroundClose.countsAsFront(fisker, "com.tomtom.ivi.fisker.product.fiskerapp.FiskerActivity"))   // Fisker's home
        assertTrue(BackgroundClose.countsAsFront("com.waze", "com.waze.MainActivity"))
        assertTrue(BackgroundClose.countsAsFront(nova, "org.oceanlive.nova.MainActivity"))
        // a real app's own setup screen still counts
        assertTrue(BackgroundClose.countsAsFront("com.example.app", "com.example.app.SetupActivity"))
    }

    @Test fun touchingTheClimateStripNeverStartsATimerForTheAppOnScreen() {
        // the hook feeds the book only windows that count: the strip's window never reaches it
        val b = BackgroundClose.Book()
        fun window(pkg: String, cls: String, t: Long) { if (BackgroundClose.countsAsFront(pkg, cls)) b.onFront(pkg, t, nova) }
        window("com.android.chrome", "org.chromium.chrome.browser.ChromeTabbedActivity", 0)
        window(fisker, strip, 5_000)
        window(fisker, setup, 6_000)
        assertFalse(b.pending("com.android.chrome"))
        assertFalse(b.pending("com.example.video"))
        window("com.example.video", "com.example.video.PlayerActivity", 10_000)
        window(fisker, strip, 12_000)
        assertFalse(b.pending("com.example.video"))
        assertFalse(b.due("com.example.video", 100_000, 30_000))
        assertEquals("com.example.video", b.front)
        // Fisker's home really replaces the app: then it gets its timer
        window(fisker, "com.tomtom.ivi.fisker.product.fiskerapp.FiskerActivity", 20_000)
        assertTrue(b.pending("com.example.video"))
        assertTrue(b.due("com.example.video", 50_000, 30_000))
    }

    @Test fun bookRemembersWhenTheTimerStarted() {
        val b = BackgroundClose.Book()
        b.onFront("com.waze", 0, nova)
        b.onFront(nova, 1_234, nova)
        assertEquals(1_234L, b.leftAt("com.waze"))
        assertNull(b.leftAt(nova))
        b.closing("com.waze", 40_000)
        assertNull(b.leftAt("com.waze"))
    }

    // ---- force-stop only when Android confirms the background ----

    @Test fun usageEventsConfirmTheBackground() {
        val left = 1_000_000L
        assertFalse(BackgroundClose.backgroundConfirmed(null, left))                                       // no usage access
        assertFalse(BackgroundClose.backgroundConfirmed(BackgroundClose.Usage(null, null), left))          // no events
        assertTrue(BackgroundClose.backgroundConfirmed(BackgroundClose.Usage(left - 60_000, left - 10), left))
        assertTrue(BackgroundClose.backgroundConfirmed(BackgroundClose.Usage(null, left), left))
        assertTrue(BackgroundClose.backgroundConfirmed(BackgroundClose.Usage(left - 5, left - 5), left))
        // in front (resumed) after it last went to the background: still on screen
        assertFalse(BackgroundClose.backgroundConfirmed(BackgroundClose.Usage(left - 10, left - 60_000), left))
        // came back to the front after the timer started, and left again: a newer stay
        assertFalse(BackgroundClose.backgroundConfirmed(BackgroundClose.Usage(left + 20_000, left + 25_000), left))
        // within the clock slack of the switch itself: fine
        assertTrue(BackgroundClose.backgroundConfirmed(BackgroundClose.Usage(left + 1_000, left + 1_500), left))
    }

    @Test fun unknownProcessesNeverForceStoppedWithoutConfirmation() {
        // the climate-strip case: Android hides processes (alive null), ADB answers, nothing confirms the background
        assertEquals(BackgroundClose.Next.DONE, BackgroundClose.afterKill(alive = null, adb = true, confirmed = false))
        assertEquals(BackgroundClose.Next.CHECK_WITH_ADB, BackgroundClose.afterKill(alive = null, adb = true, confirmed = true))
        // Android itself says the process still runs (it isn't on screen: importance was checked): unchanged
        assertEquals(BackgroundClose.Next.FORCE_STOP, BackgroundClose.afterKill(alive = true, adb = true, confirmed = false))
        assertEquals(BackgroundClose.Next.DONE, BackgroundClose.afterKill(alive = false, adb = true, confirmed = false))
    }

    @Test fun closerAsksForConfirmationBeforeTheCarsAdb() {
        val src = File("src/main/java/org/oceanlive/nova/icc/BackgroundCloser.kt").readText()
        assertTrue("BackgroundClose.backgroundConfirmed(usage(c, pkg, leftAtWall), leftAtWall)" in src)
        assertTrue("BackgroundClose.afterKill(alive, adb, confirmed)" in src)
        assertTrue("alive == false || !confirmed" in src)
    }
}
