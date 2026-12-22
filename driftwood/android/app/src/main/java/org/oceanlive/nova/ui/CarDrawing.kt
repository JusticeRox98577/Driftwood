package org.oceanlive.nova.ui

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import org.oceanlive.nova.R

/**
 * The Ocean in side view, drawn as lines: the same drawing as oceanlive.org (from "Fisker Ocean (low-poly)"
 * by LagzDesign, CC BY 4.0, changed: projected to lines; credited in Settings). res/raw/ocean_outline.txt
 * holds it in a 1526 x 560 frame: "P opacity d" for paths, "C opacity cx cy r" for the wheel circles.
 */
object OceanOutline {
    const val W = 1526f
    const val H = 560f
    /** Wheel centres and radius in the drawing's frame (rear, front: the car faces right). */
    val rearWheel = Offset(345.9f, 395f)
    val frontWheel = Offset(1120.7f, 395f)
    const val WHEEL_R = 107.9f

    class Part(val path: Path, val alpha: Float)

    @Volatile private var cache: List<Part>? = null

    fun parts(context: Context): List<Part> = cache ?: synchronized(this) {
        cache ?: context.resources.openRawResource(R.raw.ocean_outline).bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() }.map { line ->
                val f = line.split(' ', limit = 3)
                val alpha = f[1].toFloat()
                if (f[0] == "C") {
                    val (cx, cy, r) = f[2].split(' ').map { it.toFloat() }
                    Part(Path().apply { addOval(Rect(Offset(cx, cy), r)) }, alpha)
                } else Part(PathParser().parsePathString(f[2]).toPath(), alpha)
            }.toList()
        }.also { cache = it }
    }
}

private val DrawEase = CubicBezierEasing(.2f, .8f, .2f, 1f)

/**
 * The car, drawing itself in when it first appears (like the website), with a soft cyan glow under the
 * lines. [underlay] and [overlay] draw under and over the lines in the drawing's own 1526 x 560 frame
 * (window glass, rings around the wheels). [flat] fades the flat drawing and those two (1 = fully shown);
 * [above] draws after them at full strength (the 3D car while it's turned).
 */
@Composable
fun CarDrawing(
    modifier: Modifier = Modifier, animate: Boolean = true,
    underlay: (DrawScope.(scale: Float) -> Unit)? = null, overlay: (DrawScope.(scale: Float) -> Unit)? = null,
    flat: Float = 1f, above: (DrawScope.(scale: Float) -> Unit)? = null,
) {
    val context = LocalContext.current
    val parts = remember { OceanOutline.parts(context) }
    val motion = LocalMotion.current && animate
    val p = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(motion) { if (motion) p.animateTo(1f, tween(3200, delayMillis = 200, easing = DrawEase)) }

    // a layer each: a frame of the wheel rings or the glass hint redraws only that, not every path of the outline
    Box(modifier.aspectRatio(OceanOutline.W / OceanOutline.H)) {
        val alpha = flat.coerceIn(0f, 1f)
        if (underlay != null) CarLayer(alpha) { underlay(this, it) }
        CarLayer(alpha) { s ->
            val dash = 5200f
            val progress = p.value
            val effect = if (progress < 1f) PathEffect.dashPathEffect(floatArrayOf(dash, dash), dash * (1f - progress)) else null
            fun pass(color: Color, widthDp: Float, alpha: Float, dx: Float = 0f, dy: Float = 0f) = translate(dx, dy) {
                for (part in parts) drawPath(
                    part.path, color, alpha = alpha * part.alpha,
                    style = Stroke(widthDp * density / s, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = effect),
                )
            }
            pass(NovaColors.Cyan, 8f, .025f)               // wide soft glow
            pass(NovaColors.Cyan, 3.5f, .07f)
            pass(NovaColors.Ink, 1.6f, 1f)                 // the drawing
            pass(NovaColors.Cyan, 1f, .45f, 1.6f, -1.1f)   // the website's offset second line
        }
        if (overlay != null) CarLayer(alpha) { overlay(this, it) }
        if (above != null) CarLayer(1f) { above(this, it) }
    }
}

/** One part of the car in its own layer, drawn in the drawing's own frame ([draw]'s argument: its scale). */
@Composable
private fun BoxScope.CarLayer(alpha: Float, draw: DrawScope.(scale: Float) -> Unit) {
    if (alpha <= 0f) return
    Canvas(Modifier.matchParentSize().graphicsLayer { this.alpha = alpha }) {
        val s = size.width / OceanOutline.W
        scale(s, s, pivot = Offset.Zero) { draw(s) }
    }
}
