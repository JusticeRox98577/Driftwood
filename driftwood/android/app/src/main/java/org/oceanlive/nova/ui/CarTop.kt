package org.oceanlive.nova.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oceanlive.nova.R
import org.oceanlive.nova.icc.DriveSide
import org.oceanlive.nova.icc.OpenParts
import org.oceanlive.nova.icc.OpenParts.Part

/**
 * The picture of the car from above, in its paint, with the doors and the trunk that are open standing open.
 *
 * Three pictures and how the light falls on the painted body of each (res/drawable-nodpi/car_top, car_front, car_rear and
 * their _paint): closed; both front doors and the trunk open; both rear doors open. Of the last two only what the open
 * part changed is taken over, on its own side of the car. Rendered from "Fisker Ocean 3D" (ui/StockCar.kt has the credit);
 * driftwood/tools/stock-car makes them again. A car without the solar roof has a plain dark pane drawn over it ([glass]).
 */
internal object CarTop {
    /** The closed car's picture. */
    const val W = 277
    const val H = 620
    /** The ground the open ones stand on, and where the closed car begins on it. */
    const val GROUND_W = 522
    const val GROUND_H = 664
    const val LEFT = 122
    /** On the front picture the tailgate is below this, the doors are above. */
    private const val TRUNK_FROM = 450

    /** [open]: the parts that stand open, as [FL] and so on; [lit]: the colour of their edge; [half]: at half the size; [glass]: the roof is one dark pane. */
    data class Key(val colour: Int?, val open: Int = 0, val lit: Int = 0, val half: Boolean = false, val glass: Boolean = false)
    const val FL = 1
    const val FR = 2
    const val RL = 4
    const val RR = 8
    const val TRUNK = 16

    /** Pure: the doors and the trunk among [open], for a car with its wheel on the right ([rhd]) or the left. */
    fun open(open: Collection<Part>, rhd: Boolean): Int = open.sumOf { p ->
        val left = OpenShapes.left(p, rhd)
        when {
            p.kind == OpenParts.Kind.TRUNK -> TRUNK
            p.kind != OpenParts.Kind.DOOR -> 0
            p == Part.DRIVER_DOOR || p == Part.PASSENGER_DOOR -> if (left) FL else FR
            else -> if (left) RL else RR
        }
    }

    private val cache = object : android.util.LruCache<Key, Bitmap>(4) {}

    /** What is ready without waiting; null: [picture] has to make it first, off the main thread. */
    fun ready(c: Context, k: Key): Bitmap? = cache.get(k) ?: if (StockArt.atOnce) picture(c, k) else null

    /** The picture for [k]: [W] x [H], or [GROUND_W] x [GROUND_H] with something open. Not to be recycled. */
    fun picture(c: Context, k: Key): Bitmap = cache.get(k) ?: synchronized(cache) { cache.get(k) ?: make(c, k).also { cache.put(k, it) } }

