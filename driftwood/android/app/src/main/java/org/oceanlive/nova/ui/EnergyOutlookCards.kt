package org.oceanlive.nova.ui

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.car.*
import org.oceanlive.nova.cluster.Units
import kotlin.math.*

@Composable internal fun ParallelRouteSwitch() {
    val app = LocalContext.current.applicationContext
    val prefs = remember(app) { app.getSharedPreferences(EnergyOutlook.PREFS, Context.MODE_PRIVATE) }
    var enabled by remember { mutableStateOf(prefs.getBoolean(EnergyOutlook.PARALLEL, false)) }
    Row(tile.toggleable(enabled, role = Role.Switch) {
        enabled = it
        prefs.edit().putBoolean(EnergyOutlook.PARALLEL, it).apply()
    }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 18.dp)) {
            Text("Estimate CoastPlay terrain", color = energyInk, fontSize = 21.sp)
            Text("Send your position and destination to Driftwood’s map service for an approximate route, and points along it to Open-Meteo for the weather. CoastPlay keeps guiding.",
                color = energyQuiet, fontSize = NovaType.Secondary)
        }
        Switch(checked = enabled, onCheckedChange = null)
    }
}

@Composable internal fun EffectsCard(effects: RangeEffects?, units: Units) {
    Column(tile.heightIn(min = 360.dp)) {
        Heading("What changes your range")
        Text(effects?.reference ?: "Waiting for measured range factors.", minLines = 2, color = energyQuiet, fontSize = NovaType.Secondary)
        val rows = effects?.rows.orEmpty()
        val scale = rows.maxOfOrNull { abs(units.distance(it.km).roundToInt()) }?.coerceAtLeast(1) ?: 1
        val track = energyQuiet.copy(alpha = .22f)
        val axis = energyQuiet
        for (row in rows) {
            val amount = units.distance(row.km).roundToInt()
            val label = if (amount > 0) "+$amount" else amount.toString()
            val tint = when {
                amount > 0 -> mint
                amount < 0 -> Color(0xffe5ab38)
                else -> energyQuiet
            }
            Row(Modifier.fillMaxWidth().height(100.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(.45f)) {
                    Text(row.name, color = energyQuiet, fontSize = 21.sp, maxLines = 1)
                    Text("$label ${units.distance}", color = tint, fontSize = 32.sp, lineHeight = 40.sp)
                }
                Canvas(Modifier.weight(.55f).height(44.dp)) {
                    drawLine(track, Offset(0f, center.y), Offset(size.width, center.y), 5.dp.toPx())
                    val end = center.x * (1f + amount.toFloat() / scale)
                    drawLine(tint, center, Offset(end, center.y), 16.dp.toPx())
                    drawLine(axis, Offset(center.x, 0f), Offset(center.x, size.height), 2.dp.toPx())
                }
            }
        }
    }
}

