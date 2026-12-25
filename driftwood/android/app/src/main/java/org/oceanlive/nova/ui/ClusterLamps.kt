package org.oceanlive.nova.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.oceanlive.nova.cluster.Area
import org.oceanlive.nova.cluster.ClusterPlaces
import org.oceanlive.nova.cluster.ClusterPlaces.Companion.FLAT_ARROW
import org.oceanlive.nova.cluster.ClusterPlaces.Companion.FLAT_BEAM
import org.oceanlive.nova.cluster.ClusterPlaces.Companion.FLAT_LAMP
import org.oceanlive.nova.cluster.ClusterPlaces.Companion.FLAT_WORD
import org.oceanlive.nova.cluster.ClusterView
import org.oceanlive.nova.cluster.FlashGround
import org.oceanlive.nova.cluster.Telltale
import org.oceanlive.nova.cluster.Telltales
import org.oceanlive.nova.cluster.WarningWords

/*
 * The driver display's lights: every one in its own place, in its own colour, on its own dark ground, whatever the look,
 * the layout or the hour (cluster/Telltales.kt, cluster/ClusterLayouts.kt). A light that is off isn't there; one that can't be
 * read shows a dash in its place, so it never passes for off.
 */

/** Words on the lights' ground. */
internal val LampInk = Color.White
private val LampQuiet = Color(0xFFB5B6BD)

/** Puts [content] into [a], in units (one dp here). */
@Composable
internal fun BoxScope.At(a: Area, modifier: Modifier = Modifier, align: Alignment = Alignment.Center, content: @Composable BoxScope.() -> Unit) =
    Box(Modifier.align(Alignment.TopStart).offset(a.x.dp, a.y.dp).size(a.w.dp, a.h.dp).then(modifier), contentAlignment = align, content = content)

/** The band along the top: the arrows at its ends, the lights between them, the words and the driver's own lights under them. */
@Composable
internal fun BoxScope.LampBand(view: ClusterView, p: ClusterPlaces, check: Boolean) {
    val band = p.band ?: return FlatLamps(view, p, check, LocalBoardInk.current)
    val blink = rememberBlink(view.blinking.isNotEmpty() && !check)
    At(band, Modifier.background(LampGround, RoundedCornerShape(20.dp)).semantics { contentDescription = "Warning lights" }) {}
    At(p.left) { Arrow(Telltale.TURN_LEFT, view.turnLeft || check, Telltale.TURN_LEFT in view.unread, p.left.h.dp) }
    At(p.right) { Arrow(Telltale.TURN_RIGHT, view.turnRight || check, Telltale.TURN_RIGHT in view.unread, p.right.h.dp) }
    for ((t, a) in p.lamps) At(a) { if (check || blink || t !in view.blinking) Lamp(t, check || t in view.lights, t in view.unread, a, p.lampSize.dp) }
    for ((t, a) in p.extra) if (t in view.lights) At(a) { TelltaleIcon(t, a.h.dp) }
    At(p.words, align = Alignment.CenterStart) { WarningLine(view, check) }
}

/**
 * The lights round the speed on the car's flat display, each in its own place. A dark one isn't there at all, an arrow as
 * little as any other (FMVSS 101, S5.3.1(e)). By day a lit light brings its dark ground with it, which its colour is made for;
 * an arrow's stays between its flashes, so that nothing but the arrow itself blinks. One that can't be read is only a dash.
 */
@Composable
private fun BoxScope.FlatLamps(view: ClusterView, p: ClusterPlaces, check: Boolean, ink: BoardInk) {
    val dark = Modifier.background(LampGround, RoundedCornerShape(10.dp))
    val dash = if (ink.light) ink.quiet else LampQuiet
    for ((t, a, on) in listOf(Triple(Telltale.TURN_LEFT, p.left, view.turnLeft), Triple(Telltale.TURN_RIGHT, p.right, view.turnRight))) {
        val lit = on || check
        if (rememberFlashGround(lit)) At(a, dark) { if (lit) TelltaleIcon(t, FLAT_ARROW.dp, Modifier.requiredSize(FLAT_ARROW.dp), glow = false) }
        else if (t in view.unread) At(a) { Unread(t, FLAT_LAMP.dp, dash) }
    }
    val blink = rememberBlink(view.blinking.isNotEmpty() && !check)
    for ((t, a) in p.lamps) {
        if (check || t in view.lights) At(a, dark) { if (check || blink || t !in view.blinking) FlatLamp(t) }
        else if (t in view.unread) At(a) { Unread(t, FLAT_LAMP.dp, dash) }
    }
    // "Charging" and the bolt say already that the plug is in
    val own = if (p.parts[ClusterPlaces.Part.GOAL] != null) view.lights - Telltale.CHARGE_PORT else view.lights
    for ((t, a) in p.extras(own, view.gear != null)) At(a, dark) { TelltaleIcon(t, a.h.dp, glow = false) }
    val ways = remember(view.lights, view.unread, check) { if (check) emptyList() else WarningWords.ways(view.lights, view.unread) }
    if (check || ways.first().text.isNotEmpty()) At(p.words) { WordsThatFit(ways, p.words.w, ink) }
}

