package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.ChargeTire
import org.oceanlive.nova.icc.ChargeTireEngine
import org.oceanlive.nova.icc.ChargeTireRunner
import org.oceanlive.nova.icc.ChargeStartStop
import org.oceanlive.nova.icc.ChargeStartStopRunner
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.OutlinedButton
import org.oceanlive.nova.ui.kit.TextButton

/** Reads the Charging / Tires statuses every 2 s while the section is on screen (off the main thread). */
@Composable
private fun rememberChargeTireSnapshot(pause: Boolean): ChargeTireRunner.Snapshot? {
    var snap by remember { mutableStateOf<ChargeTireRunner.Snapshot?>(null) }
    WhileShown(pause) {
        while (!pause) {
            snap = withContext(Dispatchers.IO) { runCatching { ChargeTireRunner.snapshot() }.getOrNull() }
            delay(bridgeWait(2_000))
        }
    }
    return snap
}

/**
 * Settings, "Charging" (ICC only; icc/ChargeTire.kt): the AC charge rate (8 / 16 / 32 A, sent once: its status isn't
 * read) and the charge limit (one step per press, checked against the car's status and undone if the car doesn't
 * follow). Park only, never in Demo.
 */
@Composable
fun ChargingSettings() {
    var working by remember { mutableStateOf(false) }
    val snap = rememberChargeTireSnapshot(pause = working)

    SettingNote("Not yet tested in this car. Park only.", line = "In Park only, and not yet tested in this car")
    ChargeRateRow(snap)
    OnFirst(StockFirst.LIMIT) { ChargeLimitRow(snap, onBusy = { working = it }) }
    ChargeStartStopRow()
    OffPeakControls((if (androidx.compose.ui.platform.LocalInspectionMode.current) null else rememberChargeStartStop(pause = working))?.state)
    SettingNote("Charging power limit (information): " + (snap?.powerLimit?.toString() ?: if (snap == null) "…" else "not read"), Modifier.padding(top = 12.dp))
}

/**
 * The charge limit control (Settings, "Charging", and the Battery page's charging card): one step per press, checked
 * against the car's status and undone if the car doesn't follow (ChargeTireEngine.step). [snap]: the latest statuses
 * (null until the first read); [onBusy]: true while a press runs, so the caller can pause its reads; [first]: its line on
 * the first view of OV Oops' Settings.
 */
@Composable
internal fun ChargeLimitRow(snap: ChargeTireRunner.Snapshot?, onBusy: (Boolean) -> Unit = {}, compact: Boolean = false, first: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Pair<ChargeTire.Target, String>?>(null) }
    for (t in ChargeTire.Target.entries) {
        val current = when (t) { ChargeTire.Target.LIMIT -> snap?.limit }
        val why = if (snap == null) "…" else ChargeTire.disabledWhy(current, snap.parked, snap.demo)
        val confirmed = remember(t, message) { ChargeTireRunner.confirmed(context, t) }
        fun press(dir: Int) {
            working = true
            onBusy(true)
            message = t to "Checking with the car…"
            scope.launch {
                try {
                    val o = withContext(Dispatchers.IO) { ChargeTireRunner.engine(context).step(t, dir) }
                    message = t to ChargeTire.outcomeText(t, o)
                } finally {
                    // also when the row leaves the screen mid-check, so the caller's reads resume
                    working = false
                    onBusy(false)
                }
            }
        }
        // the reason the buttons are off goes first; the last press's result stands until that reason changes
        LaunchedEffect(why) { if (!working) message = null }
        val note = when {
            working && message?.first == t -> message!!.second
            why != null && why != "…" -> why
            message?.first == t -> message!!.second
            !confirmed -> "Not confirmed on this car yet"
            else -> null
        }
        val said = @Composable { note?.let { SettingStatus(it, Modifier.padding(top = 4.dp), size = NovaType.Label) }; Unit }
        val can = why == null && !working
        if (first != null) StockSettingAs(t.label, t.label, first, page = true, under = said) {
            StockStepper(if (snap == null) "…" else ChargeTire.statusText(t, current), canLess = can, canMore = can) { press(if (it) 1 else -1) }
        } else if (compact && snap != null) EnergyStepper(ChargeTire.statusText(t, current), can, can) { press(if (it) 1 else -1) }
        else SettingStepper(t.label, if (snap == null) "…" else ChargeTire.statusText(t, current), canLess = can, canMore = can, onStep = { press(if (it) 1 else -1) }) { Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(t.label, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(150.dp))
            OutlinedButton(onClick = { press(-1) }, enabled = why == null && !working) { Text("−") }
            Text(if (snap == null) "…" else ChargeTire.statusText(t, current), fontSize = 18.sp,
                modifier = Modifier.padding(horizontal = 14.dp))
            OutlinedButton(onClick = { press(1) }, enabled = why == null && !working) { Text("+") }
        } }
        if (first == null) said()
    }
}