@Composable internal fun OutlookCard(chart: ArrivalOutlook, units: Units) {
    val current = chart.actual.last()
    val plan = chart.original.last().percent
    val end = chart.future.last().percent
    val diff = end.roundToInt() - plan.roundToInt()
    val quiet = energyQuiet
    val accent = mint
    val projection = energyAccent
    val warning = Color(0xffe5ab38)
    val note = when {
        end < 0 -> "Charging stop needed"
        plan < 0 -> "Now within range"
        diff == 0 -> "On plan"
        else -> "${abs(diff)} ${if (abs(diff)==1) "point" else "points"} ${if (diff>0) "above" else "below"} plan"
    }
    fun percent(v: Double) = if (v < 0) "Charge needed" else "${v.roundToInt()}%"
    val ahead = chart.future.last().km - current.km
    val target = if (chart.stop) "Stop" else "Destination"
    val all = chart.actual + chart.original + chart.future
    val top = (ceil((all.maxOf { it.percent } + .5)/5)*5).coerceAtMost(100.0)
    val bottom = (floor((all.minOf { it.percent } - .5)/5)*5).coerceAtLeast(0.0)
    val total = chart.future.last().km
    Column(tile.heightIn(min = 444.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Heading("Arrival outlook")
            Text(note, color = if (end < 0 || diff < 0) warning else accent, fontSize = 20.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Text("— Actual", color = accent, fontSize = NovaType.Secondary)
            Text("– – Original plan", color = quiet, fontSize = NovaType.Secondary)
            Text("··· Forecast", color = projection, fontSize = NovaType.Secondary)
        }
        Row {
            Column(Modifier.width(104.dp).height(184.dp).padding(end = 14.dp), verticalArrangement = Arrangement.SpaceBetween) {
                for (v in listOf(top,(top+bottom)/2,bottom)) Text("%.1f%%".format(v), color = quiet, fontSize = NovaType.Secondary)
            }
            Column(Modifier.weight(1f)) {
                Canvas(Modifier.fillMaxWidth().height(184.dp).padding(vertical = 11.dp)) {
                    fun x(km: Double) = (size.width * km / total).toFloat()
                    fun y(pct: Double) = (size.height * (top-pct)/(top-bottom)).toFloat()
                    for (v in listOf(top,(top+bottom)/2,bottom))
                        drawLine(quiet.copy(alpha=.22f), Offset(0f,y(v)), Offset(size.width,y(v)))
                    fun line(points: List<ChargePoint>, color: Color, dash: PathEffect? = null, scale: Double = 1.0) {
                        val path = Path()
                        var last: ChargePoint? = null
                        for (p in points) {
                            val prev = last
                            if (p.percent < 0) {
                                if (prev != null) {
                                    val zero = prev.km + (p.km-prev.km)*prev.percent/(prev.percent-p.percent)
                                    path.lineTo(x(zero*scale), y(0.0))
                                }
                                break
                            }
                            if (prev == null) path.moveTo(x(p.km*scale), y(p.percent))
                            else path.lineTo(x(p.km*scale), y(p.percent))
                            last = p
                        }
                        drawPath(path, color, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, pathEffect = dash))
                    }
                    val marker = x(current.km)
                    drawLine(quiet, Offset(marker,0f), Offset(marker,size.height))
                    line(chart.original, quiet, PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(),8.dp.toPx())),
                        total/chart.original.last().km)
                    line(chart.actual, accent)
                    line(chart.future, projection, PathEffect.dashPathEffect(floatArrayOf(1.dp.toPx(),7.dp.toPx())))
                    drawCircle(accent, 6.dp.toPx(), Offset(marker,y(current.percent)))
                }
                DistanceAxis(0.0, total, units, quiet)
                Layout(content = {
                    Text("Start", color = quiet, fontSize = NovaType.Secondary)
                    Text("Now", color = accent, fontSize = NovaType.Secondary)
                    Text("$target · ${units.distance(ahead).roundToInt()} ${units.distance} ahead", color = quiet, fontSize = NovaType.Secondary)
                }, modifier = Modifier.fillMaxWidth()) { children, constraints ->
                    val (start, now, goal) = children.map { it.measure(constraints.copy(minWidth = 0)) }
                    val w = constraints.maxWidth
                    val x = (w * current.km / total).roundToInt() - now.width/2
                    val gap = 8.dp.roundToPx()
                    layout(w, maxOf(start.height, now.height, goal.height)) {
                        if (x >= start.width + gap) start.place(0, 0)
                        val room = w - goal.width - gap - now.width
                        now.place(x.coerceIn(0, room.coerceAtLeast(0)), 0)
                        goal.place(w - goal.width, 0)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Planned · ${percent(plan)}", color = quiet, fontSize = 20.sp)
            Text("Updated · ${percent(end)}", color = energyInk, fontSize = 20.sp)
        }
        Text(chart.source, color = quiet, fontSize = NovaType.Secondary)
    }
}
