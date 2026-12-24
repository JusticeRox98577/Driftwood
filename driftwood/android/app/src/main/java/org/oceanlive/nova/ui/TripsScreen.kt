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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
 * Trips and charging history (car/TripLog.kt): a Trips / Charging switch, this week's totals and the list, newest first.
 * Tapping a row opens its details; a charging session shows its power curve. Doesn't scroll by itself (put it in a
 * scrolling column, or use [TripsScreen]); shows [PAGE] rows at a time so the slow ICC lays out little.
 */
@Composable
fun TripsPanel(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { ClusterConfig.load(context) } }
    val units = ClusterConfig.settings.collectAsState().value.units
    val trips by TripLog.trips.collectAsState()
    val charges by TripLog.charges.collectAsState()
    val price by TripLog.pricePerKwh.collectAsState()
    var charging by rememberSaveable { mutableStateOf(false) }
    var shown by rememberSaveable(charging) { mutableIntStateOf(PAGE) }
    var open by rememberSaveable(charging) { mutableLongStateOf(-1L) }
    val weekStart = remember { TripText.weekStart(System.currentTimeMillis()) }

    Column(modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Toggle("Trips", !charging) { charging = false }
            Toggle("Charging", charging) { charging = true }
        }
        // the live recording updates every 2 s while driving or charging: read only in its own small scope
        LiveSlot(units)

        if (!charging) {
            val week = remember(trips, weekStart) { trips.filter { it.start >= weekStart } }
            val totals = remember(week) { Triple(week.sumOf { it.distanceKm }, week.sumOf { it.netKwh }, TripText.avgWhPerKm(week)) }
            SectionTitle("This week")
            GlassCard(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Big(units.distance, TripText.distance(totals.first, units))
                    Big("kWh used", "%.1f".format(totals.second))
                    Big(TripText.effUnit(units), TripText.efficiency(totals.third, units))
                }
            }
            SectionTitle("Trips")
            if (trips.isEmpty()) Empty("Trips appear here once you've driven. Driftwood records them by itself.")
            for (t in trips.take(shown)) TripRow(t, units, open == t.start) { open = if (open == t.start) -1L else t.start }
            if (trips.size > shown) MoreButton { shown += PAGE }
        } else {
            val week = remember(charges, weekStart) { charges.filter { it.start >= weekStart } }
            val added = remember(week) { week.sumOf { it.addedKwh } }
            val cost = remember(week, price) { week.sumOf { TripText.cost(it, price) ?: 0.0 }.takeIf { price != null || week.any { it.cost != null } } }
            SectionTitle("This week")
            GlassCard(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Big("Sessions", "${week.size}")
                    Big("kWh added", "%.1f".format(added))
                    Big("Cost", TripText.money(cost))
                }
            }
            PriceRow(price)
            SectionTitle("Charging sessions")
            if (charges.isEmpty()) Empty("Charging sessions appear here after the car has charged.")
            for (c in charges.take(shown)) ChargeRow(c, price, open == c.start) { open = if (open == c.start) -1L else c.start }
            if (charges.size > shown) MoreButton { shown += PAGE }
        }
    }
}

private const val PAGE = 20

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
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.Center) { Toggle("Show more", false, onClick = onClick) }
}

@Composable
private fun LiveCard(l: LiveRecording, units: Units) {
    SectionTitle(if (l.trip) "Driving now" else "Charging now")
    GlassCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Big("Since", TripText.time(l.since))
            if (l.trip) Big(units.distance, TripText.distance(l.km, units)) else Big("kWh added", "%.1f".format(l.kwh))
            Big("kW", l.kw?.let { "%.1f".format(if (l.trip) -it else it) } ?: "–")
            Big("Battery", l.soc?.let { "${it.roundToInt()} %" } ?: "–")
        }
    }
}

