package org.oceanlive.nova.ui

import android.os.SystemClock
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.graphics.Color
import org.oceanlive.nova.icc.LiveCarData
import org.oceanlive.nova.icc.ChargeTire
import org.oceanlive.nova.icc.ChargeTireRunner
import org.oceanlive.nova.icc.LiveCatalog as Catalog
import org.oceanlive.nova.Demo
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
    var draw by remember { mutableStateOf(TripLog.energyHistory.packDraw(SystemClock.elapsedRealtime())) }
    var live by remember { mutableStateOf(EnergyData()) }
    var reading by remember { mutableStateOf<EnergyReading?>(null) }
    var forecast by remember { mutableStateOf<Forecast?>(null) }
    var phoneRoute by remember { mutableStateOf<CoastRoute?>(null) }
    var outlook by remember { mutableStateOf(OutlookState()) }
    var effects by remember { mutableStateOf<RangeEffects?>(null) }
    var nativeArrival by remember { mutableStateOf<Double?>(null) }
    var stops by remember { mutableStateOf(false) }
    val trips by TripLog.trips.collectAsState()
    val charges by TripLog.charges.collectAsState()
    val demo by Demo.on.collectAsState()
    // Read the head-unit feed before LiveCatalog.overlay, which otherwise replaces
    // it with the raw bridge range even when RANGE_VALID is false.
    val signals by org.oceanlive.nova.Hub.signals.collectAsState()
    LaunchedEffect(owner, demo, units) {
        if (demo) {
            live = EnergyData()
            draw = emptyList()
            reading = null
            forecast = null
            phoneRoute = null
            nativeArrival = null
            stops = false
            return@LaunchedEffect
        }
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
                    draw = history.packDraw(now)
                    val guiding = NavSession.ui.value.takeIf { it.phase == NavPhase.GUIDING }
                    phoneRoute = if (guiding == null) NavNotifications.coastRoute else null
                    val nav = guiding?.takeUnless { it.rerouting }
                    nativeArrival = nav?.energy?.destPct?.takeIf { it.isFinite() && it <= 100 }
                    val snapshot = EnergyOutlook.state
                    val phone = phoneRoute
                    outlook = when {
                        guiding != null && !guiding.rerouting && snapshot.revision == guiding.routeRev -> snapshot
                        phone != null && !phone.recalculating && snapshot.phone && snapshot.destination == phone.destination &&
                            phone.remainingMeters != null && (snapshot.chart == null || snapshot.chart.stop == phone.stop) -> snapshot
                        guiding != null || phone != null -> OutlookState(reason = forecastReason(true,
                            guiding?.rerouting == true || phone?.recalculating == true,
                            phone?.remainingMeters?.div(1000.0) ?: guiding?.guidance?.remainingM?.div(1000.0), live.soc, phone != null))
                        else -> OutlookState()
                    }
                    stops = nav?.stops?.isNotEmpty() == true
                    val key = history to (live.remaining != null)
                    if (now >= deadline || key != previous) {
                        previous = key
                        deadline = now + 30000
                        forecast = history.forecast(live.remaining, units)
                        effects = withContext(Dispatchers.Default) {
                            val params = runCatching { org.oceanlive.nova.route.RoutePlanner.currentFit(context).params }
                                .getOrDefault(org.oceanlive.nova.route.EnergyParams.PRIOR)
                            drivingEffects(live.remaining, forecast?.km, org.oceanlive.nova.nav.NavEnergy.carTempC(), units, params)
                        }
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
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Use the space freed by removing the map. Keep the chart independent of incoming data.
        val chartHeight = if (Stock.on && maxHeight > 1250.dp) 510.dp else 267.dp
        EnergyContent(page, select, openDetail, units, live.withSignals(signals), if (demo) emptyList() else draw,
            reading, forecast, phoneRoute, nativeArrival, stops, trips, charges, demo, chartHeight,
            if (demo) OutlookState() else outlook, effects.takeUnless { demo })
    }
}

