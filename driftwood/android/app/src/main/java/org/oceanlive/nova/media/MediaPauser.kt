package org.oceanlive.nova.media

import android.content.Context
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent

/**
 * Who Nova paused when the mic opened, so only those are resumed afterwards. Pure (unit-tested in MediaPauserTest).
 *
 * Audio focus alone isn't enough in the car: the car's Bluetooth player (the phone's music) and some apps keep playing
 * through a transient focus loss, and the car's microphone hears the speakers. So when the mic opens Nova also pauses
 * every session that is playing, and when it is done resumes exactly those it paused, and only if they are still
 * paused (the driver may have said "pause", or started something else, meanwhile).
 */
class PauseBook {
    /** A media session as the bookkeeping sees it: a stable key (package + session token) and whether it plays. */
    data class Session(val key: String, val playing: Boolean)

    private val paused = LinkedHashSet<String>()
    /** No session list could be read: a pause key was sent to whoever plays (music was active). */
    var keyPaused = false; private set

    val pausedKeys: Set<String> get() = paused

    /** The sessions to pause now: those playing that Nova hasn't paused already. Remembered as paused by Nova. */
    fun toPause(sessions: List<Session>): List<String> {
        val out = sessions.filter { it.playing && it.key !in paused }.map { it.key }
        paused += out
        return out
    }

    /**
     * No session list (no notification access): a pause key is sent only if music is playing. Remembered. When the
     * sessions could be listed ([listed]), no key is sent even if none of them plays: the key, and the play key after
     * it, would go to whichever player last had the media buttons, which may never have been playing.
     */
    fun pauseByKey(musicActive: Boolean, listed: Boolean = false): Boolean {
        if (musicActive && !listed && !keyPaused) { keyPaused = true; return true }
        return false
    }

    private val slow = LinkedHashSet<String>()
    /** Whether a session told to pause a moment ago still said it plays at [toResume]: see [toResumeLate]. */
    val waiting: Boolean get() = slow.isNotEmpty()

    /**
     * The sessions to resume: those Nova paused that are still there and not playing. A session that plays again
     * already, or has gone, is left alone. Forgets everything (one pause, one resume), except that with [justPaused]
     * (the pause was only a moment ago) a session that still plays is remembered for [toResumeLate].
     */
    fun toResume(sessions: List<Session>, justPaused: Boolean = false): List<String> {
        val byKey = sessions.associateBy { it.key }
        val out = paused.filter { k -> byKey[k]?.let { !it.playing } == true }
        slow.clear()
        if (justPaused) slow += paused.filter { byKey[it]?.playing == true }
        paused.clear()
        return out
    }

    /** The slow players of [toResume] that have paused by now: Nova's own pause arrived late, so they are resumed. */
    fun toResumeLate(sessions: List<Session>): List<String> {
        val byKey = sessions.associateBy { it.key }
        val out = slow.filter { byKey[it]?.playing == false }
        slow.removeAll(out.toSet())
        slow.removeAll { byKey[it] == null }
        return out
    }

    /** Whether to send a play key: Nova sent the pause key, and nothing is playing now. Forgets it. */
    fun resumeByKey(musicActiveNow: Boolean): Boolean {
        val send = keyPaused && !musicActiveNow
        keyPaused = false
        return send
    }

    fun clear() { paused.clear(); slow.clear(); keyPaused = false }
}

/**
 * Pauses the media playing when Nova's microphone opens (button or "Hey Nova") and resumes only what it paused.
 * Sessions come from [MediaSessionManager.getActiveSessions] with Nova's notification listener ([Media.component],
 * granted on the ICC), plus the Bluetooth session Nova shows ([Media.pinnedController]); without access, a media pause
 * key is sent through [AudioManager.dispatchMediaKeyEvent] instead. Never touches anything when nothing plays.
 */
class MediaPauser(context: Context) {
    private val c = context.applicationContext
    private val am = c.getSystemService(AudioManager::class.java)
    private val book = PauseBook()
    private val controllers = HashMap<String, MediaController>()

    private fun newKey(m: MediaController) = m.packageName + "#" + m.sessionToken.hashCode().toString(16) + "#" + controllers.size

    private fun sessions(): List<MediaController>? {
        val list = runCatching {
            c.getSystemService(MediaSessionManager::class.java)?.getActiveSessions(Media.component(c))
        }.getOrNull()
        val pinned = Media.pinnedController()
        if (list == null && pinned == null) return null
        val all = ArrayList<MediaController>(list.orEmpty())
        if (pinned != null && all.none { it.sessionToken == pinned.sessionToken }) all += pinned
        return all
    }

