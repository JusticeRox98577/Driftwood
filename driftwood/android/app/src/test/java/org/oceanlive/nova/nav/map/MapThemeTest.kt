package org.oceanlive.nova.nav.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.nav.map.MapTheme.Mode
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone
import kotlin.math.abs

class MapThemeTest {
    private val pullmanLat = 46.7298
    private val pullmanLon = -117.1817
    private val pacific = ZoneId.of("America/Los_Angeles")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int, zone: ZoneId = pacific) =
        ZonedDateTime.of(y, mo, d, h, mi, 0, 0, zone).toInstant().toEpochMilli()
    private fun near(expected: Long, actual: Long, minutes: Int = 3) =
        assertTrue("off by ${(actual - expected) / 60_000.0} min", abs(actual - expected) <= minutes * 60_000L)

    @Test fun pullmanSunriseAndSunsetMatchTheAlmanac() {
        // NOAA's solar calculator: 21 June 2026 sunrise 04:54 PDT, sunset 20:46 PDT; 21 Dec 2026 sunrise 07:30 PST, sunset 16:03 PST
        val june = MapTheme.Sun.times(pullmanLat, pullmanLon, at(2026, 6, 21, 13, 0))!!
        near(at(2026, 6, 21, 4, 54), june.riseMs); near(at(2026, 6, 21, 20, 46), june.setMs)
        val dec = MapTheme.Sun.times(pullmanLat, pullmanLon, at(2026, 12, 21, 12, 0))!!
        near(at(2026, 12, 21, 7, 30), dec.riseMs); near(at(2026, 12, 21, 16, 3), dec.setMs)
    }

    @Test fun nightAroundMidnightOnBothSides() {
        assertEquals(true, MapTheme.Sun.isNight(pullmanLat, pullmanLon, at(2026, 12, 13, 23, 30)))
        assertEquals(true, MapTheme.Sun.isNight(pullmanLat, pullmanLon, at(2026, 12, 14, 0, 30)))
        assertEquals(true, MapTheme.Sun.isNight(pullmanLat, pullmanLon, at(2026, 12, 13, 17, 0)))
        assertEquals(false, MapTheme.Sun.isNight(pullmanLat, pullmanLon, at(2026, 12, 13, 12, 0)))
        assertEquals(false, MapTheme.Sun.isNight(pullmanLat, pullmanLon, at(2026, 6, 21, 20, 0)))   // long June evening
        assertEquals(true, MapTheme.Sun.isNight(pullmanLat, pullmanLon, at(2026, 6, 21, 4, 0)))
        // the other side of the world (Sydney, UTC+11 in December)
        val syd = ZoneId.of("Australia/Sydney")
        assertEquals(false, MapTheme.Sun.isNight(-33.87, 151.21, at(2026, 12, 13, 12, 0, syd)))
        assertEquals(true, MapTheme.Sun.isNight(-33.87, 151.21, at(2026, 12, 13, 23, 0, syd)))
    }

    @Test fun polarDayAndNight() {
        val tromsoLat = 69.65; val tromsoLon = 18.96
        val utc = ZoneId.of("UTC")
        assertNull(MapTheme.Sun.times(tromsoLat, tromsoLon, at(2026, 6, 21, 0, 0, utc)))
        assertEquals(false, MapTheme.Sun.isNight(tromsoLat, tromsoLon, at(2026, 6, 21, 0, 0, utc)))   // midnight sun
        assertEquals(true, MapTheme.Sun.isNight(tromsoLat, tromsoLon, at(2026, 12, 21, 12, 0, utc)))  // polar night
        assertNull(MapTheme.Sun.isNight(Double.NaN, 0.0, 0L))
        assertNull(MapTheme.Sun.isNight(91.0, 0.0, 0L))
        assertNotNull(MapTheme.Sun.isNight(0.0, 0.0, 0L))
    }

    @Test fun modesAndClockFallback() {
        val tz = TimeZone.getTimeZone("America/Los_Angeles")
        val noon = at(2026, 12, 13, 12, 0); val evening = at(2026, 12, 13, 18, 0)
        assertFalse(MapTheme.night(Mode.DAY, pullmanLat, pullmanLon, evening, tz))
        assertTrue(MapTheme.night(Mode.NIGHT, pullmanLat, pullmanLon, noon, tz))
        assertTrue(MapTheme.night(Mode.AUTO, pullmanLat, pullmanLon, evening, tz))     // sun set at 16:0x
        assertFalse(MapTheme.night(Mode.AUTO, pullmanLat, pullmanLon, noon, tz))
        // no position: the sun at a position guessed from the zone (Pacific: 120 W, 40 N), not a fixed 19:00
        assertTrue("18:00 in December is night (it was day by the old 19:00 rule)", MapTheme.night(Mode.AUTO, null, null, evening, tz))
        assertTrue(MapTheme.night(Mode.AUTO, null, null, at(2026, 12, 13, 6, 59), tz))
        assertFalse(MapTheme.night(Mode.AUTO, null, null, noon, tz))
        assertFalse(MapTheme.night(Mode.AUTO, null, null, at(2026, 6, 21, 20, 0), tz))   // a June evening is still light
        assertEquals(40.0 to -120.0, MapTheme.guessPosition(tz))
        assertEquals(-35.0 to 150.0, MapTheme.guessPosition(TimeZone.getTimeZone("Australia/Sydney")))
        assertEquals(listOf(true, false, false, true), listOf(6, 7, 18, 19).map { MapTheme.nightByHour(it) })
    }
    @Test fun pullmanAtDuskIsNightAndSummerAfternoonIsDay() {
        val utc = ZoneId.of("UTC")
        // the owner's photo: Pullman WA, 17:47 PST on 13 Dec = 01:47 UTC on 14 Dec, sunset was ~16:00
        val dusk = at(2026, 12, 14, 1, 47, utc)
        assertTrue(MapTheme.night(Mode.AUTO, 46.73, -117.18, dusk, TimeZone.getTimeZone("UTC")))
        assertTrue(MapTheme.night(Mode.AUTO, 46.73, -117.18, dusk, TimeZone.getTimeZone("Asia/Shanghai")))   // the zone doesn't matter with a position
        // a July afternoon (13:00 PDT)
        assertFalse(MapTheme.night(Mode.AUTO, 46.73, -117.18, at(2026, 7, 1, 13, 0), TimeZone.getTimeZone("UTC")))
        // the same moment before the first fix (no position, nothing remembered): the zone's guess says night too
        assertTrue(MapTheme.night(Mode.AUTO, null, null, dusk, TimeZone.getTimeZone("America/Los_Angeles")))
        assertFalse(MapTheme.night(Mode.AUTO, null, null, at(2026, 7, 1, 13, 0), TimeZone.getTimeZone("America/Los_Angeles")))
    }

    @Test fun aWallClockHoursOffIsCorrectedByTheFixTime() {
        val utc = ZoneId.of("UTC")
        val trueNow = at(2026, 12, 14, 1, 47, utc)
        // a head unit whose clock holds local time as if it were UTC: 17:47 "UTC", 8 h behind the real time
        val wrongWall = at(2026, 12, 13, 17, 47, utc)
        assertFalse("the bug: by the wall clock it looks like 09:47 in Pullman", MapTheme.night(Mode.AUTO, 46.73, -117.18, wrongWall))
        // the GPS fix 3 s ago carries the satellites' time
        val elapsedNow = 5_000_000L
        val fixed = MapTheme.clockMs(wrongWall, trueNow - 3_000, elapsedNow - 3_000, elapsedNow)
        assertEquals(trueNow, fixed)
        assertTrue(MapTheme.night(Mode.AUTO, 46.73, -117.18, fixed))
        // a right wall clock is kept (no jitter from the fix), as is the wall clock for a fix without a usable time
        assertEquals(trueNow, MapTheme.clockMs(trueNow, trueNow - 3_000 + 20_000, elapsedNow - 3_000, elapsedNow))
        assertEquals(wrongWall, MapTheme.clockMs(wrongWall, 0L, elapsedNow - 3_000, elapsedNow))
        assertEquals(wrongWall, MapTheme.clockMs(wrongWall, trueNow, 0L, elapsedNow))
        // a fix from more than 12 h ago (or from before a reboot) doesn't override the clock
        assertEquals(wrongWall, MapTheme.clockMs(wrongWall, trueNow, elapsedNow - 13 * 3_600_000L, elapsedNow))
        assertEquals(wrongWall, MapTheme.clockMs(wrongWall, trueNow, elapsedNow + 1, elapsedNow))
    }
}
