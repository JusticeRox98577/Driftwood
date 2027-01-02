package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oceanlive.nova.car.ChargeSession
import org.oceanlive.nova.car.LiveRecording
import org.oceanlive.nova.car.Trip
import org.oceanlive.nova.car.TripLog
import org.oceanlive.nova.cluster.ClusterConfig
import org.oceanlive.nova.cluster.Units
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

/** Trips and charging history as a whole screen (scrolls by itself). */
@Composable
fun TripsScreen(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp)) {
        TripsPanel()
    }
}

/**
 * Trips and charging history (car/TripLog.kt): a Trips / Charging switch, the totals of this week and this month, the trip that used
 * most and why, and the list, newest first.
 * Tapping a row opens its details; a charging session shows its power curve. Doesn't scroll by itself (put it in a
 * scrolling column, or use [TripsScreen]); shows [PAGE] rows at a time so the slow ICC lays out little. [charges]: it opens
 * on Charging.
 */
@Composable
fun TripsPanel(modifier: Modifier = Modifier, charges: Boolean = false) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { ClusterConfig.load(context) } }
    val units = ClusterConfig.settings.collectAsState().value.units
    val trips by TripLog.trips.collectAsState()
    var charging by rememberKept(Tab.BATTERY, "TripsScreen.charging") { charges }
    val charges by TripLog.charges.collectAsState()
    val price by TripLog.pricePerKwh.collectAsState()
    var shown by rememberKept(Tab.BATTERY, "TripsScreen.shown", charging) { PAGE }
    // with a few of them the newest is open: its details are what there is to see (Stock; the other looks stay closed)
    var open by rememberSaveable(charging) { mutableLongStateOf(if (!Stock.on) -1L else if (charging) charges.takeIf { it.size < 4 }?.firstOrNull()?.start ?: -1L
        else trips.takeIf { it.size < 4 }?.firstOrNull()?.start ?: -1L) }
    val fixed = LocalNow.current?.time
    val weekStart = remember { TripText.weekStart(fixed ?: System.currentTimeMillis()) }
    val monthStart = remember { TripText.monthStart(fixed ?: System.currentTimeMillis()) }

    Column(modifier.fillMaxWidth()) {
        if (Stock.on) StockSegments(listOf("Trips", "Charging"), if (charging) 1 else 0) { charging = it == 1 }
        else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Toggle("Trips", !charging) { charging = false }
            Toggle("Charging", charging) { charging = true }
        }
        // the live recording updates every 2 s while driving or charging: read only in its own small scope
        LiveSlot(units)

        if (!charging) {
            Driven("This week", remember(trips, weekStart) { trips.filter { it.start >= weekStart } }, units)
            val month = remember(trips, monthStart) { trips.filter { it.start >= monthStart } }
            if (trips.isNotEmpty()) Driven("This month", month, units)
            remember(month) { TripText.hungriest(month) }?.let { Hungriest(it, units) }
            if (trips.isNotEmpty() && LocalPlatform.current == org.oceanlive.nova.Platform.ICC && org.oceanlive.nova.OwnerPreview.tellsGuess(org.oceanlive.nova.icc.BackgroundCar.CONFIRMED)) {
                if (Stock.on) StockLine(ENERGY_GUESS, Modifier.padding(start = 10.dp, top = 16.dp), Stock.colours.quiet, small = true)
                else Text(ENERGY_GUESS, color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 12.dp))
            }
            SectionTitle("Trips")
            if (trips.isEmpty()) {
                if (Stock.on) StockToCome("No trips yet", "Driftwood writes them down by itself while you drive", STOCK_TRIP)
                else Empty("Trips appear here once you've driven. Driftwood records them by itself.")
            }
            for (t in trips.take(shown)) TripRow(t, units, open == t.start) { open = if (open == t.start) -1L else t.start }
            if (trips.size > shown) MoreButton { shown += PAGE }
        } else {
            Charged("This week", remember(charges, weekStart) { charges.filter { it.start >= weekStart } }, price)
            if (charges.isNotEmpty()) Charged("This month", remember(charges, monthStart) { charges.filter { it.start >= monthStart } }, price)
            rememberChargeCounts()?.let {
                if (Stock.on) StockLine(it, Modifier.padding(start = 10.dp, top = 16.dp))
                else Text(it, color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 12.dp))
            }
            PriceRow(price)
            SectionTitle("Charging sessions")
            if (charges.isEmpty()) {
                if (Stock.on) StockToCome("No charges yet", "They appear here after the car has charged", STOCK_CHARGE)
                else Empty("Charging sessions appear here after the car has charged.")
            }
            for (c in charges.take(shown)) ChargeRow(c, price, open == c.start) { open = if (open == c.start) -1L else c.start }
            if (charges.size > shown) MoreButton { shown += PAGE }
        }
    }
}

