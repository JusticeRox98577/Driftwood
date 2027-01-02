package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.ChargeStartStop
import org.oceanlive.nova.icc.ChargeStartStopRunner
import org.oceanlive.nova.icc.OffPeak
import org.oceanlive.nova.icc.OffPeakRunner
import org.oceanlive.nova.ui.kit.OutlinedButton
import org.oceanlive.nova.car.ChargeRates
import org.oceanlive.nova.car.Tariff
import java.time.LocalDateTime

/** Charging in the cheap hours as the pages show it (icc/OffPeak.kt): what is set, what the car does about it, and the line for both. */
internal class CheapHours(val s: OffPeak.State, val does: OffPeak.Does?, val minute: Int, val h24: Boolean, val now: LocalDateTime? = null) {
    val line: String get() = OffPeak.line(s, does, h24, now?.toLocalDate())
    /** The same under a page's words that say already when it starts: the hours themselves. */
    fun under(said: String?): String = if (waits != null && said == waits) OffPeak.line(s, null, h24, now?.toLocalDate()) else line
    private val waits: String? get() = if (does == OffPeak.Does.WAITS) s.kept?.let { "Plugged in, starts at ${OffPeak.clock(it.start, h24)}" } else null
    /** On its own page, over the key that starts it all the same: what the car does, in Battery's words. */
    fun state(c: ChargeStartStop.State?): String = waits ?: ChargeStartStop.stateText(c)
    /** Whether the car stands plugged in and waits for them. */
    val waiting: Boolean get() = waits != null
    /** The state's [words], or that the car waits in place of "Plugged in, not charging"; anything else it does ([doing], when known) is said as it is. */
    fun over(words: String?, doing: ChargeWords.Doing?): String? =
        if (doing == null || doing == ChargeWords.Doing.PLUGGED_IN) waits ?: words else words
}

/** [c]: the charging state the page reads anyway. */
@Composable
internal fun rememberCheapHours(c: ChargeStartStop.State?): CheapHours {
    val context = LocalContext.current
    if (!LocalInspectionMode.current && LocalPlatform.current == org.oceanlive.nova.Platform.ICC) {
        LaunchedEffect(Unit) { withContext(Dispatchers.IO) { OffPeakRunner.load(context) } }
        LaunchedEffect(c) { OffPeakRunner.observe(c) }
    }
    val s by OffPeakRunner.flow.collectAsState()
    val h24 = remember { runCatching { android.text.format.DateFormat.is24HourFormat(context) }.getOrDefault(true) }
    val fixed = LocalNow.current
    val now = fixed?.let { LocalDateTime.ofInstant(it.toInstant(), java.time.ZoneId.systemDefault()) } ?: LocalDateTime.now()
    val minute = now.hour * 60 + now.minute
    return CheapHours(s, OffPeak.does(s, c, minute), minute, h24, now)
}

/** Pictures: the plan, as nothing is saved there. */
internal val LocalPlanPreview = androidx.compose.runtime.staticCompositionLocalOf<Tariff?> { null }

