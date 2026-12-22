package org.oceanlive.nova.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.sin

class VoiceMachineTest {
    private fun go(s: VoiceState, vararg e: VoiceEvent) = e.fold(s) { a, b -> VoiceMachine.next(a, b) }

    @Test fun startAsksForWhatIsMissing() {
        assertEquals(VoiceState.NeedsModel(40), go(VoiceState.Idle, VoiceEvent.Start(true, false, 40)))
        assertEquals(VoiceState.NeedsPermission, go(VoiceState.Idle, VoiceEvent.Start(false, true, 40)))
        assertEquals(VoiceState.NeedsModel(40), go(VoiceState.Idle, VoiceEvent.Start(false, false, 40)))
        assertEquals(VoiceState.Listening(0f, ""), go(VoiceState.Idle, VoiceEvent.Start(true, true, 40)))
    }

    @Test fun aWholeUtterance() {
        val s = go(VoiceState.Idle, VoiceEvent.Start(true, true, 40), VoiceEvent.Level(0.5f), VoiceEvent.Partial("open"))
        assertEquals(VoiceState.Listening(0.5f, "open"), s)
        assertEquals(VoiceState.Listening(1f, "open"), go(s, VoiceEvent.Level(3f)))
        val t = go(s, VoiceEvent.EndOfSpeech)
        assertEquals(VoiceState.Thinking, t)
        assertEquals(VoiceState.Result("open media"), go(t, VoiceEvent.Recognized(" open media ")))
        assertEquals(VoiceState.Error(VoiceMachine.NOT_CAUGHT), go(t, VoiceEvent.Recognized("")))
        assertEquals(VoiceState.Idle, go(t, VoiceEvent.Recognized("x"), VoiceEvent.Cancel))
    }

    @Test fun busyStatesIgnoreStartAndRefresh() {
        val l = VoiceState.Listening(0.2f, "a")
        assertSame(l, go(l, VoiceEvent.Start(true, true, 40)))
        assertSame(l, go(l, VoiceEvent.Refresh(false, false, 40)))
        assertEquals(VoiceState.Downloading(30), go(VoiceState.Downloading(30), VoiceEvent.Start(true, true, 40)))
        assertEquals(VoiceState.Thinking, go(VoiceState.Thinking, VoiceEvent.DownloadProgress(5)))
    }

    @Test fun strayEventsChangeNothing() {
        assertEquals(VoiceState.Idle, go(VoiceState.Idle, VoiceEvent.Level(0.4f), VoiceEvent.Partial("x"), VoiceEvent.EndOfSpeech, VoiceEvent.Recognized("x")))
        assertEquals(VoiceState.Idle, go(VoiceState.Idle, VoiceEvent.DownloadDone))
    }

    @Test fun download() {
        val s = go(VoiceState.NeedsModel(40), VoiceEvent.DownloadProgress(0), VoiceEvent.DownloadProgress(150))
        assertEquals(VoiceState.Downloading(100), s)
        assertEquals(VoiceState.Idle, go(s, VoiceEvent.DownloadDone))
        assertEquals(VoiceState.Error("x"), go(s, VoiceEvent.Failed("x")))
        assertEquals(VoiceState.Downloading(10), go(VoiceState.Error("x"), VoiceEvent.DownloadProgress(10)))   // retry
        assertEquals(VoiceState.NeedsModel(40), go(VoiceState.Idle, VoiceEvent.ModelDeleted(40)))
    }

    @Test fun downloadFailureNeverEndsAListen() {
        val l = VoiceState.Listening(0.1f, "")
        assertSame(l, go(l, VoiceEvent.DownloadFailed("x")))
        assertEquals(VoiceState.Thinking, go(VoiceState.Thinking, VoiceEvent.DownloadFailed("x")))
        assertEquals(VoiceState.Error("x"), go(VoiceState.Downloading(20), VoiceEvent.DownloadFailed("x")))
    }

    @Test fun refreshAfterResult() {
        assertEquals(VoiceState.Idle, go(VoiceState.Result("x"), VoiceEvent.Refresh(true, true, 40)))
        assertEquals(VoiceState.NeedsPermission, go(VoiceState.Error("x"), VoiceEvent.Refresh(false, true, 40)))
    }
}

class EndOfSpeechTest {
    private val rate = 16000
    private val rnd = Random(1)

    private fun noise(ms: Int, amp: Int) = ShortArray(rate * ms / 1000) { (rnd.nextGaussian() * amp).toInt().coerceIn(-32768, 32767).toShort() }
    private fun tone(ms: Int, amp: Int, noiseAmp: Int = 0) = ShortArray(rate * ms / 1000) {
        (amp * sin(2 * PI * 220 * it / rate) + rnd.nextGaussian() * noiseAmp).toInt().coerceIn(-32768, 32767).toShort()
    }

