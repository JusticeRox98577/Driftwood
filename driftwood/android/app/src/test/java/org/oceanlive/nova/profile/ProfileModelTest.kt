package org.oceanlive.nova.profile

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SharedPreferences stand-in: file -> key -> value. */
class MapKv : Kv {
    val files = HashMap<String, HashMap<String, Any>>()
    fun set(file: String, key: String, v: Any) { files.getOrPut(file) { HashMap() }[key] = v }
    override fun get(file: String, key: String, type: KvType): Any? = files[file]?.get(key)
    override fun put(changes: List<Pair<Tracked, Any?>>) {
        for ((t, v) in changes) if (v == null) files[t.file]?.remove(t.key) else set(t.file, t.key, v)
    }
}

private fun place(name: String, lat: Double, lon: Double) = JSONObject().put("name", name).put("lat", lat).put("lon", lon).put("kind", "FAVOURITE")
private fun places(vararg p: JSONObject) = JSONArray(p.toList()).toString()

class ProfileCodecTest {
    private fun carSettings() = MapKv().apply {
        set("nova", "theme", "Aurora")
        set("nova", "dockHidden", setOf("WATCH", "STORE"))
        set("nova", "dockLift", 60)
        set("back_button", "floatAnchor", "LEFT:2")
        set("nav_map_theme", "mode", "NIGHT")
        set("nova", "units", "km")
        set("nova_route", "favourites", places(place("Home", 37.81, -122.48), place("Work", 37.8, -122.41)))
        set("nova_route", "recents", places(place("Shop", 37.77, -122.42)))
        set("nova_route", "reserve", 20)
        set("nova_route", "stopMin", 12)
        set("nova_route", "minKw", 150)
        set("nova_route", "z", 0.7f)
        set("nova", "mediaSource", "BLUETOOTH")
        // not part of a profile: voice, copilot and car settings
        set("nova", "devMode", true)
        set("copilot", "token", "secret")
        set("voice", "pause_media", false)
    }

    @Test fun readTakesOnlyProfileSettings() {
        val d = ProfileCodec.read(carSettings())
        assertEquals("Aurora", d.section("look").getString("theme"))
        assertEquals(JSONArray(listOf("STORE", "WATCH")).toString(), d.section("look").getJSONArray("dockHidden").toString())
        assertEquals("NIGHT", d.section("look").getString("mapMode"))
        assertEquals(2, d.section("places").getJSONArray("favourites").length())
        assertEquals(150, d.section("routes").getInt("minKw"))
        assertEquals("BLUETOOTH", d.section("media").getString("mediaSource"))
        val all = d.toJson().toString()
        assertFalse(all.contains("devMode")); assertFalse(all.contains("secret")); assertFalse(all.contains("pause_media"))
    }

    @Test fun applyThenReadIsTheSame() {
        val d = ProfileCodec.read(carSettings())
        val other = MapKv().apply { set("nova", "theme", "Ember"); set("nova", "devMode", true); set("copilot", "token", "secret") }
        ProfileCodec.apply(d, other)
        assertTrue(ProfileCodec.read(other).sameAs(d))
        assertEquals(0.7f, other.get("nova_route", "z", KvType.FLOAT) as Float, 0f)
        assertEquals(setOf("WATCH", "STORE"), other.get("nova", "dockHidden", KvType.STRING_SET))
        // what isn't the profile's stays as it was
        assertEquals(true, other.get("nova", "devMode", KvType.BOOL))
        assertEquals("secret", other.get("copilot", "token", KvType.STRING))
    }

    @Test fun applyRemovesWhatTheProfileDoesntHave() {
        val kv = carSettings()
        ProfileCodec.apply(ProfileData(mapOf("look" to JSONObject().put("theme", "Forest"))), kv)
        assertEquals("Forest", kv.get("nova", "theme", KvType.STRING))
        assertNull(kv.get("nova", "units", KvType.STRING))        // back to the default
        assertNull(kv.get("nova_route", "favourites", KvType.JSON_LIST))
        assertNull(kv.get("nova", "mediaSource", KvType.STRING))
        assertEquals(true, kv.get("nova", "devMode", KvType.BOOL))
    }

