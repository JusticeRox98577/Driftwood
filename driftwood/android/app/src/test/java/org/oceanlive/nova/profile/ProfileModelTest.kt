package org.oceanlive.nova.profile

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.ui.AppOrder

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
    @Test fun closingBeforeDebounceAndEditingDuringUploadNeverCancelTheSave() = kotlinx.coroutines.runBlocking {
        val waits = kotlinx.coroutines.channels.Channel<Long>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val first = kotlinx.coroutines.CompletableDeferred<Unit>()
        val finish = kotlinx.coroutines.CompletableDeferred<Unit>()
        val sent = mutableListOf<Int>()
        val uploads = ProfileUploads(this, { ms ->
            waits.send(ms)
            kotlinx.coroutines.awaitCancellation()
        }) {
            if (!first.isCompleted) { first.complete(Unit); finish.await() }
            sent.add(1)
        }
        kotlinx.coroutines.withTimeout(3000L) {
            uploads.schedule()
            assertEquals(15_000L, waits.receive())
            uploads.now()
            first.await()
            uploads.retry()
            assertEquals(60_000L, waits.receive())
            uploads.schedule()
            assertEquals(15_000L, waits.receive())
            uploads.now()
            finish.complete(Unit)
            kotlinx.coroutines.yield()
            assertEquals(2, sent.size)
        }
    }

    /** "No connection" comes only where something waits for it, and goes with the next look once it is there. */
    @Test fun aLookNobodyAskedForSaysNothingOffline() {
        assertFalse(Profiles.tellsFailure("offline", asked = false, dirty = false, shown = null))
        assertTrue(Profiles.tellsFailure("offline", asked = true, dirty = false, shown = null))
        assertTrue(Profiles.tellsFailure("offline", asked = false, dirty = true, shown = null))
        assertTrue("asked again until it is back", Profiles.tellsFailure("offline", asked = false, dirty = false, shown = "No connection"))
        assertTrue(Profiles.tellsFailure("bad reply", asked = false, dirty = false, shown = null))
    }

    @Test fun anOlderAcknowledgementMustNotLoseANewerDeletion() {
        fun profile(t: Long) = Profile("driver01", "Jane", 0, data = ProfileData(mapOf("car" to
            JSONObject().put("_at", JSONObject().put("positions", t)))))
        assertTrue(Profiles.sameUpload(profile(200), profile(200)))
        assertFalse(Profiles.sameUpload(profile(200), profile(300)))
        assertFalse(Profiles.sameUpload(profile(200), profile(200).copy(name = "Jill")))
    }

    /** A theme made in this car is the driver's own choice here, and never goes to the account: that has the look it was made from. */
    @Test fun aThemeOfOnesOwnStaysInThisCar() {
        val kv = carSettings().apply { set("nova", "themeMine", "k3x"); set("nova", "myLooks", "[]") }
        assertEquals("k3x", ProfileCodec.mine(kv)); assertTrue(ProfileKeys.here("nova", "themeMine")); assertNull(ProfileKeys.of("nova", "themeMine"))
        assertEquals("Aurora", ProfileCodec.read(kv).section("look").getString("theme")); assertFalse(ProfileCodec.read(kv).toJson().toString().contains("k3x"))
        val p = Profile("a", "Ana", mine = "k3x")
        assertEquals("k3x", Profile.fromJson(JSONObject(p.toJson().toString()))!!.mine); assertNull(Profile.fromJson(JSONObject(p.copy(mine = null).toJson().toString()))!!.mine)
        ProfileCodec.applyMine(null, kv); assertNull(ProfileCodec.mine(kv)); ProfileCodec.applyMine("b7", kv); assertEquals("b7", ProfileCodec.mine(kv))
    }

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

    /** The Stock look stays in the car it was chosen in: the account, and so every other car, only hears of the look before it. */
    @Test fun stockNeverGoesToTheAccount() {
        val kv = MapKv().apply { set("nova", "theme", "Aurora"); set("nova", "themeStock", true) }
        assertTrue(ProfileCodec.stock(kv)); assertFalse(ProfileCodec.stock(MapKv()))
        val data = ProfileCodec.read(kv)
        assertEquals("Aurora", data.section("look").getString("theme")); assertFalse(data.toJson().toString().contains("tock"))
        assertNull("switching it on is no change for the account", ProfileCodec.capture(data, kv, 9))
        val p = Profile("abcdef12", "Jane", version = 2, data = data, token = "tok", email = "j@x", stock = true)
        assertFalse(ProfileWire.putBody(p).toString().contains("tock"))
        // kept on this car, for this driver
        assertTrue(Profile.fromJson(p.toJson())!!.stock); assertFalse(Profile.fromJson(p.copy(stock = false).toJson())!!.stock)
        // a file from before every driver was put on Stock says nothing, and means yes
        assertTrue(Profile.fromJson(p.copy(stock = false).toJson().apply { remove("stock") })!!.stock)
        // the account's copy changes the look before it, never whether Stock shows
        val remote = RemoteProfile(3, 900, "Jane", 0, ProfileData(mapOf("look" to JSONObject().put("theme", "Ember").put("_updated", 900))))
        for (v in listOf(0, 2)) ProfileWire.mergeRemote(p.copy(version = v), remote).let { assertTrue(it.stock); assertEquals("Ember", it.data.section("look").getString("theme")) }
        assertFalse(ProfileWire.mergeRemote(p.copy(stock = false), remote).stock)
        // another driver's own answer goes in place with their settings, and not among them
        ProfileCodec.applyStock(false, kv); assertFalse(ProfileCodec.stock(kv)); ProfileCodec.applyStock(true, kv); assertTrue(ProfileCodec.stock(kv))
        assertTrue(ProfileCodec.changesFor(data).none { it.first.key == "themeStock" }); assertNull(ProfileKeys.of("nova", "themeStock"))
        val code = java.io.File("src/main/java/org/oceanlive/nova/profile/Profiles.kt").readText()
        assertTrue("choosing a driver", "if (was != id) finishSwitch(c, p)" in code && "{ applyToApp(c, p.data, p); saveIndex() }" in code)
        assertTrue("the account's copy leaves it alone", "applyToApp(c, merged.data)" in code)
    }

    /** How the driver hears the car stays in it too: kept with the driver, put in place with them, and never in the account. */
    @Test fun theSoundStaysInTheCar() {
        val sound = "6,-1,2,DRIVER,true,3,5,-10,10"
        val kv = MapKv().apply { set("nova", "theme", "Aurora"); set("nova", "carSound", sound) }
        assertEquals(sound, ProfileCodec.sound(kv)); assertNull(ProfileCodec.sound(MapKv()))
        val data = ProfileCodec.read(kv); assertFalse(sound in data.toJson().toString()); assertNull("no change for the account", ProfileCodec.capture(data, kv, 9)); assertTrue(ProfileKeys.here("nova", "carSound"))
        val p = Profile("abcdef12", "Jane", version = 2, data = data, token = "tok", email = "j@x", sound = sound)
        assertFalse(sound in ProfileWire.putBody(p).toString()); assertEquals(sound, Profile.fromJson(p.toJson())!!.sound); assertNull(Profile.fromJson(p.copy(sound = null).toJson())!!.sound)
        val remote = RemoteProfile(3, 900, "Jane", 0, ProfileData(mapOf("look" to JSONObject().put("theme", "Ember").put("_updated", 900))))
        for (v in listOf(0, 2)) assertEquals(sound, ProfileWire.mergeRemote(p.copy(version = v), remote).sound)
        // another driver's goes in place; one who has none yet hears what plays there
        ProfileCodec.applySound("0,0,3,ALL,", kv); assertEquals("0,0,3,ALL,", ProfileCodec.sound(kv)); ProfileCodec.applySound(null, kv)
        assertEquals("it goes on playing", "0,0,3,ALL,", kv.get("nova", "carSound", KvType.STRING)); assertNull("but it isn't theirs", ProfileCodec.sound(kv)); assertTrue(ProfileKeys.here("nova", "carSoundOfTheDriverBefore")); assertFalse("OfTheDriverBefore" in ProfileCodec.read(kv).toJson().toString())
        ProfileCodec.applySound(sound, kv); assertEquals(sound, ProfileCodec.sound(kv)); val empty = MapKv(); ProfileCodec.applySound(null, empty); assertNull(empty.get("nova", "carSoundOfTheDriverBefore", KvType.BOOL))
    }

    /** So does the order of the apps: another car has other ones. */
    /** "Save as Home" in the driveway: the spot stays in this car, also once it is a recent place or was taken out again. */
    @Test fun whereTheCarStoodStaysInTheCar() {
        fun here(o: JSONObject) = o.put("here", true)
        val home = here(place("Home", 45.0, 5.0)); val gym = place("Gym", 1.0, 1.0)
        val kv = MapKv().apply { set("nova_route", "favourites", places(home, gym)); set("nova_route", "recents", places(here(place("Home", 45.0, 5.0)), place("Shop", 2.0, 2.0))) }
        val data = ProfileCodec.capture(ProfileData(), kv, 100)!!
        val p = Profile("a", "Jane", 0, "jane@x", "t", version = 3, updated = 100, data = data)
        fun names(d: ProfileData, l: String) = Places.list(d.section("places").optJSONArray(l)).map { it.getString("name") }
        ProfileWire.putBody(p).toString().let { assertFalse(it, "45" in it || "Home" in it); assertTrue("Gym" in it && "Shop" in it) }
        // the account's copy comes back without it: it isn't gone, and there is nothing to send
        val remote = RemoteProfile(4, 200, "Jane", 0, ProfileData(mapOf("places" to JSONObject().put("favourites", JSONArray(listOf(gym, place("Mom", 3.0, 3.0)))).put("recents", JSONArray()).put("_updated", 200))))
        for (v in listOf(0, 3)) ProfileWire.mergeRemote(p.copy(version = v), remote).let { m -> assertEquals("Home", names(m.data, "favourites").first()); assertTrue(names(m.data, "favourites").containsAll(listOf("Gym", "Mom"))) }
        ProfileWire.mergeRemote(p, remote).let { assertFalse("nothing to send", it.dirty); assertFalse("45" in ProfileWire.putBody(it).toString()) }
        // the other car has saved the same spot: the account keeps it
        val known = RemoteProfile(4, 200, "Jane", 0, ProfileData(mapOf("places" to JSONObject().put("favourites", JSONArray(listOf(place("My house", 45.0, 5.0)))).put("_updated", 200))))
        ProfileWire.mergeRemote(p, known).let { assertTrue("Home" in ProfileWire.putBody(it).toString()) }
        // taken out here: its position doesn't go there as a removed one either
        kv.set("nova_route", "favourites", places(gym)); kv.set("nova_route", "recents", places())
        val less = ProfileCodec.capture(data, kv, 300)!!; assertFalse("45" in less.toJson().toString())
        assertEquals("what was synced is still remembered as removed", 1, ProfileCodec.capture(less, kv.apply { set("nova_route", "favourites", places()) }, 400)!!.section("places").getJSONArray("favouritesRemoved").length())
        assertEquals(p.data.toJson().toString(), Profile.fromJson(p.toJson())!!.data.toJson().toString())
    }

    @Test fun theAppsOrderStaysInTheCar() {
        val mine = AppOrder.Arranged(listOf("com.waze", "com.spotify.music"), setOf("com.dull"))
        val kv = MapKv().apply { set("nova", "theme", "Aurora") }
        assertEquals(AppOrder.Arranged(), ProfileCodec.apps(kv))
        ProfileCodec.applyApps(mine, kv); assertEquals(mine, ProfileCodec.apps(kv))
        val data = ProfileCodec.read(kv)
        val p = Profile("abcdef12", "Jane", version = 2, data = data, token = "tok", email = "j@x", apps = mine)
        for (s in listOf(data.toJson(), ProfileWire.putBody(p))) assertFalse(s.toString().contains("waze") || s.toString().contains("dull"))
        assertEquals(mine, Profile.fromJson(p.toJson())!!.apps); assertEquals(mine, ProfileWire.mergeRemote(p, RemoteProfile(3, 900, "Jane", 0, ProfileData())).apps)
        // a driver from before this was kept, and one who arranged nothing: the usual order
        assertEquals(AppOrder.Arranged(), Profile.fromJson(p.copy(apps = AppOrder.Arranged()).toJson())!!.apps)
        ProfileCodec.applyApps(AppOrder.Arranged(), kv); assertNull(kv.get("nova", "appsFirst", KvType.STRING)); assertNull(kv.get("nova", "appsHidden", KvType.STRING_SET))
        assertTrue(ProfileKeys.here("nova", "appsFirst") && ProfileKeys.here("nova", "appsHidden") && ProfileKeys.here("nova", "themeStock")); assertNull(ProfileKeys.of("nova", "appsFirst"))
    }

    /** And the row of music apps; one the driver emptied isn't one that fills itself. */
    @Test fun theMusicAppsStayInTheCar() {
        for (mine in listOf(null, emptyList(), listOf("com.waze", "com.spotify.music"))) {
            val kv = MapKv().apply { set("nova", "theme", "Aurora") }
            assertNull(ProfileCodec.music(kv)); ProfileCodec.applyMusic(mine, kv); assertEquals(mine, ProfileCodec.music(kv))
            val p = Profile("abcdef12", "Jane", version = 2, data = ProfileCodec.read(kv), token = "tok", email = "j@x", music = mine)
            for (s in listOf(p.data.toJson(), ProfileWire.putBody(p))) assertFalse(s.toString().contains("waze") || s.toString().contains("musicApps"))
            assertEquals(mine, Profile.fromJson(p.toJson())!!.music); assertEquals(mine, ProfileWire.mergeRemote(p, RemoteProfile(3, 900, "Jane", 0, ProfileData())).music)
            ProfileCodec.applyMusic(null, kv); assertNull(kv.get("nova", "musicApps", KvType.STRING))
        }
        assertTrue(ProfileKeys.here("nova", "musicApps")); assertNull(ProfileKeys.of("nova", "musicApps"))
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

    /** A guest has every setting at its default, and the driver before them gets all of theirs back. */
    @Test fun aGuestLeavesNothingAndTakesNothing() {
        val kv = MapKv()
        kv.put(ProfileKeys.ALL.filter { it.key in setOf("theme", "units", "favourites", "reserve") }.map { t -> t to when (t.key) { "reserve" -> 25; "favourites" -> "[{\"name\":\"Home\",\"lat\":1.0,\"lon\":2.0}]"; else -> "X" } })
        val theirs = ProfileCodec.read(kv); assertEquals(3, theirs.sections.size)
        val guest = Profile.guest(stock = true); assertTrue(guest.isGuest); assertTrue(ProfileStore.validId(guest.id))
        ProfileCodec.apply(guest.data, kv); assertTrue("no place, no theme, no unit of the driver's", ProfileCodec.read(kv).sections.isEmpty())
        kv.put(listOf(ProfileKeys.ALL.first { it.key == "units" } to "KM"))
        ProfileCodec.apply(theirs, kv); assertTrue(theirs.sameAs(ProfileCodec.read(kv)))
    }

    /** What is saved for a driver is never saved for a guest, and a guest carries on for nobody. */
    @Test fun aGuestIsNoneOfTheDrivers() {
        val a = Profile("aaaaaa", "A"); val b = Profile("bbbbbb", "B"); val g = Profile.guest(stock = true)
        val s = Profiles.State(listOf(a, b), active = Profile.GUEST, last = "bbbbbb", guest = g)
        assertEquals(g, s.current); assertEquals(null, s.driver); assertEquals("the last driver", "bbbbbb", s.carriesOn)
        assertEquals("aaaaaa", s.copy(active = "aaaaaa", guest = null).carriesOn); assertEquals(a, s.copy(active = "aaaaaa", guest = null).driver)
        assertEquals("aaaaaa", s.copy(last = null).carriesOn)
        // the order in the app's own code: known as the guest's before a setting changes, and nothing of it is captured
        val src = java.io.File("src/main/java/org/oceanlive/nova/profile/Profiles.kt").readText()
        val drives = src.substringAfter("private suspend fun drives(").substringBefore("\n    }\n")
        assertTrue(drives.indexOf("flushCapture()") in 0 until drives.indexOf("saveIndex(next(now)") && drives.indexOf("saveIndex(next(now)") < drives.indexOf("finishSwitch("))
        assertTrue("val p = _state.value.driver ?: return" in src.substringAfter("private fun capture()"))
        assertTrue("index.active == Profile.GUEST" in src.substringAfter("private fun load("))
    }

    /** Ended in the middle of a change of drivers, the next start finishes it before anything is captured; with a guest it doesn't begin unless that is kept. */
    @Test fun aSwitchThatWasCutOffIsFinished() {
        val i = ProfileStore.Index(listOf("aaaaaa"), Profile.GUEST, "aaaaaa", true, switching = true)
        assertEquals(i, ProfileStore.Index.fromJson(JSONObject(i.toJson().toString()))); assertFalse(ProfileStore.Index.fromJson(i.copy(switching = false).toJson()).switching)
        val src = java.io.File("src/main/java/org/oceanlive/nova/profile/Profiles.kt").readText()
        assertTrue("if (load(c)) _state.value.current?.let { finishSwitch(c, it) }" in src)
        val drives = src.substringAfter("private suspend fun drives(").substringBefore("\n    }\n")
        assertTrue(drives.indexOf("switching = was != id") in 0 until drives.indexOf("finishSwitch(c, p)")); assertTrue("return false" in drives.substringAfter("switching = was != id"))
        assertTrue("applyToApp(c, p.data, p); saveIndex()" in src)
    }
}
