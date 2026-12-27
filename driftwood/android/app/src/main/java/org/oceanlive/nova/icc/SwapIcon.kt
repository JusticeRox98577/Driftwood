package org.oceanlive.nova.icc

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import org.oceanlive.nova.ui.NovaLook
import org.oceanlive.nova.ui.Themes
import kotlin.concurrent.thread

/**
 * What the floating swap button wears: the icon of the app a tap goes to, read from the installed app, so it is the one
 * on that app now. Only its drawing, on the button's see-through ground: an icon's own ground would make a solid block of
 * it. It is made once for the button's own pixels: larger first ([OVER] times) and halved from there, so neither a small
 * picture is stretched nor a path drawn at another size.
 */
internal object SwapIcon {
    /** The button's edge around the icon, dp: the look's ring and a gap. */
    const val EDGE_DP = 5f
    private const val BUTTON_DP = 64f
    /** How much larger the icon is drawn first; a power of two, for whole halvings. */
    private const val OVER = 4
    /** An icon from before Android 8's own shapes stands this large in the button's, so a square one keeps its corners. */
    private const val OLD_SCALE = .74f
    /** An adaptive icon's drawing: this large, so the see-through ground shows around it. */
    private const val SCALE = .84f
    /** The soft rim around a drawing, dp. */
    private const val RIM_DP = 2f

    /** Pure: the icon's side on a button of [size] px. */
    fun side(size: Int, density: Float): Int = (size - 2 * Math.round(EDGE_DP * density)).coerceAtLeast(1)

    /**
     * Pure: the soft rim around an icon that can be seen through, from its pixels [px] (not premultiplied; [inside]: which of
     * them are in the button's shape). Black around a light drawing, white around a dark one, so it reads whatever is behind
     * the button. Null: it has a ground of its own, or there is nothing on it.
     */
    fun rim(px: IntArray, inside: (Int) -> Boolean): Int? {
        var all = 0; var open = 0; var seen = 0.0; var light = 0.0
        for (i in px.indices) {
            if (!inside(i)) continue
            val c = px[i]; val a = c ushr 24
            all++
            if (a < 250) open++
            seen += a
            light += a * (.2126 * (c shr 16 and 0xFF) + .7152 * (c shr 8 and 0xFF) + .0722 * (c and 0xFF)) / 255
        }
        if (all == 0 || seen == 0.0 || open * 100 < all) return null
        return if (light / seen >= .4) Color.BLACK else Color.WHITE
    }

    /** [pkg]'s icon as its launcher entry has it now, at the largest size it brings; null: it has none, or it can't be read. */
    private fun source(c: Context, pkg: String): Drawable? {
        val pm = c.packageManager
        val entry = pm.getLaunchIntentForPackage(pkg)?.component?.let { runCatching { pm.getActivityInfo(it, 0) }.getOrNull() }
        val id = entry?.iconResource?.takeIf { it != 0 } ?: pm.getApplicationInfo(pkg, 0).icon
        return if (id == 0) null else pm.getResourcesForApplication(pkg).getDrawableForDensity(id, DisplayMetrics.DENSITY_XXXHIGH, null)
    }

    /** [pkg]'s icon for a button of [size] px in [look]; null: arrows instead. Not on the main thread. */
    fun of(c: Context, pkg: String, look: NovaLook, size: Int): Bitmap? =
        runCatching { source(c, pkg)?.let { draw(it, look, side(size, c.resources.displayMetrics.density)) } }
            .onFailure { android.util.Log.w("NovaSwap", "$pkg's icon", it) }.getOrNull()

    /** [icon] as a picture of [side] px in the shape [look] gives its buttons. */
    fun draw(icon: Drawable, look: NovaLook, side: Int): Bitmap? =
        if (icon is AdaptiveIconDrawable) icon.foreground?.let { draw(it, true, look, side) } ?: icon.background?.let { draw(it, true, look, side) }
        else draw(icon, false, look, side)

