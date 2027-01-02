package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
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
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.oceanlive.nova.cluster.ClusterCharge
import org.oceanlive.nova.cluster.ClusterLayout
import org.oceanlive.nova.cluster.ClusterMode
import org.oceanlive.nova.cluster.ClusterPlaces
import org.oceanlive.nova.cluster.ClusterPlaces.Part
import org.oceanlive.nova.cluster.ClusterTrip
import org.oceanlive.nova.cluster.ClusterView
import org.oceanlive.nova.cluster.Efficiency
import org.oceanlive.nova.cluster.StateWords
import org.oceanlive.nova.cluster.Telltale
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.media.NowPlaying
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

/*
 * The driver display on the car's own glass, 1920 x 360: three thirds beside each other (cluster/ClusterLayouts.kt). The
 * middle one is the same in every layout: speed, gear, battery and every light, each at its place for good. What differs is
 * beside it: "Map, speed, turns" has the map with the song on it and the way ahead, "Music" the song in the map's stead (the
 * map while nothing plays), "Calm" only words, "Gauges" the power gauge of Driftwood's first one. While the car charges in Park,
 * the battery takes the speed's place and the charge the way ahead's.
 *
 * Figures and words are in Nunito Sans in every look: its figures are all as wide as each other, so the speed stands still.
 * One unit is one pixel of the car's glass. THE NO-VIDEO RULE holds here as in ui/ClusterScreen.kt.
 */

/** Draws it. [charge]: what is known about the charge that runs, or null while there is none to show. [camera]: the rear camera's picture, in reverse. */
@Composable
internal fun BoxScope.ThirdsBoard(view: ClusterView, x: ClusterExtras, p: ClusterPlaces, ink: BoardInk, charge: ClusterCharge?, demo: Boolean, camera: (@Composable () -> Unit)?) {
    val song = x.song?.takeIf { it.title.isNotBlank() }
    val left = p.parts.getValue(Part.MAP); val alone = p.parts.getValue(Part.SONG); val right = p.parts.getValue(Part.TRIP)
    // The map of a layout that can show one is made once, in Park, and stays: making or closing it takes long enough on this
    // thread to hold up the speed. Whatever takes its place for a while (the camera, the charge, a song) is drawn over it, and
    // it rests meanwhile.
    if ((x.layout == ClusterLayout.THIRDS || x.layout == ClusterLayout.MUSIC) && !x.back) {
        val seen = camera == null && (song == null || x.layout == ClusterLayout.THIRDS && (charge == null || charge.planned))
        At(left) { MapAndSong(left, p.parts[Part.CARD], alone, song, x.map(), x.trip != null || charge?.planned == true, ink, seen = seen, lost = x.trip?.lost == true, still = x.still(view)) }
        if (!seen) At(left, Modifier.background(ink.ground)) {}
        if (!seen && camera == null && song != null) At(alone) { SongThird(song, alone, ink) }
    } else when {
        camera != null || x.back -> {}
        x.layout == ClusterLayout.GAUGES && charge == null -> At(alone) { GaugesThird(view) }
        song != null -> At(alone) { if (x.layout == ClusterLayout.CALM) SongWords(song, ink) else SongThird(song, alone, ink) }
    }
    if (camera != null) At(left) { camera() }
    when {
        camera != null -> {}
        x.back -> At(right) { BackCard(ink, flat = true) }
        charge != null -> At(right) { ChargeThird(view, charge, ink) }
        x.trip != null -> At(right) { TripThird(x.trip, ink, calm = x.layout == ClusterLayout.CALM) }
        x.layout != ClusterLayout.CALM && view.mode != ClusterMode.REVERSE -> At(right) { LastDrive(view, ink, gauges = x.layout == ClusterLayout.GAUGES) }
    }
    // ---- the middle: from here on nothing is drawn over it ----
    At(p.quiet, Modifier.background(ink.ground)) {}
    p.parts[Part.TIME]?.let { At(it) { TimeAndOutside(view, ink) } }
    // "Charging" stands over the plug's own light, which it makes needless
    val icons = !x.check && p.extras(view.lights).keys.any { it != Telltale.AUTO_HIGH_BEAM && !(charge != null && it == Telltale.CHARGE_PORT) }
    // without a power the charge's own card says "Charging" already
    StateWords.of(view, demo, charge != null).takeIf { it.isNotEmpty() && !(charge != null && charge.kw == null) }?.let { At(p.state(icons, view.gear != null)) { Say(it, ink.quiet, 24f, line = 30f) } }
    x.trip?.limit?.takeIf { camera == null && charge == null && !x.back }?.let { limit -> p.parts[Part.LIMIT]?.let { At(it) { LimitSign(limit, ink) } } }
    if (charge == null) BigSpeed(view, p, ink) else SmallSpeed(view, p, ink)
    At(p.gear) { GearRow(view.gear, ink) }
    // no gear read: a dash in a box of its own, so that the letters keep their places and none of them looks chosen
    if (view.gear == null) At(p.noGear, Modifier.border(2.dp, ink.quiet, RoundedCornerShape(10.dp))) { Say("–", ink.quiet, 30f, Bold) }
    At(p.battery) { if (charge == null) BatteryCorner(view, ink) else BigBattery(view, charge, p, ink) }
    charge?.limitPct?.takeIf { it < 100 }?.let { to -> p.parts[Part.GOAL]?.let { At(it, align = Alignment.TopStart) { Say("to $to%", ink.quiet, 28f, line = 34f) } } }
    LampBand(view, p, x.check)
}

