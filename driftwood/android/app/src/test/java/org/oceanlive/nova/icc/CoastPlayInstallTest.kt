package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.Gear as G
import org.oceanlive.nova.update.Release

class CoastPlayInstallTest {
    @Test fun targetFollowsTheNovaBuild() {
        assertEquals("coastplay-icc", CoastPlayInstall.target("app-icc"))
        assertEquals("coastplay-icc", CoastPlayInstall.target("app-icc-public"))
        assertEquals("coastplay-box", CoastPlayInstall.target("app"))
    }

    @Test fun onlyCoastPlayAndOnlyOne() {
        assertNull(CoastPlayInstall.refusal("com.coastplay", null))
        assertNull(CoastPlayInstall.refusal("com.coastplay", "com.coastplay"))
        assertTrue(CoastPlayInstall.refusal(null, null)!!.contains("isn't an app"))
        assertTrue(CoastPlayInstall.refusal("com.evil", null)!!.contains("not CoastPlay"))
        assertTrue(CoastPlayInstall.refusal("com.coastplay", "com.coastplay.hudtest")!!.contains("one CoastPlay"))
    }

    @Test fun grantsRuntimePermissionsAndTheOverlay() {
        val cmds = CoastPlayInstall.grantCommands("com.coastplay",
            listOf("android.permission.RECORD_AUDIO", "android.permission.INTERNET", "android.permission.RECORD_AUDIO")) {
            it == "android.permission.RECORD_AUDIO"
        }
        assertEquals(listOf("pm grant com.coastplay android.permission.RECORD_AUDIO",
            "appops set com.coastplay SYSTEM_ALERT_WINDOW allow"), cmds)
    }

    @Test fun externalLinksAreKeptWhole() {
        val r = Release.parse("""{"update":{"id":9,"target":"coastplay-icc","version":41,"label":"41","size":5,
            "sha256":"ab","url":"https://example.org/c.apk"}}""", "https://hardware.oceanlive.org")!!
        assertEquals("https://example.org/c.apk", r.url)
        val own = Release.parse("""{"update":{"id":9,"target":"coastplay-icc","version":41,"label":"41","size":5,
            "sha256":"ab","url":"/api/updates/file/9"}}""", "https://hardware.oceanlive.org")!!
        assertEquals("https://hardware.oceanlive.org/api/updates/file/9", own.url)
    }

    @Test fun followedBuildsNeedThePinnedSignerAndANewerVersion() {
        val pin = "50ecacecef050e26cc036e31086bca5e9180c5495a2a95c803dc68b8ca6159c7"
        assertNull(CoastPlayInstall.followRefusalOf(listOf(pin), 263432149, pin.uppercase(), 0))
        assertNull(CoastPlayInstall.followRefusalOf(listOf(pin), 263432149, pin.chunked(2).joinToString(":"), 263432148))
        assertTrue(CoastPlayInstall.followRefusalOf(listOf("00".repeat(32)), 5, pin, 0)!!.contains("signed"))
        assertTrue(CoastPlayInstall.followRefusalOf(listOf(pin, pin), 5, pin, 0)!!.contains("signed"))
        assertTrue(CoastPlayInstall.followRefusalOf(emptyList(), 5, pin, 0)!!.contains("signed"))
        assertTrue(CoastPlayInstall.followRefusalOf(listOf(pin), 5, pin, 5)!!.contains("newer"))
        assertTrue(CoastPlayInstall.followRefusalOf(listOf(pin), 5, "", 0)!!.contains("certificate"))
        assertTrue(CoastPlayInstall.followRefusalOf(listOf("11".repeat(32)), 5, "11".repeat(32), 0)!!.contains("certificate"))
    }

    @Test fun everyBuildNeedsTheMaintainerCertificateAndItsStatedVersion() {
        val pin = CoastPlayInstall.MAINTAINER_CERT
        assertNull(CoastPlayInstall.buildRefusal(listOf(pin), 41, 41, 40, follow = false))
        assertNull(CoastPlayInstall.buildRefusal(listOf(pin), 41, 0, 0, follow = true))
        assertTrue(CoastPlayInstall.buildRefusal(listOf("00".repeat(32)), 41, 41, 0, false)!!.contains("signed"))
        assertTrue(CoastPlayInstall.buildRefusal(listOf(pin), 42, 41, 0, false)!!.contains("release says"))
        assertTrue(CoastPlayInstall.buildRefusal(listOf(pin), 41, 41, 41, false)!!.contains("newer"))
    }

