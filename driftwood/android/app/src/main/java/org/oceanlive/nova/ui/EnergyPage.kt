package org.oceanlive.nova.ui

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.graphics.Color
import org.oceanlive.nova.icc.LiveCarData
import org.oceanlive.nova.Demo
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.car.*
import org.oceanlive.nova.cluster.ClusterConfig
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.nav.CoastRoute
import org.oceanlive.nova.nav.NavNotifications
import org.oceanlive.nova.nav.NavPhase
import org.oceanlive.nova.nav.NavSession
import kotlin.math.roundToInt

@Composable
internal fun EnergyPage(page: String, select: (String) -> Unit, openDetail: (String) -> Unit) {
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val units = ClusterConfig.settings.collectAsState().value.units
    var live by remember { mutableStateOf(EnergyData()) }
    var reading by remember { mutableStateOf<EnergyReading?>(null) }
    var forecast by remember { mutableStateOf<Forecast?>(null) }
    var phoneRoute by remember { mutableStateOf<CoastRoute?>(null) }
    var nativeArrival by remember { mutableStateOf<Double?>(null) }
    var stops by remember { mutableStateOf(false) }
    val trips by TripLog.trips.collectAsState()
    val charges by TripLog.charges.collectAsState()
    val demo by Demo.on.collectAsState()
    LaunchedEffect(owner, demo) {
        if (demo) return@LaunchedEffect
        withContext(Dispatchers.IO) { ClusterConfig.load(context) }
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val subscription = LiveCarData.subscribe()
            try {
                var deadline = 0L
                var previous: Pair<EnergyHistory, Boolean>? = null
                while (true) {
                    val now = SystemClock.elapsedRealtime()
                    val history = TripLog.energyHistory
                    live = currentEnergy()
                    reading = history.reading(now)
                    val guiding = NavSession.ui.value.takeIf { it.phase == NavPhase.GUIDING }
                    phoneRoute = if (guiding == null) NavNotifications.coastRoute else null
                    val nav = guiding?.takeUnless { it.rerouting }
                    nativeArrival = nav?.energy?.destPct?.takeIf { it.isFinite() && it <= 100 }
                    stops = nav?.stops?.isNotEmpty() == true
                    val key = history to (live.remaining != null)
                    if (now >= deadline || key != previous) {
                        previous = key
                        deadline = now + 30000
                        forecast = history.forecast(live.remaining)
                    }
                    delay(2000)
                }
            } finally {
                subscription.close()
                live = EnergyData()
                reading = null
                forecast = null
                nativeArrival = null
                phoneRoute = null
            }
        }
    }
    val ink = if (Stock.on) Stock.colours.ink else NovaColors.Ink
    val quiet = if (Stock.on) Stock.colours.quiet else NovaColors.Muted
    val card = if (Stock.on) Stock.colours.card else NovaColors.Glass
    val accent = if (Stock.on) ink else NovaColors.Cyan
    val green = Color(0xff28b879)
    val panel = Modifier.fillMaxWidth().background(card, RoundedCornerShape(16.dp)).padding(20.dp)
    fun distance(km: Double) = units.distance(km).roundToInt().toString() + " " + units.distance
    val points = reading?.points.orEmpty()
    val speeds = forecast?.speeds.orEmpty()
    val range = forecast?.km ?: live.range
    val route = phoneRoute
    val arrival = nativeArrival ?: route?.arrivalPercent(live.soc, range)
    val efficiency = reading?.instant
    val active = TripLog.live.collectAsState().value?.takeIf { it.trip && it.km.isFinite() && it.km > 0 && reading != null }
    val recorded = remember(charges) { charges.filter { !it.estimated && it.addedKwh.isFinite() && it.addedKwh > 0 } }
    val pages = listOf("Now", "Range", "Battery", "Trips", "Charging", "SolarSky")
    val openTab = LocalOpenTab.current
    val tabs = LocalTabs.current
    val icc = LocalPlatform.current == org.oceanlive.nova.Platform.ICC
    val stock = Stock.on
    val tools = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (title in pages) Text(title, color = if (page == title) ink else quiet, fontSize = 21.sp,
                modifier = Modifier.background(if (page == title) card else Color.Transparent, RoundedCornerShape(28.dp))
                    .clickable { select(title) }.padding(horizontal = 20.dp, vertical = 14.dp))
        }
        key(page) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (page == "Now" || page == "Range") {
                    if (range != null || live.soc != null || arrival != null || route != null) Column(panel, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            range?.let { EnergyFigure("Current range", distance(it), ink) }
                            live.soc?.let { EnergyFigure("Battery", "%.0f%%".format(it), ink) }
                            arrival?.let {
                                val label = when {
                                    route == null -> "Charge at arrival"
                                    route.stop -> "Est. at stop"
                                    else -> "Est. at arrival"
                                }
                                EnergyFigure(label, if (it < 0) "Charge needed" else "%.0f%%".format(it), ink)
                            }
                        }
                        live.soc?.let {
                            val fill = when {
                                it <= 10 -> Color(0xffe55751)
                                it <= 20 -> Color(0xffe5ab38)
                                else -> green
                            }
                            Box(Modifier.fillMaxWidth().height(30.dp).background(quiet.copy(alpha = .22f), RoundedCornerShape(12.dp))) {
                                Box(Modifier.fillMaxHeight().fillMaxWidth(it.toFloat()/100f).background(fill, RoundedCornerShape(12.dp)))
                            }
                        }
                        if (route != null) CoastRouteLine(route, units, quiet, page == "Range")
                        if (arrival != null && stops) Text("Arrival includes planned charging", color = quiet)
                    }
                }
                when (page) {
                    "Now" -> {
                        if (range == null && live.soc == null && arrival == null && efficiency == null && live.power == null) {
                            Column(panel) {
                                Text("Waiting for vehicle readings", color = quiet, fontSize = 20.sp)
                                EnergyLink("Car data settings", ink, carDataLink())
                            }
                        }
                        efficiency?.let {
                            Column(panel) {
                                EnergyFigure("Current efficiency", "%.0f ".format(units.whPer(it * 1000)) + units.efficiency,
                                    if (it < 0) green else ink)
                            }
                        }
                        if (live.power != null || live.temperature != null || live.aux != null) Column(panel) {
                            live.power?.let { EnergyFact(if (it > 0) "Into pack" else "Pack draw", "%.1f kW".format(kotlin.math.abs(it))) }
                            live.temperature?.let { EnergyFact("Pack temperature", "%.1f °C".format(it)) }
                            live.aux?.let { EnergyFact("12 V battery", "%.2f V".format(it)) }
                        }
                    }
                    "Range" -> {
                        if (points.size < 2 && speeds.isEmpty())
                            Text("The battery chart appears after driving. Speed comparisons need readings from two drives.", color = quiet)

                        if (points.size > 1) {
                            Column(panel, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Battery this drive", color = ink, fontSize = 23.sp)
                                run {
                                    val firstKm = points.first().km
                                    val spanKm = points.last().km - firstKm
                                    val high = minOf(100.0, points.maxOf { it.percent } + 2)
                                    val low = maxOf(0.0, points.minOf { it.percent } - 2)
                                    Row {
                                        Column(Modifier.height(142.dp).padding(end = 10.dp), verticalArrangement = Arrangement.SpaceBetween) {
                                            for (v in listOf(high, (low + high)/2, low)) Text("%.1f%%".format(v), color = quiet)
                                        }
                                        Column(Modifier.weight(1f)) {
                                            Canvas(Modifier.fillMaxWidth().height(142.dp).padding(vertical = 10.dp)) {
                                                for (y in listOf(0f, size.height/2, size.height))
                                                    drawLine(quiet.copy(alpha = .35f), Offset(0f,y), Offset(size.width,y))
                                                fun at(p: ChargePoint) = Offset((size.width * (p.km - firstKm) / spanKm).toFloat(),
                                                    (size.height * (high - p.percent) / (high - low)).toFloat())
                                                for (i in 1 until points.size) drawLine(accent, at(points[i-1]), at(points[i]), 3.dp.toPx())
                                            }
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                for (i in 0..3) Text("%.1f ".format(units.distance(firstKm + spanKm*i/3)) + units.distance, color = quiet)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (speeds.isNotEmpty()) Column(panel) {
                            Text("Range at speed", color = ink, fontSize = 23.sp)
                            for (row in speeds) EnergyFact(
                                units.speed(row.mph * 1.609344).roundToInt().toString() + " " + units.speed +
                                    "  ·  " + distance(row.sampledKm) + " sampled", distance(row.km))
                        }
                    }
                    "Battery" -> if (live.battery || reading?.parkedKwh != null) Column(panel) {
                        live.soc?.let { EnergyFact("Battery", "%.0f%%".format(it)) }
                        live.remaining?.let { EnergyFact("Energy remaining", "%.1f kWh".format(it)) }
                        live.capacity?.let { EnergyFact("Pack capacity", "%.1f kWh".format(it)) }
                        live.temperature?.let { EnergyFact("Pack temperature", "%.1f °C".format(it)) }
                        live.volts?.let { EnergyFact("Pack voltage", "%.1f V".format(it)) }
                        live.amps?.let { EnergyFact("Pack current", "%.1f A".format(it)) }
                        live.minimum?.let { EnergyFact("Lowest cell", "%.3f V".format(it)) }
                        live.maximum?.let { EnergyFact("Highest cell", "%.3f V".format(it)) }
                        live.spread?.let { EnergyFact("Cell spread", "%.0f mV".format(it)) }
                        live.aux?.let { EnergyFact("12 V battery", "%.2f V".format(it)) }
                        live.auxSoc?.let { EnergyFact("12 V charge", "%.0f%%".format(it)) }
                        reading?.let { current ->
                            current.parkedKwh?.let { EnergyFact("Parked draw · ${current.parkedMinutes} min observed", "%.3f kWh".format(it)) }
                        }
                        live.health?.let { EnergyFact("12 V health", it.name, when (it) {
                            V12Health.Ok -> green
                            V12Health.Weak, V12Health.Critical -> Color(0xffe55751)
                            else -> Color(0xffe5ab38)
                        }) }
                    }
                    "SolarSky" -> SolarSkyPage(trips, units, panel, ink, quiet, icc && !demo)
                    "Trips" -> {
                        if (icc && !demo) VehicleOdometer(panel, units)
                        EnergyTrips(trips, units, panel, ink, active)
                    }
                    "Charging" -> {
                        if (live.charging) Column(panel) {
                            live.chargingKw?.let { EnergyFact("Charging power", "%.1f kW".format(it)) }
                            live.limit?.let { EnergyFact("Charge limit", "%.0f%%".format(it)) }
                            live.minutes?.let { EnergyFact("Time to limit", "%.0f min".format(it)) }
                            live.added?.let { EnergyFact("Energy added", "%.1f kWh".format(it)) }
                            live.addedKm?.let { EnergyFact("Range added", distance(it)) }
                        }
                        if (!demo && icc) EnergyControls(panel, ink)
                        if (recorded.isNotEmpty()) Column(panel) {
                            Text("Recent charging", color = ink, fontSize = 23.sp)
                            for (c in recorded.take(10)) EnergyFact(
                                java.text.DateFormat.getDateTimeInstance(2, 3).format(java.util.Date(c.start)),
                                "%.1f kWh".format(c.addedKwh))
                        }
                    }
                }
                when (page) {
                    "Battery" -> Row(tools) {
                        EnergyLink(if (stock) "12 V details" else "Battery details", ink) { openDetail("details") }
                        if (stock) EnergyLink("Pack details", ink) { openDetail("pack") }
                        EnergyLink("BatteryBuddy", ink) { openDetail("dash") }
                    }
                    "Trips" -> EnergyLink("Trip and charging history", ink) { openDetail("trips") }
                    "Charging" -> Row(tools) {
                        if (icc) EnergyLink("Charge scheduling", ink) {
                            if (stock) openDetail("cheap") else {
                                SettingsFocus.request("Charging")
                                openTab(Tab.SETTINGS)
                            }
                        }
                        if (Tab.CHARGE in tabs) EnergyLink("Chargers", ink) { openTab(Tab.CHARGE) }
                        if (Tab.ROUTE in tabs) EnergyLink("Trip planner", ink) { openTab(Tab.ROUTE) }
                        EnergyLink("Charging history", ink) { openDetail("trips") }
                    }
                }
            }
        }
    }
}

@Composable private fun EnergyLink(label: String, ink: Color, open: () -> Unit) {
    Text(label, color = ink, fontSize = 19.sp, modifier = Modifier.padding(4.dp)
        .background(ink.copy(alpha = .09f), RoundedCornerShape(24.dp)).clickable(onClick = open)
        .padding(horizontal = 20.dp, vertical = 14.dp))
}

@Composable private fun EnergyControls(panel: Modifier, ink: Color) {
    var busy by remember { mutableStateOf(false) }
    val reads = rememberChargingReads(busy)
    val state = reads.startStop?.state
    val controls = BatteryCharging.controls(reads.bridge, BatteryCharging.kind(reads.bridge, state))
    val limit = controls.limit && reads.tire?.limit != null
    val rate = controls.rate && reads.tire != null
    val startStop = controls.startStop && reads.startStop?.button != null
    if (!limit && !rate && !startStop) return
    Column(panel) {
        Text("Settings", color = ink, fontSize = 23.sp)
        if (startStop) ChargeStartStopControl(reads.startStop, onBusy = { busy = it }, showState = true)
        if (limit) ChargeLimitRow(reads.tire) { busy = it }
        if (rate) ChargeRateRow(reads.tire)
    }
}

@Composable internal fun EnergyFigure(title: String, value: String, color: Color) {
    Column {
        Text(title, color = if (Stock.on) Stock.colours.quiet else NovaColors.Muted, fontSize = 18.sp)
        Text(value, color = color, fontSize = 40.sp)
    }
}

@Composable internal fun EnergyFact(title: String, value: String, color: Color? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(title, color = if (Stock.on) Stock.colours.quiet else NovaColors.Muted, fontSize = 19.sp)
        Text(value, color = color ?: if (Stock.on) Stock.colours.ink else NovaColors.Ink, fontSize = 21.sp)
    }
}