/**
 * Settings, "Charging" (and the Battery page's charging card): the AC charge rate as three choices, 8 A, 16 A and 32 A (codes 1, 2, 3). The car's rate status
 * isn't read, so the choice last sent from Driftwood is the one marked; while charging, the power change goes in the
 * Drive log as a hint.
 */
@Composable
internal fun ChargeRateRow(snap: ChargeTireRunner.Snapshot?, stepper: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf<ChargeTire.Rate?>(null) }
    LaunchedEffect(Unit) { chosen = withContext(Dispatchers.IO) { ChargeTireRunner.savedRate(context) } }
    val why = if (snap == null) "…" else ChargeTire.rateDisabledWhy(snap.parked, snap.demo)
    fun press(r: ChargeTire.Rate) {
        working = true
        message = "Sending ${r.label}…"
        scope.launch {
            val o = withContext(Dispatchers.IO) { ChargeTireRunner.engine(context).setRate(r) }
            if (o is ChargeTire.RateOutcome.Set) chosen = r
            message = ChargeTire.rateOutcomeText(o)
            working = false
        }
    }
    val rates = ChargeTire.Rate.entries
    val previousRate = chosen
    if (stepper && previousRate != null) {
        val i = previousRate.ordinal
        val can = why == null && !working
        EnergyStepper(previousRate.label, can && i > 0, can && i < rates.lastIndex) { plus ->
            rates.getOrNull(i + if (plus) 1 else -1)?.let { press(it) }
        }
    } else if (Stock.on) StockSetting("Charge rate", null) {
        StockChoices(rates.map { it.label }, setOfNotNull(chosen?.ordinal), enabled = why == null && !working) { press(rates[it]) }
    } else Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        RowTitle("Charge rate", fontWeight = FontWeight.SemiBold, modifier = Modifier.width(150.dp))
        for (r in ChargeTire.Rate.entries) {
            val enabled = why == null && !working
            if (r == chosen) Button(onClick = { press(r) }, enabled = enabled, modifier = Modifier.padding(end = 8.dp)) { Text(r.label) }
            else OutlinedButton(onClick = { press(r) }, enabled = enabled, modifier = Modifier.padding(end = 8.dp)) { Text(r.label) }
        }
    }
    LaunchedEffect(why) { if (!working) message = null }
    (message?.takeIf { working } ?: why?.takeIf { it != "…" } ?: message ?: if (chosen != null) "Last sent from Driftwood: ${chosen!!.label}" else null)?.let {
        SettingStatus(it, Modifier.padding(top = 4.dp), size = NovaType.Label)
    }
}

/** Reads the charging state every 2 s while [pause] is off (off the main thread); null until the first read. */
@Composable
fun rememberChargeStartStop(pause: Boolean): ChargeStartStopRunner.Snapshot? {
    var snap by remember { mutableStateOf<ChargeStartStopRunner.Snapshot?>(null) }
    WhileShown(pause) {
        while (!pause) {
            snap = withContext(Dispatchers.IO) { runCatching { ChargeStartStopRunner.snapshot() }.getOrNull() }
            delay(bridgeWait(2_000))
        }
    }
    return snap
}

/**
 * Settings, "Charging": Stop charging (while the car charges) or Start charging (plugged in, not charging), the stock
 * screen's buttons (icc/ChargeStartStop.kt), with its own reads of the charging state (paused while a press runs).
 */
@Composable
private fun ChargeStartStopRow() {
    var working by remember { mutableStateOf(false) }
    val snap = rememberChargeStartStop(pause = working)
    ChargeStartStopControl(snap, onBusy = { working = it })
}

/**
 * Stop charging / Start charging (Settings, "Charging", and the Battery page's charging card), icc/ChargeStartStop.kt.
 * Park only, never in Demo; Start asks first; each press is sent once and checked against the charging power for up to
 * 15 s. [snap]: the latest charging state (null until the first read); [onBusy]: true while a press runs, so the
 * caller can pause its reads; [showState]: the "Charging now" line (off where the caller shows the state itself).
 */
