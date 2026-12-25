package org.oceanlive.nova.route

import org.json.JSONArray
import org.json.JSONObject
import org.oceanlive.nova.charge.Charger
import org.oceanlive.nova.charge.LatLon

// The route planner's data, without Android (unit-tested on the JVM, as charge/ChargerData.kt). The energy model
// (EnergyModel.kt) and charge curve (ChargeCurve.kt) are separate; this file only holds routes, places and plans.

enum class PlaceKind { SEARCH, RECENT, FAVOURITE, CHARGER, COORDS }

/**
 * What the map gateway's place search said about one result (hardware/src/maps.ts GET /api/maps/geocode): straight-line
 * [km] from the car, [far] (beyond 50 km, listed after the near ones), [web] (the smart search found it: Claude with web
 * search named the business, the gateway geocoded its street address), [confidence] 0..1, and Nominatim's
 * [category]/[type] ("place"/"city", or "business"/"coffee shop" for a web result). Shown in the result list; never
 * saved with recents or favourites.
 */
data class SearchHit(
    val km: Double? = null,
    val far: Boolean = false,
    val web: Boolean = false,
    val confidence: Double? = null,
    val category: String? = null,
    val type: String? = null,
    /**
     * The gateway found this house number and street at more than one point, far apart (conflict: true): the list
     * shows an amber "2 map points" label and the answer's note, and nothing (screen or copilot) picks one by itself.
     */
    val conflict: Boolean = false,
)

/** A destination: a search result, a recent or favourite, a charger, or typed coordinates. */
data class Place(
    val name: String,
    val lat: Double,
    val lon: Double,
    /** The longer description ("Kalamazoo, Kalamazoo County, Michigan, United States"). */
    val detail: String? = null,
    val kind: PlaceKind = PlaceKind.SEARCH,
    /** Search results only: distance, far, web and the rest ([SearchHit]); not part of [toJson]. */
    val hit: SearchHit? = null,
    /** Saved where the car stood (Home, Work): it stays in this car, never in a linked account (profile/ProfileModel.kt). */
    val here: Boolean = false,
) {
    val pos: LatLon get() = LatLon(lat, lon)

    fun toJson(): JSONObject = JSONObject().put("name", name).put("lat", lat).put("lon", lon).put("kind", kind.name)
        .apply { detail?.let { put("detail", it) }; if (here) put(HERE, true) }

    companion object {
        fun fromJson(o: JSONObject): Place? = runCatching {
            val lat = o.getDouble("lat"); val lon = o.getDouble("lon")
            if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            Place(o.getString("name"), lat, lon, o.optString("detail").ifBlank { null },
                runCatching { PlaceKind.valueOf(o.optString("kind")) }.getOrDefault(PlaceKind.SEARCH), here = o.optBoolean(HERE, false))
        }.getOrNull()
        /** [Place.here] in the JSON. */
        const val HERE = "here"

        private val coords = Regex("^\\s*(-?\\d{1,2}(?:\\.\\d+)?)\\s*[,; ]\\s*(-?\\d{1,3}(?:\\.\\d+)?)\\s*$")

        /** "42.29, -85.58" typed as a destination; null when the text isn't a coordinate pair. */
        fun parseCoords(text: String): Place? {
            val m = coords.find(text) ?: return null
            val lat = m.groupValues[1].toDouble(); val lon = m.groupValues[2].toDouble()
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            return Place(String.format(java.util.Locale.US, "%.5f, %.5f", lat, lon), lat, lon, kind = PlaceKind.COORDS)
        }
    }
}

/** A thrown failure with a message fit for the driver (and the copilot). */
class RouteException(message: String, val code: String = "route_failed") : Exception(message)

/**
 * A route as a routing service returned it, before resampling. [edgeSpeedKmh] has one speed per edge
 * (points[i] to points[i+1]): the router's time estimate. [limitKmh], when the service gave speed limits, has the
 * posted limit per edge (NaN unknown): what the car really cruises at on open roads, for the drag. [elevation], when the
 * service gave it, is sampled every [elevIntervalKm] along the route.
 */
