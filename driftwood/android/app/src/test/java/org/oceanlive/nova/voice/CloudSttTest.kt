package org.oceanlive.nova.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSttTest {
    private fun le32(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or
        ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)
    private fun le16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun ascii(b: ByteArray, at: Int, n: Int) = String(b, at, n, Charsets.US_ASCII)

    @Test fun wavHeaderIsPcm16Mono16k() {
        val pcm = shortArrayOf(0, 1, -1, 0x1234, Short.MIN_VALUE, Short.MAX_VALUE)
        val w = CloudStt.wav(pcm)
        assertEquals(44 + 12, w.size)
        assertEquals("RIFF", ascii(w, 0, 4)); assertEquals(36 + 12, le32(w, 4)); assertEquals("WAVE", ascii(w, 8, 4))
        assertEquals("fmt ", ascii(w, 12, 4)); assertEquals(16, le32(w, 16))
        assertEquals(1, le16(w, 20)); assertEquals(1, le16(w, 22))
        assertEquals(16_000, le32(w, 24)); assertEquals(32_000, le32(w, 28))
        assertEquals(2, le16(w, 32)); assertEquals(16, le16(w, 34))
        assertEquals("data", ascii(w, 36, 4)); assertEquals(12, le32(w, 40))
        // little-endian samples
        assertEquals(0x34, w[44 + 6].toInt() and 0xFF); assertEquals(0x12, w[44 + 7].toInt() and 0xFF)
        assertEquals(0xFF, w[44 + 4].toInt() and 0xFF); assertEquals(0xFF, w[44 + 5].toInt() and 0xFF)
        assertEquals(0x00, w[44 + 8].toInt() and 0xFF); assertEquals(0x80, w[44 + 9].toInt() and 0xFF)
    }

    @Test fun wavOfAPrefixAndEmpty() {
        assertEquals(44 + 4, CloudStt.wav(shortArrayOf(1, 2, 3), 2).size)
        val e = CloudStt.wav(ShortArray(0))
        assertEquals(44, e.size); assertEquals(0, le32(e, 40)); assertEquals(36, le32(e, 4))
        // 30 s fits the server's ~1 MB limit
        assertTrue(CloudStt.wav(ShortArray(CloudStt.MAX_SAMPLES)).size <= 1_000_000)
    }

    private fun tone(ms: Int, amp: Int): ShortArray {
        val n = 16 * ms
        return ShortArray(n) { i -> (amp * kotlin.math.sin(2 * Math.PI * 300 * i / 16_000.0)).toInt().toShort() }
    }
    private fun noise(ms: Int, amp: Int, seed: Int = 1): ShortArray {
        val r = java.util.Random(seed.toLong())
        return ShortArray(16 * ms) { (r.nextInt(2 * amp + 1) - amp).toShort() }
    }

    @Test fun trimRemovesLeadingAndTrailingSilence() {
        val pcm = noise(1000, 40) + tone(800, 6000) + noise(1500, 40, 2)
        val r = CloudStt.speechRange(pcm)
        val pad = 16 * CloudStt.PAD_MS
        assertEquals(16 * 1000 - pad, r.first)
        assertEquals(16 * 1800 + pad - 1, r.last)
        assertEquals(16 * 800 + 2 * pad, CloudStt.trim(pcm).size)
    }

    @Test fun trimKeepsPauseInsideSpeechAndClampsAtEdges() {
        val pcm = tone(400, 5000) + noise(700, 30) + tone(400, 5000)
        val r = CloudStt.speechRange(pcm)
        assertEquals(0, r.first); assertEquals(pcm.size - 1, r.last)
    }

    @Test fun silenceAndNoiseOnlyTrimToNothing() {
        assertEquals(0, CloudStt.trim(ShortArray(16_000)).size)
        assertEquals(0, CloudStt.trim(noise(2000, 150)).size)            // under the absolute floor
        assertEquals(0, CloudStt.trim(ShortArray(100)).size)              // shorter than one frame
        // steady loud road noise is the floor, not speech: only the louder voice counts
        val pcm = noise(1000, 900) + tone(600, 8000) + noise(1000, 900, 3)
        val r = CloudStt.speechRange(pcm)
        assertTrue(r.first >= 16 * 1000 - 16 * CloudStt.PAD_MS - CloudStt.FRAME)
        assertTrue(r.last <= 16 * 1600 + 16 * CloudStt.PAD_MS + CloudStt.FRAME)
    }

    @Test fun trimKeepsSpeechInSteadyRoadNoise() {
        // Constant noise at half the speech level: the speech is only ~6 dB above the floor, and must not be lost.
        val pcm = noise(1000, 3000) + (tone(1500, 4250).zip(noise(1500, 3000, 4)) { a, b -> (a + b).toShort() }).toShortArray() +
            noise(1000, 3000, 5)
        val r = CloudStt.speechRange(pcm)
        assertTrue(!r.isEmpty())
        assertTrue(r.first <= 16 * 1000 && r.last >= 16 * 2500 - 1)
    }

    @Test fun trimNeverDropsWhatTheDetectorCalledSpeech() {
        // All speech, no silence around it (tap-to-stop or the 12 s limit): the floor is the speech itself.
        val pcm = tone(2000, 3000)
        assertEquals(0, CloudStt.trim(pcm).size)
        assertEquals(pcm.size, CloudStt.trim(pcm, speechHeard = true).size)
        // Nothing heard by the detector either: still nothing to send.
        assertEquals(0, CloudStt.trim(ShortArray(16_000), speechHeard = false).size)
        val b = PcmBuffer(cap = 16_000 * 3, initial = 16_000 * 3)
        b.add(pcm, pcm.size)
        assertEquals(pcm.size, b.trimmed(speechHeard = true).size)
    }

    @Test fun speechEndMs() {
        val pcm = noise(500, 40) + tone(1000, 6000) + noise(1000, 40, 2)
        assertEquals(1500L, CloudStt.speechEndMs(pcm))
        assertNull(CloudStt.speechEndMs(ShortArray(16_000)))
    }

    @Test fun skipUntilRemembersOffAndLimits() {
        val now = 1_000_000L
        val utc = 86_400_000L * 20_000 + 3_600_000L * 23     // 23:00 UTC
        assertEquals(now + CloudStt.SKIP_OFF_MS, CloudStt.skipUntil(404, """{"error":"not_found"}""", now, utc))
        assertEquals(now + 3_600_000L, CloudStt.skipUntil(429, """{"error":"rate_limited","reason":"daily_limit"}""", now, utc))
        assertEquals(now + 3_600_000L, CloudStt.skipUntil(429, """{"error":"rate_limited","reason":"network"}""", now, utc))
        assertEquals(now + CloudStt.SKIP_OFF_MS, CloudStt.skipUntil(429, """{"error":"rate_limited","reason":"not_enabled"}""", now, utc))
        assertEquals(now + 3_600_000L, CloudStt.skipUntil(503, """{"error":"stt_unavailable","reason":"budget"}""", now, utc))
        assertEquals(0L, CloudStt.skipUntil(503, """{"error":"stt_unavailable","reason":"upstream"}""", now, utc))
        assertEquals(0L, CloudStt.skipUntil(502, null, now, utc))
        assertEquals(0L, CloudStt.skipUntil(null, null, now, utc))
        assertEquals(0L, CloudStt.skipUntil(400, """{"error":"bad_audio"}""", now, utc))
    }

    @Test fun languageIsTheVoiceModelsEnglish() {
        assertEquals("en", CloudStt.LANGUAGE)
        assertEquals("?lang=en", CloudStt.query(CloudStt.LANGUAGE, null))
    }

    @Test fun fastPathRefusedWhenSpeechGoesOnPastTheGrammarsWords() {
        val parse = { t: String -> VoiceCommands.parse(t) }
        val words = listOf(Dictation.Word("open", 0.95, 0.5, 0.8), Dictation.Word("media", 0.95, 0.8, 1.2))
        assertTrue(Dictation.fastPath("open media", words, "", parse, speechEndMs = 1_400))
        assertEquals(false, Dictation.fastPath("open media", words, "", parse, speechEndMs = 3_000))
        // No times from Vosk, or no speech end: as before.
        assertTrue(Dictation.fastPath("open media", words.map { it.copy(end = -1.0) }, "", parse, speechEndMs = 3_000))
        assertTrue(Dictation.fastPath("open media", words, "", parse, speechEndMs = null))
        val parsed = Dictation.words("""{"result":[{"conf":0.9,"end":1.23,"start":0.81,"word":"open"}],"text":"open"}""")
        assertEquals(listOf(Dictation.Word("open", 0.9, 0.81, 1.23)), parsed)
    }

    @Test fun planByTrimmedLength() {
        assertEquals(CloudStt.Plan.NONE, CloudStt.plan(0))
        assertEquals(CloudStt.Plan.ON_CAR, CloudStt.plan(16 * 200))
        assertEquals(CloudStt.Plan.UPLOAD, CloudStt.plan(16 * 300))
        assertEquals(CloudStt.Plan.UPLOAD, CloudStt.plan(CloudStt.MAX_SAMPLES))
    }

    @Test fun outcomeOfServerReplies() {
        assertEquals(CloudStt.Outcome.Text("find a charger with coffee"),
            CloudStt.outcome(200, """{"text":"  find a charger\n with coffee ","ms":412}"""))
        assertEquals(CloudStt.Outcome.Text(""), CloudStt.outcome(200, """{"text":"","ms":90}"""))
        assertEquals(CloudStt.Outcome.Text(""), CloudStt.outcome(200, """{"text":null}"""))
        assertTrue(CloudStt.outcome(200, "not json") is CloudStt.Outcome.OnCar)
        assertTrue(CloudStt.outcome(200, """{"ms":1}""") is CloudStt.Outcome.OnCar)
        assertTrue(CloudStt.outcome(200, null) is CloudStt.Outcome.OnCar)
        assertEquals(CloudStt.Outcome.SignedOut, CloudStt.outcome(401, """{"error":"signin_required"}"""))
        assertEquals(CloudStt.Outcome.OnCar("disabled"), CloudStt.outcome(404, """{"error":"disabled"}"""))
        assertEquals(CloudStt.Outcome.OnCar("stt_unavailable"), CloudStt.outcome(503, """{"error":"stt_unavailable"}"""))
        assertEquals(CloudStt.Outcome.OnCar("http 502"), CloudStt.outcome(502, null))
        assertEquals(CloudStt.Outcome.OnCar("rate_limited"), CloudStt.outcome(429, """{"error":"rate_limited","reason":"daily"}"""))
        assertEquals(CloudStt.Outcome.OnCar("too_long"), CloudStt.outcome(413, """{"error":"too_long"}"""))
        assertEquals(CloudStt.Outcome.OnCar("bad_audio"), CloudStt.outcome(400, """{"error":"bad_audio"}"""))
        assertEquals(CloudStt.Outcome.OnCar("offline"), CloudStt.outcome(null, null))
        assertEquals(CloudStt.MAX_TEXT_CHARS, (CloudStt.outcome(200, """{"text":"${"a".repeat(900)}"}""") as CloudStt.Outcome.Text).text.length)
    }

    @Test fun queryString() {
        val dev = "0123456789abcdef0123456789ABCDEF"
        assertEquals("?lang=en&device=${dev.lowercase()}", CloudStt.query("en", dev))
        assertEquals("?device=${dev.lowercase()}", CloudStt.query("eng", dev))
        assertEquals("?lang=de", CloudStt.query("DE", "nothex"))
        assertEquals("", CloudStt.query(null, null))
        assertEquals("", CloudStt.query("e&", "x"))
    }

    @Test fun activeOnlyWhenOnAndSignedIn() {
        assertTrue(CloudStt.active(true, true))
        assertEquals(false, CloudStt.active(true, false))
        assertEquals(false, CloudStt.active(false, true))
    }

    @Test fun pcmBufferCapsAndClears() {
        val b = PcmBuffer(cap = 10)
        b.add(shortArrayOf(1, 2, 3, 4), 3)
        b.add(shortArrayOf(5, 6, 7, 8, 9, 10, 11, 12), 8)
        assertArrayEquals(shortArrayOf(1, 2, 3, 5, 6, 7, 8, 9, 10, 11), b.toArray())
        assertEquals(1L, b.dropped)
        b.add(shortArrayOf(13), 1)
        assertEquals(10, b.size); assertEquals(2L, b.dropped)
        b.clear()
        assertEquals(0, b.size); assertEquals(0, b.toArray().size)
        val big = PcmBuffer()
        repeat(400) { big.add(ShortArray(1600), 1600) }                  // 40 s offered
        assertEquals(CloudStt.MAX_SAMPLES, big.size)
    }

    @Test fun confidentCommandNeverUploadsAndQuestionsRouteFromServerText() {
        val parse = { t: String -> VoiceCommands.parse(t) }
        val sure = { t: String -> t.split(' ').map { Dictation.Word(it, 0.95) } }
        // A clear grammar command: the fast path, so the audio is never sent.
        assertTrue(Dictation.fastPath("open media", sure("open media"), "", parse))
        // Not confident: goes to transcription, whose text then decides.
        assertEquals(false, Dictation.fastPath("open media", "open media".split(' ').map { Dictation.Word(it, 0.6) }, "", parse))
        assertEquals(Dictation.Route.Ask("find a fast charger on my way that has coffee"),
            Dictation.route("find a fast charger", "find a fast charger on my way that has coffee", parse))
        // The server heard nothing: the grammar's words stand, as before.
        assertEquals(Dictation.Route.Command("open media", Dictation.Source.GRAMMAR), Dictation.route("open media", "", parse))
        assertEquals(Dictation.Route.Nothing, Dictation.route("", "", parse))
    }
}
