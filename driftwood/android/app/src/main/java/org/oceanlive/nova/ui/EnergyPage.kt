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
import androidx.compose.material3.Text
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
    page: String, select: (String) -> Unit, openDetail: (String) -> Unit, units: Units,
    live: EnergyData, draw: List<Pair<Double, Double>>, reading: EnergyReading?, forecast: Forecast?,
    phoneRoute: CoastRoute?, nativeArrival: Double?, stops: Boolean, trips: List<Trip>,
    charges: List<ChargeSession>, demo: Boolean, chartHeight: androidx.compose.ui.unit.Dp = 267.dp,
    outlook: OutlookState = OutlookState(), effects: RangeEffects? = null
) {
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
    val active = if (page != "Trips") null else TripLog.live.collectAsState().value?.takeIf { it.trip && it.km.isFinite() && it.km > 0 && reading != null }
    val recorded = remember(charges) { charges.filter { !it.estimated && it.addedKwh.isFinite() && it.addedKwh > 0 } }
    val pages = listOf("Now", "Range", "Battery", "Trips", "Charging", "SolarSky")
    val openTab = LocalOpenTab.current
    val tabs = LocalTabs.current
    val icc = LocalPlatform.current == org.oceanlive.nova.Platform.ICC
    val stock = Stock.on
    val tools = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
    fun note(id: String, text: String? = null) = if (id in live.unconfirmed) "Unconfirmed" else text
    val temperature = live.temperature?.takeIf { it.isFinite() }?.let { c ->
        val band = packBand(c).takeUnless { Catalog.PACK_TEMP in live.unconfirmed }
        val color = when (band) {
            PackBand.Cool -> energyAccent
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
        note(REMAINING, live.capacity?.takeIf { capacity -> capacity >= it }?.let { total -> "Of %.1f kWh".format(total) })) }
    val rangeMetric = Metric(if (live.estimatedRange) "Estimated range" else "Current range",
        range?.let { distance(it) } ?: "—")
    val arrivalMetric = if (arrival != null || route != null) Metric(
        if (route?.stop == true) "Est. at stop" else "Charge at arrival",
        when {
            arrival == null -> "—"
            arrival < 0 -> "Charge needed"
            else -> "%.0f%%".format(arrival)
        }) else null
    val rate = efficiency?.let { Metric("Current efficiency", "%.3f kWh/".format(units.whPer(it)) + units.distance,
        "Last 5 seconds", if (it < 0) green else ink) }
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Energy", fontSize = 42.sp, lineHeight = 50.sp, color = ink, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        EnergyTabs(pages, page, pick = select)
        if (icc && !demo && page != "Charging") EnergyChargeNotice(null, ink)
        key(page) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (page == "Now" || page == "Range") {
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
                        if (route != null || arrivalMetric != null) {
                            if (route != null) CoastRouteLine(route, units, quiet, page == "Range")
                            if (arrival != null && stops) Text("Arrival includes planned charging", color = quiet)
                        }
                    }
                }
                when (page) {
                    "Now" -> {
                        LivePowerCard(draw, chartHeight)
                        Metrics(
                            (temperature ?: Metric("Pack temperature", "—")).copy(onClick = { select("Battery") }),
                            remaining?.copy(label = "Energy remaining") ?: Metric("Energy remaining", "—"),
                            (aux ?: Metric("12 V battery", "—")).copy(onClick = { openDetail("12v") }),
                            cards = true
                        )
                        if (range == null && live.soc == null && !live.battery && draw.none { it.second.isFinite() })
                            EnergyLink("Car data settings", ink, carDataLink())
                    }
                    "Range" -> {
                        if (REMAINING in live.unconfirmed && (forecast?.km != null || speeds.any { it.km != null }))
                            Text("Driving estimates use an unconfirmed reading for energy left.", color = quiet)
                        val chart = outlook.chart
                        if (chart != null) OutlookCard(chart, units)
                        else {
                            Text(outlook.reason, color = quiet, fontSize = NovaType.Secondary)
                            if (points.size > 1) Column(panel) {
                                Heading("Battery this drive")
                                Trace(points.map { it.km to it.percent }, mint, units, suffix = "%")
                            }
                        }
                        val factors = chart?.effects ?: effects
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            if (maxWidth >= 860.dp && speeds.isNotEmpty() && factors != null) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                    Box(Modifier.weight(1f)) { SpeedCard(speeds, units) }
                                    Box(Modifier.weight(1f)) { EffectsCard(factors, units) }
                                }
                            } else Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                SpeedCard(speeds, units)
                                if (factors != null) EffectsCard(factors, units)
                            }
                        }
                        if (!demo && (route != null || icc)) ParallelRouteSwitch()
                        Column(panel) {
                            var details by remember { mutableStateOf(false) }
                            Text((if (details) "−  " else "+  ") + "How this estimate works", color = ink,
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
                    "Battery" -> {
                        if (remaining != null || temperature != null || aux != null || live.soc != null) Column(panel) {
                            Metrics(remaining, temperature, aux)
                            Level(live.soc)
                        }
                        if (live.capacity != null || live.volts != null || live.amps != null) Column(panel) {
                            Heading("High-voltage battery")
                            Metrics(live.capacity?.let { Metric("Pack capacity", "%.1f kWh".format(it)) },
                                live.volts?.let { Metric("Voltage", "%.1f V".format(it), note(Catalog.PACK_V)) },
                                live.amps?.let { Metric("Current", "%.1f A".format(it), note(Catalog.PACK_A)) })
                        }
                        if (live.minimum != null || live.maximum != null) Column(panel) {
                            Heading("Cell balance")
                            Metrics(live.spread?.let { Metric("Voltage spread", "%.0f mV".format(it)) },
                                live.minimum?.let { Metric("Lowest cell", "%.3f V".format(it)) },
                                live.maximum?.let { Metric("Highest cell", "%.3f V".format(it)) })
                        }
                        if (live.cold != null || live.hot != null || live.coolant != null) Column(panel) {
                            Heading("Thermal management")
                            Metrics(live.cold?.let { Metric("Coldest", energyTemperature(it, units)) },
                                temperature, live.hot?.let { Metric("Warmest", energyTemperature(it, units)) })
                            live.coolant?.let { EnergyFact("Coolant inlet", energyTemperature(it, units)) }
                        }
                        if (live.auxSoc != null || (live.health != null && aux == null)) Column(panel) {
                            Heading("12 V battery")
                            Metrics(live.auxSoc?.let { Metric("Charge", "%.0f%%".format(it)) },
                                live.health?.let { Metric("Health", it.name, tint = status) })
                        }
                        reading?.let { current -> current.parkedKwh?.let {
                            Column(panel) {
                                Heading("While parked")
                                Metrics(Metric("Energy used", "%.3f kWh".format(it)), Metric("Observed time", "${current.parkedMinutes} min"))
                            }
                        } }
                        if (temperature != null && Catalog.PACK_TEMP !in live.unconfirmed) {
                            val normal = if (units == Units.MI) "59–95 °F" else "15–35 °C"
                            Text("Average pack temperature · Normal $normal is a general guide. Follow vehicle warnings.", color = quiet)
                        }
                    }
                    "SolarSky" -> SolarSkyPage(trips, units, panel, ink, quiet, icc && !demo)
                    "Trips" -> {
                        EnergyTrips(trips, units, panel, ink, active, charges.maxOfOrNull { it.end }, reading?.consumption.orEmpty())
                        if (icc && !demo) VehicleOdometer(panel, units)
                    }
                    "Charging" -> {
                        var busy by remember { mutableStateOf(false) }
                        val edit = if (icc && !demo) energyLimit.state.collectAsState().value else ChargeLimitEdit.State()
                        val reads = if (icc && !demo) rememberChargingReads(busy, edit.revision) else null
                        // Hold a verified choice until the refresh after a write arrives.
                        val target = edit.desired ?: edit.verified?.takeIf { reads?.revision != edit.revision }
                            ?: reads?.tire?.limit
                        if (reads != null) EnergyChargeNotice(reads, ink)
                        if (live.charging || live.soc != null || range != null) Column(panel) {
                            live.plugged?.let { Heading(if (it) "Plugged in" else "Unplugged") }
                            val level = live.soc
                            val limit = target?.toDouble() ?: live.limit
                            Metrics(level?.let { Metric("Current charge", "%.0f%%".format(it), remaining?.value?.takeUnless { REMAINING in live.unconfirmed }) }, rangeMetric,
                                if (level != null && level > 0 && limit != null && range != null && limit > level)
                                    Metric("Range at %.0f%%".format(limit), distance(range * limit / level), "Estimated") else null)
                            Level(level, limit)
                            limit?.let { EnergyFact("Target", "%.0f%%".format(it)) }
                            Metrics(live.chargingKw?.let { Metric("Charging power", "%.1f kW".format(it)) },
                                live.minutes?.let { Metric("Time to limit", "%.0f min".format(it), "Unconfirmed") },
                                live.added?.let { Metric("Energy added", "%.1f kWh".format(it), live.addedKm?.let { km -> distance(km) + " added (unconfirmed)" }) })
                            if (live.added == null) live.addedKm?.let { EnergyFact("Range added (unconfirmed)", distance(it)) }
                        }
                        if (reads != null) {
                            EnergyControls(panel, reads, target, busy) { busy = it }
                            edit.error?.let { SettingStatus(it, size = NovaType.Label) }
                        }
                        if (icc) EnergyLink("Charge scheduling", ink) {
                            if (stock) openDetail("cheap") else {
                                SettingsFocus.request("Charging")
                                openTab(Tab.SETTINGS)
                            }
                        }
                        if (recorded.isNotEmpty()) ChargeHistoryCards(recorded)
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

@Composable private fun EnergyLink(label: String, ink: Color, open: () -> Unit) {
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
    if (!limit && !rate && !startStop) return
    Column(panel) {
        Heading("Settings")
        if (startStop) ChargeStartStopControl(reads.startStop, onBusy = onBusy, showState = true)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val field: @Composable (Boolean, Modifier) -> Unit = { isRate, modifier ->
                Column(modifier, horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                    Heading(if (isRate) "AC current" else "Charge limit")
                    if (isRate) ChargeRateRow(reads.tire, stepper = true)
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
                if (limit) field(false, Modifier.weight(1f))
                if (rate) field(true, Modifier.weight(1f))
            } else Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                if (limit) field(false, Modifier.fillMaxWidth())
                if (rate) field(true, Modifier.fillMaxWidth())
            }
        }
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

@Composable private fun EnergyTrips(trips: List<Trip>, units: Units, panel: Modifier, ink: Color, active: LiveRecording?, lastCharge: Long?, consumption: List<Pair<Double, Double>>) {
    val price by TripLog.pricePerKwh.collectAsState()
    val prefs = LocalContext.current.getSharedPreferences("energyTrips", 0)
    val periods = listOfNotNull(active?.let { "This drive" }, lastCharge?.let { "Since charge" },
        "7 days", "30 days", "365 days", "All recorded", "Trip A", "Trip B")
    var choice by remember { mutableStateOf(if (active != null) "This drive" else "7 days") }
    val period = choice.takeIf { it in periods } ?: "7 days"
    var reset by remember(period) { mutableLongStateOf(prefs.getLong(period, 0)) }
    val custom = period == "Trip A" || period == "Trip B"
    val selected = remember(trips, period, reset, lastCharge) {
        val days = period.substringBefore(' ').toIntOrNull()
        val start = when {
            days != null -> System.currentTimeMillis() - days * 86400000L
            custom -> reset
            period == "Since charge" -> lastCharge ?: 0L
            else -> 0L
        }
        trips.filter { it.start >= start && it.distanceKm.isFinite() && it.distanceKm > 0 }
    }
    var editing by remember { mutableStateOf(false) }
    var confirming by remember(period) { mutableStateOf(false) }
    EnergyTabs(periods, period) { choice = it }
    val current = active?.takeIf { period == "This drive" }
    val km = current?.km ?: selected.sumOf { it.distanceKm }
    val net = if (current != null) current.kwh.takeIf { it.isFinite() && it != 0.0 }
        else if (selected.isNotEmpty() && selected.all { it.hasPower && it.netKwh.isFinite() }) selected.sumOf { it.netKwh } else null
    Column(panel) {
        if (km <= 0) Text("No completed trips in this period", color = ink, fontSize = 20.sp)
        else {
            val duration = current?.let { System.currentTimeMillis() - it.since } ?: selected.sumOf { it.durationMs }
            Metrics(net?.let { Metric("Average efficiency", "%.3f kWh/".format(units.whPer(it / km)) + units.distance) },
                Metric("Distance", "%.1f ".format(units.distance(km)) + units.distance,
                    duration.takeIf { it >= 60000 }?.let { "${it/60000} min" }),
                net?.let { Metric("Net energy", "%.2f kWh".format(it)) })
            if (current != null && consumption.size >= 2) {
                Spacer(Modifier.height(16.dp))
                Heading("Efficiency · kWh/" + units.distance)
                Trace(consumption.map { it.first to units.whPer(it.second) }, energyAccent,
                    units, signed = true)
            }
            if (current == null) {
                val daily = remember(selected, units) { dailyTotals(selected.map { it.start to units.distance(it.distanceKm) }) }
                Spacer(Modifier.height(20.dp))
                Heading("Distance by driving day")
                DailyChart(daily, units.distance, energyAccent)
            }
        }
        if (custom) EnergyLink("Reset $period", ink) { confirming = true }
    }
    if (current == null && selected.isNotEmpty()) {
        if (net != null) Column(panel) {
            Heading("Where energy went")
            val used = selected.sumOf { it.usedKwh }
            val regen = selected.sumOf { it.regenKwh }
            val total = used + regen
            if (total > 0) Row(Modifier.fillMaxWidth().height(17.dp)) {
                if (used > 0) Box(Modifier.weight((used/total).toFloat()).fillMaxHeight().background(energyAccent))
                if (regen > 0) Box(Modifier.weight((regen/total).toFloat()).fillMaxHeight().background(mint))
            }
            Spacer(Modifier.height(16.dp))
            Metrics(Metric("Drawn", "%.2f kWh".format(used)), Metric("Recovered", "%.2f kWh".format(regen), tint = mint),
                Metric("Net used", "%.2f kWh".format(net)))
        }
        Column(panel) {
            Heading("Driving insights")
            val hours = selected.sumOf { it.durationMs } / 3600000.0
            EnergyFact("Drives", selected.size.toString())
            EnergyFact("Average distance", "%.1f ".format(units.distance(km / selected.size)) + units.distance)
            if (hours > 0) EnergyFact("Average speed", "%.1f ".format(units.speed(km / hours)) + units.speed)
        }
    }
    if (net == null || net >= 0) Column(panel) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Heading("Driving costs")
            ElectricityRateButton(price, ink) { editing = true }
        }
        if (price != null && net != null) EnergyFact("Estimated cost", TripText.money(net * price!!))
    }
    if (confirming) NovaAlertDialog(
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
    NovaAlertDialog(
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
            route.etaMs()?.let {
                val eta = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(it))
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
