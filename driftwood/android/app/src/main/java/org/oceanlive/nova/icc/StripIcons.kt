package org.oceanlive.nova.icc

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.PathParser
import org.oceanlive.nova.ui.CarIcons
import kotlin.math.cos
import kotlin.math.sin

/**
 * White icons for the climate display strip (icc/ClimateOverlay.kt), drawn as vector paths so they stay
 * sharp at the strip's size: each is drawn in a box [s] pixels square centred on (cx, cy), with the stroke [p]
 * already set up (colour, alpha, width). Nothing here touches the car.
 */
object StripIcons {
    /** One for each thread: OV Oops draws some of its pictures ahead, off the main thread (ui/StockStripArt.kt). */
    private val paths = object : ThreadLocal<Path>() { override fun initialValue() = Path() }
    private val rects = object : ThreadLocal<RectF>() { override fun initialValue() = RectF() }
    private val path: Path get() = paths.get()!!
    private val rect: RectF get() = rects.get()!!

    private fun Paint.stroke(): Paint { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; return this }

    /** A small wavy line from (x, y0) up to (x, y1): heat rising. */
    private fun wave(c: Canvas, p: Paint, x: Float, y0: Float, y1: Float, amp: Float) {
        path.reset(); path.moveTo(x, y0)
        val h = (y1 - y0) / 2f
        path.cubicTo(x - amp, y0 + h * .35f, x + amp, y0 + h * .65f, x, y0 + h)
        path.cubicTo(x - amp, y0 + h * 1.35f, x + amp, y0 + h * 1.65f, x, y1)
        c.drawPath(path, p.stroke())
    }

    private fun arrowHead(c: Canvas, p: Paint, x: Float, y: Float, angle: Double, len: Float) {
        for (d in listOf(2.5, -2.5)) {
            val a = angle + Math.PI + d * .2
            c.drawLine(x, y, x + (cos(a) * len).toFloat(), y + (sin(a) * len).toFloat(), p.stroke())
        }
    }

    private fun arrow(c: Canvas, p: Paint, x0: Float, y0: Float, x1: Float, y1: Float, head: Float) {
        c.drawLine(x0, y0, x1, y1, p.stroke())
        arrowHead(c, p, x1, y1, Math.atan2((y1 - y0).toDouble(), (x1 - x0).toDouble()), head)
    }

    /** A "−" (a step down on the strip's temperature, fan and volume), [s] wide. */
    fun minus(c: Canvas, p: Paint, cx: Float, cy: Float, s: Float) {
        c.drawLine(cx - s / 2f, cy, cx + s / 2f, cy, p.stroke())
    }

    /** A "+" (a step up), [s] wide. */
    fun plus(c: Canvas, p: Paint, cx: Float, cy: Float, s: Float) {
        c.drawLine(cx - s / 2f, cy, cx + s / 2f, cy, p.stroke())
        c.drawLine(cx, cy - s / 2f, cx, cy + s / 2f, p)
    }

    /** A thermometer (the strip's "Climate" place: opens the climate screen). */
    fun thermometer(c: Canvas, p: Paint, cx: Float, cy: Float, s: Float) {
        val r = s * .14f; val bulbY = cy + s * .28f; val w = s * .07f; val top = cy - s * .42f
        path.reset()
        path.moveTo(cx - w, bulbY - r * .8f); path.lineTo(cx - w, top + w)
        path.quadTo(cx - w, top, cx, top); path.quadTo(cx + w, top, cx + w, top + w)
        path.lineTo(cx + w, bulbY - r * .8f)
        c.drawPath(path, p.stroke())
        rect.set(cx - r, bulbY - r, cx + r, bulbY + r)
        c.drawArc(rect, -60f, 300f, false, p)
        for (k in 0..2) c.drawLine(cx + w + s * .06f, top + s * .14f + k * s * .12f, cx + w + s * .14f, top + s * .14f + k * s * .12f, p)
    }

    /** Front (windshield) defrost: a curved screen with three rising waves. */
    fun frontDefrost(c: Canvas, p: Paint, cx: Float, cy: Float, s: Float) {
        val w = s * .45f; val top = cy - s * .05f; val bottom = cy + s * .38f
        path.reset()
        path.moveTo(cx - w, bottom); path.quadTo(cx - w * .9f, top, cx, top); path.quadTo(cx + w * .9f, top, cx + w, bottom)
        path.quadTo(cx, bottom - s * .1f, cx - w, bottom)
        c.drawPath(path, p.stroke())
        for (k in -1..1) wave(c, p, cx + k * s * .2f, cy - s * .42f, cy + s * .2f, s * .06f)
    }

