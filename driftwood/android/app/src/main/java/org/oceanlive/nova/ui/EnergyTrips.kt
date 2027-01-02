package org.oceanlive.nova.ui

import android.app.DatePickerDialog
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.math.*
import kotlinx.coroutines.delay
import org.oceanlive.nova.car.*
import org.oceanlive.nova.cluster.Units

internal enum class TripSection(val title: String) {
    Summary("Trips"), Insights("Driving insights"), Breakdown("Energy breakdown"),
    History("Drive history"), Trends("Monthly and annual trends"), Costs("Driving costs"), Meters("My trips")
}

private fun energy(v: Double?) = v?.let { "%.2f kWh".format(it) } ?: "—"
private fun distance(km: Double?, units: Units) = km?.let { "%.1f %s".format(units.distance(it), units.distance) } ?: "—"
private fun efficiency(v: Double?, units: Units) = v?.let { "%.3f kWh/%s".format(units.whPer(it), units.distance) } ?: "—"
private fun percent(v: Double?) = v?.let { "%.1f%%".format(it) } ?: "—"
private val dateLabel = DateTimeFormatter.ofPattern("MMM d, yyyy")
private val options = listOf("This drive","Since charge","7 days","30 days","365 days","All recorded","My trips")

@Composable internal fun EnergyTrips(trips: List<Trip>, units: Units, active: LiveRecording?, lastCharge: Long?,
    consumption: List<Pair<Double,Double>>, section: TripSection, open: (TripSection) -> Unit,
    initialPeriod: String? = null, initialDistance: Boolean = false, sampleRate: Double? = null) {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    val prefs = remember(context) { context.getSharedPreferences("energyTrips", Context.MODE_PRIVATE) }
    val rate by TripLog.pricePerKwh.collectAsState()
    val charges = energyRecords(true).charges
    val zone = remember { ZoneId.systemDefault() }
    val today by produceState(LocalDate.now(zone)) {
        if (!preview) while (true) { delay(60000); value = LocalDate.now(zone) }
    }
    var meters by remember { mutableStateOf(readMeters(prefs.getString("meters", null),
        prefs.getLong("Trip A",0), prefs.getLong("Trip B",0))) }
    fun save(items: List<TripMeter>) {
        meters = items
        prefs.edit().putString("meters", saveMeters(items)).apply()
    }
    var choice by rememberKept(Tab.BATTERY, "EnergyTrips.choice") { initialPeriod ?: if (active == null) "7 days" else "This drive" }
    var byDistance by rememberKept(Tab.BATTERY, "EnergyTrips.byDistance") { initialDistance }
    var editing by remember { mutableStateOf<TripMeter?>(null) }
    var reset by remember { mutableStateOf<TripMeter?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var editRate by remember { mutableStateOf(false) }
    var fuelEditor by remember { mutableStateOf(false) }
    var fuel by remember { mutableStateOf(if (preview && sampleRate != null) FuelComparison(28.0,3.65) else
        prefs.getString("mpg",null)?.toDoubleOrNull()?.let { mpg ->
            prefs.getString("gal", null)?.toDoubleOrNull()?.let { FuelComparison(mpg,it) }
        }) }
    val meter = meters.firstOrNull { it.id == choice }
    val current = choice == "This drive"
    val history = remember(trips) { trips.filter { it.distanceKm.isFinite() && it.distanceKm > 0 }.sortedByDescending { it.start } }
    val baseline = remember(history) { DriveStats(history) }
    val projection = remember(history,today) { annualKm(history,today,zone) }
    val kept = history.lastOrNull()?.start?.tripDay(zone)
    val window = remember(history,choice,meter,today,lastCharge,kept) { tripWindow(if (current) emptyList() else history,today,zone,choice,lastCharge,meter,kept) }
    val stats = if (current) remember(active) {
        DriveStats(listOfNotNull(active?.let { Trip(it.since, System.currentTimeMillis(), it.km, false,
            it.drawn ?: 0.0, it.recovered ?: 0.0, socEnd = it.soc, counterDeltas = it.counterDeltas) }))
    } else window.stats
    // what the energy in the battery really cost, home, public and fast charges together; the standard rate until one has a price
    val paid = remember(charges,stats) { if (preview || stats.drives.isEmpty()) null else DrivingPrice.of(charges, stats.drives.minOf { it.start }, stats.drives.maxOf { it.start }) }
    val standard = if (preview) sampleRate else rate
    // each drive by the charges before it, never by one that came later
    val rates = remember(charges,stats,standard,preview) { drivingRates(stats.drives, if (preview) emptyList() else charges, standard) }
    val ink = energyInk
    val muted = energyQuiet
    val unit = units.distance
    val cost = stats.net?.takeIf { it >= 0 }?.let { stats.measured.takeIf { m -> m.isNotEmpty() && m.all { it.start in rates } }?.sumOf { t -> rates.getValue(t.start) * t.netKwh } }
    val price = if (cost != null && stats.net!! > 0) cost / stats.net else standard
    val per = cost?.takeIf { stats.measuredKm > 0 }?.div(units.distance(stats.measuredKm))
    val change = baseline.efficiency?.takeIf { it > 0 }?.let { avg -> stats.efficiency?.let { 100*(1-it/avg) } }
    val comparison = when {
        choice == "All recorded" -> "Since tracking began"
        change == null -> "Awaiting energy"
        abs(change) < 1 -> "Typical efficiency"
        else -> "%.1f%% ".format(abs(change)) + (if (change > 0) "better" else "worse") + " than usual"
    }
    val title = meter?.name ?: choice
    val missing = current && active == null || choice == "Since charge" && lastCharge == null
    // Energy and cost cover drives with a power reading only. Say so whenever that isn't all of them.
    val coverage = if (stats.measured.size < stats.drives.size) "${stats.measured.size} of ${stats.drives.size} drives measured" else null
    val cut = kept?.takeIf { !current && choice != "Since charge" && it == window.from }
    fun summary() = open(TripSection.Summary)
    if (section != TripSection.Summary) {
        if (!preview) androidx.activity.compose.BackHandler { summary() }
        EnergyLink("‹  Trips  ·  $title", ink) { summary() }
    }
    when (section) {
        TripSection.Summary -> {
            EnergyTabs(options, if (meter == null) choice else "My trips") {
                if (it == "My trips") open(TripSection.Meters) else choice = it
            }
            if (meter != null) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(meter.name, color=ink, fontSize=24.sp, maxLines=1, overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Text(meter.range(zone), color = muted, maxLines=1)
                }
                EnergyLink("Edit", ink) { editing = meter }
                EnergyLink("Reset", ink) { reset = meter }
            }
            Column(tile) {
                Metrics(Metric("Average efficiency", efficiency(stats.efficiency,units),comparison),
                    Metric("Distance", if (missing) "—" else distance(stats.km,units),
                        if (missing) null else if (current) TripText.duration(stats.ms) else distance(stats.km/window.days,units)+"/day"),
                    Metric("Net energy",energy(stats.net),if (current) "This drive" else coverage ?: "${stats.drives.size} drives"),stable=true)
                Spacer(Modifier.height(12.dp))
                val charts = listOf("Efficiency","Distance")
                if (!current) EnergyTabs(charts,charts[if (byDistance) 1 else 0]) { byDistance = it == "Distance" }
                else Box(Modifier.height(54.dp)) { Heading("Efficiency · kWh/$unit") }
                Box(Modifier.fillMaxWidth().height(288.dp),contentAlignment=Alignment.Center) {
                    when {
                        current && active == null -> Text("This drive appears when driving is recorded.",color=muted)
                        current && consumption.size < 2 -> Text("Collecting efficiency readings…",color=muted)
                        current -> TripChart(window, false, units, stats.efficiency, baseline.efficiency, false, consumption)
                        choice == "Since charge" && lastCharge == null -> Text("Waiting for a recorded charge.",color=muted)
                        stats.drives.isEmpty() -> Text("No completed drives in this period.",color=muted)
                        else -> TripChart(window, byDistance, units, stats.efficiency, baseline.efficiency, choice == "All recorded")
                    }
                }
            }
            Column(Modifier.clickable { open(TripSection.Breakdown) }.then(tile)) {
                Heading("Where energy went  ›")
                EnergyDonut(stats)
                Metrics(Metric("Drawn",energy(stats.drawn)),Metric("Recovered",energy(stats.recovered),tint=mint),
                    Metric("Regen share",percent(stats.recovery),"Of energy drawn"), stable=true)
            }
            Metrics(Metric("Driving insights",projection?.let { "%.0f $unit".format(units.distance(it)) } ?: "—",
                if (projection == null) "Needs 90 days" else "Projected per year",onClick={open(TripSection.Insights)}),
                Metric("Driving costs",energyMoney.money(cost),per?.let { energyMoney.money(it, 3) + "/$unit" } ?: "Estimated",onClick={open(TripSection.Costs)}),
                Metric("Drive history",stats.drives.size.toString(),if (current) "Active drive" else "Drives in selection",onClick={open(TripSection.History)}),
                cards=true)
            ElectricityRateButton(standard,ink) { editRate=true }
            if (!preview) EnergyLink("Monthly and annual trends", ink) { open(TripSection.Trends) }
            if (cut != null) Text("First recorded drive ${cut.format(dateLabel)}.",color=muted)
            if (choice == "All recorded") Text("Totals cover recorded drives only. Earlier energy use is unknown.",color=muted)
        }
        TripSection.Trends -> HistoryTrends(units)
        TripSection.Insights -> {
            val all = choice == "All recorded"
            val better = !all && change != null && change >= .05
            val headline = when {
                all -> efficiency(stats.efficiency, units)
                change == null -> "Learning efficiency"
                abs(change) < .05 -> "Your usual efficiency"
                else -> "%.1f%% ".format(abs(change)) + if (better) "more efficient than usual" else "less efficient than usual"
            }
            val note = if (all) "Average across all recorded drives" else
                "${efficiency(stats.efficiency, units)}   ·   Usual ${efficiency(baseline.efficiency, units)}"
            TripHero("Driving insights", headline, note, if (better) mint else ink)
            fun avg(s: DriveStats) = if (s.drives.isEmpty()) null else units.distance(s.km / s.drives.size)
            fun temp(s: DriveStats) = s.temp?.let { if (units == Units.MI) it * 1.8 + 32 else it }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CompareTile("Average speed", stats.speed?.let { units.speed(it) }, baseline.speed?.let { units.speed(it) }, units.speed)
                CompareTile("Distance per drive", avg(stats), avg(baseline), unit)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CompareTile("Outside temperature", temp(stats), temp(baseline), if (units == Units.MI) "°F" else "°C")
                CompareTile("Regen share", stats.recovery, baseline.recovery, "%")
            }
            TripHero("Projected annual distance", projection?.let { "%,.0f $unit/year".format(units.distance(it)) } ?: "—",
                if (projection == null) "Needs 90 days of driving history" else "Based on the last 90 days")
            var picked by remember(choice) { mutableStateOf<Long?>(null) }
            val highlights = listOf(stats.best, stats.worst, stats.longest)
            Heading("Driving highlights")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                highlights.forEachIndexed { i, trip ->
                    val label = listOf("Most efficient", "Least efficient", "Longest drive")[i]
                    val value = if (i == 2) distance(trip?.distanceKm, units) else efficiency(trip?.whPerKm?.div(1000), units)
                    Column(Modifier.weight(1f).clickable(enabled = trip != null) {
                        picked = if (picked == trip?.start) null else trip?.start
                    }.then(tile)) {
                        TripLine("$label  ›")
                        TripValue(value.substringBefore(' '), 34, if (i == 0) mint else ink)
                        TripLine(value.substringAfter(' ', " "))
                        TripLine(trip?.let { it.start.tripDay(zone).format(dateLabel) } ?: "—", ink)
                    }
                }
            }
            highlights.filterNotNull().firstOrNull { it.start == picked }?.let { t ->
                Column(tile) {
                    Heading(TripText.dayTime(t.start))
                    DriveDetails(t, units, rates[t.start])
                }
            }
        }
        TripSection.Breakdown -> {
            TripHero("Net energy", energy(stats.net), coverage ?: "Battery draw minus energy recovered")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                TripTile("Battery draw", energy(stats.drawn), "Energy used")
                TripTile("Recovered", energy(stats.recovered), percent(stats.recovery) + " of draw", mint)
            }
            Column(tile) {
                Heading("Where energy went")
                EnergyDonut(stats, large = true)
                TripLine("Counters are assumed to be in kWh and may overlap.")
            }
        }
        TripSection.Costs -> {
            TripHero("Estimated electricity cost", energyMoney.money(cost), coverage ?: if (paid != null) "At what your charges cost, with what was lost" else "At your current rate, excluding charging losses")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                TripTile("Cost per $unit", energyMoney.money(per, 3), distance(stats.km.takeIf { stats.drives.isNotEmpty() }, units) + " driven")
                TripTile("Net energy", energy(stats.net), price?.let { energyMoney.rate(it) } ?: "Set your electricity rate")
            }
            if (paid != null) PaidMix(paid)
            // drives from before the first priced charge need the standard rate
            if (paid == null || cost == null) ElectricityRateButton(standard, ink) { editRate = true }
            fuel?.let { f ->
                val gas = if (stats.drives.isEmpty()) null else f.cost(if (stats.measured.isEmpty()) stats.km else stats.measuredKm)   // the distance the electricity is for
                val delta = if (gas != null && cost != null) gas - cost else null
                Column(tile) {
                    Heading("Cost over the same distance")
                    val high = max(gas ?: 0.0, cost ?: 0.0)
                    CostBar("Electricity", cost, high, energyAccent)
                    CostBar("Gasoline", gas, high, energyQuiet)
                    TripLine("%.1f mpg  ·  ".format(f.mpg) + energyMoney.money(f.pricePerGallon) + "/US gal")
                }
                TripHero(if (delta != null && delta < 0) "Additional EV cost" else "Estimated savings",
                    energyMoney.money(delta?.let { abs(it) }), "Compared with gasoline", if (delta != null && delta > 0) mint else ink)
            }
            EnergyLink(if (fuel == null) "Compare with gasoline" else "Edit gasoline comparison", ink) { fuelEditor = true }
        }
        TripSection.History -> TripHistory(stats,units,rates)
        TripSection.Meters -> {
            EnergyLink("+ New trip",ink) { editing=TripMeter(UUID.randomUUID().toString(),"",System.currentTimeMillis()) }
            for (m in meters) Column(Modifier.clickable { choice=m.id;summary() }.then(tile)) {
                val totals = remember(history,m,today) { tripWindow(history,today,zone,m.id,meter=m).stats }
                EnergyFact(m.name+"  ›",distance(totals.km,units))
                Text(m.range(zone) + (kept?.takeIf { it > m.start.tripDay(zone) }?.let { " · drives kept since ${it.format(dateLabel)}" } ?: ""),color=muted)
                Row {
                    EnergyLink("Edit",ink) { editing=m }
                    EnergyLink("Reset",ink) { reset=m }
                    EnergyLink("Delete",ink) { deleting=true;reset=m }
                }
            }
        }
    }
    if (editRate) EnergyPriceDialog { editRate=false }
    editing?.let { m -> MeterEditor(m,zone,{ editing=null }) { updated ->
        save(if (meters.any { it.id==m.id }) meters.map { if(it.id==m.id) updated else it } else meters+updated)
        editing=null;choice=m.id;summary()
    } }
    reset?.let { m ->
        val action=if(deleting)"Delete" else "Reset"
        fun cancel() { reset=null;deleting=false }
        NovaAlertDialog(onDismissRequest={cancel()},title={Text("$action ${m.name}?")},
            text={Text(if (deleting) "Only this meter will be deleted. Recorded drives stay in history." else "Count drives starting from now. Recorded drives stay in history.")},
            confirmButton={ TextButton(onClick={
                if(deleting) { save(meters-m);if(choice==m.id) choice="7 days" }
                else save(meters.map { if(it.id==m.id) it.copy(start=System.currentTimeMillis(),endDay=null) else it })
                cancel()
            }) { Text(action) } },dismissButton={TextButton(onClick={cancel()}) { Text("Cancel") }})
    }
    if (fuelEditor) FuelEditor(fuel,{fuelEditor=false}) { f ->
        fuel=f;fuelEditor=false
        prefs.edit().putString("mpg", f?.mpg?.toString()).putString("gal",f?.pricePerGallon?.toString()).apply()
    }
}

