package org.oceanlive.nova.media

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What's playing, from whichever app is playing (Spotify, Apple Music, YouTube Music, radio...). */
data class NowPlaying(
    val title: String,
    val artist: String,
    val app: String,
    val packageName: String,
    val playing: Boolean,
    /** Position at [at] (SystemClock.elapsedRealtime), so the screen can move the bar on by itself. */
    val positionMs: Long,
    val at: Long,
    val speed: Float,
    val durationMs: Long,
    val art: Bitmap?,
) {
    fun positionNow(now: Long = SystemClock.elapsedRealtime()): Long {
        val p = if (playing) positionMs + ((now - at) * speed).toLong() else positionMs
        return if (durationMs > 0) p.coerceIn(0, durationMs) else p.coerceAtLeast(0)
    }
}

/**
 * Android only shares other apps' media sessions with a notification listener the user (or the Nova system
 * image, at setup) has allowed. This is that listener; it exists so MediaSessionManager.getActiveSessions works. The
 * only notifications it reads are for the quick settings sheet's list (ui/QuickNotes.kt: kept in memory, only while
 * Settings, Quick settings, "Show notifications" is on). Declared in the manifest.
 */
class MediaListener : NotificationListenerService() {
    override fun onListenerConnected() { Media.start(this); org.oceanlive.nova.ui.QuickNotes.connected(this) }
    override fun onListenerDisconnected() { Media.stop(); org.oceanlive.nova.ui.QuickNotes.disconnected(this) }
    override fun onNotificationPosted(sbn: android.service.notification.StatusBarNotification) =
        org.oceanlive.nova.ui.QuickNotes.posted(this, sbn)
    override fun onNotificationRemoved(sbn: android.service.notification.StatusBarNotification) =
        org.oceanlive.nova.ui.QuickNotes.removed(sbn.key)
}

object Media {
    private val _now = MutableStateFlow<NowPlaying?>(null)
    val now: StateFlow<NowPlaying?> = _now.asStateFlow()

    /** Whether Nova may see media sessions (notification access granted). */
    private val _allowed = MutableStateFlow(false)
    val allowed: StateFlow<Boolean> = _allowed.asStateFlow()