/** Whether an arrow's dark ground is there ([FlashGround]). */
@Composable
private fun rememberFlashGround(lit: Boolean): Boolean {
    val ground = remember { FlashGround() }
    var kept by remember { mutableStateOf(false) }
    LaunchedEffect(lit) {
        kept = ground.update(lit, SystemClock.elapsedRealtime())
        while (!lit && kept) { delay(100); kept = ground.update(false, SystemClock.elapsedRealtime()) }
    }
    return lit || kept
}

/**
 * The one light that blinks by our hand: the tires', while the car says that its pressure warning itself has a fault, as the
 * rules ask (FMVSS 138, S4.4(c)(2)). Once a second, until the car says "lit". A picture that stands still shows it lit.
 */
@Composable
private fun rememberBlink(any: Boolean): Boolean {
    var lit by remember(any) { mutableStateOf(true) }
    if (any && LocalNow.current == null) LaunchedEffect(Unit) { while (true) { delay(500); lit = !lit } }
    return lit
}

@Composable
private fun BoxScope.FlatLamp(t: Telltale) {
    val word = when (t) { Telltale.BRAKE_FAULT -> "BRAKE"; Telltale.PARK_BRAKE -> "PARK"; Telltale.ABS_FAULT -> "ABS"; else -> null }
    if (t == Telltale.HIGH_BEAM) { TelltaleIcon(t, FLAT_BEAM.dp, Modifier.requiredSize(FLAT_BEAM.dp), glow = false); return }
    if (word == null) { TelltaleIcon(t, FLAT_LAMP.dp, glow = false); return }
    val c = t.color.color()
    Row(Modifier.fillMaxSize().padding(horizontal = if (t == Telltale.ABS_FAULT) 0.dp else 3.dp).semantics { contentDescription = t.label }, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (t == Telltale.ABS_FAULT) Arrangement.Center else Arrangement.spacedBy(3.dp)) {
        if (t != Telltale.ABS_FAULT) TelltaleIcon(t, 34.dp, glow = false)
        // the same letters in every look: their height is what the rules measure
        Text(word, Modifier.offset(y = (-2).dp), color = c, fontFamily = NunitoSans, fontWeight = FontWeight.Bold, fontSize = FLAT_WORD.sp, letterSpacing = 0.sp, lineHeight = FLAT_LAMP.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
    }
    if (t == Telltale.ABS_FAULT) Brackets(c)
}

/**
 * The warnings in words, on one line that is only as wide as the middle ([room]): the first of [ways] that fits, red ones
 * first, the rest counted. Each is laid out as it will be drawn and measured then, so none that is chosen is ever cut. [ways]
 * empty: the check of the lights. By day the dark ground belongs to the lights' colours only. [chosen]: for the tests.
 */
@Composable
internal fun WordsThatFit(ways: List<WarningWords.Line>, room: Float, ink: BoardInk, chosen: (WarningWords.Line, Float) -> Unit = { _, _ -> }) =
    SubcomposeLayout { limits ->
        val most = room.dp.roundToPx()
        val free = Constraints(maxHeight = limits.maxHeight)
        var got = ways.indices.firstNotNullOfOrNull { i -> subcompose(i) { FlatWords(ways[i], ink) }.first().measure(free).takeIf { it.width <= most }?.let { i to it } }
        if (got == null) got = -1 to subcompose(-1) { ways.lastOrNull()?.let { FlatWords(it, ink) } ?: FlatWords(null, ink) }.first().measure(free.copy(maxWidth = most))
        ways.getOrNull(got.first)?.let { chosen(it, got.second.width / density) }
        layout(got.second.width, got.second.height) { got.second.place(0, 0) }
    }

/** One line of words on the flat display; null: the check of the lights. */
@Composable
private fun FlatWords(line: WarningWords.Line?, ink: BoardInk) {
    val coloured = line == null || line.words.isNotEmpty()
    Box(Modifier.background(if (coloured) LampGround else Color.Transparent, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp).height(34.dp), contentAlignment = Alignment.Center) {
        if (line == null) Say("Checking the lights", LampInk, WORDS, FontWeight.Bold)
        else Words(line, WORDS.sp, false, NunitoSans, FontWeight.Bold, quiet = if (!coloured && ink.light) ink.quiet else LampQuiet)
    }
}

/** The warnings' words on the flat display. */
private const val WORDS = 24f

/**
 * A turn signal: lit while the car's own lamp is lit and dark while that is, so it blinks with the car and shows a lamp that
 * has failed the way the car means it (FMVSS 108, S9.3). No blinking of our own.
 */
@Composable
internal fun Arrow(t: Telltale, on: Boolean, unread: Boolean, size: Dp) {
    if (on) TelltaleIcon(t, size) else if (unread) Unread(t, size)
}

@Composable
private fun BoxScope.Lamp(t: Telltale, on: Boolean, unread: Boolean, a: Area, size: Dp) {
    if (!on) { if (unread) Unread(t, size); return }
    if (ClusterPlaces.wide(t) == 1f) { TelltaleIcon(t, size); return }
    // brakes, parking brake and ABS: the US rules want the word, big enough to read (FMVSS 101, 135)
    val word = when (t) { Telltale.BRAKE_FAULT -> "BRAKE"; Telltale.PARK_BRAKE -> "PARK"; else -> "ABS" }
    val c = t.color.color()
    val text = (size.value * .683f).sp
    Row(Modifier.fillMaxSize().semantics { contentDescription = t.label }, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (t == Telltale.ABS_FAULT) Arrangement.Center else Arrangement.SpaceBetween) {
        if (t != Telltale.ABS_FAULT) TelltaleIcon(t, size)
        Text(word, color = c, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = text, lineHeight = text, maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
    }
    if (t == Telltale.ABS_FAULT) Brackets(c)
}

/** The two brackets round the ABS. */
@Composable
private fun Brackets(c: Color) = Box(Modifier.fillMaxSize().drawBehind {
    val w = 1.8f * size.height / 24f; val r = size.height * .98f
    drawArc(c, 148f, 64f, false, Offset(w, (size.height - r) / 2), Size(r, r), style = Stroke(w, cap = StrokeCap.Round))
    drawArc(c, -32f, 64f, false, Offset(size.width - r - w, (size.height - r) / 2), Size(r, r), style = Stroke(w, cap = StrokeCap.Round))
})

/** A light nothing is read for: a dash, as a missing number has. */
@Composable
private fun Unread(t: Telltale, size: Dp, color: Color = LampQuiet) = Box(Modifier.size(size).semantics { contentDescription = "${t.label}: can't be read" }.drawBehind {
    val w = this.size.width * .4f; val h = 3.dp.toPx()
    drawRoundRect(color, Offset((this.size.width - w) / 2, (this.size.height - h) / 2), Size(w, h), CornerRadius(h / 2))
})

/** What the lit warnings are, in words, and what can't be read. */
@Composable
internal fun WarningLine(view: ClusterView, check: Boolean, small: Boolean = false) {
    val size = if (small) 18.sp else 24.sp
    if (check) { Text("Checking the lights", color = LampInk, fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = size, maxLines = 1); return }
    val line = WarningWords.of(view.lights, view.unread)
    if (line.text.isNotEmpty()) Words(line, size, small)
}

@Composable
private fun Words(line: WarningWords.Line, size: TextUnit, small: Boolean, font: FontFamily = Body, weight: FontWeight = FontWeight.SemiBold, quiet: Color = LampQuiet) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (small) 8.dp else 10.dp),
        modifier = Modifier.semantics { contentDescription = line.text }) {
        for ((i, w) in line.words.withIndex()) {
            Box(Modifier.padding(start = if (i > 0) (if (small) 6.dp else 20.dp) else 0.dp, end = if (small) 0.dp else 4.dp)) { Dot(w.color.color(), if (small) 9.dp else 12.dp) }
            Text(w.text, color = LampInk, fontFamily = font, fontWeight = weight, fontSize = size, letterSpacing = 0.sp, maxLines = 1, softWrap = false)
        }
        if (line.more > 0) Text("+ ${line.more} more", color = LampInk, fontFamily = font, fontWeight = weight, fontSize = size, letterSpacing = 0.sp, maxLines = 1, softWrap = false)
        line.unread?.let { Text(it, color = quiet, fontFamily = font, fontSize = size, letterSpacing = 0.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
    }
}

/**
 * The lights of Driftwood's first driver display (ui/ClusterScreen.kt): one row between its arrows, each in its own place
 * while the display is as wide as the car's, else only the lit ones side by side.
 */
@Composable
internal fun LampRow(view: ClusterView, size: Dp, modifier: Modifier = Modifier) = BoxWithConstraints(modifier.fillMaxHeight(), contentAlignment = Alignment.Center) {
    val all = ClusterPlaces.ORDER + Telltales.OPTIONAL
    if (maxWidth / all.size >= size + 2.dp) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        for (t in all) Box(Modifier.size(size)) { if (t in view.lights) TelltaleIcon(t, size) else if (t in view.unread) Unread(t, size) }
    } else {
        val lit = all.filter { it in view.lights }
        val gap = if (lit.size < 2) 0.dp else ((maxWidth - size * lit.size) / (lit.size - 1)).coerceIn(0.dp, 14.dp)
        Row(Modifier.height(size), horizontalArrangement = Arrangement.spacedBy(gap)) { for (t in lit) TelltaleIcon(t, size) }
    }
}