private val Bold = FontWeight.Bold
private val Semi = FontWeight.SemiBold

/** A word or a number of this display. */
@Composable
internal fun Say(text: String, color: Color, size: Float, weight: FontWeight = Semi, modifier: Modifier = Modifier, lines: Int = 1, line: Float = size * 1.25f) =
    Text(text, modifier, color = color, fontFamily = NunitoSans, fontWeight = weight, fontSize = size.sp, letterSpacing = 0.sp, lineHeight = line.sp, maxLines = lines, softWrap = lines > 1, overflow = TextOverflow.Ellipsis)

/** [Say] for words that aren't Driftwood's: a song, an artist, a street. They stay as they are in every language. */
@Composable
internal fun Own(text: String, color: Color, size: Float, weight: FontWeight = Semi, modifier: Modifier = Modifier, lines: Int = 1, line: Float = size * 1.25f) =
    androidx.compose.material3.Text(text, modifier, color = color, fontFamily = NunitoSans, fontWeight = weight, fontSize = size.sp, letterSpacing = 0.sp, lineHeight = line.sp, maxLines = lines, softWrap = lines > 1, overflow = TextOverflow.Ellipsis)

/** The time, and the temperature outside beside it. */
@Composable
private fun TimeAndOutside(view: ClusterView, ink: BoardInk) = Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
    val fixed = LocalNow.current
    var now by remember { mutableStateOf(fixed ?: Date()) }
    if (fixed == null) LaunchedEffect(Unit) { while (true) { now = Date(); delay(5_000) } }
    Say(clock(now), ink.quiet, 24f)
    Say(view.outsideC?.let { LiveText.temp(it, Units.fahrenheit(view.units)) } ?: "–", ink.quiet, 24f)
}

private fun clock(d: Date) = DateFormat.getTimeInstance(DateFormat.SHORT).format(d)

/** A number as big as [size], as wide as [pattern] at most: smaller where that wouldn't fit into [room], and always the same for it. */
@Composable
private fun Figure(text: String, pattern: String, color: Color, size: Float, room: Float, modifier: Modifier = Modifier) {
    val style = TextStyle(fontFamily = NunitoSans, fontWeight = Bold, fontSize = size.sp, letterSpacing = (-size * .03f).sp, color = color)
    val measure = rememberTextMeasurer(4)
    val density = LocalDensity.current
    val k = remember(pattern, style, density) { (room * density.density / measure.measure(pattern, style, softWrap = false, maxLines = 1).size.width).coerceAtMost(1f) }
    val s = size * k
    // the figures stand a little over the middle of their line
    BasicText(Lang.t(text), modifier.wrapContentSize(unbounded = true).offset(y = (s * .0235f).dp), style.copy(fontSize = s.sp, letterSpacing = (-s * .03f).sp), softWrap = false, maxLines = 1)
}

@Composable
private fun BoxScope.BigSpeed(view: ClusterView, p: ClusterPlaces, ink: BoardInk) {
    At(p.speed, Modifier.semantics { contentDescription = "Speed ${view.speed ?: "unknown"} ${view.units.speed}" }) {
        // in kilometres three figures come and go all the time: they are always as big as three can be
        val three = view.units == Units.KM || (view.speed ?: 0) > 99
        Figure(view.speed?.toString() ?: "–", if (three) "000" else "00", ink.ink, p.speedSize, p.speed.w)
    }
    At(p.unit) { SpeedUnit(view, ink) }
}