    private var manager: MediaSessionManager? = null
    private var controller: MediaController? = null
    /** A session chosen by the owner (Bluetooth audio, BluetoothAudio.kt): shown whatever else plays. */
    private var pinned: MediaController? = null
    private var pinnedLabel: String? = null
    private var appContext: Context? = null

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = publish()
        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()
        override fun onSessionDestroyed() { pick(manager?.let { sessions(it) }.orEmpty()) }
    }
    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list -> pick(list.orEmpty()) }

    fun component(context: Context) = ComponentName(context, MediaListener::class.java)

    fun checkAllowed(context: Context) {
        val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
        _allowed.value = flat.split(':').any { ComponentName.unflattenFromString(it) == component(context) }
    }

    /** Opens the system page where notification access is allowed. */
    fun askForAccess(context: Context) {
        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    internal fun start(context: Context) {
        val c = context.applicationContext
        appContext = c
        val m = c.getSystemService(MediaSessionManager::class.java) ?: return
        manager = m
        _allowed.value = true
        ArtLookup.load(c)
        runCatching {
            m.addOnActiveSessionsChangedListener(sessionsListener, component(c))
            pick(sessions(m))
        }
    }

    internal fun stop() {
        runCatching { manager?.removeOnActiveSessionsChangedListener(sessionsListener) }
        manager = null
        if (pinned != null) return                  // Bluetooth doesn't need notification access
        controller?.unregisterCallback(callback)
        controller = null
        _now.value = null
    }

    private fun sessions(m: MediaSessionManager): List<MediaController> =
        runCatching { m.getActiveSessions(component(appContext!!)) }.getOrDefault(emptyList())

    /** Shows [c] (with [label] as the app name) instead of the other apps' sessions; null goes back to them. */
    fun pin(context: Context, c: MediaController?, label: String?) {
        appContext = context.applicationContext
        pinned = c; pinnedLabel = label
        if (c != null) {
            if (c.sessionToken != controller?.sessionToken) {
                controller?.unregisterCallback(callback)
                controller = c
                c.registerCallback(callback)
            }
            _allowed.value = true
            publish()
        } else {
            controller?.unregisterCallback(callback)
            controller = null
            manager?.let { pick(sessions(it)) } ?: run { _now.value = null; checkAllowed(context) }
        }
    }

    fun pinnedController(): MediaController? = pinned

    /** An active media session of [pkg], or null (needs notification access, which Nova is granted on the ICC). */
    fun sessionFor(context: Context, pkg: String): MediaController? = runCatching {
        val m = manager ?: context.getSystemService(MediaSessionManager::class.java)
        m!!.getActiveSessions(component(context)).firstOrNull { it.packageName == pkg }
    }.getOrNull()

    /** The session to show: the one playing, else the most recent (the list comes newest first). */
    private fun pick(list: List<MediaController>) {
        if (pinned != null) { publish(); return }
        val ranked = list.map { Candidate(it.playbackState?.state == PlaybackState.STATE_PLAYING,
            !it.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).isNullOrBlank()) }
        val next = best(ranked)?.let { list[it] }
        if (next?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(callback)
            controller = next
            next?.registerCallback(callback)
        }
        publish()
    }

    /** Pure: whether [next] differs from [prev] in a way the screen shows (a position more than 2 s off counts). */
    fun changed(prev: NowPlaying?, next: NowPlaying): Boolean {
        if (prev == null) return true
        if (prev.title != next.title || prev.artist != next.artist || prev.app != next.app || prev.packageName != next.packageName ||
            prev.playing != next.playing || prev.durationMs != next.durationMs || prev.art !== next.art || prev.speed != next.speed) return true
        return kotlin.math.abs(prev.positionNow(next.at) - next.positionMs) > 2000
    }

    /** What [best] needs to know about a session. */
    data class Candidate(val playing: Boolean, val hasTitle: Boolean)

    /**
     * Pure: which session to show (index, newest first in the list). Playing with a title wins, then anything
     * with a title, then the newest. A session that claims to play but has no title (AutoKit's always does,
     * even with nothing on) never wins over a real one.
     */
    fun best(list: List<Candidate>): Int? {
        if (list.isEmpty()) return null
        list.indexOfFirst { it.playing && it.hasTitle }.takeIf { it >= 0 }?.let { return it }
        list.indexOfFirst { it.hasTitle }.takeIf { it >= 0 }?.let { return it }
        list.indexOfFirst { !it.playing }.takeIf { it >= 0 }?.let { return it }
        return 0
    }

    private fun publish() {
        val c = controller ?: run { _now.value = null; return }
        val md = c.metadata
        val st = c.playbackState
        val pm = appContext?.packageManager
        val app = pinnedLabel?.takeIf { pinned != null } ?: runCatching { pm!!.getApplicationLabel(pm.getApplicationInfo(c.packageName, 0)).toString() }.getOrDefault(c.packageName)
        val next = NowPlaying(
            title = md?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
            artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST).orEmpty(),
            app = app,
            packageName = c.packageName,
            playing = st?.state == PlaybackState.STATE_PLAYING,
            positionMs = st?.position ?: 0,
            at = st?.lastPositionUpdateTime?.takeIf { it > 0 } ?: SystemClock.elapsedRealtime(),
            speed = st?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
            durationMs = md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0,
            art = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: ArtLookup.get(md?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
                    md?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
                    md?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()) { publish() },
        )
        // Bluetooth phones send the play position every second; the screen moves the bar by itself, so only real
        // changes (song, play/pause, cover, a seek) are passed on. Redrawing every second slowed the head unit.
        if (!changed(_now.value, next)) return
        _now.value = next
    }

    fun playPause() {
        val c = controller ?: return
        if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause()
        else if (pinned != null) BluetoothAudio.play() else c.transportControls.play()
    }
    /** Play / pause outright (not a toggle): voice commands, where the player may be paused only for a moment. */
    fun play() {
        val c = controller ?: return
        if (pinned != null) BluetoothAudio.play() else c.transportControls.play()
    }
    fun pause() { controller?.transportControls?.pause() }
    fun next() { controller?.transportControls?.skipToNext() }
    fun previous() { controller?.transportControls?.skipToPrevious() }

    /** Opens the app that's playing. */
    fun open(context: Context) {
        if (pinned != null) return                  // Bluetooth: the phone is the app
        val pkg = controller?.packageName ?: return
        if (org.oceanlive.nova.icc.CoastPlaySwap.openFromNova(context, pkg)) return     // CoastPlay: its drive window while driving
        context.packageManager.getLaunchIntentForPackage(pkg)?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** For the screenshot tests. */
    fun setForPreview(n: NowPlaying?, allowed: Boolean = true) { _now.value = n; _allowed.value = allowed }
}