class RawRoute(
    val points: List<LatLon>,
    val edgeSpeedKmh: FloatArray,
    val elevation: FloatArray?,
    val elevIntervalKm: Double,
    /** The service's own length and time for the route (km, s). */
    val distanceKm: Double,
    val timeS: Double,
    val source: String,
    val limitKmh: FloatArray? = null,
) {
    init {
        require(points.size >= 2 && edgeSpeedKmh.size == points.size - 1) { "a route needs points and one speed per edge" }
        require(limitKmh == null || limitKmh.size == edgeSpeedKmh.size) { "one speed limit per edge" }
    }
}

/**
 * A route cut into ~1 km segments, as parallel arrays (a 1000 km route is ~30 KB). Segment i starts at
 * ([lat][i], [lon][i]) [startKm][i] km and [etaS][i] s from the origin. [shape] is a thinned line for drawing.
 * [speedKmh] is the speed its time comes from (the router's, or [DriveTime]'s on open roads: the ETA, base load and climate time); [cruiseKmh] the speed the car is expected
 * to really drive there (posted limit and traffic flow, ProfileBuilder.cruiseKmh): the drag speed of the energy model.
 */
class RouteProfile(
    val lat: DoubleArray,
    val lon: DoubleArray,
    val lenKm: FloatArray,
    val bearingDeg: FloatArray,
    val speedKmh: FloatArray,
    val elevStartM: FloatArray,
    val elevEndM: FloatArray,
    val startKm: DoubleArray,
    val etaS: DoubleArray,
    val end: LatLon,
    val hasElevation: Boolean,
    val source: String,
    val shape: List<LatLon>,
    val cruiseKmh: FloatArray = speedKmh,
) {
    val size: Int get() = lenKm.size

    /** Seconds from the origin to each segment's start at [cruiseKmh] (for the driver's speed against the cruise plan). */
    private val cruiseEta: DoubleArray by lazy {
        val out = DoubleArray(size); var t = 0.0
        for (i in 0 until size) { out[i] = t; t += lenKm[i] / cruiseKmh[i].coerceAtLeast(5f) * 3600.0 }
        out
    }

    /** Seconds from the origin to [km] at the cruise speeds. */
    fun cruiseEtaAt(km: Double): Double {
        if (size == 0) return 0.0
        val i = indexAt(km)
        return cruiseEta[i] + (km - startKm[i]).coerceIn(0.0, lenKm[i].toDouble()) / cruiseKmh[i].coerceAtLeast(5f) * 3600.0
    }
    val totalKm: Double get() = if (size == 0) 0.0 else startKm[size - 1] + lenKm[size - 1]
    val totalS: Double get() = if (size == 0) 0.0 else etaS[size - 1] + lenKm[size - 1] / speedKmh[size - 1].coerceAtLeast(5f) * 3600.0
    val start: LatLon get() = LatLon(lat[0], lon[0])

    /** The segment index at [km] along the route. */
    fun indexAt(km: Double): Int {
        var lo = 0; var hi = size - 1
        while (lo < hi) { val mid = (lo + hi + 1) ushr 1; if (startKm[mid] <= km) lo = mid else hi = mid - 1 }
        return lo
    }

    /** Seconds from the origin to [km]. */
    fun etaAt(km: Double): Double {
        val i = indexAt(km)
        return etaS[i] + (km - startKm[i]).coerceIn(0.0, lenKm[i].toDouble()) / speedKmh[i].coerceAtLeast(5f) * 3600.0
    }

    fun toJson(): JSONObject {
        fun d(a: DoubleArray, scale: Double) = JSONArray().also { j -> for (v in a) j.put(Math.round(v * scale) / scale) }
        fun f(a: FloatArray, scale: Double) = JSONArray().also { j -> for (v in a) j.put(Math.round(v * scale) / scale) }
        return JSONObject().put("v", VERSION).put("src", source).put("elev", hasElevation)
            .put("endLat", end.lat).put("endLon", end.lon)
            .put("lat", d(lat, 1e5)).put("lon", d(lon, 1e5)).put("len", f(lenKm, 1e4)).put("brg", f(bearingDeg, 10.0))
            .put("spd", f(speedKmh, 10.0)).put("cru", f(cruiseKmh, 10.0)).put("e0", f(elevStartM, 10.0)).put("e1", f(elevEndM, 10.0))
            .put("km", d(startKm, 1e4)).put("eta", d(etaS, 10.0))
            .put("shape", JSONArray().also { j -> for (p in shape) { j.put(Math.round(p.lat * 1e5) / 1e5); j.put(Math.round(p.lon * 1e5) / 1e5) } })
    }

    companion object {
        /** 2: with cruise speeds (older cached profiles timed the drag at the router's speed: rebuilt). */
        const val VERSION = 2

        fun fromJson(o: JSONObject): RouteProfile? = runCatching {
            if (o.optInt("v") != VERSION) return null
            fun d(k: String) = o.getJSONArray(k).let { a -> DoubleArray(a.length()) { a.getDouble(it) } }
            fun f(k: String) = o.getJSONArray(k).let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
            val s = o.getJSONArray("shape")
            val lat = d("lat")
            val spd = f("spd")
            val p = RouteProfile(lat, d("lon"), f("len"), f("brg"), spd, f("e0"), f("e1"), d("km"), d("eta"),
                LatLon(o.getDouble("endLat"), o.getDouble("endLon")), o.optBoolean("elev"), o.optString("src"),
                List(s.length() / 2) { LatLon(s.getDouble(2 * it), s.getDouble(2 * it + 1)) },
                if (o.has("cru")) f("cru") else spd)
            val n = lat.size
            if (n == 0 || listOf(p.lon.size, p.lenKm.size, p.bearingDeg.size, p.speedKmh.size, p.elevStartM.size,
                    p.elevEndM.size, p.startKm.size, p.etaS.size, p.cruiseKmh.size).any { it != n }) return null
            p
        }.getOrNull()
    }
}

