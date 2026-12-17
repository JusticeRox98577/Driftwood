package org.oceanlive.nova.voice

import org.json.JSONObject

/**
 * Pure parts of the copilot's server transcription (POST /copilot/stt on the Ocean Live API; unit-tested in
 * CloudSttTest). No android.*.
 *
 * With the copilot on and signed in, the car runs only its cheap grammar recogniser while the owner speaks and keeps
 * the utterance's 16 kHz mono PCM in memory ([PcmBuffer], at most [MAX_SECONDS] s). A command the grammar recognised
 * clearly runs at once and its audio is never sent. Anything else (a question, or a command the car isn't sure of) is trimmed of leading and trailing silence ([trim]), wrapped as a
 * WAV file ([wav]) and transcribed by the server; offline, on a 5xx, a timeout or a disabled server, the car decodes
 * the same buffered PCM with its own free Vosk recogniser instead ([outcome], [plan]).
 */
object CloudStt {
    const val SAMPLE_RATE = 16_000
    /** The server refuses more than 30 s (413 too_long). */
    const val MAX_SECONDS = 30
    const val MAX_SAMPLES = SAMPLE_RATE * MAX_SECONDS
    /** Less speech than this after trimming is not worth a round trip: the car decodes it itself (cheap). */
    const val MIN_UPLOAD_MS = 300
    /** Whole request, connect included. */
    const val TIMEOUT_MS = 8_000L
    /** Connecting gets less of [TIMEOUT_MS], so a dead or captive network falls back to the car quickly. */
    const val CONNECT_MS = 3_000
    /**
     * The language asked of the server: Nova's voice model, grammar and command parser are English (US) only, so the
     * transcript must be English too (whatever the car's locale; a locale's "fr" would ask the server for French).
     */
    const val LANGUAGE = "en"
    /** The longest transcript taken from the server (a copilot question is at most 500 characters). */
    const val MAX_TEXT_CHARS = 500

    // ---- WAV ----

    const val WAV_HEADER_BYTES = 44

    /** A canonical 44-byte RIFF/WAVE header + little-endian PCM16 mono at [rate] Hz for [pcm]'s first [n] samples. */
    fun wav(pcm: ShortArray, n: Int = pcm.size, rate: Int = SAMPLE_RATE): ByteArray {
        require(n in 0..pcm.size)
        val dataBytes = n * 2
        val out = ByteArray(WAV_HEADER_BYTES + dataBytes)
        var i = 0
        fun ascii(s: String) { for (ch in s) out[i++] = ch.code.toByte() }
        fun le32(v: Int) { out[i++] = v.toByte(); out[i++] = (v shr 8).toByte(); out[i++] = (v shr 16).toByte(); out[i++] = (v shr 24).toByte() }
        fun le16(v: Int) { out[i++] = v.toByte(); out[i++] = (v shr 8).toByte() }
        ascii("RIFF"); le32(36 + dataBytes); ascii("WAVE")
        ascii("fmt "); le32(16)
        le16(1)                 // PCM
        le16(1)                 // mono
        le32(rate)
        le32(rate * 2)          // byte rate: rate * channels * 2
        le16(2)                 // block align
        le16(16)                // bits per sample
        ascii("data"); le32(dataBytes)
        for (k in 0 until n) { val s = pcm[k].toInt(); out[i++] = s.toByte(); out[i++] = (s shr 8).toByte() }
        return out
    }

    // ---- silence trim ----

    /** Frames of 20 ms are judged loud or quiet. */
    const val FRAME = SAMPLE_RATE / 50
    /** A frame is speech when its RMS is above this (about -42 dBFS) ... */
    const val MIN_SPEECH_RMS = 260.0
    /**
     * ... and at least this many times the quiet frames' level (the cabin's noise floor). Low on purpose: in steady
     * road noise speech is often only a few dB above the floor, and trimming too much loses words.
     */
    const val NOISE_FACTOR = 1.8
    /** Kept on each side of the speech, so soft first and last sounds are not cut. */
    const val PAD_MS = 250

