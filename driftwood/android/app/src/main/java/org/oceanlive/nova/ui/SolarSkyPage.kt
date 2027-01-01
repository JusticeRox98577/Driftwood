package org.oceanlive.nova.ui

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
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
import org.oceanlive.nova.car.*
import org.oceanlive.nova.cluster.Units

private fun solarEnergy(kwh: Double) =
    if (kwh < 1) "%.0f Wh".format(kwh * 1000) else "%.2f kWh".format(kwh)

@Composable internal fun SolarSkyPage(trips: List<Trip>, units: Units, panel: Modifier, ink: Color, quiet: Color, readCar: Boolean, scroll: androidx.compose.foundation.ScrollState) {
    val owner = LocalLifecycleOwner.current
    var today by remember { mutableStateOf(LocalDate.now()) }
    var elapsed by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val current by SolarHistory.latest.collectAsState()
    LaunchedEffect(owner, readCar) {
        if (readCar) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            SolarHistory.visible = true
            try {
                while (true) {
                    today = LocalDate.now()
                    elapsed = SystemClock.elapsedRealtime()
                    delay(5000)
                }
            } finally { SolarHistory.visible = false }
        }
    }
    val report = remember(current,elapsed,readCar) {
        if (readCar) current.validated(maxOf(elapsed,SystemClock.elapsedRealtime()),today) else SolarReport()
    }
    SolarCards(trips, units, panel, ink, quiet, today, report, scroll=scroll)
}

private fun distanceRate(trips: List<Trip>): Double? {
    val measured = trips.filter { it.hasPower && it.netKwh.isFinite() && it.distanceKm.isFinite() }
    val energy = measured.sumOf { it.netKwh }
    return if (energy > 0) (measured.sumOf { it.distanceKm } / energy).takeIf { it > 0 } else null
}

@Composable internal fun SolarCards(trips: List<Trip>, units: Units, panel: Modifier, ink: Color,
    quiet: Color, today: LocalDate, report: SolarReport, initial: String = "Today", sampleRate: Double? = null,
    scroll: androidx.compose.foundation.ScrollState? = null) {
    val sun = if (ink.luminance() > .5f) Color(0xffffbf57) else Color(0xff975600)
    val generating = report.watts?.let { it > 0 } ?: report.active
    val shared by TripLog.pricePerKwh.collectAsState()
    val price = sampleRate ?: shared
    var editing by remember { mutableStateOf(false) }
    val days = report.days
    val zone = ZoneId.systemDefault()
    val longRate = remember(trips) { distanceRate(trips) }
    val recent = remember(trips,today,zone) {
        val start = today.minusDays(29).atStartOfDay(zone).toInstant().toEpochMilli()
        distanceRate(trips.filter { it.start >= start })
    }
    fun distance(kwh: Double?, rate: Double? = recent) =
        if (kwh != null && rate != null) "%.1f %s".format(units.distance(kwh*rate),units.distance) else "—"
    val periods = listOf("Today" to 1,"7 days" to 7,"30 days" to 30,"365 days" to 365,"All recorded" to null)
    var selected by remember { mutableStateOf(initial.removeSuffix("Range").takeIf { name -> periods.any { it.first == name } } ?: "Today") }
    var range by remember { mutableStateOf(initial.endsWith("Range")) }
    var insights by remember { mutableStateOf(initial == "Insights") }
    LaunchedEffect(insights) { scroll?.scrollTo(0) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val preview = androidx.compose.ui.platform.LocalInspectionMode.current
    val pack = remember(context,preview) { if (preview) org.oceanlive.nova.obd.Battery.BIG else
        org.oceanlive.nova.obd.Battery.of(org.oceanlive.nova.Prefs(context).obdBattery) }
    if (insights) {
        if (!androidx.compose.ui.platform.LocalInspectionMode.current) androidx.activity.compose.BackHandler { insights = false }
        EnergyLink("‹  SolarSky",ink) { insights = false }
        SolarInsights(panel,today,report,price,sun,units,longRate,pack.usableKwh)
        return
    }
    Column(panel, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("SolarSky", fontSize = 24.sp, color = ink)
            Text(when(generating) { true -> "Generating"; false -> "Idle"; null -> "Waiting for readings" },
                color = if (generating == true) sun else quiet, fontSize = 19.sp)
        }
        Metrics(Metric("Generating now",report.watts?.let { "%.0f W".format(it) } ?: "—",
            report.peak?.let { "Peak %.0f W".format(it.second) } ?: "Peak —", tint=sun),
            Metric("Today",days[today]?.let(::solarEnergy) ?: "—","Recorded"),
            Metric("Range equivalent",distance(days[today]),"Today"),stable=true)
        SolarRoof(generating == true)
    }
    val period = periods.first { it.first == selected }
    val summary = remember(days,today,period,trips,price,zone) { solarPeriod(days,today,period.second,trips,price,zone) }
    EnergyTabs(periods.map { it.first },period.first,sun=true) { selected=it }
    Column(panel) {
        if (selected == "Today") {
            Heading("Today’s generation")
            SolarCurve(report,sun)
        } else {
            Heading("Generation history")
            Metrics(Metric("Generated",summary?.let { solarEnergy(it.kwh) } ?: "—"),
                Metric("Daily average",summary?.let { solarEnergy(it.kwh/it.daily.size) } ?: "—"),
                Metric("Range equivalent",distance(summary?.kwh)), stable=true)
            EnergyTabs(listOf("Energy","Range"),if (range) "Range" else "Energy",sun=true) { range = it == "Range" }
            SolarBars(summary?.daily.orEmpty(),today,period.second,if (range) recent?.let { units.distance(it) } else 1.0,
                if (range) units.distance else "kWh",sun)
        }
    }
    Column(panel,verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Heading("Solar contribution")
        val driving = summary?.drivingKwh
        Metrics(Metric("Driving energy share",summary?.contribution?.let { "%.1f%%".format(it) } ?: "—",tint=sun),
            Metric("Solar generated",summary?.kwh?.let(::solarEnergy) ?: "—"),
            Metric("Driving energy",driving?.let(::solarEnergy) ?: "—"),stable=true)
        Box(Modifier.fillMaxWidth().height(18.dp).background(quiet.copy(alpha=.18f), RoundedCornerShape(50))) {
            summary?.contribution?.let { share ->
                Box(Modifier.fillMaxHeight().fillMaxWidth((share / 100).toFloat().coerceIn(0f,1f)).background(sun, RoundedCornerShape(50)))
            }
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Metrics(Metric("Electricity value",energyMoney.money(summary?.cost)),
                Metric("Full pack equivalents",summary?.let { "%.3f".format(it.kwh/pack.usableKwh) } ?: "—"),stable=true) }
            ElectricityRateButton(price, ink) { editing = true }
        }
        Text("Share uses driving on recorded days. Range uses 30-day efficiency. Roof power can also supply vehicle systems.",color=quiet,fontSize=18.sp)
    }
    Column(panel) {
        Heading("Lifetime SolarSky")
        Metrics(Metric("Generated",report.lifetimeKwh?.let(::solarEnergy) ?: "—", tint = sun),
            Metric("Range equivalent",distance(report.lifetimeKwh,longRate)),
            Metric("Value at current rate",energyMoney.money(report.lifetimeKwh?.let { kwh -> price?.times(kwh) })),stable=true)
        Text("Vehicle counter · Range uses long-term driving efficiency",color=quiet,fontSize=18.sp)
    }
    EnergyLink("Solar insights   ›",ink) { insights = true }
    if (editing) EnergyPriceDialog { editing = false }
}

