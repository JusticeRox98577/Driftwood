package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.oceanlive.nova.car.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.*

/** Pure: the 12 V page's lines under the voltage (StockLookTest). */
internal object StockV12Facts {
    /** The voltage the page is about: at rest, else the last one read. Null: none yet. */
    fun volts(s: V12UiState): Double? = s.verdict.restingV ?: s.lastVolts

    fun of(s: V12UiState, carLine: String?, now: Long): List<Pair<String, String>> = listOfNotNull(
        s.verdict.worstDip?.let { "Lowest when the car wakes" to "%.1f V".format(java.util.Locale.US, it) },
        v12Subline(s, now)?.let { "Measured" to it },
        carLine?.let { "From the car" to it.removePrefix("The car reads ") },
    )
}

@Composable internal fun V12Detail(back: () -> Unit, openPack: () -> Unit, origin: String) {
    val context = LocalContext.current
    val s by Battery12VGuard.state.collectAsState()
    val alerts by V12AlertsSetting.flow(context).collectAsState()
    val car = rememberLiveCar()
    val now by produceState(System.currentTimeMillis()) {
        while (true) { delay(15_000); value = System.currentTimeMillis() }
    }
    val history = remember(now) { TripLog.auxHistory.snapshot(now) }
    EnergyAuxPage(s, history, now, LiveText.v12Line(car), alerts, { V12AlertsSetting.set(context, it) },
        back, openPack, carDataLink(), origin = origin)
}

private fun voltage(v: Double?) = v?.let { "%.2f V".format(it) } ?: "—"
private fun mode(kind: V12Kind?) = when (kind) {
    V12Kind.Charging -> "DC-DC active"
    V12Kind.Dip -> "Wake dip"
    V12Kind.Loaded -> "Under load"
    V12Kind.Resting -> "Resting"
    null -> "Waiting for readings"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun EnergyAuxPage(
    s: V12UiState, history: AuxSnapshot, now: Long, carLine: String?, alerts: Boolean,
    setAlerts: (Boolean) -> Unit, back: () -> Unit, openPack: () -> Unit, choose: () -> Unit,
    initialDays: Int = 1, origin: String = "Battery"
) {
    val grade = s.verdict.health
    val tint = when (grade) {
        V12Health.Ok -> mint
        V12Health.Unknown -> energyQuiet
        else -> healthColor(grade)
    }
    val ink = energyInk
    val quiet = energyQuiet
    var days by remember { mutableIntStateOf(initialDays) }
    var help by remember { mutableStateOf(false) }
    val fresh = s.lastAt?.let { now - it in -15_000L..60_000L } == true
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        EnergyLink("‹  $origin", ink, back)
        Column(tile) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Heading("12 V battery")
                val label = if (grade == V12Health.Ok) "Healthy" else V12Grade.label(grade).replaceFirstChar { it.uppercase() }
                Text("● $label", color = tint, fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                @Composable fun readings(m: Modifier) {
                    Column(m) {
                        Text("Current voltage", color = quiet, fontSize = 18.sp)
                        Text(if (fresh) voltage(s.lastVolts) else "—", color = ink, fontSize = 48.sp,
                            fontWeight = FontWeight.SemiBold, lineHeight = 60.sp, maxLines = 1, modifier = Modifier.height(68.dp))
                        Text(if (fresh) mode(s.lastKind) else "Waiting for readings", color = quiet, fontSize = 18.sp)
                        val p = history.park
                        AuxRow("Last resting voltage", voltage(s.verdict.restingV))
                        AuxRow("Low at wake · 14 days", voltage(s.verdict.worstDip))
                        AuxRow("Last parked interval", p?.let {
                            val mins = (it.end - it.start) / 60000
                            when {
                                mins < 60 -> "$mins min"
                                mins % 60 == 0L -> "${mins / 60} h"
                                else -> "${mins / 60} h ${mins % 60} min"
                            }
                        } ?: "—")
                        AuxRow("While parked", p?.let { "%.2f → %.2f V".format(it.from, it.to) } ?: "—")
                        AuxRow("Voltage change", p?.let { "%+.2f V".format(it.to - it.from) } ?: "—")
                        Text(v12Advice(s) ?: "Health reflects resting voltage and dips at wake. The converter can raise the live reading.",
                            color = if (grade == V12Health.Ok || grade == V12Health.Unknown) quiet else tint,
                            fontSize = 18.sp, lineHeight = 23.sp, minLines = 3, modifier = Modifier.padding(top = 12.dp))
                    }
                }
                @Composable fun chart(m: Modifier) {
                    AuxChart(history.points, s.spark, now, days, { days = it }, m)
                }
                if (maxWidth >= 820.dp) Row(horizontalArrangement = Arrangement.spacedBy(30.dp)) {
                    readings(Modifier.weight(.45f))
                    chart(Modifier.weight(.55f))
                } else Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    readings(Modifier.fillMaxWidth())
                    chart(Modifier.fillMaxWidth())
                }
            }
        }
        Column(tile) {
            Heading("Settings")
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Tell me when it gets weak", color = ink, fontSize = 21.sp)
                    Text("A message and a card on Home", color = quiet, fontSize = 18.sp)
                }
                Switch(alerts, setAlerts, modifier = Modifier.semantics { contentDescription = "Tell me when it gets weak" })
            }
            Text(v12Subline(s, now) ?: "Waiting for a resting reading", color = quiet, minLines = 2,
                modifier = Modifier.padding(top = 12.dp))
            Text(carLine ?: "Vehicle reading unavailable", color = quiet, minLines = 1)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 10.dp)) {
                EnergyLink("Choose data source", ink, choose)
                EnergyLink(if (help) "Hide sensor guidance" else "About the car’s readings", ink) { help = !help }
                EnergyLink("Pack details", ink, openPack)
            }
            if (help) Text(V12_SENSOR_NOTE, color = quiet, modifier = Modifier.padding(top = 10.dp))
        }
    }
}