@Composable private fun VehicleOdometer(panel: Modifier, units: Units) {
    val owner = LocalLifecycleOwner.current
    var km by remember { mutableStateOf<Double?>(null) }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                while (true) {
                    km = withContext(Dispatchers.IO) { energyOdometerKm() }
                    delay(60_000)
                }
            } finally { km = null }
        }
    }
    km?.let { Column(panel) { EnergyFact("Odometer", BatteryText.odometer(it, units)) } }
}

@Composable private fun EnergyTrips(trips: List<Trip>, units: Units, panel: Modifier, ink: Color, active: LiveRecording?) {
    val price by TripLog.pricePerKwh.collectAsState()
    active?.let {
        Column(panel) {
            EnergyFigure("This drive", "%.1f ".format(units.distance(it.km)) + units.distance, ink)
            if (it.kwh.isFinite() && it.kwh != 0.0) EnergyFact("Net energy", "%.2f kWh".format(it.kwh))
        }
    }
    if (trips.isEmpty()) return
    val prefs = LocalContext.current.getSharedPreferences("energyTrips", 0)
    var period by remember { mutableStateOf("7 days") }
    var reset by remember(period) { mutableLongStateOf(prefs.getLong(period, 0)) }
    val custom = period == "Trip A" || period == "Trip B"
    val selected = remember(trips, period, reset) {
        val days = when (period) { "7 days" -> 7; "30 days" -> 30; "365 days" -> 365; else -> null }
        val start = days?.let { System.currentTimeMillis() - it * 86400000L } ?: if (custom) reset else 0L
        trips.filter { it.start >= start && it.distanceKm.isFinite() && it.distanceKm > 0 }
    }
    var editing by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (label in listOf("7 days", "30 days", "365 days", "All recorded", "Trip A", "Trip B")) {
            Text(label, color = ink, fontSize = 18.sp, modifier = Modifier
                .background(ink.copy(alpha = if (label == period) .18f else .05f), RoundedCornerShape(18.dp))
                .clickable { period = label }.padding(14.dp))
        }
    }
    Column(panel) {
        if (custom) androidx.compose.material3.TextButton(onClick = { confirming = true }) { Text("Reset $period") }
        if (selected.isEmpty()) Text("No completed trips in this period", color = ink)
        else {
            val km = selected.sumOf { it.distanceKm }
            EnergyFigure("Distance", "%.1f ".format(units.distance(km)) + units.distance, ink)
            EnergyFact("Drives", selected.size.toString())
            if (selected.all { it.hasPower && it.netKwh.isFinite() }) {
                val net = selected.sumOf { it.netKwh }
                EnergyFact("Energy used", "%.1f kWh".format(net))
                EnergyFact("Regenerated", "%.1f kWh".format(selected.sumOf { it.regenKwh }))
                EnergyFact("Efficiency", "%.0f ".format(units.whPer(net * 1000 / km)) + units.efficiency)
                if (net >= 0) {
                    price?.let { EnergyFact("Estimated driving cost", TripText.money(net * it)) }
                    androidx.compose.material3.TextButton(onClick = { editing = true }) {
                        Text(price?.let { "Edit price  ·  " + "%.3f".format(it) + " / kWh" } ?: "Set price per kWh")
                    }
                }
            }
        }
    }
    if (selected.isNotEmpty()) {
        val daily = remember(selected, units) {
            val zone = java.time.ZoneId.systemDefault()
            selected.groupBy { java.time.Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate() }
                .mapValues { (_, drives) -> units.distance(drives.sumOf { it.distanceKm }) }.toSortedMap()
        }
        Column(panel) {
            Text("Distance by driving day", color = ink, fontSize = 22.sp)
            val top = kotlin.math.ceil(daily.values.maxOrNull() ?: 1.0).coerceAtLeast(1.0)
            Row(Modifier.padding(top = 16.dp)) {
                Column(Modifier.height(160.dp), verticalArrangement = Arrangement.SpaceBetween) {
                    for (v in listOf(top, top/2, 0.0)) Text("%.1f ".format(v) + units.distance, color = ink)
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    for ((day, value) in daily.entries.reversed().take(31)) {
                        Column(Modifier.width(76.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                            Box(Modifier.height(160.dp).width(36.dp), contentAlignment = androidx.compose.ui.Alignment.BottomCenter) {
                                Box(Modifier.fillMaxWidth().fillMaxHeight((value/top).toFloat()).background(ink, RoundedCornerShape(6.dp)))
                            }
                            Text(day.format(java.time.format.DateTimeFormatter.ofPattern("MMM d")), color = ink)
                        }
                    }
                }
            }
        }
    }
    if (confirming) androidx.compose.material3.AlertDialog(
        onDismissRequest = { confirming = false }, title = { Text("Reset $period?") },
        text = { Text("Only drives starting after this reset will count. Saved trips stay in history.") },
        confirmButton = { androidx.compose.material3.TextButton(onClick = {
            reset = System.currentTimeMillis()
            prefs.edit().putLong(period, reset).apply()
            confirming = false
        }) { Text("Reset") } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { confirming = false }) { Text("Cancel") } }
    )
    if (editing) EnergyPriceDialog { editing = false }
}

