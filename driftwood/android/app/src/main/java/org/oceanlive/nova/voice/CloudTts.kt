package org.oceanlive.nova.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Pure parts of Nova's natural voice (POST /copilot/tts on the Ocean Live API; unit-tested in CloudTtsTest). No android.*.
 *
 * With "Natural voice (online)" on (Settings, Voice; default on) and the copilot on and signed in to Ocean Live
 * ([CloudVoice.wanted]), a reply Nova is about to say is sent as text to Ocean Live's server, which speaks it with Cloudflare Workers
 * AI and sends an MP3 back (the text is not stored there; short replies are cached as audio under a hash). Nova keeps
 * the clips on disk ([evict]: 200 clips, 20 MB, least recently used out), so "Okay." and "Opening Media." are spoken at
 * once the next time. A long reply (a copilot answer) is split into sentences ([parts]): the first is spoken as soon
 * as it arrives while the next is fetched. Offline, signed out, too slow ([timeoutMs]) or refused, the offline voice
 * (eSpeak) speaks instead (for the rest of the reply).
 */
object CloudTts {
    /** The server's limit on one request's text (413 too_long). */
    const val MAX_CHARS = 600
    /** Longest reply sent to the server at all (in parts); anything longer is left to the offline voice. */
    const val MAX_TEXT = 4_000
    /** A reply up to this long goes in one request (a command's reply, a short answer: one clip, cached whole). */
    const val ONE_PART = 160
    /** Each later part holds whole sentences up to this long. */
    const val PART_CHARS = 300
    /** Shortest wait for the server's clip before the offline voice speaks instead ([timeoutMs] adds to it). */
    const val TIMEOUT_MS = 4_000L
    /** The first part of a long reply grows past one sentence only while it is shorter than this. */
    const val FIRST_MIN = 40
    /** Longest wait for one clip, however long its text. */
    const val MAX_TIMEOUT_MS = 10_000L
    const val CONNECT_MS = 2_500
    /** Largest clip taken from the server (600 characters of speech is far less). */
    const val MAX_CLIP_BYTES = 2 * 1024 * 1024
    /** The on-disk cache. */
    const val CACHE_CLIPS = 200
    const val CACHE_BYTES = 20L * 1024 * 1024

    /** The voices the server offers (its TTS_VOICES), as (id, name for the picker). The first is the default. */
    val VOICES = listOf(
        "luna" to "Luna (warm)",
        "asteria" to "Asteria (bright)",
        "athena" to "Athena (calm)",
        "hera" to "Hera (smooth)",
        "orion" to "Orion (deep)",
        "apollo" to "Apollo (friendly)",
        "arcas" to "Arcas (relaxed)",
        "zeus" to "Zeus (strong)",
    )
    val DEFAULT_VOICE = VOICES.first().first

    /** A voice the server knows, else the default. */
    fun voice(id: String?): String = VOICES.firstOrNull { it.first == id?.trim()?.lowercase() }?.first ?: DEFAULT_VOICE

    /** The text as the server speaks and hashes it: control characters and runs of spaces become one space, trimmed. */
    fun clean(text: String): String = text.replace(Regex("[\\u0000-\\u001f\\u007f\\s]+"), " ").trim()

    /** Whether to ask the server: switched on, signed in, online, not told to wait, and a text it can take (in parts). */
    fun use(enabled: Boolean, signedIn: Boolean, offline: Boolean, skipping: Boolean, text: String): Boolean {
        val t = clean(text)
        return enabled && signedIn && !offline && !skipping && t.isNotEmpty() && t.length <= MAX_TEXT
    }

    /**
     * How long to wait for the clip of [chars] characters: the server makes the speech before sending it, and the
     * download over LTE grows with it. 4 s plus 6 ms a character, at most [MAX_TIMEOUT_MS].
     */
    fun timeoutMs(chars: Int): Long = minOf(MAX_TIMEOUT_MS, TIMEOUT_MS + 6L * chars.coerceAtLeast(0))