@Composable internal fun EnergyContent(
    asked: String, select: (String) -> Unit, openDetail: (String) -> Unit, units: Units,
    live: EnergyData, draw: List<Pair<Double, Double>>, reading: EnergyReading?, forecast: Forecast?,
    phoneRoute: CoastRoute?, nativeArrival: Double?, stops: Boolean, trips: List<Trip>,
    charges: List<ChargeSession>, demo: Boolean, chartHeight: androidx.compose.ui.unit.Dp = 267.dp,
    outlook: OutlookState = OutlookState(), effects: RangeEffects? = null,
    initialSection: BatterySection = BatterySection.Overview,
    parking: List<ParkObservation>? = null,
    tripSection: TripSection = TripSection.Summary, tripPeriod: String? = null,
    tripDistance: Boolean = false, sampleRate: Double? = null, sampleDrive: LiveRecording? = null,
    initialHistory: String? = null, solar: SolarReport? = null, showExplanation: Boolean = false, chargingExample: ChargingExample? = null
) {
    // a BigSky roof has no solar page
    val glass = rememberGlassRoof()
    val page = if (glass && asked == "SolarSky") "Now" else asked
    val ink = if (Stock.on) Stock.colours.ink else NovaColors.Ink
    val quiet = energyQuiet
    val green = mint
    val panel = tile
    fun distance(km: Double) = units.distance(km).roundToInt().toString() + " " + units.distance
    val points = reading?.points.orEmpty()
    val speeds = forecast?.speeds.orEmpty()
    val range = live.range
    val route = phoneRoute
    val arrival = outlook.chart?.future?.last()?.percent ?: nativeArrival ?: route?.arrivalPercent(live.soc, range)
    val efficiency = reading?.instant
    val active = if (page != "Trips") null else sampleDrive ?: TripLog.live.collectAsState().value?.takeIf { it.trip && it.km.isFinite() && it.km > 0 }
    // With the ones worked out from the battery %: most of what goes in overnight, while the screen sleeps.
    val recorded = remember(charges) { charges.filter { it.addedKwh.isFinite() && it.addedKwh > 0 } }
    val pages = listOfNotNull("Now", "Range", "Battery", "Trips", "Charging", "SolarSky".takeUnless { glass })
    val openTab = LocalOpenTab.current
    val tabs = LocalTabs.current
    val icc = LocalPlatform.current == org.oceanlive.nova.Platform.ICC
    val stock = Stock.on
    val tools = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
    fun note(id: String, text: String? = null) = if (id in live.unconfirmed) "Unconfirmed" else text
    val temperature = live.temperature?.takeIf { it.isFinite() }?.let { c ->
        val band = packBand(c).takeUnless { Catalog.PACK_TEMP in live.unconfirmed }
        val color = when (band) {
            PackBand.Cool -> packBlue
            PackBand.Normal -> green
            PackBand.Warm -> Color(0xffe5ab38)
            null -> null
        }
        Metric("Pack temperature", energyTemperature(c, units),
            note(Catalog.PACK_TEMP, band?.let { "● ${it.name}" }), status = color)
    }
    val status = when (live.health) {
        V12Health.Ok -> green
        V12Health.Weak, V12Health.Critical -> Color(0xffe55751)
        else -> Color(0xffe5ab38)
    }
    val aux = live.aux?.let { Metric("12 V battery", "%.2f V".format(it), note(Catalog.V12_VOLTS, live.health?.let { h -> if (h == V12Health.Ok) "● Healthy" else "● ${h.name}" }), status = status.takeUnless { Catalog.V12_VOLTS in live.unconfirmed }) }
    val remaining = live.remaining?.let { Metric("Usable energy", "%.1f kWh".format(it),
        note(REMAINING)) }
    val rangeMetric = Metric(if (live.estimatedRange) "Estimated range" else "Current range",
        range?.let { distance(it) } ?: "—")
    val arrivalMetric = Metric(
        if (route?.stop == true) "Est. at stop" else "Charge at arrival",
        when {
            arrival == null -> "—"
            arrival < 0 -> "Charge needed"
            else -> "%.0f%%".format(arrival)
        }, if (arrival == null && route == null) "No forecast" else null)
    val rate = efficiency?.let { Metric("Current efficiency", "%.3f kWh/".format(units.whPer(it)) + units.distance,
        "Last 5 seconds", if (it < 0) green else ink) }
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 50.dp),horizontalArrangement=Arrangement.spacedBy(24.dp)) {
            Text("Energy", fontSize = 42.sp, lineHeight = 50.sp, color = ink, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            if (icc && !demo && page != "Charging") Column(Modifier.weight(1f)) { EnergyChargeNotice(null, ink) }
        }
        var section by remember(page) { mutableStateOf(initialSection) }
        val fromNow = page == "Now" && section == BatterySection.Thermal
        val visiblePage = if (fromNow) "Battery" else page
        EnergyTabs(pages, visiblePage) { tab ->
            if (fromNow) section = BatterySection.Overview
            select(tab)
        }
        var tripView by remember(page) { mutableStateOf(tripSection) }
        val example = chargingExample.takeIf { androidx.compose.ui.platform.LocalInspectionMode.current }
        var chargeView by remember(page) { mutableStateOf(example?.view ?: ChargeView.Main) }
        key(page, section) {
            val scroll = rememberScrollState()
            LaunchedEffect(tripView,chargeView) { scroll.scrollTo(0) }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (visiblePage == "Now" || visiblePage == "Range") {
                    Column(panel) {
                        val minimum = org.oceanlive.nova.car.FORECAST_MIN_KM
                        val drivingNote = when {
                            forecast == null -> null
                            forecast.km != null -> note(REMAINING, "Recent consumption")
                            forecast.measuredKm < minimum -> {
                                val done = kotlin.math.floor(units.distance(forecast.measuredKm)).toInt()
                                "Learning · $done / ${distance(minimum)}"
                            }
                            live.remaining == null -> "Waiting for battery"
                            else -> "Collecting data"
                        }
                        val driving = Metric("Driving estimate", forecast?.km?.let { distance(it) } ?: "—", drivingNote)
                        val current = if (page == "Now") rate ?: Metric("Current efficiency", "—", "Last 5 seconds") else null
                        EnergyHeadline(*listOfNotNull(current, rangeMetric, driving, arrivalMetric).toTypedArray())
                        Level(live.soc, reserve = true)
                        Box(Modifier.fillMaxWidth().height(if (page == "Range") 72.dp else 48.dp)) {
                            Column {
                                if (route != null) CoastRouteLine(route, units, quiet, page == "Range")
                                if (arrival != null && stops) Text("Arrival includes planned charging", color = quiet, maxLines = 1)
                            }
                        }
                    }
                }
                when (visiblePage) {
                    "Now" -> {
                        LivePowerCard(draw, chartHeight)
                        Metrics(
                            (temperature ?: Metric("Pack temperature", "—")).copy(onClick = { section = BatterySection.Thermal }),
                            (remaining ?: Metric("Usable energy", "—")).copy(label = "Energy remaining", onClick = { select("Battery") }),
                            (aux ?: Metric("12 V battery", "—")).copy(onClick = { openDetail("12v") }),
                            cards = true
                        )
                        if (!androidx.compose.ui.platform.LocalInspectionMode.current)
                            EnergyLink("Car data settings", ink, carDataLink())
                    }
                    "Range" -> {
                        val chart = outlook.chart
                        Box(Modifier.fillMaxWidth().heightIn(min = 492.dp)) {
                            if (chart != null) OutlookCard(chart, units)
                            else Column(panel.height(444.dp)) {
                                Heading("Battery this drive")
                                Text(outlook.reason, color = quiet, fontSize = NovaType.Secondary, minLines = 2)
                                Box(Modifier.fillMaxWidth().height(270.dp),contentAlignment=androidx.compose.ui.Alignment.Center) {
                                    if (points.size > 1) Trace(points.map { it.km to it.percent }, mint, units, suffix = "%")
                                    else Text("Waiting for drive readings",color=quiet)
                                }
                            }
                        }
                        val factors = chart?.effects ?: effects
                        val rows = speeds.ifEmpty { cruiseTargets.getValue(units).map { Cruise(it,null,0.0,0) } }
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            if (maxWidth >= 860.dp) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                    Box(Modifier.weight(1f)) { SpeedCard(rows, units) }
                                    Box(Modifier.weight(1f)) { EffectsCard(factors, units) }
                                }
                            } else Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                SpeedCard(rows, units)
                                EffectsCard(factors, units)
                            }
                        }
                        Text(if (REMAINING in live.unconfirmed) "Driving estimates use an unconfirmed reading for energy left." else " ",color=quiet)
                        if (!demo && (route != null || icc)) ParallelRouteSwitch()
                        Column(panel) {
                            var details by remember { mutableStateOf(showExplanation) }
                            Text((if (details) "−  " else "+  ") + Lang.t("How this estimate works"), color = ink,
                                fontSize = 21.sp, modifier = Modifier.fillMaxWidth().clickable { details = !details }.padding(vertical = 10.dp))
                            if (details) {
                                Text("Arrival outlook compares the first plan with the current forecast. CoastPlay uses remaining distance and vehicle range unless an approximate Driftwood route is available.", color = quiet)
                                Text("Range effects are estimates. Heating and cooling includes cabin and battery loads. The driving adjustment includes differences the model cannot separate.", color = quiet)
                                Text(if (forecast?.km == null) "Current range comes from the vehicle when available. A separate driving estimate needs at least ${if (units == Units.MI) "20 mi" else "32.2 km"} of measured driving across trips and a reading for remaining energy."
                                    else "The driving estimate divides remaining energy by average consumption over the last ${if (units == Units.MI) "20–40 mi" else "32–64 km"} across trips. It does not account for terrain.", color = quiet)
                                Text("Speed comparisons require at least ${cruiseDistance(units)} of steady driving at that speed across two drives.", color = quiet)
                            }
                        }
                    }
                    "Battery" -> EnergyBattery(section, { section = it }, openDetail, live, charges,
                        parking ?: if (demo) emptyList() else TripLog.energyHistory.parking(), units, temperature, remaining, aux, fromNow)
                    "SolarSky" -> if (solar != null && androidx.compose.ui.platform.LocalInspectionMode.current)
                        SolarCards(trips, units, panel, ink, quiet, java.time.LocalDate.now(), solar, initialHistory ?: "Today", sampleRate)
                    else SolarSkyPage(trips, units, panel, ink, quiet, icc && !demo, scroll)
                    "Trips" -> {
                        EnergyTrips(trips, units, active, remember(charges) { charges.maxOfOrNull { it.end } },
                            reading?.consumption.orEmpty(), tripView, { tripView = it }, tripPeriod, tripDistance, sampleRate)
                        if (icc && !demo && tripView == TripSection.Summary) VehicleOdometer(panel, units)
                    }
                    "Charging" -> {
                        var busy by remember { mutableStateOf(false) }
                        val edit = if (icc && !demo) energyLimit.state.collectAsState().value else ChargeLimitEdit.State()
                        val reads = if (icc && !demo && chargeView == ChargeView.Main) rememberChargingReads(busy, edit.revision) else null
                        // Hold a verified choice until the refresh after a write arrives.
                        val target = edit.desired ?: edit.verified?.takeIf { reads?.revision != edit.revision }
                            ?: reads?.tire?.limit
                        if (reads != null && chargeView == ChargeView.Main) EnergyChargeNotice(reads, ink)
                        ChargingPage(live,units,recorded,initialHistory ?: "30 days",chargeView,{chargeView=it},
                            icc && !demo,example,rangeMetric,settings = {
                                if (reads != null) {
                                    EnergyControls(panel, reads, target, busy) { busy = it }
                                    edit.error?.let { SettingStatus(it, size = NovaType.Label) }
                                    Column(tile) {
                                        Heading("Charge scheduling")
                                        OffPeakControls(reads.startStop?.state)
                                    }
                                } else if (example != null) Column(tile) {
                                    Heading("Settings · Preview")
                                    Row {
                                        for ((name,value) in listOf("Charge limit" to "80%", "AC current" to "32 A"))
                                            Column(Modifier.weight(1f)) {
                                                Heading(name)
                                                EnergyStepper(value,false,false) {}
                                            }
                                    }
                                    Heading("Charge scheduling")
                                    TripLine("Home AC  ·  11:00 PM – 6:00 AM")
                                }
                            }, target=target?.toDouble(), reads=reads)

                    }
                }
                when (page) {
                    "Trips" -> if (tripView == TripSection.Summary) EnergyLink("Trip and charging history", ink) { openDetail("trips") }
                    "Charging" -> if (chargeView == ChargeView.Main) Row(tools) {
                        if (Tab.CHARGE in tabs) EnergyLink("Chargers", ink) { openTab(Tab.CHARGE) }
                        EnergyLink("Charging history", ink) { openDetail("trips") }
                    }
                }

            }
        }
    }
}