@Composable internal fun EnergyPriceDialog(close: () -> Unit) {
    var input by remember { mutableStateOf("") }
    val rate = TripText.parsePrice(input)
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { close() }, title = { Text("Price per kWh") },
        text = {
            Column {
                Text(input, fontSize = 30.sp)
                for (line in listOf("123", "456", "789", ".0⌫")) Row {
                    for (digit in line) androidx.compose.material3.TextButton(modifier = Modifier.weight(1f), onClick = {
                        if (digit == '⌫') input = input.dropLast(1)
                        else if (input.length < 8 && (digit != '.' || '.' !in input)) input += digit
                    }) { Text(digit.toString(), fontSize = 24.sp) }
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(enabled = rate != null, onClick = {
            TripLog.setPricePerKwh(rate)
            close()
        }) { Text("Save") } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { close() }) { Text("Cancel") } }
    )
}

@Composable
private fun CoastRouteLine(route: CoastRoute, units: Units, color: Color, showRoad: Boolean) {
    val context = LocalContext.current
    val details = buildList {
        add(if (route.stop) "CoastPlay · Next stop" else "CoastPlay")
        route.destination?.let { add(it) }
        if (route.recalculating) {
            add("Recalculating…")
        } else {
            route.remainingMeters?.let { add("%.1f ".format(units.distance(it / 1000.0)) + units.distance) }
            val now = System.currentTimeMillis()
            route.remainingSeconds?.takeIf { it <= (Long.MAX_VALUE - now) / 1000 }?.let {
                val eta = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(now + it * 1000))
                add("ETA $eta")
            }
        }
    }
    Text(details.joinToString(" · "), color = color, fontSize = 19.sp, maxLines = 2,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    if (showRoad) route.currentRoad?.let {
        Text(it, color = color, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}
