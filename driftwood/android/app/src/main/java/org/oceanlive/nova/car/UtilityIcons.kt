package org.oceanlive.nova.car

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.util.LruCache
import java.io.BufferedReader
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The utilities' pictures that come with Driftwood: assets/rates/icons, made by tools/energy-rates/make_icons.py (which says what was done to
 * them). Found by the utility's number (RateBook.Utility.number), never by its name. Whose they are: assets/utility-icons.NOTICE.
 * Off the main thread, but for [kept].
 */
object UtilityIcons {
    const val FOLDER = "rates/icons"
    /** [onDark]: the utility's own version for dark grounds. [edgeOnDark], [edgeOnLight]: what is shown there can't be seen well without a thin edge of light or shade around it. */
    class Icon(val file: String, val onDark: String?, private val edgeOnDark: Boolean, private val edgeOnLight: Boolean) {
        fun file(dark: Boolean) = if (dark) onDark ?: file else file
        fun edge(dark: Boolean) = if (dark) edgeOnDark else edgeOnLight
    }

    @Volatile private var index: Map<String, Icon>? = null
    fun of(context: Context, number: String): Icon? = (index ?: read(context).also { index = it })[number]
    private fun read(c: Context) = runCatching { c.applicationContext.assets.open("$FOLDER/index.txt").bufferedReader().use(::read) }.getOrDefault(emptyMap())
    internal fun read(r: BufferedReader): Map<String, Icon> = r.readLines().filter { it.isNotEmpty() }.associate { line ->
        val (number, file, marks, dark) = line.split('\t')
        number to Icon(file, dark.ifEmpty { null }, 'd' in marks, 'l' in marks)
    }

    /** One utility's picture, on a dark or a light ground, [px] wide and high. */
    data class Want(val number: String, val dark: Boolean, val px: Int)
    /** What was made of it: [bitmap] null where the utility has none. */
    class Made(val bitmap: Bitmap?)
    private val made = LruCache<Want, Made>(120)      // 48 dp are 9 KB on the car's screen
    fun kept(w: Want): Made? = made.get(w)
    fun make(context: Context, w: Want): Made = made.get(w) ?: Made(draw(context, w)).also { made.put(w, it) }

    private fun draw(context: Context, w: Want): Bitmap? {
        val icon = of(context, w.number) ?: return null
        val own = runCatching { context.applicationContext.assets.open("$FOLDER/${icon.file(w.dark)}").use(BitmapFactory::decodeStream) }.getOrNull() ?: return null
        val unit = w.px / 48f
        val (wide, high) = size(own.width, own.height, (w.px - 2 * ROOM * unit).roundToInt())
        val out = Bitmap.createBitmap(w.px, w.px, Bitmap.Config.ARGB_8888)
        val at = RectF(0f, 0f, wide.toFloat(), high.toFloat()).apply { offset(((w.px - wide) / 2).toFloat(), ((w.px - high) / 2).toFloat()) }
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        if (icon.edge(w.dark)) {
            paint.colorFilter = PorterDuffColorFilter(if (w.dark) LIGHT else SHADE, PorterDuff.Mode.SRC_IN)
            // the soft one outside, then the thin one that carries the shape
            for ((far, strong) in listOf(2f to 26, 1f to 120)) {
                paint.alpha = strong
                for (i in 0 until 12) {
                    val a = Math.PI * i / 6
                    canvas.drawBitmap(own, null, RectF(at).apply { offset((cos(a) * far * unit).toFloat(), (sin(a) * far * unit).toFloat()) }, paint)
                }
            }
            paint.colorFilter = null; paint.alpha = 255
        }
        canvas.drawBitmap(own, null, at, paint)
        return out
    }

    /** Pure: as large as [room] allows, in its own proportions, and never larger than it is. */
    internal fun size(wide: Int, high: Int, room: Int): Pair<Int, Int> {
        val k = minOf(1f, room.toFloat() / maxOf(wide, high))
        return (wide * k).roundToInt().coerceAtLeast(1) to (high * k).roundToInt().coerceAtLeast(1)
    }

    /** Of 48: what stays free on every side, for the edge. */
    private const val ROOM = 2
    private const val LIGHT = 0xFFFFFFFF.toInt()
    private const val SHADE = 0xFF202428.toInt()
}
