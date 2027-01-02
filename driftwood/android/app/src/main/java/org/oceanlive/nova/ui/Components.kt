package org.oceanlive.nova.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Whether the screens animate. Off in the screenshot tests, so they show everything at rest. */
val LocalMotion = staticCompositionLocalOf { true }

/** A fixed time for the home clock (the screenshot tests), or null for the real time. */
val LocalNow = staticCompositionLocalOf<java.util.Date?> { null }

/** Cards' corners: 30 dp on Ocean, scaled by the look. */
val GlassShape: Shape @Composable get() = rounded(30.dp)

/**
 * A card in the current look: frosted rounded glass on Ocean (a translucent navy fill, a hairline edge and a
 * faint top highlight), solid panels or outlines on others. [fill] is the card's own colour when it has one
 * (lit controls, overlays on pictures); the default lets the look choose.
 */
// The rounded fill and outline are drawn in the card's shape directly, without clipping what's inside: clipping
// to rounded corners is among the costliest things for the ICC's graphics (measured: most frames were slow at
// "issuing draw commands"). Contents that need rounded corners (album art, the map) clip themselves.
@Composable
fun Modifier.glass(shape: Shape = GlassShape, fill: Color = NovaColors.Glass): Modifier = glass(LocalNovaLook.current, shape, fill)

/** A card drawn in [look] (also for the miniature looks in Settings). */
fun Modifier.glass(look: NovaLook, shape: Shape, fill: Color = look.palette.glass): Modifier {
    val p = look.palette
    val s = look.surfaces
    val own = fill != p.glass
    val halo = if (s.glow > 0f) this.drawBehind {
        val o = shape.createOutline(size, layoutDirection, this)
        drawOutline(o, p.accent.copy(alpha = s.glow), style = androidx.compose.ui.graphics.drawscope.Stroke(4.dp.toPx()))
    } else this
    return when (s.style) {
        SurfaceStyle.FROSTED -> halo
            .background(Brush.verticalGradient(listOf(fill.copy(alpha = (fill.alpha + .08f).coerceAtMost(1f)), fill)), shape)
            .edge(s.border, Brush.verticalGradient(listOf(p.edgeHi, p.edge)), shape)
        SurfaceStyle.SOLID -> halo
            .background(if (own) fill else p.glass, shape)
            .edge(s.border, androidx.compose.ui.graphics.SolidColor(p.edge), shape)
        SurfaceStyle.OUTLINED -> halo
            .background(if (own) fill else p.glass, shape)
            .edge(s.border, androidx.compose.ui.graphics.SolidColor(if (own) p.edge else p.edgeHi), shape)
    }
}

/**
 * A border in [shape]. Rounded shapes use Modifier.border (a cheap round-rect stroke). Pixel corners (Arcade) are
 * stroked as a path built once per size: Modifier.border would rasterise a generic outline into an offscreen bitmap
 * the size of the card, and allocate a new one on every frame a card grows (a Settings group opening).
 */
fun Modifier.edge(width: Dp, brush: Brush, shape: Shape): Modifier =
    if (width == 0.dp) this      // no line at all (Stock's cards): Compose would draw a border of 0 dp as a hairline
    else if (shape !is PixelShape) border(width, brush, shape)
    else drawWithCache {
        val w = width.toPx()
        val r = shape.corner.toPx().coerceAtMost(minOf(size.width, size.height) / 2)
        val path = shape.path(w / 2, w / 2, size.width - w / 2, size.height - w / 2, (r - w / 2).coerceAtLeast(0f))
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(w)
        onDrawWithContent { drawContent(); drawPath(path, brush, style = stroke) }
    }

/** [edge] in a plain colour. */
fun Modifier.edge(width: Dp, color: Color, shape: Shape): Modifier =
    if (shape !is PixelShape) border(width, color, shape) else edge(width, androidx.compose.ui.graphics.SolidColor(color), shape)

/**
 * A soft halo [grow] px beyond the box, in [shape] (a look's own corners: stepped on Arcade), for glows behind
 * controls. Built per draw from the outline; only for small controls that are drawn once.
 */
fun androidx.compose.ui.graphics.drawscope.DrawScope.halo(shape: Shape, color: Color, grow: Float) {
    val o = shape.createOutline(androidx.compose.ui.geometry.Size(size.width + 2 * grow, size.height + 2 * grow), layoutDirection, this)
    translate(-grow, -grow) { drawOutline(o, color) }
}

/**
 * An ordinary card's own faint fill: a 5 % ink veil on frosted looks (Ocean, Aurora); the look's card on solid and
 * outlined looks, so Settings groups and Climate tiles are drawn like every other card.
 */
val CardFill: Color @Composable get() =
    if (LocalNovaLook.current.surfaces.style == SurfaceStyle.FROSTED) NovaColors.haze(0x0D) else NovaColors.Glass

/** A lit card or row (pressed, selected, connected): the accent veil, over the look's card where cards are solid. */
val LitFill: Color @Composable get() = LocalNovaLook.current.let { look ->
    // The fun looks draw lit fills over their card, never straight over the backdrop (petals, bubbles, a bright sky).
    if (look.surfaces.style == SurfaceStyle.FROSTED && look.group != LookGroup.FUN) NovaColors.CyanSoft
    else NovaColors.CyanSoft.compositeOver(NovaColors.Glass)
}

/** A lit card's accent outline: the "on" state shows as a line too, not only as a change of fill colour. */
@Composable
fun Modifier.litEdge(on: Boolean, shape: Shape): Modifier = if (on) edge(2.dp, NovaColors.Cyan, shape) else this

@Composable
fun GlassCard(modifier: Modifier = Modifier, padding: Dp = 20.dp, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.glass().padding(padding), content = content)
}

/**
 * The fill of a small pill in a row that acts or is chosen ([on]: the one to press first, or the chosen one), and
 * [pillInk] its words: the accent and its faint tint; on Stock the car's own periwinkle bubble and its grey pill.
 */
internal fun pillFill(on: Boolean): Color = if (Stock.on) Stock.colours.let { if (on) it.on else it.secondary } else if (on) NovaColors.Fill else NovaColors.CyanSoft
internal fun pillInk(on: Boolean): Color = if (Stock.on) Stock.colours.let { if (on) it.onKey else it.onSecondary } else if (on) NovaColors.OnFill else NovaColors.Cyan

/** The small cyan eyebrow with a glowing dash, as on oceanlive.org; on Stock a plain white heading, as the car's own pages have. */
@Composable
fun Label(text: String, modifier: Modifier = Modifier, color: Color = NovaColors.Cyan) {
    if (Stock.on) {
        Text(text, modifier, color = Stock.colours.ink, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = stockHeading(StockType.Title))
        return
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.width(18.dp).height(2.dp).drawBehind {
            val g = 3.dp.toPx()
            drawRoundRect(color.copy(alpha = .25f), topLeft = androidx.compose.ui.geometry.Offset(-g, -g),
                size = androidx.compose.ui.geometry.Size(size.width + 2 * g, size.height + 2 * g), cornerRadius = androidx.compose.ui.geometry.CornerRadius(g * 2))
        }.background(color, CircleShape))
        Text(Lang.upper(Lang.t(text)), color = color, fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = NovaType.Caption, letterSpacing = 2.sp)
        if (LocalNovaLook.current.titleCursor) Cursor(color)
    }
}

