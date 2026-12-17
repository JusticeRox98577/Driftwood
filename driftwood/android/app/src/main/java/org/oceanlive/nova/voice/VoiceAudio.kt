package org.oceanlive.nova.voice

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Decides when an utterance is over, from 16-bit PCM chunks: after ~1 s of silence following speech, after [maxMs] in
 * all, or after [noSpeechMs] with no speech at all. The speech threshold follows the cabin's noise floor (fan, road), so
 * a steady HVAC hum does not count as speech. Pure (no Android), unit-tested on synthetic PCM.
 */
class EndOfSpeech(
    private val sampleRate: Int = VoiceAudio.SAMPLE_RATE,
    private val silenceMs: Int = 1000,
    private val maxMs: Int = 6000,
    private val noSpeechMs: Int = 4000,
    /** RMS (0..1) that always counts as quiet, whatever the floor. ~-46 dBFS. */
    private val minSpeechRms: Float = 0.005f,
    /** Speech must be this many times louder than the noise floor (3x = ~+9.5 dB). */
    private val overFloor: Float = 3f,
    /** The highest starting noise floor (~-34 dBFS, a loud fan); louder first chunks are taken as speech. */
    private val maxStartFloor: Float = 0.02f,
) {
    enum class End { SILENCE, MAX_LENGTH, NO_SPEECH }

    private companion object {
        const val START_CHUNKS = 3
        const val MIN_REAL_RMS = 1e-4f
        const val FAST_RISE_AFTER_MS = 1500
    }

    private var samples = 0L
    private var silentSamples = 0L
    private var floor = -1f
    /** Chunks (loud enough to be real audio) that set the starting floor: the quietest of the first [START_CHUNKS]. */
    private var calibrated = 0
    /** The starting floor was capped at [maxStartFloor]: speech from the first moment, or a loud fan. */
    private var capped = false
    /** How long "speech" has gone on without a break, in samples. */
    private var speechRun = 0L
    var speechStarted = false; private set
    /** The last chunk's loudness for a meter, 0..1 (-60..0 dBFS). */
    var level = 0f; private set
    val elapsedMs get() = (samples * 1000 / sampleRate).toInt()

    /** Feeds [n] samples of [pcm]; returns why the utterance has ended, or null to keep listening. */
    fun feed(pcm: ShortArray, n: Int = pcm.size): End? {
        if (n <= 0) return null
        val rms = VoiceAudio.rms(pcm, n)
        level = VoiceAudio.meter(rms)
        // Digital silence (a recorder warming up hands out zeros) never sets the floor: it would make every fan hum speech.
        val real = rms >= MIN_REAL_RMS
        val wasCalibrated = calibrated >= START_CHUNKS
        if (real && !wasCalibrated) {
            // The starting floor: the quietest of the first few chunks, capped, so a driver who talks the moment the mic
            // opens does not make their own voice the "noise".
            val start = minOf(rms, maxStartFloor)
            if (rms > maxStartFloor && (floor < 0f || floor >= maxStartFloor)) capped = true
            if (rms <= maxStartFloor) capped = false
            floor = if (floor < 0f) start else minOf(floor, start)
            calibrated++
        }
        val speech = rms > max(minSpeechRms, floor.coerceAtLeast(0f) * overFloor)
        speechRun = if (speech) speechRun + n else 0L
        if (real && wasCalibrated) {
            // The floor drops at once to quieter audio and rises only slowly, so speech does not lift it much; faster
            // after 1.5 s of unbroken "speech" when the start was capped (that is a loud fan, not a voice).
            val rise = when {
                !speech -> 0.05f
                capped && speechRun * 1000 >= FAST_RISE_AFTER_MS.toLong() * sampleRate -> 0.01f
                else -> 0.002f
            }
            floor = if (rms < floor) rms else floor + (rms - floor) * rise
        }
        samples += n
        if (speech) { speechStarted = true; silentSamples = 0 } else if (speechStarted) silentSamples += n
        return when {
            speechStarted && silentSamples * 1000 >= silenceMs.toLong() * sampleRate -> End.SILENCE
            samples * 1000 >= maxMs.toLong() * sampleRate -> End.MAX_LENGTH
            !speechStarted && samples * 1000 >= noSpeechMs.toLong() * sampleRate -> End.NO_SPEECH
            else -> null
        }
    }
}