    /** Rear defrost: a rounded rectangle with three wavy lines. */
    fun rearDefrost(c: Canvas, p: Paint, cx: Float, cy: Float, s: Float) {
        rect.set(cx - s * .42f, cy - s * .2f, cx + s * .42f, cy + s * .36f)
        c.drawRoundRect(rect, s * .08f, s * .08f, p.stroke())
        for (k in -1..1) wave(c, p, cx + k * s * .2f, cy - s * .46f, cy + s * .14f, s * .06f)
    }

    /** A filled shape on 24 units (ui/CarIcons.kt), made once and kept at the sizes it was drawn in. */
    private class Shape(private val d: String) {
        private val own: Path by lazy { PathParser().parsePathString(d).toPath().asAndroidPath().also { it.fillType = Path.FillType.EVEN_ODD } }
        private val sized = android.util.LruCache<Float, Path>(6)
        /** [k] times as large around its middle; [k] below 0 mirrors it. */
        fun at(k: Float, kx: Float): Path = sized.get(kx) ?: Path().also { own.transform(Matrix().apply { setTranslate(-12f, -12f); postScale(kx, k) }, it); sized.put(kx, it) }
    }
    private val fan = Shape(CarIcons.FAN)
    private val wheel = Shape(CarIcons.WHEEL_LOW)
    private val seated = Shape(CarIcons.SEATED)

    /** [shape], 21 of its 24 units [s] wide, filled. */
    private fun shape(c: Canvas, p: Paint, shape: Shape, cx: Float, cy: Float, s: Float, mirror: Boolean = false) {
        val k = s / 21f
        val was = p.style; p.style = Paint.Style.FILL
        val n = c.save(); c.translate(cx, cy); c.drawPath(shape.at(k, if (mirror) -k else k), p); c.restoreToCount(n)
        p.style = was
    }

    /** A four-blade fan. */
    fun fan(c: Canvas, p: Paint, cx: Float, cy: Float, s: Float) = shape(c, p, fan, cx, cy, s)

    /** A speaker with two sound arcs. */
    fun speaker(c: Canvas, p: Paint, cx: Float, cy: Float, s: Float, muted: Boolean = false) {
        val x = cx - s * .3f
        path.reset()
        path.moveTo(x - s * .12f, cy - s * .12f); path.lineTo(x + s * .02f, cy - s * .12f); path.lineTo(x + s * .2f, cy - s * .3f)
        path.lineTo(x + s * .2f, cy + s * .3f); path.lineTo(x + s * .02f, cy + s * .12f); path.lineTo(x - s * .12f, cy + s * .12f); path.close()
        c.drawPath(path, p.stroke())
        if (muted) {
            // speakers off: no sound waves, a slash across the speaker
            c.drawLine(x - s * .24f, cy - s * .36f, x + s * .5f, cy + s * .36f, p.stroke())
            return
        }
        for (k in 1..2) {
            val r = s * .14f * k
            rect.set(x + s * .2f - r, cy - r, x + s * .2f + r, cy + r)
            c.drawArc(rect, -45f, 90f, false, p.stroke())
        }
    }

    /** Seat heat: somebody in the seat and two waves; [level] dots (0..3) under it (null: no dots). */
    fun seatHeat(c: Canvas, p: Paint, cx: Float, cy: Float, s: Float, level: Int?, mirror: Boolean) {
        val k = s / 21f; val m = if (mirror) -k else k; val y = if (level != null) cy - s * .06f else cy
        shape(c, p, seated, cx, y, s, mirror)
        for (x in listOf(3.7f, 7.4f)) wave(c, p, cx + m * x, y - 9.5f * k, y - 5.2f * k, 1.3f * k)
        if (level != null) dots(c, p, cx, cy + s * .52f, s, level)
    }

    /** Seat cooling: the same with air rising. */
    fun seatCool(c: Canvas, p: Paint, cx: Float, cy: Float, s: Float, mirror: Boolean) {
        val k = s / 21f; val m = if (mirror) -k else k
        shape(c, p, seated, cx, cy, s, mirror)
        for (x in listOf(3.7f, 7.8f)) arrow(c, p, cx + m * x, cy - 4.4f * k, cx + m * x, cy - 9.8f * k, 1.8f * k)
    }

