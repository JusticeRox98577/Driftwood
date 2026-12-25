package org.oceanlive.nova.nav.map

import androidx.compose.ui.graphics.toArgb
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.ui.NovaLook
import org.oceanlive.nova.ui.NovaLooks
import java.io.File

class StyleRecolorTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource("map/$name")!!.readText()
    private val ocDark by lazy { StyleTrim.trim(res("oceanlive-dark.json")) }
    private val ocLight by lazy { StyleTrim.trim(res("oceanlive-light.json")) }
    private val ofmDark by lazy { StyleTrim.trim(res("openfreemap-dark.json")) }
    /** OpenFreeMap's day fallbacks (MapStyleChoice puts positron, then liberty, first by day). */
    private val ofmPositron by lazy { StyleTrim.trim(res("openfreemap-positron.json")) }
    private val ofmLiberty by lazy { StyleTrim.trim(res("openfreemap-liberty.json")) }

    private fun tokens(l: NovaLook) = l.palette.let {
        MapPalette.Tokens(it.deep.toArgb(), it.navy.toArgb(), it.panel.toArgb(), it.ink.toArgb(), it.muted.toArgb(), it.accent.toArgb())
    }
    private fun palette(l: NovaLook, night: Boolean) = MapPalette.from(tokens(l), night)

    /** Synthwave (the owner's purple / pink), Ocean (the default), Blossom (pink), Ember (warm), Midnight (grey), and every other look. */
    private val looks = listOf(NovaLooks.Synthwave, NovaLooks.Ocean, NovaLooks.Blossom) + (NovaLooks.all - setOf(NovaLooks.Synthwave, NovaLooks.Ocean, NovaLooks.Blossom))

    private fun layers(json: String): List<JSONObject> = JSONObject(json).getJSONArray("layers").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    /** Every colour literal (in colour positions) of every "-color" paint property, by layer id. */
    private fun colours(json: String): List<Triple<String, String, Int>> {
        val out = ArrayList<Triple<String, String, Int>>()
        for (l in layers(json)) {
            val paint = l.optJSONObject("paint") ?: continue
            for (k in paint.keys()) if (k.endsWith("-color")) StyleRecolor.mapValue(paint.get(k)) { c -> out.add(Triple(l.getString("id"), k, c)); c }
        }
        return out
    }

    @Test fun everyColourOfEveryLayerIsRepaintedFromThePalette() {
        for (style in listOf(ocDark, ocLight, ofmDark, ofmPositron, ofmLiberty)) {
            val before = colours(style)
            assertTrue(before.size > 20)
            for (look in looks) for (night in listOf(true, false)) {
                val p = palette(look, night)
                val after = colours(StyleRecolor.recolor(style, p))
                assertEquals("same colour slots (${look.name})", before.size, after.size)
                val allowed = p.all.map { it and 0xFFFFFF }.toSet()
                for ((id, key, c) in after) assertTrue("${look.name} night=$night $id $key ${MapColor.format(c)} isn't a palette colour",
                    (c and 0xFFFFFF) in allowed)
                // alpha is kept (Protomaps' urban green at 0.7 stays translucent)
                for (i in before.indices) assertEquals(MapColor.alpha(before[i].third).toDouble(), MapColor.alpha(after[i].third).toDouble(), 1.0)
            }
        }
    }

    @Test fun expressionsKeepTheirShapeAndOnlyColourOutputsChange() {
        val l = JSONObject().put("id", "landcover").put("type", "fill").put("source-layer", "landcover").put("paint", JSONObject()
            .put("fill-color", JSONArray("""["match",["get","kind"],"white","rgba(38, 60, 52, 1)","barren","#E8D08A",["case",["==",["get","x"],"#FF0000"],"hsl(120, 40%, 30%)","#CCCCCC"]]"""))
            .put("fill-outline-color", JSONObject("""{"base":1,"stops":[[10,"#123456"],[14,"rgba(0,0,0,0.5)"]]}""")))
        val road = JSONObject().put("id", "roads_minor").put("type", "line").put("source-layer", "roads").put("paint", JSONObject()
            .put("line-color", JSONArray("""["interpolate",["exponential",1.6],["zoom"],11,"#7D8FA6",16,"#FFFFFF"]""")).put("line-width", 2))
        val style = JSONObject().put("version", 8).put("layers", JSONArray().put(l).put(road)).toString()
        val p = palette(NovaLooks.Synthwave, true)
        val out = layers(StyleRecolor.recolor(style, p))
        val fc = out[0].getJSONObject("paint").getJSONArray("fill-color")
        assertEquals("match", fc.getString(0)); assertEquals("white", fc.getString(2))   // a match label is not a colour
        assertEquals(MapColor.format(p.park), fc.getString(3))                          // green kind -> park
        assertEquals(MapColor.format(p.sand), fc.getString(5))                          // sandy kind -> sand
        val inner = fc.getJSONArray(6)
        assertEquals("#FF0000", inner.getJSONArray(1).getString(2))                     // a condition is left alone
        assertEquals(MapColor.format(p.park), inner.getString(2))
        assertEquals(MapColor.format(p.landAlt), inner.getString(3))
        val stops = out[0].getJSONObject("paint").getJSONObject("fill-outline-color").getJSONArray("stops")
        assertEquals(MapColor.format(MapColor.withAlpha(p.landAlt, 0.5)), stops.getJSONArray(1).getString(1))
        val lc = out[1].getJSONObject("paint").getJSONArray("line-color")
        assertEquals(MapColor.format(p.roadMinor), lc.getString(4)); assertEquals(MapColor.format(p.roadMinor), lc.getString(6))
        assertEquals(2, out[1].getJSONObject("paint").getInt("line-width"))
    }

    @Test fun rolesOfTheProtomapsAndOpenMapTilesLayers() {
        val p = palette(NovaLooks.Ocean, true)
        fun colourOf(json: String, id: String, key: String) = layers(json).first { it.getString("id") == id }.getJSONObject("paint").getString(key)
        val oc = StyleRecolor.recolor(ocLight, p)
        assertEquals(MapColor.format(p.land), colourOf(oc, "earth", "fill-color"))
        assertEquals(MapColor.format(p.water), colourOf(oc, "water", "fill-color"))
        assertEquals(MapColor.format(p.waterway), colourOf(oc, "water_river", "line-color"))   // a thin river stays visible
        assertEquals(MapColor.format(p.roadHighway), colourOf(oc, "roads_highway", "line-color"))
        assertEquals(MapColor.format(p.roadHighway), colourOf(oc, "roads_bridges_highway", "line-color"))
        assertEquals(MapColor.format(p.roadMajor), colourOf(oc, "roads_major", "line-color"))
        assertEquals(MapColor.format(p.casing), colourOf(oc, "roads_bridges_major_casing", "line-color"))
        assertEquals(MapColor.format(p.label), colourOf(oc, "places_locality", "text-color"))
        assertEquals(MapColor.format(p.halo), colourOf(oc, "places_locality", "text-halo-color"))
        assertEquals(MapColor.format(p.waterLabel), colourOf(oc, "water_label_lakes", "text-color"))
        // a light style painted for night gets the dark sprite (light shields would glare)
        assertTrue(JSONObject(oc).getString("sprite").endsWith("/sprites/v4/dark"))
        assertTrue(JSONObject(StyleRecolor.recolor(ocDark, palette(NovaLooks.Ocean, false))).getString("sprite").endsWith("/sprites/v4/light"))
        // the dark style's blue-grey urban area and industry are built-up land, not water
        val lc = layers(StyleRecolor.recolor(ocDark, p)).first { it.getString("id") == "landcover" }.getJSONObject("paint").getJSONArray("fill-color")
        assertEquals(MapColor.format(p.landAlt), lc.getString(lc.toList().indexOf("urban_area") + 1))
        assertEquals(MapColor.format(p.landAlt), colourOf(StyleRecolor.recolor(ocDark, p), "landuse_industrial", "fill-color"))
        val ofm = StyleRecolor.recolor(ofmDark, p)
        assertEquals(MapColor.format(p.water), colourOf(ofm, "water", "fill-color"))
        assertEquals(MapColor.format(p.building), colourOf(ofm, "building", "fill-color"))
    }

    private data class Row(val look: String, val night: Boolean, val road: Double, val major: Double, val highway: Double,
                           val label: Double, val soft: Double, val water: Double, val building: Double, val casing: Double)

    @Test fun contrastOnEveryLook() {
        val rows = ArrayList<Row>()
        for (look in looks) for (night in listOf(true, false)) {
            val p = palette(look, night)
            val c = MapColor::contrast
            val r = Row(look.name, night, c(p.roadMinor, p.land), c(p.roadMajor, p.land), c(p.roadHighway, p.land),
                c(p.label, p.halo), c(p.labelSoft, p.halo), c(p.waterLabel, p.waterHalo), c(p.building, p.land), c(p.routeCasing, p.land))
            rows += r
            val tag = "${look.name} ${if (night) "night" else "day"}"
            assertTrue("$tag minor roads ${r.road}", r.road >= 3.0)
            assertTrue("$tag major roads ${r.major}", r.major >= 3.0)
            assertTrue("$tag highways ${r.highway}", r.highway >= 3.0)
            assertTrue("$tag labels ${r.label}", r.label >= 7.0)
            assertTrue("$tag minor labels ${r.soft}", r.soft >= 7.0)
            assertTrue("$tag water labels ${r.water}", r.water >= 4.5)
            assertTrue("$tag buildings subtle but visible ${r.building}", r.building in 1.1..2.0)
            assertTrue("$tag route casing vs land ${r.casing}", r.casing >= 3.0)
            // labels also read straight on the land (where a halo is thin)
            assertTrue("$tag label on land", c(p.label, p.land) >= 4.5)
            // the road order holds: highways stand out most
            if (night) assertTrue(MapColor.luminance(p.roadHighway) > MapColor.luminance(p.roadMajor) && MapColor.luminance(p.roadMajor) > MapColor.luminance(p.roadMinor))
            else assertTrue(MapColor.luminance(p.roadHighway) < MapColor.luminance(p.roadMajor) && MapColor.luminance(p.roadMajor) < MapColor.luminance(p.roadMinor))
            // night is dark but never black; day is light; water darker than land by night
            val land = MapColor.toLch(p.land)
            if (night) {
                assertTrue("$tag land L ${land.l}", land.l in 0.22..0.34); assertTrue(MapColor.luminance(p.land) > 0.015)
                assertTrue(MapColor.luminance(p.water) < MapColor.luminance(p.land))
                assertEquals(0xFFFFFFFF.toInt(), p.routeCasing)
            } else {
                assertTrue("$tag land L ${land.l}", land.l > 0.9)
                assertTrue(MapColor.luminance(p.routeCasing) < 0.05)
            }
            assertEquals(tokens(look).accent or (0xFF shl 24), p.routeLine); assertEquals(p.routeLine, p.puck)
        }
        println("look              theme  road  major  highway  label  minorLabel  waterLabel  building  routeCasing")
        for (r in rows) println(String.format(java.util.Locale.US, "%-16s  %-5s  %4.1f  %5.1f  %7.1f  %5.1f  %10.1f  %10.1f  %8.2f  %11.1f",
            r.look, if (r.night) "night" else "day", r.road, r.major, r.highway, r.label, r.soft, r.water, r.building, r.casing))
    }

    /** The driver display's map: quieter than the big one in every look, with the route and the names still plain to see. */
    @Test fun quietOnTheDriverDisplay() {
        for (look in looks) for (night in listOf(true, false)) {
            val big = palette(look, night); val p = big.calm(); val n = "${look.name} ${if (night) "night" else "day"}"
            fun c(a: Int) = MapColor.contrast(a, p.land)
            assertTrue("$n: the route ${c(p.routeLine)}", c(p.routeLine) >= MapPalette.ROUTE_CONTRAST - .01)
            assertTrue("$n: names", MapColor.contrast(p.label, p.halo) >= MapPalette.LABEL_CONTRAST && c(p.label) >= MapPalette.LABEL_CONTRAST)
            assertTrue("$n: small streets ${c(p.roadMinor)}, big ones ${c(p.roadMajor)}", c(p.roadMinor) in 1.2..2.2 && c(p.roadMajor) > c(p.roadMinor) + .15 && c(p.roadHighway) >= c(p.roadMajor))
            assertTrue("$n: the route before every street", c(p.routeLine) > c(p.roadHighway) + 1)
            for (x in listOf(p.roadMinor, p.roadMajor, p.roadHighway, p.building, p.park, p.water)) assertTrue("$n: quieter", MapColor.contrast(x, p.land) <= maxOf(MapColor.contrast(big.roadHighway, big.land), 2.0))
            if (night) assertTrue("$n: darker", MapColor.luminance(p.land) < MapColor.luminance(big.land))
        }
    }

    /** OV Oops' own purple for the route on the driver display: as chosen, and as plain to see as the others' by day and at night. */
    @Test fun theLooksOwnRoute() {
        for ((night, own) in listOf(true to 0xFF8D91D6.toInt(), false to 0xFF5A5D8A.toInt())) {
            val p = MapPalette.forDriver(tokens(NovaLooks.Stock).copy(routeNight = 0xFF8D91D6.toInt(), routeDay = 0xFF5A5D8A.toInt()), night)
            assertEquals(own, p.routeLine); assertTrue("${MapColor.contrast(p.routeLine, p.land)}", MapColor.contrast(p.routeLine, p.land) >= MapPalette.ROUTE_CONTRAST)
            assertEquals("the car's arrow by day too", if (night) 0xFFFFFFFF.toInt() else own, p.puck)
        }
    }

    /** What stands on the driver display's map: street names big enough to read there in either style, no shields, no buildings, no places to visit. */
    @Test fun littleAndBigOnTheDriverDisplay() {
        for (style in listOf(ocDark, ocLight, ofmDark, ofmPositron, ofmLiberty)) {
            val ls = layers(StyleTrim.forDriver(style, NavMap.NAME.toDouble()))
            assertTrue(ls.none { l -> listOf("shield", "building").any { it in l.getString("id") } || l.optString("source-layer") in setOf("poi", "pois", "building", "buildings") })
            val names = ls.filter { it.getString("type") == "symbol" && it.optString("source-layer") in setOf("roads", "transportation_name") }
            assertTrue(names.isNotEmpty())
            for (l in names) for (h in listOf(360, 400, 720)) {
                val glass = org.oceanlive.nova.cluster.ClusterPlaces.frame(1920f, h.toFloat()).unit
                val px = l.getJSONObject("layout").getDouble("text-size") * NavMap.pixelRatio(glass)
                assertTrue("${l.getString("id")} $px px of $h", px >= 24); assertTrue("the route", NavMap.ROUTE_W * NavMap.pixelRatio(glass) >= 12)
            }
            for (l in ls) (l.optJSONObject("layout")?.opt("text-size") as? Number)?.let { assertTrue(l.getString("id"), it.toDouble() >= NavMap.NAME - .01) }
            assertNotNull("the route still knows its place", StyleRecolor.routeBelow(StyleTrim.forDriver(style, NavMap.NAME.toDouble())))
        }
        // the arrow is as big as we say, whatever Android says of the display
        for (g in listOf(1f, 1.11f, 1.5f, 2f)) assertEquals(NavMap.ARROW * g, 63 / (NavMap.arrowDensity(g) / 160f) * NavMap.pixelRatio(g), .2f)
    }

    @Test fun theMapTakesTheLooksHue() {
        // Synthwave's purple surfaces give a purple land by night and a lavender one by day; parks stay green-ish, water blue-ish
        val panelHue = MapColor.toLch(tokens(NovaLooks.Synthwave).panel).h
        for (night in listOf(true, false)) {
            val p = palette(NovaLooks.Synthwave, night)
            val land = MapColor.toLch(p.land)
            assertTrue("land hue ${land.h} vs $panelHue", MapColor.hueDistance(land.h, panelHue) < 15)
            assertTrue(land.c > 0.01)
            assertTrue(MapColor.hueDistance(MapColor.toLch(p.park).h, 150.0) < 70)
            assertTrue(MapColor.hueDistance(MapColor.toLch(p.water).h, 250.0) < 40)
        }
        // different looks, different maps
        assertNotEquals(palette(NovaLooks.Synthwave, true).land, palette(NovaLooks.Ocean, true).land)
        assertNotEquals(palette(NovaLooks.Ember, false).land, palette(NovaLooks.Ocean, false).land)
    }

    @Test fun theRouteGoesAboveEveryRoadAndBelowTheFirstLabel() {
        for (style in listOf(ocDark, ocLight, StyleRecolor.recolor(ocDark, palette(NovaLooks.Synthwave, true)), ofmDark, ofmPositron, ofmLiberty,
                StyleRecolor.recolor(ofmPositron, palette(NovaLooks.Synthwave, true)))) {
            val ls = layers(style)
            val below = StyleRecolor.routeBelow(style)!!
            val at = ls.indexOfFirst { it.getString("id") == below }
            val roadIdx = ls.withIndex().filter { (_, l) -> l.getString("type") == "line" &&
                Regex("^(roads_|bridges|tunnels|road_|bridge_|tunnel_|highway_|railway)").containsMatchIn(l.getString("id")) }.map { it.index }
            assertTrue(roadIdx.isNotEmpty())
            assertTrue("route at $at must be above road layer ${roadIdx.max()}", roadIdx.all { it < at })
            assertEquals("symbol", ls[at].getString("type"))
            assertTrue("no label between the roads and the route", ls.subList(roadIdx.max() + 1, at).none { it.getString("type") == "symbol" })
        }
        // OpenFreeMap's dark style has a water label before its roads: the route used to go there, under every road
        assertNotEquals("water_name", StyleRecolor.routeBelow(ofmDark))
        assertEquals("water_waterway_label", StyleRecolor.routeBelow(ocDark))
        assertNull(StyleRecolor.routeBelow("""{"layers":[{"id":"roads_minor","type":"line"}]}"""))
    }

    @Test fun colourParsing() {
        assertEquals(0xFF112233.toInt(), MapColor.parse("#123"))
        assertEquals(0xFF1E2733.toInt(), MapColor.parse("#1E2733"))
        assertEquals(0x80FF0000.toInt(), MapColor.parse("#FF000080"))
        assertEquals(0xFF263C34.toInt(), MapColor.parse("rgba(38, 60, 52, 1)"))
        assertEquals(0xFF00FF00.toInt(), MapColor.parse("hsl(120, 100%, 50%)"))
        assertEquals(128, MapColor.alpha(MapColor.parse("hsla(0, 0%, 0%, 0.5)")!!), )
        assertNull(MapColor.parse("park")); assertNull(MapColor.parse("#12345"))
        assertEquals("#1E2733", MapColor.format(0xFF1E2733.toInt()))
        assertEquals("rgba(30, 39, 51, 0.502)", MapColor.format(0x801E2733.toInt()))
        // OKLCH round trip
        for (c in listOf(0xFF1E2733.toInt(), 0xFFFF5FD7.toInt(), 0xFF22103D.toInt(), 0xFFF1EEE8.toInt())) {
            val back = MapColor.fromLch(MapColor.toLch(c))
            assertTrue(MapColor.format(back), kotlin.math.abs(MapColor.red(back) - MapColor.red(c)) <= 1 && kotlin.math.abs(MapColor.blue(back) - MapColor.blue(c)) <= 1)
        }
        assertEquals(21.0, MapColor.contrast(0xFF000000.toInt(), 0xFFFFFFFF.toInt()), 0.01)
    }

    /**
     * Not a check: with -Dnova.mapPreviewDir=<dir> (or NOVA_MAP_PREVIEW_DIR), writes the recoloured Ocean Live styles
     * (Synthwave night and day, Ocean night and day) with absolute tile URLs plus the route paint, for the headless
     * previews.
     */
    @Test fun dumpPreviews() {
        val dir = (System.getProperty("nova.mapPreviewDir") ?: System.getenv("NOVA_MAP_PREVIEW_DIR"))?.let(::File) ?: return
        dir.mkdirs()
        for ((look, night) in listOf(NovaLooks.Synthwave to true, NovaLooks.Synthwave to false, NovaLooks.Ocean to true, NovaLooks.Ocean to false,
                NovaLooks.Ember to false, NovaLooks.Midnight to true)) {
            val p = palette(look, night)
            val s = JSONObject(StyleRecolor.recolor(if (night) ocDark else ocLight, p))
            s.getJSONObject("sources").getJSONObject("protomaps").apply {
                remove("url"); put("tiles", JSONArray().put("https://hardware.oceanlive.org/api/maps/tiles/v1/{z}/{x}/{y}.mvt")); put("maxzoom", 15)
            }
            s.put("metadata", JSONObject().put("nova", JSONObject().put("routeBelow", StyleRecolor.routeBelow(s.toString()))
                .put("routeLine", MapColor.format(p.routeLine)).put("routeCasing", MapColor.format(p.routeCasing)).put("puck", MapColor.format(p.puck))))
            File(dir, "${look.name.lowercase().replace(' ', '-')}-${if (night) "night" else "day"}.json").writeText(s.toString(1))
        }
        // the OpenFreeMap fallback (its own tile source left as is), Synthwave
        for ((name, night) in listOf("openfreemap-dark.json" to true, "openfreemap-positron.json" to false)) {
            val p = palette(NovaLooks.Synthwave, night)
            val s = JSONObject(StyleRecolor.recolor(StyleTrim.trim(res(name)), p))
            s.put("metadata", JSONObject().put("nova", JSONObject().put("routeBelow", StyleRecolor.routeBelow(s.toString()))
                .put("routeLine", MapColor.format(p.routeLine)).put("routeCasing", MapColor.format(p.routeCasing)).put("puck", MapColor.format(p.puck))))
            File(dir, "fallback-synthwave-${if (night) "night" else "day"}.json").writeText(s.toString(1))
        }
    }
}