/** Result of the microphone self-test ("Test microphone" in Settings). */
data class MicTest(
    val ok: Boolean,
    /** Loudest sample, 0..1 of full scale. */
    val peak: Float,
    /** Average loudness, 0..1. */
    val rms: Float,
    /** The capture source used ("VOICE_RECOGNITION" or "MIC"), or "" when the microphone did not open. */
    val source: String,
    /** A sentence for the driver. */
    val message: String,
) {
    val peakDb: Float get() = VoiceAudio.dbfs(peak)
}

object VoiceAudio {
    const val SAMPLE_RATE = 16000

    fun rms(pcm: ShortArray, n: Int = pcm.size): Float {
        if (n <= 0) return 0f
        var sum = 0.0
        for (i in 0 until n) { val v = pcm[i] / 32768.0; sum += v * v }
        return sqrt(sum / n).toFloat()
    }

    fun peak(pcm: ShortArray, n: Int = pcm.size): Float {
        var m = 0
        for (i in 0 until n) { val v = pcm[i].toInt(); val a = if (v < 0) -v else v; if (a > m) m = a }
        return (m / 32768f).coerceAtMost(1f)
    }

    fun dbfs(x: Float): Float = if (x <= 1e-6f) -120f else (20 * log10(x.toDouble())).toFloat()

    /** -60..0 dBFS mapped to 0..1, for a level meter. */
    fun meter(rms: Float): Float = ((dbfs(rms) + 60f) / 60f).coerceIn(0f, 1f)

    /** Judges a self-test recording from its [peak] and [rms] (0..1). */
    fun judge(peak: Float, rms: Float, source: String): MicTest = when {
        peak < 0.001f -> MicTest(false, peak, rms, source,
            "No sound at all. The microphone may be muted (during a call) or held by another app such as Alexa.")
        peak < 0.02f -> MicTest(true, peak, rms, source,
            "The microphone works but is very quiet (peak %.0f dB). Speak up or move closer.".format(dbfs(peak)))
        peak >= 0.99f -> MicTest(true, peak, rms, source, "The microphone works but clips (too loud).")
        else -> MicTest(true, peak, rms, source, "The microphone works (peak %.0f dB).".format(dbfs(peak)))
    }
}

/** Builds the constrained Vosk grammar and reads Vosk's JSON answers. Pure, unit-tested. */
object VoiceGrammar {
    const val UNK = "[unk]"

    /** One phrase in the form the model's lexicon uses: lower case letters, digits and apostrophes, single spaces. */
    fun normalize(phrase: String): String =
        phrase.lowercase().replace(Regex("[^a-z0-9' ]+"), " ").trim().replace(Regex("\\s+"), " ")

    /** The grammar JSON for Vosk's Recognizer: the distinct phrases plus "[unk]" (anything else). */
    fun json(phrases: List<String>): String {
        val list = phrases.map(::normalize).filter { it.isNotEmpty() }.distinct() + UNK
        return list.joinToString(",", "[", "]") { "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" }
    }

    /** Removes "[unk]" and extra spaces from a recognised text. */
    fun clean(text: String): String = text.replace(UNK, " ").trim().replace(Regex("\\s+"), " ")

    /** The value of [key] ("text" or "partial") in one of Vosk's result JSON objects, or "". */
    fun field(json: String?, key: String): String {
        if (json == null) return ""
        val m = Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(json) ?: return ""
        return m.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\")
    }
}
