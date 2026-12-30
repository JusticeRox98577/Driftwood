package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import org.oceanlive.nova.ui.kit.OutlinedButton

/*
 * One line for one setting: its name at the left, its control at the right. A choice of many is a button with what is chosen
 * on it, which opens the list; a colour is a button with the colour on it, which opens the picker, and "Theme" beside it.
 */

/** A setting's name and its [control] in one row, in every look ([Beside]). [page]: on a first view of OV Oops, with the big name. */
@Composable
internal fun OneLine(title: String, modifier: Modifier = Modifier, line: String? = null, page: Boolean = false, control: @Composable () -> Unit) {
    if (Stock.on) StockSettingAs(title, title, line, page, control = control)
    else Beside(modifier.fillMaxWidth().settingsRow(title), alone = line == null || title in PLAIN_NAMES, {
        androidx.compose.foundation.layout.Column {
            Text(title, color = NovaColors.Ink, fontSize = NovaType.Body)
            if (line != null && title !in PLAIN_NAMES) Text(line, color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
    }, control)
}

/** One of many: the button says which, and opens the list of all. [fonts]: each in its own. */
@Composable
internal fun SettingDrop(title: String, options: List<String>, selected: Int?, modifier: Modifier = Modifier, line: String? = null, fonts: List<FontFamily>? = null, onPick: (Int) -> Unit) =
    OneLine(title, modifier, line) { DropButton(title, options, selected, fonts, onPick = onPick) }

/** The button of [SettingDrop] by itself, for a row with two of them. [title]: what TalkBack calls it. */
@Composable
internal fun DropButton(title: String, options: List<String>, selected: Int?, fonts: List<FontFamily>? = null, enabled: Boolean = true, onPick: (Int) -> Unit) {
    val now = selected?.let(options::getOrNull).orEmpty()
    Dropped(title, now, { Text(now, fontFamily = selected?.let { fonts?.getOrNull(it) }, maxLines = 1) }, enabled) { close -> DropList(options, selected, fonts) { close(); onPick(it) } }
}

/** A button with [now] on it and the arrow of a list; a tap opens [list], which gets what closes it. */
@Composable
internal fun Dropped(title: String, says: String, now: @Composable () -> Unit, enabled: Boolean = true, list: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    // under each other: in an overlay window the list is a card of its own there (NovaDropdownMenu)
    Column(horizontalAlignment = Alignment.End) {
        val spoken = "${Lang.t(title)}, ${Lang.t(says)}"
        OutlinedButton(onClick = { open = !open }, enabled = enabled, modifier = Modifier.semantics { contentDescription = spoken }) {
            now()
            Icon(NovaIcon.CHEVRON_RIGHT, LocalContentColor.current, 18.dp, Modifier.padding(start = 8.dp).rotate(90f))
        }
        NovaDropdownMenu(expanded = open, onDismissRequest = { open = false }) { list { open = false } }
    }
}

/** What the list of [DropButton] holds. */
@Composable
internal fun DropList(options: List<String>, selected: Int?, fonts: List<FontFamily>? = null, onPick: (Int) -> Unit) {
    options.forEachIndexed { i, o ->
        DropdownMenuItem(modifier = Modifier.widthIn(min = 220.dp).semantics { this.selected = i == selected }.background(if (i == selected) NovaColors.CyanSoft else Color.Transparent),
            text = { Text(o, fontFamily = fonts?.getOrNull(i), fontSize = NovaType.Body, fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Normal, color = NovaColors.Ink) }, onClick = { onPick(i) })
    }
}

/**
 * A colour in one line: the colour itself, which opens the picker, and "Theme" for the look's own. [own]: that one is on.
 * [onDraft]: as the finger moves; [onPick]: as it is let go, null for the look's own.
 */
@Composable
internal fun ColorLine(title: String, now: Int, own: Boolean, ready: List<Int>, modifier: Modifier = Modifier, onDraft: (Int) -> Unit = {}, page: Boolean = false, onPick: (Int?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OneLine(title, modifier, page = page) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val spoken = "${Lang.t(title)}, ${hex(now)}"
            val pill: @Composable (Modifier, @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) -> Unit = { m, c ->
                // grey on OV Oops: on the accent's own colour its swatch would be gone
                if (Stock.on) StockPill({ open = true }, m, filled = false, slim = true, content = c) else OutlinedButton(onClick = { open = true }, modifier = m, content = c)
            }
            pill(Modifier.semantics { contentDescription = spoken }) {
                Box(Modifier.size(28.dp).background(rgb(now), CircleShape).edge(2.dp, LocalContentColor.current, CircleShape))
                Text(hex(now), modifier = Modifier.padding(start = 12.dp), maxLines = 1)
            }
            ChoiceChip("Theme", own, role = Role.RadioButton) { if (!own) onPick(null) }
        }
    }
    if (open) NovaAlertDialog(onDismissRequest = { open = false }, title = { Text(title) }, text = { ColorPicker(now, ready, onDraft, onPick) },
        confirmButton = { OutlinedButton(onClick = { open = false }) { Text("Done") } })
}

/** The picker: a wheel for the colour, a slider for how bright it is, its code, and ready ones. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColorPicker(now: Int, ready: List<Int>, onDraft: (Int) -> Unit, onPick: (Int) -> Unit) {
    // hue and strength are kept here: black and white have none of their own to go back to
    var at by remember { mutableStateOf(Hsv.of(now)) }
    LaunchedEffect(now) { if (at.rgb() != now) at = Hsv.of(now) }
    val move: (Hsv) -> Unit = { at = it; onDraft(it.rgb()) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            ColorWheel(at, 200.dp, move) { onPick(at.rgb()) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Brightness", color = NovaColors.Muted, fontSize = NovaType.Label)
                Slide(at.v, 0f..1f, { move(at.copy(v = it)) }) { onPick(at.rgb()) }
                var code by remember(now) { mutableStateOf(hex(now)) }
                OutlinedTextField(value = code, onValueChange = { v -> code = v.take(7); parseHex(code)?.let { if (it != now) onPick(it) } }, singleLine = true,
                    label = { Text("Color code") }, modifier = Modifier.fillMaxWidth())
            }
        }
        FlowRow(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (c in ready) Box(Modifier.size(52.dp).press(role = Role.RadioButton) { onPick(c) }
                .semantics { contentDescription = "Color ${hex(c)}"; selected = c == now }
                .edge(if (c == now) 3.dp else 1.dp, if (c == now) NovaColors.Cyan else NovaColors.Dim, CircleShape).padding(6.dp).background(rgb(c), CircleShape))
        }
    }
}

/** Pure: the colour [x], [y] from the middle of a wheel of [radius]: the hue goes round it from the right, clockwise, and the strength from the middle out. A black one turns bright, or the wheel would do nothing. */
internal fun onWheel(from: Hsv, x: Float, y: Float, radius: Float): Hsv =
    Hsv(((Math.toDegrees(atan2(y, x).toDouble()).toFloat()) + 360f) % 360f, (hypot(x, y) / radius).coerceIn(0f, 1f), if (from.v < .05f) 1f else from.v)

@Composable
private fun ColorWheel(at: Hsv, size: Dp, onMove: (Hsv) -> Unit, onEnd: () -> Unit) {
    val now by rememberUpdatedState(at); val move by rememberUpdatedState(onMove); val end by rememberUpdatedState(onEnd)
    val hues = remember { (0..6).map { rgb(Hsv(it * 60f % 360f, 1f, 1f).rgb()) } }
    Canvas(Modifier.size(size).semantics { contentDescription = "Color wheel" }.pointerInput(Unit) {
        awaitEachGesture {
            val r = min(this.size.width, this.size.height) / 2f
            fun to(p: Offset) = move(onWheel(now, p.x - r, p.y - r, r))
            val down = awaitFirstDown(); down.consume(); to(down.position)
            drag(down.id) { it.consume(); to(it.position) }
            end()
        }
    }) {
        val r = this.size.minDimension / 2f
        drawCircle(Brush.sweepGradient(hues, center), r)
        drawCircle(Brush.radialGradient(0f to Color.White, 1f to Color.White.copy(alpha = 0f), center = center, radius = r), r)
        val a = Math.toRadians(at.h.toDouble()); val d = at.s * r
        val p = Offset(center.x + (cos(a) * d).toFloat(), center.y + (sin(a) * d).toFloat())
        val k = 13.dp.toPx()
        drawCircle(rgb(at.rgb()), k, p)
        drawCircle(Color.Black, k + 1.5.dp.toPx(), p, style = Stroke(1.5.dp.toPx()))
        drawCircle(Color.White, k, p, style = Stroke(3.dp.toPx()))
    }
}

/** A setting that slides, in one line. */
@Composable
internal fun SlideLine(title: String, value: Float, range: ClosedFloatingPointRange<Float>, modifier: Modifier = Modifier, onMove: (Float) -> Unit, onEnd: () -> Unit) =
    OneLine(title, modifier) { Box(Modifier.width(380.dp)) { Slide(value, range, onMove, onEnd) } }

/** A slider that says what it is at while it moves, and once more when it is let go. */
@Composable
internal fun Slide(value: Float, range: ClosedFloatingPointRange<Float>, onMove: (Float) -> Unit, onEnd: () -> Unit) {
    val end by rememberUpdatedState(onEnd)
    org.oceanlive.nova.ui.kit.Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onMove, modifier = Modifier.fillMaxWidth(), valueRange = range, onValueChangeFinished = { end() })
}
