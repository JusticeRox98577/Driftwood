package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Galaxy's dates (ui/Galaxy.kt, GalaxySchedule): May 4 on, May 5 the owner's look back, "Not today", the greeting. */
class GalaxyScheduleTest {
    private val may3 = LocalDate.of(2027, 5, 3)
    private val may4 = LocalDate.of(2027, 5, 4)
    private val may5 = LocalDate.of(2027, 5, 5)

    private fun ms(iso: String) = ZonedDateTime.parse(iso).toInstant().toEpochMilli()

    @Test fun defaultIsOnlyOnMay4() {
        assertEquals(GalaxyMode.MAY4, GalaxyMode.DEFAULT)
        assertEquals(GalaxyMode.MAY4, GalaxyMode.parse(null))
        assertEquals(GalaxyMode.MAY4, GalaxyMode.parse("nonsense"))
        assertEquals(GalaxyMode.ON, GalaxyMode.parse("ON"))
        assertEquals(listOf("Off", "On", "Only on May 4"), GalaxyMode.entries.map { it.label })
    }

    @Test fun may4Only() {
        assertFalse(GalaxySchedule.active(GalaxyMode.MAY4, may3, null))
        assertTrue(GalaxySchedule.active(GalaxyMode.MAY4, may4, null))
        assertFalse(GalaxySchedule.active(GalaxyMode.MAY4, may5, null))
        // every year, leap years too
        assertTrue(GalaxySchedule.active(GalaxyMode.MAY4, LocalDate.of(2028, 5, 4), null))
        assertFalse(GalaxySchedule.active(GalaxyMode.MAY4, LocalDate.of(2027, 4, 5), null))   // not April 5 (day/month mix-up)
        assertFalse(GalaxySchedule.active(GalaxyMode.MAY4, LocalDate.of(2027, 6, 4), null))
    }

    @Test fun onAndOffIgnoreTheDate() {
        for (d in listOf(may3, may4, may5, LocalDate.of(2027, 12, 25))) {
            assertTrue(GalaxySchedule.active(GalaxyMode.ON, d, null))
            assertFalse(GalaxySchedule.active(GalaxyMode.OFF, d, null))
        }
    }

    @Test fun localDateFollowsTheCarsTimeZone() {
        // 03:00 UTC on May 4 is still May 3 evening in California, already May 4 in London
        val t = ms("2027-05-04T03:00:00Z")
        assertEquals(may3, GalaxySchedule.localDate(t, ZoneId.of("America/Los_Angeles")))
        assertEquals(may4, GalaxySchedule.localDate(t, ZoneId.of("Europe/London")))
        // 02:00 UTC on May 5: still May 4 in New York (Galaxy stays), already May 5 in Tokyo (the owner's look is back)
        val u = ms("2027-05-05T02:00:00Z")
        assertTrue(GalaxySchedule.active(GalaxyMode.MAY4, GalaxySchedule.localDate(u, ZoneId.of("America/New_York")), null))
        assertFalse(GalaxySchedule.active(GalaxyMode.MAY4, GalaxySchedule.localDate(u, ZoneId.of("Asia/Tokyo")), null))
        // the first and last minute of May 4, local time
        val berlin = ZoneId.of("Europe/Berlin")
        assertEquals(may4, GalaxySchedule.localDate(ms("2027-05-04T00:00:00+02:00[Europe/Berlin]"), berlin))
        assertEquals(may4, GalaxySchedule.localDate(ms("2027-05-04T23:59:59+02:00[Europe/Berlin]"), berlin))
        assertEquals(may5, GalaxySchedule.localDate(ms("2027-05-05T00:00:00+02:00[Europe/Berlin]"), berlin))
    }

    @Test fun theOwnersLookComesBackOnMay5() {
        assertEquals("Ocean", GalaxySchedule.lookName("Ocean", GalaxyMode.MAY4, may3, null))
        assertEquals("Galaxy", GalaxySchedule.lookName("Ocean", GalaxyMode.MAY4, may4, null))
        assertEquals("Ocean", GalaxySchedule.lookName("Ocean", GalaxyMode.MAY4, may5, null))
        // the saved look is never replaced: whatever it was comes back, Driftwood or a fun one
        assertEquals("Deep Sea", GalaxySchedule.lookName("Deep Sea", GalaxyMode.MAY4, may5, may4))
        assertEquals("Galaxy", GalaxySchedule.lookName("Driftwood", GalaxyMode.ON, may5, null))
        assertEquals("Driftwood", GalaxySchedule.lookName("Driftwood", GalaxyMode.OFF, may4, null))
    }