private fun TripMeter.range(zone:ZoneId) = (if(start==0L) "First recorded drive" else start.tripDay(zone).format(dateLabel)) +
    " – " + (endDay?.format(dateLabel) ?: "ongoing")

@Composable private fun MeterEditor(m:TripMeter,zone:ZoneId,close:()->Unit,save:(TripMeter)->Unit) {
    var name by remember { mutableStateOf(m.name) }
    var start by remember { mutableLongStateOf(m.start) }
    var end by remember { mutableStateOf(m.endDay) }
    val context=LocalContext.current
    fun date(d:LocalDate,set:(LocalDate)->Unit) {
        val picker=DatePickerDialog(context,{_,y,month,day -> set(LocalDate.of(y,month+1,day)) },d.year,d.monthValue-1,d.dayOfMonth)
        picker.datePicker.maxDate=System.currentTimeMillis()
        picker.show()
    }
    val valid=end?.let { start==0L || it>=start.tripDay(zone) } ?: true
    NovaAlertDialog(onDismissRequest=close,title={Text("Trip meter")},text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(name,{name=it.take(32)},label={Text("Trip name")},singleLine=true)
            TextButton(onClick={date(if(start==0L) LocalDate.now(zone) else start.tripDay(zone)){
                start=it.atStartOfDay(zone).toInstant().toEpochMilli()
            }}) { Text("Start · "+if(start==0L)"First recorded drive" else start.tripDay(zone).format(dateLabel)) }
            TextButton(onClick={date(end ?: LocalDate.now(zone)){end=it}}) { Text("End · "+(end?.format(dateLabel) ?: "Ongoing")) }
            if(end!=null) TextButton(onClick={end=null}) { Text("Keep tracking") }
            if (!valid) Text("End date must be on or after the start.")
            else Text(if(start==m.start && start>0L) "Starts at "+TripText.dayTime(start) else "Includes drives starting on the selected dates.")
        }
    },confirmButton={ TextButton(onClick={save(m.copy(name=name.trim(),start=start,endDay=end))},enabled=name.isNotBlank()&&valid) { Text("Save") } },
        dismissButton={ TextButton(onClick=close){Text("Cancel")} })
}

