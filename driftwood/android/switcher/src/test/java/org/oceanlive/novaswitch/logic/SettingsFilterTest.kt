package org.oceanlive.novaswitch.logic

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsFilterTest {
    private fun doc(prefs: JSONObject) = JSONObject().put("v", 1).put("prefs", prefs).toString()
    private fun prefsOf(raw: String) = SettingsFilter.filter(raw)!!.getJSONObject("prefs")

    @Test fun keepsAllowedSettings() {
        val fav = JSONArray().put(JSONObject().put("name", "Home").put("lat", 51.5).put("lon", -0.1)).toString()
        val p = prefsOf(doc(JSONObject()
            .put("nova", JSONObject().put("theme", "ocean").put("units", "km").put("dockLift", 44).put("novaAtStart", true)
                .put("dockHidden", JSONArray().put("apps").put("media")))
            .put("nova_route", JSONObject().put("favourites", fav).put("z", 0.5).put("reserve", 15))
            .put("voice", JSONObject().put("hey_nova", false))))
        assertEquals("ocean", p.getJSONObject("nova").getString("theme"))
        assertEquals("km", p.getJSONObject("nova").getString("units"))
        assertEquals(44, p.getJSONObject("nova").getInt("dockLift"))
        assertEquals(true, p.getJSONObject("nova").getBoolean("novaAtStart"))
        assertEquals(2, p.getJSONObject("nova").getJSONArray("dockHidden").length())
        assertEquals(fav, p.getJSONObject("nova_route").getString("favourites"))
        assertEquals(0.5, p.getJSONObject("nova_route").getDouble("z"), 1e-9)
        assertEquals(false, p.getJSONObject("voice").getBoolean("hey_nova"))
    }

    @Test fun dropsSecretsAndUnknownKeys() {
        val p = prefsOf(doc(JSONObject()
            .put("chargers", JSONObject().put("ocm_key", "secret"))
            .put("copilot", JSONObject().put("token", "secret"))
            .put("nova", JSONObject().put("installId", "x").put("devMode", true).put("theme", "ocean").put("abrpKey", "k")
                .put("channel", "app-icc").put("novaUpdatingTo", 5))
            .put("grants", JSONObject().put("anything", true))
            .put("update_bridge", JSONObject().put("x", 1))))
        assertEquals(setOf("nova"), p.keys().asSequence().toSet())
        assertEquals(setOf("theme"), p.getJSONObject("nova").keys().asSequence().toSet())
    }

    @Test fun dropsWrongTypesAndValues() {
        val p = prefsOf(doc(JSONObject()
            .put("nova", JSONObject().put("theme", 5).put("units", "furlongs").put("dockLift", "44").put("novaAtStart", "true")
                .put("dockHidden", JSONArray().put(1)).put("clusterDisplay", 2.5))
            .put("nova_route", JSONObject().put("reserve", 99).put("stopMin", 1).put("z", Double.MAX_VALUE).put("favourites", "not json")
                .put("recents", JSONObject().put("a", 1)))
            .put("dashcam", JSONObject().put("storage", "CLOUD"))))
        assertEquals(0, p.length())
    }

    @Test fun acceptsJsonListAsArrayAndNormalisesToString() {
        val p = prefsOf(doc(JSONObject().put("nova_route", JSONObject().put("recents", JSONArray().put(JSONObject().put("n", "x"))))))
        assertTrue(p.getJSONObject("nova_route").get("recents") is String)
    }

    @Test fun dropsControlCharactersAndOverlongStrings() {
        val p = prefsOf(doc(JSONObject().put("nova", JSONObject().put("theme", "a\u0000b").put("mediaSource", "x".repeat(41)))))
        assertEquals(0, p.length())
    }

    @Test fun refusesNonDocuments() {
        assertNull(SettingsFilter.filter("not json"))
        assertNull(SettingsFilter.filter("[]"))
        assertNull(SettingsFilter.filter(JSONObject().put("v", 2).put("prefs", JSONObject()).toString()))
        assertNull(SettingsFilter.filter(JSONObject().put("v", 1).toString()))
        assertNull(SettingsFilter.filter(doc(JSONObject().put("nova", JSONObject().put("theme", "x".repeat(SettingsFilter.MAX_BYTES))))))
    }

    @Test fun intsMustBeWhole() {
        val a = SettingsFilter.allowed("nova_route", "reserve")!!
        assertEquals(15, SettingsFilter.clean(a, 15))
        assertEquals(15, SettingsFilter.clean(a, 15.0))
        assertNull(SettingsFilter.clean(a, 15.5))
        assertNull(SettingsFilter.clean(a, Double.NaN))
    }

    @Test fun noSecretsInTheAllowList() {
        // split camelCase / snake_case keys into words: "climateStrip" must not trip over "test"
        val banned = setOf("key", "token", "secret", "code", "email", "id", "password", "channel", "etag", "dev", "test", "diag")
        for (a in SettingsFilter.ALLOWED) {
            val words = a.key.split(Regex("(?<=[a-z0-9])(?=[A-Z])|_")).map { it.lowercase() }
            for (w in words) assertFalse("${a.file}/${a.key}", w in banned)
        }
        val files = SettingsFilter.ALLOWED.map { it.file }.toSet()
        assertFalse(files.any { it in setOf("chargers", "copilot", "grants", "autoSetup", "perf", "update_bridge", "reverse_bridge", "stream_test", "drive_log", "bb_tripkeep") })
    }

    @Test fun expiry() {
        val now = 1_800_000_000_000
        assertFalse(SettingsFilter.expired(now - 1000, now))
        assertFalse(SettingsFilter.expired(now - SettingsFilter.MAX_AGE_MS, now))
        assertTrue(SettingsFilter.expired(now - SettingsFilter.MAX_AGE_MS - 1, now))
        assertTrue(SettingsFilter.expired(0, now))
        assertTrue(SettingsFilter.expired(now + 3_600_000, now))   // clock went back a lot: don't trust it
    }

    @Test fun placeListsHoldOnlyObjects() {
        val ok = JSONArray().put(JSONObject().put("name", "Work")).toString()
        val p = prefsOf(doc(JSONObject().put("nova_route", JSONObject()
            .put("favourites", ok)
            .put("recents", JSONArray().put("just a string").put(JSONObject()).toString()))))
        assertEquals(ok, p.getJSONObject("nova_route").getString("favourites"))
        assertFalse(p.getJSONObject("nova_route").has("recents"))
        val many = JSONArray().also { a -> repeat(33) { a.put(JSONObject().put("n", it)) } }.toString()
        assertFalse(prefsOf(doc(JSONObject().put("nova_route", JSONObject().put("favourites", many)))).has("nova_route"))
    }
}
