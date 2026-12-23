package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.oceanlive.nova.SecretPrefsTest.Fake
import org.oceanlive.nova.car.ChargeSession
import org.oceanlive.nova.car.RoutePoint
import org.oceanlive.nova.car.Trip
import org.oceanlive.nova.car.TripStore
import org.oceanlive.nova.car.V12Point
import org.oceanlive.nova.car.V12Store
import org.oceanlive.nova.icc.HistoryProvider.Range

/** Synthetic records only. */
class HistoryProviderTest {
    private val h = 3_600_000L
    private fun trip(start: Long, km: Double = 12.3456) = Trip(start, start + h, km, true, 2.50004, 0.4, 80.04, 76.0, 21.0)

    private fun row(columns: List<String>, r: List<Any?>): Map<String, Any?> {
        assertEquals(columns.size, r.size)
        return columns.zip(r).toMap()
    }

    @Test fun aTripsRow() {
        val r = row(HistoryProvider.TRIPS, HistoryProvider.trips(listOf(trip(10 * h)), Range()).single())
        assertEquals(mapOf("id" to 10 * h, "start" to 10 * h, "end" to 11 * h, "distance_km" to 12.346, "soc_start" to 80.0,
            "soc_end" to 76.0, "used_kwh" to 2.5, "regen_kwh" to 0.4, "start_lat" to null, "start_lon" to null, "end_lat" to null,
            "end_lon" to null, "has_route" to 0), r)
        // no power reading and no battery %: null, not 0
        val bare = row(HistoryProvider.TRIPS, HistoryProvider.trips(listOf(Trip(h, 2 * h, 5.0, false, 0.0, 0.0)), Range()).single())
        for (k in listOf("soc_start", "soc_end", "used_kwh", "regen_kwh")) assertNull(k, bare[k])
    }

    /** Made-up positions in the middle of the sea. */
    private val route = listOf(RoutePoint(5, 100_000, -300_000), RoutePoint(1800, 105_000, -300_000), RoutePoint(3590, 110_012, -299_001))

    @Test fun aTripWithARoute() {
        fun row(p: List<RoutePoint>) = row(HistoryProvider.TRIPS, HistoryProvider.trips(listOf(trip(10 * h)), Range()) { HistoryProvider.ends(it, p) }.single())
        val r = row(route)
        assertEquals(listOf<Any?>(1.0, -3.0, 1.10012, -2.99001, 1), listOf("start_lat", "start_lon", "end_lat", "end_lon", "has_route").map { r[it] })
        // sharing switched on under way, or GPS lost long before the end: that isn't where it started or ended
        val late = row(route.drop(1)); val cut = row(route.take(2))
        assertNull(late["start_lat"]); assertNull(late["start_lon"]); assertEquals(1.10012, late["end_lat"]); assertEquals(1, late["has_route"])
        assertNull(cut["end_lat"]); assertNull(cut["end_lon"]); assertEquals(1.0, cut["start_lat"])
        assertEquals(listOf(listOf<Any?>(10 * h + 5000, 1.0, -3.0), listOf<Any?>(10 * h + 1_800_000, 1.05, -3.0), listOf<Any?>(10 * h + 3_590_000, 1.10012, -2.99001)),
            HistoryProvider.routeRows(10 * h, route))
        assertEquals(HistoryProvider.ROUTE.size, HistoryProvider.routeRows(1, route).first().size)
        for (bad in listOf(null, "", "x", "1.5")) try { HistoryProvider.tripId(bad); fail("taken: $bad") } catch (_: IllegalArgumentException) {}
    }

    @Test fun aChargesRow() {
        val c = ChargeSession(h, 3 * h, 21.98765, false, 40.0, 70.0, 11.123, listOf(10.94f, 11f, 3f), cost = 5.0)
        val r = row(HistoryProvider.CHARGES, HistoryProvider.charges(listOf(c), Range()).single())
        assertEquals(mapOf("id" to h, "start" to h, "end" to 3 * h, "soc_start" to 40.0, "soc_end" to 70.0, "energy_kwh" to 21.988,
            "energy_estimated" to 0, "peak_kw" to 11.12, "curve_kw" to "10.9,11.0,3.0"), r)
        val bare = row(HistoryProvider.CHARGES, HistoryProvider.charges(listOf(ChargeSession(h, 2 * h, 6.0, true)), Range()).single())
        assertEquals(1, bare["energy_estimated"])
        assertNull(bare["peak_kw"]); assertNull(bare["curve_kw"])
        assertNull(HistoryProvider.curve(listOf(1f, Float.NaN)))
    }

