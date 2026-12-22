package org.oceanlive.nova.route

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.charge.Plug
import org.oceanlive.nova.copilot.CopilotTools

/** Replies shaped exactly as the gateway's maps.ts builds them (compactTrip, place, charger, weather). */
class GatewayParseTest {
    private val line = listOf(LatLon(42.0, -85.0), LatLon(42.0, -85.01), LatLon(42.0, -85.02), LatLon(42.0, -85.03), LatLon(42.0, -85.04))

    /** Two legs (a stop at point 2): the server offsets the second leg's shape_index by 2. */
    private fun routeReply(elevation: String = """{"step_km":1,"m":[180,null,190]}""", limits: String = """[{"km_from_start":0,"kmh":50},{"km_from_start":1.2,"kmh":null},{"km_from_start":2.4,"kmh":"none"}]""",
                           partial: Boolean = false) = """
        {"units":"km","km":3.31,"distance":3.31,"min":2.5,"polyline":"${Polyline.encode(line, 6).replace("\\", "\\\\")}",
         "maneuvers":[
          {"type":"start","instruction":"Drive west on Main Street.","verbal_pre":"Drive west on Main Street.","verbal_post":null,"verbal_alert":null,
           "street":"Main Street","km_from_start":0,"km":1,"min":1,"shape_index":0,"leg":0,
           "lanes":[{"indications":["straight","right"],"valid":true,"active":false,"valid_indication":"straight","active_indication":null}]},
          {"type":"waypoint","instruction":"You have arrived at your waypoint.","verbal_pre":null,"verbal_post":null,"verbal_alert":null,
           "street":"","km_from_start":1,"km":0,"min":0,"shape_index":2,"leg":0},
          {"type":"start","instruction":"Drive west.","verbal_pre":null,"verbal_post":null,"verbal_alert":null,
           "street":"","km_from_start":1,"km":2,"min":1.5,"shape_index":2,"leg":1,"exit":{"number":"38","toward":"Chicago"},"roundabout_exit":2},
          {"type":"destination","instruction":"You have arrived at your destination.","verbal_pre":null,"verbal_post":null,"verbal_alert":null,
           "street":"","km_from_start":3,"km":0,"min":0,"shape_index":4,"leg":1}],
         "legs":[{"km":1,"min":1},{"km":2,"min":1.5}],
         "speed_limits":$limits,"speed_limits_partial":$partial,
         "elevation":$elevation,"alternates":[],
         "attribution":"Map data © OpenStreetMap contributors","destination":null}
    """.trimIndent()

    @Test fun routeReplyAsRawRoute() {
        val (raw, nav) = GatewayParse.route(routeReply())
        assertEquals("gateway", raw.source)
        assertEquals(5, raw.points.size)
        assertEquals(3.31, raw.distanceKm, 1e-9)
        assertEquals(150.0, raw.timeS, 1e-9)
        // leg 0: 1 km in 1 min = 60 km/h on edges 0..1; leg 1: 2 km in 1.5 min = 80 km/h on edges 2..3
        assertEquals(listOf(60f, 60f, 80f, 80f), raw.edgeSpeedKmh.toList())
        // the null sample is filled from its neighbour
        assertEquals(listOf(180f, 180f, 190f), raw.elevation!!.toList())
        assertEquals(1.0, raw.elevIntervalKm, 0.0)
        assertEquals(4, nav.maneuvers.size)
        assertEquals("Drive west on Main Street.", nav.maneuvers[0].verbalPre)
        assertNull(nav.maneuvers[0].verbalPost)
        assertEquals(listOf("straight", "right"), nav.maneuvers[0].lanes[0].indications)
        assertEquals("straight", nav.maneuvers[0].lanes[0].validIndication)
        assertNull(nav.maneuvers[0].lanes[0].activeIndication)
        assertEquals(2, nav.maneuvers[2].shapeIndex); assertEquals(1, nav.maneuvers[2].leg)
        assertEquals("38", nav.maneuvers[2].exit["number"]); assertEquals(2, nav.maneuvers[2].roundaboutExit)
        assertEquals(listOf(0.0 to 50, 1.2 to null, 2.4 to NavRoute.NO_LIMIT), nav.speedLimits)
        assertTrue(nav.complete)
        // the profile builds from it as from Valhalla
        val p = ProfileBuilder.build(raw, line.last())
        assertTrue(p.hasElevation)
        assertEquals(3.3, p.totalKm, 0.1)
        assertNotNull(JSONObject(nav.toJson().toString()).getJSONArray("maneuvers"))
    }

