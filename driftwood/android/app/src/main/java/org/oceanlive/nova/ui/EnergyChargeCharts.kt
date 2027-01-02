package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.oceanlive.nova.car.*
import kotlin.math.*

internal val chargeGold = Color(0xffe6a539)
internal data class ChargeBin(val date: LocalDate, val ac: Double, val dc: Double, val unknown: Double, val value: Double?)

internal fun chargingBins(first: LocalDate, today: LocalDate, zone: ZoneId, sessions: List<ChargeSession>,
    monthly: Boolean, metric: String): List<ChargeBin> {
    fun key(d: LocalDate) = if (monthly) d.withDayOfMonth(1) else d
    val supplied = sessions.isNotEmpty() && sessions.all { it.supplied != null }
    val groups = sessions.groupBy { key(it.start.tripDay(zone)) }
    return generateSequence(key(first)) { if (monthly) it.plusMonths(1) else it.plusDays(1) }.takeWhile { it <= today }.map { day ->
        val rows = groups[day].orEmpty()
        fun amount(c: ChargeSession): Double = when {
            metric == "Cost" -> c.cost ?: 0.0   // the page says how many have none
            supplied -> requireNotNull(c.supplied)
            else -> c.addedKwh
        }
        // each session in one of the three: what the car said counts also without a peak power
        val (known, rest) = rows.partition { it.hasInput }
        val ac = known.filter { !it.dc }.sumOf(::amount)
        val dc = known.filter { it.dc }.sumOf(::amount)
        val unknown = rest.sumOf(::amount)
        val value = when {
            rows.isEmpty() -> null
            metric == "Efficiency" -> ChargingStats(rows).efficiency
            metric == "Cost" && rows.all { it.cost == null } -> null
            else -> ac + dc + unknown
        }
        ChargeBin(day,ac,dc,unknown,value)
    }.toList()
}

/** Tap or drag across a chart; [pick] has the place as a fraction of its width. The gesture outlives a change of what the
 * chart shows, so it always calls the newest [pick]. */
@Composable internal fun Modifier.scrubChart(pick: (Float)->Unit): Modifier {
    val latest by rememberUpdatedState(pick)
    return pointerInput(Unit) { detectTapGestures { latest(it.x/size.width) } }
        .pointerInput(Unit) { detectHorizontalDragGestures(onDragStart = { latest(it.x/size.width) }) { c,_ -> latest(c.position.x/size.width) } }
}

@Composable internal fun ChargingBars(bins: List<ChargeBin>, monthly: Boolean, metric: String, supplied: Boolean) {
    if (bins.isEmpty()) return
    val unit = when (metric) { "Energy" -> "kWh"; "Efficiency" -> "%"; "Cost" -> energyMoney.code; else -> "" }
    val eff = metric == "Efficiency"
    val ticks = remember(bins,metric) { energyTicks(0.0, if (eff) 100.0 else bins.maxOf { it.value ?: 0.0 }) }
    val positions = remember(bins.size) { List(bins.size) { tickFraction(it,bins.size,true) } }
    var cursor by remember(bins,metric) { mutableStateOf<Float?>(null) }
    val index = cursor?.let { tripPick(it,positions) } ?: bins.indexOfLast { it.value != null }.coerceAtLeast(0)
    val b = bins[index]
    val date = b.date.format(DateTimeFormatter.ofPattern(if (monthly) "MMM yyyy" else "MMM d"))
    val v = b.value?.let { if (metric == "Cost") energyMoney.money(it) else "%.1f".format(it) + " " + unit } ?: "No reading"
    val quiet = energyQuiet
    val ac = mint
    val dc = energyAccent
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { ChartReading(date,v,energyInk) }
        Text("Tap or drag to inspect",color=quiet,fontSize=19.sp)
    }
    Row(Modifier.fillMaxWidth().height(190.dp)) {
        EnergyYTicks(ticks,unit,Modifier.width(120.dp).fillMaxHeight())
        Canvas(Modifier.weight(1f).fillMaxHeight().padding(vertical=10.dp).scrubChart { cursor=it }) {
            val step = size.width/bins.size
            val width = min(60.dp.toPx(),step*.7f)
            fun y(value: Double) = size.height*(1f-(value/ticks.first()).toFloat())
            for (tick in ticks) drawLine(quiet.copy(alpha=.22f),Offset(0f,y(tick)),Offset(size.width,y(tick)))
            for ((i,row) in bins.withIndex()) {
                val x = step*(i+.5f)
                if (i == index) drawLine(quiet.copy(alpha=.6f),Offset(x,0f),Offset(x,size.height),2.dp.toPx())
                val value = row.value ?: continue
                var base = 0.0
                fun segment(amount: Double, color: Color) {
                    if (amount <= 0) return
                    drawRect(color.copy(alpha=if(i==index)1f else .78f), Offset(x-width/2,y(base+amount)),
                        Size(width,y(base)-y(base+amount)))
                    base+=amount
                }
                if (eff) segment(value,ac) else {
                    segment(row.ac,ac)
                    segment(row.dc,dc)
                    segment(row.unknown,quiet)
                }
            }
        }
    }
    val fmt = DateTimeFormatter.ofPattern(if(monthly) "MMM yy" else if(bins.size>9) "d" else "MMM d")
    Box(Modifier.padding(start=120.dp)) {
        EnergyXTicks(bins.size,labelWidth=if(monthly)64 else if(bins.size>9)26 else 76) { bins[it].date.format(fmt) }
    }
    Row(Modifier.height(38.dp),horizontalArrangement=Arrangement.spacedBy(26.dp)) {
        if (eff) TripLine("Stored ÷ supplied · matched sessions only")
        else {
            TripLine("●  AC",ac)
            TripLine("●  DC",dc)
            if (bins.any { it.unknown > 0 }) TripLine("●  Unknown")
            TripLine(if (metric == "Cost") "Recorded cost" else if (supplied) "Energy supplied" else "Energy added")
        }
    }
}

