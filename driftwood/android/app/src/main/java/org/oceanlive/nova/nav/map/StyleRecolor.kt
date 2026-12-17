package org.oceanlive.nova.nav.map

import org.json.JSONArray
import org.json.JSONObject

/**
 * Paints a map style in the Nova look (pure: style JSON + [MapPalette] -> style JSON, unit-tested). Runs on the car
 * once when the map opens (a single pass over ~70 layers; nothing per frame), after [StyleTrim], on whichever style
 * Nova loaded: Ocean Live's own (Protomaps layers: earth, landuse, roads_*, places_*) or OpenFreeMap's
 * (OpenMapTiles: landcover, transportation, place, ...). So the night map is night even when only a day copy could be
 * had, and it always looks like Nova rather than a stock map.
 *
 * Every paint property whose name ends in "-color" is rewritten, including colour literals inside expressions
 * (match / case / interpolate / step outputs, and old-style {"stops"} functions); match labels and case conditions are
 * left alone. Each layer gets a role from its type, id and source-layer (land, water, a road class, a casing, a
 * label...), and each colour the palette colour for that role, keeping the original's alpha. Landuse and landcover
 * keep their kinds apart by the original colour's family (green stays park, sandy stays sand, ...).
 *
 * [routeBelow] says where the route goes: above every road, bridge and tunnel layer, below the first label after them.
 */
object StyleRecolor {
    fun recolor(styleJson: String, p: MapPalette): String {
        val s = JSONObject(styleJson)
        val layers = s.optJSONArray("layers") ?: return styleJson
        for (i in 0 until layers.length()) {
            val l = layers.optJSONObject(i) ?: continue
            val paint = l.optJSONObject("paint") ?: continue
            for (key in paint.keys().asSequence().toList()) {
                if (!key.endsWith("-color")) continue
                val role = role(l, key)
                paint.put(key, mapValue(paint.get(key)) { c -> colorFor(role, c, p) })
            }
        }
        // the shields and icons of Protomaps' sprite in the matching flavour (light road shields on a light map)
        s.optString("sprite").takeIf { it.isNotEmpty() }?.let { sp ->
            s.put("sprite", SPRITE_FLAVOUR.replace(sp) { m -> m.groupValues[1] + if (p.night) "dark" else "light" })
        }
        return s.toString()
    }

    private val SPRITE_FLAVOUR = Regex("(/sprites/v\\d+/)(light|dark|white|black|grayscale)$")

    enum class Role {
        BACKGROUND, LAND, LANDUSE, WATER, WATERWAY, BUILDING, CASING, ROAD_MINOR, ROAD_MAJOR, ROAD_HIGHWAY, ROAD_PATH, RAIL,
        BOUNDARY, LABEL, LABEL_SOFT, HALO, WATER_LABEL, WATER_HALO, OTHER_LINE, OTHER_FILL,
    }

    private val WATER_LAYERS = setOf("water", "waterway", "water_name", "ocean", "lake", "river")
    private val ROAD_LAYERS = setOf("roads", "transportation", "road", "highway")
    private val LANDUSE_LAYERS = setOf("landuse", "landcover", "park", "natural", "aeroway", "landuse_overlay")

    /** Pure: what a layer's colour [key] paints. */
    fun role(l: JSONObject, key: String): Role {
        val type = l.optString("type")
        val id = l.optString("id").lowercase()
        val sl = l.optString("source-layer").lowercase()
        val tokens = id.split('_', '-', ' ', ':').filter { it.isNotEmpty() }
        val water = sl in WATER_LAYERS || tokens.any { it in setOf("water", "waterway", "ocean", "lake", "lakes", "river", "stream", "sea") }
        if (type == "background") return Role.BACKGROUND
        if (type == "symbol") {
            val halo = "halo" in key
            if (water) return if (halo) Role.WATER_HALO else Role.WATER_LABEL
            if (halo) return Role.HALO
            if ("icon" in key) return Role.LABEL_SOFT
            val strong = tokens.any { it in STRONG_LABEL } || "shield" in id
            return if (strong) Role.LABEL else Role.LABEL_SOFT
        }
        if (water) return if (type == "line") Role.WATERWAY else Role.WATER
        if (sl == "earth" || id == "earth" || id == "land" || sl == "land") return Role.LAND
        if (sl in setOf("building", "buildings") || tokens.firstOrNull() == "building" || tokens.firstOrNull() == "buildings") return Role.BUILDING
        if (sl in setOf("boundary", "boundaries") || tokens.firstOrNull()?.startsWith("boundar") == true || "admin" in tokens) return Role.BOUNDARY
        val roadish = sl in ROAD_LAYERS || tokens.firstOrNull() in setOf("roads", "road", "bridge", "bridges", "tunnel", "tunnels", "highway", "railway")
        if (type == "line" && (roadish || sl == "aeroway" || "runway" in tokens || "taxiway" in tokens)) return roadRole(tokens)
        if (sl in LANDUSE_LAYERS || tokens.firstOrNull() in setOf("landuse", "landcover", "park", "aeroway")) {
            if (tokens.any { it in setOf("runway", "taxiway", "pier") }) return Role.ROAD_PATH
            return Role.LANDUSE
        }
        if (roadish) return if (tokens.any { it in setOf("pier", "area", "pattern") }) Role.ROAD_PATH else roadRole(tokens)
        return if (type == "line") Role.OTHER_LINE else Role.OTHER_FILL
    }

    private val STRONG_LABEL = setOf("locality", "city", "town", "capital", "major", "motorway", "shields", "shield")