/** The totals of [trips]. */
@Composable
private fun Driven(title: String, trips: List<Trip>, units: Units) {
    val totals = remember(trips) { Triple(trips.sumOf { it.distanceKm }, trips.filter { it.hasPower }.takeIf { it.isNotEmpty() || trips.isEmpty() }?.sumOf { it.netKwh }, TripText.avgWhPerKm(trips)) }
    SectionTitle(title)
    GlassCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Big(units.distance, TripText.distance(totals.first, units))
            Big("kWh used", TripText.kwh(totals.second, 1))
            Big(TripText.effUnit(units), TripText.efficiency(totals.third, units))
        }
    }
}

/** The totals of [charges]. */
@Composable
private fun Charged(title: String, charges: List<ChargeSession>, price: Double?) {
    val added = remember(charges) { charges.sumOf { it.addedKwh } }
    val cost = remember(charges, price) { charges.sumOf { TripText.cost(it, price) ?: 0.0 }.takeIf { price != null || charges.any { it.cost != null } } }
    SectionTitle(title)
    GlassCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Big("Sessions", "${charges.size}")
            Big("kWh added", "%.1f".format(added))
            Big("Cost", energyMoney.money(cost))
        }
    }
}

/** The trip that used most for its distance, with what most often makes the difference: how fast it was, and how cold. */
@Composable
private fun Hungriest(t: Trip, units: Units) {
    var open by rememberSaveable(t.start) { mutableStateOf(false) }
    SectionTitle("Used most this month")
    TripRow(t, units, open, TripText.why(t, units)) { open = !open }
}

private const val PAGE = 20

/** What a trip and a charge will show, for the page without one (the facts of TripRow and ChargeRow). */
private val STOCK_TRIP = listOf("Distance and time" to "How far, how long, and how fast on average", "Battery" to "Its percent at the start and at the end",
    "Energy" to "What driving used, and what braking gave back", "Economy" to "How far one kWh took you", "Outside" to "The temperature on the way")
private val STOCK_CHARGE = listOf("Energy" to "The kWh that went in", "Power" to "Its curve over the whole charge, and the peak", "Battery" to "Its percent at the start and at the end",
    "Time" to "When, and how long", "Cost" to "From the price for one kWh above")

/** While nobody has compared the car's own readings with its trip page (icc/BackgroundCar.kt). */
private const val ENERGY_GUESS = "Without an adapter the energy is the car's own figure, unconfirmed"

/** For the pictures: how often the car charged slow and fast. */
internal var chargeCountsPreview: Pair<Int, Int>? = null

/** "Charged 412 times slow, 87 times fast" by the car's own counters, read once when the page opens; null while they aren't known. */
@Composable
private fun rememberChargeCounts(): String? {
    val counts by androidx.compose.runtime.produceState(chargeCountsPreview) {
        if (value == null && !org.oceanlive.nova.Demo.on.value) value = withContext(Dispatchers.IO) { runCatching { org.oceanlive.nova.icc.ChargeCodes.counts() }.getOrNull() }
    }
    return counts?.let { ChargeWords.counts(it.first, it.second) }?.let { org.oceanlive.nova.OwnerPreview.guess(it, org.oceanlive.nova.icc.ChargeCodes.CONFIRMED) }
}