private fun ChargeSession.socCurve() = detail.powerBySoc.mapNotNull { (key,v) ->
    key.toDoubleOrNull()?.let { it to v }
}.sortedBy { it.first }

/** One place on the curve: [at] percent (or minutes), what this charge had there, and what the ones before had on average. */
internal class CurvePoint(val at: Double, val now: Double?, val usual: Double?)

/** Pure: this charge's [points] with the average ([usual]) at the same places, and on from there as far as that is known, to [limit] at most (null: no further). */
internal fun curvePoints(points: List<Pair<Double, Double>>, usual: Map<Double, Double>, limit: Double?): List<CurvePoint> {
    val here = points.map { (at, kw) -> CurvePoint(at, kw, usual[at]) }
    if (limit == null || points.isEmpty()) return here
    val all = here + usual.keys.filter { it > points.last().first && it <= limit }.sorted().map { CurvePoint(it, null, usual[it]) }
    return if (usualLine(all)) all else here   // (one alone is no line, and no reason for a longer chart)
}
/** Pure: whether the average has two places side by side, so that there is a line of it. */
internal fun usualLine(all: List<CurvePoint>) = all.zipWithNext().any { (a, b) -> a.usual != null && b.usual != null }

/** A dashed line. Not drawLine: Android before 9 leaves its dashes out, and the line is a plain one (seen in the car, 2027-01-02). */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.dashedLine(color: Color, from: Offset, to: Offset, width: Float, effect: PathEffect) =
    drawPath(androidx.compose.ui.graphics.Path().apply { moveTo(from.x, from.y); lineTo(to.x, to.y) }, color, style = androidx.compose.ui.graphics.drawscope.Stroke(width, pathEffect = effect))

@Composable private fun CurveKey(color: Color, name: String) = Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
    Canvas(Modifier.size(14.dp)) { drawCircle(color) }
    Text(name, color = energyInk, fontSize = 19.sp, maxLines = 1)
}

