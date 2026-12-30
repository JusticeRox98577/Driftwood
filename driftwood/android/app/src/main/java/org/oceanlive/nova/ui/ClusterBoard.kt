package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.oceanlive.nova.cluster.Area
import org.oceanlive.nova.cluster.ClusterCharge
import org.oceanlive.nova.cluster.ClusterLayout
import org.oceanlive.nova.cluster.ClusterPlaces
import org.oceanlive.nova.cluster.ClusterPlaces.Part
import org.oceanlive.nova.cluster.ClusterTrip
import org.oceanlive.nova.cluster.ClusterView
import org.oceanlive.nova.cluster.Efficiency
import org.oceanlive.nova.cluster.Matter
import org.oceanlive.nova.cluster.RoadUse
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.media.NowPlaying
import org.oceanlive.nova.nav.map.MapColor
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * The driver display's layouts "Map, speed, turns", Calm and Music (docs/driver-display.md). Everything stands where
 * cluster/ClusterLayouts.kt puts it, for any size of the display. On the car's own, flat one that is ui/ClusterThirds.kt; what
 * is drawn here is a taller one's. What must be seen is drawn last, over everything else: the lights on their own dark band,
 * speed, gear and battery on a plain ground.
 *
 * THE NO-VIDEO RULE holds here as in ui/ClusterScreen.kt. New here are Driftwood's own map (ui/ClusterMap.kt) and the still
 * cover of the playing song (ui/ClusterSong.kt).
 */

/**
 * What the layouts are drawn in: the look's plain ground, its card, its words and its one accent (OV Oops: the purple of
 * what is on). Red, amber, green and blue are the lights' alone, so nothing here can be taken for one.
 */
@Immutable
internal class BoardInk(val ground: Color, val card: Color, val ink: Color, val quiet: Color, val on: Color, val track: Color, val corner: Dp) {
    /** The unit under the speed: quieter than the figures wherever that still stands out by 7:1. */
    val unit: Color = if (MapColor.contrast(quiet.toArgb(), ground.toArgb()) >= 7) quiet else ink
    /** A display by day. */
    val light: Boolean = MapColor.luminance(ground.toArgb()) > .5
    /** [on] under the gear's letter: as much of the ground in it as [ink] needs to stand out by 7:1. */
    val pill: Color = (0..20).map { androidx.compose.ui.graphics.lerp(on, ground, it / 20f) }.firstOrNull { MapColor.contrast(ink.toArgb(), it.toArgb()) >= 7.05 } ?: ground

    companion object {
        /** Pure: the colours of [look] as it is now (NovaLook.after: by day or at night). */
        fun of(look: NovaLook): BoardInk {
            val p = look.palette
            if (look.stock) return Stock.colours(p.light).let { BoardInk(it.ground, it.card, it.ink, it.quiet, it.on, it.track, 20.dp) }
            return BoardInk(p.deep, p.navy, p.ink, p.muted, p.accent, androidx.compose.ui.graphics.lerp(p.navy, p.ink, .2f), 20.dp)
        }
    }
}

internal val LocalBoardInk = staticCompositionLocalOf { BoardInk(Color.Black, Color(0xFF232426), Color.White, Color(0xFF999B9E), Color(0xFF7174A7), Color(0xFF434546), 20.dp) }