/** The speed's unit. Its place is as high as its letters: what a font has over and under them reaches out of it. */
@Composable
private fun SpeedUnit(view: ClusterView, ink: BoardInk) = Say(view.units.speed, ink.unit, 28f, modifier = Modifier.wrapContentSize(unbounded = true), line = 32f)

@Composable
private fun BoxScope.SmallSpeed(view: ClusterView, p: ClusterPlaces, ink: BoardInk) {
    // as near to the unit's word as the word is long
    val measure = rememberTextMeasurer(2)
    val density = LocalDensity.current
    val word = remember(view.units, density) { measure.measure(view.units.speed, TextStyle(fontFamily = NunitoSans, fontWeight = Semi, fontSize = 28.sp), softWrap = false, maxLines = 1).size.width / density.density }
    At(p.speed, Modifier.semantics { contentDescription = "Speed ${view.speed ?: "unknown"} ${view.units.speed}" }.padding(end = (word + 8 - p.unit.w).coerceAtLeast(0f).dp), Alignment.CenterEnd) {
        Figure(view.speed?.toString() ?: "–", "000", ink.ink, p.speedSize, p.speed.w)
    }
    At(p.unit, align = Alignment.CenterEnd) { SpeedUnit(view, ink) }
}

/** P R N D, the one that is in on a bar of the accent; on none while it isn't read. */
@Composable
private fun GearRow(gear: Gear?, ink: BoardInk) = Row(Modifier.fillMaxSize().semantics { contentDescription = "Gear ${gear?.letter ?: "unknown"}" }, verticalAlignment = Alignment.CenterVertically) {
    for (g in listOf(Gear.P, Gear.R, Gear.N, Gear.D)) Slot(g.letter, g == gear, ink)
}

@Composable
private fun RowScope.Slot(letter: String, on: Boolean, ink: BoardInk) = Box(Modifier.weight(1f).height(48.dp), contentAlignment = Alignment.Center) {
    if (on) Box(Modifier.size(48.dp).background(ink.pill, RoundedCornerShape(11.dp))) {}
    Say(letter, if (on) ink.ink else ink.quiet, if (on) 36f else 32f, Bold)
}

internal fun percent(view: ClusterView) = view.socPct?.roundToInt()?.toString() ?: "–"
private fun rangeOf(view: ClusterView): String? = view.rangeKm?.let { (if (view.rangeEstimated) "≈" else "") + "${view.units.distance(it).roundToInt()} ${view.units.distance}" }

/** The battery's bar; [mark]: the percent the car charges to. */
@Composable
internal fun ChargeLine(view: ClusterView, ink: BoardInk, height: Dp, mark: Int? = null) = Spacer(Modifier.fillMaxWidth().height(height).drawBehind {
    val r = CornerRadius(size.height / 2)
    drawRoundRect(ink.track, cornerRadius = r)
    val f = ((view.socPct ?: 0.0) / 100).toFloat().coerceIn(0f, 1f)
    if (f > 0f) drawRoundRect(ink.on, size = Size(maxOf(size.height, size.width * f), size.height), cornerRadius = r)
    if (mark != null && mark < 100) {
        val w = 4.dp.toPx(); val out = 6.dp.toPx()
        drawRoundRect(ink.ink, Offset(size.width * mark / 100f - w / 2, -out), Size(w, size.height + 2 * out), CornerRadius(w / 2))
    }
})

@Composable
private fun BatteryCorner(view: ClusterView, ink: BoardInk) =
    Column(Modifier.fillMaxSize().semantics { contentDescription = "Battery ${percent(view)} percent" }, verticalArrangement = Arrangement.Center) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Say("${percent(view)}%", ink.ink, 33f, Bold, Modifier.alignByBaseline(), line = 40f)
            Say(rangeOf(view) ?: "– ${view.units.distance}", ink.quiet, 25f, Semi, Modifier.alignByBaseline(), line = 40f)
        }
        Spacer(Modifier.height(2.dp))
        ChargeLine(view, ink, 9.dp)
    }

