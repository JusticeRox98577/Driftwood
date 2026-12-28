package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt
import org.oceanlive.nova.car.SolarReport

internal fun solarClock(hour: Int, minute: Int = 0) =
    (if (hour%12 == 0) "12" else (hour%12).toString()) +
        (if (minute == 0) "" else ":%02d".format(minute)) + (if (hour%24 < 12) " am" else " pm")

@Composable private fun Modifier.scrubSolar(count: Int, bars: Boolean, select: (Int) -> Unit): Modifier =
    scrubChart { x -> select((if (bars) (x*count).toInt() else (x*count).roundToInt()).coerceIn(0,count-1)) }

@Composable private fun SolarGraph(values: List<Double?>, unit: String, sun: Color,
    typical: Map<Int,Double>?, selected: Int?, select: (Int)->Unit, label: (Int)->String) {
    val quiet = energyQuiet
    val bars = typical == null
    val ticks = energyTicks(0.0,maxOf(values.filterNotNull().maxOrNull() ?: 0.0,typical?.values?.maxOrNull() ?: 0.0))
    val count = values.size
    val avg = values.filterNotNull().takeIf { it.isNotEmpty() }?.average()
    Row(Modifier.fillMaxWidth().padding(top=8.dp)) {
        EnergyYTicks(ticks,unit,Modifier.width(126.dp).height(244.dp))
        Column(Modifier.weight(1f)) {
            Canvas(Modifier.fillMaxWidth().padding(vertical=12.dp).height(220.dp).scrubSolar(count,bars,select)) {
                val slot = size.width/count
                fun x(i: Int) = (i + if (bars) .5f else 0f)*slot
                fun y(v: Double) = size.height*(1-(v/ticks.first()).toFloat())
                val dash = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(),7.dp.toPx()))
                for (t in ticks) drawLine(quiet.copy(alpha=.22f),Offset(0f,y(t)),Offset(size.width,y(t)),1.dp.toPx())
                if (bars) {
                    for ((i,v) in values.withIndex()) if (v != null) {
                        val h = maxOf(2f,size.height-y(v))
                        drawRect(sun.copy(alpha=if (selected == null || selected == i) 1f else .52f),
                            Offset(x(i)-slot*.32f,size.height-h),Size(slot*.64f,h))
                    }
                    if (avg != null) drawLine(quiet,Offset(0f,y(avg)),Offset(size.width,y(avg)),2.dp.toPx(),pathEffect=dash)
                } else {
                    // Draw contiguous runs only. A missing hour is neither zero nor an interpolation.
                    fun line(series: List<Double?>, reference: Boolean) {
                        var i = 0
                        while (i < count) {
                            val first = series[i]
                            if (first == null) { i++; continue }
                            val start = i
                            val path = Path().apply { moveTo(x(start),y(first)) }
                            while (i+1<count && series[i+1]!=null) {
                                i++
                                path.lineTo(x(i),y(requireNotNull(series[i])))
                            }
                            val color = if (reference) quiet else sun
                            if (i == start) drawCircle(color,4.dp.toPx(),Offset(x(i),y(first)))
                            else {
                                drawPath(path,color,style=Stroke(width=if(reference) 2.dp.toPx() else 4.dp.toPx(),
                                    pathEffect=if(reference) dash else null))
                                if (!reference) {
                                    path.lineTo(x(i),size.height)
                                    path.lineTo(x(start),size.height)
                                    path.close()
                                    drawPath(path,Brush.verticalGradient(listOf(sun.copy(alpha=.38f),sun.copy(alpha=.02f))))
                                }
                            }
                            i++
                        }
                    }
                    line(values,false)
                    line(List(count) { typical?.get(it) },true)
                    val peak = values.indices.filter { values[it]!=null }.maxByOrNull { values[it] ?: 0.0 }
                    if (peak != null) drawCircle(sun,6.dp.toPx(),Offset(x(peak),y(requireNotNull(values[peak]))))
                }
                if (selected != null) {
                    drawLine(quiet,Offset(x(selected),0f),Offset(x(selected),size.height),2.dp.toPx())
                    values[selected]?.let { drawCircle(sun,7.dp.toPx(),Offset(x(selected),y(it))) }
                }
            }
            EnergyXTicks(if (bars) count else 5,centred=bars,labelWidth=if (bars) 115 else 92) { if (bars) label(it) else solarClock(it*6) }
        }
    }
}

