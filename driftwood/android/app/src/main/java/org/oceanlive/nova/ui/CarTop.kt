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
 * The picture of the car from above, in its paint, with the doors, the trunk and the sunroof that are open standing open.
 *
 * Three pictures and how the light falls on the painted body of each (res/drawable-nodpi/car_top, car_front, car_rear and
 * their _paint): closed; both front doors and the trunk open; both rear doors open. Of the last two only what the open
 * part changed is taken over, on its own side of the car. The sunroof's panel slides back over the fixed one behind it, by as much
 * as it is open, and car_roof is what is seen under it ([slide]). Rendered from "Fisker Ocean 3D" (ui/StockCar.kt has the
 * credit, tools/stock-car/README.md how they are made). A car without the solar roof has a plain dark pane drawn over it ([glass]).
 */
internal object CarTop {
    /** The closed car's picture. */
    const val W = 500
    const val H = 1119
    /** The ground the open ones stand on, and where the closed car begins on it. */
    const val GROUND_W = 940
    const val GROUND_H = 1199
    const val LEFT = 220
    /** On the front picture the tailgate is below this, the doors are above. */
    private const val TRUNK_FROM = 812

    /** [open]: the parts that stand open, as [FL] and so on; [small]: so many times smaller (1, 2, 4); [glass]: the roof is one dark pane; [roof]: how far
     *  its panel is back, in tenths ([tenths]). */
    data class Key(val colour: Int?, val open: Int = 0, val small: Int = 1, val glass: Boolean = false, val roof: Int = 0)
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

    /** Pure: how far the sunroof's panel is back, in tenths: at least one when it is open at all, all the way when nobody knows how far. */
    fun tenths(open: Collection<Part>, amount: Map<Part, Float>): Int =
        if (Part.ROOF !in open) 0 else Math.round((amount[Part.ROOF] ?: 1f) * 10).coerceIn(1, 10)

    private val cache = object : android.util.LruCache<Key, Bitmap>(4) {}

    /** What is ready without waiting; null: [picture] has to make it first, off the main thread. */
    fun ready(c: Context, k: Key): Bitmap? = cache.get(k) ?: if (StockArt.atOnce) picture(c, k) else null

    /** The picture for [k]: [W] x [H], or [GROUND_W] x [GROUND_H] with something open. Not to be recycled. */
    fun picture(c: Context, k: Key): Bitmap = cache.get(k) ?: synchronized(cache) { cache.get(k) ?: make(c, k).also { cache.put(k, it) } }

