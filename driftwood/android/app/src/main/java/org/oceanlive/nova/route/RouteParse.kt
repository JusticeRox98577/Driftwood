package org.oceanlive.nova.route

import org.json.JSONArray
import org.json.JSONObject
import org.oceanlive.nova.charge.LatLon
import java.util.Locale

/** Requests and replies of Valhalla, OSRM, Nominatim and Open-Meteo, without Android or the network. */
object RouteParse {

    // ---------------- Valhalla ----------------

    /** The /route body: auto costing, kilometres, elevation every 1 km, maneuvers without spoken text. */
    fun valhallaRequest(from: LatLon, to: LatLon, lang: String = "en-US"): String = JSONObject()
        .put("locations", JSONArray().put(loc(from)).put(loc(to)))
        .put("costing", "auto")
        .put("elevation_interval", 1000)
        .put("directions_options", JSONObject().put("units", "kilometers").put("directions_type", "maneuvers").put("language", lang))
        .toString()

    private fun loc(p: LatLon) = JSONObject().put("lat", round4(p.lat)).put("lon", round4(p.lon))
    /** The public routers get the ends to about 11 m (PRIVACY.md), as the route cache key has them. */
    private fun round4(v: Double) = Math.round(v * 1e4) / 1e4

    /** A Valhalla /route reply. Legs are joined. Throws [RouteException] on an error reply or no route. */
    fun valhalla(body: String): RawRoute {
        val o = JSONObject(body)
        if (o.has("error") || o.has("error_code")) {
            val msg = o.optString("error").ifBlank { "Valhalla error ${o.optInt("error_code")}" }
            val noPath = o.optInt("error_code") in 440..443 || o.optInt("error_code") in 170..172 || "No path" in msg
            throw RouteException(if (noPath) "No road route to that destination." else "Routing failed: $msg", if (noPath) "no_route" else "route_failed")
        }
        val trip = o.optJSONObject("trip") ?: throw RouteException("The routing service sent no route.", "no_route")
        val legs = trip.optJSONArray("legs") ?: throw RouteException("The routing service sent no route.", "no_route")
        val pts = ArrayList<LatLon>(); val speeds = ArrayList<Float>(); val elev = ArrayList<Float>()
        var interval = 1.0; var hasElev = true
        for (li in 0 until legs.length()) {
            val leg = legs.getJSONObject(li)
            val shape = Polyline.decode(leg.optString("shape"), 6)
            if (shape.size < 2) continue
            val legSpeeds = FloatArray(shape.size - 1) { Float.NaN }
            val mans = leg.optJSONArray("maneuvers") ?: JSONArray()
            for (mi in 0 until mans.length()) {
                val m = mans.getJSONObject(mi)
                val km = m.optDouble("length", 0.0); val s = m.optDouble("time", 0.0)
                val b = m.optInt("begin_shape_index", 0); val e = m.optInt("end_shape_index", b)
                val v = if (km > 0 && s > 0) (km / s * 3600).toFloat() else Float.NaN
                for (k in b.coerceAtLeast(0) until e.coerceAtMost(legSpeeds.size)) legSpeeds[k] = v
            }
            fillGaps(legSpeeds)
            // A later leg starts where the last one ended: drop its first point; its edges still follow on.
            pts.addAll(if (pts.isEmpty()) shape else shape.drop(1))
            for (k in legSpeeds.indices) speeds.add(legSpeeds[k])
            val ea = leg.optJSONArray("elevation")
            if (ea == null || ea.length() == 0) hasElev = false
            else {
                interval = leg.optDouble("elevation_interval", 1000.0).let { if (it > 0) it / 1000.0 else 1.0 }
                for (k in 0 until ea.length()) elev.add(ea.optDouble(k, Double.NaN).toFloat())
            }
        }
        if (pts.size < 2) throw RouteException("The routing service sent no route.", "no_route")
        val sum = trip.optJSONObject("summary")
        val elevArr = if (hasElev && elev.isNotEmpty()) elev.toFloatArray().also(::fillGaps) else null
        return RawRoute(pts, speeds.toFloatArray(), elevArr, interval,
            sum?.optDouble("length", 0.0) ?: 0.0, sum?.optDouble("time", 0.0) ?: 0.0, "valhalla")
    }

    /** NaNs replaced by the nearest value before (else after); all NaN becomes 50 (a speed) - callers only pass speeds or metres. */
    internal fun fillGaps(a: FloatArray) {
        var last = Float.NaN
        for (i in a.indices) if (a[i].isNaN()) a[i] = last else last = a[i]
        val first = a.firstOrNull { !it.isNaN() } ?: 50f
        for (i in a.indices) if (a[i].isNaN()) a[i] = first else break
    }

    // ---------------- OSRM ----------------

    fun osrmPath(from: LatLon, to: LatLon): String = String.format(Locale.US,
        "/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=polyline6&annotations=distance,duration&steps=false",
        round4(from.lon), round4(from.lat), round4(to.lon), round4(to.lat))

