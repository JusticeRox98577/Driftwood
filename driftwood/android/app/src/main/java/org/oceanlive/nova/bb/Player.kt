package org.oceanlive.nova.bb

// ---------------------------------------------------------------------------
// The media card's own player, for when its source is not the phone or another app:
//   - a local music file (and the other files found beside it, for previous / next)
//   - an internet radio station (the free radio-browser.info directory, which lists Shoutcast and Icecast streams)
// With the default source (external player / Bluetooth) none of this runs.
// ---------------------------------------------------------------------------

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

class Station(val name: String, val url: String, val logo: String, val info: String)

object InApp {
    const val EXTERNAL = 0
    const val MP3 = 1
    const val RADIO = 2

    /** Which source the card follows. Always starts as external, so the car never begins with a stream. */
    @Volatile var mode = EXTERNAL
    var title: String? = null
    var artist: String? = null
    var art: Bitmap? = null
    var playing = false
    var hasSession = false
    var onChange: (() -> Unit)? = null
    var log: (String) -> Unit = {}

    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(2)
    private val mpx = Executors.newCachedThreadPool()     // MediaPlayer stop / release / setDataSource can wait on a stalled stream: never on the main thread
    private var ctx: Context? = null
    private var mp: MediaPlayer? = null
    private var gen = 0            // each start of the player gets a number; callbacks of older ones are ignored
    private var req = 0            // each request to load a track or station gets a number
    private var tracks: List<String> = emptyList()
    private var trackAt = 0
    private var stations: List<Station> = emptyList()
    private var stationAt = 0
    private var singleUri: Uri? = null
    private var prepared = false           // [mp] is ready to be started and paused
    private var want = false               // the user wants sound: while it plays, still loads or reconnects
    private var resumeOnGain = false       // stopped for a moment by a call or a voice command: goes on once that is over
    private var heardAt = 0L               // since when the station plays (elapsed ms); 0 = it hasn't
    private var retry = 0                  // tries to get a station back since it last played for a while

    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()

    private fun changed() { ui.post { onChange?.invoke() } }

    fun init(c: Context) { ctx = c.applicationContext }

    private fun release() {
        gen++
        val m = mp
        mp = null; prepared = false
        if (m != null) {
            try { m.setOnPreparedListener(null); m.setOnCompletionListener(null); m.setOnErrorListener(null) } catch (e: Throwable) { }
            mpx.execute { try { m.release() } catch (e: Throwable) { } }
        }
        playing = false
    }

    /** Back to the external player / Bluetooth: everything of ours is stopped and cleared. */
    fun useExternal() {
        req++
        want = false; resumeOnGain = false
        release()
        mode = EXTERNAL
        title = null; artist = null; art = null; hasSession = false
        tracks = emptyList(); stations = emptyList(); singleUri = null
        abandonFocus()
        changed()
    }

    // one listener object for every request: a new one each time made Android tell the older one it had lost focus, which stopped the station just started
    private val focusListener = AudioManager.OnAudioFocusChangeListener { ch -> ui.post { focusChanged(ch) } }

