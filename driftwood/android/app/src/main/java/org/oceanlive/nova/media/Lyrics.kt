package org.oceanlive.nova.media

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Lyrics for karaoke mode, from LRCLIB (lrclib.net: free, no account). Timed lyrics when it has them, plain
 * otherwise. Kept in memory for the last few songs; the screen calls [get] off the main thread.
 */
object Lyrics {
    data class Line(val atMs: Long, val text: String)

    sealed interface Result {
        data class Timed(val lines: List<Line>) : Result
        data class Plain(val text: String) : Result
        data object Instrumental : Result
        data object None : Result
        /** No answer from the lyrics site (no internet, an error there): not "no words", ask again. */
        data object Failed : Result
    }

    private const val API = "https://lrclib.net/api"
    private val cache = object : LinkedHashMap<String, Result>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Result>?) = size > 30
    }

    fun get(artist: String, title: String, album: String, durationMs: Long): Result {
        if (title.isBlank()) return Result.None
        val k = key(artist, title, durationMs)
        synchronized(cache) { cache[k]?.let { return it } }
        val r = runCatching { fetch(artist, cleanTitle(title), album, durationMs) }.getOrNull() ?: return Result.Failed   // not cached: try again next time
        synchronized(cache) { cache[k] = r }
        return r
    }

    /** Pure: what a song's words are kept under: its length too, so the live version doesn't get the album version's times. */
    internal fun key(artist: String, title: String, durationMs: Long): String =
        "${artist.trim().lowercase()}|${cleanTitle(title).lowercase()}|${if (durationMs > 0) durationMs / 1000 else 0}"

    /** Pure: how long to wait before asking again after the [tries]th failure (0: the first). */
    fun retryMs(tries: Int): Long = when (tries) { 0 -> 5_000L; 1 -> 15_000L; else -> 30_000L }

    private fun fetch(artist: String, title: String, album: String, durationMs: Long): Result {
        val q = buildString {
            append("artist_name=").append(enc(artist)).append("&track_name=").append(enc(title))
            if (album.isNotBlank()) append("&album_name=").append(enc(album))
            if (durationMs > 0) append("&duration=").append(durationMs / 1000)
        }
        http("$API/get?$q")?.let { return fromJson(JSONObject(it)) }
        // No exact match (a different album or length): take the best search hit with timed lyrics.
        val list = http("$API/search?track_name=${enc(title)}&artist_name=${enc(artist)}")?.let { JSONArray(it) } ?: return Result.None
        return pick(list, durationMs)?.let { fromJson(it) } ?: Result.None
    }

    /** Pure: the search hit to use: timed lyrics first, then the closest length. */
    fun pick(list: JSONArray, durationMs: Long): JSONObject? =
        (0 until list.length()).map { list.getJSONObject(it) }
            // isNull too: Android's optString gives the text "null" for a JSON null
            .sortedWith(compareBy<JSONObject>({ it.isNull("syncedLyrics") || it.optString("syncedLyrics").isBlank() },
                { if (durationMs > 0) kotlin.math.abs(it.optDouble("duration", 0.0) * 1000 - durationMs) else 0.0 }))
            .firstOrNull()

    /** Pure: one LRCLIB answer as a result. */
    fun fromJson(o: JSONObject): Result {
        if (o.optBoolean("instrumental")) return Result.Instrumental
        val synced = o.optString("syncedLyrics").takeUnless { o.isNull("syncedLyrics") }.orEmpty()
        parse(synced).takeIf { it.isNotEmpty() }?.let { return Result.Timed(it) }
        val plain = o.optString("plainLyrics").takeUnless { o.isNull("plainLyrics") }.orEmpty()
        return if (plain.isNotBlank()) Result.Plain(plain.trim()) else Result.None
    }

    private val STAMP = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")

    /** Pure: LRC text ("[01:02.34] words", a line may carry several stamps) as lines in time order. */
    fun parse(lrc: String): List<Line> = lrc.lineSequence().flatMap { raw ->
        val stamps = STAMP.findAll(raw).toList()
        if (stamps.isEmpty() || stamps.first().range.first != 0) return@flatMap emptySequence()
        val text = raw.substring(stamps.last().range.last + 1).trim()
        stamps.asSequence().map { m ->
            val frac = m.groupValues[3]
            val ms = when (frac.length) { 0 -> 0; 1 -> frac.toInt() * 100; 2 -> frac.toInt() * 10; else -> frac.take(3).toInt() }
            Line(m.groupValues[1].toLong() * 60_000 + m.groupValues[2].toLong() * 1000 + ms, text)
        }
    }.sortedBy { it.atMs }.toList()

    /** Pure: the index of the line being sung at [posMs], or -1 before the first. */
    fun lineAt(lines: List<Line>, posMs: Long): Int {
        var lo = 0; var hi = lines.lastIndex; var ans = -1
        while (lo <= hi) { val mid = (lo + hi) / 2; if (lines[mid].atMs <= posMs) { ans = mid; lo = mid + 1 } else hi = mid - 1 }
        return ans
    }

    /** Pure: the title without " - Remastered 2011", "(feat. …)" and the like, which lyric sites don't use. */
    fun cleanTitle(t: String): String = t
        .replace(Regex("""\s*[(\[](feat\.?|ft\.?|with|remaster|live|radio edit|explicit|clean|mono|stereo)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s+-\s+(\d{4}\s+)?(remaster|live|radio edit|single version|mono|stereo).*$""", RegexOption.IGNORE_CASE), "")
        .trim()

    private fun enc(s: String) = URLEncoder.encode(s.trim(), "UTF-8")

    private fun http(url: String): String? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 15_000
        c.setRequestProperty("User-Agent", "Nova (oceanlive.org)")
        return try { if (c.responseCode == 200) c.inputStream.bufferedReader().readText() else if (c.responseCode == 404) null else error("HTTP ${c.responseCode}") }
        finally { c.disconnect() }
    }
}