    @Test fun certificateDigestAndChangeKey() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", CoastPlayInstall.certSha256(ByteArray(0)))
        assertEquals("|Thu, 10 Dec 2026 05:52:58 GMT|28653367", CoastPlayInstall.followKey("Thu, 10 Dec 2026 05:52:58 GMT", 28653367, null))
    }

    @Test fun parsesAFollowedRelease() {
        val r = Release.parse("""{"update":{"id":3,"target":"coastplay-icc","version":0,"label":"newest","size":0,"sha256":"",
            "follow":true,"url":"https://fiskercharm.com/download/CoastPlay.apk","signer":"ab"}}""", "https://hardware.oceanlive.org")!!
        assertTrue(r.follow)
        assertEquals("ab", r.signer)
        assertEquals("https://fiskercharm.com/download/CoastPlay.apk", r.url)
    }

    @Test fun followedBuildsAreDownloadedOncePerChange() {
        val asked = CoastPlayInstall.askedKey("k1", 5)
        assertTrue(CoastPlayInstall.skipFollowed("k1", asked, null, 5, "com.coastplay:5"))
        assertTrue(!CoastPlayInstall.skipFollowed("k1", asked, null, 0, ":0"))   // uninstalled since: fetch again
        assertTrue(!CoastPlayInstall.skipFollowed("k1", asked, null, 4, "com.coastplay:4"))   // the owner cancelled: still the old version
        assertTrue(CoastPlayInstall.skipFollowed("k2", asked, "k2", 0, ":0"))   // refused for the file, even with nothing installed
        assertTrue(!CoastPlayInstall.skipFollowed("k3", asked, "k2", 5, "com.coastplay:5"))
        assertTrue(!CoastPlayInstall.skipFollowed("k1", "k1", null, 5, "com.coastplay:5"))    // saved before versions were kept
    }

    @Test fun aFailedOrNotNewerFollowIsNotTriedAgainAtOnce() {
        val h = 3600_000L; val t = 1_800_000_000_000L
        assertTrue(CoastPlayInstall.followFetchDue(t, 0, force = false, lastTryWall = 0))
        assertTrue(!CoastPlayInstall.followFetchDue(t, 0, force = false, lastTryWall = t - 60_000))       // failed a minute ago
        assertTrue(CoastPlayInstall.followFetchDue(t, 0, force = false, lastTryWall = t - 2 * h))
        assertTrue(CoastPlayInstall.followFetchDue(t, t, force = true, lastTryWall = t))                  // the owner asked
        assertTrue(CoastPlayInstall.followQuiet(t, t - h, force = false))
        assertTrue(!CoastPlayInstall.followQuiet(t, t - h, force = true))
        assertTrue(!CoastPlayInstall.followQuiet(t, t - CoastPlayInstall.FOLLOW_QUIET_MS, force = false))
        assertTrue(!CoastPlayInstall.followQuiet(t, t + h, force = false))                                // the clock was set back
        assertTrue(!CoastPlayInstall.followQuiet(t, 0, force = false))
    }

    @Test fun theOwnersOverlayChoiceIsKept() {
        assertTrue(CoastPlayInstall.overlayUndecided("No operations."))
        assertTrue(CoastPlayInstall.overlayUndecided("SYSTEM_ALERT_WINDOW: default"))
        assertTrue(!CoastPlayInstall.overlayUndecided("SYSTEM_ALERT_WINDOW: deny; rejectTime=+1m"))
        assertTrue(!CoastPlayInstall.overlayUndecided("SYSTEM_ALERT_WINDOW: allow"))
    }

    @Test fun aRefusalForTheCarsStateEndsWhenThatChanges() {
        val notNewer = CoastPlayInstall.refusedKey("k", "it isn't newer than the installed CoastPlay", CoastPlayInstall.carState("com.coastplay", 9))
        assertTrue(CoastPlayInstall.skipFollowed("k", null, notNewer, 9, CoastPlayInstall.carState("com.coastplay", 9)))
        assertTrue(!CoastPlayInstall.skipFollowed("k", null, notNewer, 0, CoastPlayInstall.carState(null, 0)))   // uninstalled
        val second = CoastPlayInstall.refusedKey("k", "com.coastplay.hudtest is already installed; one CoastPlay per car",
            CoastPlayInstall.carState("com.coastplay.hudtest", 3))
        assertTrue(CoastPlayInstall.isRefused("k", second, CoastPlayInstall.carState("com.coastplay.hudtest", 3)))
        assertTrue(!CoastPlayInstall.isRefused("k", second, CoastPlayInstall.carState(null, 0)))
        val signer = CoastPlayInstall.refusedKey("k", "the download isn't signed by CoastPlay's maintainer", CoastPlayInstall.carState(null, 0))
        assertEquals("k", signer)
        assertTrue(CoastPlayInstall.isRefused("k", signer, CoastPlayInstall.carState("com.coastplay", 1)))   // the file's own fault: stays
        assertTrue(!CoastPlayInstall.isRefused("k2", signer, CoastPlayInstall.carState(null, 0)))
        assertTrue(!CoastPlayInstall.isRefused("k", null, CoastPlayInstall.carState(null, 0)))
    }

    @Test fun theDownloadIsTheStableBuildPinnedToTheMaintainer() {
        val rel = CoastPlayInstall.stableRelease("coastplay-icc")
        org.junit.Assert.assertEquals("https://fiskercharm.com/download/CoastPlay.apk", rel.url)
        org.junit.Assert.assertTrue(!rel.url.contains("beta", ignoreCase = true))
        org.junit.Assert.assertTrue(rel.follow)
        org.junit.Assert.assertEquals(CoastPlayInstall.MAINTAINER_CERT, rel.signer)
        org.junit.Assert.assertEquals("coastplay-icc", rel.target)
        // a followed download installs only when it is signed by exactly the maintainer and nothing is installed newer
        org.junit.Assert.assertNull(CoastPlayInstall.followRefusalOf(listOf(CoastPlayInstall.MAINTAINER_CERT), 7, rel.signer, 0))
        org.junit.Assert.assertNotNull(CoastPlayInstall.followRefusalOf(listOf("ab".repeat(32)), 7, rel.signer, 0))
    }

    private fun step(gear: G?, speed: Int? = 0, front: Boolean = true, tapped: Boolean = false, mayOffer: Boolean = true, inUse: Boolean = false) =
        CoastPlayInstall.step(tapped, mayOffer, gear, speed, front, inUse)

    /** The download ends minutes after the tap: in Drive, or in Reverse with the camera up, Android's screen waits for Park. */
    @Test fun aTapOpensTheInstallScreenInParkOnly() {
        for (front in listOf(true, false)) for (mayOffer in listOf(true, false)) {
            for (g in listOf(G.P, G.UNKNOWN, null)) for (speed in listOf(0, null))
                assertEquals("tapped in $g at $speed", CoastPlayInstall.Step.OPEN, step(g, speed, front, tapped = true, mayOffer = mayOffer))
            for (g in listOf(G.D, G.R, G.N)) for (speed in listOf(0, null, 120))
                assertEquals("tapped in $g at $speed", CoastPlayInstall.Step.WAIT_PARK, step(g, speed, front, tapped = true, mayOffer = mayOffer))
            for (g in listOf(G.P, G.UNKNOWN, null))
                assertEquals("tapped in $g, moving", CoastPlayInstall.Step.WAIT_PARK, step(g, 120, front, tapped = true, mayOffer = mayOffer))
        }
    }

    /** An update for a CoastPlay in use (its screen, a CarPlay session) waits, tapped or not; never before the Park rule. */
    @Test fun anUpdateWaitsForCoastPlayToBeClosed() {
        for (tapped in listOf(true, false)) {
            assertEquals(CoastPlayInstall.Step.WAIT_CLOSED, step(G.P, tapped = tapped, inUse = true))
            assertEquals(CoastPlayInstall.Step.WAIT_PARK, step(G.D, tapped = tapped, inUse = true))
        }
        assertEquals(CoastPlayInstall.Step.KEEP, step(G.P, mayOffer = false, inUse = true))
        assertTrue(CoastPlayInstall.inUse("com.coastplay", novaFront = false, chosen = false))
        assertTrue(CoastPlayInstall.inUse("org.oceanlive.nova", novaFront = true, chosen = true))       // its drive window, or chosen
        assertTrue(!CoastPlayInstall.inUse("com.coastplay", novaFront = true, chosen = false))          // Driftwood is back, the report lags
        assertTrue(!CoastPlayInstall.inUse("com.spotify.music", novaFront = false, chosen = false))
        assertTrue(!CoastPlayInstall.inUse(null, novaFront = false, chosen = false))
        val wait = org.oceanlive.nova.update.InstallPhase.WaitingForPark(CoastPlayInstall.IN_USE)       // the card doesn't say Park
        assertEquals("Waiting", org.oceanlive.nova.update.InstallText.phaseLabel(wait, org.oceanlive.nova.update.InstallKind.COAST_PLAY))
    }

    /**
     * An update for a CoastPlay that can't update itself never ends a CarPlay or Android Auto session, also one that runs
     * behind Driftwood and also after a tap: looked for right before the install screen would open (2.3.2's look).
     */
    @Test fun anUpdateWaitsForTheSessionToEnd() {
        for (tapped in listOf(true, false)) for (inUse in listOf(true, false))
            assertEquals(if (inUse) CoastPlayInstall.Step.WAIT_CLOSED else CoastPlayInstall.Step.OPEN, step(G.P, tapped = tapped, inUse = inUse))
        val wait = org.oceanlive.nova.update.InstallPhase.WaitingForPark(CoastPlayInstall.SESSION_WAIT)       // the card doesn't say Park
        assertEquals("Waiting", org.oceanlive.nova.update.InstallText.phaseLabel(wait, org.oceanlive.nova.update.InstallKind.COAST_PLAY))
        val tick = java.io.File("src/main/java/org/oceanlive/nova/update/Updater.kt").readText().substringAfter("fun tickApp(").substringBefore("private fun coastSupplier(")
        val look = tick.indexOf("if (coastStep == CoastPlayInstall.Step.OPEN && coastUpdate && ")
        assertTrue(look in 0 until tick.indexOf("CoastPlayInstall.install("))
        val then = tick.substring(look)
        assertTrue("nothing opens before the answer", "sessionVerdict(now) ?: run { lookForSession(); return }" in then)
        assertTrue("coastStep = CoastPlayInstall.Step.WAIT_CLOSED" in then && "coastWait = CoastPlayInstall.SESSION_WAIT" in then)
        assertTrue("the tap stays valid", "coastNow = false" !in then.substringBefore("when (coastStep) {"))
        assertTrue(org.oceanlive.nova.update.Updater.SESSION_RETRY_MS > org.oceanlive.nova.update.Updater.SESSION_FRESH_MS)
    }

    @Test fun seesARunningSession() {
        assertTrue(CoastPlayInstall.sessionIn("  * ServiceRecord{1 u0 com.coastplay/.Session}\n    isForeground=true foregroundId=7"))
        assertTrue(!CoastPlayInstall.sessionIn("ACTIVITY MANAGER SERVICES (dumpsys activity services)\n  (nothing)"))
    }

    /** The live car (CoastPlay 26.12.11.2208, no phone, media STOPPED): its always-on keep-alive is no session. */
    private val keepAliveOnly = """
        ACTIVITY MANAGER SERVICES (dumpsys activity services)
          User 0 active services:
          * ServiceRecord{cce35c3 u0 com.coastplay/com.shilapi.xcertplay.share.ShareKeepAlive}
            intent={cmp=com.coastplay/com.shilapi.xcertplay.share.ShareKeepAlive}
            packageName=com.coastplay
            isForeground=true foregroundId=8889 foregroundNoti=Notification(channel=coastplay_share_nobadge pri=0)
            createTime=-2h1m startingBgTimeout=--
          * ServiceRecord{ab12 u0 com.coastplay/com.shilapi.xcertplay.media.PlayerService}
            packageName=com.coastplay
            isForeground=false foregroundId=0 foregroundNoti=null
    """.trimIndent()

    @Test fun theKeepAliveServiceIsNotASession() {
        assertTrue(!CoastPlayInstall.sessionIn(keepAliveOnly))
        // the condensed form (record and flag on one line)
        assertTrue(!CoastPlayInstall.sessionIn("ServiceRecord{cce35c3 u0 com.coastplay/com.shilapi.xcertplay.share.ShareKeepAlive} isForeground=true foregroundId=8889"))
        // another foreground service next to it still counts (a future session service)
        assertTrue(CoastPlayInstall.sessionIn(keepAliveOnly + "\n  * ServiceRecord{77 u0 com.coastplay/com.shilapi.xcertplay.carplay.CarPlaySession}\n    isForeground=true foregroundId=9"))
    }

    @Test fun mediaSessionPlayingIsASessionStoppedIsNot() {
        fun dump(pkg: String, state: Int) = """
            Sessions Stack - have 2 sessions:
              com.android.car/MediaSession (userId=0)
                package=com.android.car
                active=true
                state=PlaybackState {state=3, position=0, buffered position=0, speed=1.0}
              CoastPlay (userId=0)
                ownerPid=4242, ownerUid=10087, userId=0
                package=$pkg
                active=true
                state=PlaybackState {state=$state, position=0, buffered position=0, speed=0.0}
        """.trimIndent()
        assertTrue(!CoastPlayInstall.mediaActive(dump("com.coastplay", 1)))      // STOPPED: the live car
        assertTrue(!CoastPlayInstall.mediaActive(dump("com.coastplay", 2)))      // PAUSED
        assertTrue(CoastPlayInstall.mediaActive(dump("com.coastplay", 3)))       // PLAYING
        assertTrue(CoastPlayInstall.mediaActive(dump("com.coastplay", 6)))       // BUFFERING
        assertTrue(CoastPlayInstall.mediaActive(dump("com.coastplay", 8)))       // CONNECTING
        assertTrue(!CoastPlayInstall.mediaActive(dump("com.spotify.music", 3)))  // someone else playing
    }

    @Test fun audioFocusOnlyFromTheFocusStack() {
        val bt = "Audio Focus stack entries (last is top of stack):\n" +
            "  source:android.os.BinderProxy@1 -- pack: com.android.car -- client: c1 -- gain: AUDIOFOCUS_GAIN -- flags:  -- loss: none -- notified: true -- uid: 1000\n" +
            "  source:android.os.BinderProxy@2 -- pack: com.android.bluetooth -- client: c2 -- gain: AUDIOFOCUS_GAIN -- flags:  -- loss: none -- notified: true -- uid: 1002\n" +
            "\nAudio event log: focus commands as seen by MediaFocusControl\n" +
            "  12-14 09:00:01.000 requestAudioFocus() from uid/pid 10087/4242 clientId=x callingPack=com.coastplay req=1 flags=0x0 sdk=27\n" +
            "  12-14 09:00:02.000 abandonAudioFocus() from uid/pid 10087/4242 clientId=x pack: com.coastplay\n"
        assertTrue(!CoastPlayInstall.holdsAudioFocus(bt))                         // the live car: car and Bluetooth only
        val coast = bt.replace("pack: com.android.bluetooth", "pack: com.coastplay")
        assertTrue(CoastPlayInstall.holdsAudioFocus(coast))
        assertTrue(!CoastPlayInstall.holdsAudioFocus("nothing here"))
    }

    @Test fun usbEvidenceIsAnIphoneOrAnAndroidAutoPhoneNotTheMirroringBox() {
        assertTrue(!CoastPlayInstall.usbProjection(listOf(0x0e8d to 0x2028)))      // MediaTek auto2731-ivt (phonemirrorBox)
        assertTrue(!CoastPlayInstall.usbProjection(emptyList()))
        assertTrue(CoastPlayInstall.usbProjection(listOf(0x0e8d to 0x2028, 0x05ac to 0x12a8)))   // an iPhone
        assertTrue(CoastPlayInstall.usbProjection(listOf(0x18d1 to 0x2d00)))      // a phone in AOA (Android Auto) mode
        assertTrue(CoastPlayInstall.usbProjection(listOf(0x18d1 to 0x2d05)))
        assertTrue(!CoastPlayInstall.usbProjection(listOf(0x18d1 to 0x4ee7)))     // a Pixel in plain MTP mode
    }

    /** Who brings CoastPlay's next build: a car with an older CoastPlay isn't left on it, one with another build is left alone. */
    @Test fun whoDownloadsCoastPlay() {
        val c = "com.coastplay"; val test = "com.coastplay.hudtest"
        for (old in listOf(true, false)) {
            assertEquals(CoastPlayInstall.Supplier.NOVA_FIRST, CoastPlayInstall.supplier(null, null, old))
            assertEquals("hidden by its owner: not installed over that", CoastPlayInstall.Supplier.NOBODY, CoastPlayInstall.supplier(null, null, old, hidden = true))
            assertEquals(CoastPlayInstall.Supplier.NOBODY, CoastPlayInstall.supplier(c, null, old))          // another signer
            assertEquals(CoastPlayInstall.Supplier.NOBODY, CoastPlayInstall.supplier(test, null, old))       // a test build
            assertEquals(CoastPlayInstall.Supplier.COASTPLAY, CoastPlayInstall.supplier(test, test, old))    // (a debug Driftwood)
        }
        assertEquals(CoastPlayInstall.Supplier.COASTPLAY, CoastPlayInstall.supplier(c, c, old = false))
        assertEquals(CoastPlayInstall.Supplier.NOVA_UPDATE, CoastPlayInstall.supplier(c, c, old = true))
    }

    @Test fun aDownloadIsDroppedOnceItIsOfNoUse() {
        assertTrue(CoastPlayInstall.keepsDownload(CoastPlayInstall.Supplier.NOVA_FIRST, 41, 0))
        assertTrue(CoastPlayInstall.keepsDownload(CoastPlayInstall.Supplier.NOVA_UPDATE, 41, 40))
        assertTrue(!CoastPlayInstall.keepsDownload(CoastPlayInstall.Supplier.NOVA_UPDATE, 41, 41))           // installed since
        assertTrue(!CoastPlayInstall.keepsDownload(CoastPlayInstall.Supplier.COASTPLAY, 41, 40))
        assertTrue(!CoastPlayInstall.keepsDownload(CoastPlayInstall.Supplier.NOBODY, 41, 0))
        // the same for the file a restart left (a CoastPlay update that waited for Park when Driftwood updated itself)
        val saved = CoastPlayInstall.waitingRecord("coastplay-icc-follow-1.apk", 10, 5, 41, "k|1", "4.1")
        assertEquals("coastplay-icc-follow-1.apk", CoastPlayInstall.waitingName(saved, 0))
        assertEquals("coastplay-icc-follow-1.apk", CoastPlayInstall.waitingName(saved, 40))
        assertNull(CoastPlayInstall.waitingName(saved, 41))
        assertNull(CoastPlayInstall.waitingName(null, 0))
        assertNull(CoastPlayInstall.waitingName("junk", 0))
    }

    @Test fun aFirstInstallIsOfferedOnceAnUpdateAgainLater() {
        val h = 3_600_000L; val t = 1_800_000_000_000L
        fun offer(update: Boolean, version: Long = 41, offered: Long = 0, thisStart: Boolean = false, at: Long = 0) =
            CoastPlayInstall.mayOffer(update, version, offered, thisStart, t, at)
        assertTrue(offer(update = false))
        assertTrue(!offer(update = false, offered = 41, at = t - 100 * h))          // once per version, however long ago
        assertTrue(!offer(update = false, version = 42, offered = 41, thisStart = true))
        assertTrue(offer(update = false, version = 42, offered = 41))
        // a CoastPlay that can't update itself: a declined update comes back, as in 2.3.2, but not every minute or start
        assertTrue(offer(update = true, offered = 41, at = 0))                      // declined in 2.3.2, which kept no time
        assertTrue(!offer(update = true, offered = 41, at = t - h))
        assertTrue(offer(update = true, offered = 41, at = t - 6 * h, thisStart = true))
        assertTrue(offer(update = true, version = 42, offered = 41, at = t - h))    // a newer one: at once
        assertTrue(offer(update = true, offered = 41, at = t + h))                  // the clock was set back
    }

    @Test fun byItselfOnlyInParkWithDriftwoodInFront() {
        assertEquals(CoastPlayInstall.Step.OPEN, step(G.P))
        assertEquals(CoastPlayInstall.Step.OPEN, step(G.UNKNOWN))                  // this ICC may never read P: as Driftwood's own updates
        for (g in listOf(G.D, G.R, G.N)) assertEquals("$g", CoastPlayInstall.Step.WAIT_PARK, step(g))
        assertEquals(CoastPlayInstall.Step.WAIT_PARK, step(null, speed = 120))
        assertEquals(CoastPlayInstall.Step.CARD, step(G.P, front = false))
        // offered before: kept for the button, whatever the car does
        for (g in listOf(G.P, G.D)) assertEquals(CoastPlayInstall.Step.KEEP, step(g, mayOffer = false))
    }

    @Test fun theOfferedVersionIsRemembered() {
        assertEquals(41L, CoastPlayInstall.askedVersion("ab12|41"))
        assertEquals(0L, CoastPlayInstall.askedVersion(null))
        assertEquals(0L, CoastPlayInstall.askedVersion("junk"))
    }

    @Test fun aDownloadThatWasDeclinedIsKeptWhileItIsCurrent() {
        // no CoastPlay installed, the same build at the link: no new download, due or not, also after a restart
        for (due in listOf(true, false)) assertEquals(CoastPlayInstall.FollowStep.KEEP_WAITING,
            CoastPlayInstall.followStep("k", "k", waitingThere = true, skip = false, quiet = false, fetchDue = due))
        val saved = CoastPlayInstall.waitingRecord("coastplay-icc-follow-1.apk", 10, 5, 41, "k", "4.1")
        assertEquals("k", CoastPlayInstall.restoredWaiting(saved, 10, 5, installed = 0)?.key)
        // a newer one there: downloaded
        assertEquals(CoastPlayInstall.FollowStep.DOWNLOAD,
            CoastPlayInstall.followStep("k2", "k", waitingThere = true, skip = false, quiet = false, fetchDue = true))
    }

    @Test fun aFollowedLinkIsDownloadedAtMostEverySixHoursUnlessAsked() {
        val h = 3_600_000L
        assertTrue(CoastPlayInstall.followFetchDue(100 * h, 0, force = false))              // never downloaded
        assertTrue(!CoastPlayInstall.followFetchDue(100 * h, 99 * h, force = false))        // an hour ago
        assertTrue(CoastPlayInstall.followFetchDue(100 * h, 99 * h, force = true))          // the owner asked
        assertTrue(CoastPlayInstall.followFetchDue(100 * h, 94 * h, force = false))         // six hours on
        assertTrue(CoastPlayInstall.followFetchDue(100 * h, 101 * h, force = false))        // a clock that went back
    }

    @Test fun theSixHourGateNeverDropsTheDownloadThatWaitsForPark() {
        fun step(key: String, waitingKey: String?, there: Boolean, skip: Boolean = false, quiet: Boolean = false, due: Boolean) =
            CoastPlayInstall.followStep(key, waitingKey, there, skip, quiet, due)
        // headers that change on every request: the key no longer matches the waiting one, and the gate is closed
        assertEquals(CoastPlayInstall.FollowStep.KEEP_WAITING, step("e2|d2|10", "e1|d1|10", there = true, due = false))
        // the same after a "not newer" answer less than a day ago
        assertEquals(CoastPlayInstall.FollowStep.KEEP_WAITING, step("e2|d2|10", "e1|d1|10", there = true, quiet = true, due = true))
        // the same build at the link: kept, whatever the gate says
        assertEquals(CoastPlayInstall.FollowStep.KEEP_WAITING, step("e1|d1|10", "e1|d1|10", there = true, due = true))
        // gate closed and nothing waits (or its file is gone): nothing to do
        assertEquals(CoastPlayInstall.FollowStep.NOTHING, step("e2|d2|10", null, there = false, due = false))
        assertEquals(CoastPlayInstall.FollowStep.NOTHING, step("e2|d2|10", "e1|d1|10", there = false, due = false))
        // the build at the link is the one installed (or refused): what waited is obsolete
        assertEquals(CoastPlayInstall.FollowStep.NOTHING, step("e2|d2|10", "e1|d1|10", there = true, skip = true, due = true))
        // gate open and a new build: downloaded
        assertEquals(CoastPlayInstall.FollowStep.DOWNLOAD, step("e2|d2|10", "e1|d1|10", there = true, due = true))
        assertEquals(CoastPlayInstall.FollowStep.DOWNLOAD, step("e2|d2|10", null, there = false, due = true))
    }

    /** A download that broke off is tried again within the hour, and until then the check says so, not "up to date". */
    @Test fun aDownloadThatBrokeOffIsNotUpToDate() {
        fun step(skip: Boolean = false, quiet: Boolean = false, there: Boolean = false, due: Boolean = false, brokeOff: Boolean = true) =
            CoastPlayInstall.followStep("e2", if (there) "e1" else null, there, skip, quiet, due, brokeOff)
        assertEquals(CoastPlayInstall.FollowStep.LATER, step())
        assertEquals(CoastPlayInstall.FollowStep.NOTHING, step(skip = true))                    // installed already
        assertEquals(CoastPlayInstall.FollowStep.NOTHING, step(quiet = true))                   // not newer
        assertEquals(CoastPlayInstall.FollowStep.KEEP_WAITING, step(there = true))
        assertEquals(CoastPlayInstall.FollowStep.NOTHING, step(brokeOff = false))               // downloaded less than 6 h ago
        assertEquals(CoastPlayInstall.FollowStep.DOWNLOAD, step(due = true, brokeOff = false))
        // as failed checks they come 5, 20 and 50 min after the download broke off; the first past the hour downloads
        val failed = listOf(org.oceanlive.nova.update.CheckResult.Failed("the last download didn't finish"))
        var at = 0L; var n = 1
        while (!CoastPlayInstall.followFetchDue(1_000_000_000L + at, 0, force = false, lastTryWall = 1_000_000_000L))
            at += org.oceanlive.nova.update.nextCheckDelay(failed, n++)
        assertEquals(110 * 60_000L, at)
    }

    @Test fun aWaitingDownloadSurvivesARestartInsideSixHours() {
        val name = "coastplay-icc-follow-1a2b.apk"
        val key = "\"tag|x\"|Sat, 19 Dec 2026 10:00:00 GMT|1000"
        val rec = CoastPlayInstall.waitingRecord(name, 1000, 555, version = 130, key = key, label = "1.3|b")
        // after the restart: the file is there as saved and newer than the installed CoastPlay: used again, key intact
        val w = CoastPlayInstall.restoredWaiting(rec, length = 1000, modified = 555, installed = 120)!!
        assertEquals(name, w.name); assertEquals(key, w.key); assertEquals(130L, w.version); assertEquals("1.3/b", w.label)
        // the orphan clean-up keeps it
        assertEquals(name, CoastPlayInstall.waitingName(rec))
        assertTrue(!org.oceanlive.nova.update.orphanFollowed(name, 3_600_000L, held = CoastPlayInstall.waitingName(rec) == name))
        // the link's headers changed and the 6 h gate is closed: the restored download is still installed
        assertEquals(CoastPlayInstall.FollowStep.KEEP_WAITING,
            CoastPlayInstall.followStep("other|key|1000", w.key, waitingThere = true, skip = false, quiet = false, fetchDue = false))
        // not used: file gone, file changed, or not newer any more (installed meanwhile)
        assertNull(CoastPlayInstall.restoredWaiting(rec, length = -1, modified = 0, installed = 120))
        assertNull(CoastPlayInstall.restoredWaiting(rec, length = 999, modified = 555, installed = 120))
        assertNull(CoastPlayInstall.restoredWaiting(rec, length = 1000, modified = 556, installed = 120))
        assertNull(CoastPlayInstall.restoredWaiting(rec, length = 1000, modified = 555, installed = 130))
        assertNull(CoastPlayInstall.restoredWaiting(null, length = 1000, modified = 555, installed = 0))
        assertNull(CoastPlayInstall.restoredWaiting("junk", length = 1000, modified = 555, installed = 0))
    }

    @Test fun theSameBuildAgainIsKnownByItsContent() {
        val sha = "ab".repeat(32)
        // offered before (an install screen for version 120), and CoastPlay has it now: nothing new
        assertTrue(CoastPlayInstall.knownBuild(sha, "$sha|120", installed = 120, refused = null, carState = "com.coastplay:120"))
        assertTrue(CoastPlayInstall.knownBuild(sha, "$sha|120", installed = 121, refused = null, carState = "com.coastplay:121"))
        // offered but not installed (declined): offered again
        assertTrue(!CoastPlayInstall.knownBuild(sha, "$sha|120", installed = 110, refused = null, carState = "com.coastplay:110"))
        assertTrue(!CoastPlayInstall.knownBuild(sha, "$sha|120", installed = 0, refused = null, carState = ":0"))
        // another file
        assertTrue(!CoastPlayInstall.knownBuild("cd".repeat(32), "$sha|120", installed = 120, refused = null, carState = "com.coastplay:120"))
        // refused before: while the car is the same, and for good when the refusal belongs to the file
        assertTrue(CoastPlayInstall.knownBuild(sha, null, 110, refused = "$sha#com.coastplay:110", carState = "com.coastplay:110"))
        assertTrue(!CoastPlayInstall.knownBuild(sha, null, 111, refused = "$sha#com.coastplay:110", carState = "com.coastplay:111"))
        assertTrue(CoastPlayInstall.knownBuild(sha, null, 111, refused = sha, carState = "com.coastplay:111"))
        // nothing stored, or junk
        assertTrue(!CoastPlayInstall.knownBuild(sha, null, 120, null, "com.coastplay:120"))
        assertTrue(!CoastPlayInstall.knownBuild(sha, "junk", 120, null, "com.coastplay:120"))
    }

    /** Too little free space is no download that broke off: the next check says so again and may start at once. */
    @Test fun aDownloadThatNeverStartedIsNoTry() {
        val c = java.io.File("src/main/java/org/oceanlive/nova/icc/CoastPlayInstall.kt").readText().substringAfter("fun fetchFollowed(")
        assertTrue(c.indexOf("not enough free space") in 1 until c.indexOf("putLong(followTriedPref"))
        assertTrue(c.indexOf("putLong(followTriedPref") < c.indexOf("c.inputStream"))
    }

    @Test fun fileShaIsTheContentsSha256() {
        val f = java.io.File.createTempFile("coast", ".apk")
        try {
            f.writeText("abc")
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", CoastPlayInstall.fileSha256(f))
        } finally { f.delete() }
    }
}
