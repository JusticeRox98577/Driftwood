package org.oceanlive.nova.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import kotlin.math.PI
import kotlin.math.sin

/*
 * The fun looks' backgrounds (Synthwave, Terminal, Arcade, Night Sky, Blossom, Carbon, Deep Sea). All original
 * artwork drawn in code, no images. Each is two parts:
 *  - [drawFunStill]: the still picture (sky, sun, rays, texture). Drawn once into its own layer; may allocate.
 *  - [drawMoving]: what moves (grid, stars, petals, bubbles), at loop phase t (0..1, seamless at the wrap). With
 *    Motion effects on it is redrawn every frame, so it only issues plain rects, lines, circles and ovals in solid
 *    colours: no Paths, Brushes or lists per frame. With Motion off it is drawn once, at rest, with the still part.
 */

private const val TAU = (2 * PI).toFloat()

/** A fixed pseudo-random number in 0..1 for (i, salt): the same stars, petals and bubbles every time. */
internal fun rnd(i: Int, salt: Int = 0): Float {
    var x = i * 374761393 + salt * 668265263
    x = (x xor (x ushr 13)) * 1274126177
    x = x xor (x ushr 16)
    return (x and 0xFFFFFF) / 16777215f
}

private fun frac(x: Float) = x - kotlin.math.floor(x)

/** The neon floor's horizon, as a share of the height. */
private const val HORIZON = .64f

/** Synthwave's sky just above the horizon: the deep colour this far toward the accent. */
private const val SKY_MIX = .14f
/** The horizon's pink haze, at its brightest. */
private const val HORIZON_HAZE = .16f
/**
 * Synthwave's sun: a dusky disc, deep ember at the top to deep magenta at the bottom, with a thin neon rim. Dark
 * on purpose: bare text (the driver display's speed, Home's battery ring, the first-start tour) crosses it.
 */
internal val SUN_TOP = Color(0xFF641400)
private val SUN_BOTTOM = Color(0xFF5C0054)
/** Blossom's sky at the bottom: the panel colour this far toward the accent. */
private const val BLOSSOM_LOW = .1f
/** Blossom's petals and Deep Sea's bubble highlights: faint, so text over them stays legible. */
private const val PETAL = .12f
private const val BUBBLE = .05f
private const val BUBBLE_SHINE = .06f
/** Deep Sea's lit surface, at the top of the screen: the deep colour this far toward a sunlit teal. */
private val SURFACE = Color(0xFF0B4A5A)
private const val SURFACE_MIX = .3f

