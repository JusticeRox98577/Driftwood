package org.oceanlive.nova.nav

import android.content.Context
import android.location.Location
import org.oceanlive.nova.charge.Geo
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.route.Place
import org.oceanlive.nova.route.PlaceKind
import org.oceanlive.nova.route.RoutePrefs

/**
 * Favourites and recents for the Navigate screen: the route planner's own list (route/RoutePrefs.kt), so a place saved
 * in either tab shows in both. Home and Work are the favourites of that name. Blocking (SharedPreferences): call off the
 * main thread.
 */
object NavPlaces {
    const val HOME = "Home"
    const val WORK = "Work"

    fun favourites(c: Context): List<NavPlace> = RoutePrefs(c).favourites.map(::toNav)
    fun recents(c: Context): List<NavPlace> = RoutePrefs(c).recents.map(::toNav)
    fun addRecent(c: Context, p: NavPlace) = RoutePrefs(c).addRecent(Place(p.name, p.lat, p.lon, p.label.ifBlank { null }))

    private fun toNav(p: Place) = NavPlace(p.name, p.detail.orEmpty(), p.lat, p.lon)

    // ---- by name ----

    /** A saved place found by its name; [km]: how far away (null: the car's position isn't known); [others]: more places have this name. */
    data class Found(val place: NavPlace, val km: Double?, val others: Boolean)

    private fun same(a: String, b: String) = a.trim().equals(b.trim(), ignoreCase = true)

    /** Pure: the [saved] place called [name], in any case; of several the one nearest to [here], else the first. */
    fun named(saved: List<NavPlace>, name: String, here: LatLon?): Found? {
        val all = saved.filter { same(it.name, name) }.map { it to here?.let { h -> Geo.distanceKm(h, LatLon(it.lat, it.lon)) } }
        val (p, km) = all.minByOrNull { it.second ?: 0.0 } ?: return null
        return Found(p, km, others = all.size > 1)
    }

    // ---- "Save this place as Home" ----

    /** What became of it, in [words] for a toast. */
    sealed interface Saved {
        val words: String
        data class Done(val name: String) : Saved { override val words get() = "$name saved, in this car only" }
        data class Not(override val words: String) : Saved
    }

    const val FULL = "${RoutePrefs.MAX_FAVOURITES} places are saved already. Remove one in the trip planner first"
    /** A position further off than this isn't the front door. */
    const val CLOSE_ENOUGH_M = 150f

    /** Pure: why a position isn't good enough to save ([ageMs] old, [accuracyM] off; null: not said), or null when it is. */
    fun tooVague(ageMs: Long?, accuracyM: Float?): String? =
        if (GpsStatus.isApproximate(ageMs) || (accuracyM ?: 0f) > CLOSE_ENOUGH_M) "The car's position isn't exact enough yet. Try again in a moment" else null

    /** Pure: which of Home and Work this very spot is saved as already, other than [name]; null: neither. */
    fun already(saved: List<Place>, name: String, here: LatLon): String? =
        listOf(HOME, WORK).firstOrNull { n -> !same(n, name) && saved.any { same(it.name, n) && RoutePrefs.same(it, here.lat, here.lon) } }

    /**
     * Pure: the favourites with [here] saved as [name], or null when the list is full. The place that had this name, and one
     * saved at the same spot (it only gets the name), make way for it. It stays in this car ([Place.here]), unless that very
     * spot was a favourite before, which a linked account has already.
     */
    fun with(saved: List<Place>, name: String, here: LatLon): List<Place>? {
        val spot = saved.filter { RoutePrefs.same(it, here.lat, here.lon) }
        val rest = saved.filterNot { same(it.name, name) } - spot
        if (rest.size >= RoutePrefs.MAX_FAVOURITES) return null
        return listOf(Place(name, here.lat, here.lon, kind = PlaceKind.FAVOURITE, here = spot.all { it.here })) + rest
    }

    /** [p], picked from a search, saved as [name]: in this car only, as one saved where the car stands. */
    fun saveAs(c: Context, name: String, p: NavPlace): Saved = synchronized(RoutePrefs.LOCK) {
        val prefs = RoutePrefs(c)
        already(prefs.favourites, name, LatLon(p.lat, p.lon))?.let { return@synchronized Saved.Not("This place is saved as $it already") }
        val list = with(prefs.favourites, name, LatLon(p.lat, p.lon)) ?: return@synchronized Saved.Not(FULL)
        prefs.saveFavourites(list.mapIndexed { i, it -> if (i == 0) it.copy(detail = address(p.name, p.label)) else it })
        Saved.Done(name)
    }

    /** As [saveAs], unless something is saved as [name] by now: null then. */
    fun saveFree(c: Context, name: String, p: NavPlace): Saved? = synchronized(RoutePrefs.LOCK) { if (RoutePrefs(c).favourites.any { same(it.name, name) }) null else saveAs(c, name, p) }

    /** The car's place now, saved as [name]. */
    fun saveHere(c: Context, name: String): Saved = synchronized(RoutePrefs.LOCK) {
        // (Driftwood's own are only as new as its map was open: the car's last one is from just now)
        val at: Location = GpsStatus.freshest(NavLocation.last, LiveMap.location.value, *GpsStatus.allLastKnown(c).toTypedArray())
            ?: return@synchronized Saved.Not((GpsStatus.message(GpsStatus.state(c)) ?: "Waiting for GPS. Try again in a moment.").trimEnd('.'))
        tooVague(GpsStatus.ageMs(at), if (at.hasAccuracy()) at.accuracy else null)?.let { return@synchronized Saved.Not(it) }
        val prefs = RoutePrefs(c)
        val here = LatLon(at.latitude, at.longitude)
        already(prefs.favourites, name, here)?.let { return@synchronized Saved.Not("This place is saved as $it already") }
        val list = with(prefs.favourites, name, here) ?: return@synchronized Saved.Not(FULL)
        prefs.saveFavourites(list)
        Saved.Done(name)
    }

    /** Pure: [name] and what [detail] adds to it, without saying anything twice. */
    fun address(name: String, detail: String?): String = when {
        detail.isNullOrBlank() -> name
        name.isBlank() || detail.contains(name, ignoreCase = true) -> detail
        else -> "$name, $detail"
    }

    /** The address of the saved Home, where it has none yet: looked up once, on the press that saved it. False: nothing came of it. */
    suspend fun nameHome(c: Context): Boolean {
        val home = RoutePrefs(c).favourites.firstOrNull { same(it.name, HOME) }?.takeIf { it.detail.isNullOrBlank() } ?: return false
        val found = try { org.oceanlive.nova.route.ReverseGeocoder.lookup(c, LatLon(home.lat, home.lon), org.oceanlive.nova.route.RoutePlanner.cache(c)) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null } ?: return false
        val words = address(found.name, found.detail)
        return synchronized(RoutePrefs.LOCK) {
            val prefs = RoutePrefs(c)
            // (moved meanwhile: that address isn't its own)
            val list = prefs.favourites; if (home !in list) return@synchronized false
            prefs.saveFavourites(list.map { if (it == home) it.copy(detail = words) else it }); true
        }
    }
}
