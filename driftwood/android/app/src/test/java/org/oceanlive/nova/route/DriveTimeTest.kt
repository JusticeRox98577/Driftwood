package org.oceanlive.nova.route

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.nav.EnergyInputs
import org.oceanlive.nova.nav.NavApi
import org.oceanlive.nova.nav.NavEnergy
import org.oceanlive.nova.nav.OptionKind
import org.oceanlive.nova.nav.energy.EnergyConditions
import org.oceanlive.nova.nav.energy.LiveArrival
import org.oceanlive.nova.nav.guide.Fix
import org.oceanlive.nova.nav.guide.Guidance

/** How long a route really takes (route/DriveTime): real data first, then roads made for each rule. */
class DriveTimeTest {
    private fun res(n: String) = JSONObject(javaClass.classLoader!!.getResource("route/$n.json")!!.readText())
    private val names = listOf("pullman_othello_fastest", "pullman_othello_fastest_mi", "pullman_othello_eco", "pullman_othello_eco_mi")

    /** [o] as a router with slower default speeds has it: [min] minutes more, on every step alike or all on the longest one. */
    private fun stretched(o: JSONObject, min: Double, all: Boolean, edges: Boolean): JSONObject {
        val ms = o.getJSONArray("maneuvers")
        val f = (o.getDouble("min") + min) / o.getDouble("min")
        val long = (0 until ms.length()).maxByOrNull { ms.getJSONObject(it).getDouble("km") }!!
        for (i in 0 until ms.length()) ms.getJSONObject(i).let { m ->
            if (all) m.put("min", m.getDouble("min") * f) else if (i == long) m.put("min", m.getDouble("min") + min)
        }
        if (edges) o.getJSONArray("edge_speeds").let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { it.put("kmh", it.getDouble("kmh") / f) } }
        return o.put("min", o.getDouble("min") + min)
    }

    /** Every time there is for one reply is the same one: the card, the steps, the arrival clock, the energy profile, the Route tab. */
    private fun minutes(o: JSONObject): Double {
        val r = NavApi.parseRoute(o)
        assertEquals("the steps", r.totalMin, r.steps.sumOf { it.min }, 0.6)
        assertEquals("the clock", r.totalMin, Guidance(r, 0).update(Fix(r.lat[0], r.lon[0], 5.0, null, 0.0, 0L)).remainingS / 60, 0.8)
        assertEquals("the profile", r.totalMin, NavEnergy.profileOf(o)!!.totalS / 60, 1.0)
        val (raw, nav) = GatewayParse.route(o)
        assertEquals(r.totalMin, raw.timeS / 60, 0.01)
        assertEquals(r.steps.map { it.min }, nav.maneuvers.map { it.min })
        return r.totalMin
    }

    @Test fun theRuralHighwayTakesAboutTwoHours() {
        for (n in names) {
            val real = minutes(res(n))
            assertTrue("$n: $real", real in 110.0..130.0)
            // the same trip from a router that is an hour slower comes out nearly the same
            for (all in listOf(true, false)) for (edges in listOf(true, false)) {
                val slow = stretched(res(n), 60.0, all, edges)
                assertEquals(204.0, slow.getDouble("min"), 0.2)
                val now = minutes(slow)
                assertTrue("$n, stretched ($all, $edges): $now", now in 110.0..130.0 && now >= real - 0.5)
            }
        }
    }

    @Test fun neverFasterThanTheLimitsAndNeverSlowerThanTheRouter() {
        for (n in names) for (o in listOf(res(n), stretched(res(n), 60.0, all = true, edges = false))) {
            val pts = Polyline.decode(o.getString("polyline"))
            val limit = GatewayParse.perEdge(pts, o.getDouble("km"), GatewayParse.steps(o.getJSONArray("speed_limits")))
            val router = GatewayParse.perEdge(pts, o.getDouble("km"), GatewayParse.steps(o.getJSONArray("edge_speeds")))
            val t = DriveTime.of(o, pts)!!
            for (k in t.edgeKmh.indices) if (!limit[k].isNaN())
                assertTrue("$n at $k: ${t.edgeKmh[k]} over ${limit[k]}", t.edgeKmh[k] <= maxOf(limit[k], router[k] * 1.1f) + 0.5f)
            val ms = o.getJSONArray("maneuvers")
            for (i in t.stepMin.indices) assertTrue(t.stepMin[i] <= ms.getJSONObject(i).getDouble("min") + 1e-9)
        }
    }

    @Test fun fastestStaysFastestAndEcoIsComparedWithTheSameClock() {
        for (slow in listOf(false, true)) {
            fun reply(n: String) = res(n).let { if (slow) stretched(it, 60.0, all = true, edges = true) else it }
            val inp = EnergyInputs(EnergyModel.priorFit(), 80.0, 2.0, 15.0, 10.0, 0.5, seasonalTemp = true)
            val c = NavEnergy.candidatesOf(reply("pullman_othello_fastest"), NavApi.PROFILE_FASTEST, inp) +
                NavEnergy.candidatesOf(reply("pullman_othello_eco"), NavApi.PROFILE_ECO, inp)
            val opts = NavEnergy.options(c, inp)
            assertTrue("${opts[0].minutes}", opts[0].kind == OptionKind.FASTEST && opts[0].minutes in 110.0..130.0)
            for (o in opts.drop(1)) assertTrue("${o.minutes}", o.minutes in opts[0].minutes..opts[0].minutes + 15)
        }
    }

    /** The driver's speed is measured against the cruise speeds the drag is planned at, so a better clock changes neither. */
    @Test fun theLiveEstimateCountsNothingTwice() {
        val now = NavEnergy.profileOf(res("pullman_othello_fastest"))!!
        val slow = NavEnergy.profileOf(stretched(res("pullman_othello_fastest"), 60.0, all = false, edges = true))!!
        for (i in 40 until 170) assertEquals("$i", now.cruiseKmh[i], slow.cruiseKmh[i], 0.6f)
        assertEquals(now.cruiseEtaAt(170.0) - now.cruiseEtaAt(40.0), slow.cruiseEtaAt(170.0) - slow.cruiseEtaAt(40.0), 30.0)
        // driven as planned, the correction learns nothing from the clock alone
        val cond = EnergyConditions.of(EnergyModel.priorFit(), 10.0)
        val live = LiveArrival(now, cond)
        var t = 0L; var km = 40.0; var last = Double.NaN
        while (km < 100) {
            val used = org.oceanlive.nova.nav.energy.TripEnergy.energyKwh(now, cond, 40.0, km)
            last = live.update(km, 90 - used / cond.usableKwh * 100, 10.0, 100.0, t)!!.factor
            km += now.cruiseKmh[now.indexAt(km)] / 3600.0 * 5; t += 5_000
        }
        assertEquals(1.0, last, 0.03)
    }

    // ---------------- Roads made for one rule each ----------------

    private val dLat = 0.2 / 111.195
    /** A road of [km] km that turns by [turn] degrees every 200 m, left and right in turn. */
    private fun line(km: Int, turn: Double = 0.0): List<LatLon> {
        var lat = 47.0; var lon = -117.0
        return List(km * 5 + 1) { k -> LatLon(lat, lon).also {
            val h = Math.toRadians(if (k % 2 == 0) turn / 2 else -turn / 2)
            lat += dLat * Math.cos(h); lon += dLat * Math.sin(h) / Math.cos(Math.toRadians(lat))
        } }
    }
    private fun road(km: Int, kmh: Double, limit: Any?, turn: Double = 0.0, profile: String = "fastest"): JSONObject {
        val pts = line(km, turn)
        return JSONObject().put("profile", profile).put("polyline", Polyline.encode(pts)).put("km", km.toDouble()).put("min", km / kmh * 60)
            .put("maneuvers", JSONArray().put(JSONObject().put("type", "start").put("shape_index", 0).put("km", km.toDouble()).put("min", km / kmh * 60))
                .put(JSONObject().put("type", "destination").put("shape_index", pts.size - 1).put("km", 0.0).put("min", 0.0)))
            .put("speed_limits", JSONArray().put(JSONObject().put("km_from_start", 0.0).put("kmh", limit ?: JSONObject.NULL)))
            .put("edge_speeds", JSONArray().put(JSONObject().put("km_from_start", 0.0).put("kmh", kmh)))
    }
    private fun kmh(o: JSONObject) = NavApi.parseRoute(o).let { it.totalKm / (it.totalMin / 60) }

    @Test fun normalRoadsHardlyChange() {
        for ((v, limit) in listOf(105.0 to 113, 96.0 to 105, 110.0 to 120, 82.0 to 89, 60.0 to 72, 30.0 to 50, 45.0 to 80)) {
            assertNull("$v in $limit", DriveTime.of(road(30, v, limit), line(30)))
            assertEquals(v, kmh(road(30, v, limit)), 1e-6)
        }
        for ((v, limit) in listOf(100.0 to 120, 105.0 to 120, 75.0 to 89, 85.0 to 100)) assertEquals("$v in $limit", 1.0, kmh(road(30, v, limit)) / v, 0.06)
        // no limit known, or none at all: nothing to go by
        assertEquals(60.0, kmh(road(30, 60.0, null)), 1e-6); assertEquals(100.0, kmh(road(30, 100.0, "none")), 1e-6)
        assertEquals(60.0, kmh(road(30, 60.0, 105).put("speed_limits", JSONObject.NULL)), 1e-6)
        // the length of a ramp
        assertEquals(50.0, kmh(road(1, 50.0, 105)), 1e-6)
    }

    @Test fun onlyAnOpenRoadIsQuicker() {
        assertEquals(105 * DriveTime.FLOOR_OF_LIMIT, kmh(road(30, 74.0, 105)), 0.5)
        // a pass with the same limit takes as long as the router says
        assertEquals(45.0, kmh(road(30, 45.0, 90, turn = 60.0)), 1e-6)
        // the eco route's own top speed holds
        assertEquals(105.0, kmh(road(30, 74.0, 129, profile = "eco")), 0.5)
        assertEquals(129 * DriveTime.FLOOR_OF_LIMIT, kmh(road(30, 74.0, 129)), 0.5)
    }

    /** The more a road turns, the less its limit says: 80, 100, 140 and 155 degrees per km, a slow router. */
    @Test fun aBendyRoadIsLiftedLess() {
        val v = listOf(6.0, 16.0, 20.0, 28.0, 31.0).map { kmh(road(30, 45.0, 97, turn = it)) }
        assertEquals("$v", v.sortedDescending(), v)
        assertEquals(97 * DriveTime.FLOOR_OF_LIMIT, v[0], 0.5)
        assertTrue("$v", v[1] in 60.0..75.0 && v[2] in 55.0..67.0 && v[3] in 45.0..52.0)
        assertEquals("no step at the line", 45.0, v[4], 1.0)
    }

    /** A slower router never gives a quicker road, nor does a little change of its speed move the time a lot. */
    @Test fun theTimeNeverFallsAsTheRouterGetsSlower() {
        for (profile in listOf("fastest", "eco")) for (limit in listOf(89, 105, 113, 129)) for (turn in listOf(0.0, 16.0, 24.0)) {
            var last = kmh(road(30, 20.0, limit, turn, profile))
            var r = 20.5
            while (r <= 125) {
                val now = kmh(road(30, r, limit, turn, profile))
                assertTrue("$profile, limit $limit, turn $turn: $last at ${r - 0.5}, $now at $r", now >= last - 1e-6 && now - last < 1.0)
                last = now; r += 0.5
            }
        }
    }

    /** Whether the router is too slow is judged by the posted limit, so Fastest and Eco are corrected at the same point. */
    @Test fun ecoIsCorrectedWhereFastestIs() {
        for ((r, limit) in listOf(88.0 to 113, 94.0 to 120)) {
            val fast = kmh(road(100, r, limit)); val eco = kmh(road(100, r, limit, profile = "eco"))
            assertTrue("$r in $limit: $fast, $eco", fast > r && eco > r && fast / eco < 1.02)
        }
    }

    @Test fun anAlternateOnTheSameRoadGetsTheSameTime() {
        val main = road(30, 74.0, 105)
        val alt = road(30, 74.0, 105).apply { remove("speed_limits"); remove("edge_speeds") }
        main.put("alternates", JSONArray().put(alt))
        val inp = EnergyInputs(EnergyModel.priorFit(), 80.0, 10.0, 15.0, 10.0, 0.5)
        val (a, b) = NavEnergy.candidatesOf(main, NavApi.PROFILE_FASTEST, inp).map { it.route.totalMin }
        assertEquals(a, b, 0.05); assertTrue(a < 30 / 74.0 * 60 - 4)
        // another road gets nothing from it
        val other = road(30, 74.0, null, turn = 20.0).apply { remove("speed_limits") }
        DriveTime.shareLimits(listOf(main, other)); assertNull(other.optJSONArray("speed_limits"))
    }

    /** The gateway's lookup was too slow for the route through the stops, or after a turn: the time stays as it was. */
    @Test fun aReplyWithoutLimitsIsTimedLikeTheRouteBefore() {
        for (n in names) {
            val before = NavApi.parseRoute(res(n))
            val none = res(n).put("speed_limits", JSONObject.NULL)
            assertTrue(NavApi.parseRoute(res(n).put("speed_limits", JSONObject.NULL)).totalMin > before.totalMin + 10)
            DriveTime.shareLimits(listOf(none), before)
            assertEquals(n, before.totalMin, NavApi.parseRoute(none).totalMin, 0.5)
            // some of them missing: only the gaps are filled
            val part = res(n)
            part.getJSONArray("speed_limits").let { a -> for (i in 0 until a.length()) if (i % 2 == 0) a.getJSONObject(i).put("kmh", JSONObject.NULL) }
            DriveTime.shareLimits(listOf(part), before)
            assertEquals(n, before.totalMin, NavApi.parseRoute(part).totalMin, 0.5)
        }
    }

    @Test fun aPhoneTripComparesEcoWithTheSameClock() {
        val eco = road(150, 70.0, 105, profile = "eco").apply { put("speed_limits", JSONObject.NULL) }
        assertTrue("alone it looks slow", NavApi.parseRoute(eco).totalMin > NavApi.parseRoute(road(150, 74.0, 105)).totalMin * 1.2)
        assertEquals(false, NavEnergy.ecoTooSlow(eco, road(150, 74.0, 105)))
        assertEquals("a real detour", true, NavEnergy.ecoTooSlow(road(200, 74.0, 105, profile = "eco"), road(150, 74.0, 105)))
        // every way a reply replaces a route borrows from it
        val nav = java.io.File("src/main/java/org/oceanlive/nova/nav")
        assertEquals(1, Regex("shareLimits\\(listOf\\(reply\\), o\\.route\\)").findAll(java.io.File(nav, "NavEnergy.kt").readText()).count())
        assertEquals(2, Regex("shareLimits\\(listOf\\(reply\\), (o|_ui\\.value)\\.route\\)").findAll(java.io.File(nav, "NavSession.kt").readText()).count())
    }
}
