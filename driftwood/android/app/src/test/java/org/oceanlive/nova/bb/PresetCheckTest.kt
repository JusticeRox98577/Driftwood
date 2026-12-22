package org.oceanlive.nova.bb

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A preset file made by anyone must not be able to break the dashboard. */
class PresetCheckTest {
    private val known = mapOf("layout" to "i", "mph" to "b", "skin" to "s")
    private fun clean(json: String) = PresetCheck.clean(JSONObject(json), setOf("devToken"), known)

    @Test fun aGoodPresetIsKept() {
        val c = clean("""{"layout":{"t":"i","v":3},"mph":{"t":"b","v":true},"size":{"t":"f","v":1.5},"on":{"t":"ss","v":["a","b"]},"n":{"t":"l","v":5000000000}}""")!!
        assertEquals(5, c.length())
        assertEquals(3, c.getJSONObject("layout").getInt("v"))
        assertEquals(1.5, c.getJSONObject("size").getDouble("v"), 1e-9)
        assertEquals(2, c.getJSONObject("on").getJSONArray("v").length())
    }

    @Test fun wrongTypesAndCarSettingsAreDropped() {
        val c = clean("""{"layout":{"t":"i","v":2},"mph":{"t":"s","v":"yes"},"skin":{"t":"i","v":4},"x":{"t":"i","v":"4"},
            "y":{"t":"b","v":"true"},"z":{"t":"q","v":1},"w":{"t":"i","v":1.5},"set":{"t":"ss","v":[1]},"devToken":{"t":"s","v":"t"},"_bg":{"t":"bg","v":"0"},"bare":7}""")!!
        assertEquals(setOf("layout"), c.keys().asSequence().toSet())
    }

    @Test fun withoutAUsableLayoutItIsNoPreset() {
        assertNull(clean("""{"mph":{"t":"b","v":true}}"""))
        assertNull(clean("""{"layout":{"t":"s","v":"2"}}"""))
        assertNull(clean("""{"layout":{"t":"i","v":9}}"""))
        assertNull(clean("""{"layout":{"t":"i"}}"""))
    }

    @Test fun onlyOldUnusedPicturesAreDeleted() {
        val now = 100 * 60_000L
        val files = mapOf("aa.jpg" to 0L, "bb.jpg" to 0L, "cc.jpg" to now - 60_000L)
        assertEquals(listOf("bb.jpg"), PresetCheck.unusedBgs(files, setOf("aa"), now))
    }

    @Test fun coversAreScaledDownBeforeTheyFillTheMemory() {
        assertEquals(1, ArtDecode.sample(800, 800, 1000))
        assertEquals(2, ArtDecode.sample(3000, 3000, 1000))
        for ((w, h) in listOf(3000 to 3000, 20_000 to 20_000, 60_000 to 400)) {
            val s = ArtDecode.sample(w, h, 1000)
            assertTrue(w.toLong() * h / (s.toLong() * s) <= 4_000_000L)
        }
    }

    @Test fun coverAddressesFromOtherApps() {
        assertEquals(ArtFrom.WEB, ArtFrom.of("https://example.com/a.jpg"))
        assertEquals(ArtFrom.CONTENT, ArtFrom.of("content://media/external/audio/albumart/3"))
        for (u in listOf("file:///data/data/org.oceanlive.nova/shared_prefs/x.xml", "content://org.oceanlive.nova.files/switch/a",
            "content://0@org.oceanlive.nova.sendfiles/x", "content://org%2Eoceanlive.nova.files/x", "content:///x", "", "android.resource://x/1"))
            assertNull(u, ArtFrom.of(u))
    }

    @Test fun aLogoThatFailedIsTriedAgainLater() {
        val f = Failures(max = 2)
        f.add("a", 0L, 60_000L)
        assertTrue(f.has("a", 59_000L))
        assertFalse(f.has("a", 60_000L))
        f.add("a", 0L, 1_000L); f.add("b", 0L, 1_000L); f.add("c", 0L, 1_000L)      // bounded: the oldest goes
        assertFalse(f.has("a", 10L)); assertTrue(f.has("b", 10L)); assertTrue(f.has("c", 10L))
    }

    @Test fun aLostStationIsTriedAFewTimes() {
        assertEquals(listOf(2_000L, 5_000L, 15_000L, 30_000L), generateSequence(0) { it + 1 }.map { Radio.retryMs(it) }.takeWhile { it != null }.toList())
    }

    @Test fun stationsPlayTheStreamAndNotThePlaylist() {
        val l = Radio.parse("""[{"name":"A","url":"https://a/tunein/a.pls","url_resolved":"http://a:8000/stream"},
            {"name":"B","url":"http://b/s","url_resolved":"https://b/s2"},{"name":"C","url":"http://c/s","url_resolved":""},{"name":"","url":"http://d"}]""")
        assertEquals(listOf("http://a:8000/stream", "https://b/s2", "http://c/s"), l.map { it.url })
    }

    @Test fun logosAreAskedForEncryptedOnly() {
        assertEquals("https://x/l.png", Radio.secure("http://x/l.png"))
        assertNull(Radio.secure("ftp://x"))
        assertNull(Radio.secure("data:image/png;base64,AA"))
    }
}
