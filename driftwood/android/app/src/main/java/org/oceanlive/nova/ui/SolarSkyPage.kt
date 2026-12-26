package org.oceanlive.nova.ui

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import org.oceanlive.nova.R
import org.oceanlive.nova.car.*
import org.oceanlive.nova.cluster.Units

private fun solarEnergy(kwh: Double) =
    if (kwh < 1) "%.0f Wh".format(kwh * 1000) else "%.2f kWh".format(kwh)

@Composable internal fun SolarSkyPage(trips: List<Trip>, units: Units, panel: Modifier, ink: Color, quiet: Color) {
    val owner = LocalLifecycleOwner.current
    var today by remember { mutableStateOf(LocalDate.now()) }
    var report by remember { mutableStateOf(SolarReport()) }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                var previous: SolarReport? = null
                while (true) {
                    val date = LocalDate.now()
                    val input = SolarBridge.latest
                    val now = SystemClock.elapsedRealtime()
                    if (previous !== input || today != date) {
                        today = date
                        report = input.validated(now, date)
                        previous = input
                    } else if (report.watts != null && now - (report.sampledAtElapsedMs ?: 0L) > 30000L) {
                        report = report.copy(watts = null)
                    }
                    delay(2000)
                }
            } finally { report = SolarReport() }
        }
    }
    val sun = Color(0xffffbf57)
    val producing = (report.watts ?: 0.0) > 0
    val price by TripLog.pricePerKwh.collectAsState()
    var editing by remember { mutableStateOf(false) }
    val date = today
    val days = report.days
    Column(panel, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("SolarSky", fontSize = 24.sp, color = ink)
            report.watts?.let { Text(if (producing) "Generating" else "Idle", color = if (producing) sun else quiet, fontSize = 19.sp) }
        }
        if (report.empty) Text("Solar roof data is unavailable from the vehicle bridge.", color = quiet, fontSize = 18.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            report.watts?.let { EnergyFigure("Roof output", "%.0f W".format(it), if (producing) sun else ink) }
            days[date]?.let { EnergyFigure("Today", solarEnergy(it), ink) }
        }
        SolarRoof(producing, sun)
    }
    if (days.isNotEmpty()) {
        val periods = remember(days, date) {
            listOf("Today" to 1, "7 days" to 7, "30 days" to 30, "365 days" to 365, "All recorded" to null)
                .filter { (_, count) -> count == null || days.keys.any { it > date.minusDays(count.toLong()) } }
        }
        var selected by remember { mutableStateOf("7 days") }
        val period = periods.firstOrNull { it.first == selected } ?: periods.last()
        val summary = remember(days, date, period, trips, price) {
            solarPeriod(days, date, period.second, trips, price, ZoneId.systemDefault())
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, _) in periods) Text(label, fontSize = 18.sp, color = ink, modifier = Modifier
                .background(ink.copy(alpha = if (label == period.first) .18f else .05f), RoundedCornerShape(18.dp))
                .clickable { selected = label }.padding(14.dp))
        }
        if (summary != null) {
            Column(panel) {
                Text("Generation history", color = ink, fontSize = 22.sp)
                EnergyFact("Generated", solarEnergy(summary.kwh))
                if (summary.daily.size > 1) {
                    EnergyFact("Average per recorded day", solarEnergy(summary.kwh / summary.daily.size))
                    SolarHistory(summary.daily, quiet, sun)
                }
                summary.equivalentKm?.let { EnergyFact("Range equivalent", "%.1f ".format(units.distance(it)) + units.distance) }
                summary.contribution?.let { EnergyFact("Share of recorded driving energy", "%.1f%%".format(it)) }
                summary.cost?.let { EnergyFact("Electricity value", TripText.money(it)) }
                Text(price?.let { "Edit electricity rate  ·  %.3f / kWh".format(it) } ?: "Set price per kWh",
                    color = ink, fontSize = 18.sp, modifier = Modifier.clickable { editing = true }.padding(vertical = 16.dp))
                if (summary.equivalentKm != null)
                    Text("Range uses measured driving on the recorded days. Roof power can also supply vehicle systems.", color = quiet)
            }
        }
    }
    if (report.lifetimeKwh != null || report.yearKwh != null) Column(panel) {
        Text("Vehicle counters", color = ink, fontSize = 22.sp)
        report.yearKwh?.let { EnergyFact("Year to date", solarEnergy(it)) }
        report.lifetimeKwh?.let { lifetime ->
            EnergyFact("Lifetime generation", solarEnergy(lifetime))
            price?.let { EnergyFact("Value at current rate", TripText.money(lifetime * it)) }
        }
    }
    if (editing) EnergyPriceDialog { editing = false }
}

