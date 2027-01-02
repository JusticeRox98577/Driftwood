package org.oceanlive.nova.route

import android.content.Context
import org.json.JSONArray

/**
 * The planner's settings and places, in SharedPreferences "nova_route". Base URLs are settings (FOSSGIS asks apps not
 * to hard-code their servers). Signed in to Ocean Live, the planner goes through Ocean Live's map gateway first
 * (MapGateway); these public services are the fallback.
 */
class RoutePrefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("nova_route", Context.MODE_PRIVATE)

    /** Battery % to arrive with at the destination. */
    var reservePct: Int
        get() = sp.getInt("reserve", 15).coerceIn(0, 50)
        set(v) { sp.edit().putInt("reserve", v.coerceIn(0, 50)).apply() }
    /** Battery % to reach each charging stop with. */
    var stopMinPct: Int
        get() = sp.getInt("stopMin", 10).coerceIn(3, 40)
        set(v) { sp.edit().putInt("stopMin", v.coerceIn(3, 40)).apply() }
    /** Highest speed the owner drives, km/h; 0 = follow the road's speed. */
    var cruiseCapKmh: Int
        get() = sp.getInt("cruiseCap", 0).coerceIn(0, 200)
        set(v) { sp.edit().putInt("cruiseCap", v.coerceIn(0, 200)).apply() }
    var minChargerKw: Int
        get() = sp.getInt("minKw", 50).coerceIn(20, 350)
        set(v) { sp.edit().putInt("minKw", v.coerceIn(20, 350)).apply() }
    /** How cautious: plan for the mean consumption plus this many standard deviations. */
    var cautiousZ: Float
        get() = sp.getFloat("z", 0.5f).coerceIn(0f, 2f)
        set(v) { sp.edit().putFloat("z", v.coerceIn(0f, 2f)).apply() }
    /** Planned / actual speed on the owner's drives (from live tracking later); 1.0 until then. */
    var speedFactor: Float
        get() = sp.getFloat("kv", 1f).coerceIn(0.85f, 1.15f)
        set(v) { sp.edit().putFloat("kv", v.coerceIn(0.85f, 1.15f)).apply() }

    var valhallaUrl: String
        get() = sp.getString("urlValhalla", null) ?: VALHALLA
        set(v) { sp.edit().putString("urlValhalla", v.trimEnd('/')).apply() }
    var osrmUrl: String
        get() = sp.getString("urlOsrm", null) ?: OSRM
        set(v) { sp.edit().putString("urlOsrm", v.trimEnd('/')).apply() }
    var nominatimUrl: String
        get() = sp.getString("urlNominatim", null) ?: NOMINATIM
        set(v) { sp.edit().putString("urlNominatim", v.trimEnd('/')).apply() }
    var openMeteoUrl: String
        get() = sp.getString("urlOpenMeteo", null) ?: OPEN_METEO
        set(v) { sp.edit().putString("urlOpenMeteo", v.trimEnd('/')).apply() }
    /** The map gateway's host, for testing: only debug builds use it (MapGateway.baseUrl). */
    var gatewayUrlOverride: String?
        get() = sp.getString("urlGateway", null)?.trimEnd('/')?.takeIf { it.startsWith("https://") }
        set(v) { sp.edit().putString("urlGateway", v?.trimEnd('/')).apply() }
    val overpassUrls: List<String>
        get() = sp.getString("urlOverpass", null)?.split(' ', ',')?.filter { it.startsWith("https://") }?.ifEmpty { null } ?: OVERPASS

    val recents: List<Place> get() = places("recents")
    val favourites: List<Place> get() = places("favourites")

    /** Puts [p] first in the recents (12 at most, no duplicates within ~100 m). The way to a place that stays in the car does too. */
    fun addRecent(p: Place) {
        val list = (listOf(p.copy(kind = PlaceKind.RECENT, here = p.here || favourites.any { it.here && same(it, p) })) + recents.filterNot { same(it, p) }).take(MAX_RECENTS)
        save("recents", list)
    }

    fun setFavourite(p: Place, on: Boolean) = synchronized(LOCK) {
        val rest = favourites.filterNot { same(it, p) }
        save("favourites", if (on) (rest + p.copy(kind = PlaceKind.FAVOURITE)).take(maxOf(MAX_FAVOURITES, rest.size)) else rest)
    }

    /** The whole list at once (nav/NavPlaces.kt: this place as Home). */
    fun saveFavourites(list: List<Place>) = save("favourites", list.take(MAX_FAVOURITES))

    fun isFavourite(p: Place) = favourites.any { same(it, p) }

    fun removeRecent(p: Place) = save("recents", recents.filterNot { same(it, p) })
    fun clearRecents() = save("recents", emptyList())

    private fun same(a: Place, b: Place) = same(a, b.lat, b.lon)

    private fun places(key: String): List<Place> = runCatching {
        val a = JSONArray(sp.getString(key, "[]"))
        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Place::fromJson) }
    }.getOrDefault(emptyList())

    private fun save(key: String, list: List<Place>) {
        sp.edit().putString(key, JSONArray().also { a -> list.forEach { a.put(it.toJson()) } }.toString()).apply()
    }

    companion object {
        /** Held from reading the favourites until they are written again. */
        internal val LOCK = Any()
        const val MAX_RECENTS = 12
        const val MAX_FAVOURITES = 8

        /** Pure: the place [a] is where [lat], [lon] is (within about 100 m). */
        fun same(a: Place, lat: Double, lon: Double) = Math.abs(a.lat - lat) < 0.001 && Math.abs(a.lon - lon) < 0.001
        const val VALHALLA = "https://valhalla1.openstreetmap.de"
        const val OSRM = "https://router.project-osrm.org"
        const val NOMINATIM = "https://nominatim.openstreetmap.org"
        const val OPEN_METEO = "https://api.open-meteo.com"
        val OVERPASS = listOf("https://overpass-api.de/api/interpreter", "https://overpass.kumi.systems/api/interpreter")
    }
}
