package org.oceanlive.nova.voice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The pure parts of opening the microphone (unit-tested in MicSourceTest): which capture configs to try and in what
 * order, how to tell a live microphone from one that only hands out zeros, the 48 kHz to 16 kHz decimator, and the
 * remembered config. The Android side is MicInput.kt.
 *
 * Why several configs: on some cars the voice-recognition source at 16 kHz is routed to an echo-cancel output that is
 * silent unless a call or the car's own assistant is running, while the plain MIC source reaches the cabin
 * microphone. A recorder that "started" proves nothing; only real samples do.
 */

/** Android's MediaRecorder.AudioSource numbers (kept here so the pure code needs no Android). */
object Src {
    const val DEFAULT = 0
    const val MIC = 1
    const val CAMCORDER = 5
    const val VOICE_RECOGNITION = 6
    const val VOICE_COMMUNICATION = 7
    const val UNPROCESSED = 9

    fun name(s: Int) = when (s) {
        DEFAULT -> "DEFAULT"; MIC -> "MIC"; CAMCORDER -> "CAMCORDER"; VOICE_RECOGNITION -> "VOICE_RECOGNITION"
        VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"; UNPROCESSED -> "UNPROCESSED"; else -> "SOURCE_$s"
    }
}

/**
 * One way to open the microphone: [source] (an AudioSource number), [rate] 16000 or 48000 (48 kHz is decimated to
 * 16 kHz in Nova), [channels] 1 or 2, and [builtinMic] to ask Android for the built-in mic device.
 */
data class MicConfig(val source: Int, val rate: Int, val channels: Int = 1, val builtinMic: Boolean = false) {
    /** Stable text for the preferences, e.g. "1:16000:1" or "1:16000:1:b". */
    val id: String get() = "$source:$rate:$channels" + if (builtinMic) ":b" else ""

    /** Short label for screens and logs, e.g. "MIC 48 kHz". */
    val label: String get() = Src.name(source) + " ${rate / 1000} kHz" +
        (if (channels == 2) " stereo" else "") + (if (builtinMic) " (built-in mic)" else "")

    /** Nova's recogniser can use it: mono at 16 kHz, or mono at 48 kHz decimated 3:1. */
    val usable: Boolean get() = channels == 1 && (rate == 16000 || rate == 48000)

    companion object {
        fun parse(id: String?): MicConfig? {
            val p = id?.split(':') ?: return null
            if (p.size !in 3..4) return null
            val c = MicConfig(p[0].toIntOrNull() ?: return null, p[1].toIntOrNull() ?: return null,
                p[2].toIntOrNull() ?: return null, p.getOrNull(3) == "b")
            return c.takeIf { it.usable }
        }
    }
}

/** The order Nova tries, and the longer list the "Test microphone" experiment runs. */
object MicConfigs {
    val MIC_16K = MicConfig(Src.MIC, 16000)
    val MIC_48K = MicConfig(Src.MIC, 48000)
    val DEFAULT_16K = MicConfig(Src.DEFAULT, 16000)
    val VR_16K = MicConfig(Src.VOICE_RECOGNITION, 16000)
    val VC_16K = MicConfig(Src.VOICE_COMMUNICATION, 16000)

    /** Plain mic first (it reaches the cabin microphone); the voice sources last (they may be a silent echo-cancel output). */
    val ORDER = listOf(MIC_16K, MIC_48K, DEFAULT_16K, VR_16K, VC_16K)

    /** Phase 0 of the test: the microphone mute left as it is (what Nova used to open, then the plain mic). */
    val BASELINE = listOf(VR_16K, MIC_16K, MIC_48K)