/** What the driver display shows besides the car's own values. */
@Immutable
data class ClusterExtras(
    val layout: ClusterLayout = ClusterLayout.GAUGES,
    val trip: ClusterTrip? = null,
    val song: NowPlaying? = null,
    val rhd: Boolean = false,
    /** The map is a drawing (the Demo, a small preview, the tests), not the live one. */
    val drawnMap: Boolean = false,
    /** For the tests: there is no map to be had. */
    val noMap: Boolean = false,
    /** What is known about the charge that runs in Park (cluster/ClusterCharge.kt); null while the drive is shown. */
    val charge: ClusterCharge? = null,
    /** The car's own display has the road (cluster/RoadUse.kt): only what must be seen, and why. */
    val back: Boolean = false,
    /** The check of the lights after switching on. */
    val check: Boolean = false,
    /** Not the driver display itself but its preview on the centre screen: nobody reads a speed there. */
    val preview: Boolean = false,
) {
    /** A map may be made or closed now, which holds up the speed for a moment: in Park, or where no gear is read and the road is the car's anyway. */
    internal fun still(view: ClusterView) = preview || view.gear == null || view.gear == Gear.P

    internal fun map(): MapSource = if (noMap) MapSource.NONE else if (drawnMap) MapSource.DRAWN else MapSource.LIVE
}

/** One of the layouts for [view], in whatever size it is given. [camera]: the rear camera's picture, in reverse on a flat display. */
@Composable
internal fun ClusterBoard(view: ClusterView, x: ClusterExtras, demo: Boolean, modifier: Modifier = Modifier, camera: (@Composable () -> Unit)? = null) {
    val look = LocalNovaLook.current
    val ink = remember(look) { BoardInk.of(look) }
    BoxWithConstraints(modifier.fillMaxSize().background(ink.ground)) {
        val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
        // given back to the car: no map and no song any more, but speed, gear and lights as long as this can be seen
        val layout = if (x.back) ClusterLayout.CALM else x.layout
        val guiding = x.trip != null && !x.back
        // back to the drive in the same moment the charge ends or the gear leaves Park, whatever x still says
        val charge = x.charge?.takeIf { view.charging && view.gear == Gear.P && !x.back }
        val p = remember(layout, w, h, x.rhd, guiding, charge != null) { ClusterPlaces.of(layout, w, h, x.rhd, guiding, charge != null) }
        CompositionLocalProvider(LocalDensity provides Density(p.frame.unit, 1f), LocalBoardInk provides ink) {
            if (p.flat) Box(Modifier.fillMaxSize()) { ThirdsBoard(view, x, p, ink, charge, demo, camera) }
            else Box(Modifier.fillMaxSize()) {
                if (!x.back) Parts(view, x, p, layout, ink)
                Strip(view, x, p, ink, demo)
                // ---- from here on nothing is drawn over it ----
                At(p.quiet, if (layout == ClusterLayout.CALM) Modifier else Modifier.background(ink.ground, RoundedCornerShape(ink.corner))) {}
                Speed(view, p, ink)
                At(p.gear) { Gears(view.gear, ink, if (layout == ClusterLayout.CALM) 52.sp else 42.sp) }
                if (layout == ClusterLayout.CALM) At(p.battery, Modifier.background(ink.card, RoundedCornerShape(ink.corner))) { BatteryCard(view, ink) }
                else At(p.battery) { BatteryRow(view, ink) }
                if (x.back) p.parts[Part.POWER]?.let { At(it, Modifier.background(ink.card, RoundedCornerShape(ink.corner))) { BackCard(ink, flat = false) } }
                LampBand(view, p, x.check)
            }
        }
    }
}

/** The map, the turn, the song and the power, under what must be seen. */
@Composable
private fun BoxScope.Parts(view: ClusterView, x: ClusterExtras, p: ClusterPlaces, layout: ClusterLayout, ink: BoardInk) {
    val trip = x.trip
    // over the map in the ground's own colour, which stands out from the land; else a card like the others
    val over = if (layout == ClusterLayout.THIRDS) ink.ground else ink.card
    p.parts[Part.MAP]?.let { a -> At(a) { ClusterMap(a, p.quiet, x.drawnMap, trip != null, ink, lost = trip?.lost == true, still = x.still(view)) } }
    p.parts[Part.SONG]?.let { a -> At(a) { ClusterSong(x.song, a.w, a.h, ink) } }
    if (trip != null) {
        p.parts[Part.TURN]?.let { a -> At(a) { TurnCard(trip, ink, over) } }
        if (trip.limit != null) p.parts[Part.LIMIT]?.let { a -> At(a) { LimitCard(trip.limit, ink, over) } }
        if (trip.arrivalMs != null) p.parts[Part.ARRIVAL]?.let { a -> At(a) { ArrivalCard(trip, ink, over) } }
    }
    if (layout == ClusterLayout.CALM) p.parts[Part.POWER]?.let { a -> At(a, Modifier.background(ink.card, RoundedCornerShape(ink.corner))) { PowerCard(view, ink) } }
}

