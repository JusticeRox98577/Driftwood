package org.oceanlive.nova.profile

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A driver's own picture: what it is kept as, and that no other car or older Driftwood is troubled by it. */
class ProfilePictureTest {
    private val star = ProfilePicture.Icon(ProfileIcon.STAR).encode()
    private fun look(theme: String, at: Long) = ProfileData(mapOf("look" to JSONObject().put("theme", theme).put("_updated", at)))
    private fun jane(picture: String = "", version: Int = 3, updated: Long = 500, dirty: Boolean = false) =
        Profile("abcdef12", "Jane", colour = 1, email = "j@x", token = "t", version = version, updated = updated, data = look("Ember", 100), dirty = dirty, picture = picture)

    @Test fun keptAsOneShortText() {
        val all = ProfileIcon.entries.map { ProfilePicture.Icon(it) } + ProfilePicture.EMOJIS.map { ProfilePicture.Emoji(it) } +
            listOf("J", "JD", "7", "ÅÄ").map { ProfilePicture.Letters(it) }
        assertEquals(16, ProfileIcon.entries.size)
        for (p in all) {
            val kept = p.encode()
            assertEquals(p, ProfilePicture.of(kept)); assertEquals("$p survives the file and the account", kept, ProfilePicture.clean(kept))
        }
        assertEquals("a picture each", all.size, all.map { it.encode() }.toSet().size)
        assertEquals("never rename an id: profiles on accounts have them", listOf("star", "heart", "bolt", "sun", "moon", "waves", "mountains", "pine", "leaf", "flame", "boat", "car", "note", "paw", "crown", "cup"),
            ProfileIcon.entries.map { it.id })
    }

    @Test fun oneOrTwoLettersAsTyped() {
        assertEquals("JD", ProfilePicture.letters(" j. d.x")); assertEquals("7", ProfilePicture.letters("7")); assertEquals("É", ProfilePicture.letters("é"))
        assertEquals("SS", ProfilePicture.letters("ß")); assertNull(ProfilePicture.letters(" -!")); assertNull(ProfilePicture.letters("🚗"))
    }

    /** From a newer Driftwood, a damaged file or somebody else's account: the letter shows, and what came is kept where it can be. */
    @Test fun whatThisDriftwoodDoesntKnow() {
        for (odd in listOf("", "i:", "i:spaceship", "t:--", "e:", "e:abc", "e:a🚗", "x:y", "star")) assertNull(odd, ProfilePicture.of(odd))
        assertEquals("i:spaceship", ProfilePicture.clean("i:spaceship"))
        for (bad in listOf(null, "", "star", "i", "t:J\u0007", "e:" + "x".repeat(40))) assertEquals("", ProfilePicture.clean(bad))
        assertEquals("J", jane("i:spaceship").initial)
    }

    @Test fun theFirstLetterAsEverUntilOneIsChosen() {
        val p = jane()
        assertNull(ProfilePicture.of(p.picture)); assertEquals("J", p.initial)
        assertFalse("a profile without one is the same file as before", p.toJson().has("picture"))
        assertEquals("", Profile.fromJson(p.toJson())!!.picture)
        assertEquals(star, Profile.fromJson(jane(star).toJson())!!.picture)
        assertEquals("a wrong one is no picture, not a lost profile", "", Profile.fromJson(p.toJson().put("picture", JSONObject()))!!.picture)
    }

    // ---- shared with other cars

    /** What an older Driftwood reads of a profile, by its own rules: the four sections, the name, the colour from 0 to 7. */
    @Test fun anOlderDriftwoodReadsItAsBefore() {
        val data = ProfileWire.putBody(jane(star).copy(colour = ProfileColours.COUNT - 1)).getJSONObject("data")
        assertEquals("Jane", data.getString("name")); assertTrue(data.getInt("colour") in 0..7); assertEquals("no new colours", 8, ProfileColours.COUNT)
        assertEquals("beside the sections, never in one: an older one compares those field by field", star, data.getString("picture"))
        for (s in ProfileSections.ALL) data.optJSONObject(s)?.let { assertFalse(s, it.toString().contains("picture")) }
        // the account keeps other keys as they are, up to 16 of them and 4 KB each
        assertTrue(data.keys().asSequence().count { it !in ProfileSections.ALL && it != "name" } <= 3)
    }

    private fun remote(picture: String?, updated: Long = 900, version: Int = 4) = ProfileWire.parse(JSONObject().put("version", version).put("updated", ProfileWire.iso(updated))
        .put("data", look("Ember", 100).toJson().put("name", "Jane").put("colour", 1).apply { if (picture != null) put("picture", picture) }))!!

    @Test fun itFollowsTheDriverToAnotherCar() {
        assertEquals(star, ProfileWire.mergeRemote(jane(), remote(star)).let { assertFalse(it.dirty); it.picture })
        assertEquals("back to the letter there: here too", "", ProfileWire.mergeRemote(jane(star), remote("")).let { assertFalse(it.dirty); it.picture })
        // changed here after the account's copy: this one is kept, and saved
        ProfileWire.mergeRemote(jane(star, updated = 1000, dirty = true), remote("t:JD")).let { assertEquals(star, it.picture); assertTrue(it.dirty) }
        ProfileWire.mergeRemote(jane(star, updated = 800, dirty = true), remote("t:JD")).let { assertEquals("t:JD", it.picture); assertFalse(it.dirty) }
        // a profile just linked takes the account's
        assertEquals("t:JD", ProfileWire.mergeRemote(jane(star, version = 0), remote("t:JD")).picture)
    }

    /** Home saved where the car stands stays in this car, whatever the picture does: neither makes the other go round in circles. */
    @Test fun besidePlacesThatStayHere() {
        val home = JSONObject().put("name", "Home").put("lat", 47.6).put("lon", -122.3).put("kind", "HOME").put("here", true)
        val places = ProfileData(mapOf("look" to look("Ember", 100).section("look"), "places" to JSONObject().put("favourites", org.json.JSONArray().put(home)).put("_updated", 100L)))
        val p = jane(star).copy(data = places)
        val sent = ProfileWire.putBody(p).getJSONObject("data")
        assertEquals(star, sent.getString("picture")); assertFalse("Home stays here", sent.toString().contains("47.6"))
        val back = ProfileWire.mergeRemote(p, ProfileWire.parse(JSONObject().put("version", 4).put("updated", ProfileWire.iso(900)).put("data", sent))!!)
        assertEquals(star, back.picture); assertFalse(back.dirty)
        assertTrue("and is still there", back.data.section("places").toString().contains("47.6"))
        assertEquals(p.copy(phone = "AA:BB", climate = "c1"), Profile.fromJson(p.copy(phone = "AA:BB", climate = "c1").toJson())!!.let { it.copy(data = p.data) })
    }

    /** An older Driftwood saves the profile without it: this car's stays and is saved again, once, and nobody goes in circles. */
    @Test fun anOlderDriftwoodDropsItAndItComesBack() {
        val old = remote(null); assertNull(old.picture)
        val here = ProfileWire.mergeRemote(jane(star), old)
        assertEquals(star, here.picture); assertTrue(here.dirty)
        val again = ProfileWire.mergeRemote(here.copy(version = 5, dirty = false), remote(star, version = 6))
        assertEquals(star, again.picture); assertFalse(again.dirty)
        // a driver who never chose one: nothing to save on its account
        assertFalse(ProfileWire.mergeRemote(jane(), old).dirty)
        assertTrue("just linked", ProfileWire.mergeRemote(jane(star, version = 0), old).let { it.dirty && it.picture == star })
    }
}