    /** Another app plays: ours stops. For a call, a prompt or a voice command (for a moment) it pauses and goes on afterwards. */
    private fun focusChanged(ch: Int) {
        if (mode == EXTERNAL) return
        when (ch) {
            AudioManager.AUDIOFOCUS_LOSS -> { resumeOnGain = false; pauseNow() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (want) { pauseNow(); resumeOnGain = true }
            AudioManager.AUDIOFOCUS_GAIN -> if (resumeOnGain) { resumeOnGain = false; if (!playing) toggle() }
        }
    }

    @Suppress("DEPRECATION")
    private fun takeFocus() {
        val c = ctx ?: return
        try {
            val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        } catch (e: Exception) { }
    }

    @Suppress("DEPRECATION")
    private fun abandonFocus() {
        val c = ctx ?: return
        try { (c.getSystemService(Context.AUDIO_SERVICE) as AudioManager).abandonAudioFocus(focusListener) } catch (e: Exception) { }
    }

    /** Whether it plays or will by itself: loading, reconnecting a station, or paused only while a call or a voice command lasts. */
    val active: Boolean get() = playing || want || resumeOnGain

    /** Stops until somebody taps Play (camping mode's "quiet"): also a sound that would come by itself ([active]). */
    fun silence() {
        if (mode == EXTERNAL) return
        req++                                  // a file still being read, or a station's next try, doesn't start any more
        if (mode == RADIO && active && !playing) stations.getOrNull(stationAt)?.let { artist = infoOf(it) }      // not "Reconnecting" for good
        resumeOnGain = false
        pauseNow()
    }

    private fun pauseNow() {
        want = false
        if (mode == RADIO) { release(); changed(); return }
        if (prepared) try { mp?.pause() } catch (e: Exception) { }      // (one still loading doesn't start by itself then)
        playing = false
        changed()
    }

    /** It can't be played: the player is let go of, so Play loads it afresh. */
    private fun failed(why: String) {
        want = false; resumeOnGain = false
        release()
        artist = why
        abandonFocus()
        changed()
    }

    /** The station's stream ended or broke off (a dead spot, the station restarting): tried again a few times, then given up. */
    private fun stationLost() {
        if (heardAt > 0 && android.os.SystemClock.elapsedRealtime() - heardAt > 30_000L) retry = 0
        heardAt = 0L
        release()
        val wait = Radio.retryMs(retry) ?: run { failed("The station stopped. Tap play to try again"); return }
        retry++
        artist = "Reconnecting\u2026"
        changed()
        val my = gen; val r = req
        ui.postDelayed({ if (gen == my && req == r && want && mode == RADIO) loadStation(again = true) }, wait)
    }

    private fun launch(prep: (MediaPlayer) -> Unit) {
        release()
        val my = gen
        want = true; resumeOnGain = false
        takeFocus()
        val m = MediaPlayer()
        mp = m
        try {
            m.setAudioAttributes(attrs)
            m.setOnPreparedListener {
                if (gen == my) {
                    prepared = true
                    if (want) {
                        try { it.start() } catch (e: Exception) { }
                        playing = true
                        if (mode == RADIO) { heardAt = android.os.SystemClock.elapsedRealtime(); artist = stations.getOrNull(stationAt)?.let { s -> infoOf(s) } }
                    }
                    changed()
                }
            }
            m.setOnCompletionListener {
                if (gen == my) ui.post {
                    when {
                        gen != my -> {}
                        mode == RADIO -> { log("radio: the stream ended"); stationLost() }
                        tracks.isNotEmpty() -> next()
                        else -> { playing = false; want = false; abandonFocus(); changed() }      // one picked file: done
                    }
                }
            }
            m.setOnErrorListener { _, what, extra ->
                if (gen == my) {
                    log("player error $what/$extra")
                    if (mode == RADIO && (heardAt > 0 || retry > 0)) stationLost()
                    else failed(if (mode == RADIO) "This station could not be played" else "Could not play this")
                }
                true
            }
        } catch (e: Exception) {
            log("player: " + e.message)
            failed("Could not play this")
            return
        }
        // opening the stream can wait on the network, so it is not done on the main thread
        mpx.execute {
            try {
                if (gen != my) return@execute
                prep(m)
                if (gen != my) return@execute
                m.prepareAsync()
            } catch (e: Throwable) {
                if (gen == my) ui.post {
                    if (gen != my) return@post
                    log("player: " + e.message)
                    if (mode == RADIO && retry > 0) stationLost() else failed("Could not play this")
                }
            }
        }
    }

    // ---- local files -------------------------------------------------------------------------------------------

    /** Play [paths][index] and keep the rest of the list for previous / next. */
    fun playFiles(paths: List<String>, index: Int) {
        if (paths.isEmpty()) return
        mode = MP3; stations = emptyList(); singleUri = null
        tracks = paths; trackAt = index.coerceIn(0, paths.size - 1)
        loadTrack()
    }

    /** One file chosen with Android's own picker. */
    fun playUri(uri: Uri, name: String) {
        mode = MP3; tracks = emptyList(); stations = emptyList(); singleUri = uri
        val my = ++req
        release()
        title = name; artist = null; art = null; hasSession = true; changed()
        io.execute {
            val c = ctx
            var t: String? = null; var a: String? = null; var b: Bitmap? = null
            if (c != null) {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(c, uri)
                    t = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    a = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    b = r.embeddedPicture?.let { ArtDecode.decode(it, 1000) }
                } catch (e: Throwable) { } finally { try { r.release() } catch (e: Exception) { } }
            }
            ui.post {
                if (req != my) return@post
                if (!t.isNullOrBlank()) title = t
                artist = a?.takeIf { it.isNotBlank() }; art = b
                launch { m -> m.setDataSource(ctx!!, uri) }
                changed()
            }
        }
    }