    /** A road layer's class from its id: Protomaps "roads_highway", "roads_bridges_major_casing"; OpenMapTiles "highway_major_inner", "road_motorway". */
    private fun roadRole(tokens: List<String>): Role {
        val t = tokens.toSet()
        if ("casing" in t) return Role.CASING
        if (t.any { it in setOf("rail", "railway", "transit", "hatching", "dashline") }) return Role.RAIL
        if ("motorway" in t || tokens.drop(1).contains("highway")) return Role.ROAD_HIGHWAY
        if (t.any { it in setOf("path", "pedestrian", "pier", "runway", "taxiway", "track", "footway", "cycleway", "steps", "other") }) return Role.ROAD_PATH
        if (t.any { it in setOf("major", "trunk", "primary", "secondary", "tertiary", "link") }) return Role.ROAD_MAJOR
        return Role.ROAD_MINOR
    }

    /** Pure: the palette colour for [role], replacing [orig] (whose alpha is kept). */
    fun colorFor(role: Role, orig: Int, p: MapPalette): Int {
        val base = when (role) {
            Role.BACKGROUND -> p.background
            Role.LAND -> p.land
            Role.LANDUSE -> landuse(orig, p)
            Role.WATER -> p.water
            Role.WATERWAY -> p.waterway
            Role.BUILDING -> p.building
            Role.CASING -> p.casing
            Role.ROAD_MINOR -> p.roadMinor
            Role.ROAD_MAJOR -> p.roadMajor
            Role.ROAD_HIGHWAY -> p.roadHighway
            Role.ROAD_PATH -> p.roadPath
            Role.RAIL -> p.rail
            Role.BOUNDARY -> p.boundary
            Role.LABEL -> p.label
            Role.LABEL_SOFT -> p.labelSoft
            Role.HALO -> p.halo
            Role.WATER_LABEL -> p.waterLabel
            Role.WATER_HALO -> p.waterHalo
            Role.OTHER_LINE -> p.roadPath
            Role.OTHER_FILL -> p.landAlt
        }
        return MapColor.withAlpha(base, MapColor.alpha(orig) / 255.0)
    }

    /** Landuse / landcover kinds by the original colour's family: green, sand, ice, water, else built-up. */
    private fun landuse(orig: Int, p: MapPalette): Int {
        val x = MapColor.toLch(MapColor.opaque(orig))
        if (x.c < 0.018) return p.landAlt
        return when {
            MapColor.hueDistance(x.h, 145.0) <= 50 -> p.park
            MapColor.hueDistance(x.h, 80.0) <= 30 && x.c >= 0.035 -> p.sand   // a beige school ground stays built-up
            // ice is a bluish white; a blue-grey (the dark style's urban area, industry) is built-up, not water
            MapColor.hueDistance(x.h, 235.0) <= 35 && x.l > 0.9 -> p.ice
            MapColor.hueDistance(x.h, 235.0) <= 35 && x.c >= 0.06 -> p.water
            else -> p.landAlt
        }
    }

    /** Rewrites every colour literal in a paint value (a string, an expression or a legacy function). */
    fun mapValue(v: Any?, f: (Int) -> Int): Any? = when (v) {
        is String -> MapColor.parse(v)?.let { MapColor.format(f(it)) } ?: v
        is JSONArray -> mapExpr(v, f)
        is JSONObject -> JSONObject(v.toString()).also { o ->
            o.optJSONArray("stops")?.let { stops ->
                for (i in 0 until stops.length()) {
                    val st = stops.optJSONArray(i) ?: continue
                    if (st.length() >= 2) st.put(1, mapValue(st.get(1), f))
                }
            }
            if (o.has("default")) o.put("default", mapValue(o.get("default"), f))
        }
        else -> v
    }

    private fun mapExpr(a: JSONArray, f: (Int) -> Int): JSONArray {
        val op = a.opt(0) as? String
        val out = JSONArray()
        for (i in 0 until a.length()) {
            val e = a.get(i)
            val skip = when (op) {
                "literal" -> i >= 1
                "match" -> i == 1 || (i >= 2 && i < a.length() - 1 && i % 2 == 0)   // input and labels
                "case" -> i < a.length() - 1 && i % 2 == 1                          // conditions
                "get", "has", "in", "==", "!=", "<", ">", "<=", ">=", "zoom", "geometry-type" -> true
                else -> i == 0
            }
            out.put(if (skip) e else mapValue(e, f))
        }
        return out
    }

    private val ROAD_ID = Regex("^(roads?|bridges?|tunnels?|highway|railway)[_-]")

    /** Pure: whether a layer is part of the road network (what the route must draw over). */
    fun isRoadLayer(l: JSONObject): Boolean {
        if (l.optString("type") != "line") return false
        val sl = l.optString("source-layer").lowercase()
        return ROAD_ID.containsMatchIn(l.optString("id").lowercase()) || sl == "roads" || sl == "transportation"
    }

    /**
     * Pure: the id of the layer to put the route (casing, then line) below: the first symbol layer after the last road,
     * bridge or tunnel layer, so the route draws over every road and under the street names. Null: put it on top.
     */
    fun routeBelow(styleJson: String): String? = routeBelow(JSONObject(styleJson).optJSONArray("layers") ?: JSONArray())

    fun routeBelow(layers: JSONArray): String? {
        var lastRoad = -1
        for (i in 0 until layers.length()) if (layers.optJSONObject(i)?.let { isRoadLayer(it) } == true) lastRoad = i
        for (i in lastRoad + 1 until layers.length()) {
            val l = layers.optJSONObject(i) ?: continue
            if (l.optString("type") == "symbol") return l.optString("id")
        }
        return null
    }
}
