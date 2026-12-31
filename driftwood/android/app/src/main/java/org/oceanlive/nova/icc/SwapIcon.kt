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
 * What the floating swap button is: the icon of the app a tap goes to, whole and with nothing around it, as large as the
 * circle of the other buttons. It is read from the installed app, so it is the one on that app now, and made once for the
 * button's own pixels: larger first ([OVER] times) and halved from there, so neither a small picture is stretched nor a
 * path drawn at another size.
 */
internal object SwapIcon {
    /** How much larger the icon is drawn first; a power of two, for whole halvings. */
    private const val OVER = 4
    /** The faint shadow under it, so an icon on ground of its own colour keeps its edge. */
    private const val SHADOW = 0x59000000

    /** Pure: the icon's side on a button of [size] px: the outside of the other buttons' light line. */
    fun side(size: Int, density: Float): Int = (size - 2 * LookDrawables.edge(density)).coerceAtLeast(1)

    /** Pure: whether an icon has a ground of its own: its pixels [px] fill the shape ([inside]: which of them are in it). */
    fun grounded(px: IntArray, inside: (Int) -> Boolean): Boolean {
        val all = px.indices.count(inside)
        return all > 0 && px.indices.count { inside(it) && px[it] ushr 24 < 250 } * 100 < all
    }

    /** Pure: left, top, right and bottom of what can be seen of a picture [n] px wide; null: nothing. */
    fun reach(px: IntArray, n: Int): IntArray? {
        val r = intArrayOf(n, n, 0, 0)
        for (i in px.indices) if (px[i] ushr 24 >= 32) {
            val x = i % n; val y = i / n
            r[0] = minOf(r[0], x); r[1] = minOf(r[1], y); r[2] = maxOf(r[2], x + 1); r[3] = maxOf(r[3], y + 1)
        }
        return r.takeIf { it[2] > it[0] }
    }

    /** Pure: 1: what can be seen of the picture [px] is all white or a very light grey, -1: all black or a very dark one, 0: neither. */
    fun tone(px: IntArray): Int {
        var light = 0; var dark = 0; var all = 0
        for (p in px) if (p ushr 24 >= 128) {
            val r = p shr 16 and 0xFF; val g = p shr 8 and 0xFF; val b = p and 0xFF
            val most = maxOf(r, g, b); val least = minOf(r, g, b)
            all++; if (least >= 215 && most - least <= 12) light++; if (most <= 60 && most - least <= 12) dark++
        }
        return if (all == 0) 0 else if (light * 100 >= all * 98) 1 else if (dark * 100 >= all * 98) -1 else 0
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
        runCatching { source(c, pkg)?.let { draw(layers(it, pkg == c.packageName), it is AdaptiveIconDrawable, look, size, c.resources.displayMetrics.density) } }
            .onFailure { android.util.Log.w("NovaSwap", "$pkg's icon", it) }.getOrNull()

    /** [icon]'s layers, the lowest first; Driftwood's [own]: its round mark alone, without the light ground that is a ring around it. */
    private fun layers(icon: Drawable, own: Boolean): List<Drawable> =
        if (icon is AdaptiveIconDrawable) listOfNotNull(icon.background.takeUnless { own && icon.foreground != null }, icon.foreground) else listOf(icon)

    /**
     * [icon] as a picture [n] px wide, with nothing behind it that isn't its own: Android 8 itself paints black under an adaptive
     * icon, so CoastPlay's, which has no ground, stood on a black square. One with a ground gets round corners.
     */
    fun plain(icon: Drawable, n: Int): Bitmap {
        fun picture(paint: Canvas.() -> Unit) = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888).also { Canvas(it).paint() }
        if (icon !is AdaptiveIconDrawable) return picture { icon.setBounds(0, 0, n, n); icon.draw(this) }
        val layers = layers(icon, false); val inset = AdaptiveIconDrawable.getExtraInsetFraction()
        fun Canvas.at(x: Float, y: Float, w: Float) = layers.forEach { l ->
            l.setBounds(Math.round(x - w * inset), Math.round(y - w * inset), Math.round(x + w + w * inset), Math.round(y + w + w * inset)); l.draw(this)
        }
        val whole = picture { at(0f, 0f, n.toFloat()) }
        val px = IntArray(n * n).also { whole.getPixels(it, 0, n, 0, 0, n, n) }
        if (grounded(px) { true }) return picture {
            clipPath(android.graphics.Path().apply { addRoundRect(0f, 0f, n.toFloat(), n.toFloat(), n * .22f, n * .22f, android.graphics.Path.Direction.CW) }); drawBitmap(whole, 0f, 0f, null)
        }
        val (l, t, r, b) = reach(px, n) ?: return whole
        val more = n.toFloat() / maxOf(r - l, b - t)
        return picture { at((n - (l + r) * more) / 2, (n - (t + b) * more) / 2, n * more) }
    }

