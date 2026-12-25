package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.CarSource
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.icc.OffPeakRunner
import kotlin.math.roundToInt

/**
 * The Stock look's plain pages of Battery and Car: a few big plain things, all read from the car, "–" while it hasn't
 * said, and under them what Driftwood adds, one tap away (ui/StockMore.kt has the table).
 */

/** Two abreast where there is room, else one under the other: the options that stand on a page itself. A last one alone has the row. */
@Composable
internal fun StockGrid(options: List<@Composable () -> Unit>, modifier: Modifier = Modifier) = BoxWithConstraints(modifier.fillMaxWidth()) {
    val two = maxWidth >= 800.dp
    Column { StockRows(options, two) }
}

/** The rows of [StockGrid] one by one, for a page that shares out the room left between them ([StockSpread]); [flat]: a last one on its own has its key beside its words. */
@Composable
internal fun StockRows(options: List<@Composable () -> Unit>, two: Boolean, flat: Boolean = false) {
    for (row in options.chunked(if (two) 2 else 1)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(30.dp)) {
        CompositionLocalProvider(LocalStockFlat provides (flat && two && row.size == 1)) { for (o in row) Box(Modifier.weight(1f)) { o() } }
    }
}

/**
 * A page's column down to the foot of its card: [top] and then the options in rows, the room left shared out between
 * them. Longer than the card, it scrolls; with more than three rows two abreast they stand closer together first.
 */
@Composable
internal fun StockSpread(modifier: Modifier, options: List<@Composable () -> Unit>, top: @Composable (wide: Boolean) -> Unit) = BoxWithConstraints(modifier) {
    val wide = maxWidth >= 800.dp
    val least = maxHeight
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = least).padding(start = if (wide) 50.dp else 20.dp, end = if (wide) 50.dp else 20.dp, top = if (wide) 40.dp else 16.dp),
        verticalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.fillMaxWidth()) { top(wide) }
        val many = wide && options.size > 6
        CompositionLocalProvider(LocalStockAir provides if (many) 26.dp else StockAir) { StockRows(options, wide, flat = many) }
    }
}

/**
 * A page with nothing to show yet: a picture, one plain sentence, what helps, and the button that does it. What works
 * already, or what will stand here, comes under it: a page is never left empty.
 */
