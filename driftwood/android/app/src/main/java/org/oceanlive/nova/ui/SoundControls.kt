package org.oceanlive.nova.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.media.SoundRules
import org.oceanlive.nova.media.SoundRules.Place
import org.oceanlive.nova.media.SoundRules.Tone
import org.oceanlive.nova.media.SoundRules.Tones

/*
 * What the sound page (ui/SoundPage.kt) draws itself: the upright sliders, the car's inside with the point that is dragged to
 * where the sound should play, and the key that is held to hear it flat. They say nothing by themselves: the page decides what a
 * touch does. In Settings they stand in a list that scrolls, so a thumb has only the finger that takes it ([thumb]).
 */

/** Their colours in the look that is on. */
internal class SoundColours(
    /** The panel they stand on. */
    val ground: Color, val track: Color, val fill: Color, val thumb: Color, val ink: Color, val quiet: Color, val line: Color,
    /** The car: its floor, its seats, its glass. */
    val floor: Color, val seat: Color, val seam: Color, val glass: Color,
)

@Composable
internal fun soundColours(): SoundColours {
    if (!Stock.on) return SoundColours(NovaColors.haze(0x0E), NovaColors.haze(0x24), NovaColors.Cyan, if (Themes.current.palette.light) Color.White else NovaColors.Ink, NovaColors.Ink, NovaColors.Muted, NovaColors.haze(0x38),
        floor = NovaColors.haze(0x0C), seat = NovaColors.haze(0x26), seam = NovaColors.haze(0x40), glass = NovaColors.haze(0x18))
    val c = Stock.colours
    val day = c === Stock.Day
    return SoundColours(c.ground, c.track, c.on, Color.White, c.ink, c.quiet, c.faint.copy(alpha = .55f),
        floor = if (day) c.card else Color(0xFF151617), seat = if (day) c.body else c.control, seam = if (day) c.switchOff else c.switchOff.copy(alpha = .75f), glass = if (day) c.body.copy(alpha = .7f) else Color(0xFF232426))
}

@Composable
private fun panel(): Shape = if (Stock.on) RoundedCornerShape(25.dp) else rounded(20.dp)

/** Nothing slides by itself with Motion effects off, and only while the car is parked: on the road the eyes stay out there. */
@Composable
private fun slides(): Boolean = LocalMotion.current && rememberParked().value

/** How far round a thumb's middle a finger takes it: larger than it is drawn, as in a car one aims from afar. */
private val GRAB = 42.dp

/**
 * A finger and a thumb. On the thumb ([on] true) it drags it at once, whatever the page under it would do: [go] at every step,
 * held where it took it. Beside it (false) the page goes first, so that a swipe that scrolls it never changes the sound: nothing
 * happens until the finger lifts about where it came down, a tap: [tap]. Only when it pulls ([pull]: how far) and nothing under it
 * scrolls, the thumb comes to it. Anywhere else (null) it isn't meant. [end]: the finger that dragged is gone, or the page went
 * away under it.
 */
private suspend fun PointerInputScope.thumb(on: (Offset) -> Boolean?, pull: (Offset) -> Float, go: (Offset, Boolean) -> Unit, end: () -> Unit, tap: (Offset) -> Unit) = awaitEachGesture {
    val down = awaitFirstDown()
    val has = on(down.position) ?: return@awaitEachGesture
    var at = down.position
    if (has) down.consume()
    else while (true) {
        // the last look at each event: by then the page has taken what it wants of it
        val c = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
        if (c.isConsumed) return@awaitEachGesture
        at = c.position
        if (!c.pressed) { if ((at - down.position).getDistance() < GRAB.toPx() / 2) tap(at); return@awaitEachGesture }
        if (pull(at - down.position) > viewConfiguration.touchSlop * 2) break
    }
    try { go(at, has); drag(down.id) { go(it.position, has); it.consume() } } finally { end() }
}

private val THUMB = 18.dp
private val VALUE = 50.dp
private val SCALE = 52.dp

/**
 * The equalizer: a slider beside the other for each of [tones], the level over it and its name under it, and one line across all
 * of them at 0. A tap sets a level, a finger drags it. [onMove]: at each new level under the finger; [onEnd]: it lifted, or it
 * was a tap. A level that isn't set yet stands faintly at 0, with no number.
 */
