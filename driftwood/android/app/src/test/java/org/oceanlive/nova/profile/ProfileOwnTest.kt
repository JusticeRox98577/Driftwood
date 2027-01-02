package org.oceanlive.nova.profile

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.ui.AppOrder
import org.oceanlive.nova.ui.MyArt
import org.oceanlive.nova.ui.MyLook

/** OV Oops, an own theme, the apps, the music apps and the sound: with the driver to another car, beside the settings an older Driftwood reads. */
class ProfileOwnTest {
    private val theme = MyLook("t1", "Sunset", "Driftwood", accent = 0x112233, night = true, art = MyArt.PICTURE, picture = "t1-9.jpg")
    private val jane = Profile("abcdef12", "Jane", version = 2, token = "t", email = "j@x", stock = true, mine = "t1", music = listOf("com.spotify.music"), sound = "6,-1,2,DRIVER,true,3,5,-10,10",
        apps = AppOrder.Arranged(listOf("a.b", "c.d"), setOf("x.y")))
    private fun stamped(o: JSONObject, t: Long) = JSONObject(o.toString()).put("_updated", t)

    private fun o(s: String) = JSONObject(s)

    /** Climate saved in one car and the wheel in the other, from the same start: both stay, whichever is saved last. */
    @Test fun twoCarsKeepEachOthersParts() {
        val start = ProfileData.stamped(o("{}"), o("""{"climate":{"fan":1},"positions":{"tilt":10}}"""), 100)
        val a = ProfileData.stamped(start, o("""{"climate":{"fan":3},"positions":{"tilt":10}}"""), 200)
        val b = ProfileData.stamped(start, o("""{"climate":{"fan":1},"positions":{"tilt":50}}"""), 300)
        val both = o("""{"climate":{"fan":3},"positions":{"tilt":50}}""")
        org.junit.Assert.assertTrue(ProfileData.sameSection(both, ProfileData.joined(a, b))); org.junit.Assert.assertTrue(ProfileData.sameSection(both, ProfileData.joined(b, a)))
        // taken away in one car: gone in the other too
        val gone = ProfileData.stamped(both, o("""{"positions":{"tilt":50}}"""), 400)
        org.junit.Assert.assertFalse(ProfileData.joined(ProfileData.joined(a, b), gone).has("climate"))
        // from before the section was: the account's is newer, whatever it is
        val old = ProfileData.stamped(null, o("""{"climate":{"fan":9}}"""), 999)
        org.junit.Assert.assertTrue(ProfileData.sameSection(a, ProfileData.joined(old, a)))
    }

    /** A theme taken away stays away, also after something else was changed since. */
    @Test fun whatIsGoneDoesNotComeBack() {
        val both = ProfileData.stamped(o("{}"), o("""{"sound":"a","theme":{"id":"t"}}"""), 100)
        val a = ProfileData.stamped(ProfileData.stamped(both, o("""{"sound":"a"}"""), 200), o("""{"sound":"b"}"""), 300)
        for (j in listOf(ProfileData.joined(a, both), ProfileData.joined(both, a), ProfileData.joined(ProfileData.joined(both, a), both))) org.junit.Assert.assertTrue("$j", ProfileData.sameSection(o("""{"sound":"b"}"""), j))
    }

    /** Two that fit, but not together: the server would refuse the whole profile. */
    @Test fun twoLargeOnesAreNotJoined() {
        fun long(c: String) = c.repeat(2_500)
        val start = ProfileData.stamped(o("{}"), o("""{"first":["a"],"hidden":["b"]}"""), 100)
        val a = ProfileData.stamped(start, o("""{"first":["${long("x")}"],"hidden":["b"]}"""), 200); val b = ProfileData.stamped(start, o("""{"first":["a"],"hidden":["${long("y")}"]}"""), 300)
        for (j in listOf(ProfileData.joined(a, b), ProfileData.joined(b, a))) { org.junit.Assert.assertTrue(j.toString().length <= 4_096); org.junit.Assert.assertTrue(ProfileData.sameSection(b, j)) }
    }