/** The weather the car meets on each segment: [tempC] (NaN unknown) and the wind against travel, km/h (negative = tailwind). */
class SegmentWeather(val tempC: FloatArray, val headwindKmh: FloatArray) {
    fun temp(i: Int): Double? = tempC.getOrNull(i)?.takeIf { !it.isNaN() }?.toDouble()

    companion object {
        fun none(n: Int) = SegmentWeather(FloatArray(n) { Float.NaN }, FloatArray(n))
    }
}

/**
 * A forecast fetched once along a trip ([points] at [kmOfPoint] along the route it was fetched for), applied to any
 * profile between the same places (Fastest, Eco, the route through charging stops, a reroute): each point is placed on
 * the profile where the profile passes nearest to it, then [RouteEnergy.assign] as usual. Pure.
 */
class RouteWeather(val points: List<WeatherPoint>, val fallbackTempC: Double?) {
    /** The weather on [p]'s segments for a departure at [departUnixS]. */
    fun on(p: RouteProfile, departUnixS: Long): SegmentWeather {
        if (points.isEmpty() || p.size == 0) return RouteEnergy.assign(p, emptyList(), emptyList(), departUnixS, fallbackTempC)
        val kx = 111.2
        val placed = points.map { w ->
            val cx = kx * kotlin.math.cos(Math.toRadians(w.lat))
            var best = 0; var bestD = Double.MAX_VALUE
            for (i in 0 until p.size) {
                val dy = (p.lat[i] - w.lat) * kx; val dx = (p.lon[i] - w.lon) * cx
                val d = dx * dx + dy * dy
                if (d < bestD) { bestD = d; best = i }
            }
            w to p.startKm[best]
        }.sortedBy { it.second }
        return RouteEnergy.assign(p, placed.map { it.first }, placed.map { it.second }, departUnixS, fallbackTempC)
    }
}