@Composable
internal fun ToneSliders(tones: List<Tone>, at: Tones, high: Dp, modifier: Modifier = Modifier, dim: Boolean = false, onMove: (Tone, Int) -> Unit, onEnd: (Tone, Int) -> Unit) {
    val c = soundColours()
    Row(modifier.fillMaxWidth().background(c.ground, panel()).padding(top = 14.dp, bottom = 18.dp, end = 14.dp)
        .drawBehind {
            // where a level stands is measured from the thumb's middle: the line across is 0's own
            val y = (VALUE + high / 2).toPx()
            drawLine(c.line, Offset(SCALE.toPx(), y), Offset(size.width - 6.dp.toPx(), y), 2.dp.toPx())
        }) {
        // the ends of the scale, and its middle
        Box(Modifier.width(SCALE).padding(top = VALUE).height(high)) {
            for (level in listOf(10, 0, -10)) Box(Modifier.offset(y = (high - THUMB * 2) * SoundRules.wayDown(level)).fillMaxWidth().height(THUMB * 2), contentAlignment = Alignment.Center) {
                SoundWord(SoundRules.shown(level), c.quiet, small = true)
            }
        }
        // each stays the slider it is when the outer two come while a finger holds one
        for (t in tones) key(t) { ToneSlider(t, at.level(t), high, c, small = tones.size > 3, Modifier.weight(1f).alpha(if (dim) .4f else 1f), { onMove(t, it) }, { onEnd(t, it) }) }
    }
}

@Composable
private fun ToneSlider(t: Tone, level: Int?, high: Dp, c: SoundColours, small: Boolean, modifier: Modifier, onMove: (Int) -> Unit, onEnd: (Int) -> Unit) {
    val move by rememberUpdatedState(onMove)
    val end by rememberUpdatedState(onEnd)
    val now by rememberUpdatedState(level)
    // where the finger holds the thumb, of the way down; null: nobody does, it stands at its level
    var held by remember(t) { mutableStateOf<Float?>(null) }
    val rest = animateFloatAsState(SoundRules.wayDown(level ?: 0), if (slides()) tween(180) else snap(), label = "tone")
    Column(modifier
        .pointerInput(t, high) {
            val top = VALUE.toPx(); val r = THUMB.toPx(); val room = high.toPx() - 2 * r
            fun thumb() = Offset(size.width / 2f, top + r + room * SoundRules.wayDown(now ?: 0))
            fun way(y: Float) = ((y - top - r) / room).coerceIn(0f, 1f)
            var last: Int? = null                                           // what the finger set
            var off: Float? = null                                          // how far from the thumb's middle it took it
            // its number and its name aren't the track: a tap there doesn't throw it to an end
            thumb(on = { p -> if ((p - thumb()).let { maxOf(kotlin.math.abs(it.x), kotlin.math.abs(it.y)) } < GRAB.toPx()) true else if (p.y in top..top + high.toPx()) false else null },
                pull = { kotlin.math.abs(it.y) },
                go = { p, has ->
                    val at = way(p.y + (off ?: (if (has) thumb().y - p.y else 0f).also { off = it })); val l = SoundRules.levelAt(at)
                    held = if (l == 0) SoundRules.wayDown(0) else at
                    if (l != (last ?: now ?: 0)) { last = l; move(l) }
                },
                // also when the page goes away under the finger: what was heard last is what is kept; one that wasn't set yet is 0 then
                end = { held = null; off = null; val l = last ?: 0.takeIf { now == null }; last = null; if (l != null) end(l) },
                tap = { p -> SoundRules.levelAt(way(p.y)).let { if (it != now) end(it) } })
        }
        .semantics(mergeDescendants = true) {
            contentDescription = t.label
            stateDescription = if (level == null) "Not set" else SoundRules.shown(level)
            progressBarRangeInfo = ProgressBarRangeInfo((level ?: 0).toFloat(), -10f..10f, 19)
            setProgress { v -> Math.round(v).coerceIn(SoundRules.LEVELS).let { if (it != now) end(it) }; true }
        }, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.height(VALUE), contentAlignment = Alignment.Center) { SoundWord(SoundRules.shown(level), if (level == 0 || level == null) c.quiet else c.ink, large = true) }
        Spacer(Modifier.fillMaxWidth().height(high).alpha(if (level == null && held == null) .45f else 1f).drawBehind { slider(c, held ?: rest.value, held != null) })
        Box(Modifier.padding(top = 10.dp).settingsRow(t.label, close = true), contentAlignment = Alignment.Center) { SoundWord(t.label, c.ink, small = small) }
    }
}

