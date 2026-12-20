package org.oceanlive.nova.nav

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.oceanlive.nova.nav.guide.Guidance
import org.oceanlive.nova.nav.guide.NavFormat
import org.oceanlive.nova.nav.guide.TestRoutes
import org.oceanlive.nova.route.EnergyModel

/** A realistic 100 km motorway reply (Valhalla: 3700 s): every time Nova shows must be that, not a multiple. */
class RouteTimeTest {
    private fun reply(): JSONObject {
        // 100 km north in 10 maneuvers of 10 km, 370 s each (97 km/h); points every 200 m
        val (lat, lon, c) = TestRoutes.shape(List(10) { Triple(1.0, 0.0, 10_000.0) }, stepM = 200.0)
        val ms = JSONArray()
        for (k in 0 until 10) ms.put(TestRoutes.maneuver(if (k == 0) "start" else "continue", c[k], 10.0, 370.0 / 60, "go").put("km_from_start", k * 10.0))
        ms.put(TestRoutes.maneuver("destination", c[10], 0.0, 0.0, "arrive").put("km_from_start", 100.0))
        return JSONObject().put("units", "km").put("km", 100.0).put("distance", 100.0).put("min", 61.7)
            .put("polyline", TestRoutes.encode(lat, lon)).put("maneuvers", ms)
            .put("legs", JSONArray().put(JSONObject().put("km", 100.0).put("min", 61.7)))
            .put("edge_speeds", JSONArray().put(JSONObject().put("km_from_start", 0).put("kmh", 100)))
            .put("speed_limits", JSONArray().put(JSONObject().put("km_from_start", 0).put("kmh", 110)))
            .put("speed_limits_partial", false).put("elevation", JSONObject.NULL).put("alternates", JSONArray())
            .put("attribution", "© OpenStreetMap contributors")
    }

    @Test fun shownTimesMatchTheRouter() {
        val o = reply()
        val r = NavApi.parseRoute(o)
        assertEquals(61.7, r.totalMin, 1e-9)
        val g = Guidance(r, 0).update(TestRoutes.fix(0.0, 0.0, 0.0, speed = 27.0, bearing = 0.0))
        assertEquals(3700.0, g.remainingS, 30.0)
        assertEquals("1 h 02", NavFormat.duration(g.remainingS))
        val p = NavEnergy.profileOf(o)!!
        assertEquals(3700.0, p.totalS, 60.0)
        val inp = EnergyInputs(EnergyModel.priorFit(), 80.0, null, 15.0, 10.0, 1.0)
        val c = NavEnergy.candidatesOf(o, NavApi.PROFILE_FASTEST, inp)
        val opt = RouteOption(OptionKind.FASTEST, c[0].route, c[0].profile, NavApi.PROFILE_FASTEST)
        assertEquals(61.7, opt.minutes, 1e-9)
    }
}
