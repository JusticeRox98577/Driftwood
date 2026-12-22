package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.SecretPrefsTest
import org.oceanlive.nova.car.CarKeys

class AbrpLinkTest {
    @Test fun buildsAbrpsRecord() {
        val r = AbrpLink.record(mapOf(CarKeys.SOC to 84.0, CarKeys.POWER_KW to -12.5, CarKeys.ODOMETER_KM to 21034.0,
            CarKeys.RANGE_KM to 300.0), speedKmh = 88.0, loc = null, nowMs = 1_796_600_000_000)!!
        assertEquals(1_796_600_000L, r.getLong("utc"))
        assertEquals(84.0, r.getDouble("soc"), 0.0)
        assertEquals(12.5, r.getDouble("power"), 0.0)          // driving: ABRP's power is positive when used
        assertEquals(0, r.getInt("is_charging"))
        assertEquals(300.0, r.getDouble("est_battery_range"), 0.0)
        val charging = AbrpLink.record(mapOf(CarKeys.SOC to 50.0, CarKeys.POWER_KW to 11.0), 0.0, null, 0)!!
        assertEquals(1, charging.getInt("is_charging"))
        assertEquals(-11.0, charging.getDouble("power"), 0.0)
        val estimate = AbrpLink.record(mapOf(CarKeys.SOC to 50.0, CarKeys.RANGE_KM to 80.0, CarKeys.RANGE_ESTIMATED to 1.0), null, null, 0)!!
        assertEquals(false, estimate.has("est_battery_range"))   // only the car's own range is sent
        assertNull(AbrpLink.record(emptyMap(), 10.0, null, 0))
        assertFalse(r.has("lat") || r.has("lon"))                          // no position without the owner's switch
    }

    /** The location runs at its fast rate only while the position is sent. */
    @Test fun withoutThePositionTheLocationMayRest() {
        val c = java.io.File("src/main/java/org/oceanlive/nova/icc/AbrpLink.kt").readText()
        assertEquals(1, Regex("""LiveMap\.hold\(""").findAll(c).count())
        assertTrue("hold(position(app) && token.isNotEmpty() && key.isNotEmpty())" in c && "finally { hold(false) }" in c)
    }

    @Test fun thePositionStaysOnForWhoAlreadyUsedTheLinkAndStartsOffForOthers() {
        val inUse = SecretPrefsTest.Fake("abrpOn" to true)
        assertTrue(AbrpLink.position(inUse, "token"))
        inUse.edit().putBoolean("abrpOn", false).apply()
        assertTrue(AbrpLink.position(inUse, ""))                             // settled once: switching the link off changes nothing
        for (new in listOf(SecretPrefsTest.Fake(), SecretPrefsTest.Fake("abrpOn" to false))) {
            assertFalse(AbrpLink.position(new, ""))
            new.edit().putBoolean("abrpOn", true).apply()
            assertFalse(AbrpLink.position(new, "token"))                     // set up after this switch came: off until asked for
        }
        assertFalse(AbrpLink.position(SecretPrefsTest.Fake("abrpOn" to true), ""))   // switched on, never had a token: nothing was sent
        assertFalse(AbrpLink.position(SecretPrefsTest.Fake("abrpOn" to true, "abrpPosition" to false), "token"))
    }

    @Test fun theBodyCarriesTheTokenAndTheRecordFormEncoded() {
        val b = AbrpLink.body("a b&c", org.json.JSONObject().put("soc", 50))
        assertEquals("token=a+b%26c&tlm=%7B%22soc%22%3A50%7D", b)
    }

    @Test fun onlyAStatusOfOkIsSuccess() {
        assertNull(AbrpLink.refused(200, "{\"status\":\"ok\",\"result\":null}"))
        assertNull(AbrpLink.refused(200, "{\"status\": \"OK\"}"))
        assertEquals("ABRP answered 200 Token invalid", AbrpLink.refused(200, "{\"status\":\"error\",\"error\":\"Token invalid\"}"))
        assertEquals("ABRP answered 200 token not ok", AbrpLink.refused(200, "{\"status\":\"token not ok\"}"))
        assertEquals("ABRP answered 200 <html>lookup failed", AbrpLink.refused(200, "<html>lookup failed"))
        assertEquals("ABRP answered 401 {}", AbrpLink.refused(401, "{}"))
        assertEquals("ABRP answered 500", AbrpLink.refused(500, ""))
        assertEquals("ABRP answered 403 ok", AbrpLink.refused(403, "{\"status\":\"ok\"}"))
    }
}