    /**
     * The sample range of [pcm] (first [n] samples) that holds speech, padded by [PAD_MS] on each side. Empty when no
     * frame is loud enough. Speech is judged against the utterance's own noise floor (its quietest fifth of frames).
     */
    fun speechRange(pcm: ShortArray, n: Int = pcm.size): IntRange {
        val loud = loudFrames(pcm, n) ?: return IntRange.EMPTY
        val pad = SAMPLE_RATE * PAD_MS / 1000
        val start = (loud.first * FRAME - pad).coerceAtLeast(0)
        val end = ((loud.last + 1) * FRAME + pad).coerceAtMost(n)
        return start until end
    }

    /** Where the speech in [pcm] (first [n] samples) ends, in ms from its start, without padding; null when none. */
    fun speechEndMs(pcm: ShortArray, n: Int = pcm.size): Long? = loudFrames(pcm, n)?.let { ms((it.last + 1) * FRAME) }

    /** The first and last frame loud enough to be speech (see [speechRange]); null when none is. */
    private fun loudFrames(pcm: ShortArray, n: Int): IntRange? {
        val frames = n / FRAME
        if (frames == 0) return null
        val rms = DoubleArray(frames) { f ->
            var sum = 0.0
            val from = f * FRAME
            for (k in from until from + FRAME) { val s = pcm[k].toDouble(); sum += s * s }
            kotlin.math.sqrt(sum / FRAME)
        }
        val floor = rms.sortedArray()[(frames - 1) / 5]
        val threshold = maxOf(MIN_SPEECH_RMS, floor * NOISE_FACTOR)
        val first = rms.indexOfFirst { it > threshold }
        if (first < 0) return null
        return first..rms.indexOfLast { it > threshold }
    }

    /**
     * [pcm] with leading and trailing silence removed (empty when nothing was said). With [speechHeard] (the
     * end-of-speech detector called it speech), the trim never throws the utterance away: when it finds no frame loud
     * enough against the noise floor (steady road noise, or speech with no silence around it), all of it is kept.
     */
    fun trim(pcm: ShortArray, n: Int = pcm.size, speechHeard: Boolean = false): ShortArray {
        val r = speechRange(pcm, n)
        return when {
            !r.isEmpty() -> pcm.copyOfRange(r.first, r.last + 1)
            speechHeard -> pcm.copyOf(n)
            else -> ShortArray(0)
        }
    }

    fun ms(samples: Int): Long = samples * 1000L / SAMPLE_RATE

    // ---- decisions ----

    /** What to do with the trimmed audio of an utterance the grammar couldn't settle. */
    enum class Plan { UPLOAD, ON_CAR, NONE }

    /** Nothing loud enough: nothing to transcribe. A very short sound: decoded on the car. Otherwise: the server. */
    fun plan(trimmedSamples: Int): Plan = when {
        trimmedSamples <= 0 -> Plan.NONE
        ms(trimmedSamples) < MIN_UPLOAD_MS -> Plan.ON_CAR
        else -> Plan.UPLOAD
    }

    /** What the server's answer means for the utterance. */
    sealed interface Outcome {
        /** The server's transcript ("" when nothing was said). */
        data class Text(val text: String) : Outcome
        /** 401: the session is gone; forget the token as /copilot does, and decode on the car. */
        data object SignedOut : Outcome
        /** Offline, timeout, disabled, rate limited, 5xx or a malformed reply: decode on the car. */
        data class OnCar(val why: String) : Outcome
    }

    /** [code] null = no HTTP answer (offline, connection or read failure, timeout). */
    fun outcome(code: Int?, body: String?): Outcome = when (code) {
        null -> Outcome.OnCar("offline")
        200 -> text(body)?.let { Outcome.Text(it) } ?: Outcome.OnCar("bad reply")
        401 -> Outcome.SignedOut
        else -> Outcome.OnCar(errorCode(body) ?: "http $code")
    }