    @Test fun aParsedReplyIsReadAsItIs() {
        val o = JSONObject(routeReply())
        val before = o.toString()
        val (raw, nav) = GatewayParse.route(o)
        val (raw2, nav2) = GatewayParse.route(before)
        assertEquals(before, o.toString())
        assertEquals(raw2.points, raw.points); assertEquals(raw2.edgeSpeedKmh.toList(), raw.edgeSpeedKmh.toList())
        assertEquals(raw2.elevation!!.toList(), raw.elevation!!.toList()); assertEquals(raw2.timeS, raw.timeS, 0.0)
        assertEquals(nav2.toJson().toString(), nav.toJson().toString())
    }

    @Test fun incompleteRoutesAreMarked() {
        val (raw, nav) = GatewayParse.route(routeReply(elevation = "null", limits = "null"))
        assertNull(raw.elevation)
        assertFalse(nav.complete); assertTrue(nav.limitsPartial)
        assertFalse(GatewayParse.route(routeReply(partial = true)).second.complete)
        // step_km below 1 is read as 1; a bigger step is kept
        assertEquals(4.0, GatewayParse.route(routeReply(elevation = """{"step_km":4,"m":[1,2]}""")).first.elevIntervalKm, 0.0)
    }

    @Test fun routeRequest() {
        val o = JSONObject(GatewayParse.routeRequest(LatLon(42.1234567, -85.5), LatLon(41.9, -87.6), "en-US", 359.7))
        assertEquals("km", o.getString("units")); assertEquals("auto", o.getString("costing")); assertEquals("en-US", o.getString("locale"))
        assertEquals(42.123457, o.getJSONObject("from").getDouble("lat"), 1e-9)
        assertEquals(0, o.getInt("heading"))                       // 359.7 rounds to 360 = 0
        assertFalse(o.has("via")); assertFalse(o.has("alternates"))
        assertFalse(JSONObject(GatewayParse.routeRequest(LatLon(1.0, 1.0), LatLon(2.0, 2.0), "de-DE")).has("heading"))
    }

    @Test fun classifiesFailures() {
        val noRoute = GatewayParse.failure(422, """{"error":"No route found between those places.","code":"no_route","detail":"x"}""", null)
        assertEquals("no_route", GatewayParse.routeError(noRoute)!!.code)
        val rejected = GatewayParse.failure(400, """{"error":"The route service can't plan that trip.","code":"route_rejected","error_code":154}""", null)
        assertEquals("route_rejected", GatewayParse.routeError(rejected)!!.code)
        assertEquals(GatewayParse.Verdict.SPLIT, GatewayParse.classify(413, "too_long"))
        // everything else goes to the public services
        for ((status, code) in listOf(401 to "signin_required", 403 to "not_enabled", 404 to "not_found", 429 to "rate_limited",
                503 to "busy", 503 to "auth_unavailable", 504 to null, 500 to null, 400 to "bad_request", 422 to "other")) {
            assertEquals("$status $code", GatewayParse.Verdict.FALLBACK, GatewayParse.classify(status, code))
            assertNull(GatewayParse.routeError(GatewayParse.Failure(status, code, null, null, null)))
        }
        assertEquals(GatewayParse.Verdict.OK, GatewayParse.classify(200, null))
        // a body that isn't JSON still gives a usable failure
        val html = GatewayParse.failure(502, "<html>bad gateway</html>", 7)
        assertNull(html.code); assertEquals(7L, html.retryAfterS)
    }