    /** Phase 1 of the test, with the mute cleared: Nova's order, then other paths worth knowing about. */
    val EXPERIMENT = ORDER + listOf(
        MicConfig(Src.VOICE_RECOGNITION, 48000),
        MicConfig(Src.VOICE_COMMUNICATION, 48000),
        MicConfig(Src.MIC, 48000, channels = 2),
        MicConfig(Src.MIC, 16000, builtinMic = true),
        MicConfig(Src.CAMCORDER, 48000),
        MicConfig(Src.UNPROCESSED, 16000),
    )
}

/** Which config to open, and what to remember. */
object MicChoice {
    /** The instant path: the remembered config if there is one, otherwise the first in [MicConfigs.ORDER]. */
    fun first(rememberedId: String?): MicConfig = MicConfig.parse(rememberedId) ?: MicConfigs.ORDER.first()

    /** After [silent] handed out only zeros: the rest of the order, the silent one left out. */
    fun reprobe(silent: MicConfig): List<MicConfig> = MicConfigs.ORDER.filter { it != silent }

    /** What to keep in the preferences after a probe: the winner, or the old choice when nothing worked. */
    fun remember(old: String?, winner: MicConfig?): String? = winner?.takeIf { it.usable }?.id ?: old
}

/** Tells a live microphone from one that only hands out digital silence. */
object MicJudge {
    /** The first part of every recording is ignored when judging: recorders hand out zeros while they warm up. */
    const val WARMUP_MS = 250
    /** How much audio after the warm-up a probe judges. */
    const val PROBE_MS = 300
    /** On the instant path, the remembered config is trusted unless this much audio after the warm-up is all zeros. */
    const val WATCH_MS = 400
    /** A live mic's noise floor gives many non-zero samples; a silent path gives exactly zero. A few is enough. */
    const val MIN_NONZERO = 4

    fun nonZero(pcm: ShortArray, n: Int = pcm.size): Int { var c = 0; for (i in 0 until n) if (pcm[i].toInt() != 0) c++; return c }

    fun live(nonZero: Int): Boolean = nonZero >= MIN_NONZERO
}

/**
 * Watches the start of the instant mic: [Verdict.LIVE] as soon as real samples arrive, [Verdict.SILENT] if the whole
 * window was zeros, else [Verdict.WAIT]. The window is the warm-up plus [MicJudge.WATCH_MS], so a recorder that hands
 * out zeros while it warms up still gets as long as a probe does.
 */
class SilenceWatch(sampleRate: Int = VoiceAudio.SAMPLE_RATE, windowMs: Int = MicJudge.WARMUP_MS + MicJudge.WATCH_MS) {
    enum class Verdict { WAIT, LIVE, SILENT }
    private val window = sampleRate.toLong() * windowMs / 1000
    private var samples = 0L
    private var nonZero = 0
    var verdict = Verdict.WAIT; private set

    fun feed(pcm: ShortArray, n: Int): Verdict {
        if (verdict != Verdict.WAIT || n <= 0) return verdict
        nonZero += MicJudge.nonZero(pcm, n)
        samples += n
        verdict = when {
            MicJudge.live(nonZero) -> Verdict.LIVE
            samples >= window -> Verdict.SILENT
            else -> Verdict.WAIT
        }
        return verdict
    }
}

/**
 * 48 kHz to 16 kHz: a windowed-sinc low-pass (cut-off ~7 kHz, so nothing above 8 kHz folds back into speech), then
 * every third sample. Keeps its history between chunks, so chunk edges leave no clicks.
 */
class Decimator3(taps: Int = 47, cutoffHz: Double = 7000.0, inRate: Int = 48000) {
    private val h: DoubleArray
    private val hist: DoubleArray
    private var pos = 0
    private var phase = 0

    init {
        val fc = cutoffHz / inRate
        val m = (taps - 1) / 2.0
        h = DoubleArray(taps) { k ->
            val x = k - m
            val sinc = if (x == 0.0) 2 * fc else sin(2 * PI * fc * x) / (PI * x)
            sinc * (0.54 - 0.46 * cos(2 * PI * k / (taps - 1)))
        }
        val sum = h.sum()
        for (i in h.indices) h[i] /= sum                 // unity gain at DC
        hist = DoubleArray(taps)
    }

