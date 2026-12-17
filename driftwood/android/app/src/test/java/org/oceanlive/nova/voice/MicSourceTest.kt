package org.oceanlive.nova.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.ui.DriveCheck
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class MicSourceTest {
    @Test fun plainMicIsTriedBeforeTheVoiceSources() {
        val o = MicConfigs.ORDER
        assertEquals(listOf(MicConfigs.MIC_16K, MicConfigs.MIC_48K, MicConfigs.DEFAULT_16K, MicConfigs.VR_16K, MicConfigs.VC_16K), o)
        assertTrue(o.all { it.usable })
        // the experiment starts with Nova's own order, and its baseline includes what Nova used to open
        assertEquals(o, MicConfigs.EXPERIMENT.take(o.size))
        assertTrue(MicConfigs.VR_16K in MicConfigs.BASELINE)
    }

    @Test fun configIdsRoundTrip() {
        for (c in MicConfigs.EXPERIMENT.filter { it.usable }) assertEquals(c, MicConfig.parse(c.id))
        assertEquals("1:16000:1", MicConfigs.MIC_16K.id)
        assertEquals(MicConfig(Src.MIC, 16000, builtinMic = true), MicConfig.parse("1:16000:1:b"))
        assertNull(MicConfig.parse(null))
        assertNull(MicConfig.parse("junk"))
        assertNull(MicConfig.parse("1:44100:1"))          // not a rate Nova can use
        assertNull(MicConfig.parse("1:48000:2"))          // stereo is only for the experiment
        assertEquals("MIC 48 kHz", MicConfigs.MIC_48K.label)
    }

    @Test fun rememberedConfigFirstAndReprobeSkipsTheSilentOne() {
        assertEquals(MicConfigs.MIC_16K, MicChoice.first(null))
        assertEquals(MicConfigs.MIC_16K, MicChoice.first("garbage"))
        assertEquals(MicConfigs.DEFAULT_16K, MicChoice.first(MicConfigs.DEFAULT_16K.id))
        val r = MicChoice.reprobe(MicConfigs.MIC_16K)
        assertEquals(listOf(MicConfigs.MIC_48K, MicConfigs.DEFAULT_16K, MicConfigs.VR_16K, MicConfigs.VC_16K), r)
        // a remembered config outside the order (from the experiment) is re-probed against the whole order
        assertEquals(MicConfigs.ORDER, MicChoice.reprobe(MicConfig(Src.CAMCORDER, 48000)))
        assertEquals(MicConfigs.MIC_48K.id, MicChoice.remember(null, MicConfigs.MIC_48K))
        assertEquals("6:16000:1", MicChoice.remember("6:16000:1", null))         // nothing worked: keep the old choice
        assertEquals("6:16000:1", MicChoice.remember("6:16000:1", MicConfig(Src.MIC, 48000, 2)))  // never a stereo one
    }

    @Test fun judgingByRealSamples() {
        assertEquals(0, MicJudge.nonZero(ShortArray(1600)))
        assertFalse(MicJudge.live(0))
        assertFalse(MicJudge.live(MicJudge.MIN_NONZERO - 1))
        assertTrue(MicJudge.live(MicJudge.MIN_NONZERO))
        val noise = ShortArray(1600) { if (it % 3 == 0) 2 else -1 }     // a live mic's quiet noise floor
        assertTrue(MicJudge.live(MicJudge.nonZero(noise)))
    }

    @Test fun silenceWatch() {
        val w = SilenceWatch(16000, 400)
        val zero = ShortArray(1600)
        repeat(3) { assertEquals(SilenceWatch.Verdict.WAIT, w.feed(zero, zero.size)) }
        assertEquals(SilenceWatch.Verdict.SILENT, w.feed(zero, zero.size))              // 400 ms of zeros
        assertEquals(SilenceWatch.Verdict.SILENT, w.feed(ShortArray(1600) { 500 }, 1600)) // decided once

        val l = SilenceWatch(16000, 400)
        assertEquals(SilenceWatch.Verdict.WAIT, l.feed(zero, zero.size))                  // warm-up zeros
        assertEquals(SilenceWatch.Verdict.LIVE, l.feed(ShortArray(1600) { (it % 7 - 3).toShort() }, 1600))
    }

    @Test fun silenceWatchGivesTheWarmUpItsOwnTime() {
        val zero = ShortArray(1600)
        val noise = ShortArray(1600) { (it % 7 - 3).toShort() }
        // a recorder that warms up for 400 ms is still live (the default window is the warm-up plus the watch)
        val w = SilenceWatch()
        repeat(4) { assertEquals(SilenceWatch.Verdict.WAIT, w.feed(zero, zero.size)) }
        assertEquals(SilenceWatch.Verdict.LIVE, w.feed(noise, noise.size))
        // a path that stays silent is still caught, after warm-up + watch
        val s = SilenceWatch()
        val chunks = (MicJudge.WARMUP_MS + MicJudge.WATCH_MS + 99) / 100
        repeat(chunks - 1) { assertEquals(SilenceWatch.Verdict.WAIT, s.feed(zero, zero.size)) }
        assertEquals(SilenceWatch.Verdict.SILENT, s.feed(zero, zero.size))
    }

    private fun sine(freq: Double, rate: Int, n: Int, amp: Double = 10000.0) =
        ShortArray(n) { (amp * sin(2 * PI * freq * it / rate)).toInt().toShort() }

    private fun peakAfter(x: ShortArray, n: Int, skip: Int): Int { var m = 0; for (i in skip until n) m = maxOf(m, abs(x[i].toInt())); return m }

    @Test fun decimatorKeepsSpeechAndDropsWhatWouldFoldBack() {
        val d = Decimator3()
        val out = ShortArray(1600)
        // DC passes at unity gain, output is a third as long
        assertEquals(1600, d.process(ShortArray(4800) { 1000 }, 4800, out))
        assertEquals(1000.0, out[1599].toDouble(), 2.0)
        // 1 kHz passes
        d.reset()
        val n1 = d.process(sine(1000.0, 48000, 4800), 4800, out)
        assertEquals(1600, n1)
        assertTrue(peakAfter(out, n1, 100) in 9000..10500)
        // 20 kHz (would alias to 4 kHz) is almost gone
        d.reset()
        val n2 = d.process(sine(20000.0, 48000, 4800), 4800, out)
        assertTrue("got ${peakAfter(out, n2, 100)}", peakAfter(out, n2, 100) < 100)
    }

    @Test fun decimatorChunkEdgesMatchOneBlock() {
        val x = sine(700.0, 48000, 4800)
        val whole = ShortArray(1600); Decimator3().process(x, x.size, whole)
        val d = Decimator3()
        val parts = ShortArray(1600)
        var o = 0; var i = 0
        for (len in listOf(1000, 7, 1793, 2000)) {           // odd sizes, not multiples of 3
            val chunk = x.copyOfRange(i, i + len)
            val got = d.process(chunk, len, parts, o)
            assertTrue(got <= (len + 2) / 3)
            o += got; i += len
        }
        assertEquals(1600, o)
        assertTrue(whole.contentEquals(parts))
    }

    @Test fun pcmStatsStereoChannels() {
        val s = ShortArray(8) { if (it % 2 == 0) 0 else 3276 }      // left silent, right ~-20 dB
        val a = PcmStats(); val b = PcmStats()
        a.add(s, 0, 4, 2); b.add(s, 1, 4, 2)
        assertEquals(0, a.nonZero); assertEquals(4, b.nonZero)
        assertEquals(0.1f, b.peak, 0.001f)
    }

    private fun step(c: MicConfig, phase: Int, live: Boolean, opened: Boolean = true, started: Boolean = true) =
        MicStep(c, phase, opened, started, samples = if (started) 20000 else 0, nonZero = if (live) 15000 else 0,
            peak = if (live) 0.1f else 0f)

    @Test fun experimentVerdicts() {
        // gate A: everything silent until the mute is cleared, then the plain mic works
        val a = MicConfigs.BASELINE.map { step(it, 0, false) } +
            MicConfigs.EXPERIMENT.map { step(it, 1, it.source != Src.VOICE_RECOGNITION && it.source != Src.VOICE_COMMUNICATION) }
        assertEquals(MicConfigs.MIC_16K, MicReport.choose(a))
        assertTrue(MicReport.verdict(a, true).startsWith("The car mutes the microphone"))
        // gate B only: the plain mic works without touching the mute, voice recognition is silent
        val b = listOf(step(MicConfigs.VR_16K, 0, false), step(MicConfigs.MIC_16K, 0, true),
            step(MicConfigs.VR_16K, 1, false), step(MicConfigs.MIC_48K, 1, true))
        assertEquals(MicConfigs.MIC_48K, MicReport.choose(b))
        assertTrue(MicReport.verdict(b, false).contains("voice-recognition path is silent"))
        // only an unusable (stereo) path carries sound
        val c = listOf(step(MicConfigs.MIC_16K, 1, false), step(MicConfig(Src.MIC, 48000, 2), 1, true))
        assertNull(MicReport.choose(c))
        assertTrue(MicReport.verdict(c, true).startsWith("Only a path"))
        // a usable config outside Nova's order is still chosen when it is the only live one
        val d = listOf(step(MicConfigs.MIC_16K, 1, false), step(MicConfig(Src.CAMCORDER, 48000), 1, true))
        assertEquals(MicConfig(Src.CAMCORDER, 48000), MicReport.choose(d))
        // nothing opens / all silent
        assertTrue(MicReport.verdict(listOf(step(MicConfigs.MIC_16K, 1, false, started = false)), null).startsWith("No microphone path"))
        assertTrue(MicReport.verdict(listOf(step(MicConfigs.MIC_16K, 1, false)), true).startsWith("Every path was silent"))
        // the baseline never decides
        assertNull(MicReport.choose(listOf(step(MicConfigs.MIC_16K, 0, true))))
    }

    @Test fun experimentLines() {
        assertEquals("MIC 16 kHz: silent (all zeros)", MicReport.line(step(MicConfigs.MIC_16K, 1, false)))
        assertEquals("MIC 16 kHz: sound (peak -20 dB)", MicReport.line(step(MicConfigs.MIC_16K, 1, true)))
        assertEquals("VOICE_RECOGNITION 16 kHz: couldn't open or start (in use, or not supported)", MicReport.line(step(MicConfigs.VR_16K, 1, false, started = false)))
        assertEquals("MIC 16 kHz: couldn't open", MicReport.line(step(MicConfigs.MIC_16K, 1, false, opened = false, started = false)))
        val e = MicExperiment(emptyList(), true, true, 2, null, "")
        assertEquals("Microphone mute: on before, on after; the car muted it again 2× during the test.", e.muteLine)
        assertTrue(MicExperiment(emptyList(), false, null, 0, null, "").muteLine.contains("stayed clear"))
    }
}