    @Test fun captureStampsOnlyChangedSections() {
        val kv = carSettings()
        val first = ProfileMigration.first("abcdef12", kv, null, 1_000).data
        assertNull(ProfileCodec.capture(first, kv, 2_000))      // nothing changed
        kv.set("nova", "units", "mi")
        val d = ProfileCodec.capture(first, kv, 3_000)!!
        assertEquals(3_000, d.updated("look"))
        assertEquals(1_000, d.updated("routes"))
        assertEquals(1_000, d.updated("places"))
        assertEquals("mi", d.section("look").getString("units"))
    }

    @Test fun captureRemembersRemovedFavourites() {
        val kv = carSettings()
        val first = ProfileMigration.first("abcdef12", kv, null, 1_000).data
        kv.set("nova_route", "favourites", places(place("Home", 37.81, -122.48)))
        val d = ProfileCodec.capture(first, kv, 2_000)!!
        assertEquals(listOf("37.800,-122.410"), Places.strings(d.section("places").getJSONArray(ProfileSections.REMOVED)))
        // added again: no longer removed
        kv.set("nova_route", "favourites", places(place("Home", 37.81, -122.48), place("Work", 37.8, -122.41)))
        val e = ProfileCodec.capture(d, kv, 3_000)!!
        assertFalse(e.section("places").has(ProfileSections.REMOVED))
    }
}

class ProfileMergeTest {
    private fun data(vararg s: Pair<String, JSONObject>) = ProfileData(mapOf(*s))
    private fun look(theme: String, t: Long) = JSONObject().put("theme", theme).put("_updated", t)

    @Test fun newerSectionWins() {
        val local = data("look" to look("Aurora", 200), "routes" to JSONObject().put("reserve", 10).put("_updated", 100))
        val remote = data("look" to look("Ember", 100), "routes" to JSONObject().put("reserve", 25).put("_updated", 300))
        val m = ProfileMerge.merge(local, remote)
        assertEquals("Aurora", m.section("look").getString("theme"))
        assertEquals(25, m.section("routes").getInt("reserve"))
    }

    @Test fun tieKeepsTheAccountsCopyAndMissingSectionsComeFromTheOther() {
        val m = ProfileMerge.merge(data("look" to look("Aurora", 100)), data("look" to look("Ember", 100), "media" to JSONObject().put("mediaSource", "APPS")))
        assertEquals("Ember", m.section("look").getString("theme"))
        assertEquals("APPS", m.section("media").getString("mediaSource"))
    }

    @Test fun placesAreMergedByPosition() {
        val local = JSONObject().put("favourites", JSONArray(listOf(place("Home", 1.0, 1.0), place("Gym", 2.0, 2.0))))
            .put("recents", JSONArray(listOf(place("A", 5.0, 5.0)))).put("_updated", 200)
        val remote = JSONObject().put("favourites", JSONArray(listOf(place("Home (old name)", 1.0002, 1.0001), place("Work", 3.0, 3.0))))
            .put("recents", JSONArray(listOf(place("B", 6.0, 6.0), place("A", 5.0, 5.0)))).put("_updated", 100)
        val m = ProfileMerge.places(local, remote)
        assertEquals(listOf("Home", "Gym", "Work"), Places.list(m.getJSONArray("favourites")).map { it.getString("name") })
        assertEquals(listOf("A"), Places.list(m.getJSONArray("recents")).map { it.getString("name") })
        assertEquals(200, m.getLong("_updated"))
        // linking a profile: nothing made on this car, or kept on the account, is lost
        val linked = ProfileMerge.adoptAccount(data("places" to local), data("places" to remote)).section("places")
        assertEquals(listOf("A", "B"), Places.list(linked.getJSONArray("recents")).map { it.getString("name") })
    }

