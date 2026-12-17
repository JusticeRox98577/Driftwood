package org.oceanlive.nova.media

import android.content.ComponentName
import android.content.Context
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Bluetooth audio from the owner's phone, played and shown by Nova.
 *
 * On the Ocean's ICC the car's own media sources (Bluetooth, USB) are served by Harman's media browser
 * service, which is open to other apps. Nova connects to it like any media app's browser, finds the
 * Bluetooth source in its tree, asks it to play (the car then switches its audio to Bluetooth) and shows
 * what's playing from its session (the phone sends title and artist over AVRCP). On other head units,
 * Android's own Bluetooth sink service is tried.
 */
object BluetoothAudio {
    enum class Source { APPS, BLUETOOTH }

    /** Packages whose media browser can carry Bluetooth audio, in order: Android's Bluetooth app, then Harman's. */
    val PACKAGES = listOf("com.android.bluetooth", "com.harman.media.server")

    /** The media browser services those packages really have (found by asking Android, not by guessing names). */
    private fun candidates(c: Context): List<ComponentName> {
        val found = runCatching {
            c.packageManager.queryIntentServices(android.content.Intent("android.media.browse.MediaBrowserService"), 0)
                .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
        }.getOrDefault(emptyList())
        return PACKAGES.flatMap { p -> found.filter { it.packageName == p } }
    }

    private val _source = MutableStateFlow(Source.APPS)
    val source: StateFlow<Source> = _source.asStateFlow()
    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status.asStateFlow()

    private var browser: MediaBrowser? = null
    private var connectedTo: ComponentName? = null
    private var btItem: String? = null
    private val tree = StringBuilder()
    private var appContext: Context? = null

    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    /** Call when Nova starts: reconnects if Bluetooth was the chosen source. */
    fun restore(context: Context) {
        appContext = context.applicationContext
        val s = runCatching { Source.valueOf(prefs(context).getString("mediaSource", "APPS")!!) }.getOrDefault(Source.APPS)
        _source.value = s
        if (s == Source.BLUETOOTH && browser == null) connect(context, 0, playWhenReady = false)
    }

    fun select(context: Context, s: Source) {
        appContext = context.applicationContext
        prefs(context).edit().putString("mediaSource", s.name).apply()
        _source.value = s
        if (s == Source.BLUETOOTH) {
            if (browser?.isConnected == true) play() else connect(context, 0, playWhenReady = true)
        } else {
            disconnect()
        }
    }

    private fun connect(context: Context, index: Int, playWhenReady: Boolean) {
        val c = context.applicationContext
        if (index == 0) { tree.setLength(0); tree.append("Browser services: ").append(candidates(c).joinToString { it.flattenToShortString() }.ifEmpty { "none" }).append('\n') }
        val target = candidates(c).getOrNull(index) ?: run { useSession(c, playWhenReady); return }
        _status.value = "Connecting to Bluetooth audio…"
        var b: MediaBrowser? = null
        b = MediaBrowser(c, target, object : MediaBrowser.ConnectionCallback() {
            override fun onConnected() {
                val br = b ?: return
                connectedTo = target
                val controller = MediaController(c, br.sessionToken)
                Media.pin(c, controller, "Bluetooth")
                _status.value = "Bluetooth audio connected"
                tree.append("Connected: ").append(target.flattenToShortString()).append('\n'); btItem = null
                explore(br, br.root, 0) { if (playWhenReady) play() }
            }
            override fun onConnectionFailed() {
                tree.append("Refused: ").append(target.flattenToShortString()).append('\n')
                browser = null; connect(c, index + 1, playWhenReady)
            }
            override fun onConnectionSuspended() { _status.value = "Bluetooth audio disconnected"; Media.pin(c, null, null); browser = null }
        }, null)
        browser = b
        runCatching { b.connect() }.onFailure { browser = null; connect(c, index + 1, playWhenReady) }
    }

    /**
     * No browser would talk to Nova: use the Bluetooth app's own media session instead (Nova sees sessions
     * through its notification listener). Play, pause and skip then go to the phone over AVRCP.
     */
    private fun useSession(c: Context, playWhenReady: Boolean) {
        val session = Media.sessionFor(c, "com.android.bluetooth")
        if (session == null) {
            _status.value = "Bluetooth audio not found. Is the phone connected to the car?"
            tree.append("No Bluetooth media session either\n")
            return
        }
        connectedTo = ComponentName(session.packageName, "session")
        Media.pin(c, session, "Bluetooth")
        tree.append("Using the Bluetooth media session\n")
        _status.value = "Bluetooth audio connected"
        if (playWhenReady) session.transportControls.play()
    }

    /** Walks the source's tree two levels deep, noting every item, and remembers the Bluetooth one. */
    private fun explore(b: MediaBrowser, id: String, depth: Int, done: () -> Unit) {
        var pending = 1
        fun finish() { if (--pending == 0) done() }
        fun visit(parent: String, level: Int) {
            b.subscribe(parent, object : MediaBrowser.SubscriptionCallback() {
                override fun onChildrenLoaded(parentId: String, children: MutableList<MediaBrowser.MediaItem>) {
                    b.unsubscribe(parentId)
                    for (item in children) {
                        val d = item.description
                        tree.append("  ".repeat(level)).append("- ").append(d.title).append(" [").append(item.mediaId)
                            .append(if (item.isBrowsable) ", folder" else "").append(if (item.isPlayable) ", playable" else "").append("]\n")
                        if (btItem == null && looksBluetooth(item.mediaId, d.title?.toString())) btItem = item.mediaId
                        if (item.isBrowsable && level < 1 && pending < 12) { pending++; visit(item.mediaId!!, level + 1) }
                    }
                    finish()
                }
                override fun onError(parentId: String) { tree.append("  ".repeat(level)).append("(can't list ").append(parentId).append(")\n"); finish() }
            })
        }
        visit(id, depth)
    }

    /** Pure: whether a media item is the Bluetooth source. */
    fun looksBluetooth(id: String?, title: String?): Boolean {
        val s = "${id.orEmpty()} ${title.orEmpty()}".lowercase()
        return "bluetooth" in s || "a2dp" in s || Regex("\\bbt\\b").containsMatchIn(s)
    }

    /** Starts Bluetooth playback: the Bluetooth source if one was found, else plain play. */
    fun play() {
        val c = Media.pinnedController() ?: return
        val id = btItem
        if (id != null) c.transportControls.playFromMediaId(id, null) else c.transportControls.play()
    }

    fun disconnect() {
        runCatching { browser?.disconnect() }
        browser = null; connectedTo = null; btItem = null
        appContext?.let { Media.pin(it, null, null) }
        _status.value = ""
    }

    /** What the service offers, for the media sources check. */
    fun describe(): String = buildString {
        append("Source chosen: ${_source.value}\n")
        append("Connected to: ${connectedTo?.flattenToShortString() ?: "nothing"}\n")
        append("Bluetooth item: ${btItem ?: "not found"}\n")
        append("Status: ${_status.value}\n")
        append("Tree:\n").append(tree.ifEmpty { "(empty)" })
    }
}
