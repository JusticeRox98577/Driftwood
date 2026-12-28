package org.oceanlive.nova.media

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.CoastPlaySwap
import org.oceanlive.nova.ui.OpenApp

/**
 * Plays a song or station from the list again, as far as its app lets others ask for one: by its own name for it, by a
 * search, or, when the app isn't running, by Android's "play this" request, which opens it. Else the app is just opened.
 */
object PlayAgain {
    enum class Way { ID, SEARCH, ASK, OPEN }

    /**
     * Pure: what to try, in this order. [actions]: what the app's player takes (PlaybackState; null: it has none now),
     * [asks]: whether the app answers Android's request. ASK and OPEN bring the app to the front, so they stand alone and
     * go out with the tap, never later by themselves.
     */
    fun ways(song: Played.Song, actions: Long?, asks: Boolean): List<Way> {
        if (Played.phone(song.pkg)) return emptyList()
        val inApp = if (actions == null) emptyList() else listOfNotNull(
            Way.ID.takeIf { song.id != null && actions and PlaybackState.ACTION_PLAY_FROM_MEDIA_ID != 0L },
            Way.SEARCH.takeIf { actions and PlaybackState.ACTION_PLAY_FROM_SEARCH != 0L })
        return inApp.ifEmpty { listOf(if (asks) Way.ASK else Way.OPEN) }
    }

    /** Pure: what the app is asked to look for. */
    fun query(s: Played.Song): String = listOf(s.title, s.artist).filter { it.isNotBlank() }.joinToString(" ")

    /** Pure: whether the app plays [s] now, as far as the titles tell. */
    fun plays(n: NowPlaying?, s: Played.Song): Boolean = n != null && n.playing && n.packageName == s.pkg &&
        (n.title.contains(s.title, ignoreCase = true) || s.title.contains(n.title, ignoreCase = true) && n.title.isNotBlank())

    /** An app gets this long to start what it was asked for. */
    private const val LOOK_MS = 5_000L
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var token = 0

    private fun ask(s: Played.Song) = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).setPackage(s.pkg).putExtra(SearchManager.QUERY, query(s))
        .putExtra(MediaStore.EXTRA_MEDIA_TITLE, s.title).apply { if (s.artist.isNotBlank()) putExtra(MediaStore.EXTRA_MEDIA_ARTIST, s.artist) }

    /** A tap on [s]. [say]: the words for the driver, now or once it is known how it went. Main thread. */
    fun play(context: Context, s: Played.Song, say: (String) -> Unit) {
        val c = context.applicationContext
        if (!Driving.mayOpen(s.pkg, Hub.state.value.vehicle)) { say(Driving.parkOnly(Hub.state.value.vehicle)); return }
        val session = Media.sessionFor(c, s.pkg)
        val asks = s.pkg !in CoastPlaySwap.PACKAGES && runCatching { c.packageManager.resolveActivity(ask(s), 0) != null }.getOrDefault(false)
        val ways = ways(s, session?.playbackState?.actions, asks)
        // an app was chosen: from now on the apps are shown, not the phone
        if (ways.isNotEmpty() && BluetoothAudio.source.value == BluetoothAudio.Source.BLUETOOTH) BluetoothAudio.select(c, BluetoothAudio.Source.APPS)
        go(c, s, session, ways, ++token, say)
    }

    private fun go(c: Context, s: Played.Song, session: MediaController?, ways: List<Way>, mine: Int, say: (String) -> Unit) {
        when (ways.firstOrNull()) {
            null -> say("Only your phone can choose this one")
            Way.OPEN -> say(OpenApp.launch(c, s.pkg, s.app) ?: "${s.app} doesn't let others choose a song")
            Way.ASK -> OpenApp.view(c, ask(s), "Couldn't open ${s.app}.")?.let(say)
            else -> {
                val t = session?.transportControls ?: return
                runCatching { if (ways.first() == Way.ID) t.playFromMediaId(s.id, null) else t.playFromSearch(query(s), null) }
                main.postDelayed({
                    if (mine != token || plays(Media.now.value, s)) return@postDelayed
                    if (ways.size > 1) go(c, s, session, ways.drop(1), mine, say) else say("${s.app} didn't start it. Look for it there")
                }, LOOK_MS)
            }
        }
    }
}