    @Test fun clearedRecentsStayCleared() {
        val cleared = JSONObject().put("recents", JSONArray()).put("_updated", 300)
        val account = JSONObject().put("recents", JSONArray(listOf(place("Clinic", 6.0, 6.0)))).put("_updated", 200)
        for (m in listOf(ProfileMerge.places(cleared, account), ProfileMerge.places(account, cleared)))
            assertEquals(0, m.getJSONArray("recents").length())
        // a newer copy that never had the list says nothing about it
        assertEquals(1, ProfileMerge.places(JSONObject().put("_updated", 300), account).getJSONArray("recents").length())
    }

    @Test fun removedFavouriteDoesntComeBack() {
        // this car removed Work (newer); the account still has it
        val local = JSONObject().put("favourites", JSONArray(listOf(place("Home", 1.0, 1.0))))
            .put(ProfileSections.REMOVED, JSONArray(listOf("3.000,3.000"))).put("_updated", 200)
        val remote = JSONObject().put("favourites", JSONArray(listOf(place("Home", 1.0, 1.0), place("Work", 3.0, 3.0)))).put("_updated", 100)
        val m = ProfileMerge.places(local, remote)
        assertEquals(listOf("Home"), Places.list(m.getJSONArray("favourites")).map { it.getString("name") })
        // and the other way round: the account's removal is honoured when this car's list is newer
        val m2 = ProfileMerge.places(remote.put("_updated", 300).put("favourites", JSONArray(listOf(place("Home", 1.0, 1.0)))).put(ProfileSections.REMOVED, JSONArray(listOf("3.000,3.000"))),
            JSONObject().put("favourites", JSONArray(listOf(place("Work", 3.0, 3.0), place("Pool", 4.0, 4.0)))).put("_updated", 250))
        assertEquals(listOf("Home", "Pool"), Places.list(m2.getJSONArray("favourites")).map { it.getString("name") })
    }

    @Test fun reAddedFavouriteStays() {
        val newer = JSONObject().put("favourites", JSONArray(listOf(place("Work", 3.0, 3.0)))).put("_updated", 300)
        val older = JSONObject().put("favourites", JSONArray()).put(ProfileSections.REMOVED, JSONArray(listOf("3.000,3.000"))).put("_updated", 200)
        val m = ProfileMerge.places(newer, older)
        assertEquals(listOf("Work"), Places.list(m.getJSONArray("favourites")).map { it.getString("name") })
        assertFalse(m.has(ProfileSections.REMOVED))
    }

    @Test fun favouritesAreCapped() {
        val a = JSONObject().put("favourites", JSONArray((1..6).map { place("A$it", it.toDouble(), 0.0) })).put("_updated", 2)
        val b = JSONObject().put("favourites", JSONArray((1..6).map { place("B$it", 0.0, it.toDouble()) })).put("_updated", 1)
        assertEquals(ProfileMerge.MAX_FAVOURITES, ProfileMerge.places(a, b).getJSONArray("favourites").length())
    }

    @Test fun mergeRemoteNotDirtyTakesTheAccountsCopy() {
        val local = Profile("abcdef12", "Jane", version = 3, updated = 500, data = data("look" to look("Aurora", 500)), token = "t", email = "j@x")
        val remote = RemoteProfile(4, 400, "Jane D", 2, data("look" to look("Ember", 400)))
        val m = ProfileWire.mergeRemote(local, remote)
        assertEquals("Ember", m.data.section("look").getString("theme"))
        assertEquals("Jane D", m.name); assertEquals(2, m.colour); assertEquals(4, m.version); assertFalse(m.dirty)
    }

