package org.oceanlive.nova.icc

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.oceanlive.nova.car.Battery12VGuard
import org.oceanlive.nova.car.ChargeSession
import org.oceanlive.nova.car.RoutePoint
import org.oceanlive.nova.car.Trip
import org.oceanlive.nova.car.TripLog
import org.oceanlive.nova.car.TripRoutes
import org.oceanlive.nova.car.V12Point

/**
 * The history Driftwood keeps (car/TripLog.kt, car/TripRoutes.kt, car/Battery12VGuard.kt), read-only. CoastPlay reads it
 * in the car; its phone app CoastPilot shows it:
 *
 *   content://org.oceanlive.nova.history/info     ->  rows (key TEXT, value TEXT): "schema", "history_shared"
 *   content://org.oceanlive.nova.history/trips    ->  finished drives ([TRIPS])
 *   content://org.oceanlive.nova.history/route?trip=<id>  ->  one trip's route, at most 1501 points ([ROUTE])
 *   content://org.oceanlive.nova.history/charges  ->  finished charging sessions ([CHARGES])
 *   content://org.oceanlive.nova.history/v12      ->  12 V readings, one per wake ([V12])
 *
 * Trips, charges and v12 take ?since=&until=&limit= ([Range]) and come oldest first. The columns, units and nulls are in
 * docs/history-provider.md. A trip or session still being recorded isn't listed until it is finished, a trip with its
 * route. No position is ever logged or put into an error here.
 *
 * Who may read: only CoastPlay signed with its maintainer's certificate (CarDataProvider's check; anything else gets a
 * SecurityException), and only while the owner has "Share trips, routes, charges and 12V history with CoastPlay/CoastPilot"
 * on (Settings, Trips; off until the owner says yes there or on the one-time card, ui/TripsSharedHint.kt). While it is off
 * "history_shared" is false, every table is empty, no change is notified and no route is recorded. Without that CoastPlay it
 * is off too, whatever the owner chose ([refresh]).
 */