/** The plain line along the bottom: ready or not, the one line with what matters, power, outside temperature and time. */
@Composable
private fun BoxScope.Strip(view: ClusterView, x: ClusterExtras, p: ClusterPlaces, ink: BoardInk, demo: Boolean) {
    val calm = x.back || x.layout == ClusterLayout.CALM
    p.parts[Part.STATE]?.let { a -> At(a, align = Alignment.CenterStart) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(start = 4.dp)) {
            Dot(if (view.ready || view.charging) ink.on else ink.track, 9.dp)
            Small(if (demo) "Demo · ${view.stateText}" else view.stateText, ink.quiet)
        }
    } }
    p.parts[Part.LINE]?.let { a -> At(a) {
        val m = if (x.back) Matter.Nothing else Matter.of(view, x.trip, if (x.layout == ClusterLayout.MUSIC) null else songLine(x.song), turn = calm, power = !calm)
        MatterLine(m, ink)
    } }
    // Calm has the power as its own card
    if (!calm) p.parts[Part.POWER]?.let { a -> At(a, align = Alignment.CenterEnd) { Small(powerText(view), ink.ink) } }
    p.parts[Part.OUTSIDE]?.let { a -> At(a, align = Alignment.CenterEnd) {
        Small(view.outsideC?.let { LiveText.temp(it, org.oceanlive.nova.cluster.Units.fahrenheit(view.units)) } ?: "–", ink.ink)
    } }
    p.parts[Part.TIME]?.let { a -> At(a, align = Alignment.CenterEnd) { Clock(ink) } }
}

@Composable
private fun Small(text: String, color: Color) = Text(text, color = color, fontFamily = LookBody, fontSize = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)

@Composable
private fun Clock(ink: BoardInk) {
    val fixed = LocalNow.current
    var now by remember { mutableStateOf(fixed ?: Date()) }
    if (fixed == null) LaunchedEffect(Unit) { while (true) { now = Date(); delay(5_000) } }
    Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(now), color = ink.ink, fontFamily = LookBody, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, maxLines = 1, softWrap = false)
}

/** "21 kW", with a real minus sign while power goes into the battery. */
private fun powerText(view: ClusterView): String = view.driveKw?.let { (if (it < -.5) "−" else "") + "${abs(it).roundToInt()} kW" } ?: "– kW"