    @Test fun pausesAfterFailures() {
        fun f(status: Int, code: String?, reason: String? = null, retry: Long? = null) = GatewayParse.Failure(status, code, reason, null, retry)
        val k = GatewayParse.Kind.ROUTE
        GatewayParse.pause(f(401, "signin_required"), k)!!.let { assertTrue(it.all); assertEquals(5 * 60_000L, it.ms) }
        GatewayParse.pause(f(403, "not_enabled"), k)!!.let { assertTrue(it.all); assertEquals(300_000L, it.ms) }   // owners re-test right after an account change
        // Retry-After is capped at a minute...
        GatewayParse.pause(f(503, "busy", retry = 5), k)!!.let { assertTrue(it.all); assertEquals(5_000L, it.ms) }
        GatewayParse.pause(f(429, "rate_limited", "per_minute", 600), k)!!.let { assertEquals(60_000L, it.ms) }
        // ...except a daily cap: until it resets, only that kind for a per-kind cap
        GatewayParse.pause(f(429, "rate_limited", "daily_route", 7200), k)!!.let { assertFalse(it.all); assertEquals(7_200_000L, it.ms) }
        GatewayParse.pause(f(429, "rate_limited", "daily_limit", 7200), k)!!.let { assertTrue(it.all); assertEquals(7_200_000L, it.ms) }
        GatewayParse.pause(f(429, "rate_limited", "global", 999_999), k)!!.let { assertEquals(GatewayParse.DAY_MS, it.ms) }
        GatewayParse.pause(f(429, "rate_limited", "meteo_daily", 100), GatewayParse.Kind.WEATHER)!!.let { assertFalse(it.all) }
        assertNull(GatewayParse.pause(f(504, null), k))
        assertNull(GatewayParse.pause(f(422, "no_route"), k))
    }

    @Test fun driverTextWhenAllFails() {
        fun f(status: Int, code: String?, reason: String? = null) = GatewayParse.Failure(status, code, reason, null, null)
        assertEquals("Map limit for today reached; try again later.", GatewayParse.failureText(f(429, "rate_limited", "daily_route"), true, false, true))
        assertEquals("The map service is busy. Try again in a few seconds.", GatewayParse.failureText(f(503, "busy"), true, false, true))
        assertEquals(GatewayParse.SIGN_IN_TEXT, GatewayParse.failureText(null, publicTls = true, publicTimeout = false, signedIn = false))
        // signed in: the gateway's own answer, never the generic "couldn't reach"
        val t = GatewayParse::failureText
        assertEquals(GatewayParse.SIGN_IN_AGAIN_TEXT, t(f(401, "signin_required"), true, false, true))
        assertEquals(GatewayParse.NOT_ENABLED_TEXT, t(f(403, "not_enabled"), true, false, true))
        assertEquals(GatewayParse.TROUBLE_TEXT, t(f(503, "auth_unavailable"), true, false, true))
        assertEquals(GatewayParse.TROUBLE_TEXT, t(f(502, "upstream"), true, false, true))
        assertEquals(GatewayParse.TROUBLE_TEXT, t(f(404, null), true, false, true))
        assertEquals(GatewayParse.TROUBLE_TEXT, t(f(302, null), true, false, true))
        assertEquals(GatewayParse.TOO_LONG_TEXT, t(f(504, "timeout"), true, false, true))
        assertEquals(GatewayParse.TOO_LONG_TEXT, t(java.net.SocketTimeoutException("deadline"), true, false, true))
        assertEquals(GatewayParse.SECURE_TEXT, t(javax.net.ssl.SSLHandshakeException("x"), true, false, true))
        assertEquals(GatewayParse.TOO_LONG_TEXT, t(java.io.IOException(java.net.SocketTimeoutException()), true, false, true))
        assertEquals(GatewayParse.OFFLINE_TEXT, t(java.net.UnknownHostException("h"), true, false, true))
        assertEquals(GatewayParse.OFFLINE_TEXT, t(java.net.ConnectException("c"), true, false, true))
        assertEquals(GatewayParse.OFFLINE_TEXT, GatewayParse.failureText(null, publicTls = false, publicTimeout = false, signedIn = false))
        assertTrue(GatewayParse.failureText(null, false, true, false).contains("too long"))
    }

    @Test fun logLineHasNoFreeText() {
        val f = GatewayParse.Failure(403, "not_enabled", null, "secret text", null)
        assertEquals("Failure 403 not_enabled", GatewayParse.logLine(f))
        assertEquals("Failure 429 rate_limited/daily_route", GatewayParse.logLine(GatewayParse.Failure(429, "rate_limited", "daily_route", null, null)))
        val wrapped = java.io.IOException("https://example.org/route/v1/driving/1,2;3,4", javax.net.ssl.SSLHandshakeException("x"))
        assertEquals("IOException <- SSLHandshakeException", GatewayParse.logLine(wrapped))
        assertFalse(GatewayParse.logLine(wrapped).contains("example"))
    }

