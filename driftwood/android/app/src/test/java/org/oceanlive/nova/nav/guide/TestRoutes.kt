package org.oceanlive.nova.nav.guide

import org.json.JSONArray
import org.json.JSONObject

/** Synthetic gateway answers for the guidance tests: straight legs of points every 20 m. */
object TestRoutes {
    const val LAT0 = 52.0
    const val LON0 = 4.0
    const val M_PER_DEG_LAT = 111_195.0
    val mPerDegLon = M_PER_DEG_LAT * Math.cos(Math.toRadians(LAT0))

    fun encode(lat: DoubleArray, lon: DoubleArray, precision: Int = 6): String {
        val f = Math.pow(10.0, precision.toDouble())
        val sb = StringBuilder()
        var pl = 0L; var pn = 0L
        fun put(v: Long) {
            var x = if (v < 0) (v shl 1).inv() else v shl 1
            while (x >= 0x20) { sb.append(((0x20 or (x and 0x1f).toInt()) + 63).toChar()); x = x shr 5 }
            sb.append((x + 63).toInt().toChar())
        }
        for (i in lat.indices) {
            val a = Math.round(lat[i] * f); val b = Math.round(lon[i] * f)
            put(a - pl); put(b - pn); pl = a; pn = b
        }
        return sb.toString()
    }

    /** A point [north] / [east] metres from the origin. */
    fun at(north: Double, east: Double) = doubleArrayOf(LAT0 + north / M_PER_DEG_LAT, LON0 + east / mPerDegLon)

    /**
     * Legs as (dNorth, dEast) unit directions and lengths, from the origin. Returns the points and the shape index of
     * each corner (the maneuver points).
     */
    fun shape(legs: List<Triple<Double, Double, Double>>, stepM: Double = 20.0): Triple<DoubleArray, DoubleArray, List<Int>> {
        val lat = ArrayList<Double>(); val lon = ArrayList<Double>()
        val corners = ArrayList<Int>()
        var n = 0.0; var e = 0.0
        at(0.0, 0.0).let { lat.add(it[0]); lon.add(it[1]) }
        for ((dn, de, len) in legs) {
            corners.add(lat.size - 1)
            val k = Math.round(len / stepM).toInt()
            for (i in 1..k) {
                val p = at(n + dn * stepM * i, e + de * stepM * i); lat.add(p[0]); lon.add(p[1])
            }
            n += dn * stepM * k; e += de * stepM * k
        }
        corners.add(lat.size - 1)
        return Triple(lat.toDoubleArray(), lon.toDoubleArray(), corners)
    }

    fun maneuver(type: String, shapeIndex: Int, km: Double, min: Double, pre: String?, alert: String? = null, post: String? = null,
                 street: String = "", lanes: JSONArray? = null): JSONObject = JSONObject()
        .put("type", type).put("instruction", pre ?: type).put("street", street)
        .put("verbal_pre", pre ?: JSONObject.NULL).put("verbal_alert", alert ?: JSONObject.NULL).put("verbal_post", post ?: JSONObject.NULL)
        .put("km", km).put("min", min).put("shape_index", shapeIndex).put("leg", 0).put("km_from_start", 0)
        .apply { if (lanes != null) put("lanes", lanes) }

    /** North 1000 m on Main Street, right onto Oak Avenue for 800 m, arrive. */
    fun lShape(): NavRoute {
        val (lat, lon, c) = shape(listOf(Triple(1.0, 0.0, 1000.0), Triple(0.0, 1.0, 800.0)))
        val o = JSONObject()
            .put("units", "km").put("km", 1.8).put("min", 3.0)
            .put("polyline", encode(lat, lon))
            .put("maneuvers", JSONArray()
                .put(maneuver("start", c[0], 1.0, 1.5, "Drive north on Main Street.", post = "Continue for 1 kilometer.", street = "Main Street"))
                .put(maneuver("right", c[1], 0.8, 1.5, "Turn right onto Oak Avenue.", alert = "Turn right onto Oak Avenue.",
                    post = "Continue for 800 meters.", street = "Oak Avenue"))
                .put(maneuver("destination", c[2], 0.0, 0.0, "You have arrived at your destination.", alert = "You will arrive at your destination.")))
            .put("speed_limits", JSONArray()
                .put(JSONObject().put("km_from_start", 0).put("kmh", 50))
                .put(JSONObject().put("km_from_start", 1.0).put("kmh", JSONObject.NULL)))
            .put("attribution", "© OpenStreetMap contributors")
        return NavRoute.fromGateway(o)
    }

    /** A fix [north]/[east] metres from the origin at time [t] seconds. */
    fun fix(north: Double, east: Double, t: Double, speed: Double = 15.0, bearing: Double? = null, acc: Double = 5.0): Fix {
        val p = at(north, east)
        return Fix(p[0], p[1], acc, bearing, speed, (t * 1000).toLong())
    }
}
