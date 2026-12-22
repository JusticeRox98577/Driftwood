package org.oceanlive.nova.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.os.SystemClock
import android.util.Log

/** Reading a chunk without ever hanging in the car's audio layer. Pure, unit-tested. */
internal object MicRead {
    /** No sample for this long: the recorder has died (a live one hands out some every few hundredths of a second). */
    const val STALL_MS = 2_000L

    /**
     * Calls [read] (offset, samples wanted; it never blocks) until [want] samples are in. Returns how many there are:
     * fewer only when the recorder failed or stalled meanwhile, and a negative error when it gave none at all.
     */
    fun fill(want: Int, now: () -> Long, sleep: (Long) -> Unit, read: (Int, Int) -> Int): Int {
        var got = 0
        var heard = now()
        while (got < want) {
            val n = read(got, want - got)
            if (n < 0) return if (got > 0) got else n
            if (n > 0) { got += n; heard = now(); continue }
            if (now() - heard >= STALL_MS) return if (got > 0) got else AudioRecord.ERROR
            sleep(10)
        }
        return got
    }
}

/**
 * An open microphone that always hands out 16 kHz mono, whatever config it was opened with (48 kHz is decimated).
 * Audio read while probing is pushed back and handed out first, so nothing the driver said is lost.
 */
class MicStream internal constructor(private val rec: AudioRecord, val config: MicConfig) {
    private val dec = if (config.rate == 48000) Decimator3() else null
    private var raw = ShortArray(0)
    private val queue = ArrayDeque<ShortArray>()

    /** Reads up to out.size samples at 16 kHz; negative on a recorder error, like AudioRecord.read. */
    fun read(out: ShortArray): Int {
        queue.removeFirstOrNull()?.let { a ->
            val n = minOf(a.size, out.size)
            System.arraycopy(a, 0, out, 0, n)
            if (n < a.size) queue.addFirst(a.copyOfRange(n, a.size))
            return n
        }
        if (dec == null) return fill(out, out.size)
        val want = out.size * 3
        if (raw.size < want) raw = ShortArray(want)
        val n = fill(raw, want)
        if (n <= 0) return n
        return dec.process(raw, n, out)
    }

    /** A whole chunk, as a blocking read gives; a recorder that hands out nothing any more is an error, not an endless wait. */
    private fun fill(b: ShortArray, want: Int): Int = MicRead.fill(want, SystemClock::elapsedRealtime, SystemClock::sleep) { at, n ->
        rec.read(b, at, n, AudioRecord.READ_NON_BLOCKING)
    }

    /** Hands [chunks] out again (in order) before reading the recorder. */
    internal fun pushBack(chunks: List<ShortArray>) { for (c in chunks.asReversed()) queue.addFirst(c) }

    /** The recorder's audio session (to tell Nova's own recording from other apps'), or -1. */
    val sessionId: Int get() = runCatching { rec.audioSessionId }.getOrDefault(-1)

    fun release() { runCatching { rec.stop() }; runCatching { rec.release() } }
}

/**
 * Opens the cabin microphone (pure decisions in MicSource.kt). The normal path opens the remembered config at once
 * (no added delay); VoiceEngine watches its first ~650 ms and calls [probe] only if they are all zeros.
 */
object MicInput {
    private const val TAG = "NovaMic"
    private const val PREFS = "voice"
    private const val KEY = "mic_config"
    private const val CHUNK = VoiceAudio.SAMPLE_RATE / 10

