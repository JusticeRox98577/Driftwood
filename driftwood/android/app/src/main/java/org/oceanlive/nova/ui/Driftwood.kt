package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Driftwood's brand pieces (docs/brand-driftwood.md): the colours, the beach scene and the logo, all drawn in code.
 */

/** The brand colours (docs/brand-driftwood.md, Colours). */
val DEEP_SEA = Color(0xFF0B4F6C)
val LAGOON = Color(0xFF2C8FA6)
val SEA_FOAM = Color(0xFF7FD6CB)
val SUNSHINE = Color(0xFFFFC861)
val CORAL = Color(0xFFFF7A59)
val SAND = Color(0xFFF3DCB0)
val SHELL = Color(0xFFFBF4E6)
val INK = Color(0xFF0E2A36)

/**
 * A smooth wave from [x0] to [x1] around [y]: [waves] crests [amp] px high, drawn as cubic curves (never zigzags),
 * shifted by [phase] (0..1 of a crest).
 */
fun smoothWave(x0: Float, x1: Float, y: Float, amp: Float, waves: Float, phase: Float = 0f): Path {
    val p = Path()
    val halves = kotlin.math.ceil(waves * 2).toInt().coerceAtLeast(1)
    val step = (x1 - x0) / (waves * 2)
    // start half a crest early by [phase], so the shift doesn't leave a gap at the left edge
    var x = x0 - step * 2 * phase
    var up = true
    p.moveTo(x, y)
    for (i in 0..halves + 1) {
        val nx = x + step
        val cy = if (up) y - amp * 1.33f else y + amp * 1.33f
        p.cubicTo(x + step * .35f, cy, nx - step * .35f, cy, nx, y)
        x = nx; up = !up
    }
    return p
}

/** The beach scene's colours: the brand's by day; at night the sky goes to the deep sea and the sun becomes a pale moon. */
private class SceneColours(val night: Boolean) {
    val sky = if (night) listOf(Color(0xFF0A3347), Color(0xFF145068), Color(0xFF3B6D78))
              else listOf(Color(0xFF8FD6EE), Color(0xFFDFF3F8), Color(0xFFF8E3BD))
    val sun = if (night) Color(0xFFF3EBD8) else SUNSHINE
    val waves = if (night) listOf(Color(0xFF2C7F94), Color(0xFF1D6178), Color(0xFF0A3B52))
                else listOf(Color(0xFF5CB8C9), LAGOON, DEEP_SEA)
    val sand = if (night) Color(0xFF8C7B5C) else SAND
    val sandEdge = if (night) Color(0xFF7A6A4E) else Color(0xFFEAD0A0)
}

/**
 * The beach scene (docs/brand-driftwood.md, Shapes and scenery) in the [size]: a sky gradient, a sun with a 25 % halo high
 * on the right, three smooth wave bands and a sand strip along the bottom. Text never goes straight on it: see [GreetingCard].
 */
fun DrawScope.drawBeachScene(night: Boolean) = BeachShapes(size, night).draw(this)

/**
 * The beach scene's colours, gradient and wave paths for one size, made once: [beachScene] keeps them in a
 * drawWithCache, so a redraw (the card's clock, its texts) doesn't make new paths and tessellate them again.
 */
private class BeachShapes(size: Size, night: Boolean) {
    private val c = SceneColours(night)
    private val w = size.width
    private val h = size.height
    private val sky = Brush.verticalGradient(0f to c.sky[0], .6f to c.sky[1], 1f to c.sky[2])
    private val r = minOf(w, h) * .11f
    private val sun = Offset(w * .8f, h * .24f)
    private val halo = c.sun.copy(alpha = .25f)
    // three wave bands, each filled down to the bottom, then the sand over the last one
    private val bands = listOf(.64f to .045f, .73f to .04f, .82f to .03f).mapIndexed { i, (top, amp) ->
        smoothWave(0f, w, h * top, h * amp, 1.6f + .4f * i, .15f * i).apply { lineTo(w * 2, h); lineTo(-w, h); close() }
    }
    private val sand = smoothWave(0f, w, h * .91f, h * .018f, 1.2f, .3f).apply { lineTo(w * 2, h); lineTo(-w, h); close() }

