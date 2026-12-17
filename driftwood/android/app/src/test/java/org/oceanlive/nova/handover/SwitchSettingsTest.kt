package org.oceanlive.nova.handover

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SwitchSettingsTest {
    private val places = """[{"name":"Home","lat":52.37,"lon":4.89,"kind":"FAVOURITE"},{"name":"Work","lat":52.1,"lon":5.1,"kind":"FAVOURITE","detail":"Utrecht"}]"""

    /** What a test Nova's prefs hold: allow-listed settings and the kind of thing that must never leave the car. */
    private val prefs: Map<String, Map<String, Any>> = mapOf(
        "nova" to mapOf(
            "theme" to "ocean", "units" to "km", "dockLift" to 120, "dockHidden" to setOf("WATCH", "STORE"),
            "clusterOn" to true, "novaHome" to false, "clusterLightsOff" to setOf("fog"),
            // never carried
            "installId" to "abc-123", "channel" to "beta", "devMode" to true, "autoUpdate" to false, "bootId" to "b1",
        ),
        "nova_route" to mapOf("favourites" to places, "reserve" to 20, "z" to 0.75f, "urlValhalla" to "https://evil.example"),
        "voice" to mapOf("hey_nova" to true, "natural_voice_name" to "Aria"),
        "chargers" to mapOf("ocm_key" to "SECRET-OCM"),
        "copilot" to mapOf("token" to "SECRET-TOKEN", "email" to "someone@example.com"),
        "dashcam" to mapOf("storage" to "INTERNAL", "loopGb" to 8),
    )

    private fun export() = SwitchSettings.export { f, k -> prefs[f]?.get(k) }

    @Test fun exportKeepsOnlyTheAllowList() {
        val doc = export()
        assertEquals(1, doc.getInt("v"))
        val p = doc.getJSONObject("prefs")
        assertEquals(setOf("nova", "nova_route", "voice", "dashcam"), p.keys().asSequence().toSet())
        val nova = p.getJSONObject("nova")
        assertEquals(setOf("theme", "units", "dockLift", "dockHidden", "clusterOn", "novaHome", "clusterLightsOff"), nova.keys().asSequence().toSet())
        assertEquals("ocean", nova.getString("theme"))
        assertEquals(120, nova.getInt("dockLift"))
        assertEquals(listOf("STORE", "WATCH"), nova.getJSONArray("dockHidden").let { a -> (0 until a.length()).map { a.getString(it) } })
        val route = p.getJSONObject("nova_route")
        assertEquals(setOf("favourites", "reserve", "z"), route.keys().asSequence().toSet())
        assertEquals(0.75, route.getDouble("z"), 1e-6)
        val text = doc.toString()
        for (secret in listOf("SECRET", "installId", "abc-123", "someone@example.com", "evil.example", "devMode", "bootId", "channel", "autoUpdate"))
            assertFalse(secret, text.contains(secret))
    }

    @Test fun exportDropsValuesThatDontFit() {
        val bad = mapOf("nova" to mapOf("units" to "furlongs", "dockLift" to 9999, "theme" to "x".repeat(41), "clusterOn" to "yes"),
            "nova_route" to mapOf("favourites" to "not json", "reserve" to 51))
        val doc = SwitchSettings.export { f, k -> bad[f]?.get(k) }
        assertEquals(0, doc.getJSONObject("prefs").length())
    }

    @Test fun exportReadsBackOnImport() {
        val changes = SwitchSettings.forImport(export().toString()) { it }.associate { (a, v) -> "${a.file}/${a.key}" to v }
        assertEquals("ocean", changes["nova/theme"])
        assertEquals(120, changes["nova/dockLift"])
        assertEquals(setOf("WATCH", "STORE"), changes["nova/dockHidden"])
        assertEquals(0.75f, changes["nova_route/z"])
        assertEquals(false, changes["nova/novaHome"])
        assertEquals("INTERNAL", changes["dashcam/storage"])
        assertEquals(2, JSONArray(changes["nova_route/favourites"] as String).length())
    }

    @Test fun importTakesOnlyAllowListedKeysWithTheRightType() {
        val doc = JSONObject().put("v", 1).put("prefs", JSONObject()
            .put("nova", JSONObject().put("theme", "dusk").put("installId", "x").put("units", 5).put("clusterDisplay", 2.5)
                .put("clusterOn", "true").put("dockLift", 40L))
            .put("copilot", JSONObject().put("token", "t"))
            .put("nova_route", JSONObject().put("z", 3.0).put("reserve", 10)))
        val m = SwitchSettings.forImport(doc.toString()) { it }.associate { (a, v) -> "${a.file}/${a.key}" to v }
        assertEquals(mapOf("nova/theme" to "dusk", "nova/dockLift" to 40, "nova_route/reserve" to 10), m)
    }

    @Test fun importRefusesWhatIsntASettingsDocument() {
        assertTrue(SwitchSettings.forImport("nope") { it }.isEmpty())
        assertTrue(SwitchSettings.forImport("""{"v":2,"prefs":{"nova":{"theme":"a"}}}""") { it }.isEmpty())
        assertTrue(SwitchSettings.forImport("""{"v":1}""") { it }.isEmpty())
        assertTrue(SwitchSettings.forImport("x".repeat(SwitchSettings.MAX_BYTES + 1)) { it }.isEmpty())
    }

    @Test fun clusterLightsGoThroughTheSanitizer() {
        val doc = """{"v":1,"prefs":{"nova":{"clusterLightsOff":["fog","seatbelt"]}}}"""
        val m = SwitchSettings.forImport(doc) { s -> s.filter { it == "fog" }.toSet() }
        assertEquals(setOf("fog"), m.single().second)
    }

    @Test fun placesAreCheckedFieldByField() {
        val raw = JSONArray()
            .put(JSONObject().put("name", "Home").put("lat", 52.0).put("lon", 4.0).put("kind", "FAVOURITE").put("extra", "dropped"))
            .put(JSONObject().put("name", "No position"))
            .put(JSONObject().put("name", "Off the globe").put("lat", 91.0).put("lon", 4.0))
            .put(JSONObject().put("name", "").put("lat", 1.0).put("lon", 1.0))
            .put(JSONObject().put("name", "Bad\u0000name").put("lat", 1.0).put("lon", 1.0))
            .put(JSONObject().put("name", 7).put("lat", 1.0).put("lon", 1.0))
            .put(JSONObject().put("name", "Odd kind").put("lat", 1.0).put("lon", 2.0).put("kind", "EVIL").put("detail", 5))
            .toString()
        val out = JSONArray(SwitchSettings.places(raw, 8)!!)
        assertEquals(2, out.length())
        assertEquals(setOf("name", "lat", "lon", "kind"), out.getJSONObject(0).keys().asSequence().toSet())
        assertEquals("FAVOURITE", out.getJSONObject(1).getString("kind"))
        assertFalse(out.getJSONObject(1).has("detail"))
        assertNull(SwitchSettings.places("[]", 8))
        assertNull(SwitchSettings.places("{}", 8))
        val many = JSONArray().apply { repeat(20) { put(JSONObject().put("name", "P$it").put("lat", 1.0).put("lon", it.toDouble())) } }
        assertEquals(8, JSONArray(SwitchSettings.places(many.toString(), 8)!!).length())
    }

    @Test fun recentsKeepTwelveFavouritesEight() {
        val many = JSONArray().apply { repeat(20) { put(JSONObject().put("name", "P$it").put("lat", 1.0).put("lon", it.toDouble())) } }.toString()
        val doc = JSONObject().put("v", 1).put("prefs", JSONObject().put("nova_route", JSONObject().put("favourites", many).put("recents", many)))
        val m = SwitchSettings.forImport(doc.toString()) { it }.associate { (a, v) -> a.key to JSONArray(v as String).length() }
        assertEquals(mapOf("favourites" to 8, "recents" to 12), m)
    }

    /** Test Nova and Nova Switch must agree on the allow-list: this is the same list as the switcher's SettingsFilter.ALLOWED. */
    @Test fun sameAllowListAsNovaSwitch() {
        val src = listOf(File("../switcher/src/main/java/org/oceanlive/novaswitch/logic/SettingsFilter.kt"),
            File("android/switcher/src/main/java/org/oceanlive/novaswitch/logic/SettingsFilter.kt")).first { it.exists() }.readText()
        val theirs = Regex("""^\s*Allowed\((.*)\),\s*$""", RegexOption.MULTILINE).findAll(src).map { it.groupValues[1].replace("Kind.", "K.") }.toList()
        val ours = Regex("""^\s*SwitchAllowed\((.*)\),\s*$""", RegexOption.MULTILINE)
            .findAll(File(listOf("src/main/java/org/oceanlive/nova/handover/SwitchSettings.kt", "android/app/src/main/java/org/oceanlive/nova/handover/SwitchSettings.kt")
                .first { File(it).exists() }).readText())
            .map { it.groupValues[1].replace("SwitchKind.", "K.") }.toList()
        assertEquals(33, theirs.size)
        assertEquals(theirs, ours)
        assertEquals(ours.size, SwitchSettings.ALLOWED.size)
    }
}
