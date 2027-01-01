package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.car.*
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.icc.OffPeak
import org.oceanlive.nova.icc.LiveCatalog
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlin.math.*

internal enum class ChargeView(val label: String) {
    Main("Charging"), Efficiency("Charging efficiency"), Insights("Charging insights"),
    Sessions("Charging sessions"), Rates("Electricity rates")
}

internal data class ChargingExample(val active: ChargeSession?, val rates: ChargeRates, val view: ChargeView,
    val metric: String = "Energy", val session: Boolean = false, val state: String? = null)

private fun Double?.shown(format: String) = this?.let { format.format(it) } ?: "—"
private fun ChargeSession.averagePower() = if (!unseen && durationMs > 0) addedKwh * 3600000 / durationMs else null
internal fun ChargeSession.sourceLabel() = ChargeSource.entries.find { it.name == detail.source && detail.ownPrice }?.label
    ?: detail.input?.name ?: when { dc -> "Likely DC"; peakKw > 0 -> "Likely AC"; else -> "Unknown source" }
private val periods = listOf("7 days","30 days","365 days","All recorded")

@Composable internal fun ChargingPage(live: EnergyData, units: Units, history: List<ChargeSession>,
    initial: String, view: ChargeView, open: (ChargeView)->Unit, enabled: Boolean, example: ChargingExample?,
    range: Metric, settings: @Composable ()->Unit, target: Double?, reads: ChargingReads?) {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    val zone = remember { ZoneId.systemDefault() }
    val today by produceState(LocalDate.now(zone)) {
        if (!preview) while(true) { delay(60000); value=LocalDate.now(zone) }
    }
    var period by remember { mutableStateOf(initial) }
    var metric by remember { mutableStateOf(example?.metric ?: "Energy") }
    var rates by remember { mutableStateOf(example?.rates ?: ChargeRates.read(context)) }
    val fallback by TripLog.pricePerKwh.collectAsState()
    val kept = remember(history) { keptSince(history.map { it.start },TripStore.MAX_CHARGES,zone) }
    val (first, rows) = remember(history,period,today,kept) { chargeDays(history,period,today,zone,kept) }
    val stats = remember(rows) { ChargingStats(rows) }
    if (view != ChargeView.Main) {
        if (!preview) androidx.activity.compose.BackHandler { open(ChargeView.Main) }
        EnergyLink("‹  Charging  ·  $period",energyInk) { open(ChargeView.Main) }
    }
    when(view) {
        ChargeView.Main -> {
            val active = if (preview) example?.active else TripLog.live.collectAsState().value?.session
            val status = if (enabled && !preview) rememberChargeNow(rememberCarSignals(),rememberLiveCar(),reads) else null
            val cheap = if (enabled && !preview) rememberCheapHours(reads?.startStop?.state) else null
            val charging = status?.doing?.let { it == ChargeWords.Doing.CHARGING } ?: (live.plugged == true && (live.chargingKw ?: 0.0) > 0)
            val power = live.chargingKw ?: reads?.startStop?.state?.powerKw?.takeIf { charging }
            val input = status?.input ?: active?.detail?.input
            val headline = when {
                example?.state != null -> example.state
                status?.doing == ChargeWords.Doing.ERROR -> "Charging error"
                charging && input != null -> "$input charging"
                charging -> active?.let { it.sourceLabel() + " · Charging" } ?: "Charging"
                cheap?.waiting == true -> "Scheduled"
                status?.doing != null -> status.doing.words
                live.plugged == false -> "Unplugged"
                live.plugged == true -> "Plugged in"
                else -> "Charging status unavailable"
            }
            val level = live.soc
            val limit = target ?: live.limit
            val km = live.range
            val ratio = if (level != null && level > 0 && limit != null && limit >= level) limit / level else null
            val targetRange = if (ratio != null && km != null) units.distance(km * ratio) else null
            val available = live.remaining?.takeUnless { REMAINING in live.unconfirmed }
            val perHour = if (available != null && available > 0 && km != null && power != null)
                units.distance(km * power / available) else null
            val minutes = live.minutes?.takeIf { it in 0.0..1440.0 }
            val done = (if (limit == 100.0) null else status?.doneAt) ?: minutes?.let { System.currentTimeMillis() + (it * 60000).toLong() }
            val source = rates.source(active?.peakKw ?: power ?: 0.0, input)
            val rate = remember(rates,source,done?.div(60000),fallback,System.currentTimeMillis()/60000) {
                val now = System.currentTimeMillis()
                rates.rate(source,now,done ?: now) ?: fallback
            }
            val left = if (ratio != null && available != null && rate != null) available*(ratio-1)*rate else null
            val atLimit = Metric(limit?.let { "Range at %.0f%%".format(it) } ?: "Range at limit",
                targetRange.shown("%.0f "+units.distance), if (targetRange != null) "Estimated" else null)
            Column(tile) {
                Heading(headline)
                if (charging) Metrics(Metric("Charging power",power.shown("%.1f kW"),perHour?.let { "≈ %.0f ${units.distance}/h".format(it) }),
                    Metric("Time remaining",minutes?.let { TripText.duration(it.roundToLong()*60000) } ?: "—",
                        done?.let { "Est. ready "+TripText.time(it) }),atLimit,stable=true)
                else Metrics(Metric("Current charge",level.shown("%.0f%%"),available?.let { "%.1f kWh".format(it) }),range,atLimit,stable=true)
                Level(level,limit,reserve=true)
                Spacer(Modifier.height(14.dp))
                Metrics(Metric("Target",limit.shown("%.0f%%")),
                    if (charging) Metric("Cost remaining",energyMoney.money(left),"Est. before losses") else Metric("Energy added",live.added.shown("%.1f kWh")),
                    if (charging) range else Metric("Time to limit",minutes.shown("%.0f min")),stable=true)
                if (charging) Metrics(Metric("Pack voltage",live.volts.shown("%.0f V"),"Unconfirmed".takeIf { LiveCatalog.PACK_V in live.unconfirmed }),
                    Metric("Pack current",live.amps.shown("%.1f A"),"Unconfirmed".takeIf { LiveCatalog.PACK_A in live.unconfirmed }),
                    Metric("Est. rate",energyMoney.rate(rate)),stable=true)
            }
            if (active != null || charging) Column(tile) {
                Heading(if (charging) "Live charging curve" else "Session so far")
                if (active != null) PowerCurve(active,history)
                else Box(Modifier.height(320.dp)) { TripLine("Waiting for charging samples") }
                val sessionRate = remember(active?.start,active?.end?.div(60000),rates,source,fallback) {
                    active?.let { rates.rate(source,it.start,it.end) ?: fallback }
                }
                val cost = if (sessionRate!=null && active!=null) (active.takenKwh ?: active.addedKwh)*sessionRate else null
                Metrics(Metric("Elapsed",active?.let { TripText.duration(it.durationMs) } ?: "—"),
                    Metric("Peak",active?.peakKw?.takeIf { it > 0 }.shown("%.1f kW")),
                    Metric("Average",active?.averagePower().shown("%.1f kW")),stable=true)
                Metrics(Metric("Energy added",(active?.addedKwh ?: live.added).shown("%.1f kWh")),
                    Metric("Range added",live.addedKm?.let { units.distance(it) }.shown("%.1f "+units.distance),live.addedKm?.let { "Unconfirmed" }),
                    Metric("Est. session cost",energyMoney.money(cost)),stable=true)
            }
            settings()
            EnergyLink("Electricity rates  ›",energyInk) { open(ChargeView.Rates) }
            Heading("Charging history")
            EnergyTabs(periods,period) { period=it }
            Column(tile) {
                val ac = rows.count { it.hasInput && !it.dc }
                val dc = rows.count { it.dc }
                val days = today.toEpochDay()-first.toEpochDay()+1
                val full = rows.isNotEmpty() && rows.all { it.supplied != null }
                val total = if (full) stats.supplied else stats.added
                Metrics(Metric(if(full) "Energy supplied" else "Energy added", total.takeIf { rows.isNotEmpty() }.shown("%.1f kWh"),
                    if(rows.isNotEmpty()) "%.1f kWh/day".format(total/days) else null),
                    Metric("Cost",energyMoney.money(stats.cost),stats.meanRate?.let { if(stats.allPriced) energyMoney.rate(it) else "${stats.priced.size} of ${rows.size} priced" }),
                    Metric("Sessions",rows.size.toString(),"≈ $ac AC · $dc DC"+(if(stats.estimated>0) " · ${stats.estimated} est." else "")),stable=true)
                EnergyTabs(listOf("Energy","Cost","Efficiency"),metric) { metric=it }
                if (kept != null && kept == first) TripLine("Driftwood keeps the last ${TripStore.MAX_CHARGES} sessions, so this starts ${kept.format(java.time.format.DateTimeFormatter.ofPattern("MMM d, yyyy"))}")
                val monthly = period == "365 days" || period == "All recorded"
                val bins = remember(rows,first,today,metric,monthly) { chargingBins(first,today,zone,rows,monthly,metric) }
                if (bins.any { it.value != null }) ChargingBars(bins,monthly,metric,full)
                else Box(Modifier.height(307.dp).fillMaxWidth(),contentAlignment=Alignment.Center) {
                    TripLine(when {
                        rows.isEmpty() -> "No recorded sessions in this period"
                        metric == "Cost" -> "Add session costs to see this chart"
                        else -> "Waiting for both supplied and stored energy"
                    })
                }
            }
            Metrics(Metric("Charging efficiency",stats.efficiency.shown("%.1f%%"),"${stats.matched.size} matched",onClick={open(ChargeView.Efficiency)}),
                Metric("Charging insights",energyMoney.rate(stats.meanRate),"Average rate",onClick={open(ChargeView.Insights)}),
                Metric("Charging sessions",rows.size.toString(),"View or edit",onClick={open(ChargeView.Sessions)}), cards=true,stable=true)
        }
        ChargeView.Rates -> RateSettings(rates) { next ->
            rates = next
            if (!preview) ChargeRates.prefs(context).edit().putString("rates",next.json()).apply()
        }
        ChargeView.Efficiency -> ChargeEfficiency(stats)
        ChargeView.Insights -> ChargeInsights(stats,history,today,zone)
        ChargeView.Sessions -> Sessions(rows,history,units,rates,example?.session == true)
    }
}

