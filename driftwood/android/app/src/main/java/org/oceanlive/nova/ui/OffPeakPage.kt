package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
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
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.ChargeStartStop
import org.oceanlive.nova.icc.ChargeStartStopRunner
import org.oceanlive.nova.icc.OffPeak
import org.oceanlive.nova.icc.OffPeakRunner
import org.oceanlive.nova.ui.kit.OutlinedButton
import java.util.Calendar

/** Charging in the cheap hours as the pages show it (icc/OffPeak.kt): what is set, what the car does about it, and the line for both. */
internal class CheapHours(val s: OffPeak.State, val does: OffPeak.Does?, val minute: Int, val h24: Boolean) {
    val line: String get() = OffPeak.line(s, does, h24)
    /** The same under a page's words that say already when it starts: the hours themselves. */
    fun under(said: String?): String = if (waits != null && said == waits) OffPeak.line(s, null, h24) else line
    private val waits: String? get() = if (does == OffPeak.Does.WAITS) "Plugged in, starts at ${OffPeak.clock(s.want.start, h24)}" else null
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
    if (OffPeakRunner.here && !LocalInspectionMode.current) {
        LaunchedEffect(Unit) { withContext(Dispatchers.IO) { OffPeakRunner.load(context) } }
        LaunchedEffect(c) { OffPeakRunner.observe(c) }
    }
    val s by OffPeakRunner.flow.collectAsState()
    val h24 = remember { runCatching { android.text.format.DateFormat.is24HourFormat(context) }.getOrDefault(true) }
    val fixed = LocalNow.current
    val minute = Calendar.getInstance().apply { fixed?.let { time = it } }.let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
    return CheapHours(s, OffPeak.does(s, c, minute), minute, h24)
}

/** The switch, the two times and the day with the cheap hours in it: Settings, "Charging" in every look, and OV Oops' own page. In Park only. */
@Composable
internal fun OffPeakControls(c: ChargeStartStop.State?) {
    val context = LocalContext.current
    val say = rememberSay()
    val h = rememberCheapHours(c)
    val parked = Driving.parked(Hub.state.collectAsState().value.vehicle)
    val want = h.s.want
    fun told(why: String?) { if (why != null) say(if ("Park" in why) "In Park only. Send it again there" else "The car didn't take it. Send it again") }
    fun set(x: OffPeak.Settings) { if (OwnerPreview.newControls) OffPeakRunner.set(context, x, ::told) else say(OwnerPreview.newControlsOffSaid) }
    SettingSwitch(StockMore.OFF_PEAK.title, h.line, want.on, { set(want.copy(on = it)) }, Modifier.padding(top = 12.dp), line = h.line, enabled = parked)
    if (h.s.open && !h.s.busy) OutlinedButton(onClick = { if (OwnerPreview.newControls) OffPeakRunner.again(context, ::told) else say(OwnerPreview.newControlsOffSaid) }, enabled = parked, modifier = Modifier.padding(top = 12.dp)) { Text("Send again") }
    StepRow("Starts at", OffPeak.clock(want.start, h.h24), "When your night rate begins", canLess = parked, canMore = parked) { set(OffPeak.start(want, it)) }
    StepRow("Ends at", OffPeak.clock(want.end, h.h24), "The car stops charging then", canLess = parked, canMore = parked) { set(OffPeak.end(want, it)) }
    DayBar(h)
    SettingNote("In Park only. Not tried on this car yet: look in the evening whether it waits, and in the morning whether it is charged.", Modifier.padding(top = 12.dp),
        line = if (parked) "Not tried on this car yet: look whether it waits, and whether it is full in the morning" else "In Park only")
}

/** A day from midnight to midnight with the cheap hours lit, and a mark where it is now. */
@Composable
private fun DayBar(h: CheapHours) {
    val stock = Stock.on
    val track = if (stock) Stock.colours.track else NovaColors.haze(0x26)
    val lit = if (stock) (if (h.s.want.on) Stock.colours.on else Stock.colours.faint) else if (h.s.want.on) NovaColors.Cyan else NovaColors.Dim
    val ink = if (stock) Stock.colours.ink else NovaColors.Ink
    val s = h.s.want
    Column(Modifier.fillMaxWidth().padding(start = if (stock) 10.dp else 0.dp, top = 30.dp).semantics { contentDescription = "From ${OffPeak.clock(s.start, h.h24)} to ${OffPeak.clock(s.end, h.h24)}, ${TripText.duration(OffPeak.lasts(s) * 60_000L)}" }) {
        Canvas(Modifier.fillMaxWidth().height(34.dp)) {
            val y = 9.dp.toPx(); val high = 16.dp.toPx(); val r = CornerRadius(high / 2)
            drawRoundRect(track, Offset(0f, y), Size(size.width, high), r)
            fun part(from: Int, to: Int) = drawRoundRect(lit, Offset(size.width * from / 1440f, y), Size(size.width * (to - from) / 1440f, high), r)
            if (s.start < s.end) part(s.start, s.end) else { part(s.start, 1440); if (s.end > 0) part(0, s.end) }
            val w = 4.dp.toPx()
            drawRoundRect(ink, Offset((size.width * h.minute / 1440f - w / 2).coerceIn(0f, size.width - w), 0f), Size(w, size.height), CornerRadius(w / 2))
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            for (at in listOf(0, 360, 720, 1080, 1440)) Text(OffPeak.clock(at % 1440, h.h24), color = NovaColors.Muted, fontFamily = Body, fontSize = if (stock) StockType.Small else NovaType.Label)
        }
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