    fun remembered(c: Context): String? = runCatching { c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) }.getOrNull()

    fun remember(c: Context, cfg: MicConfig?) {
        val old = remembered(c)
        val id = MicChoice.remember(old, cfg) ?: return
        if (id != old) {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, id).apply()
            Log.i(TAG, "microphone config remembered: $id")
        }
    }

    /**
     * Opens and starts [cfg]; null if it can't be initialised or doesn't start. A SecurityException is passed on.
     * [onSession] gets the recorder's audio session before it starts (so a recording callback can tell it is Nova's).
     */
    internal fun openRecord(c: Context, cfg: MicConfig, onSession: (Int) -> Unit = {}): AudioRecord? = open(c, cfg, onSession).rec

    /** What [open] got: the started recorder, or null with [initialised] saying whether it got as far as starting. */
    internal class Opened(val rec: AudioRecord?, val initialised: Boolean)

    @SuppressLint("MissingPermission")
    private fun open(c: Context, cfg: MicConfig, onSession: (Int) -> Unit = {}): Opened {
        val mask = if (cfg.channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val min = AudioRecord.getMinBufferSize(cfg.rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        val bytes = maxOf(if (min > 0) min * 2 else 0, cfg.rate * cfg.channels * 2 * 2)    // >= 2 s, so a slow moment loses nothing
        val rec = try { AudioRecord(cfg.source, cfg.rate, mask, AudioFormat.ENCODING_PCM_16BIT, bytes) }
            catch (e: SecurityException) { throw e } catch (e: Exception) { Log.w(TAG, "AudioRecord(${cfg.label})", e); return Opened(null, false) }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return Opened(null, false) }
        if (cfg.builtinMic) runCatching {
            val dev = c.getSystemService(AudioManager::class.java)?.getDevices(AudioManager.GET_DEVICES_INPUTS)
                ?.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            if (dev != null) rec.setPreferredDevice(dev)
        }
        runCatching { onSession(rec.audioSessionId) }
        try { rec.startRecording() }
        catch (e: SecurityException) { rec.release(); throw e }
        catch (e: Exception) { Log.w(TAG, "startRecording(${cfg.label})", e) }
        if (runCatching { rec.recordingState }.getOrNull() == AudioRecord.RECORDSTATE_RECORDING) return Opened(rec, true)
        Log.w(TAG, "${cfg.label} did not start (microphone in use?)")
        rec.release()
        return Opened(null, true)
    }

    /**
     * The instant path: the remembered config (or the first in the order) opened directly. If that one can't even
     * start, the others are probed. Null: no config could be opened.
     */
    fun openInstant(c: Context, onSession: (Int) -> Unit = {}, cancelled: () -> Boolean = { false }): MicStream? {
        val first = MicChoice.first(remembered(c))
        openRecord(c, first, onSession)?.let { return MicStream(it, first) }
        return probe(c, MicChoice.reprobe(first), onSession, cancelled)
    }

    /**
     * Tries [configs] in order and keeps the first that hands out real samples ([MicJudge]): ~250 ms warm-up, then
     * ~300 ms judged. The winning config's audio, warm-up included, is handed out again by the stream. The winner is
     * remembered. Null: every config was silent or wouldn't open. Never runs two recorders at once.
     */
    fun probe(c: Context, configs: List<MicConfig>, onSession: (Int) -> Unit = {}, cancelled: () -> Boolean = { false }): MicStream? {
        val buf = ShortArray(CHUNK)
        val warm = VoiceAudio.SAMPLE_RATE * MicJudge.WARMUP_MS / 1000
        val total = warm + VoiceAudio.SAMPLE_RATE * MicJudge.PROBE_MS / 1000
        for (cfg in configs) {
            if (cancelled()) return null
            val rec = openRecord(c, cfg, onSession) ?: continue
            val s = MicStream(rec, cfg)
            val kept = ArrayList<ShortArray>()
            var got = 0; var nonZero = 0
            val until = SystemClock.elapsedRealtime() + MicJudge.WARMUP_MS + MicJudge.PROBE_MS + 700
            var failed = false
            while (got < total && SystemClock.elapsedRealtime() < until && !cancelled()) {
                val n = s.read(buf)
                if (n < 0) { failed = true; break }
                if (n == 0) { SystemClock.sleep(10); continue }
                kept += buf.copyOf(n)
                // only the samples after the warm-up are judged
                val from = (warm - got).coerceIn(0, n)
                for (i in from until n) if (buf[i].toInt() != 0) nonZero++
                got += n
            }
            if (!failed && MicJudge.live(nonZero)) {
                Log.i(TAG, "probe: ${cfg.label} live")
                s.pushBack(kept)
                remember(c, cfg)
                return s
            }
            Log.i(TAG, "probe: ${cfg.label} ${if (failed) "read error" else "silent"}")
            s.release()
        }
        return null
    }

    /** Hands an [Opened] from the opening thread to the step; a result that comes after the step gave up is released. */
    private class OpenBox {
        private var result: Opened? = null
        private var error: Throwable? = null
        private var arrived = false
        private var abandoned = false

        @Synchronized fun offer(o: Opened?, e: Throwable?) {
            if (abandoned) { o?.rec?.let { r -> runCatching { r.stop() }; runCatching { r.release() } }; return }
            result = o; error = e; arrived = true
            (this as Object).notifyAll()
        }

        /** The result within [ms], or null (then abandoned). A SecurityException from opening is passed on. */
        @Synchronized fun await(ms: Long): Opened? {
            val until = SystemClock.elapsedRealtime() + ms
            while (!arrived) {
                val left = until - SystemClock.elapsedRealtime()
                if (left <= 0) { abandoned = true; return null }
                (this as Object).wait(left)
            }
            (error as? SecurityException)?.let { throw it }
            return result
        }
    }

    /**
     * One step of the "Test microphone" experiment: opens [cfg], records [ms] (the first [MicJudge.WARMUP_MS] not
     * judged), and releases it, all within [deadlineMs]. Opening runs on its own thread (it can hang in the car's audio
     * layer) and reads never block, so a hanging config is marked timed out instead of stalling the test.
     */
    fun capture(c: Context, cfg: MicConfig, phase: Int, ms: Int, cancelled: () -> Boolean,
                deadlineMs: Long = MicPlan.STEP_DEADLINE_MS): MicStep {
        val startedAt = SystemClock.elapsedRealtime()
        val box = OpenBox()
        Thread({
            try { box.offer(open(c, cfg), null) } catch (e: Throwable) { box.offer(null, e) }
        }, "nova-mic-open").apply { isDaemon = true; start() }
        val o = box.await(MicPlan.left(startedAt, SystemClock.elapsedRealtime(), deadlineMs))
        if (o == null) {
            Log.w(TAG, "test: ${cfg.label} didn't open within $deadlineMs ms, skipped")
            return MicStep(cfg, phase, opened = false, started = false, timedOut = true)
        }
        val rec = o.rec ?: return MicStep(cfg, phase, opened = o.initialised, started = false)
        try {
            val routed = runCatching { deviceName(rec.routedDevice?.type) }.getOrDefault("")
            val ch = cfg.channels
            val buf = ShortArray(cfg.rate * ch / 10)
            val warm = cfg.rate * ch * MicJudge.WARMUP_MS / 1000
            val total = cfg.rate.toLong() * ch * ms / 1000
            val a = PcmStats(); val b = PcmStats()
            var got = 0L; var errors = 0
            var timedOut = false
            while (got < total && !cancelled()) {
                if (MicPlan.left(startedAt, SystemClock.elapsedRealtime(), deadlineMs) == 0L) { timedOut = got < total; break }
                val n = rec.read(buf, 0, buf.size, AudioRecord.READ_NON_BLOCKING)
                if (n < 0) { if (++errors > 5) break; SystemClock.sleep(10); continue }
                if (n == 0) { SystemClock.sleep(10); continue }
                var from = (warm - got).coerceIn(0L, n.toLong()).toInt()
                if (ch == 2) from -= from % 2
                if (ch == 2) { a.add(buf, from, (n - from) / 2, 2); b.add(buf, from + 1, (n - from) / 2, 2) }
                else a.add(buf, from, n - from)
                got += n
            }
            val nz = a.nonZero + if (ch == 2) b.nonZero else 0
            return MicStep(cfg, phase, true, true, a.samples, nz, maxOf(a.peak, if (ch == 2) b.peak else 0f), a.rms, errors,
                if (ch == 2) b.peak else null, routed, timedOut = timedOut && a.samples == 0)
        } finally { releaseSoon(rec) }
    }

    /** Stops and releases [rec] on a helper thread, waiting a moment for it (a wedged HAL can hang stop()). */
    private fun releaseSoon(rec: AudioRecord) {
        val t = Thread({ runCatching { rec.stop() }; runCatching { rec.release() } }, "nova-mic-release").apply { isDaemon = true; start() }
        runCatching { t.join(700) }
    }

    private fun deviceName(type: Int?): String = when (type) {
        null -> ""
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "built-in mic"
        AudioDeviceInfo.TYPE_TELEPHONY -> "telephony"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth"
        AudioDeviceInfo.TYPE_FM_TUNER -> "FM tuner"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB"
        else -> "device type $type"
    }
}
