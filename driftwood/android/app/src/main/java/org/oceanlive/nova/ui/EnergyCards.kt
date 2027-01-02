package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.car.*
import org.oceanlive.nova.cluster.Units
import kotlin.math.*

internal val energyInk @Composable get() = if (Stock.on) Stock.colours.ink else NovaColors.Ink
internal val energyQuiet @Composable get() = if (Stock.on) lerp(Stock.colours.quiet, Stock.colours.ink, .28f) else NovaColors.Muted
internal val energyAccent @Composable get() = if (!Stock.on) NovaColors.Cyan else
    if (energyInk.luminance() > .5f) Color(0xffb6baf4) else Color(0xff535a99)
internal val mint @Composable get() = if (energyInk.luminance() > .5f) Color(0xff69d9b1) else Color(0xff087654)
internal val tile @Composable get() = Modifier.fillMaxWidth()
    .background(if (Stock.on) Stock.colours.body else NovaColors.Glass, RoundedCornerShape(14.dp))
    .padding(24.dp)

@Composable internal fun Heading(value: String, modifier: Modifier = Modifier) {
    Text(value, color = energyInk, fontSize = 25.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold,
        modifier = modifier.padding(bottom = 14.dp))
}

@Composable internal fun EnergyTabs(labels: List<String>, current: String, sun: Boolean = false, pick: (String) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scroll = maxWidth < (labels.size * 119).dp
        Row(Modifier.fillMaxWidth().then(if (scroll) Modifier.horizontalScroll(rememberScrollState()) else Modifier),
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            for (label in labels) {
                val active = label == current
                val bg = when {
                    !active -> energyInk.copy(alpha = .08f)
                    sun -> Color(0xffffc65d)
                    Stock.on -> Color(0xff7077a9)
                    else -> NovaColors.Cyan
                }
                Box((if (scroll) Modifier.width(141.dp) else Modifier.weight(1f)).heightIn(min = 54.dp)
                    .background(bg, RoundedCornerShape(32.dp)).clickable { pick(label) }.padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center) {
                    Text(label, color = if (!active) energyInk else if (bg.luminance() > .4f) Color.Black else Color.White,
                        fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

internal data class Metric(val label: String, val value: String, val note: String? = null,
    val tint: Color? = null, val status: Color? = null, val onClick: (() -> Unit)? = null)

@Composable internal fun Metrics(vararg items: Metric?, large: Boolean = false, cards: Boolean = false, stable: Boolean = false) {
    val present = items.filterNotNull()
    if (present.isEmpty()) return
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cols = (maxWidth.value / (if (large) 315 else 238)).toInt().coerceIn(1, 3)
        val groups = present.chunked(cols)
        val card = tile
        val fixed = stable || cards
        val density = androidx.compose.ui.platform.LocalDensity.current
        // Mixed-font units and the status dot can change intrinsic text height by a pixel.
        fun slot(sp: Int) = if (fixed) Modifier.height(with(density) { sp.sp.toDp() }) else Modifier
        val lines = if (fixed) 1 else Int.MAX_VALUE
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            for (group in groups) Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                for (m in group) {
                    val tap = m.onClick?.let { Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = it) } ?: Modifier
                    Column(Modifier.weight(1f).then(tap).then(if (cards) Modifier.fillMaxHeight().then(card) else Modifier),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(if (m.onClick != null) m.label + " ↗" else m.label, color = energyQuiet, fontSize = 19.sp, lineHeight = 25.sp, modifier = slot(27), maxLines = lines)
                        val unit = m.value.substringAfter(' ', "")
                        val number = m.value.substringBefore(' ')
                        val size = when {
                            fixed -> if (this@BoxWithConstraints.maxWidth.value / group.size < 300) 32 else 39
                            large && group.size <= 2 && number.length <= 5 -> 70
                            number.length >= 7 -> 33
                            group.size == 3 || cards -> 39
                            else -> 50
                        }
                        Text(androidx.compose.ui.text.buildAnnotatedString {
                            append(number)
                            if (unit.isNotEmpty()) {
                                pushStyle(androidx.compose.ui.text.SpanStyle(fontSize = 22.sp, color = energyQuiet))
                                append(" " + Lang.t(unit))
                                pop()
                            }
                        }, modifier = slot(size + 12), maxLines = lines, color = m.tint ?: energyInk, fontWeight = FontWeight.SemiBold, fontSize = size.sp, lineHeight = (size * 1.18f).sp)
                        (m.note ?: if (fixed) " " else null)?.let { Text(it, modifier = slot(26), maxLines = lines, color = m.status ?: energyQuiet, fontSize = NovaType.Secondary, lineHeight = 22.sp) }
                    }
                }
            }
        }
    }
}

@Composable internal fun Level(soc: Double?, target: Double? = null, reserve: Boolean = false, showPercent: Boolean = true) {
    if (soc == null && !reserve) return
    val track = energyInk.copy(alpha = .18f)
    val fill = when {
        soc == null -> Color.Transparent
        soc <= 10 -> Color(0xffe55751)
        soc <= 20 -> Color(0xffe5ab38)
        else -> mint
    }
    val ink = energyInk
    Row(Modifier.fillMaxWidth().padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        if (showPercent) Text(if (soc == null) "—" else "%.0f%%".format(soc), color = ink, fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 40.sp,
            modifier = Modifier.width(125.dp))
        Box(Modifier.weight(1f).height(55.dp).background(track, RoundedCornerShape(50))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(((soc ?: 0.0) / 100).toFloat()).background(fill, RoundedCornerShape(50)))
            if (target != null) Canvas(Modifier.matchParentSize()) {
                val x = (target / 100 * size.width).toFloat().coerceIn(2f, size.width - 2f)
                drawLine(ink, Offset(x, 0f), Offset(x, size.height), 3.dp.toPx())
            }
        }
    }
}