@Composable private fun FuelEditor(f:FuelComparison?,close:()->Unit,save:(FuelComparison?)->Unit) {
    var mpg by remember { mutableStateOf(f?.mpg?.toString().orEmpty()) }
    var gal by remember { mutableStateOf(f?.pricePerGallon?.toString().orEmpty()) }
    fun valid(s:String)=s.replace(',','.').toDoubleOrNull()?.takeIf { it.isFinite() && it>0 }
    val a=valid(mpg);val b=valid(gal)
    NovaAlertDialog(onDismissRequest=close,title={Text("Gasoline comparison")},text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(mpg,{mpg=it.take(8)},singleLine=true,label={Text("Miles per US gallon")})
            OutlinedTextField(gal,{gal=it.take(8)},singleLine=true,label={Text("Price per US gallon")})
            if(f!=null) TextButton(onClick={save(null)}) { Text("Remove comparison") }
        }
    },confirmButton={TextButton(enabled=a!=null&&b!=null,onClick={if(a!=null&&b!=null)save(FuelComparison(a,b))}){Text("Save")}},
        dismissButton={TextButton(onClick=close){Text("Cancel")}})
}

@Composable internal fun TripLine(text: String, tint: Color = energyQuiet) {
    Text(text, color = tint, fontSize = 21.sp, lineHeight = 30.sp, maxLines = 1,
        modifier = Modifier.height(32.dp), overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
}

@Composable private fun TripValue(text: String, size: Int = 34, tint: Color = energyInk) {
    Text(text, color = tint, fontSize = size.sp, lineHeight = (size + 10).sp, maxLines = 1,
        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, modifier = Modifier.height((size + 16).dp),
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
}

@Composable internal fun TripHero(label: String, value: String, note: String, tint: Color = energyInk) {
    Column(tile) {
        TripLine(label)
        TripValue(value, 40, tint)
        TripLine(note, energyInk)
    }
}

@Composable private fun RowScope.TripTile(label: String, value: String, note: String, tint: Color = energyInk) {
    Column(Modifier.weight(1f).then(tile)) {
        TripLine(label)
        TripValue(value, tint = tint)
        TripLine(note)
    }
}

@Composable private fun RowScope.CompareTile(label: String, value: Double?, usual: Double?, unit: String) {
    val delta = if (value == null || usual == null) null else value - usual
    val suffix = if (unit == "%") " pts" else " $unit"
    val change = when {
        delta == null -> "Awaiting comparison"
        abs(delta) < .05 -> "Same as usual"
        else -> (if (delta > 0) "↑ " else "↓ ") + "%.1f".format(abs(delta)) + suffix + " vs usual"
    }
    Column(Modifier.weight(1f).then(tile)) {
        TripLine(label)
        TripValue(value?.let { "%.1f".format(it) + if (unit == "%") "%" else " $unit" } ?: "—")
        val accent = energyAccent
        val track = energyQuiet.copy(alpha = .22f)
        val mark = energyInk
        // Centre represents the usual value. The bar extends toward the observed difference.
        Canvas(Modifier.fillMaxWidth().height(18.dp)) {
            val middle = center.x
            drawLine(track, Offset(0f, center.y), Offset(size.width, center.y), 5.dp.toPx())
            if (delta != null && usual != null) {
                val span = max(abs(usual), 10.0)
                val end = middle * (1 + (delta / span).coerceIn(-1.0, 1.0).toFloat())
                drawLine(accent, center, Offset(end, center.y), 6.dp.toPx())
                drawCircle(accent, 6.dp.toPx(), Offset(end, center.y))
                drawLine(mark, Offset(middle, 0f), Offset(middle, size.height), 2.dp.toPx())
            }
        }
        TripLine(change, energyInk)
    }
}

/** Where the energy came from: "62% home · 10% public AC · 28% DC fast". */
@Composable private fun PaidMix(p: DrivingPrice) {
    val parts = listOf(ChargeSource.Home to p.home, ChargeSource.Public to p.public, ChargeSource.Fast to p.fast).filter { it.second >= .005 }
    Column(tile) {
        Heading("Your charging mix")
        if (parts.isEmpty()) TripLine("${p.charges} charges") else Metrics(*parts.map { (s, share) -> Metric(s.label, "%.0f%%".format(share * 100)) }.toTypedArray(), stable = true)
        TripLine(energyMoney.rate(p.rate), energyInk)
    }
}

@Composable private fun DriveDetails(t: Trip, units: Units, price: Double?, summaryShown: Boolean = false) {
    val fields = listOf(
        "Distance" to distance(t.distanceKm, units), "Duration" to TripText.duration(t.durationMs),
        "Efficiency" to efficiency(t.whPerKm?.div(1000), units), "Battery" to TripText.socs(t.socStart,t.socEnd),
        "Energy drawn" to energy(t.usedKwh.takeIf { t.hasPower }), "Recovered" to energy(t.regenKwh.takeIf { t.hasPower }),
        "Net energy" to energy(t.netKwh.takeIf { t.hasPower }), "Estimated cost" to energyMoney.money(price?.times(t.netKwh)?.takeIf { t.hasPower && it >= 0 }),
        "Average speed" to (t.avgKmh?.let { "%.1f %s".format(units.speed(it),units.speed) } ?: "—"),
        "Outside temperature" to (t.outsideC?.let { energyTemperature(it,units) } ?: "—")
    )
    for (pair in fields.drop(if (summaryShown) 3 else 0).chunked(2)) Row(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        for ((label, value) in pair) Column(Modifier.weight(1f)) {
            TripLine(label)
            TripValue(value, 29)
        }
    }
}

@Composable private fun TripHistory(stats: DriveStats, units: Units, rates: Map<Long, Double>) {
    var limit by remember { mutableIntStateOf(8) }
    var expanded by remember { mutableStateOf<Trip?>(null) }
    val overlaps = remember(stats.drives) { overlappingDrives(stats.drives) }
    Heading("Drive history · ${stats.drives.size}")
    if (stats.drives.isEmpty()) TripLine("No recorded drives in this selection.")
    for (t in stats.drives.take(limit)) {
        val show = expanded == t
        Column(Modifier.clickable { expanded = if (show) null else t }.then(tile)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TripLine(TripText.dayTime(t.start), energyInk)
                TripLine(if (show) "Hide details  ⌃" else "Details  ›", energyAccent)
            }
            Row(Modifier.fillMaxWidth()) {
                Metrics(Metric("Distance", distance(t.distanceKm, units)), Metric("Duration", TripText.duration(t.durationMs)),
                    Metric("Efficiency", efficiency(t.whPerKm?.div(1000), units)), stable = true)
            }
            if (t in overlaps) TripLine("Time overlaps another drive · both counted", energyAccent)
            if (show) {
                TripLine("Ended ${TripText.dayTime(t.end)}")
                TripLine(if (t.fromOdometer) "Distance from odometer" else "Distance from speed over time")
                DriveDetails(t, units, rates[t.start], summaryShown = true)
            }
        }
    }
    if (limit < stats.drives.size) EnergyLink("Show more drives", energyInk) { limit += 8 }
}

internal fun tripPick(fraction: Float, positions: List<Float>): Int {
    require(positions.isNotEmpty())
    val x = fraction.coerceIn(0f, 1f)
    val found = positions.binarySearch(x)
    if (found >= 0) return found
    val right = -found - 1
    return when {
        right == 0 -> 0
        right == positions.size -> right - 1
        x - positions[right - 1] < positions[right] - x -> right - 1
        else -> right
    }
}

internal fun drivePositions(points: List<Pair<Double, Double>>): List<Float> {
    val first = points.first().first
    val span = points.last().first - first
    return points.map { if (span > 0) ((it.first - first) / span).toFloat() else .5f }
}

@Composable private fun TripChart(window: TripWindow, distance: Boolean, units: Units,
    average: Double?, longTerm: Double?, allRecorded: Boolean, drive: List<Pair<Double,Double>>? = null) {
    val bins = window.buckets
    val values = remember(window, distance, units, drive) {
        drive?.map { units.whPer(it.second) } ?: bins.map {
            if (distance) units.distance(it.km) else it.efficiency?.let(units::whPer)
        }
    }
    val positions = remember(drive, bins.size) {
        drive?.let(::drivePositions) ?: List(bins.size) { tickFraction(it, bins.size, true) }
    }
    val avg = average?.takeUnless { distance }?.let(units::whPer)
    val usual = longTerm?.takeUnless { distance || allRecorded }?.let(units::whPer)
    val ticks = remember(values, avg, usual) {
        val measured = values.filterNotNull() + listOfNotNull(avg, usual)
        energyTicks(measured.minOrNull() ?: 0.0, measured.maxOrNull() ?: 0.0)
    }
    val low = ticks.last()
    val high = ticks.first()
    val gutter = 146.dp
    val tint = energyAccent
    val ink = energyInk
    val gold = if (ink.luminance() > .5f) Color(0xffffcb75) else Color(0xff945400)
    val grid = energyQuiet.copy(alpha = .23f)
    val unit = if (distance) units.distance else "kWh/" + units.distance
    val fmt = remember(window.monthly) { DateTimeFormatter.ofPattern(if (window.monthly) "MMM yyyy" else "MMM d") }
    var cursor by remember(window, distance, drive != null) { mutableStateOf<Float?>(null) }
    val index = cursor?.let { tripPick(it, positions) } ?: values.indexOfLast { it != null }.coerceAtLeast(0)
    val label = if (drive != null) distance(drive[index].first, units) else bins[index].day.format(fmt)
    val reading = values[index]?.let { (if (distance) "%.1f" else "%.3f").format(it) + " " + unit } ?: "No reading"
    val dash = remember { androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(9f, 6f)) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().height(42.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("$label  ·  $reading", Modifier.weight(1f), color = tint, fontSize = 21.sp, maxLines = 1)
            Text("Tap or drag to inspect", color = energyQuiet, fontSize = 19.sp, maxLines = 1)
        }
        Row(Modifier.fillMaxWidth().height(if (distance) 212.dp else 178.dp)) {
            EnergyYTicks(ticks, unit, Modifier.width(gutter).fillMaxHeight())
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize().padding(vertical = 10.dp).scrubChart { cursor = it }) {
                    val step = size.width / values.size
                    fun y(v: Double) = ((high-v)/(high-low)).toFloat() * size.height
                    for (v in ticks) drawLine(if (v == 0.0) grid.copy(alpha = .5f) else grid,
                        Offset(0f, y(v)), Offset(size.width, y(v)))
                    avg?.let { drawLine(ink, Offset(0f,y(it)), Offset(size.width,y(it)), 1.6.dp.toPx()) }
                    usual?.let { dashedLine(gold, Offset(0f,y(it)), Offset(size.width,y(it)), 2.dp.toPx(), dash) }
                    if (cursor != null) {
                        val x = positions[index] * size.width
                        drawLine(ink.copy(alpha = .65f), Offset(x,0f), Offset(x,size.height), 2.dp.toPx())
                    }
                    var last: Offset? = null
                    for ((i,v) in values.withIndex()) {
                        if (v == null) { last = null; continue }
                        val x = positions[i] * size.width
                        val pos = Offset(x,y(v))
                        if (distance) drawLine(tint.copy(alpha = if (i == index) 1f else .62f),
                            Offset(x,y(0.0)), pos, min(step*.7f,66.dp.toPx()))
                        else {
                            last?.let { drawLine(tint,it,pos,3.dp.toPx()) }
                            if (drive == null || i == index) drawCircle(tint, if (i == index) 6.dp.toPx() else 3.dp.toPx(), pos)
                            last = pos
                        }
                    }
                }
                if (values.all { it == null }) Text("No measured energy for this period.", color = energyQuiet)
            }
        }
        Box(Modifier.fillMaxWidth().height(34.dp).padding(start = gutter)) {
            if (drive != null) DistanceAxis(drive.first().first, drive.last().first, units, energyQuiet)
            else {
                val compact = window.monthly || bins.size > 9
                val axis = remember(window.monthly, compact) {
                    DateTimeFormatter.ofPattern(if (window.monthly) "MMM yy" else if (compact) "d" else "MMM d")
                }
                EnergyXTicks(bins.size, labelWidth = if (window.monthly) 64 else if (compact) 26 else 76) {
                    bins[it].day.format(axis)
                }
            }
        }
        if (!distance) Row(Modifier.fillMaxWidth().height(34.dp), verticalAlignment = Alignment.CenterVertically) {
            for (second in if (allRecorded) listOf(false) else listOf(false,true)) {
                val color = if (second) gold else ink
                val name = if (allRecorded) "Long-term average" else if (second) "Long-term" else "Average"
                val value = if (second) usual else avg
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Canvas(Modifier.width(32.dp).height(14.dp)) {
                        if (value != null) Offset(size.width,center.y).let { to ->
                            if (second) dashedLine(color, Offset(0f,center.y), to, 2.dp.toPx(), dash) else drawLine(color, Offset(0f,center.y), to, 2.dp.toPx()) }
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(name + "  " + (value?.let { "%.3f $unit".format(it) } ?: "—"), color = color, fontSize = 20.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable private fun EnergyDonut(stats: DriveStats, large: Boolean = false) {
    val split = remember(stats) { EnergySplit(stats.drives) }
    val colors = listOf(Color(0xff8195ef), Color(0xff35c1af), Color(0xffefb34c), Color(0xffcf83ce))
    val track = energyQuiet.copy(alpha = .22f)
    if (large) {
        // All percentages use matching drives. Retain individual readings when coverage differs.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                SplitRing(split, colors, track, true)
            }
            Column(Modifier.weight(2f)) {
                for (pair in EnergyUse.entries.chunked(2)) Row(Modifier.fillMaxWidth()) {
                    for (use in pair) Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        val i = use.ordinal
                        val values = remember(stats, use) { use.recorded(stats.drives) }
                        TripLine(use.title)
                        TripValue(energy(if (split.count > 0) split.amounts[i] else values.takeIf { it.isNotEmpty() }?.sum()), 29)
                        TripLine(split.shares[i]?.let { "●  %.1f%%".format(it * 100) } ?: "${values.size} drives", colors[i])
                    }
                }
            }
        }
    } else Row(Modifier.fillMaxWidth().height(188.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.fillMaxWidth(.26f), contentAlignment = Alignment.Center) {
            SplitRing(split, colors, track, false)
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            EnergyUse.entries.forEachIndexed { i, use ->
                Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                    Canvas(Modifier.size(13.dp)) { drawCircle(colors[i]) }
                    Spacer(Modifier.width(10.dp))
                    Text(use.title, Modifier.weight(1.9f), color = energyInk, fontSize = 19.sp, maxLines = 1)
                    Text(split.shares[i]?.let { "%.1f%%".format(it * 100) } ?: "—", Modifier.weight(.72f),
                        color = energyInk, fontSize = 19.sp, maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    Text(energy(split.amounts[i].takeIf { split.count > 0 }), Modifier.weight(1.2f),
                        color = energyInk, fontSize = 19.sp, maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.End)
                }
            }
        }
    }
    Text(when {
        split.count == 0 -> "Waiting for all four energy counters"
        split.count < stats.drives.size -> "Category totals cover ${split.count} of ${stats.drives.size} drives"
        else -> "Share of recorded category totals"
    }, Modifier.fillMaxWidth().height(32.dp), color = energyQuiet, fontSize = if (large) 21.sp else 17.sp, maxLines = 1)
}

@Composable private fun SplitRing(split: EnergySplit, colors: List<Color>, track: Color, large: Boolean) {
    Canvas(Modifier.size(if (large) 230.dp else 170.dp).padding(11.dp)) {
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = size.minDimension * .14f)
        drawCircle(track, style = stroke)
        var start = -90f
        split.shares.forEachIndexed { i, share ->
            val sweep = (share?.times(360) ?: 0.0).toFloat()
            if (sweep > 0) drawArc(colors[i], start, sweep, false, style = stroke)
            start += sweep
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(if (split.count == 0) "—" else "%.1f".format(split.total), color = energyInk, fontSize = if (large) 32.sp else 23.sp, maxLines = 1)
        Text("kWh", color = energyQuiet, fontSize = if (large) 22.sp else 16.sp)
    }
}

@Composable private fun CostBar(label: String, amount: Double?, high: Double, tint: Color) {
    Column(Modifier.fillMaxWidth().padding(bottom = 18.dp)) {
        TripLine(label)
        TripValue(energyMoney.money(amount), 32)
        val ratio = if (amount != null && high > 0) (amount / high).toFloat().coerceIn(0f, 1f) else 0f
        val shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
        Box(Modifier.fillMaxWidth().height(14.dp).background(energyQuiet.copy(alpha = .16f), shape)) {
            Box(Modifier.fillMaxWidth(ratio).fillMaxHeight().background(tint, shape))
        }
    }
}

@Composable private fun HistoryTrends(units: Units) {
    var years by remember { mutableStateOf(false) }
    var limit by remember(years) { mutableIntStateOf(6) }
    val preview = LocalInspectionMode.current
    val revision by TripLog.archiveRevision.collectAsState()
    val report by SolarHistory.latest.collectAsState()
    val rows by produceState<List<EnergyPeriod>?>(null, years, revision) {
        value = null
        if (!preview && TripLog.loaded) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { TripLog.archive.periods(years) }.getOrDefault(emptyList())
        } else value = emptyList()
    }
    val solar = remember(report.days,years) {
        report.days.entries.groupBy { it.key.toString().take(if (years) 4 else 7) }
            .mapValues { (_, days) -> days.sumOf { it.value } }
    }
    EnergyTabs(listOf("Monthly","Annual"),if (years) "Annual" else "Monthly") { years = it == "Annual" }
    val history = rows ?: return
    val byDate = remember(history) { history.associateBy { it.label } }
    val labels = remember(byDate,solar) { (byDate.keys + solar.keys).sortedDescending() }
    if (labels.isEmpty()) Text("No completed drives, charges or solar days yet.",color = energyQuiet)
    for (label in labels.take(limit)) {
        val item = byDate[label]
        val prior = byDate[(label.take(4).toInt() - 1).toString() + label.drop(4)]
        Column(tile) {
            Heading(if (years) label else java.time.YearMonth.parse(label).format(DateTimeFormatter.ofPattern("MMMM yyyy")))
            Metrics(Metric("Distance",distance(item?.km,units)),
                Metric("Efficiency",efficiency(item?.efficiency,units)),
                Metric("Prior year",efficiency(prior?.efficiency,units)),stable = true)
            Metrics(Metric("Charge cost",energyMoney.money(item?.cost),
                item?.let { "${it.priced} of ${it.charges} priced" }),
                Metric("SolarSky",energy(solar[label])),
                Metric("Est. capacity",energy(item?.capacity),"Measured charges"),stable = true)
        }
    }
    if (labels.size > limit) EnergyLink("Show earlier periods",energyInk) { limit += 6 }
    Text("Recorded periods only. Efficiency uses measured distance. Capacity needs two complete charges gaining at least 20 percentage points. Compare similar temperatures and charge levels.",color = energyQuiet)
}