/**
 * Terminal's block cursor after a title: blinks with Motion effects on, stays lit (and still) otherwise. Every
 * cursor on screen shares one blink, toggled twice a second; each cursor is a layer of its own and reads the blink
 * only when drawing, so a blink redraws the little blocks and nothing else (not the page, not the title).
 */
@Composable
private fun Cursor(color: Color) {
    val motion = LocalMotion.current
    if (motion) androidx.compose.runtime.DisposableEffect(Unit) { CursorBlink.attach(); onDispose { CursorBlink.detach() } }
    Box(Modifier.width(8.dp).height(13.dp).graphicsLayer().drawBehind {
        if (!motion || CursorBlink.lit.value) drawRect(color)
    })
}

/** The one blink all cursors share: a 530 ms toggle on the main thread while any cursor is on screen. */
private object CursorBlink {
    val lit = androidx.compose.runtime.mutableStateOf(true)
    private val handler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private var users = 0
    private val toggle = object : Runnable {
        override fun run() { lit.value = !lit.value; handler.postDelayed(this, 530) }
    }
    fun attach() { if (users++ == 0) { lit.value = true; handler.postDelayed(toggle, 530) } }
    fun detach() { if (--users == 0) { handler.removeCallbacks(toggle); lit.value = true } }
}

@Composable
fun SectionTitle(text: String) = Label(text, if (Stock.on) Modifier.padding(top = 34.dp, bottom = 10.dp) else Modifier.padding(top = 22.dp, bottom = 10.dp))

@Composable
fun Fact(label: String, value: String, color: Color = NovaColors.Ink, live: Boolean = false) {
    // on Stock in its reading size, in line with the words of its options
    val stock = Stock.on
    Row(Modifier.fillMaxWidth().padding(start = if (stock) 10.dp else 0.dp, top = 7.dp, bottom = 7.dp), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        // running text in the look's scale (Driftwood: the car's 18 sp body text)
        val size = if (stock) StockType.Body else NovaType.Body
        Text(label, color = NovaColors.Muted, fontFamily = Body, fontSize = size)
        // [live]: the value changes while it's on screen (LiveNumbers.kt)
        Text(liveNumbers(value, live = live), color = color, fontFamily = Body, fontSize = size,
            fontWeight = FontWeight.SemiBold)
    }
}

/** A status dot that glows in its own colour. */
@Composable
fun Dot(color: Color, size: Dp = 8.dp) {
    Box(Modifier.size(size).drawBehind { drawCircle(color.copy(alpha = .3f), radius = this.size.width * 1.1f) }.background(color, CircleShape))
}

/** A dot that sends out a slow ring, for "connected". */
@Composable
fun PingDot(color: Color = NovaColors.Cyan) {
    val motion = LocalMotion.current
    // The ring's phase is read only while drawing (it is in the top bar, always on screen): a frame of the ring
    // redraws this dot and nothing else, instead of recomposing the top bar 60 times a second.
    val t: androidx.compose.runtime.State<Float> = if (motion) {
        val tr = rememberInfiniteTransition(label = "ping")
        tr.animateFloat(0f, 1f, infiniteRepeatable(tween(2400, easing = LinearEasing)), label = "ping")
    } else STILL_RING
    Box(Modifier.size(10.dp).drawBehind {
        val p = (t.value / .8f).coerceAtMost(1f)
        drawCircle(color.copy(alpha = .6f * (1 - p)), radius = size.width / 2 + 12.dp.toPx() * p)
    }.background(color, CircleShape))
}

private val STILL_RING: androidx.compose.runtime.State<Float> = androidx.compose.runtime.mutableFloatStateOf(1f)

/** Pressing shrinks a control a little and springs it back. */
@Composable
fun Modifier.press(enabled: Boolean = true, role: Role = Role.Button, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val s = animateFloatAsState(if (pressed) .94f else 1f, spring(dampingRatio = .45f, stiffness = Spring.StiffnessMedium), label = "press")
    // The spring is read in the layer block (draw phase), not in composition: a press redraws this control only,
    // instead of recomposing the caller (a whole settings section) on every frame of the spring.
    return this.graphicsLayer { val v = s.value; scaleX = v; scaleY = v }
        .clickable(source, indication = null, enabled = enabled, role = role, onClick = onClick)
}

/** The height of a chip or toggle the driver taps: 56 dp on the car (Android's floor is 48 dp). */
val ChipHeight = 56.dp

/**
 * A chip the driver taps to choose or toggle something (Media's source and Karaoke): at least [ChipHeight] tall,
 * its words in the look's body size, lit in the accent when [on].
 */
@Composable
fun ChoiceChip(text: String, on: Boolean, modifier: Modifier = Modifier, role: Role = Role.Button, onClick: () -> Unit) {
    Box(modifier.press(role = role, onClick = onClick).heightIn(min = ChipHeight)
        .background(if (Stock.on) Stock.chip(on) else if (on) NovaColors.Fill else NovaColors.haze(0x1A), PillShape).padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center) {
        Text(text, fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body,
            color = if (on) (if (Stock.on) Stock.colours.onKey else NovaColors.OnFill) else NovaColors.Ink, maxLines = 1, softWrap = false)
    }
}