@Composable
private fun TripRow(t: Trip, units: Units, expanded: Boolean, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp).press(onClick = onClick).glass(rounded(22.dp), CardFill).padding(horizontal = 20.dp, vertical = 14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(TripText.dayTime(t.start), color = NovaColors.Ink, fontFamily = Body, fontSize = NovaType.Lead, fontWeight = FontWeight.Medium)
                Text(TripText.duration(t.durationMs), color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${TripText.distance(t.distanceKm, units)} ${units.distance}", color = NovaColors.Ink, fontFamily = Body, fontSize = NovaType.Lead, fontWeight = FontWeight.SemiBold)
                Text("${TripText.efficiency(t.whPerKm, units)} ${TripText.effUnit(units)}", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
            }
        }
        if (expanded) {
            Spacer(Modifier.height(6.dp))
            Fact("Time", "${TripText.time(t.start)} – ${TripText.time(t.end)}")
            Fact("Energy used", "%.2f kWh".format(t.usedKwh))
            Fact("Regenerated", "%.2f kWh".format(t.regenKwh))
            Fact("Net", "%.2f kWh".format(t.netKwh))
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
                Text("${if (c.dc) "DC" else "AC"} · ${TripText.duration(c.durationMs)} · ${TripText.socs(c.socStart, c.socEnd)}",
                    color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${if (c.estimated) "≈" else "+"}%.1f kWh".format(c.addedKwh), color = NovaColors.Ink, fontFamily = Body, fontSize = NovaType.Lead, fontWeight = FontWeight.SemiBold)
                Text("peak %.1f kW".format(c.peakKw), color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
            }
        }
        if (expanded) {
            Spacer(Modifier.height(10.dp))
            if (c.curveKw.size >= 2) KwChart(c.curveKw, Modifier.fillMaxWidth().height(160.dp))
            else Empty("No power readings for this session.")
            Fact("Time", "${TripText.time(c.start)} – ${TripText.time(c.end)}")
            Fact("Charger", if (c.dc) "DC (from charging power)" else "AC (from charging power)")
            Fact("Average", if (c.durationMs > 0) "%.1f kW".format(c.addedKwh / (c.durationMs / 3_600_000.0)) else "–")
            TripText.cost(c, price)?.let { Fact(if (c.cost != null) "Cost" else "Cost (current price)", TripText.money(it)) }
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
    Text("Driftwood records trips and charging sessions by itself (Battery, History).", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
    PriceRow(price)
    if (remember { org.oceanlive.nova.icc.HistoryProvider.coastPlayHere(context.packageManager) == true }) ShareHistoryRow()
    if (trips.isNotEmpty() || charges.isNotEmpty()) Row(Modifier.padding(top = 12.dp).settingsRow("Clear history")) {
        Toggle(if (sure) "Tap again to delete all" else "Clear history", sure, danger = true) {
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
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            RowTitle("Share trips, routes, charges and 12V history with CoastPlay/CoastPilot", fontFamily = Body, fontSize = NovaType.Body)
            Text("CoastPlay reads the trips, charges and 12 V readings Driftwood has kept so far and every new one, and CoastPilot " +
                "shows them on phones allowed there. While this is on, new trips are recorded with their route. Turning it off deletes the saved routes at once.", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
        }
        NovaSwitch(checked = on, onCheckedChange = { org.oceanlive.nova.icc.HistoryProvider.setShared(context, it); on = org.oceanlive.nova.icc.HistoryProvider.shared(context) })
    }
}

@Composable
private fun PriceRow(price: Double?) {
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
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        RowTitle("Price per kWh", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary, modifier = Modifier.weight(1f))
        OutlinedTextField(
            value = text, singleLine = true, placeholder = { Text("not set") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { commit(); focus.clearFocus() }),
            onValueChange = { text = it },
            modifier = Modifier.padding(start = 12.dp).fillMaxWidth(.4f)
                .onFocusChanged { f -> if (focused && !f.isFocused) commit(); focused = f.isFocused },
        )
    }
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

    fun cost(c: ChargeSession, price: Double?): Double? = c.cost ?: price?.let { it * c.addedKwh }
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

    /** Midnight at the start of this week (the locale's first day of the week). */
    fun weekStart(now: Long, locale: Locale = Locale.getDefault()): Long = Calendar.getInstance(locale).run {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        while (get(Calendar.DAY_OF_WEEK) != firstDayOfWeek) add(Calendar.DAY_OF_MONTH, -1)
        timeInMillis
    }
}