internal fun DrawScope.drawFunStill(look: NovaLook, unit: Float) {
    val p = look.palette
    val w = size.width; val h = size.height
    when (look.background) {
        BackgroundStyle.NEON_GRID -> {
            val hy = h * HORIZON
            val skyLow = lerp(p.deep, p.accent, SKY_MIX)
            drawRect(Brush.verticalGradient(listOf(p.deep, skyLow), endY = hy), size = Size(w, hy))
            // a few still stars high in the sky
            for (i in 0 until 46) {
                val y = rnd(i, 2) * hy * .6f
                drawRect(p.ink.copy(alpha = .15f + .35f * rnd(i, 3)), Offset(rnd(i, 1) * w, y), Size(1.5f * unit, 1.5f * unit))
            }
            // the sun: a faint glow, a dusky ember-to-magenta disc with a neon rim, and slices of sky across its lower half
            val r = h * .2f
            val c = Offset(w * .5f, hy - r * .3f)
            drawCircle(Brush.radialGradient(listOf(p.glowA, Color.Transparent), center = c, radius = r * 2.1f), radius = r * 2.1f, center = c)
            drawCircle(Brush.verticalGradient(listOf(SUN_TOP, SUN_BOTTOM), startY = c.y - r, endY = c.y + r * .6f), radius = r, center = c)
            drawCircle(p.accent.copy(alpha = .55f), radius = r, center = c, style = androidx.compose.ui.graphics.drawscope.Stroke(maxOf(1f, 1.5f * unit)))
            for (k in 0 until 6) {
                val y = c.y + r * (.02f + k * .16f)
                val band = r * .03f * (k + 1)
                drawRect(lerp(p.deep, skyLow, (y / hy).coerceIn(0f, 1f)), Offset(c.x - r, y), Size(2 * r, band))
            }
            // the floor and the horizon's neon line
            drawRect(Brush.verticalGradient(listOf(lerp(p.deep, p.line, .06f), p.deep), startY = hy, endY = h), Offset(0f, hy), Size(w, h - hy))
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, p.accent.copy(alpha = HORIZON_HAZE), Color.Transparent),
                startY = hy - 10 * unit, endY = hy + 10 * unit), Offset(0f, hy - 10 * unit), Size(w, 20 * unit))
            drawLine(p.accent.copy(alpha = .9f), Offset(0f, hy), Offset(w, hy), maxOf(1f, 1.5f * unit))
            // the floor's lines running away to the vanishing point (the ones across it roll, in drawMoving)
            val cx = w / 2
            for (i in -14..14) {
                drawLine(p.line.copy(alpha = .38f), Offset(cx + i * w * .022f, hy), Offset(cx + i * w * .1f, h), maxOf(1f, 1.2f * unit))
            }
        }
        BackgroundStyle.SCANLINES -> {
            drawRect(p.deep)
            drawCircle(Brush.radialGradient(listOf(p.glowA, Color.Transparent), center = Offset(w * .5f, h * .45f), radius = w * .6f),
                radius = w * .6f, center = Offset(w * .5f, h * .45f))
            // scanlines every 3 dp, and the tube's dark corners
            val step = 3 * unit
            var y = 0f
            val scan = p.line.copy(alpha = .05f)
            while (y < h) { drawLine(scan, Offset(0f, y), Offset(w, y), maxOf(1f, unit)); y += step }
            val reach = maxOf(w, h) * .72f
            drawRect(Brush.radialGradient(0f to Color.Transparent, .6f to Color.Transparent, 1f to Color.Black.copy(alpha = .75f),
                center = Offset(w / 2, h / 2), radius = reach))
        }
        BackgroundStyle.PIXEL_STARS -> {
            drawRect(Brush.verticalGradient(listOf(p.deep, p.navy)))
            // blocky hills along the bottom, two rows, stepped like pixels
            val col = 12 * unit
            var x = 0f; var i = 0
            while (x < w) {
                val far = (h * (.1f + .05f * sin(i * .35f) + .03f * sin(i * .9f + 1f)) / col).toInt() * col
                drawRect(p.panel.copy(alpha = .55f), Offset(x, h - far), Size(col, far))
                val near = (h * (.05f + .03f * sin(i * .5f + 2f) + .02f * sin(i * 1.3f)) / col).toInt() * col
                drawRect(p.navy, Offset(x, h - near), Size(col, near))
                x += col; i++
            }
        }
        BackgroundStyle.GALAXY -> drawGalaxyStill(look, unit)
        BackgroundStyle.STARFIELD -> {
            drawRect(p.deep)
            // a faint nebula wash: three wide, soft clouds
            fun cloud(cx: Float, cy: Float, r: Float, c: Color) =
                drawCircle(Brush.radialGradient(listOf(c, Color.Transparent), center = Offset(cx, cy), radius = r), radius = r, center = Offset(cx, cy))
            cloud(w * .72f, h * .28f, w * .42f, p.glowA)
            cloud(w * .22f, h * .78f, w * .36f, p.glowB)
            cloud(w * .5f, h * .5f, w * .25f, p.glowA.copy(alpha = p.glowA.alpha * .5f))
        }
        BackgroundStyle.BLOSSOM -> {
            drawRect(Brush.verticalGradient(0f to p.deep, .55f to lerp(p.deep, p.panel, .7f), 1f to lerp(p.panel, p.accent, BLOSSOM_LOW)))
            drawCircle(Brush.radialGradient(listOf(p.glowA, Color.Transparent), center = Offset(w * .78f, h * .95f), radius = w * .45f),
                radius = w * .45f, center = Offset(w * .78f, h * .95f))
            drawCircle(Brush.radialGradient(listOf(p.glowB, Color.Transparent), center = Offset(w * .1f, h * .1f), radius = w * .3f),
                radius = w * .3f, center = Offset(w * .1f, h * .1f))
            // soft distant hills
            for ((base, c) in listOf(.86f to p.navy.copy(alpha = .55f), .92f to p.deep.copy(alpha = .6f))) {
                val path = Path()
                path.moveTo(0f, h)
                val n = 40
                for (k in 0..n) {
                    val x = w * k / n
                    path.lineTo(x, h * base + h * .03f * sin(k * .45f + base * 9) + h * .015f * sin(k * 1.1f))
                }
                path.lineTo(w, h); path.close()
                drawPath(path, c)
            }
        }
        BackgroundStyle.CARBON -> {
            drawRect(p.deep)
            drawRect(carbonWeave(maxOf(2, (4 * unit).toInt())))
            drawCircle(Brush.radialGradient(listOf(p.glowA, Color.Transparent), center = Offset(0f, h), radius = w * .5f),
                radius = w * .5f, center = Offset(0f, h))
            drawRect(Brush.radialGradient(0f to Color.Transparent, .55f to Color.Transparent, 1f to Color.Black.copy(alpha = .55f),
                center = Offset(w / 2, h / 2), radius = maxOf(w, h) * .75f))
        }
        BackgroundStyle.DEEP_SEA -> {
            drawRect(Brush.verticalGradient(0f to lerp(p.deep, SURFACE, SURFACE_MIX), .55f to p.navy, 1f to p.deep))
            drawCircle(Brush.radialGradient(listOf(p.glowB, Color.Transparent), center = Offset(w * .45f, -h * .1f), radius = w * .5f),
                radius = w * .5f, center = Offset(w * .45f, -h * .1f))
            // soft rays of light from the surface, widening and fading as they go down
            for (k in 0 until 6) {
                val x = w * (.12f + k * .15f + .05f * rnd(k, 9))
                val top = w * (.012f + .01f * rnd(k, 10))
                val bottom = top * (6f + 4f * rnd(k, 11))
                val slant = w * .08f
                val path = Path().apply {
                    moveTo(x - top, 0f); lineTo(x + top, 0f)
                    lineTo(x + slant + bottom, h * .85f); lineTo(x + slant - bottom, h * .85f); close()
                }
                drawPath(path, Brush.verticalGradient(listOf(p.line.copy(alpha = .05f + .03f * rnd(k, 12)), Color.Transparent), endY = h * .85f))
            }
            drawCircle(Brush.radialGradient(listOf(p.glowA, Color.Transparent), center = Offset(w * .8f, h * .9f), radius = w * .3f),
                radius = w * .3f, center = Offset(w * .8f, h * .9f))
            // still specks of bioluminescent plankton
            for (i in 0 until 40) {
                drawCircle(p.accent.copy(alpha = .12f + .25f * rnd(i, 14)), radius = (1f + rnd(i, 15)) * unit,
                    center = Offset(rnd(i, 16) * w, (.35f + .65f * rnd(i, 17)) * h))
            }
        }
        else -> Unit
    }
}

