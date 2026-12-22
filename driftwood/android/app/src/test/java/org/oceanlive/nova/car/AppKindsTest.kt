package org.oceanlive.nova.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.AppKinds.Kind
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle

class AppKindsTest {
    @Test fun aFailedReadIsTriedAgainAFewTimes() {
        assertEquals(listOf(5_000L, 20_000L, 80_000L, null), (1..4).map { AppKindsLoader.retryAfterMs(it) })
    }

    private val UNDEFINED = -1
    private val AUDIO = 1
    private val MAPS = 6

    // --- the pure classifier ---

    @Test fun classifiesEachKind() {
        assertEquals(Kind.VIDEO_LIST, AppKinds.classify("com.netflix.mediaclient", UNDEFINED, false))
        assertEquals(Kind.VIDEO_LIST, AppKinds.classify("com.liskovsoft.smarttubetv.beta", UNDEFINED, false))   // prefix-matched
        assertEquals(Kind.CATEGORY_VIDEO, AppKinds.classify("tv.example.player", AppKinds.CATEGORY_VIDEO, false))
        assertEquals(Kind.CATEGORY_GAME, AppKinds.classify("com.example.game", AppKinds.CATEGORY_GAME, false))
        assertEquals(Kind.CATEGORY_IMAGE, AppKinds.classify("com.example.photos", AppKinds.CATEGORY_IMAGE, false))
        assertEquals(Kind.BROWSER, AppKinds.classify("com.android.chrome", UNDEFINED, true))
        assertEquals(Kind.OTHER, AppKinds.classify("com.example.notes", UNDEFINED, false))
        assertEquals(Kind.OTHER, AppKinds.classify("com.example.radio", AUDIO, false))
        assertEquals(Kind.OTHER, AppKinds.classify("app.organicmaps", MAPS, false))
    }

    @Test fun theVideoListWinsAndFirefoxStaysOnIt() {
        assertEquals(Kind.VIDEO_LIST, AppKinds.classify("org.mozilla.firefox", UNDEFINED, true))
        assertEquals(Kind.VIDEO_LIST, AppKinds.classify("org.mozilla.focus", AppKinds.CATEGORY_VIDEO, true))
        assertEquals(Kind.VIDEO_LIST, AppKinds.classify("org.schabi.newpipe", UNDEFINED, false))
        assertFalse(DriveConfirm.isVideoApp("org.schabi.newpipeX"))
    }

    @Test fun onlyOtherIsAllowedWhileDriving() {
        for (k in Kind.values()) assertEquals(k.name, k != Kind.OTHER, k.blockedWhileDriving)
    }

    @Test fun buildMapsEveryInstalledApp() {
        val m = AppKinds.build(listOf(AppKinds.Installed("a.browser", UNDEFINED), AppKinds.Installed("a.game", AppKinds.CATEGORY_GAME),
            AppKinds.Installed("a.notes", UNDEFINED)), setOf("a.browser", "not.installed"))
        assertEquals(mapOf("a.browser" to Kind.BROWSER, "a.game" to Kind.CATEGORY_GAME, "a.notes" to Kind.OTHER), m)
        assertNull(m["not.installed"])
    }

    // --- mayOpen / coverVideo matrix ---

    private val parked = Vehicle(Gear.P, 0, true)
    private val driving = Vehicle(Gear.D, 5_000, true)
    private val unknownGear = Vehicle(Gear.UNKNOWN, 0, true)
    private val noData: Vehicle? = null
    private val notParked = listOf(driving, unknownGear, noData)

    private val kinds = mapOf(
        "com.netflix.mediaclient" to Kind.VIDEO_LIST,
        "tv.example.player" to Kind.CATEGORY_VIDEO,
        "com.example.game" to Kind.CATEGORY_GAME,
        "com.example.photos" to Kind.CATEGORY_IMAGE,
        "com.android.chrome" to Kind.BROWSER,
        "com.example.notes" to Kind.OTHER,
        "app.organicmaps" to Kind.OTHER,
        // exceptions that would match a blocked kind
        "org.oceanlive.something" to Kind.CATEGORY_GAME,
        "com.spotify.music" to Kind.CATEGORY_VIDEO,
        "com.coastplay" to Kind.CATEGORY_VIDEO,
        "org.schabi.newpipe" to Kind.VIDEO_LIST,
        Driving.FISKER_UPDATER to Kind.BROWSER,
    )
    private val blocked = listOf("com.netflix.mediaclient", "tv.example.player", "com.example.game", "com.example.photos", "com.android.chrome")
    private val allowed = listOf("com.example.notes", "app.organicmaps")

    private fun open(pkg: String, v: Vehicle?, k: Map<String, Kind>? = kinds, updater: Boolean = false) = Driving.mayOpen(pkg, v, updater, k)
    private fun cover(pkg: String?, k: Map<String, Kind>? = kinds, updater: Boolean = false, driving: Boolean = true) =
        DriveConfirm.coverVideo(driving, pkg, overlayShowing = false, reverse = false, kinds = k, updaterAllowed = updater)