    private fun make(c: Context, k: Key): Bitmap {
        if (k.half) return picture(c, k.copy(half = false)).let { Bitmap.createScaledBitmap(it, it.width / 2, it.height / 2, true) }
        fun read(id: Int): IntArray {
            val b = BitmapFactory.decodeResource(c.resources, id, BitmapFactory.Options().apply { inScaled = false })
            return IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }.also { b.recycle() }
        }
        val px = read(R.drawable.car_top)
        if (k.glass) glass(px)
        val light = if (k.colour != null || k.open != 0) read(R.drawable.car_top_paint) else null
        if (k.open == 0) {
            if (k.colour != null) CarPaint.paint(px, light!!, k.colour)
            return Bitmap.createBitmap(px, W, H, Bitmap.Config.ARGB_8888)
        }
        val all = IntArray(GROUND_W * GROUND_H); val on = IntArray(GROUND_W * GROUND_H)
        for (y in 0 until H) { px.copyInto(all, y * GROUND_W + LEFT, y * W, (y + 1) * W); light!!.copyInto(on, y * GROUND_W + LEFT, y * W, (y + 1) * W) }
        val edge = BooleanArray(all.size)
        fun take(picture: Int, paint: Int, part: (x: Int, y: Int) -> Int) {
            val p = read(picture); val l = read(paint)
            for (i in p.indices) {
                val bits = l[i] shr 8 and 3
                if (bits == 0 || k.open and part(i % GROUND_W, i / GROUND_W) == 0) continue
                if (bits and 1 != 0) { all[i] = p[i]; on[i] = l[i]; edge[i] = false }
                if (bits and 2 != 0) edge[i] = true
            }
        }
        val middle = LEFT + W / 2
        if (k.open and (FL or FR or TRUNK) != 0)
            take(R.drawable.car_front, R.drawable.car_front_paint) { x, y -> if (y >= TRUNK_FROM) TRUNK else if (x < middle) FL else FR }
        if (k.open and (RL or RR) != 0) take(R.drawable.car_rear, R.drawable.car_rear_paint) { x, _ -> if (x < middle) RL else RR }
        if (k.colour != null) CarPaint.paint(all, on, k.colour)
        for (i in all.indices) if (edge[i]) all[i] = k.lit
        return Bitmap.createBitmap(all, GROUND_W, GROUND_H, Bitmap.Config.ARGB_8888)
    }

    /** The roof's glass on the closed picture, from the windshield's frame to the tailgate's spoiler: left, top, right, bottom, and how round its corners are. */
    private val PANE = floatArrayOf(67.5f, 263f, 210f, 541f, 5f)

    /** Pure: one dark pane over the solar roof in [px], the closed picture: no cells, no lines, no gap, only a faint light along it. */
    fun glass(px: IntArray) {
        val (l, t, r, b, round) = PANE
        for (y in t.toInt()..b.toInt()) for (x in l.toInt()..r.toInt()) {
            val i = y * W + x
            // how much of the pixel is the pane: 1 inside, less on its edge
            val dx = maxOf(l + round - (x + .5f), x + .5f - (r - round), 0f); val dy = maxOf(t + round - (y + .5f), y + .5f - (b - round), 0f)
            val on = (round + .5f - kotlin.math.hypot(dx, dy)).coerceIn(0f, 1f)
            if (on == 0f) continue
            // lighter to the front, where it bends down to the windshield, and along a soft line left of its middle
            val front = 1 - (y - t) / (b - t); val side = (x - l) / (r - l) - .3f
            val light = 11f + 9f * front * front + 6f * kotlin.math.exp(-side * side * 22f)
            var out = px[i] and (0xFF shl 24)
            for ((k, tone) in TINT.withIndex()) {
                val sh = 16 - 8 * k; val was = px[i] shr sh and 0xFF
                out = out or (Math.round(was + (light * tone - was) * on).coerceIn(0, 255) shl sh)
            }
            px[i] = out
        }
    }
    private val TINT = floatArrayOf(.88f, 1f, 1.14f)

    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /** Draws [b], a picture for something open or for nothing, so that the closed car's place is [w] x [h] at [x], [y]. */
    fun draw(c: Canvas, b: Bitmap, x: Float, y: Float, w: Float, h: Float, open: Boolean) {
        val to = if (!open) RectF(x, y, x + w, y + h)
            else (x - w * LEFT / W).let { left -> RectF(left, y, left + w * GROUND_W / W, y + h * GROUND_H / H) }
        c.drawBitmap(b, null, to, smooth)
    }

    /** Whether a car [h] pixels long is drawn from the picture at half its size. */
    fun half(h: Float): Boolean = h * 2 <= H

    internal fun resetForTest() = cache.evictAll()
}

/** The car from above in its place of [width] x [height], whole and in its middle, with the doors and the trunk that are open. */
@Composable
internal fun CarFromAbove(shown: OpenShown?, width: Dp, height: Dp, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val rhd = DriveSide.flow(context).collectAsState().value == true
    val open = CarTop.open(shown?.parts?.open.orEmpty(), rhd)
    Box(modifier.size(width, height), contentAlignment = Alignment.Center) {
        val w = minOf(width, height * OpenShapes.WIDE); val h = w / OpenShapes.WIDE
        val key = CarTop.Key(rememberCarPaint(), open, OpenShapes.lit(Stock.on && Themes.current.palette.light), CarTop.half(with(LocalDensity.current) { h.toPx() }), rememberGlassRoof())
        var made by remember(key) { mutableStateOf(if (open == 0) null else CarTop.ready(context, key)) }
        if (open != 0 && made == null) LaunchedEffect(key) { made = withContext(Dispatchers.Default) { CarTop.picture(context, key) } }
        val b = made
        if (b == null) StockPicture(StockPic.CAR_TOP, w, h)
        else Spacer(Modifier.size(w, h).drawBehind { drawIntoCanvas { CarTop.draw(it.nativeCanvas, b, 0f, 0f, size.width, size.height, open = true) } })
        if (shown != null) OpenOverlay(shown, w, h)
    }
}