    @Test fun mergeRemoteDirtyKeepsNewerLocalAndStaysDirty() {
        val local = Profile("abcdef12", "Jane", version = 3, updated = 500, data = data("look" to look("Aurora", 500)), token = "t", email = "j@x", dirty = true)
        val remote = RemoteProfile(4, 400, "Jane", 0, data("look" to look("Ember", 400), "routes" to JSONObject().put("reserve", 30).put("_updated", 400)))
        val m = ProfileWire.mergeRemote(local, remote)
        assertEquals("Aurora", m.data.section("look").getString("theme"))
        assertEquals(30, m.data.section("routes").getInt("reserve"))
        assertEquals(4, m.version); assertTrue(m.dirty)
    }

    @Test fun linkingToAnAccountWithAProfileAdoptsTheAccountsCopy() {
        // a new profile here ("Driver 2", everything stamped now) linked to an account that already has the driver's profile
        val localPlaces = JSONObject().put("favourites", JSONArray(listOf(place("Gym", 10.0, 10.0)))).put("_updated", 900)
        val local = Profile("abcdef12", "Driver 2", colour = 1, version = 0, updated = 900, dirty = true, token = "t", email = "j@x",
            data = data("look" to look("Aurora", 900), "places" to localPlaces, "media" to JSONObject().put("mediaSource", "APPS").put("_updated", 900)))
        val remotePlaces = JSONObject().put("favourites", JSONArray(listOf(place("Home", 1.0, 1.0)))).put("_updated", 100)
        val remote = RemoteProfile(7, 100, "Jane", 4, data("look" to look("Ember", 100), "places" to remotePlaces,
            "routes" to JSONObject().put("reserve", 25).put("_updated", 100)))
        val m = ProfileWire.mergeRemote(local, remote)
        assertEquals("Ember", m.data.section("look").getString("theme"))
        assertEquals(25, m.data.section("routes").getInt("reserve"))
        assertEquals("Jane", m.name); assertEquals(4, m.colour); assertEquals(7, m.version)
        assertEquals(setOf("Home", "Gym"), Places.list(m.data.section("places").getJSONArray("favourites")).map { it.getString("name") }.toSet())
        // the account had no media section: this car's stays, and is saved there (dirty)
        assertEquals("APPS", m.data.section("media").getString("mediaSource"))
        assertTrue(m.dirty)
    }

    @Test fun linkingToAnAccountWithTheSameSettingsIsClean() {
        val local = Profile("abcdef12", "Driver 2", version = 0, updated = 900, dirty = true, token = "t", email = "j@x", data = data("look" to look("Ember", 900)))
        val m = ProfileWire.mergeRemote(local, RemoteProfile(2, 100, "Jane", 0, data("look" to look("Ember", 100))))
        assertEquals("Jane", m.name); assertFalse(m.dirty)
    }
}

class ProfileWireTest {
    @Test fun putBodyMatchesTheServer() {
        val p = Profile("abcdef12", "Jane", colour = 3, version = 2, updated = 1_700_000_000_000,
            data = ProfileData(mapOf("look" to JSONObject().put("theme", "Aurora").put("_updated", 5))), token = "tok", email = "j@x")
        val b = ProfileWire.putBody(p)
        assertEquals(2, b.getInt("version"))
        assertEquals("2023-11-14T22:13:20Z", b.getString("updated"))
        val d = b.getJSONObject("data")
        assertEquals("Jane", d.getString("name")); assertEquals(3, d.getInt("colour"))
        assertEquals("Aurora", d.getJSONObject("look").getString("theme"))
        assertFalse(b.toString().contains("tok"))           // the token goes in the header only
        assertFalse(b.toString().contains("j@x"))
    }

    @Test fun parseServerReply() {
        val r = ProfileWire.parse(JSONObject("""{"version":4,"updated":"2025-01-02T03:04:05.000Z","saved":"x","data":{"name":"Jo","colour":9,"look":{"theme":"Ember"},"future":1}}"""))!!
        assertEquals(4, r.version); assertEquals("Jo", r.name); assertEquals(ProfileColours.COUNT - 1, r.colour)
        assertEquals(java.time.Instant.parse("2025-01-02T03:04:05Z").toEpochMilli(), r.updated)
        assertEquals("Ember", r.data.section("look").getString("theme"))
        assertNull(ProfileWire.parse(JSONObject("{}")))
    }
}

