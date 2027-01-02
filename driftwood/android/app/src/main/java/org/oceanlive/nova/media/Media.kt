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
import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.icc.CarButtons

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
    /** A station of the car's radio nobody has a logo of: it is shown with the sign of a radio. */
    val radio: Boolean get() = art == null && packageName == CarRadio.PACKAGE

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
    /** A session chosen by the owner (Bluetooth audio, BluetoothAudio.kt): shown whatever else plays, once it has anything to show ([insteadOf]). */
    private var pinned: MediaController? = null
    private var pinnedLabel: String? = null
    private var appContext: Context? = null

    /** The app that played last, or was last sent a track button: whose those buttons are while nothing plays. */
    private val lastPlayer = LastPlayer()
    val last: StateFlow<LastPlayer.Player?> get() = lastPlayer.player

    private val besides = MutableStateFlow(false)
    /** Something else than CoastPlay is heard, or was until its pause (LastPlayer.besidesCoast): over its screen too the track buttons are about that then. */
    val besidesCoast: StateFlow<Boolean> get() = besides
    /** When [besidesCoast] last changed (since boot). */
    @Volatile var besidesAtMs = 0L
        private set
    private fun hear() {
        val at = SystemClock.elapsedRealtime()
        val heard = watches.map { it.c.packageName to it.heard }
        val now = lastPlayer.besidesCoast(heard, org.oceanlive.nova.icc.CoastPlaySwap.PACKAGES, at)
        if (now != besides.value) { besidesAtMs = at; besides.value = now }
        // a pause ends by itself, and nothing else says so
        main.removeCallbacks(hearAgain)
        if (now && heard.none { it.second }) main.postDelayed(hearAgain, LastPlayer.KEPT_MS)
    }
    private val hearAgain = Runnable { hear() }

    /** [c] began to play, or was sent a track button. False: not noted, it has no song yet. Main thread. */
    fun lastIs(c: MediaController): Boolean {
        val s = c.playbackState
        return lastPlayer.isNow(c.packageName, s?.state, s?.actions ?: 0L, watched = manager != null) { titled(c) }
    }
    private fun titled(c: MediaController) = realTitle(c.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE))

    /** Pure: whether [title] is a song's: the car's Bluetooth writes "Not Provided" for a phone that sent none (seen on a car, 2026-12-29). */
    fun realTitle(title: String?): Boolean = !title.isNullOrBlank() && !title.trim().equals("Not Provided", ignoreCase = true)
    /** Driftwood's own player ([pkg]: Driftwood) was sent one. Main thread. */
    fun lastIsOwn(pkg: String) = lastPlayer.isOwn(pkg)

    /**
     * One per active session, not only the one shown: Android says nothing when a session that is already active starts
     * to play, so the choice is made again whenever any of them starts, stops or gets another song.
     */
    private class Watch(val c: MediaController) : MediaController.Callback() {
        private var playing = c.playbackState?.state == PlaybackState.STATE_PLAYING
        /** It says it plays, but had no song yet: noted as the [last] one once it has. */
        private var noSong = playing && !lastIs(c)
        /** It plays, or loads the next song: a quick second "next" is still about it. */
        private var active = CarButtons.sessionActive(c.playbackState?.state)
        /** It is what is heard, and has a song. */
        val heard: Boolean get() = if (playing) !noSong else active && titled(c)
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            active = CarButtons.sessionActive(state?.state)
            val now = state?.state == PlaybackState.STATE_PLAYING
            val turned = now != playing
            playing = now
            if (!now) noSong = false
            if (turned && now) noSong = !lastIs(c) else lastPlayer.changed(c.packageName, state?.actions ?: 0L)
            hear()
            if (turned && manager != null) repick() else if (shown()) publish()
        }
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            if (noSong) { noSong = !lastIs(c); hear() }
            if (manager != null) repick() else if (shown()) publish()
        }
        override fun onSessionDestroyed() {
            unwatch(this)
            if (c.sessionToken == pinned?.sessionToken) {
                // The pinned session has gone (the phone left, Bluetooth is off): back to the other apps' sessions, and
                // Bluetooth is looked for again.
                pinned = null; pinnedLabel = null
                if (manager == null) controller = null
                BluetoothAudio.sessionLost()
            }
            pick(manager?.let { sessions(it) }.orEmpty())
        }
        private fun shown() = c.sessionToken == controller?.sessionToken
    }
    private val watches = ArrayList<Watch>()
    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    private fun unwatch(w: Watch) { runCatching { w.c.unregisterCallback(w) }; watches.remove(w) }

    /** Watches [list] and the pinned session, and nothing else. */
    private fun watch(list: List<MediaController>) {
        val want = (list + listOfNotNull(pinned)).distinctBy { it.sessionToken }
        for (w in watches.toList()) if (want.none { it.sessionToken == w.c.sessionToken }) unwatch(w)
        // the newest player last: of those that play already, it is the one the track buttons are about
        for (c in want.asReversed()) if (watches.none { it.c.sessionToken == c.sessionToken })
            runCatching { val w = Watch(c); c.registerCallback(w, main); watches += w }
        hear()
    }

    private fun repick() { manager?.let { pick(sessions(it), stay = true) } }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        pick(list.orEmpty())
        BluetoothAudio.sessionsChanged()
    }

    fun component(context: Context) = ComponentName(context, MediaListener::class.java)

    fun checkAllowed(context: Context) {
        val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
        _allowed.value = flat.split(':').any { ComponentName.unflattenFromString(it) == component(context) }
    }

    /** Opens the system page where notification access is allowed. */
    fun askForAccess(context: Context) {
        runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure {
                org.oceanlive.nova.message.Messages.show(context, "This device has no page for notification access. Look for it in Android's " +
                    "Settings under Apps, Special access.")
            }
    }

    internal fun start(context: Context) {
        val c = context.applicationContext
        appContext = c
        val m = c.getSystemService(MediaSessionManager::class.java) ?: return
        manager = m
        CarRadio.changed = ::repick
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
        lastPlayer.forget()
        watch(emptyList())
        if (pinned != null) return                  // Bluetooth doesn't need notification access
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
            controller = c
            _allowed.value = true
            pick(manager?.let { sessions(it) }.orEmpty())
        } else {
            controller = null
            manager?.let { pick(sessions(it)) } ?: run { watch(emptyList()); _now.value = null; checkAllowed(context) }
        }
    }

    fun pinnedController(): MediaController? = pinned

    /** An active media session of [pkg], or null (needs notification access, which Nova is granted on the ICC). */
    fun sessionFor(context: Context, pkg: String): MediaController? = runCatching {
        val m = manager ?: context.getSystemService(MediaSessionManager::class.java)
        m!!.getActiveSessions(component(context)).firstOrNull { it.packageName == pkg }
    }.getOrNull()

    /**
     * The session to show: the one playing, else the most recent (the list comes newest first). [stay]: the sessions
     * are the same and only their state changed, so the one shown is kept until another really plays.
     */
    private fun pick(list: List<MediaController>, stay: Boolean = false) {
        watch(list)
        lastPlayer.sessions(list.map { c -> c.packageName to { c.playbackState?.actions ?: 0L } })
        pinned?.let { p ->
            val others = list.filter { it.sessionToken != p.sessionToken }
            val instead = insteadOf(candidate(p), others.map(::candidate), others.indexOfFirst { it.sessionToken == controller?.sessionToken }.takeIf { it >= 0 })
            controller = instead?.let { others[it] } ?: p
            publish(); return
        }
        val ranked = list.map(::candidate)
        val at = list.indexOfFirst { it.sessionToken == controller?.sessionToken }.takeIf { it >= 0 && stay }
        val next = choose(ranked, at)?.let { list[it] }
        if (next?.sessionToken != controller?.sessionToken) controller = next
        publish()
    }

    private fun candidate(c: MediaController): Candidate {
        val state = c.playbackState?.state
        val playing = state == PlaybackState.STATE_PLAYING
        // the car's radio has no title of its own: while it plays, its station counts as one
        return Candidate(playing, titled(c) || radio(c, playing, CarRadio::named) == true, idle(state))
    }
    private fun <T> radio(c: MediaController, playing: Boolean, ask: (Context, String?, MediaMetadata?, Boolean) -> T): T? =
        if (c.packageName == CarRadio.PACKAGE) appContext?.let { ask(it, c.packageName, c.metadata, playing) } else null

    /**
     * Pure: which of [others] is shown instead of the [pinned] session (the driver's own choice, Bluetooth); null: the
     * pinned one. It stays while it plays a song. Otherwise another that really plays a song is what is heard (the phone plays
     * through CoastPlay, say, in a profile that is still set to Bluetooth), and it stays when paused, so Play goes on with it.
     * The car's Bluetooth also says it plays without a song while the phone plays through CoastPlay (seen on a car, 2026-12-29):
     * then only one that really plays is shown instead. While the pinned one has nothing at all (no song, not paused either), any other that has a song. [current]: the one of
     * them shown now.
     */
    fun insteadOf(pinned: Candidate, others: List<Candidate>, current: Int?): Int? {
        if (pinned.playing && pinned.hasTitle) return null
        val next = choose(others, current)?.takeIf { others[it].hasTitle } ?: return null
        return next.takeIf { others[it].playing || !pinned.playing && (it == current || !pinned.hasTitle && pinned.idle) }
    }

    /** Pure: [best], but the session shown now ([current]) stays while no other one really plays (so a pause keeps it). */
    fun choose(list: List<Candidate>, current: Int?): Int? {
        val b = best(list) ?: return null
        val c = current?.let { list.getOrNull(it) } ?: return b
        return if (c.hasTitle && (c.playing || !(list[b].playing && list[b].hasTitle))) current else b
    }

    /** Pure: whether [next] differs from [prev] in a way the screen shows (a position more than 2 s off counts). */
    fun changed(prev: NowPlaying?, next: NowPlaying): Boolean {
        if (prev == null) return true
        if (prev.title != next.title || prev.artist != next.artist || prev.app != next.app || prev.packageName != next.packageName ||
            prev.playing != next.playing || prev.durationMs != next.durationMs || prev.art !== next.art || prev.speed != next.speed) return true
        return kotlin.math.abs(prev.positionNow(next.at) - next.positionMs) > 2000
    }

    /** What [best] needs to know about a session. */
    data class Candidate(val playing: Boolean, val hasTitle: Boolean, val idle: Boolean = false)

    /** Pure: whether a session in [state] neither plays, is about to, nor is paused: it says nothing, has stopped or can't play. */
    fun idle(state: Int?): Boolean = state != PlaybackState.STATE_PAUSED && !CarButtons.sessionActive(state)

    /**
     * Pure: which session to show (index, newest first in the list). Playing with a title wins, then anything
     * with a title, then the newest. A session that claims to play but has no title (AutoKit's always does,
     * even with nothing on) never wins over a real one. One that has no title and is [Candidate.idle] is never shown: the
     * car's Bluetooth always has such a session, and while CoastPlay's song had no title it read "Playing from Bluetooth".
     */
    fun best(list: List<Candidate>): Int? {
        if (list.isEmpty()) return null
        list.indexOfFirst { it.playing && it.hasTitle }.takeIf { it >= 0 }?.let { return it }
        list.indexOfFirst { it.hasTitle }.takeIf { it >= 0 }?.let { return it }
        list.indexOfFirst { !it.playing && !it.idle }.takeIf { it >= 0 }?.let { return it }
        return list.indexOfFirst { it.playing }.takeIf { it >= 0 }
    }

    private fun publish() {
        val c = controller ?: run { _now.value = null; return }
        val prev = _now.value
        val md = c.metadata
        val st = c.playbackState
        val pm = appContext?.packageManager
        val app = pinnedLabel?.takeIf { isPinned(c) } ?: runCatching { pm!!.getApplicationLabel(pm.getApplicationInfo(c.packageName, 0)).toString() }.getOrDefault(c.packageName)
        val playing = st?.state == PlaybackState.STATE_PLAYING
        val station = radio(c, playing, CarRadio::of)
        val plain = if (station == null) CarRadio.plain(c.packageName, md) else null
        val next = NowPlaying(
            title = station?.name ?: md?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf(::realTitle) ?: plain?.first.orEmpty(),
            artist = if (station != null) station.line else plain?.second ?: md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST).orEmpty(),
            app = app,
            packageName = c.packageName,
            playing = playing,
            positionMs = st?.position ?: 0,
            at = st?.lastPositionUpdateTime?.takeIf { it > 0 } ?: SystemClock.elapsedRealtime(),
            speed = st?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
            durationMs = md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0,
            // a station's logo; there is no cover to look for by its name
            art = if (station != null) station.logo else (md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART))?.let { same(prev?.art, it) }
                ?: ArtLookup.get(md?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
                    md?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
                    // found on the lookup's own thread: publish only ever runs on the main one, so songs stay in order
                    md?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()) { main.post { publish() } },
        )
        // Bluetooth phones send the play position every second; the screen moves the bar by itself, so only real
        // changes (song, play/pause, cover, a seek) are passed on. Redrawing every second slowed the head unit.
        // (right after the driver moved it, a small step counts too)
        if (!changed(prev, next) && (SystemClock.elapsedRealtime() > seekUntil || next.positionMs == prev?.positionMs)) return
        seekUntil = 0L
        _now.value = next
        // what was played last (media/Played.kt), and a sleep timer that waits for the end of the song
        appContext?.let { PlayedStore.heard(it, next, md?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)?.takeIf { id -> id.isNotBlank() }) }
        SleepTimer.heard(next)
    }

    /** Every read of a session's metadata unpacks its cover anew: the bitmap shown already is kept when it is the same picture. */
    private fun same(old: Bitmap?, new: Bitmap): Bitmap =
        if (old != null && old !== new && !old.isRecycled && !new.isRecycled && old.width == new.width && old.height == new.height &&
            runCatching { old.sameAs(new) }.getOrDefault(false)) old else new

    /** Play on [c], from the car's own play button: the chosen Bluetooth source starts as with the button on the screen ([playPause]). Main thread. */
    fun playOn(c: MediaController) {
        if (isPinned(c)) return BluetoothAudio.play()
        playRequest(c.packageName, c.playbackState?.state, titled(c), key = {
            // Address the displayed session only. A global media key can start the car's Bluetooth player.
            val at = SystemClock.uptimeMillis()
            val down = KeyEvent(at, at, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 0)
            val accepted = c.dispatchMediaButtonEvent(down)
            if (accepted) runCatching { c.dispatchMediaButtonEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP)) }
            accepted
        }, transport = { c.transportControls.play() })
    }

    /** Ask an idle projection session to start the phone's queue, never to toggle or choose a track. */
    internal fun playRequest(pkg: String, state: Int?, hasTitle: Boolean, key: () -> Boolean, transport: () -> Unit) {
        val idle = state == null || state == PlaybackState.STATE_NONE || state == PlaybackState.STATE_STOPPED ||
            (state == PlaybackState.STATE_PAUSED && !hasTitle)
        if (idle && pkg in org.oceanlive.nova.icc.CoastPlaySwap.PACKAGES && runCatching(key).getOrDefault(false)) return
        transport()
    }

    /** A source tap selects its existing session without toggling playback or pinning it over other apps. */
    internal fun selectSession(pkg: String) {
        if (pinned != null) return
        val next = watches.firstOrNull { it.c.packageName == pkg }?.c ?: return
        controller = next
        publish()
    }

    /** Until when a position counts as the answer to the driver's own seek. Main thread. */
    private var seekUntil = 0L

    internal fun seekFraction(track: NowPlaying, fraction: Float) {
        val c = controller ?: return
        if (_now.value !== track || track.durationMs <= 0L || track.packageName != c.packageName) return
        if (((c.playbackState?.actions ?: 0L) and PlaybackState.ACTION_SEEK_TO) == 0L) return
        seekUntil = SystemClock.elapsedRealtime() + 2_000
        c.transportControls.seekTo((track.durationMs * fraction.coerceIn(0f, 1f).toDouble()).toLong())
    }

    fun playPause() {
        val c = controller ?: return
        if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause()
        else playOn(c)
    }
    private fun isPinned(c: MediaController) = pinned != null && c.sessionToken == pinned?.sessionToken
    /** Play / pause outright (not a toggle): voice commands, where the player may be paused only for a moment. */
    fun play() {
        val c = controller ?: return
        playOn(c)
    }
    fun pause() { controller?.transportControls?.pause() }
    /**
     * Pauses all that plays (the sleep timer): every player that says it does, Driftwood's own radio, and what has no player to
     * talk to (a video in a page) by taking the sound for a moment. Main thread.
     */
    fun pauseAll(context: Context) {
        val c = context.applicationContext
        for (m in (watches.map { it.c } + listOfNotNull(controller)).distinctBy { it.sessionToken }) if (m.playbackState?.state == PlaybackState.STATE_PLAYING) runCatching { m.transportControls.pause() }
        val own = org.oceanlive.nova.bb.InApp
        if (own.mode != own.EXTERNAL && own.playing) runCatching { own.toggle() }
        main.postDelayed({ runCatching {
            val am = c.getSystemService(android.media.AudioManager::class.java) ?: return@postDelayed
            if (!am.isMusicActive) return@postDelayed
            val held = android.media.AudioManager.OnAudioFocusChangeListener { }
            @Suppress("DEPRECATION")
            if (am.requestAudioFocus(held, android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.AUDIOFOCUS_GAIN) == android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED) am.abandonAudioFocus(held)
        } }, 2_500)
    }
    fun next() { controller?.transportControls?.skipToNext() }
    fun previous() { controller?.transportControls?.skipToPrevious() }

    /** Opens the app that's playing. */
    fun open(context: Context) {
        if (controller?.let(::isPinned) == true) return      // Bluetooth: the phone is the app
        val pkg = controller?.packageName ?: return
        if (org.oceanlive.nova.icc.CoastPlaySwap.openFromNova(context, pkg)) return     // CoastPlay: its drive window while driving
        context.packageManager.getLaunchIntentForPackage(pkg)?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** For the screenshot tests. */
    fun setForPreview(n: NowPlaying?, allowed: Boolean = true) { _now.value = n; _allowed.value = allowed }
}