/** The next turn, or plain words, on one line. */
@Composable
internal fun MatterLine(m: Matter, ink: BoardInk, words: Float = 22f, font: androidx.compose.ui.text.font.FontFamily = LookBody) {
    when (m) {
        is Matter.Turn -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!m.trip.lost) TurnArrow(m.trip.turn, ink.ink, 36.dp)
            m.trip.distance?.let { Text(it, color = ink.ink, fontFamily = if (font == LookBody) LookDisplay else font, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 36.sp, maxLines = 1, softWrap = false) }
            Text(m.trip.where, Modifier.weight(1f, fill = false), color = ink.ink, fontFamily = font, fontSize = 26.sp, lineHeight = 34.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        is Matter.Words -> Text(m.text, color = ink.ink, fontFamily = font, fontSize = words.sp, lineHeight = (words * 1.3f).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Matter.Nothing -> {}
    }
}

/** The speed and its unit. Not known: a dash, never the last one. */
@Composable
private fun BoxScope.Speed(view: ClusterView, p: ClusterPlaces, ink: BoardInk) {
    val text = view.speed?.toString() ?: "–"
    At(p.speed, Modifier.semantics { contentDescription = "Speed ${view.speed ?: "unknown"} ${view.units.speed}" }) {
        FitText(text, ink.ink, p.speedSize, p.speed.w)
    }
    At(p.unit) { Text(view.units.speed, color = ink.ink, fontFamily = LookDisplay, fontWeight = FontWeight.SemiBold, fontSize = (p.unit.h * .86f).sp, lineHeight = p.unit.h.sp, maxLines = 1, softWrap = false) }
}

/** A number as big as [size], smaller only when a font runs so wide that it would leave [room] units. */
@Composable
private fun FitText(text: String, color: Color, size: Float, room: Float) {
    // Sora's lighter cut is bold enough at this size; the thin fonts of other looks aren't
    val style = TextStyle(fontFamily = LookDisplay, fontWeight = if (Stock.on) FontWeight.Light else FontWeight.Medium, fontSize = size.sp, letterSpacing = (-size * .035f).sp, color = color, textAlign = TextAlign.Center)
    val measure = rememberTextMeasurer(4)
    val density = LocalDensity.current
    val k = remember(text, style, density) { (room * density.density / measure.measure(text, style, softWrap = false, maxLines = 1).size.width).coerceAtMost(1f) }
    androidx.compose.foundation.text.BasicText(Lang.t(text), Modifier.wrapContentSize(unbounded = true), if (k < 1f) style.copy(fontSize = (size * k).sp) else style, softWrap = false, maxLines = 1)
}

/** P R N D beside each other as the rules want them, the one that is in big over a bar in the accent; none while it isn't read. */
@Composable
private fun Gears(gear: Gear?, ink: BoardInk, big: TextUnit) {
    Row(Modifier.semantics { contentDescription = "Gear ${gear?.letter ?: "unknown"}" }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy((big.value * .55f).dp)) {
        for (g in listOf(Gear.P, Gear.R, Gear.N, Gear.D)) {
            val on = g == gear
            Text(g.letter, Modifier.drawBehind {
                if (on) { val h = 5.dp.toPx(); drawRoundRect(ink.on, Offset(0f, size.height - h), Size(size.width, h), CornerRadius(h / 2)) }
            }.padding(horizontal = 4.dp), color = if (on) ink.ink else ink.quiet, fontFamily = LookDisplay, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                fontSize = if (on) big else big * .62f, lineHeight = big * 1.14f, maxLines = 1, softWrap = false)
        }
        if (gear == null) Text("–", color = ink.ink, fontFamily = LookDisplay, fontWeight = FontWeight.Bold, fontSize = big, lineHeight = big * 1.14f)
    }
}

private fun range(view: ClusterView) = view.rangeKm?.let { (if (view.rangeEstimated) "≈ " else "") + "${view.units.distance(it).roundToInt()} ${view.units.distance}" } ?: "– ${view.units.distance}"

@Composable
private fun ChargeBar(view: ClusterView, ink: BoardInk, height: Dp, modifier: Modifier = Modifier) = Spacer(modifier.height(height).drawBehind {
    val r = CornerRadius(size.height / 2)
    drawRoundRect(ink.track, cornerRadius = r)
    val f = ((view.socPct ?: 0.0) / 100).toFloat().coerceIn(0f, 1f)
    if (f > 0f) drawRoundRect(ink.on, size = Size(maxOf(size.height, size.width * f), size.height), cornerRadius = r)
})

/** Battery percent and range in one row, under the gear. */
@Composable
private fun BatteryRow(view: ClusterView, ink: BoardInk) {
    Column(Modifier.fillMaxSize().semantics { contentDescription = "Battery ${percent(view)} percent" }, verticalArrangement = Arrangement.Center) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${percent(view)} %", color = ink.ink, fontFamily = LookDisplay, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 36.sp, maxLines = 1, softWrap = false)
            Text(range(view), color = ink.ink, fontFamily = LookDisplay, fontWeight = FontWeight.Normal, fontSize = 26.sp, lineHeight = 34.sp, maxLines = 1, softWrap = false)
        }
        ChargeBar(view, ink, 9.dp, Modifier.fillMaxWidth())
    }
}