@Composable
internal fun StockBlank(pic: StockPic, says: String, line: String? = null, modifier: Modifier = Modifier, button: String? = null, onClick: () -> Unit = {}) {
    Column(modifier.fillMaxWidth().padding(horizontal = 30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // a menu's picture, half as big again; its own air is cut off above and below
        Box(Modifier.size(165.dp, 110.dp), contentAlignment = Alignment.Center) { StockPicture(pic, 165.dp, 210.dp, Modifier.requiredSize(165.dp, 210.dp)) }
        StockHeading(says, Modifier.padding(top = 14.dp), align = TextAlign.Center)
        if (line != null) StockLine(line, Modifier.padding(top = 10.dp).widthIn(max = 760.dp), align = TextAlign.Center)
        if (button != null) StockButton(button, Modifier.padding(top = 24.dp), onClick = onClick)
    }
}

/** [StockBlank], and under it what will stand here once there is something: [rows], each a name and a few words. */
@Composable
internal fun StockToCome(says: String, line: String, rows: List<Pair<String, String>>, pic: StockPic = StockPic.CAR, button: String? = null, onClick: () -> Unit = {}) {
    StockBlank(pic, says, line, Modifier.padding(top = 26.dp, bottom = 30.dp), button, onClick)
    for ((name, what) in rows) StockListRow(name) { StockLine(what, color = if (Stock.colours === Stock.Night) NovaColors.Muted else Stock.colours.quiet) }
}

/** A page's extras as options with an "Open" each ([StockMore]); [line]: a reading in place of an extra's own words. */
@Composable
internal fun stockExtraOptions(extras: List<StockExtra>, onExtra: (StockExtra) -> Unit, line: (StockExtra) -> String? = { null }): List<@Composable () -> Unit> =
    extras.map { e -> { StockOption(e.title, line(e) ?: if (e.page == StockMore.CAMERAS) camerasLine(org.oceanlive.nova.icc.DrivingCameras.on.collectAsState().value) else e.line) { if (e.page == StockMore.CAMERAS) StockCameraKeys() else StockButton(e.button) { onExtra(e) } } } }

/** Opens Settings, "Car data": where a page that has nothing from the car sends its driver. */
@Composable
internal fun carDataLink(): () -> Unit {
    val openTab = LocalOpenTab.current
    return { SettingsFocus.request("Car data"); openTab(Tab.SETTINGS) }
}

/**
 * Battery: percent and range, the charging state and the charge limit (Park only, as in Settings, Charging), then what
 * Driftwood adds: chargers, the trip planner, the 12 V battery, trips and the dashboard. All of it fits the card, so there
 * is no "More" here.
 */
@Composable
internal fun StockChargingPage(modifier: Modifier = Modifier, extras: List<StockExtra> = emptyList(), onExtra: (StockExtra) -> Unit = {}) {
    var busy by remember { mutableStateOf(false) }
    val reads = rememberChargingReads(busy)
    val signals = rememberCarSignals()
    val metric = org.oceanlive.nova.cluster.ClusterConfig.settings.collectAsState().value.units == org.oceanlive.nova.cluster.Units.KM
    val c = Stock.colours
    val soc = signals[CarKeys.SOC]
    val kind = BatteryCharging.kind(reads.bridge, reads.startStop?.state)
    val controls = BatteryCharging.controls(reads.bridge, kind)
    val now = rememberChargeNow(signals, rememberLiveCar(), reads)
    val cheap = rememberCheapHours(reads.startStop?.state ?: LocalChargingPreview.current)
    val words = cheap.over(now.headline, now.doing)
    val v12 by org.oceanlive.nova.car.Battery12VGuard.state.collectAsState()
    val trips by org.oceanlive.nova.car.TripLog.trips.collectAsState()
    val icc = LocalPlatform.current == org.oceanlive.nova.Platform.ICC
    val openTab = LocalOpenTab.current
    val own = buildList<@Composable () -> Unit> {
        if (controls.limit) add { StockChargeLimit(reads, page = false) { busy = it } }
        else if (icc) add { StockOption("Charge limit and rate", "In Park only") { StockButton("Open") { SettingsFocus.request("Charging"); openTab(Tab.SETTINGS) } } }
        if (OffPeakRunner.here && icc) add { StockOption(StockMore.OFF_PEAK.title, cheap.under(words)) { StockButton(if (cheap.s.want.on) "Change" else StockMore.OFF_PEAK.button) { onExtra(StockMore.OFF_PEAK) } } }
        // a charge that runs or went wrong stands large above, with its key beside it
        if (controls.startStop && now.matters != true) add {
            // its state stands at the top already
            StockOption("Charging", if (soc == null) words else if (cheap.waiting) "Start it now, without waiting" else BatteryCharging.byHand(reads.startStop?.button)) { ChargeStartStopControl(reads.startStop, onBusy = { busy = it }, showState = false) }
        }
    }
    val rest = stockExtraOptions(extras, onExtra) { e ->
        when (e) {
            StockMore.V12 -> stockV12(v12)
            StockMore.TRIPS -> trips.firstOrNull()?.let { "Last: ${TripText.distance(it.distanceKm, if (metric) org.oceanlive.nova.cluster.Units.KM else org.oceanlive.nova.cluster.Units.MI)} ${if (metric) "km" else "mi"}, ${TripText.dayTime(it.start)}" }
            else -> null
        }
    }
    // four rows of options under it: a little less air
    val air = if (own.size + rest.size > 6) 30.dp else 48.dp
    StockSpread(modifier, own + rest) { wide ->
        if (soc == null) StockBlank(StockPic.CAR, "No battery reading yet", "It comes from the car, or from an adapter in its diagnostics socket",
            Modifier.padding(top = 10.dp, bottom = 54.dp), "Choose where from", carDataLink())
        else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(30.dp)) {
                Text(BatteryCharging.socText(soc), color = c.ink, fontFamily = Display, fontWeight = FontWeight.Normal, fontSize = stockHeading(StockType.Temp), maxLines = 1)
                Text(BatteryCharging.rangeText(signals[CarKeys.RANGE_KM], metric), color = c.ink, fontFamily = Display, fontWeight = FontWeight.Normal,
                    fontSize = stockHeading(StockType.Page), maxLines = 1, modifier = Modifier.padding(bottom = 14.dp).weight(1f))
                // without the bridge the car's own signals still say whether it charges; not known: no word at all
                (if (now.matters != true) words else reads.startStop?.state?.powerKw?.takeIf { now.charging }?.let { BatteryCharging.powerText(it).removePrefix("+") })
                    ?.let { StockLine(it, Modifier.padding(bottom = 20.dp)) }
            }
            Box(Modifier.padding(top = 16.dp, bottom = if (now.matters == true) 28.dp else air).fillMaxWidth().height(16.dp).background(c.track, RoundedCornerShape(8.dp))) {
                Box(Modifier.fillMaxWidth((soc / 100).toFloat().coerceIn(0f, 1f)).height(16.dp)
                    .background(if (signals[CarKeys.CHARGING] == 1.0 || now.charging == true) NovaColors.Good else c.on, RoundedCornerShape(8.dp)))
            }
            if (now.matters == true) {
                val says: @Composable (Modifier) -> Unit = { m ->
                    Column(m.padding(start = 10.dp)) {
                        StockHeading(now.headline.orEmpty(), color = if (now.charging) c.ink else NovaColors.Bad)
                        chargeSoFar(now)?.let { StockLine(it, Modifier.padding(top = 8.dp)) }
                        chargeGuess(now)?.let { StockLine(it, Modifier.padding(top = 4.dp), c.quiet, small = true) }
                    }
                }
                val key: @Composable () -> Unit = { if (controls.startStop) ChargeStartStopControl(reads.startStop, onBusy = { busy = it }, showState = false) }
                if (wide) Row(Modifier.fillMaxWidth().padding(bottom = air), horizontalArrangement = Arrangement.spacedBy(30.dp)) {
                    says(Modifier.weight(1f))
                    Column(Modifier.widthIn(max = 380.dp), horizontalAlignment = Alignment.End) { key() }
                } else Column(Modifier.fillMaxWidth().padding(bottom = 30.dp)) { says(Modifier); key() }
            }
        }
    }
}