/**
 * The moving part at phase [t] (0..1; seamless when it wraps). [live]: animating (Motion effects on); when false it
 * is the still frame drawn once, with fewer petals and bubbles and no passing sheen or band.
 */
fun DrawScope.drawMoving(look: NovaLook, t: Float, unit: Float, live: Boolean) {
    val p = look.palette
    val w = size.width; val h = size.height
    when (look.background) {
        BackgroundStyle.NEON_GRID -> {
            // lines across the floor, rolling toward the viewer: depth z, screen y = horizon + depth / z
            val hy = h * HORIZON
            val roll = frac(t * 3)
            for (i in 0 until 16) {
                val z = i + 1 - roll
                val y = hy + (h - hy) / z
                if (y > h + 2) continue
                val near = ((y - hy) / (h - hy)).coerceIn(0f, 1f)
                drawLine(p.accent.copy(alpha = .15f + .5f * near), Offset(0f, y), Offset(w, y), maxOf(1f, (.8f + 1.4f * near) * unit))
            }
        }
        BackgroundStyle.SCANLINES -> if (live) {
            // a faint brighter band rolling down the tube, as on an old monitor
            val band = h * .12f
            val y0 = t * (h + band * 2) - band * 2
            for (k in 0 until 6) {
                val a = .012f * (if (k < 3) k + 1 else 6 - k)
                drawRect(p.line.copy(alpha = a), Offset(0f, y0 + k * band / 3), Size(w, band / 3))
            }
        }
        BackgroundStyle.PIXEL_STARS -> {
            val px = 2 * unit
            for (i in 0 until 90) {
                val x = (rnd(i, 1) * w / px).toInt() * px
                val y = (rnd(i, 2) * h * .82f / px).toInt() * px
                val s = px * (1 + (rnd(i, 3) * 2.2f).toInt())
                val tw = if (live) .5f + .5f * sin(TAU * (t * (1 + (rnd(i, 4) * 2).toInt()) + rnd(i, 5))) else rnd(i, 5)
                val c = when (i % 9) { 0 -> p.accent; 4 -> Color(0xFFFF6FC0); else -> Color.White }
                drawRect(c.copy(alpha = .25f + .7f * tw), Offset(x, y), Size(s, s))
            }
            // a few big plus-shaped stars
            for (i in 0 until 5) {
                val x = (rnd(i, 21) * w / px).toInt() * px
                val y = (rnd(i, 22) * h * .6f / px).toInt() * px
                val tw = if (live) .5f + .5f * sin(TAU * (t + rnd(i, 23))) else .8f
                val c = Color.White.copy(alpha = .35f + .6f * tw)
                drawRect(c, Offset(x, y), Size(px, px))
                drawRect(c.copy(alpha = c.alpha * .6f), Offset(x - px, y), Size(px, px))
                drawRect(c.copy(alpha = c.alpha * .6f), Offset(x + px, y), Size(px, px))
                drawRect(c.copy(alpha = c.alpha * .6f), Offset(x, y - px), Size(px, px))
                drawRect(c.copy(alpha = c.alpha * .6f), Offset(x, y + px), Size(px, px))
            }
        }
        BackgroundStyle.GALAXY -> drawGalaxyMoving(look, t, unit)
        BackgroundStyle.STARFIELD -> {
            // three layers: far ones small and slow, near ones bigger and faster (parallax), drifting left
            for (layer in 0..2) {
                val count = STAR_COUNTS[layer]
                val speed = (1 shl layer).toFloat()
                val r = (.7f + .6f * layer) * unit
                val a = .3f + .28f * layer
                for (i in 0 until count) {
                    val x = frac(rnd(i, 30 + layer) - t * speed) * w
                    val y = rnd(i, 40 + layer) * h
                    val c = if (i % 7 == 0) p.accent else p.line
                    drawCircle(c.copy(alpha = a * (.6f + .4f * rnd(i, 50 + layer))), radius = r, center = Offset(x, y))
                }
            }
        }
        BackgroundStyle.BLOSSOM -> {
            val n = if (live) 22 else 7
            for (i in 0 until n) {
                val fall = 1 + (rnd(i, 60) * 2).toInt()          // whole loops per period: seamless
                val y = frac(rnd(i, 61) + t * fall) * (h + 40 * unit) - 20 * unit
                val x = rnd(i, 62) * w + 30 * unit * sin(TAU * (t * fall * 3 + rnd(i, 63)))
                val turn = 360f * (t * fall * 2 + rnd(i, 64)) * (if (i % 2 == 0) 1 else -1)
                val s = (.8f + .6f * rnd(i, 65)) * unit
                val c = if (i % 3 == 0) p.accent else p.line
                rotate(turn, Offset(x, y)) {
                    drawOval(c.copy(alpha = PETAL), Offset(x - 6 * s, y - 3.5f * s), Size(12 * s, 7 * s))
                }
            }
        }
        BackgroundStyle.CARBON -> if (live) {
            // a sheen sliding across the weave, like light over a car's bodywork
            val x = (t * 1.6f - .3f) * w
            for (k in 0 until 5) {
                val a = .012f * (if (k < 3) k + 1 else 5 - k)
                val dx = (k - 2) * 40 * unit
                drawLine(Color.White.copy(alpha = a), Offset(x + dx, -10f), Offset(x + dx - h * .5f, h + 10f), 40 * unit)
            }
        }
        BackgroundStyle.DEEP_SEA -> {
            val n = if (live) 26 else 8
            for (i in 0 until n) {
                val rise = 1 + (rnd(i, 70) * 3).toInt()
                val y = h + 20 * unit - frac(rnd(i, 71) + t * rise) * (h + 40 * unit)
                val x = rnd(i, 72) * w + 6 * unit * sin(TAU * (t * rise * 4 + rnd(i, 73)))
                val r = (2f + 5f * rnd(i, 74)) * unit
                drawCircle(p.line.copy(alpha = BUBBLE), radius = r, center = Offset(x, y))
                drawCircle(p.line.copy(alpha = BUBBLE), radius = r * .75f, center = Offset(x, y), alpha = .5f)
                drawCircle(Color.White.copy(alpha = BUBBLE_SHINE), radius = r * .28f, center = Offset(x - r * .35f, y - r * .35f))
            }
        }
        else -> Unit
    }
}

