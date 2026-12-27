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

// Keep one extra interval at either end of the one-minute graph. An unavailable
// sample interrupts the line instead of inserting a zero or clearing the trace.
internal fun powerWindow(old: List<Pair<Double, Double>>, now: Double, kw: Double?): List<Pair<Double, Double>> =
    old.filter { now - it.first in 0.0..65.0 && it.first < now }.takeLast(34) +
        (now to (kw?.takeIf { it in -500.0..500.0 }?.let { -it } ?: Double.NaN))

@Composable internal fun NowHeadline(efficiency: Metric?, range: Metric) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val size = when {
            maxWidth >= 900.dp -> 68
            maxWidth >= 650.dp -> 48
            else -> 30
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            for (metric in listOf(efficiency ?: Metric("Current efficiency", "—", "Last 5 seconds"), range)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(metric.label, color = energyQuiet, fontSize = 19.sp, lineHeight = 25.sp, maxLines = 1)
                    val number = metric.value.substringBefore(' ')
                    val unit = metric.value.substringAfter(' ', "")
                    Row(Modifier.height((size * 1.38f).dp)) {
                        Text(number, color = metric.tint ?: energyInk, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.alignByBaseline(), maxLines = 1,
                            fontSize = (if (number.length > 6) size * .76f else size.toFloat()).sp,
                            lineHeight = (size * 1.22f).sp)
                        Text(" $unit", color = energyQuiet, modifier = Modifier.alignByBaseline(),
                            maxLines = 1, fontSize = (if (size >= 48) 22 else 15).sp)
                    }
                    Text(metric.note ?: " ", color = energyQuiet, fontSize = NovaType.Secondary, lineHeight = 22.sp, maxLines = 1)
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

@Composable internal fun LivePowerCard(points: List<Pair<Double, Double>>) {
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
            Column(Modifier.width(82.dp).height(267.dp), verticalArrangement = Arrangement.SpaceBetween) {
                for (tick in listOf(axis, 0, -axis))
                    Text(tick.toString(), color = quiet, fontSize = NovaType.Secondary, lineHeight = 20.sp, maxLines = 1)
            }
            Column(Modifier.weight(1f)) {
                Canvas(Modifier.fillMaxWidth().height(267.dp).padding(vertical = 10.dp)) {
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