    private fun loadTrack() {
        val path = tracks.getOrNull(trackAt) ?: return
        val my = ++req
        release()
        val fileName = path.substringAfterLast('/').substringBeforeLast('.')
        title = fileName; artist = path.substringBeforeLast('/').substringAfterLast('/'); art = null; hasSession = true
        changed()
        io.execute {
            val c = ctx ?: return@execute
            // Nova port: the original copied unreadable files with a root shell; Nova never uses root, so only readable files play
            val f = File(path)
            var t: String? = null; var a: String? = null; var b: Bitmap? = null
            if (f.exists()) {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(f.path)
                    t = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    a = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    b = r.embeddedPicture?.let { ArtDecode.decode(it, 1000) }
                } catch (e: Throwable) { } finally { try { r.release() } catch (e: Exception) { } }
            }
            ui.post {
                if (req != my) return@post
                if (!f.exists()) { failed("That file could not be opened"); return@post }
                if (!t.isNullOrBlank()) title = t
                if (!a.isNullOrBlank()) artist = a
                art = b
                launch { m -> m.setDataSource(f.path) }
                changed()
            }
        }
    }

    // ---- radio -------------------------------------------------------------------------------------------------

    fun playStations(list: List<Station>, index: Int) {
        if (list.isEmpty()) return
        mode = RADIO; tracks = emptyList(); singleUri = null
        stations = list; stationAt = index.coerceIn(0, list.size - 1)
        loadStation()
    }

    private fun infoOf(s: Station) = s.info.ifEmpty { "Internet radio" }

    /** [again]: the same station once more after its stream broke off (the card keeps its picture and says so). */
    private fun loadStation(again: Boolean = false) {
        val s = stations.getOrNull(stationAt) ?: return
        if (again) { launch { m -> m.setDataSource(s.url) }; return }
        val my = ++req
        retry = 0; heardAt = 0L
        release()
        title = s.name; artist = infoOf(s); art = null; hasSession = true
        changed()
        launch { m -> m.setDataSource(s.url) }
        if (s.logo.isNotEmpty()) Logos.load(s.logo, 400) { b -> if (req == my && b != null) { art = b; changed() } }
    }

    // ---- controls ----------------------------------------------------------------------------------------------

    fun next() {
        when (mode) {
            MP3 -> if (tracks.isNotEmpty()) { trackAt = (trackAt + 1) % tracks.size; loadTrack() }
            RADIO -> if (stations.isNotEmpty()) { stationAt = (stationAt + 1) % stations.size; loadStation() }
        }
    }

    fun prev() {
        when (mode) {
            MP3 -> if (tracks.isNotEmpty()) { trackAt = (trackAt - 1 + tracks.size) % tracks.size; loadTrack() } else mp?.seekTo(0)
            RADIO -> if (stations.isNotEmpty()) { stationAt = (stationAt - 1 + stations.size) % stations.size; loadStation() }
        }
    }

    fun toggle() {
        resumeOnGain = false                    // Play or Pause tapped: from here on it is the user's choice, not the call's
        when {
            playing -> pauseNow()
            mode == RADIO && stations.isNotEmpty() -> loadStation()
            mode == MP3 && mp != null && !prepared -> { want = true; takeFocus() }      // still loading: it starts by itself
            mode == MP3 && mp != null -> { want = true; takeFocus(); try { mp?.start(); playing = true } catch (e: Exception) { }; changed() }
            mode == MP3 && tracks.isNotEmpty() -> loadTrack()
            mode == MP3 && singleUri != null -> playUri(singleUri!!, title ?: "")
        }
    }
}

