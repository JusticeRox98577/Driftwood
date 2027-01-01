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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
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
            Text(title, Modifier.rowSign(title), color = NovaColors.Ink, fontSize = NovaType.Body)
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

/** The driver's last colour for each [ColorLine], by its title: still there after "Theme" was used. In prefs "nova", for every look. */
private object LastColor {
    private fun prefs(c: android.content.Context) = c.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE)
    fun of(c: android.content.Context, title: String): Int? = prefs(c).getString("last $title", null)?.let(::parseHex)
    fun keep(c: android.content.Context, title: String, colour: Int) = prefs(c).edit().putString("last $title", hex(colour)).apply()
}

/**
 * A colour in one line: the driver's own or the look's ([theme]), side by side in one pill, each with the colour it gives. The driver's own puts
 * the last one back and opens the picker; "Choose" while there was none yet. [own]: the look's is on. [looks]: the whole look in a colour,
 * for the picture in the picker. [onDraft]: as the finger moves; [onPick]: as it is let go, null for the look's own.
 */
@Composable
internal fun ColorLine(title: String, now: Int, theme: Int, own: Boolean, ready: List<Int>, looks: (Int) -> NovaLook, modifier: Modifier = Modifier, onDraft: (Int) -> Unit = {}, page: Boolean = false, onPick: (Int?) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var open by remember { mutableStateOf(false) }
    // the one that is on, or the one that was
    val mine = if (own) remember(title) { LastColor.of(context, title) } else now
    OneLine(title, modifier, page = page) {
        Row(Modifier.background(if (Stock.on) Stock.colours.ground else NovaColors.haze(0x1A), PILL).edge(1.dp, NovaColors.Edge, PILL).padding(5.dp), verticalAlignment = Alignment.CenterVertically) {
            ColorButton(mine?.let(::hex) ?: "Choose", mine, !own, title) { if (own && mine != null) onPick(mine); open = true }
            ColorButton("Theme", theme, own, title) { if (!own) { LastColor.keep(context, title, now); onPick(null) } }
        }
    }
    if (open) NovaAlertDialog(onDismissRequest = { open = false }, title = { Text(title) }, text = { AsDriven { ColorPicker(now, ready, looks, onDraft, onPick) } },
        confirmButton = { OutlinedButton(onClick = { open = false }) { Text("Done") } })
}

private val PILL = RoundedCornerShape(35.dp)

/** One of the two: filled with [colour] while it is [on], a dot of it while it is not (null: every colour, there is none yet). */
@Composable
private fun ColorButton(text: String, colour: Int?, on: Boolean, title: String, onClick: () -> Unit) {
    val fill = colour?.let(::rgb) ?: Color.Transparent
    val spoken = "${Lang.t(title)}, ${Lang.t(text)}"
    Row(Modifier.press(role = Role.RadioButton, onClick = onClick).semantics { contentDescription = spoken; selected = on }.heightIn(min = 54.dp)
        .then(if (on) Modifier.background(fill, PILL).edge(1.dp, NovaColors.Dim, PILL) else Modifier).padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!on) Box(Modifier.size(24.dp).then(if (colour == null) Modifier.background(Brush.sweepGradient(RAINBOW), CircleShape) else Modifier.background(fill, CircleShape)).edge(1.dp, NovaColors.Dim, CircleShape))
        Text(text, color = if (on) readable(fill) else NovaColors.Ink, fontSize = NovaType.Body, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
    }
}

private val RAINBOW = listOf(0xFF4343, 0xF2C14E, 0x5CD65C, 0x4DD0E1, 0x5B7CFF, 0xE05CFF, 0xFF4343).map(::rgb)

/** White as long as it reads well, as on the app's own buttons. */
private fun readable(on: Color) = if (contrast(Color.White, on) >= 3.0) Color.White else Color.Black