    /**
     * The reply as the requests to make, in order. Up to [ONE_PART] characters: one. Longer: the first sentence alone
     * (so speech starts quickly), then whole sentences grouped up to [PART_CHARS]. A sentence longer than that is cut
     * between words. Every part is at most [MAX_CHARS]. Pure.
     */
    fun parts(text: String): List<String> {
        val t = clean(text)
        if (t.isEmpty()) return emptyList()
        if (t.length <= ONE_PART) return listOf(t)
        val sentences = t.split(Regex("(?<=[.!?;:])\\s+")).filter { it.isNotBlank() }.flatMap { cut(it, PART_CHARS) }
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var first = true
        for (s in sentences) {
            // The first part is one sentence (more only while it is very short, say "Sure."), so speech starts soon.
            if (first && cur.isNotEmpty() && (cur.length >= FIRST_MIN || cur.length + 1 + s.length > PART_CHARS)) {
                out += cur.toString(); cur.clear(); first = false
            }
            if (!first && cur.isNotEmpty() && cur.length + 1 + s.length > PART_CHARS) { out += cur.toString(); cur.clear() }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(s)
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    /** [s] cut between words into pieces of at most [max] (a word longer than that is cut where it must be). */
    private fun cut(s: String, max: Int): List<String> {
        if (s.length <= max) return listOf(s)
        val out = ArrayList<String>()
        val cur = StringBuilder()
        for (w in s.split(' ')) {
            var word = w
            while (word.length > max) {
                if (cur.isNotEmpty()) { out += cur.toString(); cur.clear() }
                out += word.substring(0, max); word = word.substring(max)
            }
            if (cur.isNotEmpty() && cur.length + 1 + word.length > max) { out += cur.toString(); cur.clear() }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(word)
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    /** The request body: {"text": ..., "voice": ...}. */
    fun body(text: String, voice: String): String = JSONObject().put("text", clean(text)).put("voice", voice(voice)).toString()

    /** The clip's file name: the SHA-256 of voice and text (never the text itself), ".mp3". */
    fun fileName(voice: String, text: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest("${voice(voice)}|${clean(text)}".toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it) } + ".mp3"
    }

    /** One clip on disk, for [evict]. */
    data class Clip(val name: String, val bytes: Long, val lastUsed: Long)

    /** A clip not used for this long is deleted, however few there are. */
    const val MAX_AGE_MS = 30L * 24 * 3_600_000

    /**
     * The clips to delete so at most [maxClips] and [maxBytes] stay: the least recently used first, and every one last
     * used before [usedSince]. Pure.
     */
    fun evict(clips: List<Clip>, maxClips: Int = CACHE_CLIPS, maxBytes: Long = CACHE_BYTES, usedSince: Long = Long.MIN_VALUE): List<String> {
        val newestFirst = clips.sortedWith(compareByDescending<Clip> { it.lastUsed }.thenBy { it.name })
        val out = ArrayList<String>()
        var kept = 0; var bytes = 0L
        for (c in newestFirst) {
            if (c.lastUsed >= usedSince && kept < maxClips && bytes + c.bytes <= maxBytes) { kept++; bytes += c.bytes } else out += c.name
        }
        return out
    }

    /** What the server's answer means. */
    sealed interface Outcome {
        data class Audio(val bytes: ByteArray) : Outcome
        /** 401: the session is gone (forget the token, as /copilot does). */
        data object SignedOut : Outcome
        /** Anything else: the offline voice speaks. */
        data class Offline(val why: String) : Outcome
    }

    /** [code] null = no answer (offline, timeout). A 200 that isn't an MP3-looking clip is not played. */
    fun outcome(code: Int?, bytes: ByteArray?, body: String? = null): Outcome = when (code) {
        null -> Outcome.Offline("offline")
        200 -> if (bytes != null && looksLikeAudio(bytes)) Outcome.Audio(bytes) else Outcome.Offline("bad reply")
        401 -> Outcome.SignedOut
        else -> Outcome.Offline(runCatching { JSONObject(body ?: "").optString("error") }.getOrNull()?.takeIf { it.isNotEmpty() } ?: "http $code")
    }

    /** An MP3: an ID3 tag or an MPEG frame sync at the start. Guards against a captive portal's HTML page. */
    fun looksLikeAudio(b: ByteArray): Boolean = b.size >= 4 &&
        ((b[0] == 'I'.code.toByte() && b[1] == 'D'.code.toByte() && b[2] == '3'.code.toByte()) ||
            ((b[0].toInt() and 0xff) == 0xff && (b[1].toInt() and 0xe0) == 0xe0))

    /** Until when to skip the server after a refusal: as the copilot's transcription ([CloudStt.skipUntil]). */
    fun skipUntil(code: Int?, body: String?, nowMs: Long, utcMs: Long): Long = CloudStt.skipUntil(code, body, nowMs, utcMs)
}

/**
 * Android side of the natural voice: the cache, the request and the player. Used only by [VoiceTts.say] (the one speak
 * entry point: command confirmations, copilot answers, navigation prompts). Logs lengths, timings and the status only,
 * never the words.
 */
object CloudVoice {
    private const val TAG = "NovaVoiceTts"
    private const val PREFS = "voice"
    const val KEY_ON = "natural_voice"
    const val KEY_VOICE = "natural_voice_name"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var skipUntil = 0L
    @Volatile private var job: Job? = null
    @Volatile private var player: MediaPlayer? = null
    /** Bumped by every speak and stop: a late clip of an earlier reply is never played. */
    @Volatile private var generation = 0L

    private fun p(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun enabled(c: Context): Boolean = runCatching { p(c).getBoolean(KEY_ON, true) }.getOrDefault(true)
    fun setEnabled(c: Context, on: Boolean) {
        p(c).edit().putBoolean(KEY_ON, on).apply()
        if (!on) { VoiceTts.stop(); clearCache(c) }
    }
    fun voice(c: Context): String = CloudTts.voice(runCatching { p(c).getString(KEY_VOICE, null) }.getOrNull())
    fun setVoice(c: Context, id: String) = p(c).edit().putString(KEY_VOICE, CloudTts.voice(id)).apply()

    private fun offline(c: Context): Boolean = runCatching {
        val cm = c.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return true) ?: return true
        !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)

    private fun cacheDir(c: Context) = File(c.cacheDir, "tts").apply { mkdirs() }

    /**
     * Whether [text] would go to the server now (a cached clip is played even when it wouldn't). Only while the copilot
     * is on and signed in: with it off, no words leave the car.
     */
    fun wanted(c: Context, text: String): Boolean {
        val ready = runCatching { org.oceanlive.nova.copilot.Copilot.ready(c) }.getOrDefault(false)
        if (!enabled(c) || !ready) return false
        if (File(cacheDir(c), CloudTts.fileName(voice(c), text)).isFile) return true
        return CloudTts.use(true, true, offline(c), SystemClock.elapsedRealtime() < skipUntil, text)
    }

    val playing: Boolean get() = runCatching { player?.isPlaying == true }.getOrDefault(false)

    /**
     * Speaks [text] with the natural voice, part by part ([CloudTts.parts]): each part's cached clip, else the server's
     * within [CloudTts.timeoutMs]; the next part is fetched while one plays. [started] gets this speak's generation when playback starts, [done]
     * when the last part ends; [fallback] gets this speak's generation and the text not yet spoken when a part could not
     * be had or played (the offline voice then speaks it). None of them runs after [stop] or a newer speak. Returns the
     * generation, for [current].
     */
    fun speak(c: Context, text: String, started: (gen: Long) -> Unit, done: () -> Unit, fallback: (gen: Long, rest: String) -> Unit): Long {
        val app = c.applicationContext
        val parts = CloudTts.parts(text)
        val gen = synchronized(this) { stopPlayer(); job?.cancel(); ++generation }
        job = scope.launch {
            if (parts.isEmpty()) { fallback(gen, text); return@launch }
            val voice = voice(app)
            var next: Deferred<File?> = async { clip(app, parts[0], voice) }
            var startedOnce = false
            for (i in parts.indices) {
                val file = next.await()
                if (gen != generation) return@launch
                val rest = { parts.drop(i).joinToString(" ") }
                if (file == null) { fallback(gen, rest()); return@launch }
                if (i + 1 < parts.size) next = async { clip(app, parts[i + 1], voice) }
                when (play(file, gen, if (startedOnce) ({}) else ({ started(gen) }))) {
                    Played.FAILED -> { fallback(gen, rest()); return@launch }
                    Played.STOPPED -> return@launch
                    Played.DONE -> startedOnce = true
                }
            }
            if (gen == generation) done()
        }
        return gen
    }

    /** Whether [gen] is still the speak in charge (no [stop] or newer speak since). */
    fun current(gen: Long): Boolean = gen == generation

    /** One part's clip: from the cache, else from the server in time. Null: none (the offline voice speaks). */
    private suspend fun clip(c: Context, text: String, voice: String): File? {
        val t = SystemClock.elapsedRealtime()
        val file = File(cacheDir(c), CloudTts.fileName(voice, text))
        if (file.isFile && file.length() > 0) {
            file.setLastModified(System.currentTimeMillis())
            Log.i(TAG, "natural voice: ${text.length} chars, cached")
            return file
        }
        val ok = withTimeoutOrNull(CloudTts.timeoutMs(text.length)) { fetch(c, text, voice, file) } == true
        Log.i(TAG, "natural voice: ${text.length} chars, ${if (ok) "fetched" else "no clip, offline voice"} in ${SystemClock.elapsedRealtime() - t} ms")
        return if (ok) file else null
    }

    private val cacheLock = Any()

    /** Deletes the clips kept on the car (signed out, or the copilot or the natural voice switched off). One still being fetched is not kept either ([fetch]). */
    fun clearCache(c: Context) = synchronized(cacheLock) {
        runCatching { File(c.cacheDir, "tts").listFiles().orEmpty().forEach { it.delete() } }
        Unit
    }

    /** At start-up: clips not played for [CloudTts.MAX_AGE_MS] go, also when no new one is ever fetched again. Blocking. */
    fun trimOld(c: Context) = synchronized(cacheLock) {
        runCatching { trim(File(c.cacheDir, "tts")) }
        Unit
    }

    /** One request; the clip is written to [file] (then the cache is trimmed). False on any failure. */
    private suspend fun fetch(c: Context, text: String, voice: String, file: File): Boolean {
        val token = org.oceanlive.nova.copilot.Copilot.token(c) ?: return false
        var status = "?"
        val out = try {
            val bytes = org.oceanlive.nova.copilot.CopilotClient.postForBytes(c, "/copilot/tts", CloudTts.body(text, voice), token,
                accept = "audio/mpeg", maxBytes = CloudTts.MAX_CLIP_BYTES, readMs = CloudTts.timeoutMs(text.length).toInt(), connectMs = CloudTts.CONNECT_MS)
            status = "200"
            CloudTts.outcome(200, bytes)
        } catch (e: CancellationException) { throw e }
        catch (e: org.oceanlive.nova.copilot.CopilotClient.HttpError) {
            status = "${e.code}"
            val until = CloudTts.skipUntil(e.code, e.body, SystemClock.elapsedRealtime(), System.currentTimeMillis())
            if (until > 0) skipUntil = until
            CloudTts.outcome(e.code, null, e.body)
        } catch (e: IOException) { status = e.javaClass.simpleName; CloudTts.outcome(null, null) }
        catch (e: Exception) { status = e.javaClass.simpleName; CloudTts.Outcome.Offline(status) }
        if (out is CloudTts.Outcome.SignedOut) org.oceanlive.nova.copilot.Copilot.forgetToken(c)
        if (out !is CloudTts.Outcome.Audio) { Log.i(TAG, "natural voice: server $status"); return false }
        return runCatching {
            synchronized(cacheLock) {
                // Signed out or switched off while it was on its way: nothing is kept (clearCache has run).
                if (!enabled(c) || !org.oceanlive.nova.copilot.Copilot.ready(c) || org.oceanlive.nova.copilot.Copilot.token(c) != token) return false
                val tmp = File(file.parentFile, file.name + ".part")
                tmp.writeBytes(out.bytes)
                if (!tmp.renameTo(file)) { tmp.delete(); error("rename") }
                trim(file.parentFile!!)
            }
            true
        }.getOrDefault(false)
    }

    private fun trim(dir: File) {
        val clips = dir.listFiles { f -> f.isFile && f.name.endsWith(".mp3") }.orEmpty()
            .map { CloudTts.Clip(it.name, it.length(), it.lastModified()) }
        for (name in CloudTts.evict(clips, usedSince = System.currentTimeMillis() - CloudTts.MAX_AGE_MS)) File(dir, name).delete()
    }

    private enum class Played { DONE, STOPPED, FAILED }

    /**
     * Plays [file] as the assistant (music ducks, as for the offline voice) and waits until it ends. FAILED if it can't
     * start or breaks off (the clip is deleted, and the offline voice speaks instead). [started] runs outside this object's lock (it takes VoiceTts's), so the
     * two locks are never held in opposite orders.
     */
    private suspend fun play(file: File, gen: Long, started: () -> Unit): Played {
        val end = CompletableDeferred<Boolean>()            // whether it was played to its end
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener { end.complete(true) }
            mp.setOnErrorListener { _, _, _ -> end.complete(false); true }
            mp.prepare()
        } catch (e: Exception) {
            Log.w(TAG, "natural voice: can't play the clip (${e.javaClass.simpleName})")
            runCatching { mp.release() }
            file.delete()                                       // a broken clip is not kept
            return Played.FAILED
        }
        synchronized(this) {
            if (gen != generation) { runCatching { mp.release() }; return Played.STOPPED }
            player = mp
        }
        val whole = try {
            started()
            val on = try { synchronized(this) { if (player === mp) { mp.start(); true } else false } } catch (e: Exception) { false }
            // (a player that never reports its end must not keep the music low for ever)
            on && withTimeoutOrNull(runCatching { mp.duration }.getOrDefault(0).coerceIn(0, 300_000) + 10_000L) { end.await() } == true
        } finally {
            synchronized(this) { if (player === mp) player = null }
            runCatching { mp.release() }
        }
        if (gen != generation) return Played.STOPPED
        if (!whole) { Log.w(TAG, "natural voice: the clip broke off"); file.delete(); return Played.FAILED }
        return Played.DONE
    }

    private fun stopPlayer() {
        val mp = player ?: return
        player = null
        runCatching { mp.stop() }; runCatching { mp.release() }
    }

    /** Stops a clip being fetched or played; nothing of it runs afterwards. */
    fun stop() = synchronized(this) { generation++; job?.cancel(); job = null; stopPlayer() }
}