/** The charge limit as one option (icc/ChargeTire.kt): in Park only, each press checked with the car. */
@Composable
internal fun StockChargeLimit(reads: ChargingReads, page: Boolean, onBusy: (Boolean) -> Unit) {
    val name = org.oceanlive.nova.icc.ChargeTire.Target.LIMIT.label
    Column(Modifier.padding(bottom = if (page) 64.dp else LocalStockAir.current)) {
        StockHeading(name, Modifier.padding(start = 10.dp), page = page)
        StockLine("Charging stops here. In Park only", Modifier.padding(start = 10.dp, top = if (page) 12.dp else 8.dp))
        // its own name isn't said again over its control (StockSetting)
        CompositionLocalProvider(LocalStockGroup provides name) { ChargeLimitRow(reads.tire, onBusy) }
    }
}

/**
 * Car: the car from above with what is open and its tires on it, and beside it the locks, doors, windows and tires as the
 * car says them; then what Driftwood adds (its health, its data, the cameras, the road view), so there is no "More" here.
 */
@Composable
internal fun StockCarPage(modifier: Modifier = Modifier, extras: List<StockExtra> = emptyList(), onExtra: (StockExtra) -> Unit = {}) {
    val s by Hub.state.collectAsState()
    val sig = rememberCarSignals()
    val live = rememberLiveCar()
    WatchOpen()
    val shown = rememberOpen()
    val all = StockCarFacts.of(sig, shown)
    val cameras = camerasOffered(extras.any { it.page == StockMore.CAMERAS })
    val openTab = LocalOpenTab.current
    val link = carDataLink()
    val health by org.oceanlive.nova.car.HealthWatch.engine.last.collectAsState()
    val options = stockExtraOptions(extras.filter { it.page != StockMore.CAMERAS || cameras }, onExtra) { e ->
        (healthPreview ?: health)?.result?.takeIf { e.page == StockMore.HEALTH && it.found.size + it.unclear.size > 0 }?.let { HealthText.summary(it) }
    } + listOfNotNull<@Composable () -> Unit>(
        if (LocalPlatform.current != org.oceanlive.nova.Platform.ICC) null
        else { { StockOption("Tire pressures", "Use this after filling your tires. In Park only") { StockButton("Reset") { SettingsFocus.request("Tires"); openTab(Tab.SETTINGS) } } } },
        { StockOption("Car data comes from", StockCarSource.line(rememberCarSources(), CarSource.current.collectAsState().value)) { StockButton("Choose", onClick = link) } })
    StockSpread(modifier, options) { wide ->
        // where there is little room, only what the car has said, so that the options come into view
        val facts = if (wide) all else all.filter { it.second != NOT_SAID }
        Row(Modifier.fillMaxWidth().padding(bottom = 30.dp), verticalAlignment = Alignment.CenterVertically) {
            if (wide) TiresRound(sig, shown, if (shown != null && options.size > 4) 360.dp else 470.dp, Modifier.weight(1f))
            Column(Modifier.weight(1f).padding(start = if (wide) 30.dp else 0.dp)) {
                if (all.all { it.second == NOT_SAID }) StockHeading("The car hasn't said anything yet", Modifier.padding(bottom = 30.dp))
                if (wide) for ((name, value) in facts) StockFact(name, value)
                else for ((name, value) in facts) StockListRow(name) { StockLine(value) }
            }
        }
    }
}

