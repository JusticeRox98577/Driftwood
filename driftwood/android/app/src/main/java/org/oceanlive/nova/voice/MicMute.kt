package org.oceanlive.nova.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log

/**
 * Android's global microphone mute, around Nova's own captures.
 *
 * The car's software mutes the microphone whenever its own assistant is off and no phone call is active, and may put
 * the mute back every few seconds. A muted microphone still "records", but every sample is zero. So while (and only
 * while) Nova listens it clears the mute, keeps it clear, and puts it back afterwards, so the car's privacy
 * behaviour is unchanged between utterances.
 *
 * Calls always win: if a call is (or may be) active, Nova never touches the mute; if a call starts while Nova
 * listens, Nova stops clearing and does not mute again afterwards (the call needs the microphone; the car handles it).
 *
 * If Nova's process dies mid-capture the mute can't be put back at once; [recover] puts it back if Nova starts again
 * within a minute, and the car's own software mutes again anyway.
 */
object MicMute {
    private const val TAG = "NovaMicMute"
    const val POLL_MS = 200L
    /** Pure: how long to the next look at the mute: often during a command, seldom once "Hey Nova" has listened for a while. */
    fun pollMs(openForMs: Long): Long = if (openForMs < 20_000L) POLL_MS else 1_000L
    /** Android's audio modes, as constants the tests can use. */
    const val MODE_NORMAL = AudioManager.MODE_NORMAL
    const val MODE_RINGTONE = AudioManager.MODE_RINGTONE
    const val MODE_IN_CALL = AudioManager.MODE_IN_CALL
    const val MODE_IN_COMMUNICATION = AudioManager.MODE_IN_COMMUNICATION
    private const val PREFS = "voice"
    private const val KEY_PENDING = "mute_cleared_elapsed"
    private const val KEY_PENDING_BOOT = "mute_cleared_boot"
    /** A capture cut short longer ago than this is not recovered: the car has set its own mute state since. */
    const val RECOVER_MS = 60_000L
    /** Playback usages that mean a call: the call's own audio, or its ring. */
    const val USAGE_CALL = AudioAttributes.USAGE_VOICE_COMMUNICATION
    const val USAGE_RING = AudioAttributes.USAGE_NOTIFICATION_RINGTONE

    // ---- pure decisions (MicMuteTest) ----

    /**
     * A call is or may be active: any audio mode but normal, the phone state isn't idle, or call audio (a call's voice
     * or ring) is playing.
     */
    fun inCall(mode: Int, phoneIdle: Boolean, callAudio: Boolean = false): Boolean = mode != MODE_NORMAL || !phoneIdle || callAudio

    /** A playback with this usage belongs to a call. */
    fun callUsage(usage: Int): Boolean = usage == USAGE_CALL || usage == USAGE_RING

    /** Clear the mute now: it is on, the audio mode is normal and no call is active. */
    fun shouldClear(muted: Boolean, mode: Int, inCall: Boolean): Boolean = muted && mode == MODE_NORMAL && !inCall

    /**
     * Put the mute back when Nova is done: only if Nova cleared it, it is still off, no call is active now, and no call
     * was seen during the capture.
     */
    fun shouldRestore(novaCleared: Boolean, mutedNow: Boolean, mode: Int, inCall: Boolean, callSeen: Boolean): Boolean =
        novaCleared && !mutedNow && mode == MODE_NORMAL && !inCall && !callSeen

    /**
     * A capture cut short (flag saved at [savedAt] ms since boot, in boot [savedBoot]) is still worth recovering: the
     * same boot and less than [RECOVER_MS] ago. Anything older: the car has decided the mute itself since.
     */
    fun recoverDue(savedBoot: Int, savedAt: Long, boot: Int, now: Long): Boolean =
        savedBoot == boot && now >= savedAt && now - savedAt <= RECOVER_MS

    /**
     * A mute left off for another app (see [Guard.close] with restore false) is put back now: one is waiting, no guard
     * of Nova's is open (it owns the mute then), and no other app records any more. A call drops it (calls win).
     */
    fun deferredDue(pending: Boolean, guardsOpen: Int, othersRecording: Boolean): Boolean =
        pending && guardsOpen == 0 && !othersRecording