/** Calm's card for the battery. */
@Composable
private fun BatteryCard(view: ClusterView, ink: BoardInk) {
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 20.dp).semantics { contentDescription = "Battery ${percent(view)} percent" }) {
        CardName(if (view.charging) "Charging" else "Battery", ink)
        Spacer(Modifier.weight(1f))
        BigNumber(percent(view), "%", ink, ink.ink)
        ChargeBar(view, ink, 12.dp, Modifier.fillMaxWidth().padding(top = 6.dp))
        Spacer(Modifier.weight(1f))
        CardFoot(range(view), "range", ink)
    }
}

@Composable
private fun CardName(text: String, ink: BoardInk) = Text(text, color = ink.quiet, fontFamily = LookBody, fontSize = 22.sp, maxLines = 1)

/** A card's last line: a number and what it is. */
@Composable
private fun CardFoot(number: String, what: String, ink: BoardInk) = Row {
    Text(number, Modifier.alignByBaseline(), color = ink.ink, fontFamily = LookDisplay, fontWeight = FontWeight.Normal, fontSize = 28.sp, maxLines = 1, softWrap = false)
    Text(" $what", Modifier.alignByBaseline(), color = ink.quiet, fontFamily = LookBody, fontSize = 20.sp, maxLines = 1, softWrap = false)
}

@Composable
private fun BigNumber(number: String, unit: String, ink: BoardInk, unitColor: Color = ink.quiet) = Row(verticalAlignment = Alignment.Bottom) {
    Text(number, Modifier.alignByBaseline(), color = ink.ink, fontFamily = LookDisplay, fontWeight = FontWeight.Bold, fontSize = 72.sp, lineHeight = 80.sp, letterSpacing = (-2).sp, maxLines = 1, softWrap = false)
    Text(" $unit", Modifier.alignByBaseline(), color = unitColor, fontFamily = LookDisplay, fontWeight = FontWeight.Normal, fontSize = 30.sp, maxLines = 1, softWrap = false)
}

/** How far to the right the bar's zero lies, and what its ends mean. */
private const val ZERO = .25f
private const val IN_MAX_KW = 80.0
private const val OUT_MAX_KW = 240.0

/** Calm's other card: the power now, and what this drive used. Charging: what goes into the battery. */
@Composable
private fun PowerCard(view: ClusterView, ink: BoardInk) {
    val kw = if (view.charging) view.driveKw?.let { -it }?.coerceAtLeast(0.0) else view.driveKw
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 20.dp)) {
        CardName(if (view.charging) "Into the battery" else "Power", ink)
        Spacer(Modifier.weight(1f))
        BigNumber(kw?.let { (if (it < -.5) "−" else "") + abs(it).roundToInt() } ?: "–", "kW", ink)
        Spacer(Modifier.padding(top = 6.dp).fillMaxWidth().height(12.dp).drawBehind {
            val r = CornerRadius(size.height / 2)
            drawRoundRect(ink.track, cornerRadius = r)
            val z = if (view.charging) 0f else size.width * ZERO
            if (kw != null && abs(kw) > .5) {
                val f = if (view.charging) (kw / 200).coerceIn(0.0, 1.0).toFloat() * size.width
                    else if (kw < 0) (-kw / IN_MAX_KW).coerceAtMost(1.0).toFloat() * z else (kw / OUT_MAX_KW).coerceAtMost(1.0).toFloat() * (size.width - z)
                drawRoundRect(ink.on, Offset(if (kw < 0) z - f else z, 0f), Size(f, size.height), r)
            }
            if (!view.charging) drawRoundRect(ink.ink, Offset(z - 1.5.dp.toPx(), -4.dp.toPx()), Size(3.dp.toPx(), size.height + 8.dp.toPx()), CornerRadius(1.5.dp.toPx()))
        })
        Spacer(Modifier.weight(1f))
        CardFoot("${Efficiency.format(view.trip.tripWhPerKm, view.units)} ${view.units.efficiency}", "avg", ink)
    }
}