class MicMuteTest {
    private val normal = MicMute.MODE_NORMAL
    private val inCall = MicMute.MODE_IN_CALL
    private val comm = MicMute.MODE_IN_COMMUNICATION

    @Test fun aMuteLeftOffForAnotherAppComesBackOnlyOnceItStops() {
        assertFalse(MicMute.deferredDue(pending = false, guardsOpen = 0, othersRecording = false))
        // the other app (a phone app, CarPlay's assistant) still records: it keeps the microphone
        assertFalse(MicMute.deferredDue(pending = true, guardsOpen = 0, othersRecording = true))
        // one of Nova's own captures is open: that guard owns the mute
        assertFalse(MicMute.deferredDue(pending = true, guardsOpen = 1, othersRecording = false))
        assertTrue(MicMute.deferredDue(pending = true, guardsOpen = 0, othersRecording = false))
    }

    @Test fun aCallIsAnyModeButNormalOrABusyPhone() {
        assertFalse(MicMute.inCall(normal, phoneIdle = true))
        assertTrue(MicMute.inCall(inCall, true))
        assertTrue(MicMute.inCall(comm, true))
        assertTrue(MicMute.inCall(MicMute.MODE_RINGTONE, true))
        assertTrue(MicMute.inCall(normal, phoneIdle = false))
        assertTrue(MicMute.inCall(normal, phoneIdle = true, callAudio = true))   // a call's voice or ring is playing
    }