@Composable private fun ChargeEfficiency(stats: ChargingStats) {
    val share = stats.efficiency
    val tint = mint
    val quiet = energyQuiet
    Column(tile) {
        Heading("Charging efficiency")
        Row(verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.weight(1f),contentAlignment=Alignment.Center) {
                Canvas(Modifier.size(224.dp).padding(18.dp)) {
                    val stroke=Stroke(width=24.dp.toPx())
                    drawCircle(quiet.copy(alpha=.23f),style=stroke)
                    if (share != null) {
                        drawArc(chargeGold,-90f,360f,false,style=stroke)
                        drawArc(tint,-90f,share.toFloat()*3.6f,false,style=stroke)
                    }
                }
                Text(share.shown("%.1f%%"),fontSize=36.sp,color=energyInk)
            }
            Column(Modifier.weight(1.6f)) {
                EnergyFact("Supplied by charger",stats.supplied.takeIf { share != null }.shown("%.2f kWh"))
                EnergyFact("Stored in battery",stats.stored.takeIf { share != null }.shown("%.2f kWh"),mint)
                EnergyFact("Used or lost",(stats.supplied-stats.stored).takeIf { share != null }.shown("%.2f kWh"),chargeGold)
            }
        }
        TripLine("${stats.matched.size} of ${stats.sessions.size} sessions have matching energy readings")
    }
    ChargeCounters(stats.sessions)
}

