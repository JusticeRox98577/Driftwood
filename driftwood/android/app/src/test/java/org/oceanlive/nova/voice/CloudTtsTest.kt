package org.oceanlive.nova.voice

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudTtsTest {
    private val mp3 = byteArrayOf(0xff.toByte(), 0xfb.toByte(), 0x90.toByte(), 0x64, 1, 2)
    private val id3 = "ID3".toByteArray() + byteArrayOf(4, 0, 0, 0)

    @Test fun usesTheServerOnlyWhenOnSignedInOnlineAndTheTextFits() {
        assertTrue(CloudTts.use(enabled = true, signedIn = true, offline = false, skipping = false, text = "Opening Media."))
        assertFalse(CloudTts.use(false, true, false, false, "Okay."))
        assertFalse(CloudTts.use(true, false, false, false, "Okay."))
        assertFalse(CloudTts.use(true, true, true, false, "Okay."))
        assertFalse(CloudTts.use(true, true, false, true, "Okay."))
        assertFalse(CloudTts.use(true, true, false, false, "  \n "))
        // a long copilot answer still goes (in parts); only past MAX_TEXT is it left to the offline voice
        assertTrue(CloudTts.use(true, true, false, false, "a".repeat(CloudTts.MAX_CHARS + 1)))
        assertTrue(CloudTts.use(true, true, false, false, "a".repeat(CloudTts.MAX_TEXT)))
        assertFalse(CloudTts.use(true, true, false, false, "a".repeat(CloudTts.MAX_TEXT + 1)))
        // runs of spaces don't count against the limit (the server cleans them the same way)
        assertTrue(CloudTts.use(true, true, false, false, "a".repeat(CloudTts.MAX_TEXT) + "   \n"))
    }

    @Test fun shortRepliesAreOnePart() {
        assertEquals(listOf("Opening Media."), CloudTts.parts("  Opening\n Media. "))
        assertEquals(listOf("Okay. Opening Media."), CloudTts.parts("Okay. Opening Media."))
        assertEquals(emptyList<String>(), CloudTts.parts("  "))
    }

    @Test fun longAnswersAreSplitIntoSentencesFirstOneAlone() {
        val s1 = "Your range is about two hundred and ten miles at the current pace."
        val rest = (1..12).map { "This is sentence number $it of a longer answer from the copilot." }
        val text = (listOf(s1) + rest).joinToString(" ")
        val parts = CloudTts.parts(text)
        assertEquals(s1, parts[0])                                   // speech starts after one sentence's clip
        assertTrue(parts.size > 2)
        assertTrue(parts.all { it.length <= CloudTts.PART_CHARS && it.length <= CloudTts.MAX_CHARS })
        // nothing lost or reordered
        assertEquals(CloudTts.clean(text), parts.joinToString(" "))
        // a very short first sentence takes the next one with it
        assertEquals("Sure. " + s1, CloudTts.parts("Sure. $s1 " + rest.joinToString(" "))[0])
    }

    @Test fun aSentenceWithoutStopsIsCutBetweenWords() {
        val text = (1..120).joinToString(" ") { "word$it" }
        val parts = CloudTts.parts(text)
        assertTrue(parts.size > 1)
        assertTrue(parts.all { it.length <= CloudTts.PART_CHARS })
        assertEquals(text, parts.joinToString(" "))
        // one endless "word" is cut where it must be
        val blob = "x".repeat(1_000)
        assertTrue(CloudTts.parts(blob).all { it.length <= CloudTts.PART_CHARS })
        assertEquals(blob, CloudTts.parts(blob).joinToString(""))
    }

    @Test fun waitGrowsWithTheText() {
        assertEquals(4_000L, CloudTts.timeoutMs(0))
        assertEquals(4_600L, CloudTts.timeoutMs(100))
        assertEquals(CloudTts.MAX_TIMEOUT_MS, CloudTts.timeoutMs(CloudTts.MAX_CHARS * 10))
    }

    @Test fun voicesAndBody() {
        assertEquals("luna", CloudTts.DEFAULT_VOICE)
        assertEquals("orion", CloudTts.voice(" ORION "))
        assertEquals("luna", CloudTts.voice("darth"))
        assertEquals("luna", CloudTts.voice(null))
        val o = JSONObject(CloudTts.body("  Opening\n Media. ", "athena"))
        assertEquals("Opening Media.", o.getString("text"))
        assertEquals("athena", o.getString("voice"))
        assertEquals("luna", JSONObject(CloudTts.body("Hi", "nobody")).getString("voice"))
    }

    @Test fun clipNamesAreHashesOfVoiceAndCleanText() {
        val a = CloudTts.fileName("luna", "Okay.")
        assertTrue(a.matches(Regex("[0-9a-f]{64}\\.mp3")))
        assertEquals(a, CloudTts.fileName("LUNA", "  Okay. "))
        assertNotEquals(a, CloudTts.fileName("orion", "Okay."))
        assertNotEquals(a, CloudTts.fileName("luna", "Okay!"))
        assertFalse(a.contains("Okay"))
    }

    @Test fun evictsTheLeastRecentlyUsedPastCountOrSize() {
        val clips = (1..5).map { CloudTts.Clip("c$it", 10, it.toLong()) }
        assertEquals(emptyList<String>(), CloudTts.evict(clips, maxClips = 5, maxBytes = 50))
        assertEquals(listOf("c2", "c1"), CloudTts.evict(clips, maxClips = 3, maxBytes = 1000))
        assertEquals(listOf("c1"), CloudTts.evict(clips, maxClips = 10, maxBytes = 45))
        // a clip bigger than the whole budget is never kept
        assertEquals(listOf("big"), CloudTts.evict(listOf(CloudTts.Clip("big", 100, 9), CloudTts.Clip("s", 5, 1)), 10, 50))
        // defaults: 200 clips, 20 MB
        val many = (1..205).map { CloudTts.Clip("m$it", 1000, it.toLong()) }
        assertEquals((1..5).map { "m$it" }.reversed(), CloudTts.evict(many))
        val heavy = (1..3).map { CloudTts.Clip("h$it", 8L * 1024 * 1024, it.toLong()) }
        assertEquals(listOf("h1"), CloudTts.evict(heavy))
    }

    @Test fun outcomes() {
        assertTrue(CloudTts.outcome(200, mp3) is CloudTts.Outcome.Audio)
        assertTrue(CloudTts.outcome(200, id3) is CloudTts.Outcome.Audio)
        // a captive portal's page is not played
        assertEquals(CloudTts.Outcome.Offline("bad reply"), CloudTts.outcome(200, "<html>login</html>".toByteArray()))
        assertEquals(CloudTts.Outcome.Offline("bad reply"), CloudTts.outcome(200, null))
        assertEquals(CloudTts.Outcome.Offline("offline"), CloudTts.outcome(null, null))
        assertEquals(CloudTts.Outcome.SignedOut, CloudTts.outcome(401, null, """{"error":"signin_required"}"""))
        assertEquals(CloudTts.Outcome.Offline("rate_limited"), CloudTts.outcome(429, null, """{"error":"rate_limited","reason":"daily_limit"}"""))
        assertEquals(CloudTts.Outcome.Offline("http 500"), CloudTts.outcome(500, null, "oops"))
    }

    @Test fun refusalsAreRememberedLikeTheTranscription() {
        val now = 1_000L
        val utc = 86_400_000L * 10 + 3_600_000L                  // 01:00 UTC
        assertEquals(now + CloudStt.SKIP_OFF_MS, CloudTts.skipUntil(404, null, now, utc))
        assertEquals(now + 23 * 3_600_000L, CloudTts.skipUntil(429, """{"error":"rate_limited","reason":"daily_limit"}""", now, utc))
        assertEquals(now + 23 * 3_600_000L, CloudTts.skipUntil(503, """{"error":"tts_unavailable","reason":"budget"}""", now, utc))
        assertEquals(0L, CloudTts.skipUntil(502, """{"error":"tts_unavailable","reason":"upstream"}""", now, utc))
        assertEquals(0L, CloudTts.skipUntil(null, null, now, utc))
    }

    @Test fun evictsClipsNotUsedForLong() {
        val clips = (1..5).map { CloudTts.Clip("c$it", 10, it.toLong()) }
        assertEquals(listOf("c2", "c1"), CloudTts.evict(clips, usedSince = 3))
        assertEquals(clips.map { it.name }.toSet(), CloudTts.evict(clips, usedSince = 100).toSet())
    }
}