    @Test fun callAudioIsTheCallsVoiceOrItsRing() {
        assertTrue(MicMute.callUsage(MicMute.USAGE_CALL))
        assertTrue(MicMute.callUsage(MicMute.USAGE_RING))
        assertFalse(MicMute.callUsage(1))            // media
        assertFalse(MicMute.callUsage(16))           // the assistant (Nova's own replies)
    }

    @Test fun recoverOnlyAFreshFlagFromThisBoot() {
        assertTrue(MicMute.recoverDue(savedBoot = 7, savedAt = 100_000, boot = 7, now = 120_000))
        assertFalse(MicMute.recoverDue(7, 100_000, 7, 100_000 + MicMute.RECOVER_MS + 1))   // too old
        assertFalse(MicMute.recoverDue(6, 100_000, 7, 120_000))                             // another boot
        assertFalse(MicMute.recoverDue(7, 100_000, 7, 5_000))                               // the clock went back: a reboot
    }

    @Test fun silenceDuringACallOrAStuckMuteIsNotProbed() {
        assertEquals(MicMute.OnSilence.CALL, MicMute.onSilence(call = true, clearFailed = true, mutedNow = true))
        assertEquals(MicMute.OnSilence.MUTED, MicMute.onSilence(false, clearFailed = true, mutedNow = true))
        assertEquals(MicMute.OnSilence.PROBE, MicMute.onSilence(false, clearFailed = true, mutedNow = false))
        assertEquals(MicMute.OnSilence.PROBE, MicMute.onSilence(false, clearFailed = false, mutedNow = true))
        assertEquals(MicMute.OnSilence.PROBE, MicMute.onSilence(false, false, null))
    }