@Composable private fun ChargeCounters(rows: List<ChargeSession>) {
    Column(tile) {
        Heading("Charging subsystem readings")
        val fields = ChargeUse.entries.map { use ->
            val entries = rows.mapNotNull { it.detail.deltas[use.name] }
            Metric(use.label,entries.takeIf { it.isNotEmpty() }?.sum().shown("%.2f kWh"),"${entries.size} of ${rows.size} sessions")
        }
        for (pair in fields.chunked(2)) Metrics(*pair.toTypedArray(),stable=true)
        Text("Counter units are assumed to be kWh. These readings may overlap and are excluded from the efficiency calculation.",color=energyQuiet,fontSize=20.sp)
    }
}

@Composable private fun ChargeInsights(stats: ChargingStats, all: List<ChargeSession>, today: LocalDate, zone: ZoneId) {
    val s=stats.sessions
    val dated=s.filterNot { it.unseen }
    val avg=dated.map { it.durationMs }.average().takeIf { it.isFinite() }
    val soc=s.filter { it.socStart!=null && it.socEnd!=null }
    val typical=if(soc.isEmpty()) "—" else "%.0f%% → %.0f%%".format(soc.map { it.socStart!! }.average(),soc.map { it.socEnd!! }.average())
    val recent=chargeDays(all,"90 days",today,zone).second
    val annual=ChargingStats(recent).let { if(it.allPriced) it.cost else null }?.takeIf { all.any { it.start.tripDay(zone)<=today.minusDays(89) } }?.times(365.0/90)
    val saved=s.mapNotNull { it.detail.saving }
    val known=s.filter { it.hasInput }
    val ac=known.filterNot { it.dc }.sumOf { it.addedKwh }
    val dc=known.filter { it.dc }.sumOf { it.addedKwh }
    Column(tile) {
        Heading("Energy added by charger type")
        val green=mint
        val blue=energyAccent
        val quiet=energyQuiet
        Canvas(Modifier.fillMaxWidth().height(26.dp)) {
            drawRect(quiet.copy(alpha=.2f))
            if (stats.added>0) {
                drawRect(green,size=size.copy(width=size.width*(ac/stats.added).toFloat()))
                drawRect(blue,topLeft=Offset(size.width*(ac/stats.added).toFloat(),0f),size=size.copy(width=size.width*(dc/stats.added).toFloat()))
            }
        }
        Spacer(Modifier.height(18.dp))
        fun share(x:Double) = if(stats.added>0) "%.1f%%".format(100*x/stats.added) else "—"
        Metrics(Metric("AC",share(ac),"%.1f kWh".format(ac),tint=green),Metric("DC",share(dc),"%.1f kWh".format(dc),tint=blue),
            Metric("Unknown",share((stats.added-ac-dc).coerceAtLeast(0.0))),stable=true)
        if (known.any { it.detail.input == null }) TripLine("Missing AC/DC readings are estimated from peak power")
    }
    Column(tile) {
        Metrics(Metric("Average rate",energyMoney.rate(stats.meanRate)),Metric("Average session",avg?.let { TripText.duration(it.toLong()) } ?: "—"),stable=true)
        Metrics(Metric("Typical charge",typical),Metric("Off-peak savings",energyMoney.money(saved.takeIf { it.isNotEmpty() }?.sum()),"${saved.size} priced home sessions"),stable=true)
    }
    TripHero("Projected annual cost",energyMoney.money(annual),if(annual==null)"Needs 90 days of priced history" else "Based on the last 90 days")
}