@Composable
internal fun ChargeStartStopControl(snap: ChargeStartStopRunner.Snapshot?, onBusy: (Boolean) -> Unit = {}, showState: Boolean = true) {
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    fun press(a: ChargeStartStop.Action) {
        working = true
        onBusy(true)
        message = if (a == ChargeStartStop.Action.STOP) ChargeStartStop.STOPPING_NOTE else ChargeStartStop.STARTING_NOTE
        scope.launch {
            try {
                val o = withContext(Dispatchers.IO) { ChargeStartStopRunner.engine.press(a) }
                message = ChargeStartStop.outcomeText(a, o)
                // begun on purpose, outside the cheap hours too
                if (a == ChargeStartStop.Action.START && o is ChargeStartStop.Outcome.Sent) org.oceanlive.nova.icc.OffPeakRunner.started()
            } finally {
                // also when the control leaves the screen mid-check, so the caller's reads resume
                working = false
                onBusy(false)
            }
        }
    }
    if (showState && Stock.on) StockSetting("Charging now", ChargeStartStop.stateText(snap?.state), null)
    else if (showState) Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        RowTitle("Charging now", fontWeight = FontWeight.SemiBold, modifier = Modifier.width(150.dp))
        Text(ChargeStartStop.stateText(snap?.state), color = NovaColors.Muted)
    }
    val button = snap?.button
    if (button != null) {
        Button(onClick = { if (button == ChargeStartStop.Action.START) asking = true else press(button) },
            enabled = snap.why == null && !working, modifier = Modifier.padding(top = 8.dp)) { Text(button.label) }
    }
    (message ?: snap?.why?.takeIf { button != null })?.let { SettingStatus(it, Modifier.padding(top = 4.dp), size = NovaType.Label) }
    if (asking) NovaAlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(ChargeStartStop.START_QUESTION) },
        text = { Text("Not yet tested in the car: Driftwood presses the car's own Start button once and checks that " +
            "charging power comes in.") },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
        confirmButton = { Button(onClick = { asking = false; press(ChargeStartStop.Action.START) }) { Text("Start") } },
    )
}

/**
 * Settings, "Tires" (ICC only; icc/ChargeTire.kt): the TPMS warning lamps and calibration status, and the tire
 * pressure reset (indirect TPMS calibration), Park only, after a confirmation, sent once.
 */
@Composable
fun TiresSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val snap = rememberChargeTireSnapshot(pause = working)

    if (Stock.on) {
        StockSetting("Tires", "Starts measuring the tire pressures anew. Set them right first.", null)
        for ((i, lamp) in ChargeTire.TPMS_LAMPS.withIndex()) StockListRow(lamp.first) { StockLine(if (snap == null) "…" else ChargeTire.lampText(snap.lamps.getOrNull(i))) }
        StockListRow("Calibration") { StockLine(if (snap == null) "…" else ChargeTire.calText(snap.cal)) }
    } else Column {
        for ((i, lamp) in ChargeTire.TPMS_LAMPS.withIndex()) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text(lamp.first, modifier = Modifier.width(150.dp))
                Text(if (snap == null) "…" else ChargeTire.lampText(snap.lamps.getOrNull(i)), color = NovaColors.Muted)
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            RowTitle("Calibration", modifier = Modifier.width(150.dp))
            Text(if (snap == null) "…" else ChargeTire.calText(snap.cal) + " (before: " + ChargeTire.calText(snap.calPrev) + ")",
                color = NovaColors.Muted)
        }
    }
    val why = when {
        snap == null -> "…"
        snap.demo -> "Not in Demo"
        !snap.parked -> "Park to reset"
        else -> null
    }
    Button(onClick = { asking = true }, enabled = why == null && !working, modifier = Modifier.padding(top = 12.dp)) {
        RowTitle("Reset tire pressures")
    }
    (message ?: why?.takeIf { it != "…" })?.let { SettingStatus(it, Modifier.padding(top = 4.dp), size = NovaType.Label) }
    if (asking) NovaAlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Reset tire pressures?") },
        text = { Text(ChargeTire.TPMS_CONFIRM_TEXT) },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
        confirmButton = {
            Button(onClick = {
                asking = false
                working = true
                message = "Sending the reset…"
                scope.launch {
                    val o = withContext(Dispatchers.IO) { ChargeTireRunner.engine(context).resetTpms() }
                    message = when (o) {
                        is ChargeTireEngine.TpmsOutcome.Refused -> o.why
                        is ChargeTireEngine.TpmsOutcome.WriteFailed -> "Couldn't send: ${o.why}"
                        is ChargeTireEngine.TpmsOutcome.Sent -> ChargeTire.tpmsText(o.started) +
                            (if (o.released) "" else ". The request couldn't be ended: check the car")
                    }
                    working = false
                }
            }) { Text("Reset") }
        },
    )
}

@Composable internal fun EnergyStepper(value: String, less: Boolean, more: Boolean, step: (Boolean) -> Unit) {
    if (Stock.on) StockStepper(value, canLess = less, canMore = more, onStep = step)
    else Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(enabled = less, onClick = { step(false) }) { Text("−") }
        Text(value, color = energyInk, fontSize = 24.sp, modifier = Modifier.padding(horizontal = 18.dp))
        OutlinedButton(enabled = more, onClick = { step(true) }) { Text("+") }
    }
}
