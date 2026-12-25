package org.oceanlive.nova.media

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.oceanlive.nova.icc.CarButtons

/**
 * Which app the track buttons are about while nothing plays (CarButtons.sessionScore): the one that began to play last, or
 * was last sent one. So "play" goes back to what "pause" stopped, whatever is on screen, and not to a paused phone. Fed by
 * Media, which watches every session, and by CarButtonsRunner, which sends the buttons. No Android in it (LastPlayerTest);
 * the main thread's, [player] may be read from any.
 */
class LastPlayer {
    /** [session]: it has a media session now, as far as anybody watches; [takesTracks]: that says it takes next, previous, play and pause. */
    data class Player(val pkg: String, val session: Boolean, val takesTracks: Boolean)

    private val now = MutableStateFlow<Player?>(null)
    val player: StateFlow<Player?> get() = now

    /**
     * [pkg]'s session (its [state] and [actions]: PlaybackState) began to play, or was sent a track button. Not noted (false):
     * one that says it plays but has no song (AutoKit always says so). [watched]: whether its end would be heard of.
     */
    fun isNow(pkg: String, state: Int?, actions: Long, watched: Boolean, titled: () -> Boolean): Boolean {
        if (pkg != now.value?.pkg && CarButtons.sessionActive(state) && !titled()) return false
        now.value = Player(pkg, watched, CarButtons.takesTracks(actions))
        return true
    }

    /** Driftwood's own player was sent one: it has no session. */
    fun isOwn(pkg: String) { now.value = Player(pkg, session = false, takesTracks = true) }

    /** [pkg]'s session changed: what it takes may be another thing now. */
    fun changed(pkg: String, actions: Long) { val p = now.value; if (p?.pkg == pkg) now.value = Player(pkg, true, CarButtons.takesTracks(actions)) }

    /** The sessions there are now ([list]: whose, and their actions). The app stays the last one also without a session. */
    fun sessions(list: List<Pair<String, () -> Long>>) {
        val p = now.value ?: return
        val it = list.firstOrNull { it.first == p.pkg }
        if (it != null) changed(p.pkg, it.second()) else now.value = p.copy(session = false)
    }

    private var aside = false
    private var quietAt: Long? = null

    /**
     * Whether the track buttons are about something else than CoastPlay ([coast]), also over its screen: a player of the head unit's
     * own is heard ([players]: whose, and whether it plays, or changes songs, with a song), and CoastPlay isn't. The car's
     * Bluetooth doesn't count: that is the phone, which CoastPlay has too. Once that player is paused it stays so, or "play" would
     * start CarPlay's music instead: until CoastPlay plays, another one was the last, its session is gone, or [KEPT_MS] are over.
     */
    fun besidesCoast(players: List<Pair<String, Boolean>>, coast: Collection<String>, at: Long): Boolean {
        val others = players.filter { it.first !in coast && !it.first.contains("bluetooth", true) }
        val heard = others.any { it.second }
        val quiet = if (heard) null else quietAt ?: at
        quietAt = quiet
        aside = players.none { it.second && it.first in coast } &&
            (heard || aside && quiet != null && at - quiet < KEPT_MS && others.any { it.first == now.value?.pkg })
        return aside
    }

    companion object {
        /** A pause longer than this is over: whoever gets in again and has CarPlay on the screen means CarPlay. */
        const val KEPT_MS = 30 * 60_000L
    }

    /** Android shares no sessions any more. */
    fun forget() { now.value = null }
}