    /** Level dots, 3 in a row, the first [level] filled. */
    fun dots(c: Canvas, p: Paint, cx: Float, y: Float, s: Float, level: Int) {
        val r = s * .045f
        for (k in 0..2) {
            val x = cx + (k - 1) * s * .16f
            p.style = if (k < level) Paint.Style.FILL else Paint.Style.STROKE
            c.drawCircle(x, y, r, p)
        }
        p.style = Paint.Style.STROKE
    }

    /** The Ocean's steering wheel with warm air above. */
    fun wheelHeat(c: Canvas, p: Paint, cx: Float, cy: Float, s: Float) {
        val k = s / 21f
        shape(c, p, wheel, cx, cy, s)
        for (x in -1..1) wave(c, p, cx + x * 4f * k, cy - 9.7f * k, cy - 6.5f * k, 1f * k)
    }

    /** A snowflake. */
    fun snowflake(c: Canvas, p: Paint, cx: Float, cy: Float, s: Float) {
        val r = s * .4f
        for (k in 0 until 3) {
            val a = Math.PI / 3 * k + Math.PI / 2
            val dx = (cos(a) * r).toFloat(); val dy = (sin(a) * r).toFloat()
            c.drawLine(cx - dx, cy - dy, cx + dx, cy + dy, p.stroke())
            for (end in listOf(1f, -1f)) {
                val bx = cx + dx * .62f * end; val by = cy + dy * .62f * end
                for (side in listOf(.6, -.6)) {
                    val b = a + side + (if (end < 0) Math.PI else 0.0)
                    c.drawLine(bx, by, bx + (cos(b) * r * .28f).toFloat(), by + (sin(b) * r * .28f).toFloat(), p)
                }
            }
        }
    }

    /** Recirculation: a car's outline with a circular arrow inside. */
    fun recirc(c: Canvas, p: Paint, cx: Float, cy: Float, s: Float) {
        val w = s * .48f; val base = cy + s * .22f
        path.reset()
        path.moveTo(cx - w, base); path.lineTo(cx - w, base - s * .16f); path.lineTo(cx - w * .55f, base - s * .2f)
        path.lineTo(cx - w * .3f, cy - s * .32f); path.lineTo(cx + w * .35f, cy - s * .32f); path.lineTo(cx + w * .65f, base - s * .2f)
        path.lineTo(cx + w, base - s * .14f); path.lineTo(cx + w, base)
        c.drawPath(path, p.stroke())
        c.drawCircle(cx - w * .55f, base + s * .04f, s * .07f, p)
        c.drawCircle(cx + w * .55f, base + s * .04f, s * .07f, p)
        val r = s * .13f; val ay = cy - s * .06f
        rect.set(cx - r, ay - r, cx + r, ay + r)
        c.drawArc(rect, 200f, 290f, false, p)
        val end = Math.toRadians(130.0)
        arrowHead(c, p, cx + (cos(end) * r).toFloat(), ay + (sin(end) * r).toFloat(), end + Math.PI / 2, s * .07f)
    }

    /**
     * Airflow mode: a seated person with the arrows of [mode] (1 face, 2 face + feet, 3 feet, 4 feet + windshield,
     * 5 windshield; anything else: the person alone). [mirror]: facing the other way (the passenger's side).
     */
    fun airflow(c: Canvas, p: Paint, cx: Float, cy: Float, s: Float, mode: Int?, mirror: Boolean) {
        val m = if (mirror) -1f else 1f
        val px = cx + m * s * .12f
        c.drawCircle(px, cy - s * .32f, s * .08f, p.stroke())                       // head
        path.reset()
        path.moveTo(px, cy - s * .2f); path.lineTo(px + m * s * .04f, cy + s * .08f)  // back
        path.lineTo(px - m * s * .2f, cy + s * .1f)                                 // thigh
        path.lineTo(px - m * s * .22f, cy + s * .38f)                               // shin
        c.drawPath(path, p)
        val head = s * .08f
        val face = mode == 1 || mode == 2
        val feet = mode == 2 || mode == 3 || mode == 4
        val screen = mode == 4 || mode == 5
        if (face) arrow(c, p, px - m * s * .48f, cy - s * .3f, px - m * s * .16f, cy - s * .3f, head)
        if (feet) arrow(c, p, px - m * s * .5f, cy + s * .16f, px - m * s * .3f, cy + s * .34f, head)
        if (screen) arrow(c, p, px - m * s * .38f, cy - s * .08f, px - m * s * .5f, cy - s * .44f, head)
    }
}
