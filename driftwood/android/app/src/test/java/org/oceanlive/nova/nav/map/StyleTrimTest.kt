package org.oceanlive.nova.nav.map

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.nav.guide.TestRoutes

class StyleTrimTest {
    private fun layer(id: String, type: String, source: String? = "openmaptiles", sl: String? = null) = JSONObject()
        .put("id", id).put("type", type).apply { source?.let { put("source", it) }; sl?.let { put("source-layer", it) } }

    @Test fun dropsHeavyLayersAndUnusedSources() {
        val style = JSONObject()
            .put("version", 8)
            .put("sources", JSONObject()
                .put("openmaptiles", JSONObject().put("type", "vector").put("url", "https://tiles.openfreemap.org/planet"))
                .put("ne2_shaded", JSONObject().put("type", "raster")))
            .put("layers", JSONArray()
                .put(layer("background", "background", null))
                .put(layer("water", "fill", sl = "water"))
                .put(layer("building", "fill", sl = "building"))
                .put(layer("building-3d", "fill-extrusion", sl = "building"))
                .put(layer("hill", "raster", "ne2_shaded"))
                .put(layer("road_oneway", "symbol", sl = "transportation"))
                .put(layer("poi_r1", "symbol", sl = "poi"))
                .put(layer("housenumber", "symbol", sl = "housenumber"))
                .put(layer("highway_name_major", "symbol", sl = "transportation_name")))
        val out = JSONObject(StyleTrim.trim(style.toString()))
        val ids = out.getJSONArray("layers").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("id") } }
        assertEquals(listOf("background", "water", "building", "highway_name_major"), ids)
        assertFalse(out.getJSONObject("sources").has("ne2_shaded"))
        assertTrue(out.getJSONObject("sources").has("openmaptiles"))
        assertEquals(15.0, out.getJSONArray("layers").getJSONObject(2).getDouble("minzoom"), 0.0)
    }

    /** A cut-down Ocean Live style (Protomaps basemap layers, as hardware/src/mapstyle.ts builds it). */
    @Test fun protomapsSchemaKeepsTheMapAndDropsTheClutter() {
        fun p(id: String, type: String, sl: String?, minzoom: Double? = null) =
            layer(id, type, if (sl == null) null else "protomaps", sl).apply { minzoom?.let { put("minzoom", it) } }
        val style = JSONObject()
            .put("version", 8)
            .put("sources", JSONObject().put("protomaps", JSONObject().put("type", "vector")
                .put("tiles", JSONArray().put("https://hardware.oceanlive.org/api/maps/tiles/v1/{z}/{x}/{y}.mvt"))
                .put("attribution", "© OpenStreetMap contributors, Protomaps")))
            .put("layers", JSONArray()
                .put(p("background", "background", null))
                .put(p("earth", "fill", "earth"))
                .put(p("landcover", "fill", "landcover"))
                .put(p("landuse_park", "fill", "landuse"))
                .put(p("landuse_aerodrome", "fill", "landuse"))
                .put(p("water", "fill", "water"))
                .put(p("water_river", "line", "water", 9.0))
                .put(p("roads_tunnels_highway", "line", "roads"))
                .put(p("buildings", "fill", "buildings", 14.0))
                .put(p("roads_minor", "line", "roads"))
                .put(p("roads_highway_casing_early", "line", "roads"))
                .put(p("roads_highway", "line", "roads"))
                .put(p("roads_rail", "line", "roads"))
                .put(p("boundaries_country", "line", "boundaries"))
                .put(p("roads_bridges_major", "line", "roads", 12.0))
                .put(p("address_label", "symbol", "buildings", 18.0))
                .put(p("water_waterway_label", "symbol", "water", 13.0))
                .put(p("roads_oneway", "symbol", "roads", 16.0))
                .put(p("roads_labels_minor", "symbol", "roads", 15.0))
                .put(p("water_label_ocean", "symbol", "water"))
                .put(p("earth_label_islands", "symbol", "earth"))
                .put(p("roads_shields", "symbol", "roads"))
                .put(p("roads_labels_major", "symbol", "roads", 11.0))
                .put(p("pois", "symbol", "pois", 16.0))
                .put(p("places_subplace", "symbol", "places"))
                .put(p("places_locality", "symbol", "places"))
                .put(p("places_country", "symbol", "places")))
        val out = JSONObject(StyleTrim.trim(style.toString()))
        val layers = out.getJSONArray("layers").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        val ids = layers.map { it.getString("id") }
        val dropped = setOf("address_label", "roads_oneway", "pois")
        val expected = style.getJSONArray("layers").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("id") } }
            .filter { it !in dropped }
        assertEquals(expected, ids)
        // buildings from z15 (ours sends z14); the rest keeps its own zooms
        assertEquals(15.0, layers.first { it.getString("id") == "buildings" }.getDouble("minzoom"), 0.0)
        assertEquals(12.0, layers.first { it.getString("id") == "roads_bridges_major" }.getDouble("minzoom"), 0.0)
        // the one source stays, with its credit
        val src = out.getJSONObject("sources")
        assertEquals(listOf("protomaps"), src.keys().asSequence().toList())
        assertEquals("© OpenStreetMap contributors, Protomaps", src.getJSONObject("protomaps").getString("attribution"))
    }

    @Test fun simplifiesStraightLinesToTheirEnds() {
        val (lat, lon, _) = TestRoutes.shape(listOf(Triple(1.0, 0.0, 1000.0)))
        assertEquals(listOf(0, lat.size - 1), StyleTrim.simplify(lat, lon).toList())
    }

    @Test fun keepsCorners() {
        val (lat, lon, c) = TestRoutes.shape(listOf(Triple(1.0, 0.0, 500.0), Triple(0.0, 1.0, 500.0)))
        assertEquals(listOf(0, c[1], lat.size - 1), StyleTrim.simplify(lat, lon).toList())
    }

    @Test fun geoJson() {
        val lat = doubleArrayOf(52.0, 52.1); val lon = doubleArrayOf(4.0, 4.1)
        val line = JSONObject(StyleTrim.lineGeoJson(lat, lon, intArrayOf(0, 1)))
        assertEquals("LineString", line.getJSONObject("geometry").getString("type"))
        assertEquals(4.1, line.getJSONObject("geometry").getJSONArray("coordinates").getJSONArray(1).getDouble(0), 1e-9)
        val p = JSONObject(StyleTrim.pointGeoJson(52.0, 4.0, 90.0))
        assertEquals(90.0, p.getJSONObject("properties").getDouble("b"), 1e-9)
    }

    @Test fun coordinatesAreWrittenWithSixDecimals() {
        for (v in listOf(0.0, 4.0, -4.0, 52.123456, -119.170001, 0.000001, -0.000001, 179.9999996, -0.5, 359.25))
            assertEquals(String.format(java.util.Locale.US, "%.6f", v), StyleTrim.fmt(v))
        assertEquals("0.000000", StyleTrim.fmt(-1e-9))
    }

    /** At 60 display frames a second the arrow is drawn on every second one, and always where it ends. */
    @Test fun theArrowIsDrawnAsOftenAsTheMapIs() {
        var last = 0L; var drawn = 0
        for (frame in 0..60) {
            val ms = frame * 1000L / 60
            if (NavMap.arrowDue(last, ms, end = frame == 60)) { drawn++; last = ms }
        }
        assertEquals(NavMap.MAX_FPS, drawn)
        assertTrue(NavMap.arrowDue(990, 1000, end = true))
        assertFalse(NavMap.arrowDue(990, 1000, end = false))
    }

    @Test fun poiMatchesAWordNotPartOfOne() {
        assertFalse(StyleTrim.keep(layer("poi_r1", "symbol", sl = "x")))
        assertFalse(StyleTrim.keep(layer("label-poi", "symbol", sl = "x")))
        assertTrue(StyleTrim.keep(layer("water_name_point_label", "symbol", sl = "water_name")))
        assertFalse(StyleTrim.keep(layer("pois", "symbol", sl = "pois")))
        assertTrue(StyleTrim.keep(layer("places_locality", "symbol", sl = "places")))
    }

    @Test fun mapGateVerdicts() {
        val day = NavMapGate.RETRY_AFTER_MS
        assertEquals(NavMapGate.Verdict.NO_GL, NavMapGate.verdict(false, 0, 0, 7, 1000))
        assertEquals(NavMapGate.Verdict.OK, NavMapGate.verdict(true, 0, 0, 7, 1000))
        // the other copy of the screen in this same process is still loading: not a crash
        assertEquals(NavMapGate.Verdict.OK, NavMapGate.verdict(true, 0, 7, 7, 1000))
        // left over by a process that died before the first frame
        assertEquals(NavMapGate.Verdict.NEW_CRASH, NavMapGate.verdict(true, 0, 5, 7, 1000))
        assertEquals(NavMapGate.Verdict.CRASHED, NavMapGate.verdict(true, 1000, 0, 7, 1000 + day - 1))
        // the first time may be the car switched off at that moment: the map gets one more start
        assertEquals(NavMapGate.Verdict.UNFINISHED, NavMapGate.verdict(true, 0, 5, 7, 1000, unfinishedBefore = 0))
        assertEquals(NavMapGate.Verdict.NEW_CRASH, NavMapGate.verdict(true, 0, 5, 7, 1000, unfinishedBefore = 1))
        assertEquals(NavMapGate.Verdict.OK, NavMapGate.verdict(true, 0, 0, 7, 1000, unfinishedBefore = 1))
        // tried again by itself a day later
        assertEquals(NavMapGate.Verdict.OK, NavMapGate.verdict(true, 1000, 0, 7, 1000 + day))
    }
}