/** The radio-browser.info directory: free, no key. It lists Shoutcast and Icecast streams with their logos. */
object Radio {
    private val hosts = listOf("de1", "nl1", "at1")

    /** Pure: how long to wait before try [n] (0 the first) to get a station back; null = give up. */
    fun retryMs(n: Int): Long? = longArrayOf(2_000L, 5_000L, 15_000L, 30_000L).getOrNull(n)

    /** Pure: the address to ask for a logo: encrypted only (most hosts answer there too); null when there is none. */
    fun secure(url: String): String? = when {
        url.startsWith("https://", true) -> url
        url.startsWith("http://", true) -> "https://" + url.substring(7)
        else -> null
    }

    /** [path] is the part after the host, for example "/json/stations/topvote/40". Null if no server answered. */
    fun fetch(path: String): List<Station>? {
        for (h in hosts) {
            try {
                val conn = URL("https://$h.api.radio-browser.info$path").openConnection() as HttpURLConnection
                conn.connectTimeout = 6000; conn.readTimeout = 12000
                conn.setRequestProperty("User-Agent", "NovaBatteryDashboard/1.0")      // Nova port: (was FiskerBatteryBuddy/1.0)
                val txt = try { String(readCapped(conn.inputStream, 4_000_000), Charsets.UTF_8) } finally { try { conn.disconnect() } catch (e: Throwable) { } }
                return parse(txt)
            } catch (e: Throwable) { }
        }
        return null
    }

    fun top(): List<Station>? = fetch("/json/stations/topvote/60?hidebroken=true")
    fun byTag(tag: String): List<Station>? =
        fetch("/json/stations/search?tag=" + URLEncoder.encode(tag, "UTF-8") + "&limit=60&hidebroken=true&order=votes&reverse=true")
    fun search(q: String): List<Station>? =
        fetch("/json/stations/search?name=" + URLEncoder.encode(q, "UTF-8") + "&limit=60&hidebroken=true&order=votes&reverse=true")

    /** Pure: the directory's answer as stations. */
    internal fun parse(txt: String): List<Station> {
        val arr = JSONArray(txt)
        val out = ArrayList<Station>()
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name").trim()
            var url = o.optString("url_resolved").trim()
            val listed = o.optString("url").trim()
            // the stream itself, as the directory found it: the listed address is often a playlist (.pls, .m3u), which the player can't open
            if (url.isEmpty()) url = listed
            if (name.isEmpty() || url.isEmpty() || !seen.add(name.lowercase())) continue
            val bits = ArrayList<String>()
            val cc = o.optString("countrycode").trim(); if (cc.isNotEmpty()) bits.add(cc)
            val codec = o.optString("codec").trim(); val br = o.optInt("bitrate", 0)
            if (codec.isNotEmpty()) bits.add(if (br > 0) "$codec $br kbps" else codec)
            val tag = o.optString("tags").split(',').firstOrNull()?.trim().orEmpty(); if (tag.isNotEmpty()) bits.add(tag)
            out.add(Station(name, url, o.optString("favicon").trim(), bits.joinToString(" • ")))
        }
        return out
    }
}

/** Reads a stream but gives up past [max] bytes, so a huge or endless answer cannot fill the memory. */
fun readCapped(inp: java.io.InputStream, max: Int): ByteArray {
    inp.use { s ->
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > max) throw java.io.IOException("too large")
        }
        return out.toByteArray()
    }
}

/** Cover pictures and logos, decoded no bigger than they are shown: a 3000 x 3000 cover would take 36 MB. */
object ArtDecode {
    /** Pure: how much to scale down by (a power of two): both sides stay at least [maxPx], unless that would be over 4 million pixels. */
    fun sample(w: Int, h: Int, maxPx: Int): Int {
        var s = 1
        while ((w / (s * 2) >= maxPx && h / (s * 2) >= maxPx) || w.toLong() * h / (s.toLong() * s) > 4_000_000L) s *= 2
        return s
    }