@Composable private fun SolarRoof(producing: Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val paint = rememberCarPaint()
    val small = CarTop.small(with(androidx.compose.ui.platform.LocalDensity.current) { 540.dp.toPx() })
    val car = remember(paint, small) { CarTop.picture(context, CarTop.Key(paint, small = small)).asImageBitmap() }
    val phase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(producing) {
        while (producing) {
            phase.floatValue = (SystemClock.elapsedRealtime() % 2000) / 2000f
            delay(50)
        }
    }
    val paths = remember {
        // The roof's own lines on car_top.webp, one side of each: how far from the car's middle, and how far down a car 620 long.
        listOf(
            floatArrayOf(8.1f, 278f, 8.1f, 337f, 0f, 337f),
            floatArrayOf(23f, 278f, 23f, 339.8f, 8.1f, 339.8f, 8.1f, 359.8f, 0f, 359.8f),
            floatArrayOf(38.9f, 278f, 38.9f, 358.8f, 24f, 358.8f, 24f, 379f, 0f, 379f),
            floatArrayOf(54.9f, 278f, 54.9f, 382f, 40.4f, 382f),
            floatArrayOf(8.1f, 515.5f, 8.1f, 454.5f, 0f, 454.5f),
            floatArrayOf(23f, 515.5f, 23f, 451.8f, 8.1f, 451.8f, 8.1f, 430.8f, 0f, 430.8f),
            floatArrayOf(38.9f, 515.5f, 38.9f, 431.8f, 24f, 431.8f, 24f, 410.8f, 0f, 410.8f),
            floatArrayOf(54.9f, 515.5f, 54.9f, 407.8f, 40.4f, 407.8f)).map { at ->
            val trace = Path().apply {
                moveTo(at[0], at[1])
                for (i in 2 until at.size step 2) lineTo(at[i], at[i + 1])
            }
            PathMeasure().apply { setPath(trace, false) }
        }
    }
    val segment = remember { Path() }
    val stroke = remember { Stroke(3.2f, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.widthIn(max = 540.dp).fillMaxWidth().aspectRatio(620f/278f)) {
            withTransform({
                translate(0f, size.height)
                rotate(-90f, Offset.Zero)
                scale(size.width / 620f, size.width / 620f, Offset.Zero)
            }) {
                drawImage(car, dstSize = IntSize(278, 620))
                if (producing) {
                    // Move the leading and trailing edges along each trace at the same normalized pace.
                    fun travel(t: Float): Float {
                        val u = (t / .76f).coerceIn(0f, 1f)
                        return u * u * (3f - 2f * u)
                    }
                    val t = phase.floatValue
                    val start = travel(t - .18f)
                    val end = travel(t)
                    val lime = Color(0xffcaff60).copy(alpha = ((end - start) * 6f).coerceAtMost(1f))
                    if (end > start) for (sign in listOf(1f, -1f)) withTransform({
                        translate(139f, 0f)
                        scale(sign, 1f, Offset.Zero)
                    }) {
                        for (path in paths) {
                            segment.reset()
                            if (path.getSegment(start * path.length, end * path.length, segment)) {
                                drawPath(segment, lime, style = stroke)
                            }
                        }
                    }
                }
            }
        }
    }
}
@Composable private fun SolarInsights(panel: Modifier, today: LocalDate, report: SolarReport, price: Double?,
    sun: Color, units: Units, longRate: Double?, capacity: Double) {
    val days = report.days
    val recent = days.filterKeys { it >= today.minusDays(90) && it < today }
    val annual = recent.values.takeIf { it.size >= 7 }?.average()?.times(365)
    val best = days.maxByOrNull { it.value }
    val month = days.entries.groupBy { it.key.withDayOfMonth(1) }.mapValues { e -> e.value.sumOf { it.value } }.maxByOrNull { it.value }
    val fmt = DateTimeFormatter.ofPattern("MMM d, yyyy")
    Column(panel,verticalArrangement=Arrangement.spacedBy(14.dp)) {
        Heading("Solar insights")
        Metrics(Metric("Annual projection",annual?.let(::solarEnergy) ?: "—",tint=sun),
            Metric("Annual value",energyMoney.money(price?.let { annual?.times(it) })),
            Metric("Equivalent range",if (annual != null && longRate != null) "%.0f %s".format(units.distance(annual*longRate),units.distance) else "—"),stable=true)
        Text("Based on ${recent.size} recorded days in the previous 90. Requires 7 days. Partial days and seasonal changes affect the estimate.",color=energyQuiet,fontSize=19.sp)
    }
    Column(panel,verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Heading("Recorded highlights")
        Metrics(Metric("Best day",best?.value?.let(::solarEnergy) ?: "—",best?.key?.format(fmt) ?: "—"),
            Metric("Best month",month?.value?.let(::solarEnergy) ?: "—",month?.key?.format(DateTimeFormatter.ofPattern("MMM yyyy")) ?: "—"),
            Metric("Highest power",report.recordW?.let { "%.0f W".format(it) } ?: "—","Observed peak"),stable=true)
        Metrics(Metric("Recorded this year",report.yearKwh?.let(::solarEnergy) ?: "—"),
            Metric("Daily average",days.values.takeIf { it.isNotEmpty() }?.average()?.let(::solarEnergy) ?: "—"),
            Metric("Lifetime packs",report.lifetimeKwh?.let { "%.2f".format(it/capacity) } ?: "—"),stable=true)
        Text("Lifetime packs use the vehicle’s lifetime counter and the selected battery’s rated usable capacity.",color=energyQuiet,fontSize=18.sp)
    }
    Column(panel,verticalArrangement=Arrangement.spacedBy(14.dp)) {
        Heading("Seasonal trends · daily average")
        val seasons = days.filterKeys { it >= today.minusDays(365) && it < today }.entries.groupBy { (it.key.monthValue%12)/3 }
        val values = (0..3).map { seasons[it]?.map { e -> e.value }?.average() }
        val top = values.filterNotNull().maxOrNull()?.takeIf { it > 0 } ?: 1.0
        listOf("Dec – Feb","Mar – May","Jun – Aug","Sep – Nov").forEachIndexed { i,label ->
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                Text(label,Modifier.width(134.dp),color=energyInk,fontSize=20.sp)
                Box(Modifier.weight(1f).height(26.dp).background(energyQuiet.copy(alpha=.15f),RoundedCornerShape(9.dp))) {
                    values[i]?.let { Box(Modifier.fillMaxHeight().fillMaxWidth((it/top).toFloat()).background(sun,RoundedCornerShape(9.dp))) }
                }
                Text(values[i]?.let(::solarEnergy) ?: "—",Modifier.width(140.dp),color=energyInk,fontSize=21.sp)
            }
        }
        Text("Previous 365 days · Missing days and unobserved hours are excluded. Energy across an unobserved midnight stays in the lifetime total.",color=energyQuiet,fontSize=18.sp)
    }
    Column(panel,verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Heading("Typical roof power by hour")
        Text("Previous 30 days · At least 3 recorded days per hour",color=energyQuiet,fontSize=18.sp)
        for (start in 0..21 step 3) Metrics(*(start..start+2).map { h ->
            Metric(solarClock(h),report.typical[h]?.let { "%.0f W".format(it) } ?: "—")
        }.toTypedArray(),stable=true)
    }
}