/** The picker: the look as the colour makes it, a wheel for the colour, a slider for how bright it is, its code, and ready ones. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColorPicker(now: Int, ready: List<Int>, looks: (Int) -> NovaLook, onDraft: (Int) -> Unit, onPick: (Int) -> Unit) {
    // hue and strength are kept here: black and white have none of their own to go back to
    var at by remember { mutableStateOf(Hsv.of(now)) }
    LaunchedEffect(now) { if (at.rgb() != now) at = Hsv.of(now) }
    val move: (Hsv) -> Unit = { at = it; onDraft(it.rgb()) }
    Column(Modifier.fillMaxWidth()) {
        val look = looks(at.rgb())
        ThemeMiniature(look, Modifier.align(Alignment.CenterHorizontally).padding(bottom = 18.dp).width(330.dp).height(195.dp).edge(1.dp, NovaColors.Dim, miniFrame(look)))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            ColorWheel(at, 200.dp, move) { onPick(at.rgb()) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Brightness", color = NovaColors.Muted, fontSize = NovaType.Label)
                BrightnessBar(at, { move(at.copy(v = it)) }) { onPick(at.rgb()) }
                var code by remember(now) { mutableStateOf(hex(now)) }
                OutlinedTextField(value = code, onValueChange = { v -> code = v.take(7); parseHex(code)?.let { if (it != now) onPick(it) } }, singleLine = true,
                    label = { Text("Color code") }, modifier = Modifier.fillMaxWidth())
            }
        }
        FlowRow(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (c in ready) Box(Modifier.size(52.dp).press(role = Role.RadioButton) { onPick(c) }
                .semantics { contentDescription = "Color ${hex(c)}"; selected = c == now }
                .edge(if (c == now) 3.dp else 1.dp, if (c == now) NovaColors.Ink else NovaColors.Dim, CircleShape).padding(if (c == now) 6.dp else 1.dp).background(rgb(c), CircleShape))
        }
    }
}

/** How bright the colour is: a bar from black to the colour at its brightest, so each place on it is what it gives. */
@Composable
private fun BrightnessBar(at: Hsv, onMove: (Float) -> Unit, onEnd: () -> Unit) {
    val move by rememberUpdatedState(onMove); val end by rememberUpdatedState(onEnd)
    val edge = NovaColors.Dim
    Canvas(Modifier.fillMaxWidth().height(52.dp).semantics {
        contentDescription = Lang.t("Brightness")
        progressBarRangeInfo = androidx.compose.ui.semantics.ProgressBarRangeInfo(at.v, 0f..1f)
        setProgress { move(it.coerceIn(0f, 1f)); end(); true }
    }.pointerInput(Unit) {
        awaitEachGesture {
            val k = 20.dp.toPx()
            fun to(x: Float) = move(((x - k) / (size.width - 2 * k)).coerceIn(0f, 1f))
            val down = awaitFirstDown(); down.consume(); to(down.position.x)
            drag(down.id) { it.consume(); to(it.position.x) }
            end()
        }
    }) {
        val k = 20.dp.toPx(); val h = 28.dp.toPx(); val top = (size.height - h) / 2
        val round = androidx.compose.ui.geometry.CornerRadius(h / 2); val bar = androidx.compose.ui.geometry.Size(size.width, h)
        drawRoundRect(Brush.horizontalGradient(listOf(Color.Black, rgb(at.copy(v = 1f).rgb())), startX = k, endX = size.width - k), Offset(0f, top), bar, round)
        drawRoundRect(edge, Offset(0f, top), bar, round, style = Stroke(1.dp.toPx()))
        val p = Offset(k + at.v * (size.width - 2 * k), center.y)
        drawCircle(rgb(at.rgb()), k - 3.dp.toPx(), p)
        drawCircle(Color.Black, k - 1.5.dp.toPx(), p, style = Stroke(1.5.dp.toPx()))
        drawCircle(Color.White, k - 3.dp.toPx(), p, style = Stroke(3.dp.toPx()))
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