    /** Feeds [pcm] in 100 ms chunks; returns (why it ended, at how many ms) or null. */
    private fun run(d: EndOfSpeech, vararg parts: ShortArray): Pair<EndOfSpeech.End, Int>? {
        val all = parts.fold(ShortArray(0)) { a, b -> a + b }
        var i = 0
        while (i < all.size) {
            val n = minOf(1600, all.size - i)
            val end = d.feed(all.copyOfRange(i, i + n))
            i += n
            if (end != null) return end to d.elapsedMs
        }
        return null
    }

    @Test fun endsAfterASecondOfSilence() {
        val r = run(EndOfSpeech(), noise(300, 30), tone(1000, 6000), noise(2000, 30))!!
        assertEquals(EndOfSpeech.End.SILENCE, r.first)
        assertEquals(2300, r.second)
    }

    @Test fun pausesShorterThanASecondDoNotEnd() {
        val d = EndOfSpeech()
        assertNull(run(d, noise(300, 30), tone(800, 6000), noise(700, 30), tone(800, 6000)))
        assertTrue(d.speechStarted)
    }

    @Test fun stopsAtSixSeconds() {
        assertEquals(EndOfSpeech.End.MAX_LENGTH to 6000, run(EndOfSpeech(), noise(200, 30), tone(8000, 6000)))
    }

    @Test fun nobodySpoke() {
        assertEquals(EndOfSpeech.End.NO_SPEECH to 4000, run(EndOfSpeech(), noise(5000, 30)))
    }

    @Test fun steadyFanNoiseIsNotSpeech() {
        // A loud HVAC hum (~-29 dBFS) the whole time, with speech on top: still ends on silence after the speech.
        val r = run(EndOfSpeech(), noise(500, 1200), tone(1200, 9000, 1200), noise(3000, 1200))!!
        assertEquals(EndOfSpeech.End.SILENCE, r.first)
        assertEquals(2700, r.second)
        assertEquals(EndOfSpeech.End.NO_SPEECH, run(EndOfSpeech(), noise(5000, 1200))!!.first)
    }

    @Test fun talkingTheMomentTheMicOpens() {
        // the first chunk is already speech: it must not become the noise floor
        val r = run(EndOfSpeech(), tone(700, 6000), noise(2000, 30))!!
        assertEquals(EndOfSpeech.End.SILENCE, r.first)
        assertEquals(1700, r.second)
    }

    @Test fun zerosAtStartDoNotSetTheFloor() {
        // a recorder warming up hands out zeros; a fan just above the always-quiet level must still end on silence
        val r = run(EndOfSpeech(), ShortArray(1600), noise(300, 300), tone(800, 6000, 300), noise(2000, 300))!!
        assertEquals(EndOfSpeech.End.SILENCE, r.first)
    }

    @Test fun loudFanFromTheStartEndsBeforeSixSeconds() {
        // a fan louder than the starting cap the whole time: taken for speech at first, then learnt as the floor
        val r = run(EndOfSpeech(), noise(8000, 2500))!!
        assertTrue("${r.first} at ${r.second}", r.second < 6000)
    }

    @Test fun levelMeter() {
        val d = EndOfSpeech()
        d.feed(ShortArray(1600))
        assertEquals(0f, d.level, 0f)
        d.feed(tone(100, 23170))      // ~-3 dBFS sine RMS -> near the top
        assertTrue(d.level > 0.85f)
        assertEquals(1f, VoiceAudio.peak(shortArrayOf(-32768)), 0f)
    }

    @Test fun micTestVerdicts() {
        assertFalse(VoiceAudio.judge(0f, 0f, "MIC").ok)
        assertTrue(VoiceAudio.judge(0.01f, 0.001f, "MIC").message.contains("quiet"))
        assertTrue(VoiceAudio.judge(0.3f, 0.05f, "VOICE_RECOGNITION").ok)
        assertEquals(-120f, MicTest(false, 0f, 0f, "", "").peakDb, 0f)
    }
}

class VoiceGrammarTest {
    @Test fun grammarJson() {
        assertEquals("[\"open media\",\"what's my range\",\"set temperature to 21\",\"[unk]\"]",
            VoiceGrammar.json(listOf("Open  Media", "What's my range?", "open media", "  ", "Set temperature to 21!")))
        assertEquals("[\"[unk]\"]", VoiceGrammar.json(emptyList()))
    }

    @Test fun readsVoskJson() {
        assertEquals("open media", VoiceGrammar.field("{\n  \"text\" : \"open media\"\n}", "text"))
        assertEquals("open", VoiceGrammar.field("{\n  \"partial\" : \"open\"\n}", "partial"))
        assertEquals("", VoiceGrammar.field("{\"partial\" : \"open\"}", "text"))
        assertEquals("", VoiceGrammar.field(null, "text"))
        assertEquals("open climate", VoiceGrammar.clean(" [unk] open  [unk] climate "))
    }
}

