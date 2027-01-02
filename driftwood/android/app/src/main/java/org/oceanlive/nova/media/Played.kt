package org.oceanlive.nova.media

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.oceanlive.nova.icc.CoastPlaySwap

/**
 * Pure: the songs and stations played last, and the driver's favorites (PlayedTest). Fed by what the players say anyway
 * ([PlayedStore], from Media): nothing is asked for it.
 */
object Played {
    /** So many without a star are kept, the oldest go first; and so many stars at most. */
    const val MOST = 40
    const val MOST_STARS = 60
    /** Skipped sooner than this: it wasn't listened to, and isn't kept. */
    const val SHORT_MS = 15_000L

    /**
     * One song or station. [at]: when it was played last, [star]: when it got its star (0: it has none), both ms since 1970.
     * [id]: what the app itself calls it, where it says so.
     */
    data class Song(val title: String, val artist: String, val app: String, val pkg: String, val at: Long, val station: Boolean = false, val star: Long = 0L, val id: String? = null) {
        val starred: Boolean get() = star > 0
        val key: String get() = key(title, artist)
    }

    /** The one that is on: how long it was heard so far, since when it plays now (time since boot; null: paused), and how it stood in the list before. */
    data class On(val key: String, val heardMs: Long, val since: Long?, val before: Song?)

    data class State(val songs: List<Song> = emptyList(), val on: On? = null) {
        val last: List<Song> get() = songs.filter { it.at > 0 && !coast(it.pkg) }.sortedByDescending { it.at }
        val stars: List<Song> get() = songs.filter { it.starred && !coast(it.pkg) }.sortedByDescending { it.star }
    }

    /** The same song from another app, or written in other capitals, is the same song. */
    fun key(title: String, artist: String): String = title.trim().lowercase() + "\n" + artist.trim().lowercase()

    /**
     * CarPlay and Android Auto take no song by name: one from there could never be played again from the list, so none is kept,
     * and those an earlier Driftwood kept aren't shown.
     */
    fun coast(pkg: String?): Boolean = pkg in CoastPlaySwap.PACKAGES

    /** What a player says is no song: nothing, or the advert between two of them. */
    private fun counts(title: String): Boolean = title.isNotBlank() && !title.trim().equals("Advertisement", ignoreCase = true)

    /** What a player said: [n], and what it calls the song ([id]), at [boot] (time since boot) and [now] (ms since 1970). */
    fun heard(s: State, n: NowPlaying?, id: String?, boot: Long, now: Long): State {
        if (n == null || coast(n.packageName) || !counts(n.title)) return paused(s, boot)
        val key = key(n.title, n.artist)
        val on = s.on
        if (on != null && on.key == key) {
            val at = if (n.playing) on.copy(since = on.since ?: boot) else on.copy(heardMs = heardFor(on, boot), since = null)
            // its length and its own name may come a moment after its title
            return s.copy(on = at, songs = s.songs.map { if (it.key == key) it.copy(station = station(n), app = n.app, pkg = n.packageName, id = id ?: it.id.takeIf { _ -> it.pkg == n.packageName }) else it })
        }
        if (!n.playing) return paused(s, boot)
        // the artist comes a moment after the title with some players: still the one that began just now
        val late = on != null && on.before == null && on.key == key(n.title, "") && heardFor(on, boot) < SHORT_MS
        val left = if (late) s.songs.filterNot { it.key == on!!.key } else ended(s, boot).songs
        val before = left.firstOrNull { it.key == key && !coast(it.pkg) }     // one that isn't shown gives nothing on
        val song = Song(n.title.trim(), n.artist.trim(), n.app, n.packageName, now, station(n), before?.star ?: 0L, id ?: before?.id?.takeIf { before.pkg == n.packageName })
        return State(trim(listOf(song) + left.filterNot { it.key == key }), On(key, 0L, boot, before))
    }

    private fun station(n: NowPlaying): Boolean = n.durationMs <= 0 && !phone(n.packageName)

    /** A phone's music over Bluetooth: the phone alone decides what plays. */
    fun phone(pkg: String): Boolean = pkg == "com.android.bluetooth"

    private fun heardFor(on: On, boot: Long): Long = on.heardMs + (on.since?.let { (boot - it).coerceAtLeast(0) } ?: 0L)
    private fun paused(s: State, boot: Long): State = s.on?.takeIf { it.since != null }?.let { s.copy(on = it.copy(heardMs = heardFor(it, boot), since = null)) } ?: s

    /** The one that was on is over: heard for a moment only, it stands as it stood before (or not at all). A star stays. */
    private fun ended(s: State, boot: Long): State {
        val on = s.on ?: return s
        if (heardFor(on, boot) >= SHORT_MS) return s.copy(on = null)
        return State(s.songs.mapNotNull { if (it.key != on.key) it else if (on.before == null && !it.starred) null else it.copy(at = on.before?.at ?: 0L) })
    }

    private fun trim(songs: List<Song>): List<Song> {
        val keep = songs.filter { !it.starred && !coast(it.pkg) }.sortedByDescending { it.at }.take(MOST).toSet()
        return songs.filter { it.starred || coast(it.pkg) || it in keep }
    }

