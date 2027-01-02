package org.oceanlive.nova.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.cos

/** Synthetic drives only, in the middle of the sea (0..2 N, 30 W). */
class TripRoutesTest {
    private val t0 = 1_000_000_000_000L
    /** Metres north and east of the made-up start, as degrees. */
    private fun lat(n: Double) = 1.0 + n / 111_195
    private fun lon(e: Double) = -30.0 + e / (111_195 * cos(Math.toRadians(1.0)))

    private class Drive(val b: RouteBuilder, var ms: Long = 0)
    private fun Drive.at(n: Double, e: Double, stepMs: Long = 2000, acc: Double = 5.0): Boolean {
        ms += stepMs
        return b.add(lat(n), lon(e), acc, t0 + ms, ms)
    }

    @Test fun straightRoadsAreThinAndTurnsAreKept() {
        val d = Drive(RouteBuilder(t0))
        for (i in 0..100) d.at(i * 30.0, 0.0)                    // 3 km north at 54 km/h
        val straight = d.b.points.size
        assertTrue("$straight points for 3 km", straight in 14..17)
        for (i in 1..3) d.at(3000.0, i * 30.0)                   // a right turn
        assertTrue(d.b.points.size > straight)
        assertTrue(d.b.points.last().lon5 > d.b.points.first().lon5)
    }

    @Test fun aStandingCarAddsNothing() {
        val d = Drive(RouteBuilder(t0))
        d.at(0.0, 0.0)
        for (i in 1..1000) d.at((i % 5) * 4.0, (i % 3) * 4.0)      // GPS wandering at a light
        assertEquals(1, d.b.points.size)
    }

    @Test fun badPositionsAreLeftOut() {
        val b = RouteBuilder(t0)
        assertFalse(b.add(Double.NaN, -30.0, 5.0, t0, 0))
        assertFalse(b.add(0.0, 0.0, 5.0, t0, 0))
        assertFalse(b.add(91.0, -30.0, 5.0, t0, 0))
        assertFalse(b.add(1.0, -30.0, 80.0, t0, 0))                // too rough
        assertFalse(b.add(1.0, -30.0, Double.NaN, t0, 0))
        assertTrue(b.points.isEmpty())
        val d = Drive(RouteBuilder(t0))
        d.at(0.0, 0.0); d.at(30.0, 0.0)
        assertFalse("20 km in 2 s", d.at(20_000.0, 0.0))
        assertTrue(d.at(230.0, 0.0, stepMs = 10_000))
        // the first position was the wrong one: the real ones win after a few
        val w = Drive(RouteBuilder(t0))
        w.at(50_000.0, 0.0)
        for (i in 0..10) w.at(i * 30.0, 0.0)
        assertTrue(w.b.points.isNotEmpty() && w.b.points.all { it.lat5 < 100_400 })
    }

    @Test fun aTunnelIsAGap() {
        val d = Drive(RouteBuilder(t0))
        d.at(0.0, 0.0); d.at(30.0, 0.0)
        assertTrue(d.at(8_000.0, 0.0, stepMs = 5 * 60_000L))        // out again, 5 min later
        assertEquals(2, d.b.points.size)
    }

    @Test fun aLongTripGetsCoarserNotLonger() {
        val d = Drive(RouteBuilder(t0))
        for (i in 0..20_000) d.at(i * 50.0 % 180_000, 0.0 + i / 3600 * 60.0)
        assertTrue(d.b.points.size in RouteBuilder.MAX_POINTS / 2..RouteBuilder.MAX_POINTS)
        assertEquals("the start stays", 0, d.b.points.first().sec - 2)
        assertTrue(d.b.points.zipWithNext().all { (a, b) -> a.sec <= b.sec })
        assertTrue(TripRoutes.encode(d.b.finish(t0 + d.ms)).size <= 18 * 1024 + 16)
    }

    @Test fun theClockBeingSetNeverRunsTimeBack() {
        val b = RouteBuilder(t0)
        b.add(lat(0.0), lon(0.0), 5.0, t0 + 60_000, 0)
        b.add(lat(300.0), lon(0.0), 5.0, t0 - 3_600_000, 20_000)     // an hour back
        b.add(lat(600.0), lon(0.0), 5.0, t0 + 90_000, 40_000)
        assertEquals(listOf(60, 60, 90), b.points.map { it.sec })
    }