private fun DrawScope.slider(c: SoundColours, at: Float, held: Boolean) {
    val x = size.width / 2; val r = THUMB.toPx(); val w = 12.dp.toPx()
    val y = r + (size.height - 2 * r) * at
    val zero = size.height / 2
    drawRoundRect(c.track, Offset(x - w / 2, 0f), Size(w, size.height), CornerRadius(w / 2))
    // lit from 0 to the thumb: how much more, or how much less
    if (kotlin.math.abs(y - zero) > 1f) drawRoundRect(c.fill, Offset(x - w / 2, minOf(y, zero)), Size(w, kotlin.math.abs(y - zero)), CornerRadius(w / 2))
    if (held) drawCircle(c.fill, r + 9.dp.toPx(), Offset(x, y), alpha = .35f)
    drawCircle(c.fill, r + 3.dp.toPx(), Offset(x, y))
    drawCircle(c.thumb, r - 1.dp.toPx(), Offset(x, y))
}

// ---- where it plays ----

/** The drawing's own measure, and where in it the middles of the front seats and of the back seats are: from there to there the point goes. */
private object Cabin {
    const val W = 360f; const val H = 400f
    const val LEFT = 108f; const val RIGHT = 252f
    const val FRONT = 150f; const val BACK = 304f
}

/**
 * The car's inside from above with a point in it: the sound plays where the point is. A tap puts it there, a finger drags it; it
 * stands on a seat for "Driver" and "Passenger" and in the middle for everyone. [rhd]: the wheel is on the right.
 */
@Composable
internal fun SoundPlace(at: Place, rhd: Boolean, modifier: Modifier = Modifier, onMove: (Place) -> Unit, onEnd: (Place) -> Unit) {
    val c = soundColours()
    val move by rememberUpdatedState(onMove)
    val end by rememberUpdatedState(onEnd)
    val now by rememberUpdatedState(at)
    var held by remember { mutableStateOf<Offset?>(null) }
    val spec = if (slides()) tween<Float>(220) else snap()
    val x = animateFloatAsState(SoundRules.across(at, rhd), spec, label = "across")
    val y = animateFloatAsState(SoundRules.down(at), spec, label = "down")
    val shell = remember { shell() }
    Box(modifier.fillMaxWidth().clip(panel()).background(c.ground)
        .pointerInput(rhd) {
            fun s() = size.height / Cabin.H
            fun point() = Offset(size.width / 2f + (Cabin.LEFT - Cabin.W / 2 + (Cabin.RIGHT - Cabin.LEFT) * SoundRules.across(now, rhd)) * s(), (Cabin.FRONT + (Cabin.BACK - Cabin.FRONT) * SoundRules.down(now)) * s())
            fun way(p: Offset) = Offset((((p.x - size.width / 2f) / s() + Cabin.W / 2 - Cabin.LEFT) / (Cabin.RIGHT - Cabin.LEFT)).coerceIn(0f, 1f), ((p.y / s() - Cabin.FRONT) / (Cabin.BACK - Cabin.FRONT)).coerceIn(0f, 1f))
            fun place(w: Offset) = SoundRules.placeAt(w.x, w.y, rhd)
            var last: Place? = null
            var off: Offset? = null
            thumb(on = { (it - point()).getDistance() < GRAB.toPx() }, pull = { it.getDistance() },
                go = { p, has ->
                    val w = way(p + (off ?: (if (has) point() - p else Offset.Zero).also { off = it })); val to = place(w)
                    held = Offset(if (to.side == 0) .5f else w.x, if (to.front == 0) .5f else w.y)
                    if (to != (last ?: now)) { last = to; move(to) }
                },
                end = { held = null; off = null; val to = last; last = null; if (to != null) end(to) },
                tap = { p -> place(way(p)).let { if (it != now) end(it) } })
        }
        .semantics {
            contentDescription = "Where it plays"
            stateDescription = SoundRules.words(at)
            fun by(side: Int, front: Int): () -> Boolean = { end(Place((now.side + side).coerceIn(SoundRules.LEVELS), (now.front + front).coerceIn(SoundRules.LEVELS))); true }
            customActions = listOf(CustomAccessibilityAction("More to the front", by(0, 2)), CustomAccessibilityAction("More to the back", by(0, -2)),
                CustomAccessibilityAction("More to the driver's side", by(-2, 0)), CustomAccessibilityAction("More to the passenger's side", by(2, 0)))
        }
        .drawBehind {
            val s = size.height / Cabin.H
            translate((size.width - Cabin.W * s) / 2, 0f) { scale(s, s, Offset.Zero) { cabin(c, rhd, shell) } }
        }) {
        // a layer of its own: the car isn't drawn again for every step of the point
        Spacer(Modifier.fillMaxSize().drawBehind {
            val s = size.height / Cabin.H
            val p = held ?: Offset(x.value, y.value)
            val left = (size.width - Cabin.W * s) / 2
            val i = Offset(Cabin.LEFT + (Cabin.RIGHT - Cabin.LEFT) * p.x, Cabin.FRONT + (Cabin.BACK - Cabin.FRONT) * p.y)
            // its light stays inside the car
            translate(left, 0f) { scale(s, s, Offset.Zero) { clipPath(shell) {
                drawCircle(Brush.radialGradient(0f to c.fill.copy(alpha = .62f), .45f to c.fill.copy(alpha = .26f), 1f to c.fill.copy(alpha = 0f), center = i, radius = HALO), HALO, i)
            } } }
            val o = Offset(left + i.x * s, i.y * s)
            val r = 17.dp.toPx()
            if (held != null) drawCircle(c.fill, r + 9.dp.toPx(), o, alpha = .4f)
            drawCircle(c.fill, r + 3.dp.toPx(), o)
            drawCircle(c.thumb, r - 1.dp.toPx(), o)
        })
    }
}