/** How many stars in each of Night Sky's layers, far to near. */
private val STAR_COUNTS = intArrayOf(80, 40, 16)

/** The weave's lightest strand: dark enough that the red accent reads on it as bare text. */
private val WEAVE_LIGHT = Color(0xFF1E1E21)

/** Carbon-fibre weave: a small twill tile drawn in code once per size (two sizes at most: screen and miniature). */
private val weaves = HashMap<Int, ShaderBrush>()

private fun carbonWeave(cell: Int): ShaderBrush = weaves.getOrPut(cell) {
    val n = cell * 2
    val bmp = ImageBitmap(n, n)
    val canvas = androidx.compose.ui.graphics.Canvas(bmp)
    val paint = androidx.compose.ui.graphics.Paint()
    for (i in 0..1) for (j in 0..1) {
        val x = (i * cell).toFloat(); val y = (j * cell).toFloat(); val c = cell.toFloat()
        // alternate cells: strands running across (light at the top) and along (light at the left)
        paint.shader = if ((i + j) % 2 == 0)
            androidx.compose.ui.graphics.LinearGradientShader(Offset(x, y), Offset(x, y + c), listOf(WEAVE_LIGHT, Color(0xFF0F0F11)))
        else
            androidx.compose.ui.graphics.LinearGradientShader(Offset(x, y), Offset(x + c, y), listOf(Color(0xFF19191C), Color(0xFF0C0C0E)))
        canvas.drawRect(x, y, x + c, y + c, paint)
    }
    ShaderBrush(ImageShader(bmp, TileMode.Repeated, TileMode.Repeated))
}