    private fun playing(m: MediaController) = runCatching {
        val s = m.playbackState?.state
        s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_BUFFERING
    }.getOrDefault(false)

    private fun view(list: List<MediaController>): List<PauseBook.Session> = list.map { m ->
        val k = sessionKey(m)
        controllers[k] = m
        PauseBook.Session(k, playing(m))
    }

    /** Same session, same key, across calls (the token is equal for the same session). */
    private fun sessionKey(m: MediaController): String =
        controllers.entries.firstOrNull { it.value.sessionToken == m.sessionToken }?.key ?: newKey(m)

    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private var pausedAt = 0L

    /** The mic is opening: pause what plays. */
    @Synchronized fun pause() {
        val t = SystemClock.elapsedRealtime()
        pausedAt = t
        pauses.incrementAndGet()
        val list = sessions()
        if (list != null) {
            val keys = book.toPause(view(list))
            for (k in keys) runCatching { controllers[k]?.transportControls?.pause() }
            if (keys.isNotEmpty()) Log.i(TAG, "paused ${keys.size} player(s) in ${SystemClock.elapsedRealtime() - t} ms")
        }
        // No session list at all (no notification access): a pause key, only if music is playing.
        val musicActive = runCatching { am?.isMusicActive == true }.getOrDefault(false)
        if (book.pauseByKey(musicActive, listed = list != null)) {
            key(KeyEvent.KEYCODE_MEDIA_PAUSE)
            Log.i(TAG, "pause key sent")
        }
    }

    private fun play(keys: List<String>) {
        for (k in keys) runCatching {
            val m = controllers[k] ?: return@runCatching
            // The Bluetooth session may come as the list's controller, not the pinned one: compare the tokens.
            if (m.sessionToken == Media.pinnedController()?.sessionToken) BluetoothAudio.play() else m.transportControls.play()
        }
        if (keys.isNotEmpty()) Log.i(TAG, "resumed ${keys.size} player(s)")
    }

    /** Looks a few more times for a slow player whose pause arrives after the resume; a new pause ends it. */
    private fun resumeLate(mine: Int, left: Int) {
        main.postDelayed({
            synchronized(this) {
                if (org.oceanlive.nova.phone.Calls.afterCall { if (pauses.get() == mine) resumeLate(mine, left) }) return@postDelayed
                if (pauses.get() == mine) {
                    play(book.toResumeLate(view(sessions().orEmpty())))
                    if (book.waiting && left > 1) { resumeLate(mine, left - 1); return@postDelayed }
                }
                if (pauses.get() == mine) { book.clear(); controllers.clear() }
            }
        }, LATE_CHECK_MS)
    }

    /** Nova is done: resume what it paused (still paused), nothing else. */
    @Synchronized fun resume() {
        // a phone rings or a call runs: the music would start into it. It goes on afterwards, if no microphone opened since
        val mine = pauses.get()
        if (org.oceanlive.nova.phone.Calls.afterCall { if (pauses.get() == mine) resume() }) return
        val list = sessions().orEmpty()
        play(book.toResume(view(list), justPaused = SystemClock.elapsedRealtime() - pausedAt < SLOW_PAUSE_MS))
        if (book.resumeByKey(runCatching { am?.isMusicActive == true }.getOrDefault(false))) {
            key(KeyEvent.KEYCODE_MEDIA_PLAY)
            Log.i(TAG, "play key sent")
        }
        if (book.waiting) resumeLate(pauses.get(), LATE_CHECKS) else controllers.clear()
    }

    /** Forgets what Nova paused (the driver asked for a pause): nothing is resumed. */
    @Synchronized fun forget() { book.clear(); controllers.clear() }

    private fun key(code: Int) {
        val am = am ?: return
        runCatching {
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
    }

    private companion object {
        const val TAG = "NovaMediaPause"
        /** A player gets this long to act on a pause (Bluetooth phones take up to a second or two). */
        const val SLOW_PAUSE_MS = 2_000L
        const val LATE_CHECK_MS = 300L
        const val LATE_CHECKS = 6
        /** Counts every pause (of any listen), so a late resume never starts music under a microphone opened since. */
        val pauses = java.util.concurrent.atomic.AtomicInteger()
    }
}
