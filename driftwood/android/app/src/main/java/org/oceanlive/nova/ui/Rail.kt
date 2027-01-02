package org.oceanlive.nova.ui

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Prefs
import kotlin.math.roundToInt

/*
 * The redesign's frame (design canvas Rail.dc.html): a tall dock of the five spaces on the left with the climate
 * strip pinned at its foot (ui/DockStrip.kt: Climate and Shortcuts pages), the space's segments as chips at the top of
 * the page, and a bottom bar with the same five spaces and the strip when the screen is turned to portrait.
 */

/** The dock's colours: Driftwood's Deep sea dock with a Shell key for the open space; the other looks their own. */
internal class DockColours(val ground: Color, val key: Color, val onKey: Color, val idle: Color, val well: Color, val button: Color, val onWell: Color, val label: Color)

@Composable
private fun dockColours(): DockColours {
    val look = LocalNovaLook.current
    return if (look.scenery) {
        val night = !look.palette.light
        DockColours(
            ground = if (night) Color(0xFF0A3347) else DEEP_SEA, key = SHELL, onKey = DEEP_SEA, idle = Color(0xFFD6ECEE),
            well = if (night) Color(0xFF062A3A) else Color(0xFF083D54), button = Color(0xFF145068), onWell = SHELL, label = Color(0xFFCFE7EA),
        )
    } else DockColours(
        ground = NovaColors.Dock, key = NovaColors.Cyan, onKey = NovaColors.OnCyan, idle = NovaColors.Muted,
        well = NovaColors.haze(0x14), button = NovaColors.haze(0x1F), onWell = NovaColors.Ink, label = NovaColors.Muted,
    )
}

/**
 * The tall dock (landscape): the Driftwood mark, a key per [spaces] with its name, the open [space] lit, and the climate
 * strip at the foot (its sizes: [RailSizes], DockStripLogic.kt).
 */