    @Test fun everythingOpensInPark() {
        for (p in blocked + allowed + "not.installed") {
            assertTrue(p, open(p, parked))
            assertTrue(p, open(p, parked, k = null))
        }
    }

    @Test fun blockedKindsWaitForParkWhileDrivingOrWithAnUnknownGear() {
        for (v in notParked) for (p in blocked) assertFalse("$p $v", open(p, v))
    }

    @Test fun otherAppsOpenAtAnySpeedIncludingUnknownGear() {
        for (v in notParked) for (p in allowed) assertTrue("$p $v", open(p, v))
    }

    @Test fun anAppThatCantBeLookedUpIsntOpened() {
        for (v in notParked) assertFalse(open("not.installed", v))
    }

    @Test fun exceptionsOpenAtAnySpeedEvenIfTheyMatch() {
        for (v in notParked) {
            for (p in listOf("org.oceanlive.something", "com.spotify.music", "com.coastplay", "org.schabi.newpipe", "com.google.android.apps.maps"))
                assertTrue("$p $v", open(p, v))
            assertTrue(open(Driving.FISKER_UPDATER, v, updater = true))
            assertFalse(open(Driving.FISKER_UPDATER, v, updater = false))
        }
    }

    @Test fun cacheNotReadyFallsBackToTheOldRule() {
        for (v in notParked) {
            for (p in allowed) assertFalse("$p $v", open(p, v, k = null))
            for (p in blocked) assertFalse("$p $v", open(p, v, k = null))
            assertTrue(open("com.spotify.music", v, k = null))
            assertTrue(open("org.schabi.newpipe", v, k = null))
        }
        assertTrue(cover("com.netflix.mediaclient", k = null))
        assertTrue(cover("org.mozilla.firefox", k = null))
        for (p in listOf("tv.example.player", "com.example.game", "com.example.photos", "com.android.chrome", "com.example.notes"))
            assertFalse(p, cover(p, k = null))
    }

    @Test fun blockedKindsAreCoveredWhenDrivingIsConfirmed() {
        for (p in blocked) {
            assertTrue(p, cover(p))
            assertFalse(p, cover(p, driving = false))          // Park / unknown gear: never covered
            assertFalse(p, DriveConfirm.coverVideo(true, p, overlayShowing = true, reverse = false, kinds = kinds, updaterAllowed = false))
            assertFalse(p, DriveConfirm.coverVideo(true, p, overlayShowing = false, reverse = true, kinds = kinds, updaterAllowed = false))
        }
    }

    @Test fun allowedAppsAndExceptionsAreNotCovered() {
        for (p in allowed + listOf("org.oceanlive.something", "com.spotify.music", "com.coastplay")) assertFalse(p, cover(p))
        assertFalse(cover(null))
        assertFalse(cover(Driving.FISKER_UPDATER, updater = true))
        assertTrue(cover(Driving.FISKER_UPDATER, updater = false))   // a browser unless the owner allows the updater
    }

    @Test fun anAppMissingFromTheReadCacheIsCoveredUnlessExcepted() {
        assertTrue(cover("not.installed"))                       // just installed or updated, reread not finished
        assertFalse(cover("not.installed", k = null))            // cache not read: the video list only
        assertFalse(cover("com.coastplay.hudtest", k = emptyMap()))
        assertFalse(cover("org.oceanlive.other", k = emptyMap()))
    }

    @Test fun exceptionsNeedADotBoundary() {
        for (v in notParked) {
            assertFalse(open("org.schabi.newpipelegacy", v, k = kinds + ("org.schabi.newpipelegacy" to Kind.OTHER)))
            assertFalse(open("com.wazeX", v, k = kinds + ("com.wazeX" to Kind.CATEGORY_GAME)))
            assertTrue(open("com.waze.beta", v))
            assertTrue(open("com.coastplay.hudtest", v))
        }
        assertTrue(DriveConfirm.isVideoApp("org.schabi.newpipelegacy"))
        assertTrue(cover("org.schabi.newpipelegacy", k = kinds + ("org.schabi.newpipelegacy" to Kind.OTHER)))
        assertTrue(cover("com.spotify.musicX", k = kinds + ("com.spotify.musicX" to Kind.CATEGORY_VIDEO)))
        assertFalse(cover("com.spotify.music.beta", k = kinds + ("com.spotify.music.beta" to Kind.CATEGORY_VIDEO)))
    }

    @Test fun newPipeOpensForAudioButItsVideoIsStillCovered() {
        assertTrue(open("org.schabi.newpipe", driving))
        assertTrue(cover("org.schabi.newpipe"))
    }
}
