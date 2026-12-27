package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.icc.ChargeStartStop
import org.oceanlive.nova.icc.ChargeStartStopRunner
import org.oceanlive.nova.icc.ChargeTire
import org.oceanlive.nova.icc.ChargeTireRunner
import org.oceanlive.nova.icc.LiveCatalog
import org.oceanlive.nova.icc.VhalBridge
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure logic for the Battery page's charging card (unit-tested, BatteryChargingTest). The state follows
 * ChargeStartStop's rules exactly (the AC gun or the DC connection lamp for "plugged in", positive power of
 * ChargeStartStop.CHARGING_KW or more for "charging").
 */
object BatteryCharging {
    enum class Kind { CHECKING, NO_BRIDGE, NOT_READ, CHARGING, PLUGGED_IN, NOT_PLUGGED_IN }

    const val NEEDS_BRIDGE = "Needs the vehicle-data bridge"
    const val CHECKING_BRIDGE = "Checking the vehicle-data bridge…"

    /** [bridge]: whether the vehicle-data bridge answers (null: not asked yet); [s]: the charging state (null: not read yet). */
    fun kind(bridge: Boolean?, s: ChargeStartStop.State?): Kind = when {
        bridge == false -> Kind.NO_BRIDGE
        bridge == null || s == null -> Kind.CHECKING
        ChargeStartStop.charging(s) -> Kind.CHARGING
        ChargeStartStop.pluggedIn(s) -> Kind.PLUGGED_IN
        s.cable != null || s.connectLamp != null -> Kind.NOT_PLUGGED_IN
        else -> Kind.NOT_READ
    }

    /** The state as one line. */
    fun stateText(k: Kind, s: ChargeStartStop.State?): String = when (k) {
        Kind.CHECKING -> "Checking…"
        Kind.NO_BRIDGE -> NEEDS_BRIDGE
        Kind.NOT_READ -> "Charging state not read"
        Kind.CHARGING -> "Charging"
        Kind.PLUGGED_IN -> if (s?.powerKw == null) "Plugged in (charging power not read)" else "Plugged in, not charging"
        Kind.NOT_PLUGGED_IN -> "Not plugged in"
    }

    /** The full card shows while plugged in or charging; a compact line otherwise. */
    fun open(k: Kind): Boolean = k == Kind.CHARGING || k == Kind.PLUGGED_IN

    /** The battery's power, signed: "+5.2 kW" into the battery, "−1.4 kW" out of it. Only positive is charging. */
    fun powerText(kw: Double?): String = when {
        kw == null -> "–"
        kw >= 0.05 -> String.format(Locale.US, "+%.1f kW", kw)
        kw <= -0.05 -> String.format(Locale.US, "−%.1f kW", abs(kw))
        else -> "0.0 kW"
    }

    /** "72%", or "–". */
    fun socText(soc: Double?): String = soc?.let { "${it.roundToInt()}%" } ?: "–"

    /** "310 km" / "193 mi", or "–". */
    fun rangeText(km: Double?, metric: Boolean): String = when {
        km == null -> "–"
        metric -> "${km.roundToInt()} km"
        else -> "${(km * 0.621371).roundToInt()} mi"
    }

    /** "80 %", or null when not read. */
    fun limitText(limit: Int?): String? = limit?.let { ChargeTire.Target.LIMIT.shown(it) }

    /** The compact line: "Not plugged in · 72% · 310 km · limit 80 %". */
    fun compactText(k: Kind, s: ChargeStartStop.State?, soc: Double?, rangeKm: Double?, metric: Boolean, limit: Int?): String =
        listOfNotNull(stateText(k, s), soc?.let { socText(it) }, rangeKm?.let { rangeText(it, metric) },
            limitText(limit)?.let { "limit $it" }).joinToString(" · ")

    /** The line beside the key that starts or stops it ([button]; null: neither is called for now). */
    fun byHand(button: ChargeStartStop.Action?): String = when (button) {
        ChargeStartStop.Action.START -> "Start it by hand"
        ChargeStartStop.Action.STOP -> "Stop it by hand"
        null -> "Start or stop it here while the car is plugged in"
    }

    /** Which controls show. [note]: the line in their place (no bridge, or checking). */
    data class Controls(val startStop: Boolean, val limit: Boolean, val rate: Boolean, val note: String?)

    fun controls(bridge: Boolean?, k: Kind): Controls = when (bridge) {
        false -> Controls(startStop = false, limit = false, rate = false, note = NEEDS_BRIDGE)
        null -> Controls(startStop = false, limit = false, rate = false, note = CHECKING_BRIDGE)
        // Stop / Start only fit while plugged in; ChargeStartStopControl then shows the one the state calls for
        true -> Controls(startStop = open(k), limit = true, rate = true, note = null)
    }
}

/** What the card reads every 2 s. */
internal data class ChargingReads(val bridge: Boolean?, val startStop: ChargeStartStopRunner.Snapshot?, val tire: ChargeTireRunner.Snapshot?, val revision: Long = 0)