/** Charging: the battery where the speed stood. */
@Composable
private fun BigBattery(view: ClusterView, c: ClusterCharge, p: ClusterPlaces, ink: BoardInk) =
    Column(Modifier.fillMaxSize().semantics { contentDescription = "Battery ${percent(view)} percent" }, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.height(134.dp), contentAlignment = Alignment.Center) { Figure("${percent(view)}%", if (view.socPct?.roundToInt() == 100) "100%" else "00%", ink.ink, 150f, p.battery.w) }
        Spacer(Modifier.weight(1f))
        ChargeLine(view, ink, 22.dp, c.limitPct)
        Spacer(Modifier.height(8.dp))
    }

/** The road's limit, on a plain card with a line round it beside the speed. */
@Composable
private fun LimitSign(limit: String, ink: BoardInk) =
    Column(Modifier.fillMaxSize().border(3.dp, ink.quiet, RoundedCornerShape(13.dp)).semantics { contentDescription = "Speed limit $limit" }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        // a longer word than the English one is written as small as it takes to stand inside the line
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.padding(start = 6.dp, top = 3.dp, end = 6.dp)) {
            val word = Lang.t("LIMIT")
            val measure = rememberTextMeasurer(1)
            val wide = remember(word, measure) { measure.measure(word, TextStyle(fontFamily = NunitoSans, fontWeight = Bold, fontSize = 20.sp, letterSpacing = 0.sp), softWrap = false, maxLines = 1).size.width }
            Say("LIMIT", ink.quiet, 20f * ((constraints.maxWidth - 1f) / wide).coerceAtMost(1f), Bold, line = 23f)
        }
        Say(limit, ink.ink, if (limit.length < 3) 38f else 32f, Bold, line = 40f)
    }