@Composable private fun SolarHistory(days: Map<LocalDate, Double>, quiet: Color, sun: Color) {
    val bars = remember(days) {
        val fmt = DateTimeFormatter.ofPattern(if (days.size > 31) "MMM yy" else "MMM d")
        val totals = if (days.size > 31) days.entries.groupBy { it.key.withDayOfMonth(1) }
            .mapValues { (_, group) -> group.sumOf { it.value } } else days
        totals.entries.reversed().take(24).map { it.key.format(fmt) to it.value }
    }
    val max = bars.maxOf { it.second }
    Text(if (days.size > 31) "Monthly totals · latest 24 recorded months" else "Daily totals · newest first", color = quiet)
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 12.dp)) {
        for ((label, kwh) in bars) Column(Modifier.width(92.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(solarEnergy(kwh), color = quiet)
            Box(Modifier.height(100.dp).width(34.dp), contentAlignment = Alignment.BottomCenter) {
                if (kwh > 0) Box(Modifier.fillMaxWidth().fillMaxHeight((kwh/max).toFloat()).background(sun, RoundedCornerShape(5.dp)))
            }
            Text(label, color = quiet)
        }
    }
}

@Composable private fun SolarRoof(producing: Boolean, sun: Color) {
    val car = ImageBitmap.imageResource(R.drawable.car_top)
    val phase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(producing) {
        while (producing) {
            phase.floatValue = (SystemClock.elapsedRealtime() % 1800) / 1800f
            delay(80)
        }
    }
    val paths = remember {
        // Paired traces in the coordinate system of the stock roof artwork.
        listOf(Triple(76,402,576), Triple(57,412,558), Triple(38,402,540), Triple(19,412,522),
            Triple(74,706,612), Triple(53,706,626), Triple(32,706,640)).map { (dx, edge, end) ->
            val turn = end + if (end > edge) -12 else 12
            Path().apply {
                moveTo(dx.toFloat(), edge.toFloat())
                lineTo(dx.toFloat(), turn.toFloat())
                lineTo(dx - 9f, turn.toFloat())
                lineTo(dx - 9f, end.toFloat())
                lineTo(0f, end.toFloat())
            }
        }
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.widthIn(max = 540.dp).fillMaxWidth().aspectRatio(620f/278f)) {
            withTransform({
                translate(size.width, 0f)
                rotate(90f, Offset.Zero)
                scale(size.width / 620f, size.width / 620f, Offset.Zero)
            }) {
                drawImage(car, dstSize = IntSize(278, 620))
                if (producing) {
                    val pulse = Stroke(3.5f, cap = StrokeCap.Round, join = StrokeJoin.Round,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(26f, 65f), -phase.floatValue * 91f))
                    for (sign in listOf(1f, -1f)) withTransform({
                        translate(138.5f, -26.5f)
                        scale(sign * .82f, .82f, Offset.Zero)
                    }) {
                        for (path in paths) {
                            drawPath(path, sun.copy(alpha = .38f), style = Stroke(3f))
                            drawPath(path, sun, style = pulse)
                        }
                    }
                }
            }
        }
    }
}