    /** The car's clock is set in mid-trip: the start moves with it, and the route carries on under the new one. */
    @Test fun theClockBeingSetMovesTheRouteWithItsTrip() {
        val h = 3_600_000L
        fun live(since: Long, mono: Long? = 5_000, trip: Boolean = true) = LiveRecording(trip, since, 1.0, 0.0, null, null, mono)
        assertEquals(t0 + h, TripRoutes.startNow(t0, 5_000, live(t0 + h)))
        assertEquals("still the same", null, TripRoutes.startNow(t0, 5_000, live(t0)))
        assertEquals("over", null, TripRoutes.startNow(t0, 5_000, null))
        assertEquals("another trip", null, TripRoutes.startNow(t0, 5_000, live(t0 + h, mono = 900_000)))
        assertEquals("a charge", null, TripRoutes.startNow(t0, 5_000, live(t0 + h, trip = false)))
        assertEquals("after a restart nothing is known of it", null, TripRoutes.startNow(t0, null, live(t0 + h, mono = null)))
        // a position is timed from the trip's start, whatever the clock says at that moment
        assertEquals(t0 + 60_000, TripRoutes.wallNow(t0, 5_000, now = 65_000, clock = t0 + h))
        assertEquals("the clock is all there is", t0 + h, TripRoutes.wallNow(t0, null, now = 65_000, clock = t0 + h))
        // one route: the points before and after, with their times running on
        val before = RouteBuilder(t0)
        for (i in 0..10) before.add(lat(i * 110.0), lon(0.0), 5.0, TripRoutes.wallNow(t0, 5_000, 5_000 + i * 10_000L), 5_000 + i * 10_000L)
        val after = RouteBuilder(t0 + h, TripRoutes.decode(TripRoutes.encode(before.points)))
        for (i in 11..20) after.add(lat(i * 110.0), lon(0.0), 5.0, TripRoutes.wallNow(t0 + h, 5_000, 5_000 + i * 10_000L), 5_000 + i * 10_000L)
        assertEquals(before.points, after.points.take(before.points.size))
        assertEquals((0..20 step 2).map { it * 10 }, after.points.map { it.sec })
        val src = File("src/main/java/org/oceanlive/nova/car/TripRoutes.kt").readText().substringAfter("} finally {").substringBefore("private fun dir(")
        assertTrue("moved, not deleted", src.indexOf("renameTo(file(app, next))") in 0 until src.indexOf("file(app, start).delete()"))
    }

    @Test fun theLastPositionIsTheEnd() {
        val d = Drive(RouteBuilder(t0))
        for (i in 0..12) d.at(i * 30.0, 0.0)
        val r = d.b.finish(t0 + 20_000)                              // parked 6 s before the last fix
        assertEquals(Math.round(lat(360.0) * 1e5).toInt(), r.last().lat5)
        assertTrue(r.all { it.sec <= 20 })
        assertTrue(RouteBuilder(t0).finish(t0 + 1000).isEmpty())
    }

    @Test fun aRestartCarriesOn() {
        val d = Drive(RouteBuilder(t0))
        for (i in 0..20) d.at(i * 30.0, 0.0)
        val saved = TripRoutes.decode(TripRoutes.encode(d.b.points))
        assertEquals(d.b.points, saved)
        val again = Drive(RouteBuilder(t0, saved), d.ms + 90_000)
        assertTrue(again.at(2_000.0, 0.0))
        assertEquals(saved.size + 1, again.b.points.size)
    }

    @Test fun damagedFilesGiveWhatIsWhole() {
        val points = listOf(RoutePoint(0, 100_000, -3_000_000), RoutePoint(9, 100_300, -3_000_000))
        val bytes = TripRoutes.encode(points)
        assertEquals(points.take(1), TripRoutes.decode(bytes.copyOf(bytes.size - 1)))
        assertTrue(TripRoutes.decode(ByteArray(0)).isEmpty())
        assertTrue(TripRoutes.decode(ByteArray(40) { 7 }).isEmpty())
        assertEquals(points.take(1), TripRoutes.decode(TripRoutes.encode(points.take(1) + RoutePoint(9, 99_000_000, 0))))
    }

    @Test fun routesGoWithTheirTrips() {
        val old = 60 * 60_000L
        fun s(start: Long, bytes: Long = 10, age: Long = old) = TripRoutes.Saved(start, bytes, age)
        assertEquals(setOf(1L), TripRoutes.toDelete(listOf(s(1), s(2), s(3)), setOf(2, 3), null))
        assertEquals("history cleared", setOf(1L, 2L), TripRoutes.toDelete(listOf(s(1), s(2), s(3)), emptySet(), current = 3))
        assertEquals("maybe still open after a restart", emptySet<Long>(), TripRoutes.toDelete(listOf(s(3, age = 60_000)), emptySet(), null))
        assertEquals("the one that goes on, also past the limit and not in the history", setOf(2L), TripRoutes.toDelete(listOf(s(1), s(2), s(3)), setOf(2, 3), current = 1, maxTotal = 15))
        assertEquals("the oldest past the limit", setOf(1L), TripRoutes.toDelete(listOf(s(1), s(2), s(3)), setOf(1, 2, 3), null, maxTotal = 25))
    }

    /** The switch must not come back from a backup, and routes must stay out of one. */
    @Test fun nothingOfItIsBackedUp() {
        for ((f, times) in listOf("backup_rules" to 1, "data_extraction_rules" to 2))
            assertEquals(f, times, Regex("path=\"${org.oceanlive.nova.icc.HistoryProvider.PREFS}\\.xml\"").findAll(File("src/main/res/xml/$f.xml").readText()).count())
        val src = File("src/main/java/org/oceanlive/nova/car/TripRoutes.kt").readText()
        assertFalse(Regex("[^p]filesDir").containsMatchIn(src.replace("noBackupFilesDir", "")))
        assertFalse(Regex("(^|[^A-Za-z])Log[.]|DriveLog|println").containsMatchIn(src))
    }
}