    /** What to do when the microphone hands out only zeros. */
    enum class OnSilence { CALL, MUTED, PROBE }

    /** A call holds the microphone, or the mute couldn't be cleared: probing other paths can't help. */
    fun onSilence(call: Boolean, clearFailed: Boolean, mutedNow: Boolean?): OnSilence = when {
        call -> OnSilence.CALL
        clearFailed && mutedNow == true -> OnSilence.MUTED
        else -> OnSilence.PROBE
    }

    /** What happened to the mute during one capture (for the diagnostics line). */
    data class Report(
        /** isMicrophoneMute() before Nova touched anything (null: couldn't read it). */
        val mutedBefore: Boolean?,
        /** Nova cleared the mute at least once. */
        val cleared: Boolean,
        /** Times the mute came back while Nova listened (and was cleared again). */
        val reMutes: Int,
        /** A call was active or started: Nova left the mute alone. */
        val callSeen: Boolean,
        /** Nova tried to clear the mute and it stayed on (no permission). */
        val clearFailed: Boolean,
        /** Nova put the mute back afterwards. */
        val restored: Boolean,
        val mutedAfter: Boolean?,
    )

    /** One line for the Drive check and Settings, Voice. [mutedNow] null: unknown. [phoneKnown] false: no call state. */
    fun statusLine(mutedNow: Boolean?, inCallNow: Boolean, canModify: Boolean, last: Report?, phoneKnown: Boolean = true): Pair<Boolean?, String> {
        val (ok, text) = when {
            inCallNow -> null to "in a call (Driftwood leaves the microphone alone)"
            last?.clearFailed == true -> false to "muted by the car, and Driftwood couldn't unmute it"
            mutedNow == true && !canModify -> false to "muted by the car, and Driftwood lacks the audio settings permission (update Driftwood)"
            mutedNow == true && last != null && last.reMutes > 0 ->
                true to "muted by the car (Driftwood unmutes it while you talk; the car muted it again ${last.reMutes}× while Driftwood listened)"
            mutedNow == true -> true to "muted by the car (Driftwood unmutes it while you talk)"
            mutedNow == false && last?.mutedBefore == true -> true to "not muted now (the car mutes it at times; Driftwood unmutes it while you talk)"
            mutedNow == false -> true to "not muted"
            else -> null to "mute state unknown"
        }
        return ok to if (phoneKnown || inCallNow) text else "$text; the phone's call state can't be read, so only the audio mode guards calls"
    }

    // ---- Android ----

    @Volatile var last: Report? = null; private set
    /** Open guards. Changed, and read by [recover], only under synchronized(MicMute). */
    private var active = 0
    /** Nova cleared the mute and left it off for another app that was recording: [restoreDeferred] puts it back. */
    private var deferred = false

    fun audio(c: Context): AudioManager? = c.getSystemService(AudioManager::class.java)

    fun isMuted(c: Context): Boolean? = runCatching { audio(c)?.isMicrophoneMute }.getOrNull()

    fun canModify(c: Context) = c.checkSelfPermission(Manifest.permission.MODIFY_AUDIO_SETTINGS) == PackageManager.PERMISSION_GRANTED

    private fun canReadPhone(c: Context) = c.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    /**
     * The phone's call state: true idle, false a call is ringing or on, null unknown (newer Android needs the phone
     * state permission, see icc/Grants.kt). The permission is checked first, so nothing throws every poll.
     */
    private fun phoneState(c: Context): Boolean? {
        val readable = canReadPhone(c)
        @Suppress("DEPRECATION")
        val state = if (readable || Build.VERSION.SDK_INT < 31)
            runCatching { c.getSystemService(TelephonyManager::class.java)?.callState }.getOrNull() else null
        val telecom = if (readable) runCatching { c.getSystemService(TelecomManager::class.java)?.isInCall }.getOrNull() else null
        if ((state != null && state != TelephonyManager.CALL_STATE_IDLE) || telecom == true) return false
        return if (state == null && telecom == null) null else true
    }

    /** Unknown counts as idle here; the audio mode and [callAudio] still guard. */
    private fun phoneIdle(c: Context) = phoneState(c) != false