/** In the place of the power card once the car's own display has the road again. */
@Composable
internal fun BackCard(ink: BoardInk, flat: Boolean) {
    Column(Modifier.fillMaxSize().padding(if (flat) 30.dp else 22.dp), verticalArrangement = Arrangement.spacedBy(if (flat) 14.dp else 12.dp, Alignment.CenterVertically)) {
        if (flat) { Say(RoadUse.BACK_TITLE, ink.ink, 30f, FontWeight.Bold, line = 38f); Say(RoadUse.BACK_LINE, ink.ink, 24f, lines = 5, line = 31f); return@Column }
        Text(RoadUse.BACK_TITLE, color = ink.ink, fontFamily = LookDisplay, fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 32.sp)
        Text(RoadUse.BACK_LINE, color = ink.ink, fontFamily = LookBody, fontSize = 22.sp, lineHeight = 28.sp)
    }
}

/** The next turn: arrow, how far, which street. */
@Composable
internal fun TurnCard(t: ClusterTrip, ink: BoardInk, fill: Color = ink.card, flat: Boolean = false) {
    Row(Modifier.fillMaxSize().background(fill, RoundedCornerShape(ink.corner)).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        if (!t.lost) TurnArrow(t.turn, ink.ink, 58.dp)
        Column(Modifier.weight(1f)) {
            t.distance?.let { Text(it, color = ink.ink, fontFamily = if (flat) NunitoSans else LookDisplay, fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 38.sp, maxLines = 1, softWrap = false) }
            Text(t.where, color = ink.ink, fontFamily = if (flat) NunitoSans else LookBody, fontSize = if (flat) 24.sp else 22.sp, lineHeight = if (flat) 30.sp else 28.sp, maxLines = if (t.distance == null) 2 else 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun LimitCard(limit: String, ink: BoardInk, fill: Color) {
    Column(Modifier.fillMaxSize().background(fill, RoundedCornerShape(16.dp)).semantics { contentDescription = "Speed limit $limit" }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(limit, color = ink.ink, fontFamily = LookDisplay, fontWeight = FontWeight.Bold, fontSize = if (limit.length > 2) 28.sp else 34.sp, lineHeight = 38.sp, maxLines = 1, softWrap = false)
        Text("limit", color = ink.ink, fontFamily = LookBody, fontSize = 18.sp, lineHeight = 22.sp, maxLines = 1)
    }
}

/** When it arrives, how long and how far that is, and the battery there. */
@Composable
private fun ArrivalCard(t: ClusterTrip, ink: BoardInk, fill: Color) {
    val at = t.arrivalMs ?: return
    Row(Modifier.fillMaxSize().background(fill, RoundedCornerShape(ink.corner)).padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Column {
            Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at)), color = ink.ink, fontFamily = LookDisplay, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 34.sp, maxLines = 1, softWrap = false)
            Text(listOfNotNull(t.left, t.far).joinToString(" · "), color = ink.ink, fontFamily = LookBody, fontSize = 20.sp, lineHeight = 26.sp, maxLines = 1, softWrap = false)
        }
        t.arrivalPct?.let {
            Column(horizontalAlignment = Alignment.End) {
                Text("$it %", color = ink.ink, fontFamily = LookDisplay, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 34.sp, maxLines = 1, softWrap = false)
                Text((if (t.low) "low " else "") + if (t.stop != null) "at the stop" else "on arrival", color = ink.ink, fontFamily = LookBody, fontSize = 20.sp, lineHeight = 26.sp, maxLines = 1, softWrap = false)
            }
        }
    }
}