/** [limit]: this charge runs, and goes to there. */
@Composable internal fun PowerCurve(session: ChargeSession, history: List<ChargeSession>, limit: Double? = null) {
    val soc = remember(session.detail.powerBySoc) { session.socCurve() }
    val bySoc = soc.size >= 2
    val points = remember(soc, session.curveKw, session.durationMs) {
        if (bySoc) soc else session.curveKw.mapIndexed { i,p -> i*session.durationMs/60000.0/max(1,session.curveKw.lastIndex) to p.toDouble() }
    }
    if(points.size < 2 || points.last().first <= points.first().first) {
        Box(Modifier.fillMaxWidth().height(320.dp),contentAlignment=Alignment.Center) { TripLine("Waiting for power readings") }
        return
    }
    val compare = remember(history,bySoc,session.start,session.dc) {
        if (!bySoc || session.peakKw <= 0) emptyMap() else history.asSequence()
            .filter { it.start < session.start && it.peakKw > 0 && it.dc == session.dc && it.detail.powerBySoc.isNotEmpty() }
            .take(12).flatMap { it.socCurve().asSequence() }.groupBy({it.first},{it.second}).mapValues { it.value.average() }
    }
    val all = remember(points,compare,limit,bySoc) { curvePoints(points,compare,limit.takeIf { bySoc }) }
    val usual = usualLine(all)
    val first = all.first().at
    val span = all.last().at-first
    val positions = remember(all) { drivePositions(all.map { it.at to 0.0 }) }
    // until it is touched it stands where the charge is now
    var cursor by remember(session.start,bySoc) { mutableStateOf<Float?>(null) }
    val index = cursor?.let { tripPick(it,positions) } ?: points.lastIndex
    val xUnit = if(bySoc) "%" else " min"
    val quiet = energyQuiet
    val tint = mint
    val ticks = energyTicks(0.0,max(points.maxOf { it.second },if (usual) all.maxOf { it.usual ?: 0.0 } else 0.0))
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(28.dp),verticalAlignment=Alignment.CenterVertically) {
        if (usual) { CurveKey(tint,"This charge"); CurveKey(chargeGold,"Your average") }
        else Text(if (bySoc) "Power by state of charge" else "Power by elapsed time",color=quiet,fontSize=19.sp)
        Spacer(Modifier.weight(1f))
        Text("Tap or drag to inspect",color=quiet,fontSize=19.sp,maxLines=1)
    }
    Row(Modifier.fillMaxWidth().height(45.dp),horizontalArrangement=Arrangement.spacedBy(20.dp),verticalAlignment=Alignment.CenterVertically) {
        val at = all[index]
        Text("%.1f".format(at.at)+xUnit,color=quiet,fontSize=21.sp,maxLines=1)
        at.now?.let { Text("%.1f kW".format(it),color=tint,fontSize=25.sp,maxLines=1) }
        if (usual) at.usual?.let { Text("%.1f kW".format(it),color=chargeGold,fontSize=25.sp,maxLines=1) }
    }
    Row(Modifier.fillMaxWidth().height(190.dp)) {
        EnergyYTicks(ticks,"kW",Modifier.width(122.dp).fillMaxHeight())
        Canvas(Modifier.weight(1f).fillMaxHeight().padding(vertical=10.dp).scrubChart { cursor=it }) {
            fun y(v: Double) = size.height*(1f-(v/ticks.first()).toFloat())
            for (tick in ticks) drawLine(quiet.copy(alpha=.22f),Offset(0f,y(tick)),Offset(size.width,y(tick)))
            fun path(of: (CurvePoint) -> Double?) = androidx.compose.ui.graphics.Path().apply {
                var on = false
                for ((i,p) in all.withIndex()) { val v = of(p); if (v == null) { on = false; continue }; val x = positions[i]*size.width; if (on) lineTo(x,y(v)) else moveTo(x,y(v)); on = true }
            }
            fun line(width: androidx.compose.ui.unit.Dp, dash: PathEffect? = null) = androidx.compose.ui.graphics.drawscope.Stroke(width.toPx(),pathEffect=dash)
            if (usual) drawPath(path { it.usual },chargeGold.copy(alpha=.75f),style=line(2.dp,PathEffect.dashPathEffect(floatArrayOf(9.dp.toPx(),7.dp.toPx()))))
            drawPath(path { it.now },tint,style=line(3.5.dp))
            val at = all[index]; val x = positions[index]*size.width
            drawLine(quiet,Offset(x,0f),Offset(x,size.height))
            if (usual) at.usual?.let { drawCircle(chargeGold,5.dp.toPx(),Offset(x,y(it))) }
            at.now?.let { drawCircle(tint,6.dp.toPx(),Offset(x,y(it))) }
        }
    }
    Box(Modifier.padding(start=122.dp)) {
        EnergyXTicks(5,centred=false) { "%.1f".format(first+span*it/4)+xUnit }
    }
    Spacer(Modifier.height(18.dp))
}