    /** The star of [key] on or off. Null: there are [MOST_STARS] already. */
    fun star(s: State, key: String, now: Long): State? {
        val song = s.songs.firstOrNull { it.key == key } ?: return s
        if (!song.starred && s.stars.size >= MOST_STARS) return null
        // without its star, one that isn't among the last played is gone
        return s.copy(songs = trim(s.songs.map { if (it.key == key) it.copy(star = if (it.starred) 0L else now) else it }.filter { it.starred || it.at > 0 }))
    }

    /** All that has no star is forgotten. */
    fun forget(s: State): State = State(s.songs.filter { it.starred }.map { it.copy(at = 0L) })

    // ---- kept on the car ----

    fun encode(songs: List<Song>): String = JSONArray().apply {
        for (s in songs) put(JSONObject().put("t", s.title).put("a", s.artist).put("n", s.app).put("p", s.pkg).put("at", s.at).apply {
            if (s.station) put("r", true); if (s.starred) put("s", s.star); s.id?.let { put("id", it) }
        })
    }.toString()

    /** Anything unreadable is left out. */
    fun decode(text: String?): List<Song> = runCatching {
        val a = JSONArray(text ?: return emptyList())
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            Song(o.optString("t").takeIf { it.isNotBlank() } ?: return@mapNotNull null, o.optString("a"), o.optString("n"), o.optString("p"), o.optLong("at"), o.optBoolean("r"), o.optLong("s"),
                o.optString("id").takeIf { it.isNotEmpty() })
        }.distinctBy { it.key }
    }.getOrDefault(emptyList())

    /** "Station" or the artist, and the app it came from. */
    fun line(s: Song): String = listOf(s.artist.ifBlank { if (s.station) "Station" else "" }, if (phone(s.pkg)) "Phone" else s.app).filter { it.isNotBlank() }.distinct().joinToString(", ")
}

/**
 * What was played, kept in this car only: in no log, no backup and nobody's account. Each driver has their own list
 * (profile/Profiles.kt tells who drives). Main thread, but [flow] is anyone's.
 */
object PlayedStore {
    const val FILE = "played"
    private const val LIST = "list"

    private val state = MutableStateFlow(Played.State())
    val flow: StateFlow<Played.State> get() = state
    private var driver: String? = null
    private var loaded = false
    /** What played as a guest came or went: it stays out of the next one's list, also when its cover, its artist or a pause is told later. */
    private var carried: NowPlaying? = null
    /** (an artist may be told later than the title, but two that are known and differ are two songs) */
    internal fun same(a: NowPlaying, b: NowPlaying) = a.packageName == b.packageName && a.title == b.title && (a.artist == b.artist || a.artist.isBlank() || b.artist.isBlank())

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private fun at(id: String?) = if (id == null) LIST else "$LIST-$id"

    private fun load(c: Context) {
        if (loaded) return
        loaded = true
        state.value = Played.State(runCatching { Played.decode(prefs(c).getString(at(driver), null)) }.getOrDefault(emptyList()))
    }

    private fun set(c: Context, s: Played.State) {
        val was = state.value
        state.value = s
        // a guest's is gone with them: never written down
        if (s.songs != was.songs && driver != org.oceanlive.nova.profile.Profile.GUEST) runCatching { prefs(c).edit().putString(at(driver), Played.encode(s.songs)).apply() }
    }

    /** From Media, whenever the song shown changed; [id]: what the app calls it. */
    fun heard(c: Context, n: NowPlaying?, id: String?) {
        load(c)
        val was = carried
        if (n != null && was != null) { if (same(was, n)) { if (was.artist.isBlank()) carried = n; return }; carried = null }
        // a station of the car's radio is one entry, whatever it plays
        val n = if (n?.packageName == CarRadio.PACKAGE) n.copy(artist = "") else n
        set(c, Played.heard(state.value, n, id, SystemClock.elapsedRealtime(), System.currentTimeMillis()))
    }

    /** The page opens: the list from before is there, also when nothing has played yet. */
    fun open(c: Context) = load(c)

    /** False: too many stars. */
    fun star(c: Context, song: Played.Song): Boolean {
        load(c)
        set(c, Played.star(state.value, song.key, System.currentTimeMillis()) ?: return false)
        return true
    }

    fun forget(c: Context) { load(c); set(c, Played.forget(state.value)) }

    /**
     * [id] drives now. The list from before anybody was known goes to the first driver there is; the song that plays goes on in
     * the new driver's list.
     */
    fun driver(c: Context, id: String?) {
        if (loaded && id == driver) return
        if (id != null) runCatching {
            val p = prefs(c)
            if (p.contains(LIST)) p.edit().apply { if (!p.contains(at(id))) putString(at(id), p.getString(LIST, null)); remove(LIST) }.commit()
        }
        val guest = org.oceanlive.nova.profile.Profile.GUEST
        // the song that plays is the guest's, or the driver's before them: it doesn't go on in the other's list
        val apart = driver == guest || id == guest
        driver = id; loaded = false
        carried = if (apart) Media.now.value else null
        if (apart) load(c) else heard(c, Media.now.value, null)
    }

    /** A driver was taken off this car. */
    fun gone(c: Context, id: String) { runCatching { prefs(c).edit().remove(at(id)).apply() } }

    /** For the picture tests. */
    internal fun setForPreview(songs: List<Played.Song>) { loaded = true; state.value = Played.State(songs) }
}
