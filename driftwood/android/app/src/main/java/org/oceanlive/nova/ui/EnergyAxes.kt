package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextAlign
import kotlin.math.*

/** Include zero, round outwards, and select a readable step without clipping negative regeneration. */
internal fun energyTicks(minimum: Double, maximum: Double): List<Double> {
    val bottom = min(0.0, minimum)
    val top = max(0.0, maximum)
    if (top == bottom) return listOf(1.0, .75, .5, .25, 0.0)
    val raw = (top - bottom) / 5
    val magnitude = 10.0.pow(floor(log10(raw)))
    val step = (listOf(1.0, 2.0, 2.5, 5.0).firstOrNull { it * magnitude >= raw } ?: 10.0) * magnitude
    return (ceil(top / step).toInt() downTo floor(bottom / step).toInt()).map { it * step }
}

internal fun tickText(value: Double, step: Double, unit: String): String {
    val decimals = (0..5).firstOrNull { n ->
        val v = step * 10.0.pow(n)
        abs(v - round(v)) < 1e-7
    } ?: 6
    return "%.${decimals}f %s".format(value, unit)
}

@Composable internal fun EnergyYTicks(ticks: List<Double>, unit: String, modifier: Modifier) {
    val step = ticks.first() - ticks[1]
    Column(modifier.padding(end = 12.dp), verticalArrangement = Arrangement.SpaceBetween) {
        for (v in ticks) Text(tickText(v, step, unit), modifier = Modifier.fillMaxWidth(),
            color = energyQuiet, fontSize = 18.sp, lineHeight = 20.sp, maxLines = 1, textAlign = TextAlign.End)
    }
}

/** Bar ticks sit at slot centres. Continuous time ticks include both edges. */
internal fun tickFraction(i: Int, count: Int, centred: Boolean): Float =
    if (centred || count == 1) (i + .5f) / count else i.toFloat() / (count - 1)

internal fun tickIndices(count: Int, capacity: Int): List<Int> {
    if (count <= 0 || capacity <= 0) return emptyList()
    val n = min(count, capacity)
    if (n == 1) return listOf(count - 1)
    return List(n) { (it.toDouble() * (count - 1) / (n - 1)).roundToInt() }
}

@Composable internal fun EnergyXTicks(count: Int, centred: Boolean = true, labelWidth: Int = 108, label: (Int) -> String) {
    val color = energyQuiet
    BoxWithConstraints(Modifier.fillMaxWidth().height(34.dp)) {
        val capacity = (maxWidth.value / labelWidth).toInt().coerceAtLeast(1)
        val indices = tickIndices(count, capacity)
        // Leave space at both edges for labels clamped to the chart bounds.
        val ticks = if (count > capacity && capacity > 3) tickIndices(count, (capacity * 2 / 3).coerceAtLeast(3)) else indices
        Canvas(Modifier.fillMaxWidth().height(7.dp)) {
            drawLine(color.copy(alpha = .5f), Offset.Zero, Offset(size.width, 0f))
            for (i in if (centred && count <= 60) (0 until count) else ticks) {
                val x = tickFraction(i, count, centred) * size.width
                drawLine(color, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
            }
        }
        Layout(content = {
            for (i in ticks) Text(label(i), color = color, fontSize = 18.sp, lineHeight = 20.sp, maxLines = 1)
        }, modifier = Modifier.fillMaxWidth().padding(top = 9.dp)) { children, bounds ->
            val slots = children.map { it.measure(bounds.copy(minWidth = 0)) }
            layout(bounds.maxWidth, slots.maxOfOrNull { it.height } ?: 0) {
                slots.forEachIndexed { j, slot ->
                    val centre = tickFraction(ticks[j], count, centred) * bounds.maxWidth
                    slot.place((centre - slot.width / 2f).roundToInt().coerceIn(0, bounds.maxWidth - slot.width), 0)
                }
            }
        }
    }
}