/** The switch, whose hours they are and the day with them in it: Settings, "Charging" in every look, and OV Oops' own page. In Park only. */
@Composable
internal fun OffPeakControls(c: ChargeStartStop.State?) {
    val context = LocalContext.current
    val say = rememberSay()
    val openTab = LocalOpenTab.current
    val h = rememberCheapHours(c)
    val parked = Driving.parked(Hub.state.collectAsState().value.vehicle)
    val want = h.s.want
    val home = LocalPlanPreview.current ?: if (LocalInspectionMode.current) Tariff.simple() else remember { ChargeRates.read(context).home }
    val now = h.now ?: LocalDateTime.now()
    fun told(why: String?) { if (why != null) say(if ("Park" in why) "In Park only. Send it again there" else "The car didn't take it. Send it again") }
    fun set(x: OffPeak.Want) = OffPeakRunner.set(context, x, ::told)
    SettingSwitch(StockMore.OFF_PEAK.title, h.line, want.on, { set(want.copy(on = it)) }, Modifier.padding(top = 12.dp), line = h.line, enabled = parked)
    if (h.s.open && !h.s.busy) OutlinedButton(onClick = { OffPeakRunner.again(context, ::told) }, enabled = parked, modifier = Modifier.padding(top = 12.dp)) { Text("Send again") }
    OneLine("Charging hours", Modifier.padding(top = 12.dp)) {
        SettingChoices(listOf("Cheapest", "My own"), if (want.cheapest) 0 else 1, enabled = parked) { set(want.copy(cheapest = it == 0)) }
    }
    if (want.cheapest) {
        val season = home.season(now.toLocalDate())
        if (home.priced) { PlanBars(home, season, h.h24, now.toLocalDate(), h.minute); PlanPrices(home, season) }
        if (!home.priced) SettingNote("Enter your rates first", Modifier.padding(top = 12.dp), line = "Enter your rates first")
        else Box(Modifier.padding(top = 12.dp)) { PlanName(home.plan ?: Lang.t("Your own rates"), 20, energyQuiet) }
        OutlinedButton(onClick = { org.oceanlive.nova.voice.VoiceNav.open(Tab.BATTERY, "rates"); openTab(Tab.BATTERY) }, modifier = Modifier.padding(top = 12.dp)) { Text("Electricity rates") }
    } else {
        // the two halves of the week, one under the other while they differ or the driver wants them to
        val weekend = home.copy(workSaturday = false).countsAsWeekend(now.toLocalDate())       // by hand a Saturday is one, whatever the plan says
        var apart by remember { mutableStateOf(want.week != want.weekend) }
        SettingSwitch("Other hours at weekends", null, apart, { apart = it; if (!it) set(want.copy(weekend = want.week)) }, Modifier.padding(top = 12.dp), enabled = parked)
        Windows(if (apart) "Weekdays" else null, want.week, parked, h.h24, h.minute.takeIf { !apart || !weekend }, want.on) { set(if (apart) want.copy(week = it) else want.copy(week = it, weekend = it)) }
        if (apart) Windows("Weekends", want.weekend, parked, h.h24, h.minute.takeIf { weekend }, want.on) { set(want.copy(weekend = it)) }
    }
    val new = if (OffPeak.CONFIRMED) "" else "${org.oceanlive.nova.OwnerPreview.NEW}: look whether it waits, and whether it is charged in the morning"
    if (remember(want, home, now.toLocalDate()) { OffPeak.several(want, home, now) }) SettingNote(LATER, Modifier.padding(top = 12.dp), line = LATER)
    if (new.isNotEmpty() || !parked) SettingNote("In Park only. $new".trim(), Modifier.padding(top = 12.dp), line = if (parked) new else "In Park only")
}
/** The car has one window at a time, and the next can only go out while Driftwood runs. */
private const val LATER = "While the screen sleeps, the car keeps to the hours it got last"

/** Hours by hand for one half of the week: each window with its start and end, and the day with all of them. */
@Composable
private fun Windows(name: String?, all: List<OffPeak.Settings>, parked: Boolean, h24: Boolean, minute: Int?, on: Boolean, set: (List<OffPeak.Settings>) -> Unit) {
    if (name != null) SettingTitle(name, Modifier.padding(top = 22.dp))
    all.forEachIndexed { i, w ->
        fun change(x: OffPeak.Settings) = set(all.mapIndexed { k, y -> if (k == i) x else y })
        StepRow("Starts at", OffPeak.clock(w.start, h24), "When your night rate begins".takeIf { all.size == 1 }, canLess = parked, canMore = parked) { change(OffPeak.start(w, it)) }
        StepRow("Ends at", OffPeak.clock(w.end, h24), "The car stops charging then".takeIf { all.size == 1 }, canLess = parked, canMore = parked) { change(OffPeak.end(w, it)) }
        if (all.size > 1) OutlinedButton(onClick = { set(all.filterIndexed { k, _ -> k != i }) }, enabled = parked, modifier = Modifier.padding(top = 12.dp)) { Text("Remove these hours") }
    }
    DayBar(all, on, h24, minute)
    if (all.size < OffPeak.MOST) OutlinedButton(onClick = { set(all + OffPeak.another(all)) }, enabled = parked, modifier = Modifier.padding(top = 12.dp)) { Text("Add hours") }
}