class VoiceModelTest {
    private fun tmp(): File = Files.createTempDirectory("voice").toFile()

    @Test fun sha256() {
        val f = File(tmp(), "a.bin").apply { writeText("abc") }
        val abc = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertEquals(abc, VoiceModel.sha256(f))
        assertTrue(VoiceModel.verify(f, abc.uppercase()))
        assertFalse(VoiceModel.verify(f, "00" + abc.drop(2)))
        assertFalse(VoiceModel.verify(f, ""))                    // every model is checked
        assertFalse(VoiceModel.verify(File(f.parentFile, "missing"), abc))
        assertEquals(64, VoiceModel.DEFAULT_SHA256.length)
    }

    @Test fun onlyCheckedHttpsModels() {
        assertTrue(VoiceModel.valid(VoiceModel.Config(VoiceModel.DEFAULT_URL, VoiceModel.DEFAULT_SHA256, 40, 71)))
        assertFalse(VoiceModel.valid(VoiceModel.Config("http://example.com/m.zip", VoiceModel.DEFAULT_SHA256, 40, 71)))
        assertFalse(VoiceModel.valid(VoiceModel.Config("https://example.com/m.zip", "", 40, 71)))
        assertFalse(VoiceModel.valid(VoiceModel.Config("https://example.com/m.zip", "abc", 40, 71)))
    }

    @Test fun downloadSizeCap() {
        val mb = 1024L * 1024
        assertEquals(48 * mb, VoiceModel.maxCopyBytes(40 * mb, -1))
        assertEquals(48 * mb, VoiceModel.maxCopyBytes(40 * mb, 39 * mb))
        assertEquals(48 * mb, VoiceModel.maxCopyBytes(40 * mb, 500 * mb))      // a server claiming far more gets no more
    }

    @Test(expected = java.io.IOException::class) fun unzipStopsAtTheSizeCap() {
        VoiceModel.unzip(ByteArrayInputStream(zip("m/am/final.mdl" to "x".repeat(5000))), tmp(), maxBytes = 1000)
    }

    @Test fun refusesZipSlip() {
        val root = tmp()
        assertNotNull(VoiceModel.safeEntry(root, "vosk-model/am/final.mdl"))
        assertNull(VoiceModel.safeEntry(root, "../evil"))
        assertNull(VoiceModel.safeEntry(root, "a/../../evil"))
        assertNull(VoiceModel.safeEntry(root, "/etc/passwd"))
        assertNull(VoiceModel.safeEntry(root, "C:\\x"))
    }

    private fun zip(vararg entries: Pair<String, String?>): ByteArray {
        val bo = ByteArrayOutputStream()
        ZipOutputStream(bo).use { z ->
            for ((name, body) in entries) { z.putNextEntry(ZipEntry(name)); body?.let { z.write(it.toByteArray()) }; z.closeEntry() }
        }
        return bo.toByteArray()
    }

    @Test fun unzipsAndFindsTheModel() {
        val root = tmp()
        VoiceModel.unzip(ByteArrayInputStream(zip("m/" to null, "m/am/final.mdl" to "x", "m/conf/model.conf" to "y", "m/README" to "r")), root)
        assertEquals(File(root, "m"), VoiceModel.findModelRoot(root))
        assertEquals("x", File(root, "m/am/final.mdl").readText())
        assertNull(VoiceModel.findModelRoot(tmp()))
    }

    @Test(expected = java.io.IOException::class) fun unzipStopsOnZipSlip() {
        VoiceModel.unzip(ByteArrayInputStream(zip("../evil" to "x")), tmp())
    }

    @Test fun aModelCutShortIsNotReady() {
        val dir = tmp()
        File(dir, "am").mkdirs()
        val f = File(dir, "am/final.mdl").apply { writeText("x".repeat(100)) }
        assertFalse(VoiceModel.intact(dir))                 // never finished
        VoiceModel.mark(dir)
        assertTrue(VoiceModel.intact(dir))
        f.writeText("")                                     // what a power cut can leave behind
        assertFalse(VoiceModel.intact(dir))
        // installed by an older version, which noted no size
        f.writeText("x"); File(dir, ".nova-ok").writeText("ok\n")
        assertTrue(VoiceModel.intact(dir))
    }

    @Test fun theModelStaysWhenAnotherAppComesToTheFront() {
        assertFalse(VoiceEngine.freesModel(20))             // TRIM_MEMORY_UI_HIDDEN
        assertFalse(VoiceEngine.freesModel(5))
        for (l in listOf(10, 15, 40, 60, 80)) assertTrue(VoiceEngine.freesModel(l))
    }
}
