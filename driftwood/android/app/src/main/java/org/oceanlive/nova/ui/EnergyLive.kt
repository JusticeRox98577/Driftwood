package org.oceanlive.nova.ui

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlin.math.abs

@Composable internal fun EnergyHeadline(vararg stats: Metric) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (stats.size == 4 && maxWidth < 860.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                EnergyHeadline(stats[0], stats[1])
                EnergyHeadline(stats[2], stats[3])
            }
            return@BoxWithConstraints
        }
        val size = when {
            stats.size == 4 -> if (maxWidth >= 1050.dp) 50 else 38
            stats.size == 3 && maxWidth < 650.dp -> 28
            stats.size == 3 && maxWidth < 900.dp -> 40
            stats.size == 3 && maxWidth < 1080.dp -> 54
            maxWidth >= 900.dp -> 68
            maxWidth >= 650.dp -> 48
            else -> 30
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            for (metric in stats) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(metric.label, color = energyQuiet, fontSize = (if (this@BoxWithConstraints.maxWidth < 550.dp) 15 else 19).sp, lineHeight = 25.sp, maxLines = 1)
                    val number = metric.value.substringBefore(' ')
                    val unit = metric.value.substringAfter(' ', "")
                    Row(Modifier.height((size * 1.38f).dp)) {
                        Text(number, color = metric.tint ?: energyInk, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.alignByBaseline(), maxLines = 1,
                            fontSize = (if (metric.value == "Charge needed") 23f else if (number.length > 6) size * .76f else size.toFloat()).sp,
                            lineHeight = (size * 1.22f).sp)
                        Text(" $unit", color = energyQuiet, modifier = Modifier.alignByBaseline(),
                            maxLines = 1, fontSize = (if (size >= 48) 22 else 15).sp)
                    }
                    Text(metric.note ?: " ", color = energyQuiet, fontSize = if (stats.size >= 3) 17.sp else NovaType.Secondary, lineHeight = 22.sp, maxLines = 1)
                }
            }
        }
    }
}

internal fun powerScale(peak: Double) = when {
    peak <= 5 -> 5
    peak <= 10 -> 10
    peak <= 25 -> 25
    peak <= 50 -> 50
    peak <= 100 -> 100
    peak <= 200 -> 200
    else -> 500
}

@Composable internal fun LivePowerCard(points: List<Pair<Double, Double>>, chartHeight: androidx.compose.ui.unit.Dp) {
    val owner = LocalLifecycleOwner.current
    val preview = LocalInspectionMode.current
    val last = points.lastOrNull()
    val power = last?.second?.takeIf { it.isFinite() }
    val peak = points.maxOfOrNull { if (it.second.isFinite()) abs(it.second) else 0.0 } ?: 0.0
    // Expand only when a new peak crosses a tick boundary. The chart never
    // shrinks at a stop or when an older reading scrolls off the left edge.
    var scale by remember { mutableIntStateOf(5) }
    val axis = maxOf(scale, powerScale(peak))
    SideEffect { if (scale != axis) scale = axis }
    val quiet = energyQuiet
    val accent = energyAccent
    val clock = remember { mutableDoubleStateOf(SystemClock.elapsedRealtime() / 1000.0) }
    val visible = points.any { it.second.isFinite() }
    LaunchedEffect(owner, visible, preview) {
        if (visible && !preview) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                clock.doubleValue = SystemClock.elapsedRealtime() / 1000.0
                delay(50)
            }
        }
    }
    val path = remember { Path() }
    Column(tile) {
        val label = if (power != null && power < 0) "Into pack" else "Pack draw"
        Heading("$label · " + (power?.let { "%.1f kW".format(abs(it)) } ?: "—"))
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.width(82.dp).height(chartHeight), verticalArrangement = Arrangement.SpaceBetween) {
                val ticks = if (chartHeight >= 400.dp) listOf(axis, axis / 2.0, 0, -axis / 2.0, -axis)
                    else listOf(axis, 0, -axis)
                for (tick in ticks)
                    Text(tick.toString().removeSuffix(".0"), color = quiet, fontSize = NovaType.Secondary, lineHeight = 20.sp, maxLines = 1)
            }
            Column(Modifier.weight(1f)) {
                Canvas(Modifier.fillMaxWidth().height(chartHeight).padding(vertical = 10.dp)) {
                    val middle = size.height / 2
                    for (i in 0..4) {
                        val y = size.height * i / 4
                        drawLine(quiet.copy(alpha = if (i == 2) .65f else .22f), Offset(0f,y), Offset(size.width,y))
                    }
                    // Read the clock only during drawing. One sample interval of delay
                    // lets the right edge advance smoothly between real observations.
                    val right = if (preview) last?.first ?: 0.0 else clock.doubleValue - 2.0
                    path.reset()
                    var previous: Double? = null
                    clipRect {
                        for ((time, value) in points) {
                            if (!value.isFinite()) { previous = null; continue }
                            val x = size.width * (1 + (time - right) / 60.0).toFloat()
                            val y = middle * (1 - value / axis).toFloat()
                            val before = previous
                            if (before == null || time - before > 3.5) {
                                path.moveTo(x,y)
                                drawCircle(accent, 3.dp.toPx(), Offset(x,y))
                            } else path.lineTo(x,y)
                            previous = time
                        }
                        drawPath(path, accent, style = Stroke(3.dp.toPx(), join = StrokeJoin.Round))
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Last 60 seconds", color = quiet, fontSize = NovaType.Secondary)
                    Text("kW", color = quiet, fontSize = NovaType.Secondary)
                }
            }
        }
    }
}
