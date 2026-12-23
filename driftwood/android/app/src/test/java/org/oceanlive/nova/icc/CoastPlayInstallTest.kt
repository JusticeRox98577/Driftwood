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

    @Test fun theFirstInstallIsTheStableBuildPinnedToTheMaintainer() {
        val rel = CoastPlayInstall.firstInstallRelease("coastplay-icc")
        org.junit.Assert.assertEquals("https://fiskercharm.com/download/CoastPlay.apk", rel.url)
        org.junit.Assert.assertTrue(!rel.url.contains("beta", ignoreCase = true))
        org.junit.Assert.assertTrue(rel.follow)
        org.junit.Assert.assertEquals(CoastPlayInstall.MAINTAINER_CERT, rel.signer)
        org.junit.Assert.assertEquals("coastplay-icc", rel.target)
        // a followed download installs only when it is signed by exactly the maintainer and nothing is installed newer
        org.junit.Assert.assertNull(CoastPlayInstall.followRefusalOf(listOf(CoastPlayInstall.MAINTAINER_CERT), 7, rel.signer, 0))
        org.junit.Assert.assertNotNull(CoastPlayInstall.followRefusalOf(listOf("ab".repeat(32)), 7, rel.signer, 0))
    }

    @Test fun aTapInstallsAtOnceByItselfOnlyInParkWithDriftwoodInFront() {
        fun step(gear: G?, speed: Int? = 0, front: Boolean = true, tapped: Boolean = false, mayOffer: Boolean = true) =
            CoastPlayInstall.step(tapped, mayOffer, gear, speed, front)
        for (g in listOf(G.P, G.D, G.R, G.N, G.UNKNOWN, null)) for (front in listOf(true, false)) for (mayOffer in listOf(true, false))
            assertEquals("tapped in $g", CoastPlayInstall.Step.OPEN, step(g, 120, front, tapped = true, mayOffer = mayOffer))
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
