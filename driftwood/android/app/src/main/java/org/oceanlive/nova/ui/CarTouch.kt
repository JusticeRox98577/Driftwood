package org.oceanlive.nova.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.launch
import org.oceanlive.nova.car.CarControls
import org.oceanlive.nova.car.Glass

/** The window outlines in the drawing's 1526 x 560 frame (traced over res/raw/ocean_outline.txt). */
private val GLASS_SHAPES: Map<Glass, List<Offset>> = mapOf(
    Glass.QUARTER to listOf(Offset(250f, 97f), Offset(415f, 82f), Offset(384f, 139f), Offset(276f, 138f)),
    Glass.REAR to listOf(Offset(445f, 79f), Offset(620f, 75f), Offset(523f, 180f), Offset(437f, 147f), Offset(427f, 112f)),
    Glass.FRONT to listOf(Offset(656f, 75f), Offset(765f, 80f), Offset(870f, 118f), Offset(1000f, 182f), Offset(1062f, 194f), Offset(880f, 192f), Offset(683f, 185f)),
    Glass.TAILGATE to listOf(Offset(200f, 97f), Offset(250f, 97f), Offset(276f, 138f), Offset(314f, 172f), Offset(170f, 173f), Offset(200f, 120f)),
)

private class Shape(val points: List<Offset>) {
    val path by lazy { Path().apply { moveTo(points[0].x, points[0].y); for (p in points.drop(1)) lineTo(p.x, p.y); close() } }
    val bounds: Rect = Rect(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
    val centre = Offset(points.map { it.x }.average().toFloat(), points.map { it.y }.average().toFloat())

    /** Even-odd ray cast. */
    fun contains(p: Offset): Boolean {
        var inside = false
        var j = points.size - 1
        for (i in points.indices) {
            val a = points[i]; val b = points[j]
            if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
            j = i
        }
        return inside
    }
}

private val SHAPES = GLASS_SHAPES.mapValues { Shape(it.value) }

/** Which window a tap at [p] (drawing frame) is on; a little forgiving around the edges. */
internal fun glassAt(p: Offset): Glass? =
    SHAPES.entries.firstOrNull { it.value.contains(p) }?.key
        ?: SHAPES.entries.filter { it.value.bounds.inflate(18f).contains(p) }.minByOrNull { (it.value.centre - p).getDistance() }?.key

private val RollEase = CubicBezierEasing(.45f, 0f, .2f, 1f)

/**
 * The car drawing you can touch: tap a window and its glass rolls down (tap again to roll it up), with a
 * glowing top edge as it moves. Closed glass is a faint cyan tint; a soft pulse on each window shows it can
 * be tapped. Until window commands reach the car (CarControls.canSend) this is a preview and the screen
 * says so; when the car reports window positions, the glass follows the car.
 */
@Composable
fun TouchCar(
    modifier: Modifier = Modifier, animate: Boolean = true,
    /** Start turned (yaw, pitch in radians): for screenshots. */
    startTurn: Offset = Offset.Zero,
    /** Windows can be tapped. Off without Nova hardware: nothing can reach the car, so the glass only follows the car's report. */
    touchable: Boolean = LocalHardware.current,
    /** A tap on the car when its windows can't be tapped (no Nova hardware): e.g. open the Battery tab. */
    onTapCar: (() -> Unit)? = null,
    overlay: (DrawScope.(scale: Float) -> Unit)? = null,
) {
    val toast = LocalToast.current
    val requested by CarControls.windows.collectAsState()
    val signals = rememberCarSignals()
    val target = CarControls.shown(if (touchable) requested else emptyMap(), signals)
    val motion = LocalMotion.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    // one animated position per window, and a flash when a window is tapped
    val pos = remember { Glass.entries.associateWith { g -> Animatable(target[g] ?: 0f) } }
    val flash = remember { Glass.entries.associateWith { Animatable(0f) } }
    for (g in Glass.entries) {
        val t = target[g] ?: 0f
        LaunchedEffect(t) { if (motion) pos.getValue(g).animateTo(t, tween(1600, easing = RollEase)) else pos.getValue(g).snapTo(t) }
    }
    // read only while drawing the glass (below): a frame of the hint redraws, it doesn't recompose the car
    val hint: androidx.compose.runtime.State<Float> = if (motion && touchable) rememberInfiniteTransition(label = "hint").animateFloat(0f, 1f, infiniteRepeatable(tween(2600, easing = LinearEasing)), label = "hint")
        else remember { androidx.compose.runtime.mutableFloatStateOf(0f) }

    // drag to turn the car in 3D; let go and it springs back to the side view
    val context = androidx.compose.ui.platform.LocalContext.current
    val seg = remember { Ocean3D.segments(context) }
    val buffers = remember { seg.mapValues { (_, a) -> Array(BANDS) { FloatArray(a.size / 6 * 4) } } }
    val yaw = remember { Animatable(startTurn.x) }
    val pitch = remember { Animatable(startTurn.y) }
    val turned = kotlin.math.hypot(yaw.value, pitch.value)
    val flat = 1f - (turned / .08f).coerceIn(0f, 1f)

    fun tap(g: Glass) {
        CarControls.toggle(g)
        val down = (CarControls.windows.value[g] ?: 0f) > .5f
        scope.launch { flash.getValue(g).snapTo(1f); flash.getValue(g).animateTo(0f, tween(900)) }
        toast("${g.label} ${if (down) "down" else "up"}" + if (CarControls.canSend) "" else " (preview: window control comes with the car-controls update)")
    }

    CarDrawing(
        modifier
            .semantics {
                contentDescription = if (touchable) "Your Ocean. Drag to turn it; tap a window to roll it down or up." else "Your Ocean. Drag to turn it."
                if (touchable) customActions = Glass.entries.map { g -> CustomAccessibilityAction("Roll ${g.label.lowercase()} down or up") { tap(g); true } }
            }
            .pointerInput(motion) {
                detectDragGestures(
                    onDragStart = { scope.launch { yaw.stop(); pitch.stop() } },
                    onDragEnd = {
                        scope.launch { if (motion) yaw.animateTo(0f, Spring3D) else yaw.snapTo(0f) }
                        scope.launch { if (motion) pitch.animateTo(0f, Spring3D) else pitch.snapTo(0f) }
                    },
                    onDragCancel = { scope.launch { yaw.snapTo(0f); pitch.snapTo(0f) } },
                ) { change, d ->
                    change.consume()
                    val perDp = 1f / density
                    scope.launch {
                        yaw.snapTo(yaw.value + d.x * perDp * .012f)
                        pitch.snapTo((pitch.value + d.y * perDp * .006f).coerceIn(-.45f, .35f))
                    }
                }
            }
            .pointerInput(touchable, onTapCar) {
                if (!touchable) {
                    if (onTapCar != null) detectTapGestures { if (kotlin.math.hypot(yaw.value, pitch.value) <= .01f) onTapCar() }
                    return@pointerInput
                }
                detectTapGestures { o ->
                    if (kotlin.math.hypot(yaw.value, pitch.value) > .01f) return@detectTapGestures
                    val s = this.size.width / OceanOutline.W
                    glassAt(Offset(o.x / s, o.y / s))?.let(::tap)
                }
            },
        animate = animate,
        underlay = { sc -> for (g in Glass.entries) drawGlass(SHAPES.getValue(g), pos.getValue(g).value, flash.getValue(g).value, hint.value, sc) },
        overlay = overlay,
        flat = flat,
        above = if (flat < 1f) { sc -> draw3D(seg, buffers, yaw.value, pitch.value, 1f - flat, sc) } else null,
    )
}

private const val BANDS = 5
private val Spring3D = androidx.compose.animation.core.spring<Float>(dampingRatio = .45f, stiffness = 90f)

/** A getter, read in the draw phase: a change of look redraws the car in the new colours. */
private val STYLE get() = mapOf(
    Ocean3D.Kind.INK to Triple(NovaColors.Ink, 1.5f, 1f),
    Ocean3D.Kind.GLASS to Triple(NovaColors.Muted, 1.2f, .9f),
    Ocean3D.Kind.BAR to Triple(NovaColors.Cyan, 2.6f, 1f),
    Ocean3D.Kind.WHEEL to Triple(NovaColors.Ink, 1.1f, .85f),
)

/** The car's 3D edges, turned; five depth bands so the far side is faint and the near side bright. */
private fun DrawScope.draw3D(
    seg: Map<Ocean3D.Kind, FloatArray>, buffers: Map<Ocean3D.Kind, Array<FloatArray>>, yaw: Float, pitch: Float, strength: Float, sc: Float,
) {
    val pr = Ocean3D.Projector(yaw, pitch)
    val a = FloatArray(3); val b = FloatArray(3)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE; strokeCap = android.graphics.Paint.Cap.ROUND }
    val canvas = drawContext.canvas.nativeCanvas
    for ((kind, arr) in seg) {
        val bands = buffers.getValue(kind)
        val n = IntArray(BANDS)
        var i = 0
        while (i < arr.size) {
            pr.project(arr[i], arr[i + 1], arr[i + 2], a, 0)
            pr.project(arr[i + 3], arr[i + 4], arr[i + 5], b, 0)
            val t = (((a[2] + b[2]) / 2 + 1.25f) / 2.5f).coerceIn(0f, .999f)
            val band = (t * BANDS).toInt()
            val buf = bands[band]; val k = n[band]
            buf[k] = a[0]; buf[k + 1] = a[1]; buf[k + 2] = b[0]; buf[k + 3] = b[1]
            n[band] = k + 4
            i += 6
        }
        val (color, widthDp, opacity) = STYLE.getValue(kind)
        for (band in 0 until BANDS) {
            if (n[band] == 0) continue
            val alpha = strength * opacity * (.14f + .86f * Math.pow(band / (BANDS - 1.0), 1.6).toFloat())
            if (kind == Ocean3D.Kind.BAR) {   // the light bar glows
                paint.color = color.copy(alpha = alpha * .3f).toArgb(); paint.strokeWidth = widthDp * 4f * density / sc
                canvas.drawLines(bands[band], 0, n[band], paint)
            }
            paint.color = color.copy(alpha = alpha).toArgb(); paint.strokeWidth = widthDp * density / sc
            canvas.drawLines(bands[band], 0, n[band], paint)
        }
    }
}

