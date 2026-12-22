package org.oceanlive.nova.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

/**
 * Album art for sessions that send none (Bluetooth from the phone: the ICC's Android 8.1 can't receive cover
 * art over AVRCP). Looks the song up by artist and title in Apple's public iTunes search (no account, no key)
 * and keeps the last 30 covers in memory. Only the artist and title are sent, and only while Settings, Media,
 * "Look up cover art online" is on (default on).
 */
object ArtLookup {
    private val cache = object : LinkedHashMap<String, Bitmap?>(32, .75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Bitmap?>) = size > 30
    }
    private val asked = HashSet<String>()

    /** Prefs "nova": "Look up cover art online". */
    const val PREF = "artLookup"
    @Volatile private var on = true
    private fun prefs(c: android.content.Context) = c.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE)
    /** Reads the switch (media/Media.kt start, Settings). */
    fun load(c: android.content.Context): Boolean = runCatching { prefs(c).getBoolean(PREF, true) }.getOrDefault(true).also { on = it }
    fun setEnabled(c: android.content.Context, enabled: Boolean) { prefs(c).edit().putBoolean(PREF, enabled).apply(); on = enabled }

    fun key(artist: String, title: String) = "${artist.trim().lowercase()}|${title.trim().lowercase()}"

    /** The cover if it is known; otherwise starts a lookup and calls [ready] once one is found. */
    @Synchronized fun get(artist: String, title: String, album: String = "", ready: () -> Unit): Bitmap? {
        if (!on || title.isBlank()) return null
        val k = key(artist, title) + "|" + album.trim().lowercase()
        if (cache.containsKey(k)) return cache[k]
        if (!asked.add(k)) return null
        thread(name = "art", isDaemon = true) {
            val bmp = runCatching { fetch(artist, title, album) }.getOrNull()
            synchronized(this) { cache[k] = bmp; asked.remove(k) }
            if (bmp != null) ready()
        }
        return null
    }

    /** Pure: the search address (several results, so the right one can be picked). */
    fun searchUrl(artist: String, title: String): String =
        "https://itunes.apple.com/search?media=music&entity=song&limit=15&term=" + URLEncoder.encode("$artist ${clean(title)}".trim(), "UTF-8")

    /** Pure: a name for comparing: lower case, no "(feat. …)", "[…]", " - Remastered…", accents or punctuation. */
    fun clean(s: String): String = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .lowercase()
        .replace(Regex("\\s*[(\\[][^)\\]]*[)\\]]"), " ")
        .replace(Regex("\\s+-\\s+.*(remaster|version|edit|mix|live|mono|stereo|single).*$"), " ")
        .replace(Regex("\\b(feat|ft|featuring)\\b.*$"), " ")
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("\\s+"), " ").trim()

    private fun same(a: String, b: String): Boolean {
        val x = clean(a); val y = clean(b)
        return x.isNotEmpty() && y.isNotEmpty() && (x == y || x.startsWith(y) || y.startsWith(x))
    }

    /**
     * Pure: the 600 px cover from a search answer, only from a result whose artist and song match (album too,
     * when the phone sent one and a result has it); null when nothing matches, so a wrong cover is never shown.
     */
    fun artUrl(json: String, artist: String = "", title: String = "", album: String = ""): String? = runCatching {
        val r = JSONObject(json).getJSONArray("results")
        val items = (0 until r.length()).map { r.getJSONObject(it) }
        val match = if (title.isBlank()) items.firstOrNull() else {
            val ok = items.filter { o ->
                same(o.optString("trackName"), title) && (artist.isBlank() || same(o.optString("artistName"), artist) ||
                    clean(o.optString("artistName")).contains(clean(artist).substringBefore(" ")))
            }
            ok.firstOrNull { album.isNotBlank() && same(it.optString("collectionName"), album) } ?: ok.firstOrNull()
        }
        match?.optString("artworkUrl100")?.ifEmpty { null }?.replace("100x100bb", "600x600bb")
    }.getOrNull()

    private fun fetch(artist: String, title: String, album: String): Bitmap? {
        val answer = read(searchUrl(artist, title)) ?: return null
        val url = artUrl(String(answer), artist, title, album) ?: return null
        val bytes = read(url) ?: return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    private fun read(url: String): ByteArray? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 10000
        return if (c.responseCode == 200) c.inputStream.use { it.readBytes() } else null
    }
}
