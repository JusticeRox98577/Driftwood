package org.oceanlive.nova.media

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The owner's car only: whether the car's own Spotify, which has no screens to look for music in, lets Driftwood read its
 * library the way Android offers it (a media browser). It only looks: nothing is played, and a no is a no. What it found
 * stays on this screen; the log has the answer and the numbers, never a title.
 */
object SpotifyTest {
    const val PKG = "com.spotify.music"
    const val TAG = "DWSPOTIFY"
    private const val WAIT_S = 12L

    /** One entry of a page of the library. */
    data class Item(val title: String, val folder: Boolean, val playable: Boolean)

    /** What came of it. [connected]: null: no answer. [pages]: the first page (its name is empty), then what is in its folders; null: it didn't answer. */
    data class Found(val service: String?, val connected: Boolean?, val pages: List<Pair<String, List<Item>?>> = emptyList(),
        val session: Boolean = false, val actions: Long = 0)

    /** Pure: in words, for the page; [titles] false: for the log. */
    fun words(f: Found, titles: Boolean): String = buildString {
        when {
            f.service == null -> { append("Spotify isn't on this car, or offers no library"); return@buildString }
            f.connected == null -> append("Spotify didn't answer. Open it once, sign in, and try again")
            !f.connected -> append("Spotify said no: it doesn't let Driftwood read its library")
            else -> append("Spotify said yes: Driftwood can read its library")
        }
        for ((name, items) in f.pages) {
            append("\n").append(if (titles) name.ifEmpty { "First page" } else if (name.isEmpty()) "first page" else "a folder").append(": ")
            if (items == null) { append("no answer"); continue }
            append("${items.size} entries, ${items.count { it.folder }} folders, ${items.count { it.playable }} to play")
            if (titles) for (i in items.take(8)) append("\n   ").append(i.title)
        }
        append("\nPlay by search: ").append(can(f, PlaybackState.ACTION_PLAY_FROM_SEARCH))
        append("\nPlay an entry: ").append(can(f, PlaybackState.ACTION_PLAY_FROM_MEDIA_ID))
    }

    private fun can(f: Found, action: Long) = if (!f.session) "not known, nothing is playing" else if (f.actions and action != 0L) "yes" else "no"

    /** Asks Spotify. Blocking, a minute at most: off the main thread. */
    fun run(context: Context): Found {
        val c = context.applicationContext
        val service = runCatching { c.packageManager.queryIntentServices(Intent("android.media.browse.MediaBrowserService").setPackage(PKG), 0) }
            .getOrDefault(emptyList()).firstOrNull()?.serviceInfo?.let { ComponentName(it.packageName, it.name) } ?: return Found(null, null)
        val main = Handler(Looper.getMainLooper())
        val answered = CountDownLatch(1)
        var connected: Boolean? = null
        var browser: MediaBrowser? = null
        main.post {
            runCatching {
                browser = MediaBrowser(c, service, object : MediaBrowser.ConnectionCallback() {
                    override fun onConnected() { connected = true; answered.countDown() }
                    override fun onConnectionFailed() { connected = false; answered.countDown() }
                    override fun onConnectionSuspended() { answered.countDown() }
                }, null).also { it.connect() }
            }.onFailure { answered.countDown() }
        }
        try {
            answered.await(WAIT_S, TimeUnit.SECONDS)
            val b = browser
            val pages = ArrayList<Pair<String, List<Item>?>>()
            var state: PlaybackState? = null
            var session = false
            if (connected == true && b != null) {
                val first = children(main, b, b.root)
                pages += "" to first?.map { it.second }
                for ((id, item) in first.orEmpty().filter { it.second.folder }.take(3)) pages += item.title to children(main, b, id)?.map { it.second }
                state = runCatching { MediaController(c, b.sessionToken).playbackState }.getOrNull()
            }
            if (state == null) state = Media.sessionFor(c, PKG)?.playbackState
            session = state != null
            return Found(service.flattenToShortString(), connected, pages, session, state?.actions ?: 0)
        } finally { main.post { runCatching { browser?.disconnect() } } }
    }

    /** What is in [id], with the ids; null: no answer. */
    private fun children(main: Handler, b: MediaBrowser, id: String): List<Pair<String, Item>>? {
        val done = CountDownLatch(1)
        var got: List<Pair<String, Item>>? = null
        main.post {
            runCatching {
                b.subscribe(id, object : MediaBrowser.SubscriptionCallback() {
                    override fun onChildrenLoaded(parentId: String, children: MutableList<MediaBrowser.MediaItem>) {
                        got = children.map { it.mediaId.orEmpty() to Item(it.description.title?.toString().orEmpty(), it.isBrowsable, it.isPlayable) }
                        runCatching { b.unsubscribe(parentId) }; done.countDown()
                    }
                    override fun onError(parentId: String) { done.countDown() }
                })
            }.onFailure { done.countDown() }
        }
        done.await(WAIT_S, TimeUnit.SECONDS)
        return got
    }
}
