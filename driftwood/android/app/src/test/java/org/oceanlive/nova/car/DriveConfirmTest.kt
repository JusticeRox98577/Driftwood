package org.oceanlive.nova.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.Gear

class DriveConfirmTest {
    /** Feeds (gear, speed in 0.01 km/h) readings every [stepMs] from 0 and returns whether driving was confirmed after each. */
    private fun run(vararg r: Pair<Gear?, Int?>, stepMs: Long = 500): List<Boolean> {
        var s = DriveConfirm.State()
        return r.mapIndexed { i, (g, v) -> s = DriveConfirm.step(s, g, v, i * stepMs); s.driving }
    }

    /** A safe start: the plain cover stays over a video through a gear reading that flickers, and goes in Park at once. */
    @Test fun thePlainCoverStaysUntilParkIsRead() {
        fun cover(wanted: Boolean = false, up: Boolean = true, blocked: Boolean = true, parked: Boolean = false, reverse: Boolean = false, ms: Long = 0) =
            DriveConfirm.plainCover(wanted, up, blocked, parked, reverse, ms)
        assertTrue(cover(wanted = true, up = false))
        assertTrue(cover(ms = DriveConfirm.COVER_KEEP_MS))
        assertFalse(cover(ms = DriveConfirm.COVER_KEEP_MS + 1))
        assertFalse(cover(up = false))
        assertFalse(cover(parked = true))
        assertFalse(cover(reverse = true))                             // never over the camera
        assertFalse(cover(blocked = false))                            // another app in front
    }

    @Test fun onlyRealEvidenceCounts() {
        assertTrue(DriveConfirm.evidence(Gear.D, 0))
        assertTrue(DriveConfirm.evidence(Gear.UNKNOWN, 3_01))
        assertTrue(DriveConfirm.evidence(null, 5_000))
        assertFalse(DriveConfirm.evidence(Gear.UNKNOWN, 0))
        assertFalse(DriveConfirm.evidence(Gear.UNKNOWN, null))
        assertFalse(DriveConfirm.evidence(null, null))                 // no car data
        assertFalse(DriveConfirm.evidence(Gear.P, 0))
        assertFalse(DriveConfirm.evidence(Gear.N, 0))                  // the raw 0 may be what this car sends standing
        assertFalse(DriveConfirm.evidence(Gear.R, 0))                  // Reverse: the camera, Nova steps aside anyway
        assertFalse(DriveConfirm.evidence(Gear.UNKNOWN, 3_00))         // creeping / sensor noise, not driving
        assertFalse(DriveConfirm.evidence(Gear.P, 50_00))              // P read: a speed then is stale, never driving
        assertTrue(run(*Array(40) { Gear.P to 30_00 }).none { it })
    }

    @Test fun unknownGearStandingStillIsNeverDriving() {
        assertTrue(run(*Array(40) { Gear.UNKNOWN to 0 }).none { it })
        assertTrue(run(*Array(40) { Gear.UNKNOWN to null }).none { it })
        assertTrue(run(*Array(40) { null to null }).none { it })
        assertTrue(run(*Array(40) { Gear.N to 0 }).none { it })
        assertTrue(run(*Array(40) { Gear.P to 0 }).none { it })
    }

    @Test fun driveGearHeldForAFewSecondsIsDriving() {
        val r = run(*Array(8) { Gear.D to 0 })                          // 0, 0.5 ... 3.5 s
        assertEquals(listOf(false, false, false, false, false, false, true, true), r)
    }

    @Test fun realSpeedHeldIsDrivingEvenWithUnknownGear() {
        val r = run(*Array(8) { Gear.UNKNOWN to 20_00 })
        assertFalse(r[5]); assertTrue(r[6]); assertTrue(r[7])
    }