@Composable
fun SpaceRail(space: Space, spaces: List<Space>, modifier: Modifier = Modifier, onPick: (Space) -> Unit) {
    val c = dockColours()
    val look = LocalNovaLook.current
    BoxWithConstraints(modifier.dockGround(c, if (look.scenery) androidx.compose.ui.graphics.RectangleShape else rounded(30.dp))) {
        val stripOn = rememberDockStripOn()
        val z = RailSizes.of(maxHeight.value, spaces.size, strip = stripOn)
        Column(Modifier.fillMaxHeight().fillMaxWidth().padding(vertical = if (z.logo) 18.dp else 8.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (z.logo) {
                DriftwoodMark(44.dp, Modifier.semantics { contentDescription = "Driftwood" })
                Spacer(Modifier.height(14.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(z.gap.dp)) {
                for (s in spaces) SpaceKey(s, s == space, c, Modifier.fillMaxWidth().height(z.key.dp), z.icon.dp, labels = true) { onPick(s) }
            }
            Spacer(Modifier.weight(1f))
            if (z.slots > 0) DockStrip(c, z.slots, across = false, Modifier.fillMaxWidth())
        }
    }
}

/**
 * The bottom bar (portrait): the five spaces across, then the climate strip ([BarSizes] fits its buttons to the
 * width). [rhd]: the bar runs the other way, Home nearest the driver and the strip at the far end.
 */
@Composable
fun SpaceBar(space: Space, spaces: List<Space>, rhd: Boolean, modifier: Modifier = Modifier, onPick: (Space) -> Unit) {
    val c = dockColours()
    val keys = if (rhd) spaces.reversed() else spaces
    BoxWithConstraints(modifier.dockGround(c, rounded(30.dp)).padding(10.dp)) {
        val stripOn = rememberDockStripOn()
        val z = BarSizes.of(maxWidth.value, spaces.size, strip = stripOn)
        Row(Modifier.fillMaxWidth().height(72.dp), horizontalArrangement = Arrangement.spacedBy(BarSizes.KEY_GAP.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val strip: @Composable () -> Unit = { if (z.slots > 0) DockStrip(c, z.slots, across = true, Modifier.fillMaxHeight(), buttonWidth = z.button.dp) }
            if (rhd) strip()
            for (s in keys) SpaceKey(s, s == space, c, Modifier.weight(1f).fillMaxHeight(), 28.dp, labels = true) { onPick(s) }
            if (!rhd) strip()
        }
    }
}

/**
 * What the keys stand on: [usual] in every look, or the style a theme of the driver's own has ([NovaLook.ownDock]): a pill made
 * like the cards, a solid bar with a line round it, or a pill that floats on a glow of the accent.
 */
@Composable
private fun Modifier.dockGround(c: DockColours, usual: androidx.compose.ui.graphics.Shape): Modifier {
    val look = LocalNovaLook.current
    return when (look.ownDock) {
        null -> background(c.ground, usual)
        DockStyle.GLASS_PILL -> glass(look, CircleShape, c.ground)
        DockStyle.SOLID_BAR -> rounded(12.dp).let { background(c.ground.copy(alpha = 1f), it).edge(2.dp, NovaColors.EdgeHi, it) }
        DockStyle.FLOATING -> look.palette.accent.let { a -> edge(10.dp, a.copy(alpha = .22f), CircleShape).padding(5.dp).background(c.ground.copy(alpha = 1f), CircleShape).edge(2.dp, a.copy(alpha = .75f), CircleShape) }
    }
}

/** The lit key's shape in that style. */
@Composable
private fun dockKeyShape(): androidx.compose.ui.graphics.Shape = when (LocalNovaLook.current.ownDock) {
    null -> rounded(24.dp)
    DockStyle.SOLID_BAR -> rounded(8.dp)
    else -> CircleShape
}

@Composable
private fun SpaceKey(s: Space, on: Boolean, c: DockColours, modifier: Modifier, icon: Dp, labels: Boolean, onClick: () -> Unit) {
    Box(
        modifier.press(role = Role.Tab, onClick = onClick)
            .background(if (on) c.key else Color.Transparent, dockKeyShape())
            .semantics { contentDescription = s.label; selected = on },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(s.icon, if (on) c.onKey else c.idle, icon)
            if (labels) Text(s.label, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Label,
                color = if (on) c.onKey else c.idle, maxLines = 1)
        }
    }
}

/**
 * The cabin temperature the driver wants, with − and +. Driftwood can't send it to the car yet (like the windows,
 * car/CarControls.kt): until [canSend] the dock's strip shows Climate, AUTO and Defrost instead (ui/DockStrip.kt), and
 * the car's own buttons set the temperature. Kept for Driftwood Harbor, which can send it.
 */
object CabinTemp {
    const val KEY = "cabinSetC"
    const val DEFAULT_C = 21.0
    const val MIN_C = 16.0
    const val MAX_C = 28.0
    /** True once the temperature reaches the car. */
    const val canSend = false

    private var flow: MutableStateFlow<Double>? = null
    fun flow(context: Context): StateFlow<Double> = flow ?: MutableStateFlow(
        context.getSharedPreferences("nova", Context.MODE_PRIVATE).getFloat(KEY, DEFAULT_C.toFloat()).toDouble()).also { flow = it }

    fun set(context: Context, c: Double) {
        val v = c.coerceIn(MIN_C, MAX_C)
        context.getSharedPreferences("nova", Context.MODE_PRIVATE).edit().putFloat(KEY, v.toFloat()).apply()
        (flow(context) as MutableStateFlow).value = v
    }

    /** Pure: one step [up] or down from [c] °C: half a degree Celsius, or one degree Fahrenheit shown in [fahrenheit]. */
    fun step(c: Double, up: Boolean, fahrenheit: Boolean): Double {
        val next = if (fahrenheit) ((c * 9 / 5 + 32).roundToInt() + (if (up) 1 else -1) - 32) * 5.0 / 9
            else (Math.round(c * 2) / 2.0) + (if (up) .5 else -.5)
        return next.coerceIn(MIN_C, MAX_C)
    }

    /** Pure: "70°" (Fahrenheit) or "21.5°" (Celsius). */
    fun text(c: Double, fahrenheit: Boolean): String =
        if (fahrenheit) "${(c * 9 / 5 + 32).roundToInt()}°"
        else (Math.round(c * 2) / 2.0).let { if (it % 1.0 == 0.0) "${it.toInt()}°" else "$it°" }

    /** Pure: what a screen reader says. */
    fun spoken(c: Double, fahrenheit: Boolean): String = "Cabin temperature ${text(c, fahrenheit).trimEnd('°')} degrees"

    /** For the screenshot tests: [c] without the setting. */
    internal fun setForPreview(c: Double) { (flow ?: MutableStateFlow(c).also { flow = it }).value = c }
}

/** Temperatures in °F or °C (Units.fahrenheit: by country, not simply by miles). */
@Composable
fun cabinFahrenheit(): Boolean =
    org.oceanlive.nova.cluster.Units.fahrenheit(org.oceanlive.nova.cluster.ClusterConfig.settings.collectAsState().value.units)

/**
 * The cabin temperature with − and +, each a 56 x 56 dp button at least. On the tall dock + sits over the number and −
 * under it (the dock is too narrow for two 56 dp buttons side by side); [across] (the portrait bar): − number +.
 */
@Composable
internal fun CabinTempControl(c: DockColours, tall: Boolean, modifier: Modifier, across: Boolean = false) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val set by CabinTemp.flow(context).collectAsState()
    val f = cabinFahrenheit()
    fun change(up: Boolean) {
        CabinTemp.set(context, CabinTemp.step(set, up, f))
        if (!CabinTemp.canSend) toast("Saved. The car's own buttons set the temperature until Driftwood Harbor")
    }
    @Composable fun button(up: Boolean, m: Modifier) {
        Box(m.press { change(up) }.background(c.button, PillShape).semantics { contentDescription = if (up) "Warmer" else "Cooler" },
            contentAlignment = Alignment.Center) {
            Text(if (up) "+" else "−", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 26.sp, color = c.onWell)
        }
    }
    @Composable fun number() {
        Text(CabinTemp.text(set, f), fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = if (tall) 30.sp else 24.sp,
            color = c.onWell, maxLines = 1, modifier = Modifier.semantics { contentDescription = CabinTemp.spoken(set, f) })
    }
    if (across) Row(modifier.background(c.well, rounded(24.dp)).padding(4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        button(false, Modifier.size(56.dp))
        number()
        button(true, Modifier.size(56.dp))
    } else Column(modifier.background(c.well, rounded(24.dp)).padding(vertical = if (tall) 10.dp else 4.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (tall) Text("Cabin", fontFamily = Body, fontSize = NovaType.Label, color = c.label)
        // full width of the dock (84 dp or more) and 56 dp tall: each button 56 x 56 or larger
        button(true, Modifier.fillMaxWidth().widthIn(min = 56.dp).height(56.dp))
        number()
        button(false, Modifier.fillMaxWidth().widthIn(min = 56.dp).height(56.dp))
    }
}

/**
 * The top of every page: the space's segments as chips (when it has more than one), then the car's state on the right
 * (link, voice, who's driving, 12 V, the car-data source), and before it the radios' signs that fit beside all that
 * (ui/HeaderRadios.kt). [brand]: the Driftwood mark first (portrait, no side dock). [onHideCoastPlay]: the header stands over
 * CoastPlay's panel: that button first, as on OV Oops, and the space's name in place of the chips, which stay with the page.
 */
@Composable
fun SpaceHeader(space: Space, segments: List<Tab>, open: Tab, brand: Boolean, modifier: Modifier = Modifier, onHideCoastPlay: (() -> Unit)? = null, onPick: (Tab) -> Unit) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // narrow pages (800 x 480, under ~760 dp): slimmer chips and the status down to dots and the 12 V, so every
        // segment chip fits whole instead of hiding behind the status
        val narrow = maxWidth < 760.dp
        val radios = rememberRadios()
        val all = HeaderSigns.of(radios)
        val word = all.word?.let { androidx.compose.ui.text.rememberTextMeasurer().measure(it, HeaderWord, maxLines = 1, softWrap = false).size.width } ?: 0
        HeaderRow(if (narrow) 8.dp else 12.dp, all, word, {
            if (onHideCoastPlay != null) PanelReturnButton("Hide CoastPlay", onClick = onHideCoastPlay)
            if (brand) DriftwoodMark(36.dp)
        }, {
            if (segments.size > 1 && onHideCoastPlay == null) SegmentChips(segments, open, slim = narrow, onPick = onPick)
            else Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                Text(if (space == Space.HOME) brandName() else space.label, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 26.sp,
                    color = NovaColors.Ink, maxLines = 1, modifier = Modifier.semantics { heading() })
            }
        }, { HeaderStatus(compact = narrow) }) { HeaderRadios(it, radios) }
    }
}

/**
 * The header's line: [brand], the [tabs] with all the room that is left, the [status], and before that the [signs]: as many of
 * [all] as stand there with every tab still whole ([word]: the width of the network's word).
 */
@Composable
private fun HeaderRow(gap: Dp, all: HeaderSigns, word: Int, brand: @Composable () -> Unit, tabs: @Composable () -> Unit, status: @Composable () -> Unit, signs: @Composable (HeaderSigns) -> Unit) {
    androidx.compose.ui.layout.SubcomposeLayout(Modifier.fillMaxWidth()) { k ->
        val loose = k.copy(minWidth = 0, minHeight = 0)
        val air = gap.roundToPx()
        val mark = subcompose("brand", brand).map { it.measure(loose) }
        var left = k.maxWidth - mark.sumOf { it.width + air }
        val state = subcompose("status", status).single().measure(loose.copy(maxWidth = (left - air).coerceAtLeast(0)))
        left -= state.width + air
        val t = subcompose("tabs", tabs).single()
        val shown = HeaderSigns.fit(all, left - t.maxIntrinsicWidth(androidx.compose.ui.unit.Constraints.Infinity) - air, HEADER_SIGN.roundToPx(), word + 2.dp.roundToPx())
        val radios = shown?.let { s -> subcompose("signs") { signs(s) }.single().measure(loose) }
        if (radios != null) left -= radios.width + air
        val chips = t.measure(androidx.compose.ui.unit.Constraints(left.coerceAtLeast(0), left.coerceAtLeast(0), 0, k.maxHeight))
        val row = mark + chips + listOfNotNull(radios) + state
        val h = maxOf(56.dp.roundToPx(), row.maxOf { it.height })
        layout(k.maxWidth, h) { var x = 0; for (p in row) { p.placeRelative(x, (h - p.height) / 2); x += p.width + air } }
    }
}

@Composable
private fun brandName(): String {
    val context = LocalContext.current
    return remember {
        when (runCatching { Prefs(context).product }.getOrNull()) { "supernova" -> "Driftwood Harbor"; "quasar" -> "Driftwood Quasar"; "flare" -> "Driftwood Flare"; else -> "Driftwood" }
    }
}

/** A space's segments in a row, which scrolls where they don't all fit. */
@Composable
internal fun SegmentChips(segments: List<Tab>, open: Tab, slim: Boolean = false, onPick: (Tab) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(if (slim) 8.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        for (t in segments) SegmentChip(Spaces.segmentLabel(t), t == open, slim = slim) { onPick(t) }
    }
}

/** A space's segment: a 56 dp pill, lit in the brand's button colour when open. [slim]: less padding at the sides. */
@Composable
fun SegmentChip(text: String, on: Boolean, slim: Boolean = false, onClick: () -> Unit) {
    val look = LocalNovaLook.current
    val fill = if (look.stock) Stock.chip(on) else if (on) look.palette.primary else if (look.scenery) NovaColors.Glass else NovaColors.haze(0x1A)
    Box(Modifier.press(role = Role.Tab, onClick = onClick).heightIn(min = ChipHeight).background(fill, PillShape)
        .then(if (!on && look.scenery) Modifier.edge(1.dp, NovaColors.Edge, PillShape) else Modifier)
        .semantics { selected = on }.padding(horizontal = if (slim) 18.dp else 24.dp), contentAlignment = Alignment.Center) {
        Text(text, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Body,
            color = if (on) (if (look.stock) Stock.colours.onKey else look.palette.onPrimary) else NovaColors.Ink, maxLines = 1, softWrap = false)
    }
}

/**
 * The car's state on the right of the header: link dot, voice, driver, 12 V and where the data comes from.
 * [compact]: the data source as its dot alone (the words stay for TalkBack and on Car's health list).
 */
@Composable
private fun HeaderStatus(compact: Boolean = false) {
    val s by Hub.state.collectAsState()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (s.linkUp) PingDot() else Dot(NovaColors.Warn, 10.dp)
        // Voice commands: tap and speak (hidden while voice is off, in previews, and while the floating mic is up)
        if (!LocalInspectionMode.current && !org.oceanlive.nova.icc.BackButtonService.micFloating()) VoiceMicButton(size = 40.dp, touch = 48.dp)
        if (!LocalInspectionMode.current) ProfileBubble()
        Chip {
            Icon(NovaIcon.BOLT, NovaColors.Muted, 15.dp)
            Text(volts(s.status?.v12mV), fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Caption, color = NovaColors.Ink)
        }
        val source by org.oceanlive.nova.CarSource.current.collectAsState()
        val obd by org.oceanlive.nova.obd.Obd.state.collectAsState()
        val demo = source == org.oceanlive.nova.Source.DEMO
        // In the "Both" mode: whether the head unit's readings come in (the merge has its gear and speed).
        val from by org.oceanlive.nova.CarFeed.from.collectAsState()
        val label = org.oceanlive.nova.CarSource.label(source, s.linkUp, obd, headUnitUp = org.oceanlive.nova.CarMerger.VEHICLE in from)
        if (compact) Box(Modifier.semantics { contentDescription = label }) {
            Chip { Dot(if (demo) NovaColors.Cyan else if (s.linkUp) NovaColors.Good else NovaColors.Warn, 9.dp) }
        } else Chip {
            Dot(if (demo) NovaColors.Cyan else if (s.linkUp) NovaColors.Good else NovaColors.Warn, 7.dp)
            Text(label, fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Caption,
                color = NovaColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * A song's progress as the brand's wave (Media, Home's now-playing card): the part played is a smooth wave in [played],
 * the rest a straight line in [rest], with a dot at the playhead when [thumb]. [f] is 0..1.
 */
@Composable
fun WaveProgress(f: () -> Float, played: Color, rest: Color, modifier: Modifier = Modifier, stroke: Dp = 5.dp, thumb: Color? = null, label: (() -> String)? = null) {
    Canvas(modifier.then(if (label != null) Modifier.semantics { contentDescription = label() } else Modifier)) {
        val w = stroke.toPx()
        val r = if (thumb != null) w * 1.6f else 0f
        val x0 = r.coerceAtLeast(w / 2); val x1 = size.width - x0
        val y = size.height / 2
        val at = x0 + (x1 - x0) * f().coerceIn(0f, 1f)
        drawLine(rest, Offset(at, y), Offset(x1, y), w, StrokeCap.Round)
        if (at > x0 + 1f) {
            val crest = 22.dp.toPx()
            clipRect(right = at) {
                drawPath(smoothWave(x0, x1, y, (size.height / 2 - w).coerceAtLeast(1f) * .6f, ((x1 - x0) / crest).coerceAtLeast(1f)),
                    played, style = Stroke(w, cap = StrokeCap.Round))
            }
        }
        if (thumb != null) drawCircle(thumb, r, Offset(at, y))
    }
}