private const val NOT_SAID = "–"

/** The car from above, and each tire's pressure beside it where the car gives one (the Ocean itself only warns). [high]: lower where the page has more on it. */
@Composable
private fun TiresRound(sig: Map<String, Double>, shown: OpenShown?, high: Dp, modifier: Modifier) {
    val at = listOf(CarKeys.TIRE_FL, CarKeys.TIRE_FR, CarKeys.TIRE_RL, CarKeys.TIRE_RR).map { sig[it] }
    val k = high / 470.dp
    Box(modifier.height(high), contentAlignment = Alignment.Center) {
        OpenCar(shown, 210.dp * k, high)
        for ((i, kPa) in at.withIndex()) if (kPa != null) Text("${(kPa * 0.145038).roundToInt()} psi", color = Stock.colours.ink, fontFamily = Body, fontSize = StockType.Title,
            maxLines = 1, softWrap = false, modifier = Modifier.offset(x = if (i % 2 == 0) (-165).dp else 165.dp, y = (if (i < 2) (-140).dp else 130.dp) * k))
    }
}

/** Pure: Car's few lines (StockLookTest). */
internal object StockCarFacts {
    /** [shown]: what is open and which tire is meant (ui/OpenCar.kt). */
    fun of(sig: Map<String, Double>, shown: OpenShown): List<Pair<String, String>> =
        listOf("Locks" to locks(sig), org.oceanlive.nova.OwnerPreview.guess("Doors and windows", org.oceanlive.nova.icc.OpenParts.CONFIRMED) to shown.words,
            org.oceanlive.nova.OwnerPreview.guess("Tires", shown.wheelSettled) to shown.tires)

    private fun locks(sig: Map<String, Double>) = when (sig[CarKeys.LOCKED]) { 1.0 -> "Locked"; 0.0 -> "Unlocked"; else -> "–" }
}