    /** An OSRM /route reply (overview=full, polyline6, annotations distance+duration). No elevation. */
    fun osrm(body: String): RawRoute {
        val o = JSONObject(body)
        if (o.optString("code") != "Ok") throw RouteException(
            if (o.optString("code") == "NoRoute") "No road route to that destination." else "Routing failed (${o.optString("code")}).", "no_route")
        val r = o.optJSONArray("routes")?.optJSONObject(0) ?: throw RouteException("The routing service sent no route.", "no_route")
        val pts = Polyline.decode(r.optString("geometry"), 6)
        if (pts.size < 2) throw RouteException("The routing service sent no route.", "no_route")
        val speeds = FloatArray(pts.size - 1) { Float.NaN }
        var k = 0
        val legs = r.optJSONArray("legs") ?: JSONArray()
        for (li in 0 until legs.length()) {
            val ann = legs.getJSONObject(li).optJSONObject("annotation") ?: continue
            val d = ann.optJSONArray("distance") ?: continue; val t = ann.optJSONArray("duration") ?: continue
            for (j in 0 until minOf(d.length(), t.length())) {
                if (k >= speeds.size) break
                val m = d.optDouble(j, 0.0); val s = t.optDouble(j, 0.0)
                speeds[k++] = if (m > 0 && s > 0) (m / s * 3.6).toFloat() else Float.NaN
            }
        }
        fillGaps(speeds)
        return RawRoute(pts, speeds, null, 1.0, r.optDouble("distance", 0.0) / 1000.0, r.optDouble("duration", 0.0), "osrm")
    }

    // ---------------- Nominatim ----------------

    fun nominatimPath(query: String, near: LatLon?, limit: Int = 6): String {
        val q = java.net.URLEncoder.encode(query.trim().take(200), "UTF-8")
        // A soft bias toward the car (bounded=0: results outside still come back), coarse so the exact position isn't sent.
        val bias = near?.let {
            String.format(Locale.US, "&viewbox=%.1f,%.1f,%.1f,%.1f&bounded=0", it.lon - 3, it.lat + 2, it.lon + 3, it.lat - 2)
        } ?: ""
        return "/search?format=jsonv2&addressdetails=0&limit=$limit&q=$q$bias"
    }

    /** A Nominatim jsonv2 search reply as places, in the service's order (best first). */
    fun nominatim(body: String): List<Place> {
        val a = JSONArray(body)
        val out = ArrayList<Place>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val lat = o.optString("lat").toDoubleOrNull() ?: continue
            val lon = o.optString("lon").toDoubleOrNull() ?: continue
            val display = o.optString("display_name")
            val name = o.optString("name").ifBlank { display.substringBefore(',') }
            if (name.isBlank()) continue
            out.add(Place(name, lat, lon, display.ifBlank { null }, PlaceKind.SEARCH))
        }
        return out
    }

    // ---------------- Open-Meteo ----------------

    fun elevationPath(points: List<LatLon>): String =
        "/v1/elevation?latitude=" + points.joinToString(",") { String.format(Locale.US, "%.4f", it.lat) } +
            "&longitude=" + points.joinToString(",") { String.format(Locale.US, "%.4f", it.lon) }

    fun elevation(body: String): FloatArray {
        val a = JSONObject(body).optJSONArray("elevation") ?: throw RouteException("No elevation data.", "no_elevation")
        return FloatArray(a.length()) { a.optDouble(it, Double.NaN).toFloat() }.also(::fillGaps)
    }

    fun forecastPath(points: List<LatLon>, hours: Int): String =
        "/v1/forecast?latitude=" + points.joinToString(",") { String.format(Locale.US, "%.2f", it.lat) } +
            "&longitude=" + points.joinToString(",") { String.format(Locale.US, "%.2f", it.lon) } +
            "&hourly=temperature_2m,wind_speed_10m,wind_direction_10m&forecast_hours=${hours.coerceIn(1, 72)}" +
            "&timeformat=unixtime&timezone=GMT&wind_speed_unit=kmh"

    /** An Open-Meteo forecast reply: one object for one point, an array for several. */
    fun forecast(body: String): List<WeatherPoint> {
        val t = body.trimStart()
        val objs = if (t.startsWith("[")) JSONArray(t).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } else listOf(JSONObject(t))
        return objs.mapNotNull { o ->
            val h = o.optJSONObject("hourly") ?: return@mapNotNull null
            val time = h.optJSONArray("time") ?: return@mapNotNull null
            fun f(k: String) = h.optJSONArray(k).let { a -> FloatArray(time.length()) { a?.optDouble(it, Double.NaN)?.toFloat() ?: Float.NaN } }
            WeatherPoint(o.optDouble("latitude"), o.optDouble("longitude"), LongArray(time.length()) { time.optLong(it) },
                f("temperature_2m"), f("wind_speed_10m"), f("wind_direction_10m"))
        }
    }
}
