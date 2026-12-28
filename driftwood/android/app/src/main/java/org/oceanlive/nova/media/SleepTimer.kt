package org.oceanlive.nova.media

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The sleep timer: pauses what plays after 15, 30 or 60 minutes, or at the end of the song. One timer, no loop: the end of a
 * song is worked out from what the player says, and again whenever it says something new. Gone with a restart of Driftwood,
 * as the music is.
 */
object SleepTimer {
    enum class Choice(val label: String, val minutes: Int = 0) { OFF("Off"), M15("15 min", 15), M30("30 min", 30), M60("60 min", 60), SONG("End of song") }

    /** [ends]: when it pauses (time since boot); null: not known now (the song stands still, or its length isn't told). [song]: the one it waits for. */
    data class State(val choice: Choice = Choice.OFF, val ends: Long? = null, val song: String? = null)

    /** A song is stopped this much before its end, or the next one is heard already. */
    const val LEAD_MS = 400L

    /** Pure: when the song that plays is over; null: it stands still, or nobody knows how long it is (a station). */
    fun songEnds(n: NowPlaying?, boot: Long): Long? {
        if (n == null || !n.playing || n.durationMs <= 0) return null
        val left = (n.durationMs - n.positionNow(boot)).coerceAtLeast(0)
        return boot + (left / n.speed.coerceAtLeast(.1f)).toLong()
    }

    /** Pure: what a tap on [c] sets, with [n] playing. Null: [c] can't be had now ([noSong] says why). */
    fun chosen(c: Choice, n: NowPlaying?, boot: Long): State? = when (c) {
        Choice.OFF -> State()
        Choice.SONG -> if (n == null || n.title.isBlank() || n.durationMs <= 0) null else State(c, songEnds(n, boot)?.let { it - LEAD_MS }, Played.key(n.title, n.artist))
        else -> State(c, boot + c.minutes * 60_000L)
    }
    fun noSong(n: NowPlaying?): String = if (n == null || n.title.isBlank()) "Play a song first" else "Nobody knows when this ends. Choose minutes"

    /** Pure: the player said [n]: whether it pauses now (another song began), and the timer as it is then. */
    fun heard(s: State, n: NowPlaying?, boot: Long): Pair<Boolean, State> = when {
        s.choice != Choice.SONG -> false to s
        n == null || n.title.isBlank() -> false to s.copy(ends = null)
        Played.key(n.title, n.artist) != s.song -> n.playing to if (n.playing) State() else s.copy(ends = null)
        else -> false to s.copy(ends = songEnds(n, boot)?.let { it - LEAD_MS })
    }

    /** Pure: the line under its name. */
    fun line(s: State, boot: Long): String = when (s.choice) {
        Choice.OFF -> "Pauses the music by itself"
        Choice.SONG -> "Pauses at the end of this song"
        else -> "Pauses in ${minutesLeft(s, boot)} min"
    }
    fun minutesLeft(s: State, boot: Long): Int = (((s.ends ?: boot) - boot + 59_999) / 60_000).toInt().coerceAtLeast(1)

    // ---- on the car (main thread) ----

    private val state = MutableStateFlow(State())
    val flow: StateFlow<State> get() = state
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var app: Context? = null
    private val up = Runnable { state.value = State(); app?.let { Media.pauseAll(it) } }

    private fun set(s: State) {
        if (s == state.value) return
        state.value = s
        main.removeCallbacks(up)
        s.ends?.let { main.postDelayed(up, (it - SystemClock.elapsedRealtime()).coerceAtLeast(0)) }
    }

    /** A tap on [c]; null, or why it can't be. */
    fun choose(context: Context, c: Choice): String? {
        app = context.applicationContext
        val n = Media.now.value
        set(chosen(c, n, SystemClock.elapsedRealtime()) ?: return noSong(n))
        return null
    }

    /** From Media, whenever the song shown changed. */
    fun heard(n: NowPlaying?) {
        if (state.value.choice != Choice.SONG) return
        val (now, s) = heard(state.value, n, SystemClock.elapsedRealtime())
        set(s)
        if (now) app?.let { Media.pauseAll(it) }
    }

    /** For the picture tests. */
    internal fun setForPreview(s: State) { state.value = s }
}