@Composable private fun RateTile(name: String, price: Double?, modifier: Modifier, edit: () -> Unit) {
    val tint = energyAccent
    Column(modifier.background(energyInk.copy(alpha = .075f), RoundedCornerShape(18.dp))
        .clickable(onClickLabel = "Edit $name", onClick = edit).padding(20.dp)) {
        Text(name, color = energyQuiet, fontSize = 22.sp)
        Row(Modifier.fillMaxWidth().heightIn(min = 51.dp), verticalAlignment = Alignment.CenterVertically) {
            if (price == null) Text("+ Set rate", color = tint, fontSize = 27.sp, fontWeight = FontWeight.SemiBold)
            else {
                BoxWithConstraints(Modifier.weight(1f)) {
                    val label = energyMoney.rate(price)
                    val size = (maxWidth.value / (.64f * label.length)).coerceIn(17f, 32f)
                    Text(label, color = energyInk, fontSize = size.sp, fontWeight = FontWeight.SemiBold)
                }
                Canvas(Modifier.size(26.dp)) {
                    val u = size.width / 24f
                    drawLine(tint, Offset(5*u,19*u), Offset(18*u,6*u), 5*u)
                    drawLine(tint, Offset(19*u,5*u), Offset(21*u,3*u), 5*u)
                    drawCircle(tint, u, Offset(3*u,21*u))
                }
            }
        }
    }
}