/** The next turn, and below it when it arrives, how far that is and the battery there: as much of it as is known. */
@Composable
internal fun TripThird(t: ClusterTrip, ink: BoardInk, calm: Boolean) {
    val at = t.arrivalMs
    val facts = if (at == null) emptyList() else listOfNotNull(
        clock(Date(at)) to "Arrival", t.far?.let { it to "To go" },
        t.arrivalPct?.let { "$it%" to (if (t.stop != null) "Battery at the stop" else if (t.low) "Battery there, low" else "Battery there") })
    Column(Modifier.fillMaxSize().then(if (calm) Modifier else Modifier.background(ink.card, RoundedCornerShape(26.dp))).padding(horizontal = 30.dp), verticalArrangement = Arrangement.Center) {
        // the turn may lie behind the car by now: an old arrow is worse than none
        if (t.lost) { Say(t.where, ink.ink, 38f, line = 48f); Say("The trip goes on when it is back", ink.quiet, 26f, modifier = Modifier.padding(top = 6.dp), line = 33f); return@Column }
        Row(Modifier.height(186.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(26.dp)) {
            TurnArrow(t.turn, ink.ink, 156.dp)
            Column(Modifier.weight(1f)) {
                t.distance?.let { Say(it, ink.ink, 74f, Bold, line = 84f) }
                if (t.street.isBlank()) Say(t.where, ink.quiet, 28f) else Street(t.street, ink)
            }
        }
        if (facts.isNotEmpty()) {
            // under the arrow, and the second percent on this display says which one it is
            if (calm) Say(facts.joinToString("  ·  ") { (v, _) -> Lang.value(Lang.t(v)) } + if (t.arrivalPct != null) " " + Lang.t("there") else "", ink.quiet, 28f, modifier = Modifier.padding(start = 43.dp, top = 14.dp))
            else Facts(facts, ink)
        }
    }
}

/** A street on one line, or a long one smaller on two. */
@Composable
private fun Street(name: String, ink: BoardInk) = androidx.compose.foundation.layout.BoxWithConstraints {
    val measure = rememberTextMeasurer(4)
    val style = TextStyle(fontFamily = NunitoSans, fontWeight = Semi, fontSize = 38.sp, letterSpacing = 0.sp)
    val room = constraints.maxWidth
    val density = LocalDensity.current
    val short = remember(name, room, density) { measure.measure(name, style, softWrap = false, maxLines = 1).size.width <= room }
    Own(name, ink.ink, if (short) 38f else 29f, lines = if (short) 1 else 2, line = if (short) 48f else 36f)
}

/** Up to three numbers with what they are, under a line. */
@Composable
internal fun Facts(facts: List<Pair<String, String>>, ink: BoardInk, line: Boolean = true) {
    if (line) Spacer(Modifier.fillMaxWidth().height(2.dp).background(ink.track))
    Row(Modifier.fillMaxWidth().padding(top = if (line) 14.dp else 0.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        for ((number, what) in facts) Column {
            Say(number, ink.ink, 34f, Bold, line = 42f)
            Say(what, ink.quiet, 24f, line = 30f)
        }
    }
}

/**
 * No trip: this drive (in Park: the last one), with what it took. The range has its place under the speed already; it stands
 * here too only while there is no drive to tell of. [gauges]: the power gauge on the left tells the averages, in Park the whole
 * drive. Nothing known, nothing there.
 */
@Composable
private fun LastDrive(view: ClusterView, ink: BoardInk, gauges: Boolean) {
    val drive = view.trip.takeIf { it.tripKm > .1 && !(gauges && view.gear == Gear.P) }
    val big = drive?.let { "%.1f %s".format(java.util.Locale.US, view.units.distance(it.tripKm), view.units.distance) to (if (view.gear == Gear.P) "Last drive" else "This drive") }
        ?: rangeOf(view)?.let { it to "Range" } ?: return
    val facts = drive?.tripWhPerKm?.let { listOfNotNull(("${Efficiency.format(it, view.units)} ${view.units.efficiency}" to "Average").takeUnless { gauges },
        (it * drive.tripKm / 1000).takeIf { used -> used >= .1 }?.let { used -> "%.1f kWh".format(java.util.Locale.US, used) to "Used" }) }.orEmpty()
    Column(Modifier.fillMaxSize().background(ink.card, RoundedCornerShape(26.dp)).padding(horizontal = 30.dp), verticalArrangement = Arrangement.Center) {
        Say(big.first, ink.ink, 74f, Bold, line = 84f)
        Say(big.second, ink.quiet, 28f, modifier = Modifier.padding(bottom = if (facts.isEmpty()) 0.dp else 26.dp))
        if (facts.isNotEmpty()) Facts(facts, ink)
    }
}

/** What the car says about the charge: the power now, and below it what came in, when it is done and the range. */
@Composable
internal fun ChargeThird(view: ClusterView, c: ClusterCharge, ink: BoardInk) {
    Column(Modifier.fillMaxSize().background(ink.card, RoundedCornerShape(26.dp)).padding(horizontal = 30.dp), verticalArrangement = Arrangement.Center) {
        Row(Modifier.height(170.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            Bolt(ink, 108.dp)
            Column {
                if (c.kw == null) Say("Charging", ink.ink, 60f, Bold)
                else { Say(kilowatts(c.kw), ink.ink, 74f, Bold, line = 84f); Say("Into the battery", ink.quiet, 28f) }
            }
        }
        chargeFacts(view, c).takeIf { it.isNotEmpty() }?.let { Facts(it, ink) }
    }
}

internal fun kilowatts(kw: Double) = if (kw < 9.95) "%.1f kW".format(java.util.Locale.US, kw) else "${kw.roundToInt()} kW"

/** What is known of the charge besides its power, each with what it is. */
internal fun chargeFacts(view: ClusterView, c: ClusterCharge): List<Pair<String, String>> = listOfNotNull(
    c.addedKwh?.let { "%.1f kWh".format(java.util.Locale.US, it) to "Added" },
    c.doneMs?.let { clock(Date(it)) to (c.limitPct?.let { l -> "At $l%" } ?: "Ready") },
    rangeOf(view)?.let { it to "Range" })

/** A lightning bolt, drawn by us. */
@Composable
internal fun Bolt(ink: BoardInk, size: Dp) = Spacer(Modifier.size(size).drawBehind {
    val u = this.size.minDimension / 24f
    val p = androidx.compose.ui.graphics.Path().apply { moveTo(13.5f * u, 2.5f * u); lineTo(5f * u, 13.5f * u); lineTo(11f * u, 13.5f * u); lineTo(10f * u, 21.5f * u); lineTo(19f * u, 10f * u); lineTo(12.8f * u, 10f * u); close() }
    drawPath(p, ink.on); drawPath(p, ink.on, style = Stroke(1.6f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
})

/** The song in words only, on the plain ground, as near to the speed as the next turn is on its other side. */
@Composable
private fun SongWords(n: NowPlaying, ink: BoardInk) = Column(Modifier.fillMaxSize().padding(end = 34.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.End) {
    Own(n.title, ink.ink, 34f, Bold, lines = 2, line = 42f)
    val by = if (n.playing) n.artist else listOf(Lang.t("Paused"), n.artist).filter { it.isNotBlank() }.joinToString(" · ")
    if (by.isNotBlank()) Own(by, ink.quiet, 27f, modifier = Modifier.padding(top = 4.dp))
}