@Composable
private fun LiveSlot(units: Units) {
    val live by TripLog.live.collectAsState()
    live?.let { LiveCard(it, units) }
}

@Composable
private fun Toggle(text: String, on: Boolean, danger: Boolean = false, onClick: () -> Unit) {
    // [danger]: "on" is an armed delete, in the warning colour rather than the cyan of a choice that's on
    val fill = if (!on) NovaColors.Glass else if (danger) NovaColors.Bad.copy(alpha = .28f) else NovaColors.CyanSoft
    Row(Modifier.press(onClick = onClick).glass(PillShape, fill)
        .padding(horizontal = 26.dp, vertical = 14.dp)) {
        Text(text, color = if (on) NovaColors.Ink else NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Lead, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun Big(label: String, value: String) = Column {
    Text(label, color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
    Text(value, color = NovaColors.Ink, fontFamily = Body, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun Empty(text: String) = Text(text, color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary, modifier = Modifier.padding(vertical = 8.dp))

@Composable
private fun MoreButton(onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.Center) {
        if (Stock.on) StockButton("Show more", filled = false, onClick = onClick) else Toggle("Show more", false, onClick = onClick)
    }
}

@Composable
private fun LiveCard(l: LiveRecording, units: Units) {
    SectionTitle(if (l.trip) "Driving now" else "Charging now")
    GlassCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Big("Since", TripText.time(l.since))
            // the same energy as Battery says, by the charger's count where the car gives one
            if (l.trip) Big(units.distance, TripText.distance(l.km, units)) else Big(if (l.takenKwh != null) "kWh so far" else "kWh added", "%.1f".format(l.takenKwh ?: l.kwh))
            Big("kW", l.kw?.let { "%.1f".format(if (l.trip) -it else it) } ?: "–")
            Big("Battery", l.soc?.let { "${it.roundToInt()} %" } ?: "–")
        }
    }
}

@Composable
private fun TripRow(t: Trip, units: Units, expanded: Boolean, under: String? = null, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp).press(onClick = onClick).glass(rounded(22.dp), CardFill).padding(horizontal = 20.dp, vertical = 14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(TripText.dayTime(t.start), color = NovaColors.Ink, fontFamily = Body, fontSize = NovaType.Lead, fontWeight = FontWeight.Medium)
                Text(under ?: TripText.duration(t.durationMs), color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${TripText.distance(t.distanceKm, units)} ${units.distance}", color = NovaColors.Ink, fontFamily = Body, fontSize = NovaType.Lead, fontWeight = FontWeight.SemiBold)
                Text("${TripText.efficiency(t.whPerKm, units)} ${TripText.effUnit(units)}", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
            }
        }
        if (expanded) {
            Spacer(Modifier.height(6.dp))
            Fact("Time", "${TripText.time(t.start)} – ${TripText.time(t.end)}")
            Fact("Energy used", TripText.kwh(t.usedKwh.takeIf { t.hasPower }, 2, " kWh"))
            Fact("Regenerated", TripText.kwh(t.regenKwh.takeIf { t.hasPower }, 2, " kWh"))
            Fact("Net", TripText.kwh(t.netKwh.takeIf { t.hasPower }, 2, " kWh"))
            t.whPerKm?.let { Fact("Efficiency", TripText.efficiencyBoth(it, units)) }
            Fact("Battery", TripText.socs(t.socStart, t.socEnd))
            t.avgKmh?.let { Fact("Average speed", "${units.speed(it).roundToInt()} ${units.speed}") }
            t.outsideC?.let { Fact("Outside", TripText.temp(it, Units.fahrenheit(units))) }
            Fact("Measured by", if (t.fromOdometer) "odometer" else "speed")
        }
    }
}

@Composable
private fun ChargeRow(c: ChargeSession, price: Double?, expanded: Boolean, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp).press(onClick = onClick).glass(rounded(22.dp), CardFill).padding(horizontal = 20.dp, vertical = 14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(TripText.dayTime(c.start), color = NovaColors.Ink, fontFamily = Body, fontSize = NovaType.Lead, fontWeight = FontWeight.Medium)
                Text(listOfNotNull(TripText.charger(c), TripText.duration(c.durationMs), TripText.socs(c.socStart, c.socEnd)).joinToString(" · "),
                    color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${if (c.estimated) "≈" else "+"}%.1f kWh".format(c.addedKwh), color = NovaColors.Ink, fontFamily = Body, fontSize = NovaType.Lead, fontWeight = FontWeight.SemiBold)
                if (c.peakKw > 0) Text("peak %.1f kW".format(c.peakKw), color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
            }
        }
        if (expanded) {
            Spacer(Modifier.height(10.dp))
            if (c.curveKw.size >= 2) KwChart(c.curveKw, Modifier.fillMaxWidth().height(160.dp))
            else Empty(if (c.unseen) TripText.UNSEEN else "No power readings for this session.")
            Fact("Time", "${TripText.time(c.start)} – ${TripText.time(c.end)}")
            TripText.charger(c)?.let { Fact("Charger", "$it (from charging power)") }
            // when it really ended isn't known then
            if (!c.unseen) Fact("Average", if (c.durationMs > 0) "%.1f kW".format(c.addedKwh / (c.durationMs / 3_600_000.0)) else "–")
            c.takenKwh?.let { Fact("Taken from the charger", "%.1f kWh".format(it)) }
            TripText.cost(c, price)?.let { Fact(if (c.cost != null) "Cost" else "Cost (current price)", energyMoney.money(it)) }
        }
    }
}

/** The session's kW curve: one stroked path and a baseline, scaled to the peak. */
@Composable
private fun KwChart(points: List<Float>, modifier: Modifier) {
    val line = NovaColors.Cyan
    val grid = NovaColors.haze(0x30)
    val muted = NovaColors.Muted
    val peak = (points.maxOrNull() ?: 0f).coerceAtLeast(1f)
    Column(modifier) {
        Text("%.0f kW".format(peak), color = muted, fontFamily = Body, fontSize = NovaType.Label)
        Canvas(Modifier.fillMaxWidth().weight(1f)) {
            val w = size.width; val h = size.height
            drawLine(grid, Offset(0f, h), Offset(w, h), 1.dp.toPx())
            drawLine(grid, Offset(0f, 0f), Offset(w, 0f), 1.dp.toPx())
            val path = Path()
            val step = w / (points.size - 1)
            points.forEachIndexed { i, p ->
                val x = i * step; val y = h - (p.coerceAtLeast(0f) / peak) * h
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, line, style = Stroke(2.5.dp.toPx()))
        }
    }
}

/** Settings, Trips: the price per kWh (for charging costs) and clearing the history. */
@Composable
fun TripsSettingsPanel() {
    val context = LocalContext.current
    val price by TripLog.pricePerKwh.collectAsState()
    val trips by TripLog.trips.collectAsState()
    val charges by TripLog.charges.collectAsState()
    var sure by remember { mutableStateOf(false) }
    LaunchedEffect(sure) { if (sure) { kotlinx.coroutines.delay(4000); sure = false } }
    if (Stock.on) StockSetting("Trips", "Records your trips and charging by itself", null)
    else Text("Driftwood records trips and charging sessions by itself (Energy → Trips → Trip and charging history).", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
    OnFirst(StockFirst.PRICE) { PriceRow(price) }
    if (remember { org.oceanlive.nova.icc.HistoryProvider.coastPlayHere(context.packageManager) == true }) ShareHistoryRow()
    if (trips.isNotEmpty() || charges.isNotEmpty()) Row(Modifier.padding(top = if (Stock.on) 24.dp else 12.dp).settingsRow("Clear history")) {
        if (Stock.on) StockButton(if (sure) "Tap again to delete all" else "Clear history") { if (sure) { TripLog.clearHistory(context); sure = false } else sure = true }
        else Toggle(if (sure) "Tap again to delete all" else "Clear history", sure, danger = true) {
            if (sure) { TripLog.clearHistory(context); sure = false } else sure = true
        }
    }
}

/** "Share trips, routes, charges and 12V history with CoastPlay/CoastPilot" (icc/HistoryProvider.kt): off until the owner turns it on, here or on the one-time card (TripsSharedHint.kt). */
@Composable
private fun ShareHistoryRow() {
    val context = LocalContext.current
    val settled by org.oceanlive.nova.icc.HistoryProvider.sharing.collectAsState()      // the card may be answered over this page
    var on by remember(settled) { mutableStateOf(org.oceanlive.nova.icc.HistoryProvider.shared(context)) }
    val what = "CoastPlay reads the trips, charges and 12 V readings Driftwood has kept so far and every new one, and CoastPilot " +
        "shows them on phones allowed there. While this is on, new trips are recorded with their route. Turning it off deletes the saved routes at once."
    SettingSwitch("Share trips, routes, charges and 12V history with CoastPlay/CoastPilot", what, on,
        { org.oceanlive.nova.icc.HistoryProvider.setShared(context, it); on = org.oceanlive.nova.icc.HistoryProvider.shared(context) }, Modifier.padding(top = 12.dp),
        line = "Trips with their routes, charges and 12 V readings; off until you switch it on", stockTitle = "Share trips with CoastPlay", size = NovaType.Body, whole = true)
    // who sees what must be readable before it is switched on
    if (Stock.on) StockReadAll("What is shared", what)
}

@Composable
private fun PriceRow(price: Double?) = OneLine("Electricity price", Modifier.padding(top = 12.dp), line = PRICE_LINE) { PriceField(price) }

internal const val PRICE_LINE = "For one kWh"

/** The price of one kWh, typed; empty: not set. */
@Composable
internal fun PriceField(price: Double?) {
    if (rememberPlanHours()) {
        val openTab = LocalOpenTab.current
        val open = { org.oceanlive.nova.voice.VoiceNav.open(Tab.BATTERY, "rates"); openTab(Tab.BATTERY) }
        if (Stock.on) StockButton("Open") { open() } else Toggle("Open", false) { open() }
        return
    }
    // The text is the field's own while it's being edited; the price is saved on Done or when the field loses focus
    // (saving on every key turned "0." into "0" under the cursor). It follows the saved price only while not focused.
    var text by rememberSaveable { mutableStateOf(price?.let { TripText.plain(it) } ?: "") }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(price, focused) { if (!focused) text = price?.let { TripText.plain(it) } ?: "" }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    fun commit() {
        val p = TripText.parsePrice(text)
        if (text.isBlank()) TripLog.setPricePerKwh(null) else if (p != null) TripLog.setPricePerKwh(p)
    }
    OutlinedTextField(
        value = text, singleLine = true, placeholder = { Text("not set") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { commit(); focus.clearFocus() }),
        onValueChange = { text = it },
        modifier = Modifier.width(200.dp)
            .onFocusChanged { f -> if (focused && !f.isFocused) commit(); focused = f.isFocused },
    )
}

/** The words and numbers on the trips screen. Pure, so tested. */
internal object TripText {
    fun distance(km: Double, units: Units): String = units.distance(km).let { if (it < 100) "%.1f".format(it) else "%.0f".format(it) }

    /** Wh/km or, in miles, mi/kWh (what drivers in miles countries usually read). */
    fun effUnit(units: Units) = if (units == Units.MI) "mi/kWh" else "Wh/km"

    fun efficiency(whPerKm: Double?, units: Units): String {
        if (whPerKm == null) return "–"
        if (units == Units.KM) return "${whPerKm.roundToInt()}"
        val whPerMi = units.whPer(whPerKm)
        return if (whPerMi <= 0) "∞" else "%.1f".format(1000 / whPerMi)
    }

    /** Both forms in the details: "3.4 mi/kWh · 295 Wh/mi" or "183 Wh/km". */
    fun efficiencyBoth(whPerKm: Double, units: Units): String =
        if (units == Units.KM) "${whPerKm.roundToInt()} Wh/km" else "${efficiency(whPerKm, units)} mi/kWh · ${units.whPer(whPerKm).roundToInt()} Wh/mi"

    /** Wh/km over several trips: their energy over their distance (not an average of averages). */
    fun avgWhPerKm(trips: List<Trip>): Double? {
        val withPower = trips.filter { it.usedKwh > 0 }
        val km = withPower.sumOf { it.distanceKm }
        return if (km >= 0.5) withPower.sumOf { it.netKwh } * 1000 / km else null
    }

    /** Shorter ones say little: warming the car up alone uses more than the way. */
    private const val COMPARE_KM = 5.0
    private const val COMPARE = 3

    /** The one that used the most for its distance; null with fewer than [COMPARE] to compare. */
    fun hungriest(trips: List<Trip>): Trip? = trips.filter { it.whPerKm != null && it.distanceKm >= COMPARE_KM }.takeIf { it.size >= COMPARE }?.maxByOrNull { it.whPerKm!! }

    /** "67 mph on average, 28 °F outside", as far as it was read; null: neither. */
    fun why(t: Trip, units: Units): String? = listOfNotNull(t.avgKmh?.let { "${units.speed(it).roundToInt()} ${units.speed} on average" },
        t.outsideC?.let { temp(it, Units.fahrenheit(units)) + " outside" }).joinToString(", ").ifEmpty { null }

    fun cost(c: ChargeSession, price: Double?): Double? = c.cost ?: price?.let { it * (c.takenKwh ?: c.addedKwh) }
    /** "DC" or "AC", by the power it reached; null when none was seen. */
    fun charger(c: ChargeSession): String? = if (c.peakKw <= 0) null else if (c.dc) "DC" else "AC"
    /** Under a charge that went on while nobody was in the car. */
    const val UNSEEN = "Part of it went on while the screen was asleep: the energy is worked out from the battery %, and the end is when the car was next on."
    /** "4.2", or "–" for an energy nobody measured. */
    fun kwh(v: Double?, places: Int, unit: String = ""): String = v?.let { "%.${places}f".format(it) + unit } ?: "–"
    fun money(v: Double?): String = v?.let { "%.2f".format(it) } ?: "–"
    fun plain(v: Double): String = if (v == v.roundToInt().toDouble()) "${v.roundToInt()}" else v.toString()
    /** "0.32" or "0,32"; null if it isn't a price. */
    fun parsePrice(s: String): Double? = s.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it >= 0 && it.isFinite() }

    fun temp(c: Double, fahrenheit: Boolean): String = if (fahrenheit) "${(c * 9 / 5 + 32).roundToInt()} °F" else "${c.roundToInt()} °C"
    fun socs(a: Double?, b: Double?): String = "${a?.roundToInt()?.let { "$it %" } ?: "–"} → ${b?.roundToInt()?.let { "$it %" } ?: "–"}"

    fun duration(ms: Long): String {
        val m = (ms / 60_000).toInt()
        return if (m < 60) "$m min" else "${m / 60} h ${m % 60} min"
    }

    fun time(at: Long): String = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(at))
    fun dayTime(at: Long): String = java.text.SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(java.util.Date(at)) + ", " + time(at)

    /** Midnight at the start of this month. */
    fun monthStart(now: Long): Long = Calendar.getInstance().run {
        timeInMillis = now
        set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        timeInMillis
    }

    /** Midnight at the start of this week (the locale's first day of the week). */
    fun weekStart(now: Long, locale: Locale = Locale.getDefault()): Long = Calendar.getInstance(locale).run {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        while (get(Calendar.DAY_OF_WEEK) != firstDayOfWeek) add(Calendar.DAY_OF_MONTH, -1)
        timeInMillis
    }
}