/** The day with the windows in it, and the time it is. */
@Composable
internal fun DayBar(all: List<OffPeak.Settings>, on: Boolean, h24: Boolean, minute: Int? = null) {
    val stock = Stock.on
    val track = if (stock) Stock.colours.track else NovaColors.haze(0x26)
    val lit = if (stock) (if (on) Stock.colours.on else Stock.colours.faint) else if (on) NovaColors.Cyan else NovaColors.Dim
    val ink = if (stock) Stock.colours.ink else NovaColors.Ink
    Column(Modifier.fillMaxWidth().padding(start = if (stock) 10.dp else 0.dp, top = 30.dp).semantics { contentDescription = all.joinToString { s -> "From ${OffPeak.clock(s.start, h24)} to ${OffPeak.clock(s.end, h24)}, ${TripText.duration(OffPeak.lasts(s) * 60_000L)}" } }) {
        Canvas(Modifier.fillMaxWidth().height(34.dp)) {
            val y = 9.dp.toPx(); val high = 16.dp.toPx(); val r = CornerRadius(high / 2)
            drawRoundRect(track, Offset(0f, y), Size(size.width, high), r)
            fun part(from: Int, to: Int) = drawRoundRect(lit, Offset(size.width * from / 1440f, y), Size(size.width * (to - from) / 1440f, high), r)
            for (s in all) if (s.start < s.end) part(s.start, s.end) else { part(s.start, 1440); if (s.end > 0) part(0, s.end) }
            val w = 4.dp.toPx()
            if (minute != null) drawRoundRect(ink, Offset((size.width * minute / 1440f - w / 2).coerceIn(0f, size.width - w), 0f), Size(w, size.height), CornerRadius(w / 2))
        }
        DayTimes(h24)
    }
}

/** OV Oops: the page behind Battery's own option; under the hours the way to charge right away all the same. */
@Composable
internal fun StockOffPeakPage(modifier: Modifier = Modifier) {
    var busy by remember { mutableStateOf(false) }
    val snap = if (LocalInspectionMode.current) LocalChargingPreview.current?.let { ChargeStartStopRunner.Snapshot(it, parked = true, demo = false) } else rememberChargeStartStop(pause = busy)
    val h = rememberCheapHours(snap?.state)
    StockSettingsPart(modifier) {
        OffPeakControls(snap?.state)
        // the state stands under the switch already while it waits
        StockSetting(if (h.waiting) "Charge right away" else "Charging", if (h.waiting) "Starts now, without waiting for the cheap hours" else h.state(snap?.state), null)
        ChargeStartStopControl(snap, onBusy = { busy = it }, showState = false)
    }
}

/** The pictures' charging state, as no bridge answers there. */
internal val LocalChargingPreview = androidx.compose.runtime.staticCompositionLocalOf<ChargeStartStop.State?> { null }

/** The other looks' charging card, whose headline is [said]: what is set, and the way to it. */
@Composable
internal fun OffPeakRow(h: CheapHours, said: String?) {
    val openTab = LocalOpenTab.current
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(StockMore.OFF_PEAK.title, color = NovaColors.Ink, fontWeight = FontWeight.SemiBold)
            Text(h.under(said), color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
        OutlinedButton(onClick = { SettingsFocus.request("Charging"); openTab(Tab.SETTINGS) }) { Text(if (h.s.want.on) "Change" else "Set up") }
    }
}
