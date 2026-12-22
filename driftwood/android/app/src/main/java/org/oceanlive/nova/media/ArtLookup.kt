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
 * and keeps the last few covers in memory (8 MB). Only the artist and title are sent, and only while Settings, Media,
 * "Look up cover art online" is on (default on).
 */
object ArtLookup {
    private const val CACHE_BYTES = 8 * 1024 * 1024
    private const val RETRY_MS = 60_000L                 // after a failed lookup (no signal), not before this
    private const val MAX_ANSWER = 4_000_000

    private val covers by lazy {
        object : android.util.LruCache<String, Bitmap>(CACHE_BYTES) {
            override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
        }
    }
    /** Songs without a cover, with the time to ask again: never when nothing matched, soon when the lookup failed. */
    private val askAgainAt = object : LinkedHashMap<String, Long>(32, .75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Long>) = size > 200
    }
    private val asked = HashSet<String>()
    private fun nowMs() = System.nanoTime() / 1_000_000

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
        covers.get(k)?.let { return it }
        askAgainAt[k]?.let { if (nowMs() < it) return null }
        if (!asked.add(k)) return null
        thread(name = "art", isDaemon = true) {
            // An exception is a failed lookup (no signal, a server error): only an answer without a match is kept.
            val r = runCatching { fetch(artist, title, album) }
            val bmp = r.getOrNull()
            synchronized(this) {
                asked.remove(k)
                if (bmp != null) { covers.put(k, bmp); askAgainAt.remove(k) }
                else { askAgainAt[k] = if (r.isSuccess) Long.MAX_VALUE else nowMs() + RETRY_MS }
            }
            if (bmp != null) ready()
        }
        return null
    }

    /** Pure: the search address (several results, so the right one can be picked). */
    fun searchUrl(artist: String, title: String): String =
        "https://itunes.apple.com/search?media=music&entity=song&limit=15&term=" + URLEncoder.encode("$artist ${clean(title)}".trim(), "UTF-8")

    /**
     * Pure: a name for comparing: lower case, no "(feat. …)", "[…]", " - Remastered…", punctuation or accents on Latin
     * letters. Letters of every script are kept (Cyrillic, Japanese, Arabic…), with their marks.
     */
    fun clean(s: String): String = java.text.Normalizer.normalize(java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
        .replace(Regex("(?<=[A-Za-z])[\\u0300-\\u036f]+"), ""), java.text.Normalizer.Form.NFC)
        .lowercase()
        .replace(Regex("\\s*[(\\[][^)\\]]*[)\\]]"), " ")
        .replace(Regex("\\s+-\\s+.*(remaster|version|edit|mix|live|mono|stereo|single).*$"), " ")
        .replace(Regex("\\b(feat|ft|featuring)\\b.*$"), " ")
        .replace(Regex("[^\\p{L}\\p{M}\\p{N} ]"), " ")
        .replace(Regex("\\s+"), " ").trim()

    private fun same(a: String, b: String): Boolean {
        val x = clean(a); val y = clean(b)
        return x.isNotEmpty() && y.isNotEmpty() && (x == y || x.startsWith(y) || y.startsWith(x))
    }

    private val ARTICLES = setOf("the", "a", "an", "los", "las", "la", "el", "le", "les", "die", "der", "das", "de", "il", "i")

    /**
     * Pure: whether [found] is the artist asked for: the same name, or its first real word (no article) is one of
     * [found]'s words ("Daft Punk, Pharrell" / "Pharrell & Daft Punk"). A name of only symbols ("!!!") must match as it is.
     */
    fun artistMatches(found: String, wanted: String): Boolean {
        val w = clean(wanted)
        if (w.isEmpty()) return found.trim().equals(wanted.trim(), ignoreCase = true)
        if (same(found, wanted)) return true
        val word = w.split(' ').firstOrNull { it.isNotEmpty() && it !in ARTICLES } ?: return false
        return word in clean(found).split(' ')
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
                same(o.optString("trackName"), title) && (artist.isBlank() || artistMatches(o.optString("artistName"), artist))
            }
            ok.firstOrNull { album.isNotBlank() && same(it.optString("collectionName"), album) } ?: ok.firstOrNull()
        }
        match?.optString("artworkUrl100")?.ifEmpty { null }?.replace("100x100bb", "600x600bb")
    }.getOrNull()

    /** The cover, or null when the search answered and nothing matched. Throws when the lookup failed. */
    private fun fetch(artist: String, title: String, album: String): Bitmap? {
        val answer = String(read(searchUrl(artist, title)))
        JSONObject(answer).getJSONArray("results")               // anything else (a hotspot's login page) is a failure
        val url = artUrl(answer, artist, title, album) ?: return null
        val bytes = read(url)
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    private fun read(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000; c.readTimeout = 10000
            c.setRequestProperty("User-Agent", "Nova (oceanlive.org)")      // Android's own names the head unit's model and build
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            return org.oceanlive.nova.bb.readCapped(c.inputStream, MAX_ANSWER)
        } finally { c.disconnect() }
    }
}