internal fun distanceLabels(firstKm: Double, lastKm: Double, units: Units, divisions: Int): List<String> {
    val first = units.distance(firstKm)
    val step = units.distance(lastKm - firstKm) / divisions
    return (0..divisions).map { i ->
        val value = first + step * i
        val pattern = when {
            abs(value - round(value)) < 1e-6 -> "%.0f"
            step < .1 -> "%.2f"
            else -> "%.1f"
        }
        pattern.format(value) + " " + units.distance
    }
}

@Composable internal fun DistanceAxis(first: Double, last: Double, units: Units, color: Color) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val divisions = when {
            maxWidth >= 620.dp -> 4
            maxWidth >= 480.dp -> 3
            maxWidth >= 320.dp -> 2
            else -> 1
        }
        val labels = distanceLabels(first, last, units, divisions)
        Column {
            Canvas(Modifier.fillMaxWidth().height(9.dp)) {
                for (i in 0..divisions) {
                    val x = size.width * i / divisions
                    drawLine(color, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.5.dp.toPx())
                }
            }
            Layout(content = {
                labels.forEach { Text(it, color = color, fontSize = NovaType.Secondary, maxLines = 1) }
            }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) { children, constraints ->
                val ticks = children.map { it.measure(constraints.copy(minWidth = 0)) }
                val width = constraints.maxWidth
                layout(width, ticks.maxOf { it.height }) {
                    ticks.forEachIndexed { i, tick ->
                        val x = width * i / divisions - tick.width / 2
                        tick.place(x.coerceIn(0, width - tick.width), 0)
                    }
                }
            }
        }
    }
}

@Composable internal fun Trace(points: List<Pair<Double,Double>>, color: Color, units: Units,
    signed: Boolean = false, suffix: String = "") {
    if (points.size < 2) return
    val x0 = points.first().first
    val span = points.last().first - x0
    if (span <= 0) return
    val low = points.minOf { it.second }
    val high = points.maxOf { it.second }
    val pad = max(.1, (high-low)*.12)
    val bottom = if (signed) min(0.0,low-pad) else max(0.0, low-pad)
    val top = if (signed) max(0.0,high+pad) else min(100.0,high+pad)
    val quiet = energyQuiet
    Row {
        Column(Modifier.width(if (signed) 146.dp else 104.dp).height(178.dp).padding(end = 12.dp), verticalArrangement = Arrangement.SpaceBetween) {
            for (v in listOf(top,(top+bottom)/2,bottom)) Text(if (signed) "%.3f kWh/%s".format(v, units.distance) else "%.1f".format(v)+suffix, color = quiet, fontSize = 18.sp, maxLines = 1)
        }
        Column(Modifier.weight(1f)) {
            Canvas(Modifier.fillMaxWidth().height(178.dp).padding(vertical = 10.dp)) {
                fun y(v: Double) = (size.height * (top-v)/(top-bottom)).toFloat()
                fun x(v: Double) = (size.width * (v-x0)/span).toFloat()
                for (v in listOf(top,(top+bottom)/2,bottom))
                    drawLine(quiet.copy(alpha=.24f), Offset(0f,y(v)), Offset(size.width,y(v)))
                if (signed) drawLine(quiet, Offset(0f,y(0.0)), Offset(size.width,y(0.0)),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(9f,8f)))
                val path = Path()
                points.forEachIndexed { i, (a,b) -> if (i == 0) path.moveTo(x(a),y(b)) else path.lineTo(x(a),y(b)) }
                drawPath(path, color, style = Stroke(3.dp.toPx(), join = StrokeJoin.Round))
                val baseline = if (signed) y(0.0) else size.height
                path.lineTo(size.width, baseline)
                path.lineTo(0f, baseline)
                path.close()
                drawPath(path, color.copy(alpha=.11f))
                drawCircle(color, 6.dp.toPx(), Offset(size.width,y(points.last().second)))
            }
            DistanceAxis(x0, points.last().first, units, quiet)
        }
    }
}

internal fun cruiseDistance(units: Units) = if (units == Units.MI) "10 mi" else "16.1 km"

internal fun Cruise.learningLabel() = when {
    learned -> "Range unavailable"
    sampledKm >= CRUISE_MIN_KM -> "Needs a second drive"
    else -> "Learning · ${(100 * sampledKm / CRUISE_MIN_KM).toInt().coerceIn(0, 99)}%"
}

