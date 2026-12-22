package org.oceanlive.nova.nav.phone

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The car reads a trip from the phone with the server's rules (hardware/src/trip.ts validateTrip), applied again. */
class PhoneTripTest {
    private val id = "AbCdEfGhIjKlMnOpQrStUv"

    private fun stop(name: String, lat: Double, lon: Double) = JSONObject().put("name", name).put("lat", lat).put("lon", lon)
        .put("charger_id", "node/123").put("kw", 150).put("km_from_start", 84.2).put("est_arrive_pct", 22).put("est_charge_to_pct", 64)

    /** A reply as GET /api/maps/trip/latest sends it. */
    private fun reply(edit: (JSONObject) -> Unit = {}): String {
        val t = JSONObject().put("v", 1).put("name", "Pullman to Othello")
            .put("origin", JSONObject().put("name", "Pullman").put("lat", 46.73).put("lon", -117.18))
            .put("destination", JSONObject().put("name", "Othello").put("lat", 46.83).put("lon", -119.17))
            .put("profile", "eco")
            .put("stops", JSONArray().put(stop("Ritzville chargers", 47.12, -118.38)))
            .put("start_soc_pct", 80).put("reserve_pct", 15)
            .put("planned", JSONObject().put("km", 177.4).put("min", 144))
        edit(t)
        return JSONObject().put("trip", JSONObject().put("id", id).put("version", 3).put("status", "ready")
            .put("taken_by", JSONObject.NULL).put("created", 1).put("updated", 2).put("trip", t)).toString()
    }

    @Test fun readsTheServerReply() {
        val t = PhoneTrip.parse(reply())!!
        assertEquals("$id.3", t.etag)
        assertEquals("ready", t.status)
        assertEquals("Pullman to Othello", t.name)
        assertEquals("Othello", t.destination.name)
        assertEquals(-119.17, t.destination.lon, 1e-9)
        assertEquals("Pullman", t.origin!!.name)
        assertTrue(t.eco)
        assertEquals(1, t.stops.size)
        val s = t.stops[0]
        assertEquals("node/123", s.chargerId); assertEquals(150.0, s.kw!!, 1e-9); assertEquals(64.0, s.estChargeToPct!!, 1e-9)
        assertEquals(177.4, t.plannedKm!!, 1e-9); assertEquals(144.0, t.plannedMin!!, 1e-9)
        assertEquals(15.0, t.reservePct!!, 1e-9)
    }

    @Test fun optionalPartsMayBeMissing() {
        val t = PhoneTrip.parse(reply { it.remove("origin"); it.remove("profile"); it.remove("stops"); it.put("planned", JSONObject.NULL); it.remove("name") })!!
        assertNull(t.origin); assertFalse(t.eco); assertTrue(t.stops.isEmpty()); assertNull(t.plannedKm)
        assertEquals("Othello", t.name)                                       // the destination's name
    }

    @Test fun refusesWhatTheServerWouldRefuse() {
        assertNull(PhoneTrip.parse(reply { it.getJSONObject("destination").put("lat", 91) }))
        assertNull(PhoneTrip.parse(reply { it.remove("destination") }))
        assertNull(PhoneTrip.parse(reply { it.put("profile", "scenic") }))
        assertNull(PhoneTrip.parse(reply { t -> t.put("stops", JSONArray().also { a -> repeat(6) { a.put(stop("S$it", 47.0, -118.0)) } }) }))
        assertNull(PhoneTrip.parse(reply { it.getJSONArray("stops").getJSONObject(0).put("charger_id", "osm:node/1") }))
        assertNull(PhoneTrip.parse(reply { it.getJSONArray("stops").getJSONObject(0).put("kw", "fast") }))
        assertNull(PhoneTrip.parse(reply { it.getJSONArray("stops").getJSONObject(0).put("est_charge_to_pct", 101) }))
        assertNull(PhoneTrip.parse(reply { it.put("v", 2) }))
        assertNull(PhoneTrip.parse("not json"))
        assertNull(PhoneTrip.parse(null))
        assertNull(PhoneTrip.parse(JSONObject().put("trip", JSONObject().put("id", "short").put("version", 1)).toString()))
    }

    @Test fun ocmAndOsmChargerIdsAreFine() {
        for (cid in listOf("way/9", "relation/12", "ocm/456")) {
            assertNotNull(cid, PhoneTrip.parse(reply { it.getJSONArray("stops").getJSONObject(0).put("charger_id", cid) }))
        }
        assertNotNull(PhoneTrip.parse(reply { it.getJSONArray("stops").getJSONObject(0).put("charger_id", JSONObject.NULL) }))
    }

    @Test fun namesArePlainText() {
        val t = PhoneTrip.parse(reply { it.getJSONObject("destination").put("name", "  Oth\u202Eello\u0007 ") ; it.put("name", "x".repeat(300)) })!!
        assertEquals("Othello", t.destination.name)
        assertEquals(PhoneTrip.MAX_NAME, t.name.length)
        assertEquals("Stop 1", PhoneTrip.cleanName("\u0000 ", "Stop 1"))
    }

    @Test fun whoTookIt() {
        assertNull(PhoneTrip.takenBy(null))
        assertNull(PhoneTrip.takenBy("not json"))
        assertNull(PhoneTrip.takenBy("""{"trip":{"id":"x","taken_by":null}}"""))
        assertNull(PhoneTrip.takenBy(reply()))
        assertEquals("car", PhoneTrip.takenBy("""{"trip":{"id":"x","taken_by":"car"}}"""))
    }

    /** Reports to the server: each one waits for the whole one before it, in the order they were given. */
    @Test fun reportsGoOutOneAtATimeInOrder() = kotlinx.coroutines.runBlocking {
        val log = java.util.Collections.synchronizedList(ArrayList<String>())
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        val queue = PhoneTripPoll.OneByOne(scope)
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        for (i in 1..5) queue.launch {
            log += "start $i"
            kotlinx.coroutines.delay(20L * (6 - i))      // the earlier ones take longer
            log += "end $i"
            if (i == 5) done.complete(Unit)
        }
        kotlinx.coroutines.withTimeout(10_000) { done.await() }
        assertEquals((1..5).flatMap { listOf("start $it", "end $it") }, log.toList())
    }
}