private const val HALO = 128f
/** The car's outline, in the drawing's own measure. */
private fun shell() = Path().apply {
    moveTo(52f, 400f); cubicTo(30f, 330f, 34f, 120f, 62f, 46f); cubicTo(84f, 8f, 140f, 0f, 180f, 0f)
    cubicTo(220f, 0f, 276f, 8f, 298f, 46f); cubicTo(326f, 120f, 330f, 330f, 308f, 400f); close()
}

/** The inside of the car, front up, 360 x 400: only what tells the places apart, so that the point stays the brightest thing on it. */
private fun DrawScope.cabin(c: SoundColours, rhd: Boolean, shell: Path) {
    drawPath(shell, c.floor)
    drawPath(shell, c.line, style = Stroke(2f))
    val glass = Path().apply { moveTo(72f, 58f); quadraticBezierTo(180f, -8f, 288f, 58f); lineTo(270f, 84f); quadraticBezierTo(180f, 44f, 90f, 84f); close() }
    drawPath(glass, c.glass)
    fun box(x: Float, y: Float, w: Float, h: Float, r: Float, colour: Color = c.seat) = drawRoundRect(colour, Offset(x, y), Size(w, h), CornerRadius(r))
    // the seats: where one sits, the back, and the rest for the head
    for (m in listOf(Cabin.LEFT, Cabin.RIGHT)) {
        box(m - 42f, 116f, 84f, 66f, 20f); box(m - 45f, 176f, 90f, 28f, 13f, c.seam); box(m - 20f, 200f, 40f, 13f, 6.5f, c.seam)
    }
    box(167f, 104f, 26f, 104f, 11f, c.glass)
    box(62f, 268f, 236f, 66f, 20f); box(58f, 328f, 244f, 28f, 13f, c.seam)
    for (m in listOf(Cabin.LEFT - 4f, 180f, Cabin.RIGHT + 4f)) box(m - 20f, 352f, 40f, 13f, 6.5f, c.seam)
    for (m in listOf(142f, 218f)) drawLine(c.floor, Offset(m, 276f), Offset(m, 326f), 2.5f, StrokeCap.Round)
    // the wheel says which side is the driver's
    val wheel = Offset(if (rhd) Cabin.RIGHT else Cabin.LEFT, 96f)
    drawOval(c.ink, wheel - Offset(27f, 13f), Size(54f, 26f), alpha = .8f, style = Stroke(5f))
    drawLine(c.ink, wheel - Offset(24f, 0f), wheel + Offset(24f, 0f), 4f, StrokeCap.Round, alpha = .8f)
}