class ProfileMigrationTest {
    @Test fun firstProfileKeepsTodaysSettings() {
        val kv = MapKv().apply { set("nova", "theme", "Carbon"); set("nova_route", "reserve", 22) }
        val p = ProfileMigration.first("abcdef12", kv, null, 42)
        assertEquals("Driver 1", p.name)
        assertEquals("Carbon", p.data.section("look").getString("theme"))
        assertEquals(42, p.data.updated("routes"))
        assertFalse(p.linked); assertFalse(p.dirty)
    }

    @Test fun firstProfileNamedFromTheCopilotsAccount() {
        assertEquals("Jane", ProfileMigration.firstName("jane.doe@example.com"))
        assertEquals("Bob", ProfileMigration.firstName("BOB+car@x.org"))
        assertEquals("Driver 1", ProfileMigration.firstName("7@x.org"))
        assertEquals("Driver 1", ProfileMigration.firstName(null))
    }

    @Test fun newDriverHasTheLookButNoPlaces() {
        val current = ProfileCodec.read(MapKv().apply {
            set("nova", "theme", "Carbon"); set("nova_route", "favourites", places(place("Home", 1.0, 1.0)))
        })
        val p = ProfileMigration.newDriver("abcdef34", "Sam", 1, current, 9)
        assertEquals("Carbon", p.data.section("look").getString("theme"))
        assertEquals(0, p.data.section("places").getJSONArray("favourites").length())
        assertEquals("Driver 3", ProfileMigration.nextName(listOf("Driver 1", "Driver 2")))
        assertEquals(2, ProfileColours.next(listOf(0, 1)))
    }

    @Test fun profileFileRoundTrip() {
        val p = Profile("abcdef12", "  Jo\u0007  ", colour = 2, email = "j@x", token = "t", version = 5, updated = 7, dirty = true,
            data = ProfileData(mapOf("media" to JSONObject().put("mediaSource", "APPS"))))
        val q = Profile.fromJson(p.toJson())!!
        assertEquals("Jo", Profile.cleanName(q.name))
        assertEquals(p.copy(name = q.name).toJson().toString(), q.toJson().toString())
        assertNull(Profile.fromJson(JSONObject().put("id", "")))
    }
}

class PickerPolicyTest {
    @Test fun asksOnlyWithMoreThanOneDriverAndTheSwitchOn() {
        assertFalse(PickerPolicy.shouldAsk(1, true))
        assertTrue(PickerPolicy.shouldAsk(2, true))
        assertFalse(PickerPolicy.shouldAsk(3, false))
    }

    @Test fun carriesOnAfterFifteenSeconds() {
        assertEquals(15, PickerPolicy.secondsLeft(1_000, 1_000))
        assertEquals(15, PickerPolicy.secondsLeft(1_000, 1_500))
        assertEquals(1, PickerPolicy.secondsLeft(1_000, 15_500))
        assertEquals(0, PickerPolicy.secondsLeft(1_000, 16_000))
        assertFalse(PickerPolicy.timedOut(1_000, 15_999))
        assertTrue(PickerPolicy.timedOut(1_000, 16_000))
        assertEquals(15, PickerPolicy.secondsLeft(1_000, 500))   // a clock going backwards doesn't count down
    }

    @Test fun autoChoiceIsTheLastDriver() {
        assertEquals("b", PickerPolicy.autoChoice("b", listOf("a", "b")))
        assertEquals("a", PickerPolicy.autoChoice("gone", listOf("a", "b")))
        assertNull(PickerPolicy.autoChoice(null, emptyList()))
    }

    @Test fun wakeNeedsAProperSleep() {
        assertFalse(PickerPolicy.askAfterWake(null, 10_000))
        assertFalse(PickerPolicy.askAfterWake(0, PickerPolicy.MIN_SLEEP_MS - 1))
        assertTrue(PickerPolicy.askAfterWake(0, PickerPolicy.MIN_SLEEP_MS))
    }
}

