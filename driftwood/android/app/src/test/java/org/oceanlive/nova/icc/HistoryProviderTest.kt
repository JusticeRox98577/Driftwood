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
            assertEquals("never changed on a guess", was && choice == true, HistoryProvider.sharedOf(choice, here = null, was = was))
        }
    }

    private fun source(f: String) = java.io.File("src/main/java/org/oceanlive/nova/$f").readText()

    /** Android says "not installed" for a moment while an update of CoastPlay goes in: the routes mustn't go for that. */
    @Test fun aSecondLookBeforeTheRoutesAreDeleted() {
        val src = source("car/TripRoutes.kt")
        val start = src.substringAfter("fun start(context: Context) {").substringBefore("combine(")
        assertTrue("watched before it is asked", start.indexOf("watchCoastPlay(app)") in 0 until start.indexOf("coastPlayHere("))
        val (gone, rest) = start.substringAfter("if (HistoryProvider.shared(app) && HistoryProvider.coastPlayHere(app.packageManager) == false)").split("else ", limit = 2)
        assertTrue(gone.trim() == "scope.launch { delay(LOOK_AGAIN_MS); HistoryProvider.refresh(app) }")
        assertTrue(rest.startsWith("HistoryProvider.refresh(app)"))
        assertFalse("nothing is set before that", "setOn(" in start)
        // installed, updated or removed: looked at; only the removal that is part of an update isn't
        val watch = src.substringAfter("private fun watchCoastPlay(").substringBefore("fun setOn(")
        assertTrue("i.action == Intent.ACTION_PACKAGE_REMOVED && i.getBooleanExtra(Intent.EXTRA_REPLACING, false)" in watch)
        assertTrue("addAction(Intent.ACTION_PACKAGE_ADDED)" in watch && "HistoryProvider.refresh(app)" in watch)
        // the recorder hears how it stands also when nothing changed (the second look: it was on all along)
        val settle = source("icc/HistoryProvider.kt").substringAfter("private fun settle(").substringBefore("fun coastPlayHere(")
        assertTrue(settle.indexOf("TripRoutes.setOn(c, on)") in 0 until settle.indexOf("if (on == was) return"))
    }

    private fun Fake.sharedWith(here: Boolean?): Boolean { HistoryProvider.settled(this, here); return HistoryProvider.shared(this) }

    /** Where someone drove is theirs: nothing is shared (and so no route recorded) before they said yes. */
    @Test fun neverOnByItself() {
        assertFalse(HistoryProvider.SHARE_BY_DEFAULT)
        val p = Fake()
        assertFalse("nothing looked at yet", HistoryProvider.shared(p))
        for (here in listOf(false, null, true, null, true)) assertFalse("$here", p.sharedWith(here))
        assertFalse("no choice was stored for the owner", p.contains(HistoryProvider.PREF))
        // the one constant turns the default around; a choice counts either way
        assertTrue(HistoryProvider.sharedOf(null, here = true, was = false, default = true))
        assertFalse(HistoryProvider.sharedOf(null, here = true, was = false, default = false))
        assertTrue(HistoryProvider.sharedOf(true, here = true, was = false, default = false))
    }

    /** Asked once: with CoastPlay there, until either button (or the switch) was used. */
    @Test fun theOfferWaitsForAnAnswer() {
        for (answer in listOf(true, false)) {
            val p = Fake()
            fun offered(here: Boolean?): Boolean { HistoryProvider.settled(p, here); return HistoryProvider.offered(p, here) }
            assertFalse("nobody to share with", offered(false))
            assertFalse("not on a guess", offered(null))
            for (i in 1..3) assertTrue("left alone, it comes back", offered(true))
            HistoryProvider.choose(p, answer, here = true)
            assertEquals(answer, HistoryProvider.shared(p))
            for (here in listOf(true, false, true)) assertFalse("answered: $answer", offered(here))
            assertEquals("and the answer holds", answer, HistoryProvider.shared(p))
        }
        // "Share" with CoastPlay just removed is no answer: asked again once it is back
        val q = Fake()
        HistoryProvider.choose(q, on = true, here = false)
        assertFalse(HistoryProvider.offered(q, false)); assertTrue(HistoryProvider.offered(q, true))
    }

    /** What a test build stored, which was on by itself: only a choice the owner made counts, and the owner is asked otherwise. */
    @Test fun aTestBuildsStoredState() {
        val byItself = Fake(HistoryProvider.ACTIVE to true, "told" to true)
        assertFalse("not even before the first look", HistoryProvider.shared(byItself))
        assertFalse(byItself.sharedWith(null)); assertFalse(byItself.sharedWith(true))
        assertTrue(HistoryProvider.offered(byItself, true))
        val chosen = Fake(HistoryProvider.ACTIVE to true, HistoryProvider.PREF to true)
        assertTrue(HistoryProvider.shared(chosen)); assertTrue(chosen.sharedWith(true)); assertFalse(HistoryProvider.offered(chosen, true))
        assertTrue("an older one kept only the choice", Fake(HistoryProvider.PREF to true).sharedWith(true))
        val off = Fake(HistoryProvider.ACTIVE to false, HistoryProvider.PREF to false, "told" to true)
        assertFalse(off.sharedWith(true)); assertFalse(HistoryProvider.offered(off, true))
    }

    @Test fun theOfferIsOnlyInParkAndOnlyAButtonAnswersIt() {
        for (offered in listOf(true, false)) for (parked in listOf(true, false)) for (tour in listOf(true, false))
            assertEquals(offered && parked && !tour, org.oceanlive.nova.ui.showTripsOffer(offered, parked, tour))
        val card = source("ui/TripsSharedHint.kt").substringAfter("@Composable")
        assertFalse("no time limit", Regex("delay\\(|LaunchedEffect|Handler|Timer").containsMatchIn(card))
        assertTrue("rememberParked()" in card)
        assertTrue("OutlinedButton(onClick = { HistoryProvider.setShared(context, false) }) { Text(\"No thanks\") }" in card)
        assertTrue("OutlinedButton(onClick = { HistoryProvider.setShared(context, true) }) { Text(\"Share\") }" in card)
        assertEquals("nothing else answers", 2, card.split("HistoryProvider.setShared(").size - 1)
        // on Driftwood's own screen only, never in its floating window, and the camera page is drawn over it
        val main = source("ui/MainActivity.kt")
        assertTrue(Regex("if \\(LocalDialogsAllowed\\.current && !LocalInspectionMode\\.current\\)\\s+TripsSharedHint\\(").containsMatchIn(main))
        assertTrue(main.indexOf(" TripsSharedHint(") < main.indexOf(" LiveCameraHost()"))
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

    /** CoastPlay versions already in cars don't name a permission: one here would shut them out. The caller is checked instead. */
    @Test fun olderCoastPlaysStillGetIn() {
        val provider = Regex("<provider\\s[^>]*android:name=\"\\.icc\\.HistoryProvider\"[^>]*>").find(java.io.File("src/main/AndroidManifest.xml").readText())!!.value
        assertTrue("android:authorities=\"${HistoryProvider.AUTHORITY}\"" in provider && "android:exported=\"true\"" in provider)
        assertFalse(Regex("[pP]ermission|grantUri").containsMatchIn(provider))
        assertTrue("if (!CarDataProvider.allowedUid(ctx.packageManager, Binder.getCallingUid())) throw SecurityException" in
            source("icc/HistoryProvider.kt").substringAfter("override fun query(").substringBefore("val path ="))
    }

    /** What the owner reads before saying yes: what is shared, with whom, and where to change it. */
    @Test fun theOwnerIsTold() {
        val card = org.oceanlive.nova.ui.TRIPS_SHARED_TITLE + " " + org.oceanlive.nova.ui.TRIPS_SHARED_TEXT
        for (said in listOf("CoastPlay", "phones allowed in its CoastPilot app", "trips with their routes", "charging sessions", "12 V battery history",
            "earlier ones too", "records routes only while you share", "Settings, Trips")) assertTrue(said, said in card)
        val row = java.io.File("src/main/java/org/oceanlive/nova/ui/TripsScreen.kt").readText().substringAfter("private fun ShareHistoryRow(")
        assertTrue("new trips are recorded with their route" in row && "has kept so far" in row)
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