    @Test fun placesAndReverse() {
        val body = """{"results":[
            {"name":"Kalamazoo","label":"MI, US","lat":42.291707,"lon":-85.587229,"category":"boundary","type":"administrative","km":12.3},
            {"name":"","label":"123 Main Street, Portage, US","lat":42.2,"lon":-85.6,"category":"place","type":"house"},
            {"name":"Nowhere","label":"","lat":"x","lon":1}],"attribution":"Map data © OpenStreetMap contributors"}"""
        val ps = GatewayParse.places(body)
        assertEquals(2, ps.size)
        assertEquals(Place("Kalamazoo", 42.291707, -85.587229, "MI, US", PlaceKind.SEARCH), ps[0].copy(hit = null))
        assertEquals(SearchHit(km = 12.3, far = false, web = false, confidence = null, category = "boundary", type = "administrative"), ps[0].hit)
        assertEquals("123 Main Street, Portage, US", ps[1].name)
        assertTrue(GatewayParse.places("""{"results":[],"attribution":"x"}""").isEmpty())

        val rev = GatewayParse.reverse("""{"result":{"name":"","label":"Portage, US","lat":42.2,"lon":-85.6,"category":"place","type":"house",
            "road":"Main Street","house_number":"12","city":"Portage","postcode":"49002","state":"Michigan","country_code":"US"},"attribution":"x"}""")!!
        assertEquals("12 Main Street", rev.name); assertEquals("Portage, US", rev.detail); assertEquals(PlaceKind.COORDS, rev.kind)
        assertEquals("Shell", GatewayParse.reverse("""{"result":{"name":"Shell","label":"Portage, US","lat":42.2,"lon":-85.6,"road":null,"house_number":null}}""")!!.name)
        assertNull(GatewayParse.reverse("""{"result":null,"attribution":"x"}"""))
        assertTrue(GatewayParse.geocodePath("Kalamazoo MI", LatLon(42.2917, -85.5872), "en-US").contains("q=Kalamazoo+MI&near=42.3,-85.6&limit=5&lang=en-US"))
        assertEquals("/api/maps/reverse?lat=42.2917&lon=-85.5872&lang=en-US", GatewayParse.reversePath(LatLon(42.29171, -85.58722), "en-US"))
    }

    @Test fun chargers() {
        val body = """{"corridor_km":5,"min_kw":null,"count":2,"truncated":true,"partial":false,"chargers":[
            {"id":"node/123","name":null,"operator":null,"network":"Ionna","lat":42.1,"lon":-85.2,"kw":400,
             "plugs":[{"type":"type1_combo","count":4,"kw":400},{"type":"nacs","count":2,"kw":250},{"type":"schuko","count":1,"kw":null}],
             "capacity":6,"fee":"yes","hours":"24/7","km_from_start":12.3,"off_route_km":0.4},
            {"id":"way/9","name":"Library","operator":"City","network":null,"lat":42.2,"lon":-85.3,"kw":null,
             "plugs":[],"capacity":null,"fee":null,"hours":null,"km_from_start":20,"off_route_km":1}],
            "attribution":"Map data © OpenStreetMap contributors"}"""
        val r = GatewayParse.chargersOrNull(body)!!
        assertTrue(r.truncated); assertFalse(r.partial)
        val a = r.chargers[0]
        assertEquals("osm:node/123", a.id)
        assertEquals("Ionna", a.name); assertEquals("Ionna", a.operator)
        assertEquals(400.0, a.maxKw!!, 0.0)
        assertEquals(listOf(Plug.CCS, Plug.NACS), a.plugs)
        assertEquals(6, a.capacity); assertEquals(true, a.fee); assertEquals("24/7", a.openingHours)
        assertNull(a.access); assertNull(a.address); assertEquals("osm", a.source)
        val b = r.chargers[1]
        assertEquals("osm:way/9", b.id); assertNull(b.maxKw); assertNull(b.fee); assertNull(b.capacity); assertNull(b.openingHours)
        // an Overpass reply cached under the same key is not a gateway reply
        assertNull(GatewayParse.chargersOrNull("""{"version":0.6,"elements":[]}"""))
        val req = JSONObject(GatewayParse.chargersRequest(line))
        assertEquals(5.0, req.getDouble("corridor_km"), 0.0)
        assertFalse(req.has("min_kw"))
        assertTrue(req.getBoolean("dc_only"))                     // AC-only stations dropped server-side, unknown kept
        assertEquals(line, Polyline.decode(req.getString("polyline"), 6))
        // the server's Open Charge Map sites keep OCM ids, so they merge with the car's own OCM results
        val o = GatewayParse.chargersOrNull("""{"chargers":[{"id":"ocm/4711","name":"EVgo Cle Elum","operator":"EVgo","lat":47.19,"lon":-120.93,
            "kw":100,"plugs":[{"type":"type1_combo","count":2,"kw":100}]}],"truncated":false,"partial":false}""")!!.chargers.single()
        assertEquals("ocm:4711", o.id); assertEquals("ocm", o.source); assertEquals(listOf(Plug.CCS), o.plugs)
    }

