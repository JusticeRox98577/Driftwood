package org.oceanlive.nova.ui

import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.oceanlive.nova.bb.CAR_PAINT_SWATCH
import org.oceanlive.nova.icc.CoastPlaySwap
import org.oceanlive.nova.icc.CoastPlayUpdateAsk
import org.oceanlive.nova.message.CoastPlayHeight
import kotlin.concurrent.thread
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The paint of our picture of the car from above (ui/CarTop.kt): the one picked by hand in the
 * dashboard's 3D car, else the car's own as CoastPlay knows it, else the picture as it is. And its roof, in every picture
 * of the car: SolarSky, the solar one, or BigSky, one pane of dark glass that doesn't open ([glass]); only the choice says which it is,
 * never a reading of the car.
 *
 *   content://com.coastplay.nova/car -> one row: paint, paint_name, paint_color ("#rrggbb"), roof ("bigsky", "solarsky" or
 *   nothing; an older CoastPlay has no such column); no row while none was chosen
 *
 * CoastPlay lets only apps signed with Driftwood's release keys read it, and tells the uri's observers when it changes. Its
 * last answer is kept over restarts: the car has its colour before CoastPlay runs.
 */
internal object CarPaint {
    private const val PATH = "car"
    private const val COLUMN = "paint_color"
    private const val KEY = "coastplay"
    private const val ROOF = "roof"
    private const val ROOF_KEY = "coastplay_roof"
    private const val BIG = "bigsky"
    private const val SOLAR = "solarsky"

    /** What CoastPlay said; [colour], [roof] null: nobody has chosen one there. */
    internal data class Said(val colour: Int?, val roof: String?)

    private val ask = CoastPlayHeight.Ask()
    private val flow = MutableStateFlow<Int?>(null)
    private val plain = MutableStateFlow(false)
    @Volatile private var looked = false
    private var observed: String? = null

    private fun prefs(c: Context) = c.getSharedPreferences("car_paint", Context.MODE_PRIVATE)

    /** Pure: "#rrggbb" as an opaque colour; null: it is none. */
    fun parse(text: String?): Int? =
        text?.takeIf { Regex("#[0-9a-fA-F]{6}").matches(it) }?.let { it.drop(1).toInt(16) or (0xFF shl 24) }

    /** The colour picked in the dashboard's 3D car; null: never picked. */
    private fun picked(c: Context): Int? = runCatching {
        c.getSharedPreferences("bb_prefs", Context.MODE_PRIVATE).let { p -> if (p.contains("carPaint")) CAR_PAINT_SWATCH.getOrNull(p.getInt("carPaint", -1)) else null }
    }.getOrNull()

    /** Pure: whether the roof is BigSky, plain glass: as chosen [here], else as [there] in CoastPlay; it is the solar one until somebody says so. */
    fun glass(here: String?, there: String?): Boolean = (listOf(here, there).firstOrNull { it == BIG || it == SOLAR }) == BIG

    /** Reads again what is kept here: a colour or a roof was picked, or CoastPlay said another. */
    fun look(c: Context) {
        looked = true
        flow.value = picked(c) ?: runCatching { parse(prefs(c).getString(KEY, null)) }.getOrNull()
        plain.value = runCatching { prefs(c).let { glass(it.getString(ROOF, null), it.getString(ROOF_KEY, null)) } }.getOrDefault(false)
    }

    /** Whether the car has the BigSky roof, plain glass. */
    fun glass(c: Context): StateFlow<Boolean> { if (!looked) look(c); return plain }

    /** The roof picked by hand. */
    fun setGlass(c: Context, on: Boolean) { prefs(c).edit().putString(ROOF, if (on) BIG else SOLAR).apply(); look(c) }

    /** The car's colour; null: the picture as it is. */
    fun colour(c: Context): StateFlow<Int?> { if (!looked) look(c); return flow }

    /** Asks CoastPlay in the background if it is time to. No answer at all (it is being replaced, say): the last one stays. */
    fun refresh(c: Context) {
        if (!ask.due(SystemClock.elapsedRealtime())) return
        val app = c.applicationContext ?: c
        thread(name = "coastplay-car", isDaemon = true) {
            synchronized(this) {
                val said = runCatching { read(app) }.getOrElse { return@thread }
                if (said != null) ask.answered()
                val text = said?.colour?.let { "#%06x".format(java.util.Locale.ROOT, it and 0xFFFFFF) }
                val p = prefs(app)
                if (text != p.getString(KEY, null) || said?.roof != p.getString(ROOF_KEY, null)) {
                    p.edit().putString(KEY, text).putString(ROOF_KEY, said?.roof).apply(); look(app)
                }
            }
        }
    }

