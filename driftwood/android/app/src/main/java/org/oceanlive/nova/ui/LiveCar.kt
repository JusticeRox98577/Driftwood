package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.Hub
import org.oceanlive.nova.icc.LiveCarData
import org.oceanlive.nova.icc.LiveCatalog
import org.oceanlive.nova.icc.LiveCatalog.Group

/**
 * The car's live data (icc/LiveData.kt) for the screens. Watching it ([rememberLiveCar]) keeps the polling going while
 * the screen is shown and the app is in front (its lifecycle's ON_START to ON_STOP). On cars without the owner's VHAL
 * bridge the map stays empty and nothing here shows.
 */
@Composable
fun rememberLiveCar(): Map<String, LiveCarData.Value> {
    if (!LocalInspectionMode.current) {
        val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
        DisposableEffect(lifecycle) {
            var handle: AutoCloseable? = null
            // addObserver replays the events up to the current state: already started subscribes right away
            val watch = androidx.lifecycle.LifecycleEventObserver { _, e ->
                when (e) {
                    androidx.lifecycle.Lifecycle.Event.ON_START -> if (handle == null) handle = LiveCarData.subscribe()
                    androidx.lifecycle.Lifecycle.Event.ON_STOP -> { handle?.close(); handle = null }
                    else -> {}
                }
            }
            lifecycle.addObserver(watch)
            onDispose { lifecycle.removeObserver(watch); handle?.close(); handle = null }
        }
    }
    val v by LiveCarData.values.collectAsState()
    return v
}

/**
 * The car signals the screens show (Hub.signals: the head unit, OBD or Demo) with the car's own live battery %, range
 * and outside temperature in their place when the bridge gives them ([LiveCatalog.overlay]).
 */
@Composable
fun rememberCarSignals(): Map<String, Double> {
    val hub by Hub.signals.collectAsState()
    val live = rememberLiveCar()
    return remember(hub, live) { LiveCatalog.overlay(hub, live) }
}

/** Pure text for the live data on the screens (unit-tested). */
object LiveText {
    /** A temperature in °C or °F, [decimals] after the point. */
    fun temp(c: Double, fahrenheit: Boolean, decimals: Int = 0): String =
        if (fahrenheit) String.format(java.util.Locale.ROOT, "%.0f°F", c * 9 / 5 + 32)
        else String.format(java.util.Locale.ROOT, "%.${decimals}f°C", c)

    /**
     * "Outside 4°C · Driver 21.5°C · Passenger 22°C" from what the car reports; null when it reports none of them.
     * Unconfirmed readings are left out of this headline (they show tagged in the climate card).
     */
    fun climateLine(live: Map<String, LiveCarData.Value>, fahrenheit: Boolean): String? {
        fun n(name: String) = live[name]?.takeIf { LiveCatalog.byProp[name]?.unconfirmed == false }?.number
        return listOfNotNull(
            n(LiveCatalog.OUTSIDE)?.let { "Outside ${temp(it, fahrenheit)}" },
            n(LiveCatalog.DRIVER_SET)?.let { "Driver ${temp(it, fahrenheit, 1)}" },
            n(LiveCatalog.PASSENGER_SET)?.let { "Passenger ${temp(it, fahrenheit, 1)}" },
        ).joinToString(" · ").ifEmpty { null }
    }

    /** The driver's set temperature as the car has it, as on the Climate tab: "21.5°", "HI", "LO"; "--°" while it isn't read. */
    fun driverSet(live: Map<String, LiveCarData.Value>, fahrenheit: Boolean): String =
        org.oceanlive.nova.icc.ClimateControl.tempDisplay(org.oceanlive.nova.icc.ClimatePages.tempOf(live[LiveCatalog.DRIVER_SET]?.raw), fahrenheit)

    /** "The car reads 12.6 V · 12 V charge 85%" for the 12 V card; null without either. */
    fun v12Line(live: Map<String, LiveCarData.Value>): String? {
        val volts = live[LiveCatalog.V12_VOLTS]?.takeIf { it.number != null } ?: live[LiveCatalog.V12_AMP]?.takeIf { it.number != null }
        val soc = live[LiveCatalog.V12_SOC]?.takeIf { it.number != null }
        if (volts == null && soc == null) return null
        return "The car reads " + listOfNotNull(volts?.text, soc?.let { "12 V charge ${it.text}" }).joinToString(" · ")
    }

    /**
     * Whether the car is plugged in or charging (the charging card shows then): the cable reads plugged in (raw 2,
     * shown as 1.0; 1 and 0 are not plugged in), or power flows into the battery (+1 kW or more; the power is signed,
     * negative = out). The charging state's codes don't count: what is measured goes first (ChargeWords).
     */
    fun hasCharging(live: Map<String, LiveCarData.Value>): Boolean =
        live[LiveCatalog.CABLE]?.number == 1.0 ||
            (live[LiveCatalog.CHARGE_KW]?.number?.let { it >= org.oceanlive.nova.icc.ChargeStartStop.CHARGING_KW } ?: false)
}