    @Test fun clearOnlyWhenMutedAndNoCall() {
        assertTrue(MicMute.shouldClear(muted = true, mode = normal, inCall = false))
        assertFalse(MicMute.shouldClear(false, normal, false))           // nothing to do
        assertFalse(MicMute.shouldClear(true, inCall, true))             // never fight a call
        assertFalse(MicMute.shouldClear(true, comm, false))
        assertFalse(MicMute.shouldClear(true, normal, true))
    }

    @Test fun restoreOnlyWhatNovaClearedAndNeverAroundACall() {
        assertTrue(MicMute.shouldRestore(novaCleared = true, mutedNow = false, mode = normal, inCall = false, callSeen = false))
        assertFalse(MicMute.shouldRestore(false, false, normal, false, false))   // the mic wasn't muted: leave it
        assertFalse(MicMute.shouldRestore(true, true, normal, false, false))     // already muted again
        assertFalse(MicMute.shouldRestore(true, false, inCall, true, false))     // a call now
        assertFalse(MicMute.shouldRestore(true, false, comm, false, false))
        assertFalse(MicMute.shouldRestore(true, false, normal, true, false))
        assertFalse(MicMute.shouldRestore(true, false, normal, false, callSeen = true))  // a call came and went
    }

    private fun report(before: Boolean?, reMutes: Int = 0, failed: Boolean = false) =
        MicMute.Report(before, cleared = before == true, reMutes = reMutes, callSeen = false, clearFailed = failed, restored = true, mutedAfter = before)

    @Test fun statusLines() {
        assertEquals(true to "muted by the car (Driftwood unmutes it while you talk)", MicMute.statusLine(true, false, true, null))
        assertTrue(MicMute.statusLine(true, false, true, report(true, 3)).second.contains("3×"))
        assertEquals(false, MicMute.statusLine(true, false, false, null).first)        // no permission to unmute
        assertEquals(false, MicMute.statusLine(true, false, true, report(true, failed = true)).first)
        assertEquals(true to "not muted", MicMute.statusLine(false, false, true, null))
        assertTrue(MicMute.statusLine(false, false, true, report(true)).second.startsWith("not muted now"))
        assertEquals(null, MicMute.statusLine(true, true, true, null).first)            // in a call
        assertTrue(MicMute.statusLine(true, true, true, null).second.startsWith("in a call"))
        assertEquals("mute state unknown", MicMute.statusLine(null, false, true, null).second)
        assertTrue(MicMute.statusLine(true, false, true, report(true, failed = true)).second.endsWith("Driftwood couldn't unmute it"))
        assertTrue(MicMute.statusLine(true, false, true, null, phoneKnown = false).second.contains("call state can't be read"))
        assertEquals("in a call (Driftwood leaves the microphone alone)", MicMute.statusLine(true, true, true, null, phoneKnown = false).second)
        val item = DriveCheck.muteLine(true, "muted by the car (Driftwood unmutes it while you talk)")
        assertEquals("Microphone mute", item.name)
        assertEquals(true, item.ok)
    }
}