    @Test fun aFlickeringGearNeverCounts() {
        // UNKNOWN <-> D every reading (a bad frame), for 20 s: never confirmed
        assertTrue(run(*Array(40) { i -> (if (i % 2 == 0) Gear.D else Gear.UNKNOWN) to 0 }).none { it })
        // P <-> UNKNOWN (this car's P blips) and N blips: never
        assertTrue(run(*Array(40) { i -> (if (i % 3 == 0) Gear.P else Gear.UNKNOWN) to 0 }).none { it })
        assertTrue(run(*Array(40) { i -> (if (i % 2 == 0) Gear.N else Gear.UNKNOWN) to 0 }).none { it })
        // D for 2.5 s, one UNKNOWN, D again: the hold starts over
        val r = run(*(Array(6) { Gear.D to 0 } + arrayOf(Gear.UNKNOWN to 0) + Array(7) { Gear.D to 0 }))
        assertTrue(r.subList(0, 13).none { it }); assertTrue(r[13])
        // a speed spike of one reading: never
        assertTrue(run(*Array(40) { i -> Gear.UNKNOWN to (if (i % 4 == 0) 50_00 else 0) }).none { it })
    }

    @Test fun stoppingEndsTheConfirmationAtOnce() {
        val r = run(*(Array(8) { Gear.UNKNOWN to 30_00 } + arrayOf(Gear.UNKNOWN to 0)))
        assertTrue(r[7]); assertFalse(r[8])
    }

    @Test fun onlyVideoAppsAreCoveredAndOnlyWhenDrivingIsKnown() {
        assertTrue(DriveConfirm.coverVideo(true, "org.schabi.newpipe", overlayShowing = false, reverse = false))
        assertTrue(DriveConfirm.coverVideo(true, "org.mozilla.fennec_fdroid", overlayShowing = false, reverse = false))
        assertFalse(DriveConfirm.coverVideo(false, "org.schabi.newpipe", overlayShowing = false, reverse = false))  // Park / unknown
        assertFalse(DriveConfirm.coverVideo(true, "org.schabi.newpipe", overlayShowing = true, reverse = false))
        assertFalse(DriveConfirm.coverVideo(true, "org.schabi.newpipe", overlayShowing = false, reverse = true))    // camera
        assertFalse(DriveConfirm.coverVideo(true, "com.spotify.music", overlayShowing = false, reverse = false))
        assertFalse(DriveConfirm.coverVideo(true, "com.tomtom.ivi.fisker.product.fiskerapp", overlayShowing = false, reverse = false))
        assertFalse(DriveConfirm.coverVideo(true, "org.oceanlive.nova", overlayShowing = false, reverse = false))
        assertFalse(DriveConfirm.coverVideo(true, null, overlayShowing = false, reverse = false))
        assertFalse(DriveConfirm.isVideoApp("org.schabi.newpipeX"))
        // the other YouTube players owners use are covered too
        for (p in listOf("com.teamsmart.videomanager.tv", "com.liskovsoft.smarttubetv.beta", "org.polymorphicshade.tubular",
                "InfinityLoop1309.NewPipeEnhanced", "com.futo.platformplayer"))
            assertTrue(p, DriveConfirm.coverVideo(true, p, overlayShowing = false, reverse = false))
    }

    @Test fun parkedVideoWithAnUnknownGearStaysOpen() {
        // the owner's case: NewPipe in front, the car standing, gear never read as P
        var s = DriveConfirm.State()
        for (i in 0 until 600) {                                        // 5 minutes of readings
            s = DriveConfirm.step(s, if (i % 50 == 0) Gear.P else Gear.UNKNOWN, 0, i * 500L)
            assertFalse(DriveConfirm.coverVideo(s.driving, "org.schabi.newpipe", overlayShowing = false, reverse = false))
        }
    }

    @Test fun autoKitIsAProjectionAppAndOpensWhileDriving() {
        assertTrue(DriveConfirm.isProjectionApp("cn.manstep.phonemirrorBox"))
        assertFalse(DriveConfirm.coverVideo(true, "cn.manstep.phonemirrorBox", overlayShowing = false, reverse = false))
        assertTrue(Driving.mayOpen("cn.manstep.phonemirrorBox", null, false))
    }
}