/** An hourly forecast at one point along the route. Times are unix seconds; wind is at 10 m, km/h, FROM [windFromDeg]. */
class WeatherPoint(
    val lat: Double,
    val lon: Double,
    val timeS: LongArray,
    val tempC: FloatArray,
    val windKmh: FloatArray,
    val windFromDeg: FloatArray,
) {
    /** The forecast hour nearest [unixS] (clamped to the forecast's span); -1 when empty. */
    fun hourIndex(unixS: Long): Int {
        if (timeS.isEmpty()) return -1
        var best = 0; var bestD = Long.MAX_VALUE
        for (i in timeS.indices) { val dd = kotlin.math.abs(timeS[i] - unixS); if (dd < bestD) { bestD = dd; best = i } }
        return best
    }
}

/** A charger near the route: [kmAlong] where it meets the route, [offKm] straight-line distance off it. */
data class RouteCharger(val charger: Charger, val kmAlong: Double, val offKm: Double) {
    /** Assumed power when nobody tagged it: a DC plug (or a DC network's name, CorridorChargers.maybeDc) means at least 50 kW. */
    val kw: Double get() = charger.maxKw ?: if (charger.plugs.any { it.dc } || powerUnknown) CorridorChargers.MAYBE_DC_KW else 11.0
    /** A DC network's station with neither power nor plugs listed: planned at 50 kW, and the plan says so. */
    val powerUnknown: Boolean get() = CorridorChargers.maybeDc(charger)
    /** Road distance one way from the route to the charger: straight line times a winding factor. */
    val detourKm: Double get() = offKm * DETOUR_FACTOR

    companion object { const val DETOUR_FACTOR = 1.3 }
}

/** One charging stop of a plan. SOC in %, energy in % of the usable pack. */
data class PlanStop(
    val charger: RouteCharger,
    val arriveSocPct: Double,
    val departSocPct: Double,
    val chargeMinutes: Double,
    /** Ambient temperature there, for the charge rate. */
    val tempC: Double? = null,
)

enum class Confidence { LOW, MEDIUM, HIGH }

/** A finished plan. */
data class PlanResult(
    val origin: LatLon,
    val destination: Place,
    val profile: RouteProfile,
    val startSocPct: Double,
    /** Expected battery % on arrival with the chosen stops (the model's mean). */
    val arrivalSocPct: Double,
    /** Battery % on arrival if consumption runs high (mean + z sd): what the stops were planned for. */
    val cautiousArrivalPct: Double,
    val stops: List<PlanStop>,
    val feasible: Boolean,
    /** Total kWh the route takes (mean), and its sd. */
    val energyKwh: Double,
    val energySdKwh: Double,
    val driveMinutes: Double,
    val chargeMinutes: Double,
    val detourMinutes: Double,
    val confidence: Confidence,
    /** Short facts for the driver: weather, wind, missing data, why it isn't feasible. */
    val notes: List<String> = emptyList(),
    /** When not feasible: where the battery would run down to the reserve, km from the start. */
    val gapAtKm: Double? = null,
    val chargersConsidered: Int = 0,
    val usableKwh: Double = 106.5,
    val plannedAtMs: Long = 0,
    /** Expected battery % along the route, (km, %), ~200 points with a drop and a rise at each stop: for drawing. */
    val socTrace: List<Pair<Double, Double>> = emptyList(),
    val reservePct: Double = 15.0,
) {
    val totalMinutes: Double get() = driveMinutes + chargeMinutes + detourMinutes + stops.size * StopPlanner.STOP_OVERHEAD_MIN
}

/** What the planner is doing, for the screen. */
sealed class PlannerState {
    object Idle : PlannerState()
    data class Working(val step: String, val destination: Place? = null) : PlannerState()
    data class Done(val result: PlanResult) : PlannerState()
    data class Failed(val message: String, val destination: Place? = null) : PlannerState()
}