    private val weather = """{"units":{"temp":"C","wind":"km/h","precip":"mm"},"timezone":"America/Detroit","elevation_m":250,
        "current":{"time":"2026-12-13T04:00","temp":-3.2,"feels":-8.1,"wind":14.0,"wind_dir":250,"gust":30,"precip":0,"code":3,"is_day":false},
        "hourly":{"time":["2026-12-13T04:00","2026-12-13T05:00"],"temp":[-3.2,null],"wind":[14,15],"wind_dir":[250,255],"gust":[30,31],
          "precip_prob":[10,20],"precip":[0,0.1],"code":[3,71]},"attribution":"Weather data by Open-Meteo.com"}"""

    @Test fun weatherForTheCopilot() {
        val om = JSONObject(GatewayParse.weatherAsOpenMeteo(weather))
        assertEquals(-3.2, om.getJSONObject("current").getDouble("temperature_2m"), 0.0)
        assertEquals(0, om.getJSONObject("current").getInt("is_day"))
        val s = CopilotTools.weatherSummary(om.toString(), 2, "km", "C")
        assertEquals(-3, s.getJSONObject("now").getInt("temp_C"))
        assertEquals(14, s.getJSONObject("now").getInt("wind_kmh"))
        val hours = s.getJSONArray("hours")
        assertEquals(2, hours.length())
        assertEquals(10, hours.getJSONObject(0).getInt("rain_chance_pct"))
        assertFalse(hours.getJSONObject(1).has("temp_C"))            // the null hour is left out
        assertTrue(GatewayParse.weatherPath(LatLon(42.29171, -85.58722)).endsWith("lat=42.29&lon=-85.59&units=metric"))
        assertTrue(GatewayParse.weatherPath(LatLon(42.0, -85.0), imperial = true).endsWith("units=imperial"))
    }

    @Test fun weatherForThePlanner() {
        val wp = GatewayParse.weatherPoint(weather, LatLon(42.29, -85.59))!!
        // 04:00 in Detroit in December (UTC-5) is 09:00 UTC
        val utc = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { clear(); set(2026, 11, 13, 9, 0) }.timeInMillis / 1000
        assertEquals(utc, wp.timeS[0]); assertEquals(utc + 3600, wp.timeS[1])
        assertEquals(-3.2f, wp.tempC[0], 1e-4f); assertTrue(wp.tempC[1].isNaN())
        assertEquals(15f, wp.windKmh[1], 0f); assertEquals(255f, wp.windFromDeg[1], 0f)
        assertNull(GatewayParse.weatherPoint("""{"timezone":"GMT","hourly":{"time":["bad"]}}""", LatLon(0.0, 0.0)))
        // start, a third, two thirds, end
        assertEquals(listOf(0, 3, 6, 9), GatewayParse.fewSamples((0..9).toList()))
        assertEquals(listOf(0, 1), GatewayParse.fewSamples(listOf(0, 1)))
    }