    /** The same from its [drawing]; [large]: it is an adaptive icon's, larger than what shows of it. */
    fun draw(drawing: Drawable, large: Boolean, look: NovaLook, side: Int): Bitmap? {
        val n = side * OVER
        val shape = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        LookDrawables.button(look, Color.BLACK, Color.TRANSPARENT, 0, n).apply { setBounds(0, 0, n, n) }.draw(Canvas(shape))
        val drawn = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val on = Canvas(drawn)
        // (the button's shape stands in for the one the system cuts an adaptive icon to)
        val more = Math.round(n * (if (large) (1 + 2 * AdaptiveIconDrawable.getExtraInsetFraction()) * SCALE - 1 else OLD_SCALE - 1) / 2)
        drawing.setBounds(-more, -more, n + more, n + more); drawing.draw(on)
        val px = IntArray(n * n).also { drawn.getPixels(it, 0, n, 0, 0, n, n) }
        if (px.all { it ushr 24 == 0 }) return null
        val within = IntArray(n * n).also { shape.getPixels(it, 0, n, 0, 0, n, n) }
        val rim = rim(px) { within[it] ushr 24 == 0xFF }
        var b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        Canvas(b).apply {
            if (rim != null) {
                val at = IntArray(2)
                val soft = drawn.extractAlpha(Paint().apply { maskFilter = BlurMaskFilter(n * RIM_DP / (BUTTON_DP - 2 * EDGE_DP), BlurMaskFilter.Blur.NORMAL) }, at)
                val p = Paint().apply { color = rim }
                repeat(2) { drawBitmap(soft, at[0].toFloat(), at[1].toFloat(), p) }
            }
            drawBitmap(drawn, 0f, 0f, null)
            drawBitmap(shape, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) })
        }
        while (b.width > side) b = Bitmap.createScaledBitmap(b, b.width / 2, b.height / 2, true)
        return b
    }

    /** [picture] in the middle of a button, pixel for pixel: without a density of its own Android doesn't scale it. */
    fun face(r: Resources, picture: Bitmap): Drawable {
        picture.density = Bitmap.DENSITY_NONE
        return BitmapDrawable(r, picture).apply { gravity = Gravity.CENTER; isFilterBitmap = false }
    }
}

/** The swap button's icons as they are made: off the main thread, each once per app, size, density and shape. Main thread only; [ready]: one is there now. */
internal class SwapIcons(private val c: Context, private val ready: () -> Unit) {
    private data class Key(val pkg: String, val size: Int, val dpi: Int, val round: Boolean, val corner: Float, val corners: Any)

    private val main = Handler(Looper.getMainLooper())
    /** A null picture: it can't be read, so it isn't asked for again until [forget]. */
    private val made = HashMap<Key, Bitmap?>()
    private val waits = HashSet<Key>()
    /** Counts [forget]: a picture asked for before it is of the app as it was. */
    private var round = 0

    private fun key(pkg: String, size: Int) = Themes.current.let { Key(pkg, size, c.resources.displayMetrics.densityDpi, it.roundPills, it.cornerScale, it.corners) }

    /** [pkg]'s icon for a button of [size] px, or null while it is being made ([making]) or can't be. */
    fun get(pkg: String, size: Int): Drawable? {
        val k = key(pkg, size)
        if (k in made) return made[k]?.let { SwapIcon.face(c.resources, it) }
        if (waits.add(k)) {
            val look = Themes.current; val r = round
            thread(name = "swap-icon", isDaemon = true) {
                val b = SwapIcon.of(c, pkg, look, size)
                main.post {
                    if (r != round) return@post
                    waits -= k
                    made.keys.removeAll { it.pkg == pkg }        // the one for another look or size
                    made[k] = b
                    ready()
                }
            }
        }
        return null
    }

    fun making(pkg: String, size: Int): Boolean = key(pkg, size) in waits

    /** An app was installed, updated or removed: its icon is read again. */
    fun forget() { round++; made.clear(); waits.clear() }
}