    /** Null when it isn't a picture, or there is no memory for it. */
    fun decode(bytes: ByteArray, maxPx: Int): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) null
        else BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample(bounds.outWidth, bounds.outHeight, maxPx) })
    } catch (e: Throwable) { null }
}

/** Remembers what could not be loaded, until it is worth another try. Bounded; pure, unit-tested. */
internal class Failures(private val max: Int = 200) {
    private val until = LinkedHashMap<String, Long>()
    @Synchronized fun add(key: String, now: Long, forMs: Long) { until.remove(key); until[key] = now + forMs; while (until.size > max) until.remove(until.keys.first()) }
    @Synchronized fun has(key: String, now: Long): Boolean { val t = until[key] ?: return false; if (now < t) return true; until.remove(key); return false }
}

/** Small station logos: loaded in the background and kept in memory. */
object Logos {
    private val cache = object : android.util.LruCache<String, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount.coerceAtLeast(1)
    }
    private val bad = Failures()
    private val io = Executors.newFixedThreadPool(4)
    private val ui = Handler(Looper.getMainLooper())

    fun load(url: String, maxPx: Int, done: (Bitmap?) -> Unit) {
        val key = "$maxPx $url"
        val hit = cache.get(key)
        if (hit != null) { done(hit); return }
        val from = Radio.secure(url)
        if (from == null || bad.has(url, android.os.SystemClock.elapsedRealtime())) { done(null); return }
        io.execute {
            var b: Bitmap? = null
            var badFor = 60_000L                 // no connection (yet), a timeout: soon again
            try {
                val conn = URL(from).openConnection() as HttpURLConnection
                conn.connectTimeout = 5000; conn.readTimeout = 7000; conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "NovaBatteryDashboard/1.0")      // Nova port: (was FiskerBatteryBuddy/1.0)
                val bytes = try {
                    if (conn.responseCode in 400..499) badFor = 12 * 3_600_000L          // not there
                    readCapped(conn.inputStream, 1_500_000)
                } finally { try { conn.disconnect() } catch (e: Throwable) { } }
                badFor = 12 * 3_600_000L                                                 // it answered: if it isn't a picture now, it won't be soon
                b = ArtDecode.decode(bytes, maxPx)?.let { big ->
                    val k = maxPx.toFloat() / maxOf(big.width, big.height)
                    if (k >= 1f) big else Bitmap.createScaledBitmap(big, (big.width * k).toInt().coerceAtLeast(1), (big.height * k).toInt().coerceAtLeast(1), true)
                }
            } catch (e: Throwable) { }
            if (b != null) cache.put(key, b) else bad.add(url, android.os.SystemClock.elapsedRealtime(), badFor)
            val got = b
            ui.post { done(got) }
        }
    }
}

/** The user's favourite stations, kept in the app's settings. */
object Favs {
    private const val KEY = "radioFavs"

    @Volatile private var cache: List<Station>? = null

    fun load(c: Context): MutableList<Station> {
        cache?.let { return ArrayList(it) }
        val out = ArrayList<Station>()
        try {
            val arr = JSONArray(c.getSharedPreferences("bb_prefs", Context.MODE_PRIVATE).getString(KEY, "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(Station(o.optString("name"), o.optString("url"), o.optString("logo"), o.optString("info")))
            }
        } catch (e: Exception) { }
        cache = ArrayList(out)
        return out
    }

    private fun save(c: Context, list: List<Station>) {
        cache = ArrayList(list)
        val arr = JSONArray()
        for (s in list) arr.put(org.json.JSONObject().put("name", s.name).put("url", s.url).put("logo", s.logo).put("info", s.info))
        c.getSharedPreferences("bb_prefs", Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }

    fun has(c: Context, s: Station): Boolean { val l = cache ?: load(c); return l.any { it.url == s.url } }

    /** Adds the station, or takes it away if it is already a favourite. */
    fun toggle(c: Context, s: Station) {
        val l = load(c)
        if (l.any { it.url == s.url }) l.removeAll { it.url == s.url } else l.add(s)
        save(c, l)
    }
}
