package org.oceanlive.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The crash window behind safe start, the safe start rules and the Android 8.1 (API 27) launch race test (CrashGuard.kt). */
class CrashGuardTest {
    @Test fun oneOrTwoCrashesAreNoLoop() {
        var t = CrashWindow.record(emptyList(), 100_000)
        assertFalse(CrashWindow.loop(t, 100_000))
        t = CrashWindow.record(t, 130_000)
        assertFalse(CrashWindow.loop(t, 130_000))
        assertEquals(listOf(100_000L, 130_000L), t)
    }

    @Test fun threeWithinAMinuteAreALoop() {
        var t = emptyList<Long>()
        for (now in listOf(100_000L, 120_000L, 159_000L)) t = CrashWindow.record(t, now)
        assertTrue(CrashWindow.loop(t, 159_000))
        // exactly 60 s apart still counts
        t = emptyList()
        for (now in listOf(0L, 30_000L, 60_000L)) t = CrashWindow.record(t, now)
        assertTrue(CrashWindow.loop(t, 60_000))
    }

    @Test fun crashesSpreadOverMoreThanAMinuteAreNoLoop() {
        var t = emptyList<Long>()
        for (now in listOf(0L, 40_000L, 80_000L, 120_001L)) t = CrashWindow.record(t, now)
        assertFalse(CrashWindow.loop(t, 120_001))
        // the old ones are dropped
        assertEquals(listOf(80_000L, 120_001L), t)
    }

    @Test fun anEarlierBootsTimesAreDropped() {
        // elapsedRealtime starts again at a reboot: times "in the future" are from before it
        val t = CrashWindow.record(listOf(5_000_000L, 5_010_000L), 20_000)
        assertEquals(listOf(20_000L), t)
        assertFalse(CrashWindow.loop(t, 20_000))
    }

    @Test fun anEarlierBootsSmallerTimesAreDroppedToo() {
        // boot 1 crashed at 40 s and 50 s of uptime; after a reboot one crash at 70 s is no loop, though all three
        // numbers fall within a minute
        val earlier = listOf(40_000L, 50_000L)
        val t = CrashWindow.record(earlier, 70_000, sameBoot = false)
        assertEquals(listOf(70_000L), t)
        assertFalse(CrashWindow.loop(t, 70_000))
        // the same numbers within one boot are a loop
        assertTrue(CrashWindow.loop(CrashWindow.record(earlier, 70_000, sameBoot = true), 70_000))
    }

    @Test fun bootIdFromTheBootCountOrTheBootTime() {
        assertEquals("c12", CrashWindow.bootId(12, 1_000_000_000L, 5_000L))
        assertEquals(CrashWindow.bootId(-1, 1_700_000_000_000L, 60_000L), CrashWindow.bootId(-1, 1_700_000_090_000L, 150_000L))
        // a later boot (the screen booted again 20 minutes later) is another id
        assertTrue(CrashWindow.bootId(-1, 1_700_000_000_000L, 60_000L) != CrashWindow.bootId(-1, 1_700_001_260_000L, 60_000L))
        assertTrue(CrashWindow.bootId(3, 0, 0) != CrashWindow.bootId(4, 0, 0))
    }

    @Test fun keepsOnlyAFew() {
        var t = emptyList<Long>()
        for (i in 0 until 50) t = CrashWindow.record(t, 1_000L * i)
        assertEquals(CrashWindow.KEEP, t.size)
        assertEquals(49_000L, t.last())
    }

    @Test fun encodingRoundTripsAndToleratesJunk() {
        val t = listOf(1L, 22L, 333L)
        assertEquals(t, CrashWindow.decode(CrashWindow.encode(t)))
        assertEquals(emptyList<Long>(), CrashWindow.decode(null))
        assertEquals(emptyList<Long>(), CrashWindow.decode(""))
        assertEquals(listOf(4L, 6L), CrashWindow.decode("4,x, 6,,"))
    }

    @Test fun describeNamesTheRootCauseAndThread() {
        val e = RuntimeException("wrapper", IllegalStateException("the real one"))
        val d = CrashWindow.describe("main", e)
        assertTrue(d, d.startsWith("IllegalStateException: the real one"))
        assertTrue(d.endsWith("(thread main)"))
        assertTrue(CrashWindow.describe("t", RuntimeException("x".repeat(1000))).length < 300)
        assertEquals("NullPointerException (thread t)", CrashWindow.describe("t", NullPointerException()))
    }

    @Test fun safeStartOnlyForTheVersionThatCrashed() {
        assertTrue(SafeStartRules.active(true, 121, 121))
        assertFalse(SafeStartRules.active(true, 120, 121))     // an update gets a normal start
        assertFalse(SafeStartRules.active(false, 121, 121))
    }

    @Test fun safeStartEndsAtTheNextBoot() {
        assertTrue(SafeStartRules.active(true, 121, 121, "c7", "c7"))
        assertFalse(SafeStartRules.active(true, 121, 121, "c7", "c8"))     // the car restarted
        assertFalse(SafeStartRules.active(true, 121, 121, null, "c8"))     // a flag from before boot ids were stored
        assertEquals(5 * 60_000L, SafeStartRules.EXPIRE_MS)
    }

    @Test fun launchRaceIsRecognised() {
        val race = IllegalArgumentException("reportSizeConfigurations: ActivityRecord not found for: Token{1 null}")
        assertTrue(LaunchRace.isRace(race))
        assertTrue(LaunchRace.isRace(RuntimeException("wrapped", race)))
        val byStack = IllegalArgumentException("ActivityRecord not found").apply {
            stackTrace = arrayOf(StackTraceElement("android.app.ActivityThread", "reportSizeConfigurations", "ActivityThread.java", 3082))
        }
        assertTrue(LaunchRace.isRace(byStack))
        // anything else still ends the app as before
        assertFalse(LaunchRace.isRace(IllegalArgumentException("something else")))
        assertFalse(LaunchRace.isRace(IllegalStateException("reportSizeConfigurations")))
        assertFalse(LaunchRace.isRace(NullPointerException()))
    }

    @Test fun launchRaceNetOnlyOnAndroid8To9() {
        assertTrue(LaunchRace.wanted(28, robolectric = false))
        assertTrue(LaunchRace.wanted(26, robolectric = false))
        assertTrue(LaunchRace.wanted(27, robolectric = false)) // the head unit: Android 8.1
        assertFalse(LaunchRace.wanted(29, robolectric = false))
        assertFalse(LaunchRace.wanted(25, robolectric = false))
        assertFalse(LaunchRace.wanted(28, robolectric = true))
    }
}