    @Test fun a12VRow() {
        val rows = HistoryProvider.v12(listOf(V12Point(2000, null, 10.1), V12Point(1000, 12.55, null, loaded = true)), Range())
        assertEquals(listOf(listOf<Any?>(1000L, 1000L, 12.55, null, 1), listOf<Any?>(2000L, 2000L, null, 10.1, 0)), rows)
    }

    /** Columns are a promise: a price, an address or a note must never slip in. */
    @Test fun onlyTheseColumns() {
        assertEquals(listOf("id", "start", "end", "distance_km", "soc_start", "soc_end", "used_kwh", "regen_kwh",
            "start_lat", "start_lon", "end_lat", "end_lon", "has_route"), HistoryProvider.TRIPS)
        assertEquals(listOf("time", "lat", "lon"), HistoryProvider.ROUTE)
        assertEquals(listOf("id", "start", "end", "soc_start", "soc_end", "energy_kwh", "energy_estimated", "peak_kw", "curve_kw"), HistoryProvider.CHARGES)
        assertEquals(listOf("id", "time", "rest_v", "dip_v", "loaded"), HistoryProvider.V12)
    }

    @Test fun readsOnlyWhatIsNewPageByPage() {
        val all = (1..7L).map { trip(it * 10 * h) }.reversed()                       // newest first, as Driftwood keeps them
        fun ids(r: Range) = HistoryProvider.trips(all, r).map { it[0] as Long / (10 * h) }
        assertEquals((1..7L).toList(), ids(Range()))
        val seen = ArrayList<Long>()
        var since = Long.MIN_VALUE
        while (true) {
            val page = HistoryProvider.trips(all, Range(since, limit = 3))
            if (page.isEmpty()) break
            seen += page.map { it[0] as Long / (10 * h) }
            since = page.last()[2] as Long
        }
        assertEquals((1..7L).toList(), seen)
        // since is left out, until is in
        assertEquals(listOf(4L, 5L), ids(Range(since = 31 * h, until = 51 * h)))
        // the same id twice, or a record without a real start: once, and not at all
        assertEquals(1, HistoryProvider.trips(listOf(trip(h), trip(h), trip(0)), Range()).size)
    }

    @Test fun nothingOfTheHistoryUntilShared() {
        assertTrue(listOf("info", "trips", "route", "charges", "v12").all { HistoryProvider.open(it, shared = true) })
        assertEquals(listOf("info"), listOf("info", "trips", "route", "charges", "v12").filter { HistoryProvider.open(it, shared = false) })
    }

    /** The reason to share is a CoastPlay that is there: gone, or another app under its name, and sharing ends. */
    @Test fun sharingEndsWithoutCoastPlay() {
        val ok = listOf(CoastPlayInstall.MAINTAINER_CERT)
        assertEquals(true, HistoryProvider.hereOf { p -> if (p == "com.coastplay") ok else emptyList() })
        assertEquals("removed", false, HistoryProvider.hereOf { emptyList() })
        assertEquals("another signature under its name", false, HistoryProvider.hereOf { listOf("00".repeat(32)) })
        assertNull("Android couldn't say", HistoryProvider.hereOf { null })
        assertEquals("one known is enough", true, HistoryProvider.hereOf { p -> if (p == "com.coastplay") ok else null })
        for (choice in listOf(null, true, false)) for (was in listOf(true, false)) {
            assertFalse("without CoastPlay never", HistoryProvider.sharedOf(choice, here = false, was = was))
            assertEquals("never changed on a guess", was && choice != false, HistoryProvider.sharedOf(choice, here = null, was = was))
        }
        // looked at when the recorder starts, and when CoastPlay is installed or removed
        val src = java.io.File("src/main/java/org/oceanlive/nova/car/TripRoutes.kt").readText()
        assertTrue(src.substringAfter("fun start(context: Context) {").substringBefore("scope.launch {").contains("HistoryProvider.refresh(app)"))
        assertTrue(src.substringAfter("private fun watchCoastPlay(").substringBefore("fun setOn(")
            .let { "ACTION_PACKAGE_REMOVED" in it && "ACTION_PACKAGE_ADDED" in it && "HistoryProvider.refresh(app)" in it })
    }

    private fun Fake.sharedWith(here: Boolean?): Boolean { HistoryProvider.settled(this, here); return HistoryProvider.shared(this) }

    @Test fun onByItselfOnlyWithCoastPlay() {
        val p = Fake()
        assertFalse("nothing looked at yet", HistoryProvider.shared(p))
        assertFalse("no CoastPlay", p.sharedWith(false))
        assertFalse("not on a guess", p.sharedWith(null))
        assertEquals("CoastPlay is there", HistoryProvider.SHARE_BY_DEFAULT, p.sharedWith(true))
        assertEquals("still, when Android can't say", HistoryProvider.SHARE_BY_DEFAULT, p.sharedWith(null))
        assertFalse("no choice was stored for the owner", p.contains(HistoryProvider.PREF))
        // the one constant turns the default around; a choice counts either way
        assertTrue(HistoryProvider.sharedOf(null, here = true, was = false, default = true))
        assertFalse(HistoryProvider.sharedOf(null, here = true, was = false, default = false))
        assertTrue(HistoryProvider.sharedOf(true, here = true, was = false, default = false))
    }