    /** Feeds [n] samples of [input]; writes the 16 kHz samples to [out] and returns how many (at most ceil(n / 3)). */
    fun process(input: ShortArray, n: Int, out: ShortArray, outOff: Int = 0): Int {
        var o = outOff
        val len = h.size
        for (i in 0 until n) {
            hist[pos] = input[i].toDouble()
            pos = (pos + 1) % len
            if (phase == 0) {
                var acc = 0.0
                var j = pos                               // oldest sample first
                for (k in 0 until len) { acc += h[k] * hist[j]; j++; if (j == len) j = 0 }
                out[o++] = acc.toInt().coerceIn(-32768, 32767).toShort()
            }
            phase = (phase + 1) % 3
        }
        return o - outOff
    }

    fun reset() { hist.fill(0.0); pos = 0; phase = 0 }
}

/** What one step of the "Test microphone" experiment found. */
data class MicStep(
    val config: MicConfig,
    /** 0: microphone mute left as it was; 1: Nova had cleared the mute. */
    val phase: Int,
    val opened: Boolean,
    val started: Boolean,
    /** Samples judged (after the warm-up). */
    val samples: Int = 0,
    val nonZero: Int = 0,
    val peak: Float = 0f,
    val rms: Float = 0f,
    val readErrors: Int = 0,
    /** Second channel's peak, for a stereo step. */
    val peak2: Float? = null,
    /** The device Android routed it to, e.g. "built-in mic", or "". */
    val routed: String = "",
    /** The step hit its deadline ([MicPlan.STEP_DEADLINE_MS]) while opening or before any sound came: skipped. */
    val timedOut: Boolean = false,
) {
    val live: Boolean get() = opened && started && MicJudge.live(nonZero)
}

/** Plain-English results for the experiment (shown in Settings, Voice). */
object MicReport {
    fun line(s: MicStep): String {
        val what = when {
            s.timedOut && s.samples == 0 -> "timed out (the car's audio didn't answer), skipped"
            !s.opened -> "couldn't open"
            !s.started -> "couldn't open or start (in use, or not supported)"
            s.samples == 0 -> "sent nothing" + if (s.readErrors > 0) " (${s.readErrors} read errors)" else ""
            !s.live -> "silent (all zeros)"
            s.peak < 0.002f -> "sound, very faint (${db(s.peak)})"
            else -> "sound (peak ${db(s.peak)})" + (s.peak2?.let { ", 2nd channel ${db(it)}" } ?: "")
        }
        return "${s.config.label}: $what"
    }

    private fun db(x: Float) = "%.0f dB".format(java.util.Locale.ROOT, VoiceAudio.dbfs(x))

    /** The config Nova should use: the first live usable one with the mute cleared, in Nova's order first. */
    fun choose(steps: List<MicStep>): MicConfig? {
        val live = steps.filter { it.phase == 1 && it.live && it.config.usable }.map { it.config }
        return MicConfigs.ORDER.firstOrNull { it in live } ?: live.firstOrNull()
    }

    /** One sentence summing it up. */
    fun verdict(steps: List<MicStep>, mutedBefore: Boolean?): String {
        val chosen = choose(steps)
        val baselineLive = steps.any { it.phase == 0 && it.live }
        val unmutedLive = steps.any { it.phase == 1 && it.live }
        val vrLive = steps.any { it.phase == 1 && it.live && (it.config.source == Src.VOICE_RECOGNITION || it.config.source == Src.VOICE_COMMUNICATION) && it.config.rate == 16000 }
        return when {
            chosen != null && !baselineLive && mutedBefore == true ->
                "The car mutes the microphone; it works once Driftwood unmutes it. Driftwood will use ${chosen.label}."
            chosen != null && !vrLive && chosen.source != Src.VOICE_RECOGNITION ->
                "The microphone works with ${chosen.label} (the voice-recognition path is silent). Driftwood will use it."
            chosen != null -> "The microphone works. Driftwood will use ${chosen.label}."
            unmutedLive -> "Only a path Driftwood can't use carried sound. Send the report from the Drive check."
            steps.none { it.started } -> "No microphone path could be opened. Another app (Alexa, a call) may hold it."
            else -> "Every path was silent, even with the mute cleared. Driftwood has no way to reach the microphone on this car."
        }
    }
}

