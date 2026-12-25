package org.oceanlive.nova.nav.map

import org.json.JSONArray
import org.json.JSONObject
import org.oceanlive.nova.nav.guide.NavGeo

/**
 * Makes the map style cheaper for the Atom before MapLibre sees it (pure, so it's unit-tested). Works on both tile
 * schemas Nova loads: Ocean Live's own style (Protomaps: source-layers "buildings", "pois", "roads", layer ids like
 * "roads_oneway", "address_label") and OpenFreeMap's (OpenMapTiles: "building", "poi", "housenumber", ...):
 *  - drops 3D buildings (fill-extrusion), hillshade and raster layers, and the one-way arrows (a symbol per road piece)
 *  - buildings only from zoom 15, POI and house numbers never (no icons below a turn banner)
 *  - everything else stays: land, water, roads, road shields, place and road names
 *  - removes sources no layer uses (the shaded-relief raster isn't fetched at all)
 *  - keeps the sources' attribution (OpenStreetMap, and Protomaps or OpenFreeMap / OpenMapTiles, must stay credited;
 *    the Navigate screen shows the line, see [MapStyleChoice.attribution])
 */
object StyleTrim {
    private val DROP_TYPES = setOf("fill-extrusion", "hillshade", "raster", "heatmap")

    fun trim(styleJson: String): String {
        val s = JSONObject(styleJson)
        val layers = s.optJSONArray("layers") ?: JSONArray()
        val kept = JSONArray()
        val used = HashSet<String>()
        for (i in 0 until layers.length()) {
            val l = layers.optJSONObject(i) ?: continue
            if (!keep(l)) continue
            if (l.optString("source-layer") in BUILDINGS || l.optString("id") in BUILDINGS) {
                l.put("minzoom", maxOf(l.optDouble("minzoom", 0.0), 15.0))
            }
            l.optString("source").takeIf { it.isNotEmpty() }?.let { used.add(it) }
            kept.put(l)
        }
        s.put("layers", kept)
        s.optJSONObject("sources")?.let { src ->
            val names = src.keys().asSequence().toList()
            for (k in names) if (k !in used) src.remove(k)
        }
        return s.toString()
    }

    /**
     * The trimmed style for the driver display, where it is seen for a moment only: no buildings and no road shields, and no name
     * written smaller than [name] (OpenFreeMap's street names are 10 to 13, ours 15.6). A size that grows with the zoom is kept,
     * except for streets.
     */
    fun forDriver(styleJson: String, name: Double): String {
        val s = JSONObject(styleJson)
        val layers = s.optJSONArray("layers") ?: return styleJson
        val kept = JSONArray()
        for (i in 0 until layers.length()) {
            val l = layers.optJSONObject(i) ?: continue
            val sl = l.optString("source-layer").lowercase(); val id = l.optString("id").lowercase()
            if (sl in BUILDINGS || id in BUILDINGS || "shield" in id) continue
            l.optJSONObject("layout")?.takeIf { l.optString("type") == "symbol" && it.has("text-field") }?.let { lay ->
                val size = lay.opt("text-size")
                if (sl in STREETS || size == null || size is Number && size.toDouble() < name) lay.put("text-size", name)
            }
            kept.put(l)
        }
        return s.put("layers", kept).toString()
    }

    private val STREETS = setOf("roads", "transportation_name", "transportation")

    fun keep(l: JSONObject): Boolean {
        val type = l.optString("type")
        if (type in DROP_TYPES) return false
        val id = l.optString("id").lowercase()
        val sl = l.optString("source-layer").lowercase()
        if (sl in DROP_SOURCE_LAYERS) return false
        if ("oneway" in id || POI_WORD.containsMatchIn(id) || "housenumber" in id || id == "address_label") return false
        return true
    }

    private val BUILDINGS = setOf("building", "buildings")
    /** OpenMapTiles' poi / housenumber / peaks / airport names, Protomaps' pois. */
    private val DROP_SOURCE_LAYERS = setOf("poi", "pois", "housenumber", "mountain_peak", "aerodrome_label")

    /** "poi(s)" as a word of the layer id ("poi_r1", "label-poi", "pois"), not inside one ("water_name_point_label"). */
    private val POI_WORD = Regex("(^|[^a-z])pois?([^a-z]|$)")

    /** Route-line simplification (Douglas-Peucker, [toleranceM] metres) so a long route uploads few points to the map. */
    fun simplify(lat: DoubleArray, lon: DoubleArray, toleranceM: Double = 5.0): IntArray {
        val n = lat.size
        if (n <= 2) return IntArray(n) { it }
        val keep = BooleanArray(n); keep[0] = true; keep[n - 1] = true
        val stack = ArrayDeque<Long>()
        stack.addLast(0L shl 32 or (n - 1).toLong())
        val xy = DoubleArray(2)
        while (stack.isNotEmpty()) {
            val p = stack.removeLast()
            val a = (p ushr 32).toInt(); val b = (p and 0xffffffffL).toInt()
            if (b - a < 2) continue
            NavGeo.toXY(lat[a], lon[a], lat[b], lon[b], xy); val bx = xy[0]; val by = xy[1]
            val len2 = bx * bx + by * by
            var worst = -1.0; var wi = -1
            for (i in a + 1 until b) {
                NavGeo.toXY(lat[a], lon[a], lat[i], lon[i], xy)
                val t = if (len2 < 1e-9) 0.0 else ((xy[0] * bx + xy[1] * by) / len2).coerceIn(0.0, 1.0)
                val dx = xy[0] - t * bx; val dy = xy[1] - t * by
                val d = dx * dx + dy * dy
                if (d > worst) { worst = d; wi = i }
            }
            if (wi >= 0 && worst > toleranceM * toleranceM) {
                keep[wi] = true
                stack.addLast(a.toLong() shl 32 or wi.toLong())
                stack.addLast(wi.toLong() shl 32 or b.toLong())
            }
        }
        var c = 0
        for (k in keep) if (k) c++
        val out = IntArray(c); var j = 0
        for (i in 0 until n) if (keep[i]) out[j++] = i
        return out
    }

    /** A GeoJSON LineString of the points at [idx] (6 decimals, ~0.1 m). */
    fun lineGeoJson(lat: DoubleArray, lon: DoubleArray, idx: IntArray): String {
        val sb = StringBuilder(idx.size * 24 + 64)
        sb.append("{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[")
        for ((k, i) in idx.withIndex()) {
            if (k > 0) sb.append(',')
            sb.append('[').append(fmt(lon[i])).append(',').append(fmt(lat[i])).append(']')
        }
        return sb.append("]}}").toString()
    }

    /** A GeoJSON Point feature with a bearing property (the car). */
    fun pointGeoJson(lat: Double, lon: Double, bearing: Double): String =
        "{\"type\":\"Feature\",\"properties\":{\"b\":${fmt(bearing)}},\"geometry\":{\"type\":\"Point\",\"coordinates\":[${fmt(lon)},${fmt(lat)}]}}"

    /** 6 decimals with a '.', without String.format (the car's arrow is written up to 30 times a second). */
    internal fun fmt(v: Double): String {
        val n = Math.round(v * 1e6); val a = Math.abs(n)
        return (if (n < 0) "-" else "") + a / 1_000_000 + "." + (a % 1_000_000).toString().padStart(6, '0')
    }
}