@Composable internal fun ElectricityRateButton(price: Double?, ink: Color, edit: () -> Unit) {
    EnergyLink(price?.let { "Edit electricity rate  ·  %.3f / kWh".format(it) } ?: "Set price per kWh", ink, edit)
}

@Composable internal fun EnergyLink(label: String, ink: Color, open: () -> Unit) {
    Text(label, color = ink, fontSize = 19.sp, modifier = Modifier.padding(4.dp)
        .background(ink.copy(alpha = .09f), RoundedCornerShape(24.dp)).clickable(onClick = open)
        .padding(horizontal = 20.dp, vertical = 14.dp))
}

@Composable private fun EnergyChargeNotice(reads: ChargingReads?, ink: Color) {
    if (androidx.compose.ui.platform.LocalInspectionMode.current) return
    val now = rememberChargeNow(rememberCarSignals(), rememberLiveCar(), reads)
    if (now.doing == ChargeWords.Doing.ERROR) {
        Text(now.headline ?: "Charging error", color = ink, fontSize = 22.sp)
        chargeGuess(now)?.let { Text(it, color = ink) }
    } else if (reads != null) {
        val cheap = rememberCheapHours(reads.startStop?.state)
        if (cheap.does != null) Text(cheap.line, color = ink, fontSize = 22.sp)
    }
}

