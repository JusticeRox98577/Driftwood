package org.oceanlive.nova.media

import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.Executors
import org.oceanlive.nova.icc.CoastPlaySwap
import org.oceanlive.nova.icc.CoastPlayUpdateAsk

/**
 * The car's own radio (Fisker's radio app). Its media session gives a frequency and what the station sends, but no title, so by
 * itself it is only "Playing from Radio". CoastPlay knows the stations by name and logo, in a file that stays there:
 *
 *   content://com.coastplay.nova/radio, selectionArgs: the session's media id (kHz, or a DAB service), its title, the
 *   radio text, the programme's name -> one row: name, text (the song or what the station says), logo (a picture, or nothing);
 *   no row when it isn't sure
 *
 * It answers only apps signed with Driftwood's release keys, and tells the uri's observers when it knows more. No CoastPlay,
 * an older one or no row: the radio is shown by its frequency ([plain]). Asked only while the radio plays ([RadioStation]). Main thread.
 */
internal object CarRadio {
    const val PACKAGE = "com.tomtom.ivi.fisker.product.radio"
    private const val TAG = "CarRadio"
    private const val PATH = "radio"
    private const val DYNAMIC_TEXT = "fisker.radio.DYNAMIC_TEXT"
    private const val PROGRAM_NAME = "fisker.radio.PROGRAM_NAME"
    /** A station that sends nothing new is asked about again after this: the car may have left it for another on its frequency. */
    private const val AGAIN_MS = 5 * 60_000L

    /** An answer came, or another one may be due: look again. */
    var changed: () -> Unit = {}

    /** One question after the other: CoastPlay may have to start first. */
    private val work by lazy { Executors.newSingleThreadExecutor { Thread(it, "coastplay-radio").apply { isDaemon = true } } }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var context: Context? = null
    private val station = RadioStation(::ask)
    private val again = Runnable { station.again(); changed() }
    @Volatile private var latest: RadioStation.Said? = null
    // [work]'s thread
    private var observed: String? = null
    private var logo: Pair<ByteArray, Bitmap>? = null

    /** The station of [pkg]'s session ([md]), if that is the radio and CoastPlay knows it. */
    fun of(c: Context, pkg: String?, md: MediaMetadata?, playing: Boolean): RadioStation.Known? {
        if (pkg != PACKAGE) return null
        context = c.applicationContext ?: c
        return station.of(said(md), playing)
    }

    /** Whether the radio counts as something with a title now: while it plays a station, always, or another app's paused song would stand there instead. */
    fun named(c: Context, pkg: String?, md: MediaMetadata?, playing: Boolean): Boolean = of(c, pkg, md, playing) != null || pkg == PACKAGE && playing && said(md) != null

    /** What stands for a station that CoastPlay doesn't know: its frequency, and the name it sends itself (may be empty). Null: not the radio, or no station. */
    fun plain(pkg: String?, md: MediaMetadata?): Pair<String, String>? = if (pkg != PACKAGE) null else said(md)?.takeIf { it.title.isNotBlank() }?.let { it.title.trim() to it.programme.trim() }

    /** What [md] says; null: no station. */
    private fun said(md: MediaMetadata?): RadioStation.Said? {
        fun word(key: String) = md?.getText(key)?.toString().orEmpty()
        val id = word(MediaMetadata.METADATA_KEY_MEDIA_ID).trim()
        return if (id.isEmpty()) null else RadioStation.Said(id, word(MediaMetadata.METADATA_KEY_DISPLAY_TITLE), word(DYNAMIC_TEXT), word(PROGRAM_NAME))
    }

    private fun ask(s: RadioStation.Said) {
        val c = context ?: return
        latest = s
        main.removeCallbacks(again); main.postDelayed(again, AGAIN_MS)
        work.execute {
            if (s != latest) return@execute                 // the station said something else since
            val answer = runCatching { read(c, s) }.onFailure { Log.w(TAG, "not asked: ${it.javaClass.simpleName}") }
            main.post { station.answered(s, answer); changed() }
        }
    }

    /** Null: CoastPlay isn't there or isn't sure. Throws when it can't be asked now. */
    private fun read(c: Context, s: RadioStation.Said): RadioStation.Known? {
        val pkg = CoastPlaySwap.installed(c.packageManager)?.takeIf { CoastPlayUpdateAsk.hasProvider(c.packageManager, it) } ?: return null
        val uri = Uri.parse("content://${CoastPlayUpdateAsk.authority(pkg)}/$PATH")
        if (observed != pkg) {
            c.contentResolver.registerContentObserver(uri, false, object : ContentObserver(main) { override fun onChange(selfChange: Boolean) = again.run() })
            observed = pkg
        }
        val client = c.contentResolver.acquireUnstableContentProviderClient(uri) ?: error("CoastPlay didn't start")
        return try { client.use { it.query(uri, null, null, arrayOf(s.id, s.title, s.text, s.programme), null)?.use { r -> known(s.id, r, ::picture) } } }
            catch (_: SecurityException) { null }           // (a build CoastPlay doesn't know, such as a debug one)
    }

    /** CoastPlay's row for the station [id]; null: there is none, or it has no name. */
    internal fun known(id: String, r: Cursor, picture: (ByteArray) -> Bitmap?): RadioStation.Known? {
        val (n, t, l) = listOf("name", "text", "logo").map { r.getColumnIndex(it) }
        if (n < 0 || !r.moveToFirst()) return null
        val name = r.getString(n)?.trim().orEmpty()
        if (name.isEmpty()) return null
        return RadioStation.Known(id, name, if (t < 0) "" else r.getString(t)?.trim().orEmpty(), if (l < 0) null else r.getBlob(l)?.let(picture))
    }

    /** The same logo stays the same picture, so nothing is drawn anew for it. */
    private fun picture(b: ByteArray): Bitmap? {
        logo?.let { if (b.contentEquals(it.first)) return it.second }
        return BitmapFactory.decodeByteArray(b, 0, b.size)?.also { logo = b to it }
    }
}

/** Which station is on, by what was asked and answered: [ask] is called once for all that the radio says anew, [answered] with what came. No Android in it. */
internal class RadioStation(private val ask: (Said) -> Unit) {
    /** What the session says: the station's id there, and what it sends. */
    data class Said(val id: String, val title: String, val text: String, val programme: String)
    /** The station [id]: its [name], the song or what it says ([line], may be empty) and its logo. */
    data class Known(val id: String, val name: String, val line: String, val logo: Bitmap?)

    private var asked: Said? = null
    private var known: Known? = null

    /** The station [s] is about, or null while nobody knows it. Asks only while it plays; the line of before stays until the answer. */
    fun of(s: Said?, playing: Boolean): Known? {
        if (s == null) return null
        if (playing && s != asked) { asked = s; ask(s) }
        return known?.takeIf { it.id == s.id }
    }

    /** A failure says nothing about the station: what is known of it stays. */
    fun answered(s: Said, answer: Result<Known?>) {
        if (s != asked) return
        known = answer.getOrElse { known?.takeIf { it.id == s.id } }
    }

    /** What was asked is asked again at the next look. */
    fun again() { asked = null }
}