    /** What this car doesn't have isn't a choice of the driver's. */
    @Test fun whatIsMissingHereStaysOnTheAccount() {
        val had = o("""{"oops":true,"first":["a","x","b"],"hidden":["y"],"theme":{"id":"t"}}""")
        fun keep(now: String, waits: Boolean) = ProfileOwn.keep(had, o(now), waits) { it == "x" || it == "y" }
        org.junit.Assert.assertTrue(ProfileData.sameSection(had, keep("""{"oops":true,"first":["a","b"]}""", true)))
        org.junit.Assert.assertTrue("the driver took the star away", ProfileData.sameSection(o("""{"oops":true,"first":["a","x"],"hidden":["y"]}"""), keep("""{"oops":true,"first":["a"]}""", false)))
    }

    @Test fun goesThereAndComesBack() {
        val s = ProfileOwn.of(jane, theme)
        assertFalse("its picture is a file of this car", "t1-9.jpg" in s.toString())
        val bare = Profile("abcdef12", "Jane", data = jane.data); val t = ProfileOwn.theme(s) { null }!!
        assertEquals(theme.copy(picture = null, art = null), t)
        assertEquals(jane.copy(version = 0, token = null, email = null), ProfileOwn.into(bare, s, t.id))
        assertEquals("where the picture is, it stays", "t1-9.jpg", ProfileOwn.theme(s) { theme }!!.picture)
        assertNull("no room for the theme", ProfileOwn.into(bare, s, null).mine)
        // one who has none of it
        val none = ProfileOwn.of(bare, null); assertEquals(bare, ProfileOwn.into(jane.copy(version = 0, token = null, email = null), none, null)); assertNull(ProfileOwn.theme(none) { theme })
        // what may never be hidden isn't by another car's word either
        assertTrue(ProfileOwn.into(bare, JSONObject().put("hidden", org.json.JSONArray(listOf("com.android.settings", "x.y"))), null).apps.hidden == setOf("x.y"))
    }

    /** Over 4 KB the server would refuse the whole profile: then the least important part stays here. */
    @Test fun neverTooLargeForTheServer() {
        val many = jane.copy(apps = AppOrder.Arranged(listOf("a.b"), (1..300).map { "com.example.some.long.name.app$it" }.toSet()))
        val s = ProfileOwn.of(many, theme); assertTrue(s.toString().toByteArray().size <= ProfileOwn.MOST); assertFalse(s.has("hidden")); assertTrue(s.has("first") && s.has("theme") && s.has("sound"))
    }

    @Test fun isSentAndMergedLikeTheRest() {
        val look = JSONObject().put("theme", "Ember").put("_updated", 5L); val s = ProfileOwn.of(jane, theme)
        val p = jane.copy(data = ProfileData(mapOf("look" to look, "own" to stamped(s, 10))), dirty = true)
        val sent = ProfileWire.putBody(p).getJSONObject("data"); assertTrue(sent.has("own")); assertEquals("an older Driftwood reads the look alone", "Ember", sent.getJSONObject("look").getString("theme"))
        val other = ProfileOwn.of(jane.copy(stock = false), null)
        fun merged(t: Long) = ProfileWire.mergeRemote(p, RemoteProfile(3, 30, "Jane", 0, ProfileData(mapOf("look" to look, "own" to stamped(other, t))), "")).data.section("own")
        assertTrue(ProfileData.sameSection(other, merged(20))); assertTrue(ProfileData.sameSection(s, merged(3)))
        ProfileWire.mergeRemote(p.copy(dirty = false), RemoteProfile(3, 30, "Jane", 0, ProfileData(mapOf("look" to look)), "")).let { assertTrue(ProfileData.sameSection(s, it.data.section("own"))); assertTrue(it.dirty) }
    }
}