class ProfileStoreTest {
    @Test fun saveLoadDeleteAndIndex() {
        val dir = java.nio.file.Files.createTempDirectory("profiles").toFile()
        try {
            val st = ProfileStore(dir)
            assertTrue(st.loadAll().isEmpty())
            val a = Profile("aaaaaa11", "Ann"); val b = Profile("bbbbbb22", "Bo", token = "t", email = "b@x")
            st.save(a); st.save(b)
            st.saveIndex(ProfileStore.Index(listOf("bbbbbb22", "aaaaaa11"), active = "bbbbbb22", last = "aaaaaa11", askAtStart = false))
            assertEquals(listOf("Bo", "Ann"), st.loadAll().map { it.name })
            val i = st.loadIndex()
            assertEquals("bbbbbb22", i.active); assertEquals("aaaaaa11", i.last); assertFalse(i.askAtStart)
            assertEquals("t", st.loadAll().first().token)
            java.io.File(dir, "aaaaaa11.json.tmp").writeText("{\"token\":\"left over\"}")   // a crash mid-write
            st.delete("aaaaaa11")
            assertEquals(listOf("Bo"), st.loadAll().map { it.name })
            assertFalse(java.io.File(dir, "aaaaaa11.json.tmp").exists())
            assertTrue(ProfileStore.validId(ProfileStore.newId()))
            assertFalse(ProfileStore.validId("../x"))
            assertNotNull(st.loadIndex())
        } finally { dir.deleteRecursively() }
    }

    @Test fun aDamagedOrMissingFileFallsBackToTheVersionBefore() {
        val dir = java.nio.file.Files.createTempDirectory("profiles").toFile()
        try {
            val st = ProfileStore(dir)
            st.save(Profile("aaaaaa11", "Ann")); st.save(Profile("aaaaaa11", "Anna"))
            assertEquals(listOf("Anna"), st.loadAll().map { it.name })
            java.io.File(dir, "aaaaaa11.json").writeBytes(ByteArray(40))        // what a power cut can leave
            assertEquals(listOf("Ann"), st.loadAll().map { it.name })
            st.save(Profile("aaaaaa11", "Annie"))                               // the damaged one never becomes the backup
            java.io.File(dir, "aaaaaa11.json").delete()
            assertEquals(listOf("Ann"), st.loadAll().map { it.name })
            st.delete("aaaaaa11")
            assertTrue(st.loadAll().isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun aRemovedTokenIsNotKeptInTheBackup() {
        val dir = java.nio.file.Files.createTempDirectory("profiles").toFile()
        try {
            val st = ProfileStore(dir); val p = Profile("aaaaaa11", "Ann", email = "a@x", token = "secret-token")
            st.save(p); st.save(p.copy(token = null))
            assertTrue(dir.listFiles()!!.none { "secret-token" in it.readText() })
        } finally { dir.deleteRecursively() }
    }
}

class ProfileLinkTest {
    @Test fun signingInAgainKeepsWhatChangedMeanwhile() {
        val p = Profile("aaaaaa11", "Ann", email = "Ann@x", token = null, version = 7, dirty = true, needsSignIn = true)
        val q = ProfileWire.linked(p, "ann@x", "t2")
        assertEquals(7, q.version); assertTrue(q.dirty); assertEquals("t2", q.token); assertFalse(q.needsSignIn)
        assertFalse(ProfileWire.linked(p.copy(dirty = false), "ann@x", "t2").dirty)
    }

    @Test fun anotherAccountStartsAnew() {
        val p = Profile("aaaaaa11", "Ann", email = "ann@x", version = 7)
        val q = ProfileWire.linked(p, "bo@x", "t2")
        assertEquals(0, q.version); assertTrue(q.dirty); assertEquals("bo@x", q.email)
        assertEquals(0, ProfileWire.linked(Profile("aaaaaa11", "Ann"), "ann@x", "t").version)
    }
}