@Composable internal fun SolarCurve(report: SolarReport,sun: Color) {
    var index by remember { mutableStateOf<Int?>(null) }
    val high = report.peak
    val selected = index
    fun watts(v: Double?) = v?.let { "%.0f W".format(it) } ?: "—"
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        Text("Hourly roof power · W",color=energyInk,fontSize=20.sp)
        Text(if (high == null) "Peak —" else "Peak ${watts(high.second)} · ${solarClock(high.first/60,high.first%60)}",color=sun,fontSize=20.sp)
    }
    SolarGraph(List(24) { report.hours[it] },"W",sun,report.typical,selected,{ index=it }) { "" }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        Text("━ Today",color=sun,fontSize=19.sp)
        Text("┄ Typical day · previous 30 days",color=energyQuiet,fontSize=19.sp)
    }
    Text(when {
        selected != null -> "${solarClock(selected)}    Today ${watts(report.hours[selected])}    Typical ${watts(report.typical[selected])}"
        report.hours.isEmpty() -> "Waiting for today’s roof readings"
        report.typical.isEmpty() -> "Typical values need 3 prior days per hour. Tap or drag to inspect."
        else -> "Tap or drag to compare hourly readings"
    },color=sun,fontSize=19.sp,modifier=Modifier.height(38.dp),maxLines=1)
}

internal fun solarBins(days: Map<LocalDate,Double>,today: LocalDate,period: Int?): List<Pair<LocalDate,Double?>> {
    val start = period?.let { today.minusDays(it-1L) } ?: days.keys.minOrNull() ?: today
    val monthly = period == null || period >= 365
    val yearly = monthly && ChronoUnit.MONTHS.between(start,today) >= 48
    fun group(d: LocalDate) = when { yearly -> d.withDayOfYear(1); monthly -> d.withDayOfMonth(1); else -> d }
    val sums = days.filterKeys { it in start..today }.entries.groupBy { group(it.key) }.mapValues { e -> e.value.sumOf { it.value } }
    return generateSequence(group(start)) { if (yearly) it.plusYears(1) else if (monthly) it.plusMonths(1) else it.plusDays(1) }
        .takeWhile { it <= today }.map { it to sums[it] }.toList()
}

@Composable internal fun SolarBars(days: Map<LocalDate,Double>,today: LocalDate,period: Int?,factor: Double?,unit: String,sun: Color) {
    val bins = remember(days,today,period) { solarBins(days,today,period) }
    val values = bins.map { (_,value) -> factor?.let { value?.times(it) } }
    val yearly = period == null && ChronoUnit.MONTHS.between(bins.first().first,today) >= 48 && bins.size < 48
    val fmt = DateTimeFormatter.ofPattern(when { yearly -> "yyyy"; period == null || period >= 365 -> "MMM yy"; else -> "MMM d" })
    val avg = values.filterNotNull().takeIf { it.isNotEmpty() }?.average()
    var index by remember(period,today) { mutableStateOf<Int?>(null) }
    val i = index?.takeIf { it in bins.indices }
    Row(Modifier.fillMaxWidth().padding(top=10.dp),horizontalArrangement=Arrangement.SpaceBetween) {
        Text(when { yearly -> "Yearly"; period == null || period >= 365 -> "Monthly"; else -> "Daily" }+" · "+unit,color=energyInk,fontSize=20.sp)
        Text(avg?.let { "┄ Average %.2f %s".format(it,unit) } ?: "Average —",color=energyQuiet,fontSize=20.sp)
    }
    SolarGraph(values,unit,sun,null,i,{ index=it }) { bins[it].first.format(fmt) }
    Text(when {
        days.isEmpty() -> "No recorded generation in this period"
        factor == null -> "Range needs measured driving in the last 30 days"
        i == null -> "Tap or drag to inspect recorded totals"
        else -> bins[i].first.format(fmt)+"   "+(values[i]?.let { "%.2f %s".format(it,unit) } ?: "No reading")
    },color=sun,fontSize=19.sp,modifier=Modifier.height(38.dp))
}