    /** [icon] as a picture for a button of [size] px in [look]. */
    fun draw(icon: Drawable, look: NovaLook, size: Int, density: Float): Bitmap? =
        draw(layers(icon, false), icon is AdaptiveIconDrawable, look, size, density)

    /**
     * The same from its [layers], the lowest first; [large]: they are an adaptive icon's, larger than what shows of them. One
     * with a ground is cut to the shape [look] gives its buttons, as the system cuts it to its own; one without (CoastPlay's,
     * Driftwood's own mark) isn't cut, and what can be seen of it is as large as the others' circle.
     */
    fun draw(layers: List<Drawable>, large: Boolean, look: NovaLook, size: Int, density: Float): Bitmap? {
        val n = side(size, density) * OVER; val whole = size * OVER; val edge = (whole - n) / 2
        fun picture(w: Int, paint: Canvas.() -> Unit) = Bitmap.createBitmap(w, w, Bitmap.Config.ARGB_8888).also { Canvas(it).paint() }
        fun pixels(b: Bitmap) = IntArray(n * n).also { b.getPixels(it, 0, n, 0, 0, n, n) }
        val inset = if (large) AdaptiveIconDrawable.getExtraInsetFraction() else 0f
        /** What shows of the icon, [w] wide, from [x], [y]. */
        fun Canvas.icon(x: Float, y: Float, w: Float) {
            val m = w * inset
            for (l in layers) { l.setBounds(Math.round(x - m), Math.round(y - m), Math.round(x + w + m), Math.round(y + w + m)); l.draw(this) }
        }
        val shape = picture(n) { LookDrawables.button(look, Color.BLACK, Color.TRANSPARENT, 0, n).apply { setBounds(0, 0, n, n) }.draw(this) }
        var icon = picture(n) { icon(0f, 0f, n.toFloat()) }
        val px = pixels(icon)
        val seen = reach(px, n) ?: return null
        val within = pixels(shape)
        if (large && grounded(px) { within[it] ushr 24 == 0xFF }) {
            Canvas(icon).drawBitmap(shape, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) })
        } else {
            val (l, t, r, b) = seen
            val more = n.toFloat() / maxOf(r - l, b - t)
            icon = picture(n) { icon((n - (l + r) * more) / 2, (n - (t + b) * more) / 2, n * more) }
        }
        val at = IntArray(2)
        val soft = icon.extractAlpha(Paint().apply { maskFilter = BlurMaskFilter(1.5f * edge.coerceAtLeast(1), BlurMaskFilter.Blur.NORMAL) }, at)
        var b = picture(whole) {
            drawBitmap(soft, (edge + at[0]).toFloat(), edge + at[1] + density * OVER, Paint().apply { color = SHADOW })
            drawBitmap(icon, edge.toFloat(), edge.toFloat(), null)
        }
        while (b.width > size) b = Bitmap.createScaledBitmap(b, b.width / 2, b.height / 2, true)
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