    /** The "text" of a 200 reply {"text": "...", "ms": n}, cleaned; null when the reply isn't one. */
    fun text(body: String?): String? {
        if (body.isNullOrBlank()) return null
        val o = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (!o.has("text")) return null
        if (o.isNull("text")) return ""
        val t = o.opt("text") as? String ?: return null
        return t.replace(Regex("\\s+"), " ").trim().take(MAX_TEXT_CHARS)
    }

    private fun errorCode(body: String?): String? =
        runCatching { JSONObject(body ?: return null).optString("error").takeIf { it.isNotEmpty() } }.getOrNull()

    private fun reason(body: String?): String? =
        runCatching { JSONObject(body ?: return null).optString("reason").takeIf { it.isNotEmpty() } }.getOrNull()

    /** How long a server refusal is remembered when it says nothing will change soon (see [skipUntil]). */
    const val SKIP_OFF_MS = 60 * 60 * 1000L

    /**
     * Until when (elapsed-ms clock, [nowMs] now) to skip uploading after the server answered [code] with [body]; 0 =
     * don't skip. 404 (transcription switched off on the server): an hour. 429 for the account's or the network's
     * daily limit, or 503 "budget" (the month's audio is used up): until the next UTC day ([utcMs] is wall time now).
     * Other 429s (not enabled, blocked): an hour. Saves a pointless round trip, and the audio isn't sent for nothing.
     */
    fun skipUntil(code: Int?, body: String?, nowMs: Long, utcMs: Long): Long {
        val toNextUtcDay = 86_400_000L - Math.floorMod(utcMs, 86_400_000L)
        return when (code) {
            404 -> nowMs + SKIP_OFF_MS
            429 -> when (reason(body)) { "daily_limit", "network" -> nowMs + toNextUtcDay; else -> nowMs + SKIP_OFF_MS }
            503 -> if (reason(body) == "budget") nowMs + toNextUtcDay else 0L
            else -> 0L
        }
    }

    /** "?lang=en&device=<32 hex>": a part that isn't well formed is left out (the server treats both as optional). */
    fun query(language: String?, device: String?): String {
        val parts = ArrayList<String>()
        val lang = language?.lowercase()
        if (lang != null && Regex("[a-z]{2}").matches(lang)) parts += "lang=$lang"
        val dev = device?.lowercase()
        if (dev != null && Regex("[0-9a-f]{32}").matches(dev)) parts += "device=$dev"
        return if (parts.isEmpty()) "" else parts.joinToString("&", prefix = "?")
    }

    /** Whether the copilot path (no live dictation, server transcription) applies: switched on and signed in. */
    fun active(enabled: Boolean, signedIn: Boolean): Boolean = enabled && signedIn
}

/**
 * The utterance's PCM, in memory only, capped at [cap] samples (later audio is dropped). Never written anywhere.
 * [initial] samples are allocated up front (the whole utterance, normally), so [add] doesn't reallocate on the mic thread.
 */
class PcmBuffer(private val cap: Int = CloudStt.MAX_SAMPLES, initial: Int = CloudStt.SAMPLE_RATE * 4) {
    private var data = ShortArray(minOf(cap, initial))
    var size = 0; private set
    /** Samples dropped because the buffer was full. */
    var dropped = 0L; private set

    fun add(buf: ShortArray, n: Int) {
        val take = minOf(n, cap - size)
        if (take < n) dropped += (n - take)
        if (take <= 0) return
        if (size + take > data.size) {
            val old = data
            data = data.copyOf(minOf(cap, maxOf(size + take, data.size * 2)))
            old.fill(0)
        }
        System.arraycopy(buf, 0, data, size, take)
        size += take
    }

    fun toArray(): ShortArray = data.copyOf(size)

    /** [CloudStt.trim] of the buffer, without a full copy first. */
    fun trimmed(speechHeard: Boolean): ShortArray = CloudStt.trim(data, size, speechHeard)

    /** [CloudStt.speechEndMs] of the buffer. */
    fun speechEndMs(): Long? = CloudStt.speechEndMs(data, size)

    /** Forgets the audio (zeroed, so it doesn't linger in the heap). */
    fun clear() { data.fill(0); size = 0 }
}