    @Test fun anOwnersOffStaysOffThroughRemovalAndReinstall() {
        val p = Fake()
        p.sharedWith(true)
        HistoryProvider.choose(p, on = false, here = true)
        for (here in listOf(true, null, false, null, true)) assertFalse("$here", p.sharedWith(here))
        // also when it was turned off while Android couldn't say whether CoastPlay is there
        val q = Fake(); q.sharedWith(true)
        HistoryProvider.choose(q, on = false, here = null)
        assertFalse(q.sharedWith(true))
    }

    @Test fun removalEndsItAndLeavesTheChoice() {
        for (choice in listOf(null, true)) {
            val p = Fake()
            p.sharedWith(true)
            if (choice != null) HistoryProvider.choose(p, choice, here = true)
            assertFalse("removed", p.sharedWith(false))
            assertEquals("nothing is answered any more", listOf("info"),
                listOf("info", "trips", "route", "charges", "v12").filter { HistoryProvider.open(it, HistoryProvider.shared(p)) })
            assertEquals("installed again", choice ?: HistoryProvider.SHARE_BY_DEFAULT, p.sharedWith(true))
        }
        val p = Fake()
        HistoryProvider.choose(p, on = true, here = false)
        assertFalse("nobody to share with: not taken", p.contains(HistoryProvider.PREF))
    }

    /** What the owner reads says so while it is on by itself. */
    @Test fun theOwnerIsTold() {
        assertTrue(org.oceanlive.nova.ui.TRIPS_SHARED_TEXT.let { "recorded with their route" in it && "Settings, Trips" in it })
        val row = java.io.File("src/main/java/org/oceanlive/nova/ui/TripsScreen.kt").readText().substringAfter("private fun ShareHistoryRow(")
        assertTrue("new trips are recorded with their route" in row)
        // this build's own help: the website's guide describes the released version, which may not have the switch yet
        val help = java.io.File("src/main/assets/help/nova_help.json").readText()
            .substringAfter("12V history with CoastPlay/CoastPilot: ", "").substringBefore('\n')
        assertEquals(HistoryProvider.SHARE_BY_DEFAULT, "Default: On" in help)
    }

    @Test fun theRangeAskedFor() {
        assertEquals(Range(), HistoryProvider.range(null, null, null))
        assertEquals(Range(5, 9, 2), HistoryProvider.range("5", "9", "2"))
        assertEquals(HistoryProvider.MAX_ROWS, HistoryProvider.range(null, null, "99999999999").limit)
        for (bad in listOf(Triple("x", null, null), Triple(null, "", null), Triple(null, null, "0"), Triple(null, null, "-1"), Triple(null, null, "1.5")))
            try { HistoryProvider.range(bad.first, bad.second, bad.third); fail("taken: $bad") } catch (_: IllegalArgumentException) {}
    }

    @Test fun theLargestAnswerStaysSmallAndHoldsEverythingKept() {
        assertTrue(HistoryProvider.MAX_ROWS >= TripStore.MAX_TRIPS)
        val c = ChargeSession(1, 2, 60.0, false, 10.0, 90.0, 180.0, List(120) { 123.4f })
        val rows = HistoryProvider.charges(List(TripStore.MAX_CHARGES) { c.copy(start = it + 1L, end = it + 2L) }, Range())
        assertEquals(TripStore.MAX_CHARGES, rows.size)
        assertTrue(rows.sumOf { r -> r.sumOf { it.toString().length } } < 256 * 1024)
    }

    @Test fun aDamagedHistoryIsEmptyAndARestartChangesNothing() {
        assertTrue(HistoryProvider.trips(TripStore.decode("{broken").trips, Range()).isEmpty())
        assertTrue(HistoryProvider.v12(V12Store.decode("[[1,"), Range()).isEmpty())
        val before = TripStore.Data(listOf(trip(h, 7.65432)), listOf(ChargeSession(h, 2 * h, 3.33333, false, 40.04, 50.06, 7.777, listOf(7.777f))))
        val after = TripStore.decode(TripStore.encode(before))
        assertEquals(HistoryProvider.trips(before.trips, Range()), HistoryProvider.trips(after.trips, Range()))
        assertEquals(HistoryProvider.charges(before.charges, Range()), HistoryProvider.charges(after.charges, Range()))
    }
}