@Composable internal fun RateSettings(r: ChargeRates, save: (ChargeRates)->Unit) {
    var editor by remember { mutableStateOf<String?>(null) }
    var choosing by remember { mutableStateOf(false) }
    val price by TripLog.pricePerKwh.collectAsState()
    val options = listOf("Home peak","Home off-peak","Public AC","DC fast")
    val rates = listOf(r.peak,r.off,r.publicAc,r.fast)
    val context = LocalContext.current
    val h24 = remember(context) { runCatching { android.text.format.DateFormat.is24HourFormat(context) }.getOrDefault(true) }
    Column(tile) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Heading("Electricity rates") }
            val currency = energyMoney.code
            Dropped("Currency", currency, { Text(currency) }) { close ->
                val choices = EnergyMoney.choices
                DropList(choices, choices.indexOf(currency).takeIf { it >= 0 }, null) { i ->
                    TripLog.setCurrencyCode(choices[i])
                    close()
                }
            }
        }
        RateTile("Standard rate", price, Modifier.fillMaxWidth()) { editor = "Standard rate" }
        Text("Used for driving costs, solar savings and charges without a specific price. Changing currency keeps all amounts unchanged.",
            color = energyQuiet, fontSize = 20.sp, modifier = Modifier.padding(top = 12.dp))
    }
    Column(tile) {
        Heading("Optional rates")
        for (i in listOf(0,2)) Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            for (n in i..i+1) RateTile(options[n], rates[n], Modifier.weight(1f)) { editor = options[n] }
        }
        val selected = r.ac?.label ?: "Standard rate"
        Row(Modifier.fillMaxWidth().clickable { choosing = !choosing }.padding(vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("Use for AC charging", Modifier.weight(1f), color = energyInk, fontSize = 23.sp)
            Text(selected + if (choosing) "  ▴" else "  ▾", color = energyAccent, fontSize = 24.sp)
        }
        if (choosing) EnergyTabs(listOf("Standard rate","Home AC","Public AC"), selected) { label ->
            save(r.copy(ac=ChargeSource.entries.find { it.label == label }))
            choosing = false
        }
    }
    Column(tile) {
        Heading("Home off-peak hours")
        val times = OffPeak.Settings(true,r.start,r.end)
        @Composable fun time(start: Boolean, modifier: Modifier) {
            Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (start) "Start" else "End", color = energyQuiet, fontSize = 21.sp, modifier = Modifier.padding(bottom = 8.dp))
                EnergyStepper(OffPeak.clock(if(start) r.start else r.end,h24),true,true) { up ->
                    val next = if(start) OffPeak.start(times,up) else OffPeak.end(times,up)
                    save(r.copy(start=next.start,end=next.end))
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 820.dp) Row {
                time(true,Modifier.weight(1f))
                time(false,Modifier.weight(1f))
            } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                time(true,Modifier.fillMaxWidth())
                time(false,Modifier.fillMaxWidth())
            }
        }
        DayBar(times,h24)
        Text("These hours affect cost estimates only. Your charging schedule stays the same.",
            modifier = Modifier.padding(top = 14.dp),color=energyQuiet,fontSize=20.sp)
    }
    editor?.let { name ->
        if (name=="Standard rate") EnergyPriceDialog { editor=null }
        else EnergyNumberDialog("$name · ${energyMoney.code}/kWh",{v ->
            save(when(options.indexOf(name)) {
                0 -> r.copy(peak=v)
                1 -> r.copy(off=v)
                2 -> r.copy(publicAc=v)
                else -> r.copy(fast=v)
            })
        }, rates[options.indexOf(name)]) { editor=null }
    }
}