private fun DrawScope.drawGlass(shape: Shape, open: Float, flash: Float, hint: Float, sc: Float) {
    val b = shape.bounds
    val top = b.top + (b.height + 4f) * open          // the glass's top edge moves down as it opens
    clipPath(shape.path) {
        if (open < 1f) {
            drawRect(
                Brush.verticalGradient(listOf(NovaColors.Cyan.copy(alpha = .34f), NovaColors.Cyan.copy(alpha = .10f)), startY = top, endY = b.bottom),
                topLeft = Offset(b.left, top), size = androidx.compose.ui.geometry.Size(b.width, b.bottom - top),
            )
            // a soft reflection streak across the glass
            drawLine(Color.White.copy(alpha = .10f * (1 - open)), Offset(b.left + b.width * .2f, b.bottom), Offset(b.left + b.width * .55f, top),
                strokeWidth = 14f, cap = StrokeCap.Round)
        }
        if (open in .01f..0.99f) {
            // the glowing top edge while it moves
            drawLine(NovaColors.Cyan.copy(alpha = .35f), Offset(b.left, top), Offset(b.right, top), strokeWidth = 10f / sc * 0.5f + 6f)
            drawLine(Color.White, Offset(b.left, top), Offset(b.right, top), strokeWidth = 2.2f)
        }
        if (open >= .99f) drawRect(NovaColors.Cyan.copy(alpha = .035f), topLeft = b.topLeft, size = b.size)  // open: just a hint of the frame
    }
    // tap flash: the outline lights up
    if (flash > 0f) {
        drawPath(shape.path, NovaColors.Cyan.copy(alpha = .3f * flash), style = Stroke(14f))
        drawPath(shape.path, NovaColors.Cyan.copy(alpha = flash), style = Stroke(3f))
    }
    // "you can tap me": a slow pulse in the middle of the window
    if (hint > 0f && flash == 0f) {
        val c = shape.centre
        drawCircle(NovaColors.Cyan.copy(alpha = .28f * (1 - hint)), radius = 6f + 22f * hint, center = c)
        drawCircle(NovaColors.Cyan.copy(alpha = .7f), radius = 4f, center = c)
    }
}