    /** What CoastPlay's row says; one of before the roof was in it has no column for it. */
    internal fun said(r: Cursor): Said {
        if (!r.moveToFirst()) return Said(null, null)
        return Said(parse(r.getString(r.getColumnIndexOrThrow(COLUMN))),
            r.getColumnIndex(ROOF).takeIf { it >= 0 }?.let { r.getString(it) }?.takeIf { it == BIG || it == SOLAR })
    }

    /** CoastPlay's answer; null: no CoastPlay, or one that doesn't say it. Throws when it can't be asked now. */
    private fun read(c: Context): Said? {
        val pkg = CoastPlaySwap.installed(c.packageManager)?.takeIf { CoastPlayUpdateAsk.hasProvider(c.packageManager, it) } ?: return null
        val uri = Uri.parse("content://${CoastPlayUpdateAsk.authority(pkg)}/$PATH")
        // before it is read, so that no change is missed
        if (observed != pkg) {
            c.contentResolver.registerContentObserver(uri, false, object : ContentObserver(null) { override fun onChange(selfChange: Boolean) { ask.changed(); refresh(c) } })
            observed = pkg
        }
        val client = c.contentResolver.acquireUnstableContentProviderClient(uri) ?: error("CoastPlay didn't start")
        return try {
            client.use { it.query(uri, null, null, null, null)?.use(::said) }
        } catch (_: SecurityException) { null }                      // (a build CoastPlay doesn't know, such as a debug one)
    }

    /**
     * Pure: gives the painted body in [px] the [colour]. [on], from the pictures' _paint files: red the light that falls
     * there, green what shines there, blue how much of the pixel is body; the rest of the car stays as it is.
     * White is never quite white and black never quite black, so that both still have their shape.
     */
    fun paint(px: IntArray, on: IntArray, colour: Int) {
        val own = FloatArray(3) { linear(colour shr (16 - 8 * it) and 0xFF) * .93f + .006f }
        val light = FloatArray(256) { linear(it).pow(2.4f) }
        val shine = FloatArray(256) { (linear(it) - linear(32)).coerceAtLeast(0f) * .45f }   // (32: what shines on the flat hood, which is the colour itself)
        for (i in px.indices) {
            val at = on[i]
            val body = at and 0xFF
            if (body == 0) continue
            val l = light[at shr 16 and 0xFF]; val s = shine[at shr 8 and 0xFF]
            var out = px[i] and (0xFF shl 24)
            for (k in 0..2) {
                val sh = 16 - 8 * k
                val was = px[i] shr sh and 0xFF
                val now = screen(own[k] * l + s * (1 - own[k]))
                out = out or ((was + (now - was) * body / 255f).roundToInt() shl sh)
            }
            px[i] = out
        }
    }

    private fun linear(v: Int): Float = (v / 255f).let { if (it <= .04045f) it / 12.92f else ((it + .055f) / 1.055f).pow(2.4f) }
    private val SCREEN = IntArray(4096) { (it / 4095f).let { v -> if (v <= .0031308f) v * 12.92f else 1.055f * v.pow(1 / 2.4f) - .055f }.times(255).roundToInt().coerceIn(0, 255) }
    private fun screen(v: Float): Int = SCREEN[(v * 4095).roundToInt().coerceIn(0, 4095)]

    internal fun resetForTest(colour: Int? = null, glass: Boolean = false) { looked = true; flow.value = colour; plain.value = glass }
}

/** Whether the car has the BigSky roof, plain glass, asked for now as the colour is. */
@Composable
internal fun rememberGlassRoof(): Boolean {
    val context = LocalContext.current
    OnResume { CarPaint.refresh(context) }
    val glass by CarPaint.glass(context).collectAsState()
    return glass
}

/** The car's colour while this is on the screen, asked for now; null: the picture as it is. */
@Composable
internal fun rememberCarPaint(): Int? {
    val context = LocalContext.current
    OnResume { CarPaint.refresh(context) }
    val colour by CarPaint.colour(context).collectAsState()
    return colour
}