/** A rounded status chip (top bar). */
@Composable
fun Chip(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Row(modifier.glass(PillShape).height(36.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

/**
 * A big rounded control: an icon in a circle and two lines of text. [on] lights it up in cyan.
 * [soon] dims it: the control is shown but can't act on the car yet (commands come later).
 */
@Composable
fun Pill(
    icon: NovaIcon, title: String, sub: String, modifier: Modifier = Modifier,
    on: Boolean = false, soon: Boolean = false, onClick: () -> Unit = {},
) {
    val glow by animateFloatAsState(if (on) 1f else 0f, tween(350), label = "pill")
    val pill = PillShape
    // the fun looks light the pill over their card (LitFill); the classic looks as they always were
    val lit = if (LocalNovaLook.current.group == LookGroup.FUN) LitFill else NovaColors.CyanSoft
    Row(
        modifier
            .press(onClick = onClick)
            .drawBehind { if (glow > 0f) drawOutline(pill.createOutline(size, layoutDirection, this), NovaColors.Cyan.copy(alpha = .12f * glow)) }
            .glass(pill, if (on) lit else NovaColors.Glass)
            .height(64.dp).padding(start = 10.dp, end = 20.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(44.dp).background(lerp(NovaColors.haze(0x12), NovaColors.Cyan, glow), pill),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, lerp(if (soon) NovaColors.Dim else NovaColors.Ink, NovaColors.OnCyan, glow), 22.dp) }
        Column {
            // the car's scale on Driftwood (title 18 sp, the action under it 16 sp); the other looks' compact pill.
            // One line each, never cut: the pill is as wide as its words (Home lays the pills out in a FlowRow).
            val t = LocalNovaLook.current.type
            val big = LocalNovaLook.current.let { it.scenery || it.stock }
            Text(title, color = if (soon) NovaColors.Muted else NovaColors.Ink, fontFamily = Body, fontWeight = FontWeight.Medium,
                fontSize = if (big) t.body else t.label, maxLines = 1, softWrap = false)
            Text(sub, color = if (soon) NovaColors.Dim else NovaColors.Muted, fontFamily = Body,
                fontSize = if (big) t.secondary else t.caption, maxLines = 1, softWrap = false)
        }
    }
}

fun lerp(a: Color, b: Color, t: Float) = androidx.compose.ui.graphics.lerp(a, b, t.coerceIn(0f, 1f))

/**
 * The accent light: Ocean's glowing light bar from oceanlive.org, breathing slowly; a thin underline, a neon tube,
 * dashes, pixels, a chequered strip or a wave on other looks. Drawn once (brushes and shapes cached per size); with
 * Motion effects on, the breathing is the layer's alpha, applied to each draw (no offscreen pass), so a frame of it
 * neither recomposes nor re-records anything. The chequered strip doesn't breathe.
 */
@Composable
fun LightBar(modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val style = LocalNovaLook.current.lightBar
    val breath = if (motion && style != LightBarStyle.NONE && style != LightBarStyle.CHECKER) {
        val tr = rememberInfiniteTransition(label = "bar")
        tr.animateFloat(.75f, 1f, infiniteRepeatable(tween(3000), RepeatMode.Reverse), label = "bar")
    } else null
    val accent = NovaColors.Cyan
    val second = LookLine
    val layer = if (breath != null) Modifier.graphicsLayer {
        alpha = breath.value
        compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
    } else Modifier
    androidx.compose.foundation.layout.Spacer(modifier.height(40.dp).then(layer).drawWithCache {
        val y = size.height / 2
        val w = size.width
        when (style) {
            LightBarStyle.BAR -> {
                val line = Brush.horizontalGradient(
                    0f to Color.Transparent, .2f to accent, .5f to Color.White, .8f to accent, 1f to Color.Transparent,
                )
                val glow = Brush.radialGradient(listOf(accent.copy(alpha = .35f), Color.Transparent), center = Offset(w / 2, y), radius = w / 2)
                onDrawBehind {
                    // the glow underneath, then the bar
                    drawOval(glow, topLeft = Offset(0f, y - 18.dp.toPx()), size = androidx.compose.ui.geometry.Size(w, 36.dp.toPx()))
                    drawLine(line, Offset(0f, y), Offset(w, y), strokeWidth = 10.dp.toPx(), alpha = .25f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                    drawLine(line, Offset(0f, y), Offset(w, y), strokeWidth = 4.dp.toPx(), alpha = 1f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                }
            }
            LightBarStyle.UNDERLINE -> {
                val line = Brush.horizontalGradient(0f to Color.Transparent, .3f to accent, .7f to accent, 1f to Color.Transparent)
                onDrawBehind {
                    drawLine(line, Offset(w * .1f, y), Offset(w * .9f, y), strokeWidth = 6.dp.toPx(), alpha = .18f)
                    drawLine(line, Offset(w * .1f, y), Offset(w * .9f, y), strokeWidth = 1.5.dp.toPx(), alpha = .9f)
                }
            }
            LightBarStyle.NONE -> onDrawBehind { }
            LightBarStyle.NEON -> {
                // a neon tube: a wide pink haze, the bright core, and a thin electric-blue echo just under it
                val pink = Brush.horizontalGradient(0f to Color.Transparent, .15f to accent, .85f to accent, 1f to Color.Transparent)
                val blue = Brush.horizontalGradient(0f to Color.Transparent, .3f to second, .7f to second, 1f to Color.Transparent)
                onDrawBehind {
                    drawLine(pink, Offset(w * .05f, y), Offset(w * .95f, y), strokeWidth = 12.dp.toPx(), alpha = .16f)
                    drawLine(pink, Offset(w * .05f, y), Offset(w * .95f, y), strokeWidth = 5.dp.toPx(), alpha = .35f)
                    drawLine(pink, Offset(w * .05f, y), Offset(w * .95f, y), strokeWidth = 2.dp.toPx())
                    drawLine(Color.White.copy(alpha = .7f), Offset(w * .3f, y), Offset(w * .7f, y), strokeWidth = 1.dp.toPx())
                    val y2 = y + 6.dp.toPx()
                    drawLine(blue, Offset(w * .2f, y2), Offset(w * .8f, y2), strokeWidth = 1.5.dp.toPx(), alpha = .8f)
                }
            }
            LightBarStyle.DASHED -> {
                // a row of dashes, like a divider printed by a terminal
                val dash = 10.dp.toPx(); val gap = 6.dp.toPx(); val th = 2.dp.toPx()
                val c = accent.copy(alpha = .85f)
                onDrawBehind {
                    var x = w * .1f
                    while (x < w * .9f) { drawRect(c, Offset(x, y - th / 2), androidx.compose.ui.geometry.Size(dash, th)); x += dash + gap }
                }
            }
            LightBarStyle.PIXEL -> {
                // chunky blocks, brightest in the middle
                val px = 6.dp.toPx()
                val n = (w * .8f / (px * 1.5f)).toInt()
                val x0 = (w - n * px * 1.5f) / 2
                onDrawBehind {
                    for (i in 0 until n) {
                        val f = 1f - kotlin.math.abs(i - (n - 1) / 2f) / (n / 2f)
                        drawRect(accent, Offset(x0 + i * px * 1.5f, y - px / 2), androidx.compose.ui.geometry.Size(px, px), alpha = .25f + .75f * f)
                    }
                }
            }
            LightBarStyle.CHECKER -> {
                // a chequered flag strip, two rows, fading at both ends, with a red line under it (still: drawn once)
                val sq = 5.dp.toPx()
                val n = (w * .8f / sq).toInt()
                val x0 = (w - n * sq) / 2
                val line = Brush.horizontalGradient(0f to Color.Transparent, .3f to accent, .7f to accent, 1f to Color.Transparent)
                onDrawBehind {
                    for (i in 0 until n) {
                        val f = (1f - kotlin.math.abs(i - (n - 1) / 2f) / (n / 2f)).coerceIn(0f, 1f)
                        val a = (f * 1.6f).coerceAtMost(1f) * .9f
                        for (r in 0..1) {
                            val white = (i + r) % 2 == 0
                            drawRect(if (white) Color.White else Color.Black, Offset(x0 + i * sq, y - sq + r * sq),
                                androidx.compose.ui.geometry.Size(sq, sq), alpha = if (white) a else a * .6f)
                        }
                    }
                    drawLine(line, Offset(w * .1f, y + sq + 3.dp.toPx()), Offset(w * .9f, y + sq + 3.dp.toPx()), strokeWidth = 2.dp.toPx())
                }
            }
            LightBarStyle.BLADE -> {
                // an energy stroke: a wide glow and a white-hot core in the accent, with the look's sister colours
                // (Galaxy: green and red) as two short, fainter strokes either side; rounded ends, still (drawn once)
                val tints = Themes.current.accents.ifEmpty { listOf(accent) }
                val round = androidx.compose.ui.graphics.StrokeCap.Round
                onDrawBehind {
                    val x0 = w * .14f; val x1 = w * .86f
                    drawLine(accent, Offset(x0, y), Offset(x1, y), strokeWidth = 12.dp.toPx(), alpha = .16f, cap = round)
                    drawLine(accent, Offset(x0, y), Offset(x1, y), strokeWidth = 5.dp.toPx(), alpha = .45f, cap = round)
                    drawLine(Color.White, Offset(x0 + 4.dp.toPx(), y), Offset(x1 - 4.dp.toPx(), y), strokeWidth = 1.5.dp.toPx(), alpha = .9f, cap = round)
                    val y2 = y + 9.dp.toPx()
                    for ((i, c) in tints.drop(1).withIndex()) {
                        val a = if (i == 0) w * .2f else w * .56f
                        drawLine(c, Offset(a, y2), Offset(a + w * .24f, y2), strokeWidth = 5.dp.toPx(), alpha = .2f, cap = round)
                        drawLine(c, Offset(a, y2), Offset(a + w * .24f, y2), strokeWidth = 1.5.dp.toPx(), alpha = .85f, cap = round)
                    }
                }
            }
            LightBarStyle.WAVE -> {
                // a gentle swell: a soft wide wave and a bright thin one over it, fading at both ends
                val path = wavePath(w * .08f, w * .92f, y, 5.dp.toPx(), 3.5f)
                val line = Brush.horizontalGradient(0f to Color.Transparent, .2f to accent, .8f to accent, 1f to Color.Transparent)
                val wide = androidx.compose.ui.graphics.drawscope.Stroke(8.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
                val thin = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
                onDrawBehind {
                    drawPath(path, line, alpha = .18f, style = wide)
                    drawPath(path, line, style = thin)
                }
            }
        }
    })
}

/** A sine wave from [x0] to [x1] around [y], [amp] px high, [waves] crests long. */
internal fun wavePath(x0: Float, x1: Float, y: Float, amp: Float, waves: Float): androidx.compose.ui.graphics.Path {
    val p = androidx.compose.ui.graphics.Path()
    val n = 64
    for (k in 0..n) {
        val t = k.toFloat() / n
        val x = x0 + (x1 - x0) * t
        val yy = y + amp * kotlin.math.sin(t * waves * 2 * Math.PI.toFloat())
        if (k == 0) p.moveTo(x, yy) else p.lineTo(x, yy)
    }
    return p
}

/** The look's second colour (Synthwave's electric blue): the background's line colour. */
private val LookLine: Color get() = Themes.current.palette.line

/**
 * The background of every screen, in the current look. Ocean: deep navy, two slow drifting pools of blue light
 * and the blueprint grid of oceanlive.org fading out towards the edges. The others: see [drawBackdrop].
 */
@Composable
fun Backdrop(modifier: Modifier = Modifier) {
    val look = LocalNovaLook.current
    val style = look.background
    // Stock: one colour, so no picture of its own is kept for it
    if (style == BackgroundStyle.PLAIN) { Box(modifier.fillMaxSize().background(look.palette.deep)); return }
    // Galaxy's stars drift only in Park: while driving they stand still (ui/Galaxy.kt)
    val motion = if (style == BackgroundStyle.GALAXY) galaxyDrifts(LocalMotion.current) else LocalMotion.current
    if (style.loops) {
        // The fun looks: the still part (sky, sun, rays, texture) is a picture of its own, drawn once; the moving part
        // (grid, stars, petals, bubbles) is a second layer, redrawn each frame only with Motion effects on, from the
        // loop's phase read in the draw phase (no recomposition, no allocation per frame).
        Canvas(modifier.fillMaxSize().graphicsLayer(compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen)) {
            drawBackdrop(look, .3f, 1.dp.toPx(), moving = !motion)
        }
        if (motion) {
            // A layer of its own: a frame of the loop re-records only this canvas, not the screen around it.
            val t: androidx.compose.runtime.State<Float> = if (style.slow) {
                // slow drifts (stars, petals) move a fraction of a pixel per vsync: step them ~15 times a second
                // starting from the still layer's phase (.3), so stopping and starting (Galaxy at each P / D shift) never jumps
                val phase = remember { androidx.compose.runtime.mutableFloatStateOf(.3f) }
                androidx.compose.runtime.LaunchedEffect(style) {
                    val start = androidx.compose.runtime.withFrameMillis { it }
                    while (true) {
                        androidx.compose.runtime.withFrameMillis { ms -> phase.floatValue = (.3f + ((ms - start) % style.period) / style.period.toFloat()) % 1f }
                        kotlinx.coroutines.delay(66)
                    }
                }
                phase
            } else {
                val tr = rememberInfiniteTransition(label = "loop")
                tr.animateFloat(0f, 1f, infiniteRepeatable(tween(style.period, easing = LinearEasing)), label = "loop")
            }
            Canvas(modifier.fillMaxSize().graphicsLayer()) { drawMoving(look, t.value, 1.dp.toPx(), true) }
        }
        return
    }
    // Only the looks with something to move animate, and only with Motion effects on (the ICC is slow).
    if (motion && style.moves) {
        // The drift takes 20 s each way, a fraction of a pixel per vsync: stepped ~15 times a second (like the slow fun
        // looks), and read only while drawing, so a step redraws this canvas without recomposing the screen. No offscreen
        // buffer while it moves: that would draw the full screen twice per step.
        val drift = remember { androidx.compose.runtime.mutableFloatStateOf(.3f) }
        androidx.compose.runtime.LaunchedEffect(style) {
            val start = androidx.compose.runtime.withFrameMillis { it }
            while (true) {
                androidx.compose.runtime.withFrameMillis { ms -> drift.floatValue = driftPhase(ms - start) }
                kotlinx.coroutines.delay(66)
            }
        }
        Canvas(modifier.fillMaxSize().graphicsLayer()) { drawBackdrop(look, drift.floatValue, 1.dp.toPx()) }
        return
    }
    // Still: kept as a picture of its own (an offscreen layer): drawn once, then only pasted, instead of ~150 lines and
    // two glows being issued again whenever anything else on screen changes.
    Canvas(modifier.fillMaxSize().graphicsLayer(compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen)) {
        drawBackdrop(look, .3f, 1.dp.toPx())
    }
}

/**
 * Pure: where the drifting backdrop is [ms] after it started: 0 to 1 over 20 s, then back to 0 over the next 20 s (the
 * same path as the old reversing animation, which started at 0).
 */
fun driftPhase(ms: Long): Float {
    val p = ((ms % 40_000L + 40_000L) % 40_000L) / 20_000f
    return if (p <= 1f) p else 2f - p
}

/** Whether this background has a part that drifts (with Motion effects on). Midnight, Forest and Graphite stay still. */
val BackgroundStyle.moves get() = this == BackgroundStyle.BLUEPRINT || this == BackgroundStyle.AURORA || this == BackgroundStyle.EMBER

/** The fun looks' backgrounds: a still picture plus a part that loops (with Motion effects on), see [drawMoving]. */
val BackgroundStyle.loops get() = ordinal >= BackgroundStyle.NEON_GRID.ordinal

/** Loops slow enough to step at ~15 frames a second instead of every vsync (no visible difference, a quarter of the work). */
val BackgroundStyle.slow get() = this == BackgroundStyle.STARFIELD || this == BackgroundStyle.BLOSSOM || this == BackgroundStyle.GALAXY

/** How long one loop of the moving part takes (ms). */
val BackgroundStyle.period: Int get() = when (this) {
    BackgroundStyle.NEON_GRID -> 6000      // the grid rolls toward you
    BackgroundStyle.SCANLINES -> 9000      // a faint bright band sweeps down
    BackgroundStyle.PIXEL_STARS -> 4800    // stars twinkle
    BackgroundStyle.STARFIELD -> 240000    // slow parallax drift
    BackgroundStyle.BLOSSOM -> 40000       // petals fall
    BackgroundStyle.CARBON -> 12000        // a sheen slides across the weave
    BackgroundStyle.DEEP_SEA -> 30000      // bubbles rise
    BackgroundStyle.GALAXY -> 300000       // a very slow star drift
    else -> 20000
}

/**
 * Draws [look]'s background, at drift [d] (0..1), with [unit] px per dp (smaller in the Settings miniatures).
 * [moving]: the fun looks' moving part too, at rest (false when it is drawn as a layer of its own, animating).
 */
fun androidx.compose.ui.graphics.drawscope.DrawScope.drawBackdrop(look: NovaLook, d: Float, unit: Float, moving: Boolean = true) {
    val p = look.palette
    val w = size.width; val h = size.height
    drawRect(p.deep)
    when (look.background) {
        BackgroundStyle.BLUEPRINT -> {
            drawCircle(
                Brush.radialGradient(listOf(p.glowA, Color.Transparent), center = Offset(w * (.25f + .08f * d), h * (.85f - .1f * d)), radius = w * .45f),
                radius = w * .45f, center = Offset(w * (.25f + .08f * d), h * (.85f - .1f * d)),
            )
            drawCircle(
                Brush.radialGradient(listOf(p.glowB, Color.Transparent), center = Offset(w * (.95f - .06f * d), h * (.05f + .08f * d)), radius = w * .38f),
                radius = w * .38f, center = Offset(w * (.95f - .06f * d), h * (.05f + .08f * d)),
            )
            // blueprint grid: major lines every 120 dp, minor every 24 dp, fading from the middle out
            val c = Offset(w * .45f, h * .5f)
            val reach = maxOf(w, h) * .62f
            fun fade(x: Float, y: Float) = (1f - ((Offset(x, y) - c).getDistance() / reach)).coerceIn(0f, 1f)
            val minor = 24 * unit
            var x = 0f; var i = 0
            while (x < w) {
                val a = if (i % 5 == 0) .06f else .025f
                drawLine(p.line.copy(alpha = a * fade(x, c.y)), Offset(x, 0f), Offset(x, h), 1f)
                x += minor; i++
            }
            var y = 0f; i = 0
            while (y < h) {
                val a = if (i % 5 == 0) .06f else .025f
                drawLine(p.line.copy(alpha = a * fade(c.x, y)), Offset(0f, y), Offset(w, y), 1f)
                y += minor; i++
            }
        }
        BackgroundStyle.MIDNIGHT -> {
            // plain black, one faint thin accent line low across the screen: nothing else to look at at night
            val y = h * .82f
            drawLine(Brush.horizontalGradient(0f to Color.Transparent, .5f to p.glowA, 1f to Color.Transparent, startX = w * .08f, endX = w * .92f),
                Offset(w * .08f, y), Offset(w * .92f, y), maxOf(1f, unit))
        }
        BackgroundStyle.AURORA -> {
            drawRect(Brush.verticalGradient(listOf(p.navy.copy(alpha = .55f), Color.Transparent), endY = h * .6f))
            // three soft ribbons of light, each a wave drawn as a few wide, faint strokes (soft edges without blur)
            fun ribbon(base: Float, amp: Float, freq: Float, phase: Float, color: Color, thick: Float) {
                val path = androidx.compose.ui.graphics.Path()
                val n = 48
                for (k in 0..n) {
                    val x = w * k / n
                    val t = k.toFloat() / n
                    val y = h * base + h * amp * kotlin.math.sin((t * freq + phase + d * .5f) * 2 * Math.PI.toFloat()) +
                        h * amp * .35f * kotlin.math.sin((t * freq * 2.3f - phase) * 2 * Math.PI.toFloat())
                    if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                for ((wd, a) in listOf(1f to .22f, .55f to .3f, .22f to .45f)) {
                    drawPath(path, color.copy(alpha = color.alpha * a),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(thick * wd, cap = androidx.compose.ui.graphics.StrokeCap.Round))
                }
            }
            ribbon(.28f, .07f, .8f, .1f, p.glowA, h * .22f)
            ribbon(.42f, .09f, .6f, .55f, p.glowB, h * .26f)
            ribbon(.2f, .05f, 1.1f, .8f, lerp(p.glowA, p.glowB, .5f), h * .12f)
        }
        BackgroundStyle.EMBER -> {
            // a low warm glow from below, breathing a little, and a fine diagonal weave
            val r = w * (.62f + .05f * d)
            drawCircle(Brush.radialGradient(listOf(p.glowA, Color.Transparent), center = Offset(w * .5f, h * 1.05f), radius = r),
                radius = r, center = Offset(w * .5f, h * 1.05f))
            drawCircle(Brush.radialGradient(listOf(p.glowB, Color.Transparent), center = Offset(w * .08f, h * .02f), radius = w * .3f),
                radius = w * .3f, center = Offset(w * .08f, h * .02f))
            val step = 14 * unit
            val texture = p.line.copy(alpha = .035f)
            var x = -h
            while (x < w) { drawLine(texture, Offset(x, h), Offset(x + h, 0f), 1f); x += step }
        }
        BackgroundStyle.TOPO -> {
            drawCircle(Brush.radialGradient(listOf(p.glowA, Color.Transparent), center = Offset(w * .9f, h * .1f), radius = w * .4f),
                radius = w * .4f, center = Offset(w * .9f, h * .1f))
            // faint contour lines round two hills, every fifth one a little stronger
            fun hill(cx: Float, cy: Float, rings: Int, seed: Float) {
                for (k in 1..rings) {
                    val r0 = k * 30 * unit
                    val path = androidx.compose.ui.graphics.Path()
                    val n = 72
                    for (j in 0..n) {
                        val th = j * 2 * Math.PI.toFloat() / n
                        val r = r0 * (1f + .09f * kotlin.math.sin(3 * th + k * .55f + seed) + .05f * kotlin.math.sin(5 * th - k * .3f + seed * 2 + d))
                        val x = cx + r * kotlin.math.cos(th); val y = cy + r * .72f * kotlin.math.sin(th)
                        if (j == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    path.close()
                    drawPath(path, p.line.copy(alpha = if (k % 5 == 0) .075f else .035f), style = androidx.compose.ui.graphics.drawscope.Stroke(1f))
                }
            }
            hill(w * .3f, h * .62f, 16, 0f)
            hill(w * .86f, h * .2f, 10, 1.7f)
        }
        BackgroundStyle.DOTS -> {
            // flat matte, a fine dot grid
            val step = 22 * unit
            val dots = ArrayList<Offset>()
            var y = step / 2
            while (y < h) { var x = step / 2; while (x < w) { dots += Offset(x, y); x += step }; y += step }
            drawPoints(dots, androidx.compose.ui.graphics.PointMode.Points, p.line.copy(alpha = .11f),
                strokeWidth = maxOf(1.5f * unit, 1f), cap = androidx.compose.ui.graphics.StrokeCap.Round)
        }
        BackgroundStyle.SHORE -> {
            // Driftwood: the plain ground (Shell by day, the deep sea at night), a warm glow of sun high on the right and
            // a calm swell of two faint smooth waves low across the screen. Nothing busy behind the text.
            val sun = Offset(w * .9f, h * .04f)
            drawCircle(Brush.radialGradient(listOf(SUNSHINE.copy(alpha = if (p.light) .16f else .07f), Color.Transparent), center = sun, radius = w * .32f),
                radius = w * .32f, center = sun)
            for ((k, a) in listOf(0 to .07f, 1 to .045f)) {
                val y = h * (.9f + .05f * k)
                drawPath(smoothWave(0f, w, y, 10 * unit, 2.5f + k, .2f * k), p.line.copy(alpha = a),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(3 * unit, cap = androidx.compose.ui.graphics.StrokeCap.Round))
            }
        }
        BackgroundStyle.PLAIN -> Unit       // Stock: the ground, drawn above
        BackgroundStyle.PICTURE -> {
            // the driver's own picture, filling the screen (cut at the sides or at top and bottom), and the ground over it
            Wallpaper.of(look.picture)?.let { img ->
                val k = maxOf(w / img.width, h / img.height)
                val cut = androidx.compose.ui.unit.IntSize((w / k).toInt().coerceIn(1, img.width), (h / k).toInt().coerceIn(1, img.height))
                drawImage(img, srcOffset = androidx.compose.ui.unit.IntOffset((img.width - cut.width) / 2, (img.height - cut.height) / 2), srcSize = cut,
                    dstSize = androidx.compose.ui.unit.IntSize(kotlin.math.ceil(w).toInt(), kotlin.math.ceil(h).toInt()))
                drawRect(p.deep.copy(alpha = look.dim))
            }
        }
        else -> drawFunStill(look, unit)
    }
    if (moving && look.background.loops) drawMoving(look, .3f, unit, false)
}

fun volts(mV: Int?): String = if (mV == null || mV == 0) "–" else "%.1f V".format(mV / 1000.0)

@Composable
fun BoxFill(content: @Composable BoxScope.() -> Unit) = Box(Modifier.fillMaxSize(), content = content)

/**
 * A settings section that opens and closes (a "drop-down"): a glass card with the title and a chevron; the
 * contents show when it's open. Remembers whether it's open while the screen is up. A Help button that names this
 * section (SettingsFocus, ui/HelpContent.kt) opens it and scrolls it into view.
 */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun Group(title: String, open: Boolean = false, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    // Stock's settings page: no card and nothing to fold, the section stands under its name on the left (ui/StockSettings.kt)
    LocalStockSettings.current?.let { StockGroup(it, title, content); return }
    // on another page of Settings (ui/SettingsStart.kt); a section inside an open one goes with it
    val page = LocalSettingsCategory.current
    if (page != null && LocalSettingsSection.current == null && SettingsCategory.of(title) != page) return
    var expanded by androidx.compose.runtime.saveable.rememberSaveable(title) { androidx.compose.runtime.mutableStateOf(open) }
    val screen = rememberScreenId()
    androidx.compose.runtime.remember(screen) { SettingsKept.section(screen, title)?.let { expanded = it } }
    androidx.compose.runtime.LaunchedEffect(expanded) { SettingsKept.fold(title, expanded) }
    val turn by androidx.compose.animation.core.animateFloatAsState(if (expanded) 180f else 0f, label = "chevron")
    val focus by SettingsFocus.flow.collectAsState()
    val bring = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    androidx.compose.runtime.LaunchedEffect(focus) {
        val f = focus ?: return@LaunchedEffect
        if (SettingsFocus.isInside(f, title)) expanded = true
        if (!SettingsFocus.isFor(f, title)) return@LaunchedEffect
        expanded = true
        kotlinx.coroutines.delay(420)          // let it open first, so the whole section comes into view
        // a row found by the search scrolls to itself (settingsRow)
        if (!SettingsFound.shownIn(title)) {
            runCatching { bring.bringIntoView() }
            SettingsFound.comes(title); SettingsFound.rowMissing(title)
        }
        SettingsFocus.done(f)
    }
    androidx.compose.foundation.layout.Column(
        Modifier.fillMaxWidth().padding(top = 12.dp).glass(rounded(22.dp), CardFill).bringIntoViewRequester(bring),
    ) {
        // on a page wide enough everything in the card stands a little in, under its name, and the signs before the names in the margin
        val start = if (LocalSignRoom.current) 22.dp + SIGN + SIGN_AIR else 20.dp
        Row(Modifier.fillMaxWidth().press { expanded = !expanded }.padding(start = start, end = 20.dp, top = 18.dp, bottom = 18.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 19.sp,
                color = NovaColors.Ink, modifier = Modifier.weight(1f).foundMark(title, null).settingSign(title))
            Text("⌄", fontSize = 22.sp, color = NovaColors.Cyan,
                modifier = Modifier.graphicsLayer { rotationZ = turn })
        }
        // Fades in at its full height instead of growing: a growing section re-measured the whole Settings column,
        // every other open section included, on every frame of the animation (dropped taps on the car's Atom).
        // A fade is drawn in the layer only, with one layout when it opens.
        androidx.compose.animation.AnimatedVisibility(expanded,
            enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120))) {
            androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().padding(start = start, end = 20.dp, bottom = 18.dp)) {
                androidx.compose.runtime.CompositionLocalProvider(LocalSettingsSection provides title) { content() }
            }
        }
    }
}

/**
 * A switch in the current look: Material's round switch on most looks; on the square fun looks (Terminal, Arcade,
 * Carbon) a toggle drawn in the look's own corners, so no round thumb or track breaks the look; on Stock the car's own
 * black pill with one bubble that carries the word ([StockSwitch]).
 */
@Composable
fun NovaSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) = AsDriven { SwitchOf(checked, onCheckedChange, modifier, enabled) }

@Composable
private fun SwitchOf(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier, enabled: Boolean) {
    val look = LocalNovaLook.current
    if (look.stock) { StockSwitch(checked, onCheckedChange, modifier, enabled); return }
    if (!look.squareControls) {
        androidx.compose.material3.Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled,
            // off must still read as a switch on the dark themes: the default outline and knob all but vanish there
            colors = androidx.compose.material3.SwitchDefaults.colors(uncheckedThumbColor = NovaColors.Muted,
                uncheckedBorderColor = NovaColors.Muted, uncheckedTrackColor = NovaColors.haze(0x14)))
        return
    }
    val track = look.shape(14.dp)
    val thumb = look.shape(10.dp)
    val on by animateFloatAsState(if (checked) 1f else 0f, tween(160), label = "switch")
    val c = NovaColors.Cyan
    Box(
        modifier
            .then(if (onCheckedChange != null) Modifier.novaToggleable(checked, enabled, onCheckedChange) else Modifier)
            .dimmedTo(if (enabled) 1f else .38f)
            .padding(vertical = 8.dp)
            .width(52.dp).height(32.dp)
            .background(lerp(NovaColors.haze(0x14), c.copy(alpha = .35f), on), track)
            .edge(2.dp, lerp(NovaColors.Dim, c, on), track)
            .padding(5.dp),
    ) {
        Box(Modifier.size(22.dp).graphicsLayer { translationX = on * 20.dp.toPx() }
            .background(lerp(NovaColors.Dim, c, on), thumb))
    }
}

private fun Modifier.novaToggleable(checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) =
    toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)

private fun Modifier.dimmedTo(a: Float) = if (a < 1f) alpha(a) else this

// ---------------------------------------------------------------------------------------------------------------------
// One setting. Every section of Settings is made of these, and of the buttons and chips in ui/kit, so that a section
// looks like the rest of its look by itself, in the Stock look as well: there each option is laid out as on the car's own
// settings page (a big name, one short plain line, then a black pill with bubbles), see ui/StockSettings.kt.
// ---------------------------------------------------------------------------------------------------------------------

/**
 * A setting that is on or off: its name, one short line and the switch, in every look. The line is [line], else the first
 * sentence of [note]; none where the name says it all ([PLAIN_NAMES]). [whole]: the looks but Stock show all of [note], for
 * what must be readable first (what is sent, a risk); Stock says it in its own way beside the switch. [stockTitle]: its
 * name there, where that is simpler (the section's own name isn't said twice).
 */
@Composable
fun SettingSwitch(
    title: String, note: String?, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, line: String? = null,
    stockTitle: String = title, enabled: Boolean = true, size: androidx.compose.ui.unit.TextUnit = 20.sp, end: Dp = 16.dp, noteColor: Color = NovaColors.Muted, whole: Boolean = false,
) {
    if (Stock.on) { StockSetting(stockTitle, line ?: note?.let { stockLine(it) }) {
        // the name stands apart from the switch there: TalkBack hears it with it
        NovaSwitch(checked, onChange, Modifier.semantics { contentDescription = stockTitle }, enabled)
    }; return }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = end)) {
            RowTitle(title, fontSize = size)
            settingLine(title, stockTitle, note, line, whole)?.let { Text(it, color = noteColor, fontSize = NovaType.Secondary) }
        }
        NovaSwitch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/** Pure: what stands under a setting's name in the looks but Stock; null: nothing. */
internal fun settingLine(title: String, stockTitle: String, note: String?, line: String?, whole: Boolean = false): String? = when {
    whole && note != null -> note
    title in PLAIN_NAMES || stockTitle in PLAIN_NAMES -> null
    else -> line ?: note?.let { stockLine(it) }
}

/** The name over a control of its own (a choice, a list). On Stock a heading like the switches' names. */
@Composable
fun SettingTitle(text: String, modifier: Modifier = Modifier, size: androidx.compose.ui.unit.TextUnit = NovaType.Body, line: String? = null) {
    if (Stock.on) StockSetting(text, line, null) else RowTitle(text, modifier, color = NovaColors.Ink, fontSize = size)
}

/**
 * What a section or control does, in the quiet colour: [line], one short plain line. Without one Stock shows nothing (the
 * rest is in Help) and the other looks [text]. [whole]: these show all of [text] although there is a line, as they do
 * with [all]: the name of a button there that opens the whole text, for what must be readable first
 * (what the copilot sends, what camping mode does).
 */
@Composable
fun SettingNote(text: String, modifier: Modifier = Modifier, line: String? = null, all: String? = null, color: Color = NovaColors.Muted, size: androidx.compose.ui.unit.TextUnit = NovaType.Secondary, whole: Boolean = false) {
    if (!Stock.on) { Text(if (whole || all != null) text else line ?: text, modifier, color = color, fontSize = size); return }
    if (line != null) LocalStockCompact.current.let { StockLine(line, Modifier.padding(start = 10.dp, top = if (it) 8.dp else 12.dp), if (it) NovaColors.Muted else Stock.colours.ink, small = it) }
    if (all != null) StockReadAll(all, text)
}

/**
 * What a setting is doing now, a warning, or an answer to a press: shown in every look, on Stock in its reading size and
 * in white or grey, as the car's own page writes (only a real warning keeps its colour). [live]: its numbers change while
 * it is on screen (LiveNumbers.kt).
 */
@Composable
fun SettingStatus(text: String, modifier: Modifier = Modifier, color: Color = NovaColors.Muted, size: androidx.compose.ui.unit.TextUnit = NovaType.Secondary, weight: FontWeight? = null, live: Boolean = false) {
    if (Stock.on) StockLine(liveNumbers(text, live), Modifier.padding(start = 10.dp, top = 12.dp), if (color == NovaColors.Good || color == NovaColors.Cyan) NovaColors.Muted else color, small = LocalStockCompact.current)
    else Text(liveNumbers(text, live), modifier, color = color, fontSize = size, fontWeight = weight)
}

/** True inside [Beside]: a choice is no wider than its words want, so that it finds its place beside its name. */
internal val LocalBeside = androidx.compose.runtime.staticCompositionLocalOf { false }

/** Pure: whether a control [control] dp wide stands beside its name in a row of [width] dp: the name keeps room to be read, one with no line under it ([alone]: its width) no more than it takes. */
internal fun besideFits(width: Float, control: Float, alone: Float = 250f): Boolean = width - control - 20f >= minOf(alone, 250f)

/** One setting's row, in every look: [words] first and [control] at the end, in the middle of them; one that doesn't fit there ([besideFits]) stands under them. [alone]: the words are just the name. */
@Composable
internal fun Beside(modifier: Modifier, alone: Boolean, words: @Composable () -> Unit, control: (@Composable () -> Unit)?) {
    val room = remember { BesideRoom() }
    androidx.compose.ui.layout.Layout({
        Box { words() }
        if (control != null) androidx.compose.runtime.CompositionLocalProvider(LocalBeside provides true, LocalBesideRoom provides room) { Box { AsDriven(control) } }
    }, modifier) { m, k ->
        val w = k.maxWidth
        val loose = k.copy(minWidth = 0, minHeight = 0)
        fun stands(keys: Int) = besideFits(w.toDp().value, keys.toDp().value, if (alone) m[0].maxIntrinsicWidth(k.maxHeight).toDp().value else 250f)
        // a choice with signs is only as wide as the words beside it don't mind
        room.takes = { plain, wide -> if (!stands(plain)) wide <= w else stands(wide) && 20.dp.roundToPx().let { m[0].minIntrinsicHeight(w - wide - it) <= m[0].minIntrinsicHeight(w - plain - it) } }
        val keys = m.getOrNull(1)?.measure(loose)
        val beside = keys != null && stands(keys.width)
        val said = m[0].measure(if (beside) loose.copy(maxWidth = w - keys!!.width - 20.dp.roundToPx()) else loose)
        val under = said.height + 14.dp.roundToPx()
        val h = if (keys == null) said.height else if (beside) maxOf(said.height, keys.height) else under + keys.height
        layout(w, h) {
            said.placeRelative(0, if (beside) (h - said.height) / 2 else 0)
            keys?.placeRelative(if (beside) w - keys.width else 0, if (beside) (h - keys.height) / 2 else under)
        }
    }
}

/** How a choice is laid out in the looks that draw it with chips or buttons. */
enum class ChoiceRow { ROW, FLOW, SCROLL }

/**
 * One of a few ([selected]: its place, or nothing): chips, or with [buttons] a filled button among outlined ones. On
 * Stock the black pill with one bubble per choice, in two rows when they don't fit one. [fonts]: each word in its own.
 * [icons]: a sign before each word, where they have room ([RoomForSigns]).
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SettingChoices(
    options: List<String>, selected: Int?, modifier: Modifier = Modifier, enabled: Boolean = true, buttons: Boolean = false, lay: ChoiceRow = ChoiceRow.ROW,
    gap: Dp = 8.dp, fonts: List<androidx.compose.ui.text.font.FontFamily>? = null, icons: List<Sign?>? = null, onPick: (Int) -> Unit,
) {
    if (Stock.on) { StockChoices(options, setOfNotNull(selected), Modifier.padding(top = if (LocalStockCompact.current) 12.dp else 20.dp), enabled, fonts = fonts, icons = icons, onPick = onPick); return }
    val all: @Composable (Boolean) -> Unit = { signs ->
        options.forEachIndexed { i, text ->
            if (!buttons) androidx.compose.material3.FilterChip(selected = i == selected, onClick = { onPick(i) }, enabled = enabled,
                label = { Signed(icons?.get(i)?.takeIf { signs }, androidx.compose.material3.LocalContentColor.current, 18.dp) { Text(text, fontFamily = fonts?.get(i), maxLines = if (signs) 1 else Int.MAX_VALUE) } })
            else if (i == selected) androidx.compose.material3.Button(onClick = { onPick(i) }, enabled = enabled) { Text(text) }
            else androidx.compose.material3.OutlinedButton(onClick = { onPick(i) }, enabled = enabled) { Text(text) }
        }
    }
    val apart = Arrangement.spacedBy(gap)
    if (icons != null && !buttons && lay == ChoiceRow.ROW) RoomForSigns(modifier) { signs -> Row(horizontalArrangement = apart) { all(signs) } }
    else when (lay) {
        ChoiceRow.ROW -> Row(modifier, horizontalArrangement = apart) { all(false) }
        ChoiceRow.FLOW -> androidx.compose.foundation.layout.FlowRow(modifier, horizontalArrangement = apart) { all(false) }
        ChoiceRow.SCROLL -> Row(modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = apart) { all(false) }
    }
}

/**
 * A choice with its name, in one row where both fit ([Beside]).
 * More than [CHOICES_ABREAST] are a drop-down, in every look: a choice never takes a second row.
 * [stockOnly]: the other looks don't say the name (the words of the choice do).
 */
@Composable
fun SettingPick(
    title: String, options: List<String>, selected: Int?, titleModifier: Modifier = Modifier, size: androidx.compose.ui.unit.TextUnit = NovaType.Body, line: String? = null, stockOnly: Boolean = false,
    modifier: Modifier = Modifier, enabled: Boolean = true, buttons: Boolean = false, lay: ChoiceRow = ChoiceRow.ROW, icons: List<Sign?>? = null, onPick: (Int) -> Unit,
) {
    if (options.size > CHOICES_ABREAST) { OneLine(title, titleModifier, line) { DropButton(title, options, selected?.takeIf { it >= 0 }, enabled = enabled, onPick = onPick) }; return }
    if (Stock.on) { StockSetting(title, line) { StockChoices(options, setOfNotNull(selected), enabled = enabled, icons = icons, onPick = onPick) }; return }
    if (stockOnly) SettingChoices(options, selected, modifier, enabled, buttons, lay, icons = icons, onPick = onPick)
    else Beside(titleModifier.fillMaxWidth(), alone = true, { SettingTitle(title, size = size) }) { SettingChoices(options, selected, modifier, enabled, buttons, lay, icons = icons, onPick = onPick) }
}

/** So many choices stand beside each other; more are a drop-down. */
internal const val CHOICES_ABREAST = 3

/** A number with minus and plus: [other] is how the looks but Stock draw it; there the black pill with two bubbles. */
@Composable
fun SettingStepper(
    title: String, value: String, line: String? = null, canLess: Boolean = true, canMore: Boolean = true, onStep: (Boolean) -> Unit, other: @Composable () -> Unit,
) {
    if (Stock.on) StockSetting(title, line) { StockStepper(value, canLess = canLess, canMore = canMore, onStep = onStep) } else Box(Modifier.settingsRow(title)) { other() }
}