/**
 * How the "Test microphone" experiment runs (pure, MicSourceTest). Quick (the default): the config Nova would open
 * first, then, with the mute cleared, that one first and the others only until one usable config has sound. "Test all":
 * every config in both phases. Every step has a hard deadline, opening included, so a config that hangs in the car's
 * audio layer is marked "timed out" and skipped instead of stalling the test.
 */
object MicPlan {
    /** One step, opening included. */
    const val STEP_DEADLINE_MS = 2_500L
    /** Audio recorded per step (the first [MicJudge.WARMUP_MS] not judged); fits inside the deadline. */
    const val STEP_MS = 1_200

    fun baseline(preferred: MicConfig, all: Boolean): List<MicConfig> = if (all) MicConfigs.BASELINE else listOf(preferred)

    fun experiment(preferred: MicConfig, all: Boolean): List<MicConfig> =
        if (all) MicConfigs.EXPERIMENT else listOf(preferred) + MicConfigs.EXPERIMENT.filter { it != preferred }

    /** Quick mode stops once a usable config has sound with the mute cleared. */
    fun done(steps: List<MicStep>, all: Boolean): Boolean = !all && steps.any { it.phase == 1 && it.live && it.config.usable }

    /** Time left of a step that started at [startedAt] ([now] now), never negative. */
    fun left(startedAt: Long, now: Long, deadlineMs: Long = STEP_DEADLINE_MS): Long = (startedAt + deadlineMs - now).coerceAtLeast(0L)
}

/** Plain statistics over a run of samples (for a step). */
internal class PcmStats {
    var samples = 0; private set
    var nonZero = 0; private set
    var peak = 0f; private set
    private var sumSq = 0.0
    val rms: Float get() = if (samples == 0) 0f else sqrt(sumSq / samples).toFloat()

    fun add(pcm: ShortArray, off: Int, n: Int, stride: Int = 1) {
        var i = off
        var k = 0
        while (k < n) {
            val v = pcm[i].toInt()
            if (v != 0) nonZero++
            val a = (if (v < 0) -v else v) / 32768f
            if (a > peak) peak = a.coerceAtMost(1f)
            sumSq += (v / 32768.0) * (v / 32768.0)
            samples++
            i += stride; k++
        }
    }
}

/** The result of the "Test microphone" experiment. */
data class MicExperiment(
    val steps: List<MicStep>,
    /** isMicrophoneMute() before and after the test (null: couldn't read it). */
    val mutedBefore: Boolean?,
    val mutedAfter: Boolean?,
    /** Times the mute came back while the test kept it clear. */
    val reMutes: Int,
    /** The config Nova will use from now on, or null. */
    val chosen: MicConfig?,
    /** One sentence for the owner. */
    val verdict: String,
    /** The test didn't run (a call, no permission, the mic busy): [verdict] says why. */
    val refused: Boolean = false,
    val callStopped: Boolean = false,
) {
    /** The mute line: "Mute: on before, on after; the car muted it again 2× during the test." */
    val muteLine: String get() {
        fun w(b: Boolean?) = when (b) { true -> "on"; false -> "off"; null -> "unknown" }
        return "Microphone mute: ${w(mutedBefore)} before, ${w(mutedAfter)} after" +
            if (reMutes > 0) "; the car muted it again ${reMutes}× during the test." else "; it stayed clear during the test."
    }
}