/**
 * For ThemeTest: the brightest colours a fun look's backdrop shows. [bare]: where text sits straight on the backdrop
 * (all but the bottom fifth, where the hills, the dock and the cards are). [anywhere]: under cards too. [moving]: the
 * brightest moving element (petal, bubble, sheen) laid over a colour, or null when what moves is only thin lines or
 * specks a few pixels wide.
 */
internal class BackdropLights(val bare: List<Pair<String, Color>>, val anywhere: List<Pair<String, Color>>, val moving: ((Color) -> Color)?)

internal fun backdropLights(look: NovaLook): BackdropLights {
    val p = look.palette
    val glowDeep = p.glowA.over(p.deep)
    return when (look.background) {
        BackgroundStyle.NEON_GRID -> {
            val skyLow = lerp(p.deep, p.accent, SKY_MIX)
            val bare = listOf("the sky by the sun" to p.glowA.over(skyLow), "the sun" to SUN_TOP,
                "the horizon haze" to p.accent.copy(alpha = HORIZON_HAZE).over(skyLow))
            BackdropLights(bare, bare, null)
        }
        BackgroundStyle.SCANLINES -> listOf("the glow" to glowDeep).let { BackdropLights(it, it) { c -> p.line.copy(alpha = .036f).over(c) } }
        BackgroundStyle.PIXEL_STARS -> listOf("the sky" to p.navy, "the far hills" to p.panel.copy(alpha = .55f).over(p.navy)).let { BackdropLights(it, it, null) }
        BackgroundStyle.GALAXY -> galaxyLights(look).let { BackdropLights(it, it, null) }
        BackgroundStyle.STARFIELD -> listOf("the nebula" to glowDeep, "the second nebula" to p.glowB.over(p.deep)).let { BackdropLights(it, it, null) }
        BackgroundStyle.BLOSSOM -> {
            val mid = lerp(p.deep, p.panel, .7f); val low = lerp(p.panel, p.accent, BLOSSOM_LOW)
            val bare = listOf("the top glow" to p.glowB.over(p.deep),
                "the sky at four fifths" to p.glowA.copy(alpha = p.glowA.alpha * .81f).over(lerp(mid, low, .56f)))
            BackdropLights(bare, bare + ("the sky at the bottom" to p.glowA.over(low))) { c -> p.line.copy(alpha = PETAL).over(c) }
        }
        BackgroundStyle.CARBON -> listOf("the weave" to p.glowA.over(WEAVE_LIGHT)).let { BackdropLights(it, it) { c -> Color.White.copy(alpha = .036f).over(c) } }
        BackgroundStyle.DEEP_SEA -> {
            val top = p.line.copy(alpha = .08f).over(p.glowB.over(lerp(p.deep, SURFACE, SURFACE_MIX)))
            val all = listOf("the surface, in a ray" to top, "the deep glow" to glowDeep)
            BackdropLights(all, all) { c -> Color.White.copy(alpha = BUBBLE_SHINE).over(p.line.copy(alpha = BUBBLE * .5f).over(p.line.copy(alpha = BUBBLE).over(c))) }
        }
        else -> listOf("the glow" to glowDeep).let { BackdropLights(it, it, null) }
    }
}