class HistoryProvider : ContentProvider() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Held here: SharedPreferences keeps its listeners only weakly. */
    private val v12Listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == Battery12VGuard.K_POINTS) changed(PATH_V12)
    }

    override fun onCreate(): Boolean {
        val ctx = context ?: return true
        ctx.getSharedPreferences(Battery12VGuard.PREFS, Context.MODE_PRIVATE).registerOnSharedPreferenceChangeListener(v12Listener)
        scope.launch { TripLog.trips.drop(1).collect { changed(PATH_TRIPS) } }
        scope.launch { TripLog.charges.drop(1).collect { changed(PATH_CHARGES) } }
        return true
    }

    private fun changed(path: String) { context?.let { if (open(path, shared(it))) notify(it, path) } }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val ctx = context ?: throw SecurityException("no context")
        if (!CarDataProvider.allowedUid(ctx.packageManager, Binder.getCallingUid())) throw SecurityException("Driftwood's history is for CoastPlay only")
        val path = uri.pathSegments.singleOrNull()
        if (path == PATH_INFO) return cursor(listOf("key", "value"), listOf(listOf("schema", SCHEMA_VERSION.toString()), listOf("history_shared", shared(ctx).toString())))
        val on = open(path, shared(ctx))
        if (path == PATH_ROUTE) return cursor(ROUTE, route(ctx, tripId(uri.getQueryParameter("trip")), on))
        val range = range(uri.getQueryParameter("since"), uri.getQueryParameter("until"), uri.getQueryParameter("limit"))
        return when (path) {
            PATH_TRIPS -> cursor(TRIPS, if (on) trips(TripLog.history(ctx).trips.filter { it.start != TripRoutes.current }, range) { ends(it, TripRoutes.read(ctx, it.start)) } else emptyList())
            PATH_CHARGES -> cursor(CHARGES, if (on) charges(TripLog.history(ctx).charges, range) else emptyList())
            PATH_V12 -> cursor(V12, if (on) v12(Battery12VGuard.saved(ctx), range) else emptyList())
            else -> throw IllegalArgumentException("unknown path")
        }
    }

    private fun route(ctx: Context, trip: Long, on: Boolean): List<List<Any?>> =
        if (!on || trip == TripRoutes.current || TripLog.history(ctx).trips.none { it.start == trip }) emptyList()
        else routeRows(trip, TripRoutes.read(ctx, trip))

    private fun cursor(columns: List<String>, rows: List<List<Any?>>) =
        MatrixCursor(columns.toTypedArray(), rows.size).apply { rows.forEach { addRow(it) } }

    override fun getType(uri: Uri) = "vnd.android.cursor.dir/vnd.org.oceanlive.nova.history"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("read-only")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int =
        throw UnsupportedOperationException("read-only")
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = throw UnsupportedOperationException("read-only")

    /**
     * Which records: those with [since] < time <= [until] (UTC ms; a trip's or session's time is its end), the oldest
     * [limit] of them. The next page's since is the last row's time.
     */
    data class Range(val since: Long = Long.MIN_VALUE, val until: Long = Long.MAX_VALUE, val limit: Int = MAX_ROWS)

    companion object {
        const val AUTHORITY = "org.oceanlive.nova.history"
        const val PATH_INFO = "info"
        const val PATH_TRIPS = "trips"
        const val PATH_ROUTE = "route"
        const val PATH_CHARGES = "charges"
        const val PATH_V12 = "v12"

        /** Raised when a column or a value changes meaning. */
        const val SCHEMA_VERSION = 1
        /** The most rows one answer holds (more than Driftwood keeps of any kind today). */
        const val MAX_ROWS = 500

        val TRIPS = listOf("id", "start", "end", "distance_km", "soc_start", "soc_end", "used_kwh", "regen_kwh",
            "start_lat", "start_lon", "end_lat", "end_lon", "has_route")
        val ROUTE = listOf("time", "lat", "lon")
        val CHARGES = listOf("id", "start", "end", "soc_start", "soc_end", "energy_kwh", "energy_estimated", "peak_kw", "curve_kw")
        val V12 = listOf("id", "time", "rest_v", "dip_v", "loaded")

        /**
         * Settings, Trips, "Share trips, routes, charges and 12V history with CoastPlay/CoastPilot": how it stands while the
         * owner hasn't chosen. Off: where someone drove is theirs, so nothing is recorded or shared before they say yes.
         */
        const val SHARE_BY_DEFAULT = false

        /** In a file of its own that no backup takes (res/xml/backup_rules.xml), so a restore never brings a choice to another car. */
        const val PREFS = "history_share"
        /** The owner's own choice, on the card or with the switch; absent: none made. Removing CoastPlay never changes it. */
        const val PREF = "shareHistory"
        /** What holds now: the choice, and only with CoastPlay here ([refresh]). Never read without the choice ([shared]). */
        internal const val ACTIVE = "sharing"

        private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        private val _sharing = MutableStateFlow(false)
        /** [shared] as last settled, for the switch while the card is answered over it. */
        val sharing: StateFlow<Boolean> = _sharing.asStateFlow()
        private val _offering = MutableStateFlow(false)
        /** [offered] as last settled, for the card. */
        val offering: StateFlow<Boolean> = _offering.asStateFlow()

        fun shared(c: Context): Boolean = shared(prefs(c))
        /** A test build could store [ACTIVE] without the owner having chosen: that isn't a yes. */
        fun shared(p: SharedPreferences): Boolean = p.getBoolean(ACTIVE, false) && p.getBoolean(PREF, SHARE_BY_DEFAULT)

        /** Whether the owner is asked (ui/TripsSharedHint.kt): CoastPlay is [here], and neither "Share" nor "No thanks" was ever said. */
        fun offered(p: SharedPreferences, here: Boolean?): Boolean = here == true && !p.contains(PREF)

        /** Pure: whether it is shared: only by the owner's [choice] (null: none made) and with CoastPlay ([here]; null: unknown, then as it [was]). */
        fun sharedOf(choice: Boolean?, here: Boolean?, was: Boolean, default: Boolean = SHARE_BY_DEFAULT): Boolean = when {
            !(choice ?: default) || here == false -> false
            here == null -> was
            else -> true
        }

        /** The owner's switch, and the answer on the card. */
        fun setShared(c: Context, on: Boolean) = settle(c) { p, here -> choose(p, on, here) }

        /** At start, and when CoastPlay is installed or removed: without it nothing is shared and the routes go; the owner's choice stays. */
        fun refresh(c: Context) = settle(c) { p, here -> settled(p, here) }

        /** [setShared] on [p]: on needs CoastPlay [here] (nobody to share with otherwise). */
        fun choose(p: SharedPreferences, on: Boolean, here: Boolean?) {
            if (on && here != true) return
            p.edit().putBoolean(PREF, on).apply()
            settled(p, here)
        }

        /** [refresh] on [p]. */
        fun settled(p: SharedPreferences, here: Boolean?) {
            val choice = if (p.contains(PREF)) p.getBoolean(PREF, false) else null
            p.edit().putBoolean(ACTIVE, sharedOf(choice, here, shared(p))).apply()
        }

        @Synchronized
        private fun settle(c: Context, change: (SharedPreferences, Boolean?) -> Unit) {
            val here = coastPlayHere(c.packageManager)
            val was = shared(c)
            change(prefs(c), here)
            val on = shared(c)
            _sharing.value = on
            _offering.value = offered(prefs(c), here)
            TripRoutes.setOn(c, on)      // also when nothing changed: at a start the recorder has yet to hear how it stands
            if (on == was) return
            for (p in listOf(PATH_INFO, PATH_TRIPS, PATH_CHARGES, PATH_V12)) notify(c, p)
        }

        /**
         * Whether CoastPlay signed with its maintainer's certificate is on this car (another app under its name isn't it).
         * Null when Android couldn't say: nothing is deleted on a guess.
         */
        fun coastPlayHere(pm: PackageManager): Boolean? = hereOf { p ->
            @Suppress("DEPRECATION")
            try { pm.getPackageInfo(p, PackageManager.GET_SIGNATURES).signatures?.map { CoastPlayInstall.certSha256(it.toByteArray()) }.orEmpty() }
            catch (_: PackageManager.NameNotFoundException) { emptyList() }
            catch (_: Exception) { null }
        }

        /** Pure: [coastPlayHere] from each package's certificates (empty: not installed, null: unknown). */
        fun hereOf(certsOf: (String) -> List<String>?): Boolean? {
            val certs = CoastPlaySwap.PACKAGES.associateWith(certsOf)
            return when {
                certs.any { (p, c) -> c != null && CarDataProvider.allowedOf(listOf(p)) { c } } -> true
                certs.values.any { it == null } -> null
                else -> false
            }
        }

        /** A trip's route is saved: its row is there now (TripRoutes). */
        fun tripsChanged(c: Context) { if (shared(c)) notify(c, PATH_TRIPS) }

        /** Pure: whether [path] is answered and notified: everything but /info only while [shared]. */
        fun open(path: String?, shared: Boolean): Boolean = shared || path == PATH_INFO

        /** Pure: the trip asked for; anything that isn't a number is an IllegalArgumentException. */
        fun tripId(trip: String?): Long = trip?.toLongOrNull() ?: throw IllegalArgumentException("trip: not a number")

        private fun notify(c: Context, path: String) {
            runCatching { c.contentResolver.notifyChange(Uri.parse("content://$AUTHORITY/$path"), null) }
        }

        /** Pure: the range asked for; anything that isn't a number (or a limit under 1) is an IllegalArgumentException. */
        fun range(since: String?, until: String?, limit: String?): Range {
            fun num(name: String, v: String) = v.toLongOrNull() ?: throw IllegalArgumentException("$name: not a number")
            return Range(
                since?.let { num("since", it) } ?: Long.MIN_VALUE,
                until?.let { num("until", it) } ?: Long.MAX_VALUE,
                limit?.let { l -> num("limit", l).also { if (it < 1) throw IllegalArgumentException("limit: under 1") }.coerceAtMost(MAX_ROWS.toLong()).toInt() } ?: MAX_ROWS,
            )
        }

        private fun <T> pick(all: List<T>, r: Range, id: (T) -> Long, time: (T) -> Long): List<T> =
            all.filter { id(it) > 0 && time(it) > r.since && time(it) <= r.until }.distinctBy(id).sortedBy(time).take(r.limit)

        /** Pure: [v] to [places] decimals, as the history file keeps it (the same record reads the same after a restart). */
        private fun r(v: Double?, places: Int): Double? {
            val f = Math.pow(10.0, places.toDouble())
            return v?.takeIf { it.isFinite() }?.let { Math.round(it * f) / f }
        }

        /** Pure: the rows of /trips ([TRIPS]). No energy when no power reading came in during the trip (both 0). */
        fun trips(all: List<Trip>, range: Range, ends: (Trip) -> Ends = { Ends() }): List<List<Any?>> = pick(all, range, { it.start }, { it.end }).map { t ->
            val e = ends(t)
            val power = t.usedKwh > 0 || t.regenKwh > 0
            listOf(t.start, t.start, t.end, r(t.distanceKm, 3), r(t.socStart, 1), r(t.socEnd, 1),
                if (power) r(t.usedKwh, 4) else null, if (power) r(t.regenKwh, 4) else null,
                e.first?.lat, e.first?.lon, e.last?.lat, e.last?.lon, if (e.route) 1 else 0)
        }

        /** Where a trip started and ended, as far as its route says, and whether it has one. */
        data class Ends(val first: RoutePoint? = null, val last: RoutePoint? = null, val route: Boolean = false)

        /** Pure: [t]'s ends from its route: none from one that starts long after the trip (sharing switched on, no GPS yet) or stops long before its end. */
        fun ends(t: Trip, route: List<RoutePoint>): Ends = Ends(
            route.firstOrNull()?.takeIf { it.sec <= TripRoutes.START_WITHIN_SEC },
            route.lastOrNull()?.takeIf { t.durationMs / 1000 - it.sec <= TripRoutes.END_WITHIN_SEC },
            route.isNotEmpty(),
        )

        /** Pure: the rows of /route ([ROUTE]), oldest first. */
        fun routeRows(trip: Long, route: List<RoutePoint>): List<List<Any?>> = route.map { listOf(trip + it.sec * 1000L, it.lat, it.lon) }

        /** Pure: the rows of /charges ([CHARGES]). */
        fun charges(all: List<ChargeSession>, range: Range): List<List<Any?>> = pick(all, range, { it.start }, { it.end }).map { c ->
            listOf(c.start, c.start, c.end, r(c.socStart, 1), r(c.socEnd, 1), r(c.addedKwh, 3), if (c.estimated) 1 else 0,
                r(c.peakKw, 2)?.takeIf { it > 0 }, curve(c.curveKw))
        }

        /** Pure: a power curve as "10.9,11.0,…" (kW, evenly spaced from start to end), null when there is none. */
        fun curve(kw: List<Float>): String? =
            kw.takeIf { c -> c.isNotEmpty() && c.all { it.isFinite() } }?.joinToString(",") { r(it.toDouble(), 1).toString() }

        /** Pure: the rows of /v12 ([V12]). */
        fun v12(all: List<V12Point>, range: Range): List<List<Any?>> = pick(all, range, { it.time }, { it.time }).map { p ->
            listOf(p.time, p.time, r(p.rest, 2), r(p.dip, 2), if (p.loaded) 1 else 0)
        }
    }
}