    /** A call's voice or ring is playing (needs no permission). */
    private fun callAudio(am: AudioManager?): Boolean =
        runCatching { am?.activePlaybackConfigurations?.any { callUsage(it.audioAttributes.usage) } }.getOrNull() == true

    private fun callNow(c: Context, am: AudioManager?, mode: Int) = org.oceanlive.nova.phone.Calls.live || inCall(mode, phoneIdle(c), callAudio(am))

    fun inCallNow(c: Context): Boolean {
        val am = audio(c)
        val mode = runCatching { am?.mode }.getOrNull() ?: AudioManager.MODE_NORMAL
        return callNow(c, am, mode)
    }

    /** Status for screens: (ok, text). */
    fun status(c: Context): Pair<Boolean?, String> =
        statusLine(isMuted(c), inCallNow(c), canModify(c), last, phoneKnown = phoneState(c) != null)

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun bootCount(c: Context): Int =
        runCatching { Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT) }.getOrDefault(-1)

    /**
     * After a process death mid-capture: puts the mute back if Nova had cleared it moments ago (same boot, under
     * [RECOVER_MS]), it is still off and no call is active. An older flag is only removed. Cheap; called when the voice
     * engine first starts. Runs under the same lock as a guard's start, so it never acts during a capture.
     */
    fun recover(c: Context) { synchronized(MicMute) {
        val p = prefs(c)
        if (p.contains("mute_cleared_at")) p.edit().remove("mute_cleared_at").apply()     // an older build's flag
        val at = p.getLong(KEY_PENDING, -1L)
        if (at < 0 || active > 0) return
        if (recoverDue(p.getInt(KEY_PENDING_BOOT, -1), at, bootCount(c), SystemClock.elapsedRealtime())) {
            val am = audio(c)
            val mode = runCatching { am?.mode }.getOrNull()
            val muted = runCatching { am?.isMicrophoneMute }.getOrNull()
            if (am != null && mode != null && muted != null && shouldRestore(true, muted, mode, callNow(c, am, mode), false)) {
                runCatching { am.setMicrophoneMute(true) }
                Log.i(TAG, "mute put back after an interrupted capture")
            }
        }
        p.edit().remove(KEY_PENDING).remove(KEY_PENDING_BOOT).apply()
    } }

    /**
     * Clears the mute for one capture and keeps it clear until [Guard.close]. Open it before startRecording; close it
     * in a finally after the recorder is released. [touch] false: only watch (the test's baseline).
     */
    fun guard(c: Context, touch: Boolean = true): Guard = Guard(c.applicationContext, touch).also { it.begin() }

    /** A mute still has to be put back ([restoreDeferred]). */
    fun restorePending(): Boolean = synchronized(MicMute) { deferred }

    /**
     * Puts back a mute that was left off for another app ([Guard.close] with restore false), once that app has
     * stopped recording ([othersRecording] false) and no guard is open. Not if a call is on (the car handles it then)
     * or the driver's car muted it again meanwhile. Cheap when nothing waits.
     */
    fun restoreDeferred(c: Context, othersRecording: Boolean) { synchronized(MicMute) {
        if (!deferredDue(deferred, active, othersRecording)) return
        deferred = false
        val am = audio(c)
        val mode = runCatching { am?.mode }.getOrNull()
        val muted = runCatching { am?.isMicrophoneMute }.getOrNull()
        if (am != null && mode != null && muted != null && shouldRestore(true, muted, mode, callNow(c, am, mode), false)) {
            runCatching { am.setMicrophoneMute(true) }
            Log.i(TAG, "mute put back now that the other app stopped recording")
        }
        prefs(c).edit().remove(KEY_PENDING).remove(KEY_PENDING_BOOT).apply()
    } }

    class Guard internal constructor(private val c: Context, private val touch: Boolean) : AutoCloseable {
        private val am = audio(c)
        /** Held by every look at the mute and by [close] setting [stop]: no look can clear the mute after close. */
        private val lock = Any()
        @Volatile private var cleared = false
        @Volatile var callSeen = false; private set
        @Volatile var clearFailed = false; private set
        @Volatile private var reMutes = 0
        @Volatile private var stop = false
        private var mutedBefore: Boolean? = null
        private var thread: Thread? = null
        private var closed = false
        val reMuteCount get() = reMutes

        internal fun begin() {
            try {
                synchronized(MicMute) {
                    active++
                    mutedBefore = runCatching { am?.isMicrophoneMute }.getOrNull()
                    // A mute left off for another app: this guard owns putting it back now.
                    if (deferred && touch && am != null) { deferred = false; cleared = true }
                    if (am == null || !touch) return
                    synchronized(lock) { check(first = true) }
                }
                val since = SystemClock.elapsedRealtime()
                thread = Thread({
                    while (!stop) {
                        try { Thread.sleep(pollMs(SystemClock.elapsedRealtime() - since)) } catch (e: InterruptedException) { break }
                        synchronized(lock) { if (!stop) runCatching { check(first = false) } }
                    }
                }, "nova-mic-unmute").apply { isDaemon = true; start() }
            } catch (e: Throwable) {
                close()                                     // nothing is left cleared or counted
                throw e
            }
        }

        /** One look at the mute (under [lock]): clears it if it is on and no call is active; a call stops all clearing. */
        private fun check(first: Boolean) {
            val am = am ?: return
            if (callSeen) return
            val mode = runCatching { am.mode }.getOrNull() ?: return
            val call = callNow(c, am, mode)
            if (call) { callSeen = true; Log.i(TAG, "call active: leaving the microphone mute alone"); return }
            val muted = runCatching { am.isMicrophoneMute }.getOrNull() ?: return
            if (!shouldClear(muted, mode, call)) return
            runCatching { am.setMicrophoneMute(false) }
            val still = runCatching { am.isMicrophoneMute }.getOrNull() == true
            if (still) { if (!clearFailed) Log.w(TAG, "could not clear the microphone mute"); clearFailed = true; return }
            if (!cleared) prefs(c).edit().putLong(KEY_PENDING, SystemClock.elapsedRealtime()).putInt(KEY_PENDING_BOOT, bootCount(c)).apply()
            if (cleared || !first) { reMutes++; Log.i(TAG, "microphone was muted again; cleared ($reMutes)") }
            cleared = true
        }

        /** Stops watching and puts the mute back if Nova cleared it and no call is around. Safe to call twice. */
        override fun close() = close(restore = true)

        /**
         * As [close]; [restore] false leaves a mute Nova cleared off, because another app (a phone app, CarPlay's
         * assistant) has just started recording and needs the microphone. [restoreDeferred] puts it back once that
         * app stops.
         */
        fun close(restore: Boolean) {
            synchronized(this) { if (closed) return; closed = true }
            synchronized(lock) { stop = true }              // a look in progress finishes first; none starts after
            thread?.interrupt()
            runCatching { thread?.join(POLL_MS * 3) }
            var restored = false
            val am = am
            synchronized(MicMute) {
                if (am != null && cleared && !restore && !callSeen) {
                    deferred = true                         // the pending flag stays, so a process death still recovers
                } else if (am != null && cleared) {
                    val mode = runCatching { am.mode }.getOrNull()
                    val muted = runCatching { am.isMicrophoneMute }.getOrNull()
                    if (mode != null && muted != null && shouldRestore(true, muted, mode, callNow(c, am, mode), callSeen)) {
                        runCatching { am.setMicrophoneMute(true) }
                        restored = true
                        // A call that started between the look and the mute gets the microphone straight back.
                        val after = runCatching { am.mode }.getOrNull() ?: MODE_NORMAL
                        if (callNow(c, am, after)) {
                            runCatching { am.setMicrophoneMute(false) }
                            restored = false; callSeen = true
                            Log.i(TAG, "a call started as the mute was put back: unmuted again")
                        }
                    }
                    prefs(c).edit().remove(KEY_PENDING).remove(KEY_PENDING_BOOT).apply()
                }
                active--
            }
            val r = Report(mutedBefore, cleared, reMutes, callSeen, clearFailed, restored, runCatching { am?.isMicrophoneMute }.getOrNull())
            if (touch) last = r
            Log.i(TAG, "capture done at ${SystemClock.elapsedRealtime()}: $r")
        }
    }
}