@Composable private fun EnergyControls(panel: Modifier, reads: ChargingReads, target: Int?, busy: Boolean, onBusy: (Boolean) -> Unit) {
    val context = LocalContext.current.applicationContext
    val state = reads.startStop?.state
    val controls = BatteryCharging.controls(reads.bridge, BatteryCharging.kind(reads.bridge, state))
    val limit = controls.limit && target != null
    val rate = controls.rate && reads.tire != null
    val startStop = controls.startStop && reads.startStop?.button != null
    Column(panel) {
        Heading("Settings")
        Box(Modifier.fillMaxWidth().heightIn(min = 100.dp)) {
            if (startStop) ChargeStartStopControl(reads.startStop, onBusy = onBusy, showState = true)
            else Text("Start and stop unavailable", color = energyQuiet)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val field: @Composable (Boolean, Modifier) -> Unit = { isRate, modifier ->
                Column(modifier.heightIn(min = 160.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                    Heading(if (isRate) "AC current" else "Charge limit")
                    if ((isRate && !rate) || (!isRate && !limit)) Box(Modifier.height(78.dp)) { Text("—",color=energyQuiet) }
                    else if (isRate) ChargeRateRow(reads.tire, stepper = true)
                    else if (target != null) {
                        val t = ChargeTire.Target.LIMIT
                        val available = !busy && reads.tire?.parked == true && !reads.tire.demo &&
                            reads.tire.limit != null && ChargeTire.allowed(t, target)
                        EnergyStepper(t.shown(target), available && target > t.range.first,
                            available && target < t.range.last) { more ->
                            energyLimit.tap(target, more) { from, to ->
                                withContext(Dispatchers.IO) { ChargeTireRunner.engine(context).setLimit(from, to) }
                            }
                        }
                    }
                }
            }
            if (maxWidth >= 900.dp) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                field(false, Modifier.weight(1f))
                field(true, Modifier.weight(1f))
            } else Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                field(false, Modifier.fillMaxWidth())
                field(true, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable internal fun EnergyFact(title: String, value: String, color: Color? = null) {
    Metrics(Metric(title, value, tint = color), stable = true)
}

@Composable internal fun ChartReading(label: String, value: String, tint: Color) {
    Row(Modifier.fillMaxWidth().height(45.dp), horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(label, color = energyQuiet, fontSize = 21.sp, maxLines = 1)
        Text(value, color = tint, fontSize = 25.sp, maxLines = 1)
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
    Column(panel) { EnergyFact("Odometer", km?.let { BatteryText.odometer(it, units) } ?: "—") }
}

@Composable internal fun EnergyPriceDialog(close: () -> Unit) {
    EnergyNumberDialog("Price per kWh", { TripLog.setPricePerKwh(it) }, close)
}

@Composable internal fun EnergyNumberDialog(title: String, save: (Double)->Unit, close: () -> Unit) {
    var input by remember { mutableStateOf("") }
    val rate = TripText.parsePrice(input)
    NovaAlertDialog(
        onDismissRequest = { close() }, title = { Text(title) },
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
            rate?.let(save)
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
            route.etaMs()?.let {
                val eta = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(it))
                add("ETA $eta")
            }
        }
    }
    Text(details.joinToString(" · "), color = color, fontSize = 19.sp, maxLines = 1,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    if (showRoad) route.currentRoad?.let {
        Text(it, color = color, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}