@Composable private fun Sessions(rows: List<ChargeSession>, history: List<ChargeSession>, units: Units, rates: ChargeRates, showFirst: Boolean) {
    var selected by remember { mutableStateOf(if(showFirst) rows.firstOrNull()?.start else null) }
    var limit by remember { mutableIntStateOf(6) }
    val item = rows.find { it.start == selected }
    if (item == null) {
        Heading("Charging sessions · ${rows.size}")
        if (rows.isEmpty()) TripLine("No recorded sessions for this period")
        for (c in rows.take(limit)) key(c.start) {
            Column(Modifier.clickable { selected=c.start }.then(tile)) {
                Heading(TripText.dayTime(c.start)+"   ·   "+c.sourceLabel()+"  ›")
                Metrics(Metric("Charge",TripText.socs(c.socStart,c.socEnd)),
                    Metric("Added","%.2f kWh".format(c.addedKwh),if(c.estimated) "Estimated" else if(!c.unseen)TripText.duration(c.durationMs) else "Partial session"),
                    Metric(if(c.detail.paid)"Paid" else "Est. cost",energyMoney.money(c.cost)),stable=true)
            }
        }
        if (limit < rows.size) EnergyLink("Show more",energyInk) { limit+=6 }
        return
    }
    val preview=LocalInspectionMode.current
    if(!preview) androidx.activity.compose.BackHandler { selected=null }
    var editor by remember(item.start) { mutableStateOf<String?>(null) }
    var place by remember(item.start) { mutableStateOf(item.detail.location.orEmpty()) }
    var c by remember(item) { mutableStateOf(item) }
    fun update(next: ChargeSession) {
        c=next
        if(!preview) TripLog.editCharge(next)
    }
    EnergyLink("‹  Charging sessions",energyInk) { selected=null }
    Column(tile) {
        Heading(TripText.dayTime(c.start)+"   ·   "+c.sourceLabel())
        PowerCurve(c,history)
        Metrics(Metric("Battery",TripText.socs(c.socStart,c.socEnd)),
            Metric("Peak",c.peakKw.takeIf { it>0 }.shown("%.1f kW")),Metric("Average",c.averagePower().shown("%.1f kW")),stable=true)
        Metrics(Metric("End",if(c.unseen)"—" else TripText.dayTime(c.end)),
            Metric("Duration",if(c.unseen)"Partial" else TripText.duration(c.durationMs)),stable=true)
    }
    Column(tile) {
        Metrics(Metric("Supplied",c.takenKwh.shown("%.2f kWh")),Metric("Stored","%.2f kWh".format(c.addedKwh),if(c.estimated) "From battery %" else null),
            Metric("Efficiency",c.supplied?.let { 100*c.addedKwh/it }.shown("%.1f%%")),stable=true)
        Metrics(Metric("First pack reading",c.detail.firstC?.let { energyTemperature(it,units) } ?: "—"),
            Metric("Last pack reading",c.detail.lastC?.let { energyTemperature(it,units) } ?: "—"),stable=true)
        EnergyLink(c.detail.location?.let { "Location · $it" } ?: "Add location",energyInk) { editor="Location" }
    }
    Column(tile) {
        val amount = c.takenKwh ?: c.addedKwh
        Metrics(Metric(if(c.detail.paid)"Amount paid" else "Estimated cost",energyMoney.money(c.cost)),
            Metric("Effective rate",energyMoney.rate(c.cost?.div(amount))),stable=true)
        TripLine(if (c.takenKwh==null) "Based on battery energy" else "Based on supplied energy")
        Row {
            for (label in listOf("Edit rate","Amount paid","Free charge")) EnergyLink(label,energyInk) {
                if (label=="Free charge") update(c.copy(cost=0.0,detail=c.detail.copy(paid=true,manual=true,saving=null))) else editor=label
            }
        }
        TripLine("Reprice with the current source rate")
        Row {
            for (source in ChargeSource.entries) EnergyLink(source.label,energyInk) {
                if (rates.rate(source,c.start,c.end) == null) editor="No rate"
                else update(rates.priced(c.copy(detail=c.detail.copy(paid=false,manual=true)),source))
            }
        }
        if(editor=="No rate") TripLine("Set this source’s electricity rate first")
    }
    ChargeCounters(listOf(c))
    when(val label=editor) {
        "Location" -> NovaAlertDialog(onDismissRequest={editor=null},title={Text("Charging location")},
            text={OutlinedTextField(place,{place=it.take(60)},singleLine=true)},
            confirmButton={TextButton(onClick={
                update(c.copy(detail=c.detail.copy(location=place.trim().ifBlank { null })))
                editor=null
            }) { Text("Save") }}, dismissButton={TextButton(onClick={editor=null}) { Text("Cancel") }})
        "Amount paid","Edit rate" -> EnergyNumberDialog(if(label=="Edit rate")"Price · ${energyMoney.code}/kWh" else "Amount paid · ${energyMoney.code}",{v ->
            val paid=label=="Amount paid"
            update(c.copy(cost=if(paid)v else v*(c.takenKwh ?: c.addedKwh),detail=c.detail.copy(paid=paid,manual=true,saving=null)))
        }) { editor=null }
    }
}