@Composable internal fun SpeedCard(speeds: List<Cruise>, units: Units) {
    if (speeds.isEmpty()) return
    var chosen by remember(units) { mutableIntStateOf(if (units == Units.MI) 65 else 110) }
    val current = speeds.firstOrNull { it.speed == chosen } ?: speeds.first()
    val longest = speeds.mapNotNull { it.km }.maxOrNull() ?: 0.0
    fun speed(c: Cruise) = "${c.speed} ${units.speed}"
    Column(tile) {
        Heading("Range at speed")
        for (row in speeds) {
            val selected = current == row
            val km = row.km
            val fraction = when {
                km == null && !row.learned -> row.sampledKm / CRUISE_MIN_KM
                km != null && longest > 0 -> km / longest
                else -> 0.0
            }
            Row(Modifier.fillMaxWidth().background(if (selected) energyAccent.copy(alpha=.14f) else Color.Transparent,
                RoundedCornerShape(24.dp)).clickable { chosen = row.speed }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(speed(row), color = energyInk, modifier = Modifier.width(118.dp), fontSize = 19.sp)
                Box(Modifier.weight(1f).height(12.dp).background(energyQuiet.copy(alpha=.2f), RoundedCornerShape(50))) {
                    if (fraction > 0) Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.toFloat().coerceAtMost(1f))
                        .background(if (km == null) energyAccent else mint, RoundedCornerShape(50)))
                }
                Text(km?.let { "${units.distance(it).roundToInt()} ${units.distance}" } ?: row.learningLabel(),
                    modifier = Modifier.width(206.dp).padding(start = 10.dp), maxLines = 1, color = if (km == null) energyQuiet else energyInk, fontSize = 19.sp)
            }
        }
        val sample = "%.1f %s".format(units.distance(current.sampledKm), units.distance)
        Text(if (current.learned) "Based on $sample near ${speed(current)}"
            else "$sample near ${speed(current)} · Needs ${cruiseDistance(units)} across two drives",
            color = if (current.learned) mint else energyQuiet, minLines = 2)
    }
}
// General Li-ion thermal management reference, not Fisker BMS limits.
// https://www.sciencedirect.com/science/article/pii/S0017931023008931
internal enum class PackBand { Cool, Normal, Warm }

internal fun packBand(c: Double): PackBand? = when {
    !c.isFinite() -> null
    c < 15 -> PackBand.Cool
    c <= 35 -> PackBand.Normal
    else -> PackBand.Warm
}

internal fun energyTemperature(c: Double, units: Units) =
    if (units == Units.MI) "%.0f °F".format(c * 1.8 + 32) else "%.1f °C".format(c)

internal fun dailyTotals(records: List<Pair<Long,Double>>): Map<java.time.LocalDate,Double> {
    val zone = java.time.ZoneId.systemDefault()
    return records.groupBy { java.time.Instant.ofEpochMilli(it.first).atZone(zone).toLocalDate() }
        .mapValues { (_, items) -> items.sumOf { it.second } }.toSortedMap()
}

@Composable internal fun DailyChart(daily: Map<java.time.LocalDate, Double>, unit: String, tint: Color) {
    if (daily.isEmpty()) return
    val visible = daily.entries.toList().takeLast(31)
    val ticks = energyTicks(0.0, visible.maxOf { it.value })
    val max = ticks.first()
    val fmt = java.time.format.DateTimeFormatter.ofPattern("MMM d")
    var day by remember(daily) { mutableStateOf(visible.last().key) }
    ChartReading(day.format(fmt), "%.1f ".format(daily.getValue(day)) + unit, tint)
    val gutter = 124.dp
    Row(Modifier.fillMaxWidth()) {
        EnergyYTicks(ticks, unit, Modifier.width(gutter).height(166.dp))
        val grid = energyQuiet.copy(alpha=.22f)
        Box(Modifier.weight(1f).padding(vertical = 10.dp)) {
            Canvas(Modifier.fillMaxWidth().height(146.dp)) {
                for (i in ticks.indices) {
                    val y = size.height * i / ticks.lastIndex
                    drawLine(grid, Offset(0f,y), Offset(size.width,y))
                }
            }
            Row(Modifier.fillMaxWidth()) {
                for (entry in visible) {
                    Column(Modifier.weight(1f).clickable { day = entry.key }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.height(146.dp).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                            Box(Modifier.widthIn(max = 68.dp).fillMaxWidth(.72f).fillMaxHeight((entry.value/max).toFloat())
                                .background(tint.copy(alpha = if (entry.key == day) 1f else .6f), RoundedCornerShape(4.dp)))
                        }
                    }
                }
            }
        }
    }
    Box(Modifier.fillMaxWidth().padding(start = gutter)) {
        EnergyXTicks(visible.size) { visible[it].key.format(fmt) }
    }
    if (daily.size > 31) Text("Latest 31 recorded days", color = energyQuiet)
}