@Composable private fun AuxRow(label: String, value: String) {
    Box(Modifier.fillMaxWidth().height(1.dp).background(energyInk.copy(alpha = .12f)))
    Column(Modifier.fillMaxWidth().height(75.dp), verticalArrangement = Arrangement.Center) {
        Text(label, color = energyQuiet, fontSize = 20.sp, lineHeight = 26.sp, maxLines = 1)
        Text(value, color = energyInk, fontSize = 29.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable private fun AuxChart(
    history: List<AuxPoint>, resting: List<V12Point>, now: Long, days: Int, select: (Int) -> Unit, modifier: Modifier
) {
    val window = days * V12Rules.DAY_MS
    val points = remember(history, resting, now, days) {
        // Older installations have only the guard's resting samples. Keep their actual timestamps.
        (history + resting.mapNotNull { p -> p.rest?.let { AuxPoint(p.time, it, if (p.loaded) V12Kind.Loaded else V12Kind.Resting) } })
            .filter { now - it.at in -15_000L..window }.distinctBy { it.at }.sortedBy { it.at }
    }
    val low = remember(points) { points.minByOrNull { it.volts } }
    val high = remember(points) { points.maxOfOrNull { it.volts } }
    val bottom = floor(min(12.0, low?.volts ?: 12.0))
    val top = ceil(max(14.0, high ?: 14.0))
    val line = mint
    val quiet = energyQuiet
    val format = remember { SimpleDateFormat("MMM d · h:mm a", Locale.getDefault()) }
    fun stamp(p: AuxPoint) = format.format(Date(p.at))
    var selected by remember(days) { mutableStateOf<Long?>(null) }
    val pick = remember(points, selected) { selected?.let { t -> points.minByOrNull { abs(it.at - t) } } ?: points.lastOrNull() }
    fun fraction(p: AuxPoint) = (1f - (now - p.at).toFloat() / window).coerceIn(0f, 1f)
    Column(modifier.background(energyInk.copy(alpha = .06f), RoundedCornerShape(16.dp)).padding(18.dp)) {
        val options = listOf("24 h", "7 days", "30 days")
        val periods = listOf(1, 7, 30)
        EnergyTabs(options, options[periods.indexOf(days)]) { select(periods[options.indexOf(it)]) }
        Text(pick?.let { "${voltage(it.volts)} · ${stamp(it)} · ${mode(it.kind)}" } ?: "Waiting for voltage history",
            color = line, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, minLines = 2,
            modifier = Modifier.padding(top = 14.dp))
        Row(Modifier.fillMaxWidth().height(190.dp)) {
            Column(Modifier.width(75.dp).fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
                for (v in listOf(top, (top + bottom) / 2, bottom))
                    Text(if (v % 1 == 0.0) "${v.toInt()} V" else "%.1f V".format(v), color = quiet, fontSize = 18.sp)
            }
            Canvas(Modifier.weight(1f).fillMaxHeight().padding(vertical = 11.dp)
                .pointerInput(points, days) {
                    detectTapGestures { tap ->
                        val nearest = points.minByOrNull { abs(fraction(it) * size.width - tap.x) }
                        selected = nearest?.at?.takeUnless { it == points.lastOrNull()?.at }
                    }
                }) {
                for (i in 0..2) {
                    val y = size.height * i / 2
                    drawLine(quiet.copy(alpha = .24f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                }
                fun xy(p: AuxPoint) = Offset(fraction(p) * size.width, ((top - p.volts) / (top - bottom)).toFloat() * size.height)
                // One stroke and fill per chart even for a month of measurements.
                val trace = Path()
                val fill = Path()
                var prior: AuxPoint? = null
                for (p in points) {
                    val next = xy(p)
                    val prev = prior
                    if (prev == null || p.at - prev.at > 2 * AuxHistory.BUCKET) {
                        if (prev != null) {
                            fill.lineTo(xy(prev).x, size.height)
                            fill.close()
                        }
                        fill.moveTo(next.x, size.height)
                        trace.moveTo(next.x, next.y)
                        drawCircle(line, 2.5.dp.toPx(), next)
                    } else trace.lineTo(next.x, next.y)
                    fill.lineTo(next.x, next.y)
                    prior = p
                }
                prior?.let {
                    fill.lineTo(xy(it).x, size.height)
                    fill.close()
                    drawPath(fill, line.copy(alpha = .12f))
                    drawPath(trace, line, style = Stroke(2.5.dp.toPx()))
                }
                pick?.let {
                    val pos = xy(it)
                    drawLine(line.copy(alpha = .5f), pos, Offset(pos.x, size.height), 1.dp.toPx())
                    drawCircle(line, 5.dp.toPx(), pos)
                }
            }
        }
        Box(Modifier.fillMaxWidth().padding(start = 75.dp)) {
            val intervals = if (days == 7) 7 else if (days == 1) 4 else 6
            EnergyXTicks(intervals + 1, centred = false) { i ->
                when {
                    i == intervals -> "Now"
                    days == 1 -> "−${(intervals-i)*6} h"
                    else -> "−${(intervals-i)*days/intervals} d"
                }
            }
        }
        Text(low?.let { "Low ${voltage(it.volts)} · ${stamp(it)}" } ?: "Low —", color = quiet,
            modifier = Modifier.padding(top = 12.dp))
        Text("Tap the chart to inspect a reading.", color = quiet, fontSize = 18.sp, modifier = Modifier.padding(top = 8.dp))
    }
}