/** For the pictures of a car at the charger. */
internal var chargingPreview: ChargingReads? = null

/** The charging readings, every 2 s off the main thread while the page is in front; still while a press runs ([busy]). */
@Composable
internal fun rememberChargingReads(busy: Boolean, revision: Long = 0): ChargingReads {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val lifeState by lifecycle.currentStateAsState()
    val visible = lifeState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
    var reads by remember { mutableStateOf(chargingPreview ?: ChargingReads(VhalBridge.availableCached(), null, null)) }
    LaunchedEffect(visible, busy, revision) {
        if (!visible || busy || chargingPreview != null) return@LaunchedEffect
        while (true) {
            withContext(Dispatchers.IO) {
                runCatching {
                    if (!VhalBridge.available()) ChargingReads(false, null, null, revision)
                    else ChargingReads(true, ChargeStartStopRunner.snapshot(), ChargeTireRunner.snapshot(), revision)
                }.getOrNull()
            }?.let { reads = it }
            delay(2_000)
        }
    }
    return reads
}

/**
 * The Battery page's charging card: the state, the charging power, battery % and range, the time left and the charge
 * limit, with Stop / Start charging, the charge limit and the charge rate (the same controls as Settings, "Charging":
 * ui/ChargeTireSettings.kt, through ChargeStartStopRunner and ChargeTireRunner only). Full while plugged in or charging,
 * one line otherwise (a tap opens the controls). Reads every 2 s while the page is in front, off the main thread;
 * without the vehicle-data bridge it reads nothing else and says so.
 */
@Composable
fun BatteryChargingCard(modifier: Modifier = Modifier) {
    var busy by remember { mutableStateOf(false) }
    val reads = rememberChargingReads(busy)
    val signals = rememberCarSignals()
    val live = rememberLiveCar()
    val metric = org.oceanlive.nova.cluster.ClusterConfig.settings.collectAsState().value.units == org.oceanlive.nova.cluster.Units.KM

    val state = reads.startStop?.state
    val kind = BatteryCharging.kind(reads.bridge, state)
    val limit = reads.tire?.limit ?: live[LiveCatalog.CHARGE_LIMIT]?.number?.roundToInt()
    val soc = signals[CarKeys.SOC]
    val range = signals[CarKeys.RANGE_KM]
    val controls = BatteryCharging.controls(reads.bridge, kind)
    val now = rememberChargeNow(signals, live, reads)
    val cheap = rememberCheapHours(state)
    val headline = cheap.over(now.headline ?: BatteryCharging.stateText(kind, state), now.doing).orEmpty()
    val auto = BatteryCharging.open(kind)
    // the owner's choice (More / Less) holds until the car's state changes between open and compact
    var chosen by remember(auto) { mutableStateOf<Boolean?>(null) }
    // stays open while a press runs, so the controls (and their check) are not cut off part way
    val open = busy || (chosen ?: auto)

    GlassCard(modifier.fillMaxWidth(), padding = if (open) 20.dp else 14.dp) {
        Column {
            Row(Modifier.fillMaxWidth().press { if (!busy) chosen = !open }, verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Label("Charging")
                Text(if (open) headline
                    else BatteryCharging.compactText(kind, state, soc, range, metric, limit),
                    fontSize = if (open) 22.sp else NovaType.Secondary, fontWeight = if (open) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (open) NovaColors.Ink else NovaColors.Muted, modifier = Modifier.weight(1f))
                Text(if (open) "Less" else "More", color = NovaColors.Cyan, fontSize = NovaType.Label, fontWeight = FontWeight.SemiBold)
            }
            if (open) Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                Column(Modifier.weight(1f)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        BigFigure("Power", BatteryCharging.powerText(state?.powerKw), live = true)
                        BigFigure("Battery", BatteryCharging.socText(soc))
                        BigFigure("Range", BatteryCharging.rangeText(range, metric))
                    }
                    Fact("Charge limit", BatteryCharging.limitText(limit) ?: if (reads.tire == null && reads.bridge != false) "…" else "not read")
                    // the time stands in the headline then, and here what it took so far
                    listOfNotNull(chargeSoFar(now), chargeGuess(now)).forEach { Text(it, color = NovaColors.Muted, fontSize = NovaType.Secondary) }
                }
                Column(Modifier.weight(1.2f)) {
                    controls.note?.let { Text(it, color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 12.dp)) }
                    if (controls.startStop) ChargeStartStopControl(reads.startStop, onBusy = { busy = it }, showState = false)
                    if (controls.limit) ChargeLimitRow(reads.tire, onBusy = { busy = it })
                    if (controls.rate) ChargeRateRow(reads.tire)
                    if (controls.rate) OffPeakRow(cheap, headline)
                }
            }
        }
    }
}

@Composable
private fun BigFigure(label: String, value: String, live: Boolean = false) = Column {
    Text(label, color = NovaColors.Muted, fontSize = NovaType.Secondary)
    Text(liveNumbers(value, live = live), fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
}