    @Test fun turnedOffOnMay4StaysOffThatDay() {
        // "Not today" (or picking another look) on May 4
        assertFalse(GalaxySchedule.active(GalaxyMode.MAY4, may4, may4))
        // the next May 4 it's back
        assertTrue(GalaxySchedule.active(GalaxyMode.MAY4, LocalDate.of(2028, 5, 4), may4))
        // picking another look while it shows: May 4 steps aside for the day; On steps aside today, back to "Only on May 4"
        val pick = GalaxySchedule.afterPick(GalaxyMode.MAY4, may4, null)
        assertEquals(GalaxySchedule.Pick(GalaxyMode.MAY4, may4), pick)
        assertFalse(GalaxySchedule.active(pick.mode, may4, pick.offOn))
        val pickOn = GalaxySchedule.afterPick(GalaxyMode.ON, may5, null)
        assertEquals(GalaxySchedule.Pick(GalaxyMode.MAY4, may5), pickOn)
        assertFalse(GalaxySchedule.active(pickOn.mode, may5, pickOn.offOn))
        assertTrue("next May 4 it comes back by itself", GalaxySchedule.active(pickOn.mode, LocalDate.of(2028, 5, 4), pickOn.offOn))
        assertEquals(GalaxySchedule.Pick(GalaxyMode.OFF, null), GalaxySchedule.afterPick(GalaxyMode.OFF, may4, null))
    }

    /** The greeting's "Back to my theme" with Galaxy On (GalaxyTheme.notToday applies afterPick): Galaxy goes for the day. */
    @Test fun notTodayWithGalaxyOn() {
        val p = GalaxySchedule.afterPick(GalaxyMode.ON, may4, null)
        assertFalse(GalaxySchedule.active(p.mode, may4, p.offOn))
        assertEquals("Ocean", GalaxySchedule.lookName("Ocean", p.mode, may4, p.offOn))
        assertFalse(GalaxySchedule.active(p.mode, may5, p.offOn))
    }

    @Test fun greetingOncePerYearInParkOnly() {
        assertTrue(GalaxySchedule.introDue(active = true, today = may4, introYear = 0, parked = true))
        assertTrue(GalaxySchedule.introDue(active = true, today = may4, introYear = 2026, parked = true))
        assertFalse("already shown this year", GalaxySchedule.introDue(active = true, today = may4, introYear = 2027, parked = true))
        assertFalse("never while driving", GalaxySchedule.introDue(active = true, today = may4, introYear = 0, parked = false))
        assertFalse("not with Galaxy off", GalaxySchedule.introDue(active = false, today = may4, introYear = 0, parked = true))
        assertFalse("only on May 4, even with Galaxy On", GalaxySchedule.introDue(active = true, today = may5, introYear = 0, parked = true))
    }

    @Test fun effectsOnlyInParkWithMotion() {
        assertTrue(GalaxySchedule.driftAllowed(parked = true, motion = true))
        assertFalse(GalaxySchedule.driftAllowed(parked = false, motion = true))
        assertFalse(GalaxySchedule.driftAllowed(parked = true, motion = false))
        assertTrue(GalaxySchedule.streakAllowed(parked = true, motion = true, systemAnimScale = 1f))
        assertFalse(GalaxySchedule.streakAllowed(parked = false, motion = true, systemAnimScale = 1f))
        assertFalse(GalaxySchedule.streakAllowed(parked = true, motion = false, systemAnimScale = 1f))
        assertFalse("system animations off", GalaxySchedule.streakAllowed(parked = true, motion = true, systemAnimScale = 0f))
        assertTrue(GalaxySchedule.STREAK_MS <= 400)
    }

    /** Public builds, public repo: our own words and name only. */
    @Test fun ownWordsOnly() {
        val words = (GalaxySchedule.INTRO_LINES + NovaLooks.Galaxy.name + NovaLooks.Galaxy.description).joinToString(" ").lowercase()
        // the names we keep out, ROT13'd so they don't appear in the public source either
        val banned = listOf("fgne jnef", "wrqv", "fvgu", "sbepr", "yvtugfnore", "rcvfbqr", "yhpnf", "qvfarl", "snypba", "qrngu fgne").map { rot13(it) }
        for (w in banned) assertFalse(rot13(w), w in words)
        assertEquals("Galaxy", NovaLooks.Galaxy.name)
    }

    private fun rot13(s: String) = s.map { c ->
        when (c) { in 'a'..'z' -> 'a' + (c - 'a' + 13) % 26; in 'A'..'Z' -> 'A' + (c - 'A' + 13) % 26; else -> c }
    }.joinToString("")

    /** Galaxy isn't one of the picker's looks: it shows over the owner's look, which stays saved. */
    @Test fun notInThePicker() {
        assertFalse(NovaLooks.Galaxy in NovaLooks.all)
        assertEquals(NovaLooks.Driftwood, NovaLooks.byName("Galaxy"))
        try {
            Themes.setForPreview(NovaLooks.Ocean)
            Themes.setGalaxyForPreview(true)
            assertEquals("Galaxy", Themes.current.name)
            Themes.setGalaxyForPreview(false)
            assertEquals("Ocean", Themes.current.name)
        } finally { Themes.setForPreview(NovaLooks.Ocean) }
    }
}