    fun draw(d: DrawScope) = with(d) {
        drawRect(sky)
        drawCircle(halo, radius = r * 1.6f, center = sun)
        drawCircle(c.sun, radius = r, center = sun)
        bands.forEachIndexed { i, p -> drawPath(p, c.waves[i]) }
        drawPath(sand, c.sand)
        drawRect(c.sandEdge, topLeft = Offset(0f, h * .975f), size = Size(w, h * .025f + 1f))
    }
}

/** The beach scene as a background, its shapes made once per size (and day or night). */
fun Modifier.beachScene(night: Boolean): Modifier = drawWithCache {
    val shapes = BeachShapes(size, night)
    onDrawBehind { shapes.draw(this) }
}

/** The beach scene as a picture of its own (drawn once per size), for a card's background. */
@Composable
fun BeachScene(modifier: Modifier = Modifier, night: Boolean = !LocalNovaLook.current.palette.light) {
    androidx.compose.foundation.layout.Spacer(modifier.beachScene(night))
}

/**
 * Home's greeting card on Driftwood: the beach scene in a rounded card, with the [content] (the greeting, the clock) on
 * a 92 % Shell panel by day (the night card at night) so it reads at a glance whatever the scene behind it. The waves
 * show along the card's bottom edge, under the panel.
 */
@Composable
fun GreetingCard(modifier: Modifier = Modifier, waves: Dp = 44.dp, content: @Composable ColumnScope.() -> Unit) {
    // the scene by the colours actually on screen (Driftwood's night palette is the dark one)
    val night = !LocalNovaLook.current.palette.light
    val shape = rounded(28.dp)
    Box(modifier.clip(shape).beachScene(night)
        .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = waves)) {
        Column(Modifier.background(NovaColors.GlassDark, rounded(20.dp)).padding(horizontal = 18.dp, vertical = 12.dp), content = content)
    }
}

/** "Good morning" / "Good afternoon" / "Good evening" for the hour of the day (0..23). Pure. */
fun greeting(hour: Int): String = when (hour) {
    in 5..11 -> "Good morning"
    in 12..17 -> "Good afternoon"
    else -> "Good evening"
}

/**
 * The Driftwood logo (docs/brand-driftwood.md, Logo): a Deep sea disc, a Sunshine sun at the upper right, a Sea foam wave
 * and a Shell wave below it. Drawn from the brand's 96 x 96 SVG.
 */
@Composable
fun DriftwoodMark(size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) { drawDriftwoodMark() }
}

/** The logo filling this draw scope (square). */
fun DrawScope.drawDriftwoodMark() {
    val s = size.minDimension / 96f
    scale(s, s, pivot = Offset.Zero) {
        drawCircle(DEEP_SEA, radius = 46f, center = Offset(48f, 48f))
        drawCircle(SUNSHINE, radius = 12f, center = Offset(62f, 34f))
        drawPath(MARK_FOAM, SEA_FOAM, style = Stroke(7f, cap = StrokeCap.Round))
        drawPath(MARK_SHELL, SHELL, style = Stroke(6f, cap = StrokeCap.Round))
    }
}

// "M10 58 C 22 50, 34 66, 48 58 S 74 50, 86 58" and "M16 72 C 28 65, 40 79, 52 72 S 72 65, 82 72" (S reflects the last control point)
// built on first use: a Path needs the graphics library, which plain JVM unit tests (greeting, the colours) don't load
private val MARK_FOAM by lazy { Path().apply { moveTo(10f, 58f); cubicTo(22f, 50f, 34f, 66f, 48f, 58f); cubicTo(62f, 50f, 74f, 50f, 86f, 58f) } }
private val MARK_SHELL by lazy { Path().apply { moveTo(16f, 72f); cubicTo(28f, 65f, 40f, 79f, 52f, 72f); cubicTo(64f, 65f, 72f, 65f, 82f, 72f) } }

/** For tests: the greeting panel's fill over the scene by day (92 % Shell), whose contrast with Ink ThemeTest checks. */
internal val GREETING_PANEL_DAY = Color(0xEBFBF4E6)