    @Test fun smartSearchHitsAndCaching() {
        val body = """{"results":[
            {"name":"Blue Heron Coffee","label":"112 S Main St, Portage, MI 49002","lat":42.2,"lon":-85.58,"category":"business","type":"coffee shop",
             "km":2.4,"far":false,"source":"smart","confidence":0.9,"address":"112 S Main St, Portage, MI 49002"},
            {"name":"Blue Heron Coffee","label":"Traverse City, MI","lat":44.76,"lon":-85.62,"category":"amenity","type":"cafe",
             "km":290.1,"far":true,"source":"address","confidence":1.7}],"mode":"smart","attribution":"x"}"""
        val ps = GatewayParse.places(body)
        assertEquals(2, ps.size)
        assertTrue(ps[0].hit!!.web); assertFalse(ps[0].hit!!.far); assertEquals(2.4, ps[0].hit!!.km!!, 1e-9)
        assertEquals("business", ps[0].hit!!.category)
        assertFalse(ps[1].hit!!.web); assertTrue(ps[1].hit!!.far)
        assertEquals(1.0, ps[1].hit!!.confidence!!, 1e-9)          // clamped to 0..1
        assertTrue(GatewayParse.cacheable(body))
        // the web search wasn't used (a limit, a failure): not kept on the car, the next search asks again
        assertFalse(GatewayParse.cacheable("""{"results":[],"mode":"address","smart_unavailable":"daily_limit"}"""))
        assertFalse(GatewayParse.cacheable("not json"))
        // recents and favourites never keep search details
        assertFalse(ps[0].toJson().has("hit")); assertFalse(ps[0].toJson().has("km"))
    }

    @Test fun whetherTheWebSearchAnswered() {
        val web = """{"results":[{"name":"A","lat":1,"lon":2,"source":"smart"},{"name":"B","lat":1,"lon":2,"source":"address"}],"mode":"smart"}"""
        assertFalse(GatewayParse.webMissed(web))
        // the web search ran but nothing it named could be placed: only Nominatim's guesses are left
        assertTrue(GatewayParse.webMissed("""{"results":[{"name":"B","lat":1,"lon":2,"source":"address"}],"mode":"smart"}"""))
        // it couldn't be used (a limit, a failure)
        assertTrue(GatewayParse.webMissed("""{"results":[{"name":"B","lat":1,"lon":2,"source":"address"}],"mode":"address","smart_unavailable":"budget"}"""))
        assertEquals("budget", GatewayParse.smartUnavailable("""{"results":[],"smart_unavailable":"budget"}"""))
        // an address search (or a town the gateway matched itself) is trusted as before
        assertFalse(GatewayParse.webMissed("""{"results":[{"name":"123 Main St","lat":1,"lon":2,"source":"address"}],"mode":"address"}"""))
        assertNull(GatewayParse.smartUnavailable("""{"results":[],"mode":"address"}"""))
        assertTrue(GatewayParse.webMissed("not json"))
    }

    /** The gateway's answer for "400 Broad St" in Seattle WA: one address at two map points, 1.7 km apart. */
    private val grandAve = """{"results":[
 {"name":"400 Broad Street","label":"Seattle, US","lat":47.605136,"lon":-122.363830,"category":"place","type":"house","km":2.1,"source":"address","confidence":0,"address":"400 Broad Street, Seattle, Washington 98109, US","far":false,"conflict":true},
 {"name":"400 Broad Street","label":"Seattle, US","lat":47.620500,"lon":-122.349300,"category":"place","type":"house","km":0.4,"source":"address","confidence":0,"address":"400 Broad Street, Seattle, Washington 98109, US","far":false,"conflict":true}
],"attribution":"x","mode":"address","note":"This address has more than one map point. Pick the right one."}"""

    @Test fun conflictingMapPointsAreParsedWithTheNote() {
        val ps = GatewayParse.places(grandAve)
        assertEquals(2, ps.size)
        assertTrue(ps.all { it.hit?.conflict == true })
        assertEquals("This address has more than one map point. Pick the right one.", GatewayParse.conflictNote(grandAve))
        // no conflict: no note, even when the reply carries one (the smart search's own note)
        assertNull(GatewayParse.conflictNote("""{"results":[{"name":"A","lat":1,"lon":2}],"note":"web says hi"}"""))
        assertFalse(GatewayParse.places("""{"results":[{"name":"A","lat":1,"lon":2}]}""").single().hit!!.conflict)
        // conflicts without a note: Nova's own words
        assertEquals(org.oceanlive.nova.nav.PlaceList.CONFLICT_NOTE,
            GatewayParse.conflictNote("""{"results":[{"name":"A","lat":1,"lon":2,"conflict":true},{"name":"A","lat":1.1,"lon":2,"conflict":true}]}"""))
        assertNull(GatewayParse.conflictNote("not json"))
    }
}