    private fun make(c: Context, k: Key): Bitmap {
        if (k.small > 1) return picture(c, k.copy(small = k.small / 2)).let { Bitmap.createScaledBitmap(it, it.width / 2, it.height / 2, true) }
        fun read(id: Int): IntArray {
            val b = BitmapFactory.decodeResource(c.resources, id, BitmapFactory.Options().apply { inScaled = false })
            return IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }.also { b.recycle() }
        }
        val px = read(R.drawable.car_top)
        if (k.glass) glass(px) else if (k.roof > 0) slide(px, read(R.drawable.car_roof), k.roof)
        val light = if (k.colour != null || k.open != 0) read(R.drawable.car_top_paint) else null
        if (k.open == 0) {
            if (k.colour != null) CarPaint.paint(px, light!!, k.colour)
            return Bitmap.createBitmap(px, W, H, Bitmap.Config.ARGB_8888)
        }
        val all = IntArray(GROUND_W * GROUND_H); val on = IntArray(GROUND_W * GROUND_H)
        for (y in 0 until H) { px.copyInto(all, y * GROUND_W + LEFT, y * W, (y + 1) * W); light!!.copyInto(on, y * GROUND_W + LEFT, y * W, (y + 1) * W) }
        fun take(picture: Int, paint: Int, part: (x: Int, y: Int) -> Int) {
            val p = read(picture); val l = read(paint)
            for (i in p.indices) {
                if (l[i] shr 8 and 1 == 0 || k.open and part(i % GROUND_W, i / GROUND_W) == 0) continue
                all[i] = p[i]; on[i] = l[i]
            }
        }
        val middle = LEFT + W / 2
        if (k.open and (FL or FR or TRUNK) != 0)
            take(R.drawable.car_front, R.drawable.car_front_paint) { x, y -> if (y >= TRUNK_FROM) TRUNK else if (x < middle) FL else FR }
        if (k.open and (RL or RR) != 0) take(R.drawable.car_rear, R.drawable.car_rear_paint) { x, _ -> if (x < middle) RL else RR }
        if (k.colour != null) CarPaint.paint(all, on, k.colour)
        return Bitmap.createBitmap(all, GROUND_W, GROUND_H, Bitmap.Config.ARGB_8888)
    }

    /** The roof's glass on the closed picture, both of its panels: left, top, right, bottom, and how round its corners are. */
    private val PANE = floatArrayOf(122f, 490f, 379f, 943f, 6f)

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
    /** The sunroof's panel on the closed picture, right and bottom not in it, and how far it goes back over the fixed one behind it. */
    private const val PANEL_LEFT = 123
    private const val PANEL_TOP = 491
    private const val PANEL_RIGHT = 378
    private const val PANEL_BOTTOM = 709
    const val TRAVEL = 210

    /** Pure: the panel [tenths] of its way back in [px], the closed picture; where it was, [under], as big as the panel. */
    fun slide(px: IntArray, under: IntArray, tenths: Int) {
        val w = PANEL_RIGHT - PANEL_LEFT; val h = PANEL_BOTTOM - PANEL_TOP; val down = TRAVEL * tenths / 10
        val panel = IntArray(w * h)
        for (y in 0 until h) {
            val at = (PANEL_TOP + y) * W + PANEL_LEFT
            px.copyInto(panel, y * w, at, at + w); under.copyInto(px, at, y * w, (y + 1) * w)
        }
        for (y in 0 until h) panel.copyInto(px, (PANEL_TOP + down + y) * W + PANEL_LEFT, y * w, (y + 1) * w)
    }

    private val TINT = floatArrayOf(.88f, 1f, 1.14f)

    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /** Draws [b], a picture for something open or for nothing, so that the closed car's place is [w] x [h] at [x], [y]. */
    fun draw(c: Canvas, b: Bitmap, x: Float, y: Float, w: Float, h: Float, open: Boolean) {
        val to = if (!open) RectF(x, y, x + w, y + h)
            else (x - w * LEFT / W).let { left -> RectF(left, y, left + w * GROUND_W / W, y + h * GROUND_H / H) }
        c.drawBitmap(b, null, to, smooth)
    }

    /** By how much the picture is made smaller, in halves, for a car [h] pixels long. */
    fun small(h: Float): Int = if (h * 4 <= H) 4 else if (h * 2 <= H) 2 else 1

    internal fun resetForTest() = cache.evictAll()
}

/** The car from above in its place of [width] x [height], whole and in its middle, with the doors and the trunk that are open. */
@Composable
internal fun CarFromAbove(shown: OpenShown?, width: Dp, height: Dp, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val rhd = DriveSide.flow(context).collectAsState().value == true
    val open = CarTop.open(shown?.parts?.open.orEmpty(), rhd)
    val glass = rememberGlassRoof()
    val roof = if (glass) 0 else CarTop.tenths(shown?.parts?.open.orEmpty(), shown?.parts?.amount.orEmpty())
    Box(modifier.size(width, height), contentAlignment = Alignment.Center) {
        val w = minOf(width, height * OpenShapes.WIDE); val h = w / OpenShapes.WIDE
        val key = CarTop.Key(rememberCarPaint(), open, CarTop.small(with(LocalDensity.current) { h.toPx() }), glass, roof)
        var made by remember(key) { mutableStateOf(if (open == 0 && roof == 0) null else CarTop.ready(context, key)) }
        if ((open != 0 || roof != 0) && made == null) LaunchedEffect(key) { made = withContext(Dispatchers.Default) { CarTop.picture(context, key) } }
        val b = made
        if (b == null) StockPicture(StockPic.CAR_TOP, w, h)
        else Spacer(Modifier.size(w, h).drawBehind { drawIntoCanvas { CarTop.draw(it.nativeCanvas, b, 0f, 0f, size.width, size.height, open != 0) } })
        if (shown != null) OpenOverlay(shown, w, h)
    }
}