/** "unconfirmed": a value whose meaning or scale hasn't been checked on the car yet. */
@Composable
fun UnconfirmedTag(modifier: Modifier = Modifier) {
    Text("unconfirmed", fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Caption, color = NovaColors.Muted, maxLines = 1,
        modifier = modifier.background(NovaColors.haze(0x1A), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 2.dp))
}

/** One reading as a row: its label, the "unconfirmed" hint when it is a guess, and its value. */
@Composable
fun LiveRow(r: LiveCatalog.Reading, v: LiveCarData.Value?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(r.label, color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Body, modifier = Modifier.weight(1f))
        if (LiveCatalog.marked(r)) UnconfirmedTag(Modifier.padding(horizontal = 8.dp))
        Text(liveNumbers(v?.text ?: LiveCatalog.DASH), color = if (v?.number == null) NovaColors.Dim else NovaColors.Ink, fontFamily = Body,
            fontSize = NovaType.Body, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** The readings of [group] the car has given (nothing when none). */
@Composable
fun LiveRows(group: Group, live: Map<String, LiveCarData.Value>) {
    for ((r, v) in LiveCatalog.present(group, live, !rememberGlassRoof())) LiveRow(r, v)
}

/** A card with one group's readings, titled like the Battery screen's cards; nothing when the car gave none of them. */
@Composable
fun LiveGroupCard(group: Group, live: Map<String, LiveCarData.Value>, modifier: Modifier = Modifier, title: String = group.title) {
    if (LiveCatalog.present(group, live).isEmpty()) return
    GlassCard(modifier) {
        Column {
            Label(title)
            LiveRows(group, live)
        }
    }
}

/** The charging card (Charge screen, Battery): state, power, limit, time left, what has been added. */
@Composable
fun ChargingNowCard(live: Map<String, LiveCarData.Value>, modifier: Modifier = Modifier) {
    if (!LiveText.hasCharging(live)) return
    LiveGroupCard(Group.CHARGING, live, modifier, title = "Charging · from the car")
}

/** A card on the Car screen's side column with the car's windows (as % open) and doors; with [shown] the car from above and what is open on it. */
@Composable
internal fun WindowsDoorsCard(live: Map<String, LiveCarData.Value>, shown: OpenShown, modifier: Modifier = Modifier) {
    val rows = LiveCatalog.present(Group.BODY, live, !rememberGlassRoof())
    if (rows.isEmpty() && !shown.parts.read && shown.wheels.isEmpty()) return
    Column(modifier.fillMaxWidth().glass(rounded(28.dp)).padding(horizontal = 22.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Windows and doors", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Secondary, color = NovaColors.Muted,
            modifier = Modifier.semantics { heading() })
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            // room at its sides for the open doors
            Box(Modifier.width(150.dp), contentAlignment = Alignment.Center) { OpenCar(shown, 84.dp, 188.dp) }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(shown.words, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Lead, color = NovaColors.Ink)
                if (org.oceanlive.nova.OwnerPreview.tellsGuess(org.oceanlive.nova.icc.OpenParts.CONFIRMED)) UnconfirmedTag()
                org.oceanlive.nova.icc.LowTire.words(shown.wheels)?.let { Text(it, fontFamily = Body, fontSize = NovaType.Body, color = NovaColors.Warn) }
            }
        }
        for ((r, v) in rows) LiveRow(r, v)
    }
}

/**
 * Everything the car gives through the bridge, by group, for owners who want it all (Car screen). Folded by default:
 * a tap on the title opens it.
 */
@Composable
fun LiveCarDataCard(live: Map<String, LiveCarData.Value>, modifier: Modifier = Modifier) {
    if (live.isEmpty()) return
    var open by rememberSaveable { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().glass(rounded(28.dp)).padding(horizontal = 22.dp, vertical = 18.dp)) {
        Row(Modifier.fillMaxWidth().press { open = !open }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Live car data", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Lead, color = NovaColors.Ink,
                    modifier = Modifier.semantics { heading() })
                Text("${LiveCatalog.ALL.count { it.listed && live[it.prop] != null }} readings from the car, read-only",
                    fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
            }
            Text(if (open) "Hide" else "Show all", fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Label, color = NovaColors.Cyan)
        }
        if (open) {
            val roof = !rememberGlassRoof()
            for (g in Group.entries) {
                val rows = LiveCatalog.present(g, live, roof)
                if (rows.isEmpty()) continue
                Label(g.title, Modifier.padding(top = 14.dp, bottom = 4.dp))
                for ((r, v) in rows) LiveRow(r, v)
            }
            Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(1.dp).background(NovaColors.haze(0x12)))
            Text("Values marked unconfirmed haven't been checked against the car yet.", fontFamily = Body,
                fontSize = NovaType.Secondary, color = NovaColors.Muted, modifier = Modifier.padding(top = 8.dp))
        }
    }
}