// ---- choices and keys ----

/** One of a few, large enough for the car in every look: the car's own pill on OV Oops, as wide as what stands beside it, else chips. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SoundChoices(options: List<String>, selected: Int?, modifier: Modifier = Modifier, onPick: (Int) -> Unit) {
    if (Stock.on) { StockChoices(options, setOfNotNull(selected), modifier, fills = true, onPick = onPick); return }
    BoxWithConstraints(modifier) {
        // five stand in one row or three and two, never four and one
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp), maxItemsInEachRow = if (maxWidth >= 640.dp) options.size else 3) {
            options.forEachIndexed { i, text -> ChoiceChip(text, i == selected, role = Role.RadioButton) { onPick(i) } }
        }
    }
}

/**
 * A key that does something only while a finger holds it: [onHold] true, and false whatever way the touch ends. It says [text],
 * and [now] while it is [held]; it stays as wide as the longer of the two, so that nothing beside it moves.
 */
@Composable
internal fun HoldKey(text: String, now: String, held: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, onHold: (Boolean) -> Unit) {
    val hold by rememberUpdatedState(onHold)
    val on by rememberUpdatedState(held)
    val stock = Stock.on
    val fill = if (stock) Stock.colours.let { if (held) it.on else it.secondary } else if (held) NovaColors.Cyan else NovaColors.haze(0x24)
    val ink = if (stock) Stock.colours.let { if (held) it.onKey else it.onSecondary } else if (held) NovaColors.OnCyan else NovaColors.Ink
    KeyFace(fill, modifier.alpha(if (enabled || held) 1f else .45f), {
        pointerInput(enabled) {
            if (!enabled && !on) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                try { hold(true); drag(down.id) { it.consume() } } finally { hold(false) }
            }
        }.semantics(mergeDescendants = true) { role = Role.Button; onClick(if (held) now else text) { if (enabled || on) hold(!on); true } }
    }) {
        KeyWord(if (held) now else text, ink)
        KeyWord(if (held) text else now, ink, Modifier.alpha(0f).clearAndSetSemantics { })
    }
}

/** The quieter key beside [HoldKey], for a tap: of the same shape and with the same word. */
@Composable
internal fun SoundKey(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    if (Stock.on) { StockButton(text, modifier, filled = false, enabled = enabled, onClick = onClick); return }
    KeyFace(NovaColors.haze(0x10), modifier.alpha(if (enabled) 1f else .45f), { press(enabled = enabled, onClick = onClick) }) { KeyWord(text, NovaColors.Ink.copy(alpha = .8f)) }
}

@Composable
private fun KeyFace(fill: Color, modifier: Modifier, touch: @Composable Modifier.() -> Modifier, words: @Composable () -> Unit) {
    // as high as OV Oops has its own keys, which are smaller in the one list of settings
    val small = Stock.on && LocalStockCompact.current
    Box(modifier.touch().heightIn(min = if (small) 60.dp else 70.dp).background(fill, if (Stock.on) RoundedCornerShape(35.dp) else PillShape).padding(horizontal = if (small) 26.dp else 30.dp, vertical = 8.dp), contentAlignment = Alignment.Center) { words() }
}

@Composable
private fun KeyWord(text: String, ink: Color, modifier: Modifier = Modifier) =
    if (Stock.on) StockWord(text, ink, modifier = modifier) else Text(text, modifier, color = ink, fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body, maxLines = 1)

/** A word on the drawings, in the look's own sizes. */
@Composable
private fun SoundWord(text: String, color: Color, large: Boolean = false, small: Boolean = false) {
    if (Stock.on) StockWord(text, color, if (large) StockType.Title else if (small) StockType.Small else StockType.Body)
    else Text(text, color = color, fontFamily = Body, fontWeight = if (large) FontWeight.SemiBold else FontWeight.Normal, fontSize = if (large) NovaType.Lead else if (small) NovaType.Secondary else NovaType.Body, textAlign = TextAlign.Center, maxLines = 1, softWrap = false)
}
