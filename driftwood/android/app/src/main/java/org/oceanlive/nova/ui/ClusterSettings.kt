package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.Prefs
import org.oceanlive.nova.cluster.ClusterConfig
import org.oceanlive.nova.cluster.ClusterDisplay
import org.oceanlive.nova.cluster.Telltale
import org.oceanlive.nova.cluster.Telltales
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.nav.NavAccess
import org.oceanlive.nova.nav.NavNotifications

/**
 * Settings, Driver display: Nova on the cluster or not, units, turn-by-turn access, a preview on this
 * screen, and the warning lights (optional ones switchable; the safety floor locked on).
 */
@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
fun DriverDisplaySettings(prefs: Prefs) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { ClusterConfig.load(context); NavNotifications.checkAccess(context) }
    val present by ClusterDisplay.present.collectAsState()
    val settings by ClusterConfig.settings.collectAsState()
    var on by remember { mutableStateOf(prefs.clusterOn) }

    Group(SettingsSection.DRIVER_DISPLAY) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                RowTitle("Show Driftwood on driver display", fontSize = 20.sp)
                Text(
                    present?.let { "Driver display connected (${it.width} x ${it.height})." }
                        ?: "No driver display connected. With Driftwood Harbor's second video card the car's own cluster shows until Driftwood takes over.",
                    color = NovaColors.Muted, fontSize = NovaType.Secondary,
                )
            }
            NovaSwitch(checked = on, onCheckedChange = { on = it; prefs.clusterOn = it; ClusterDisplay.refresh(context) })
        }
        // A box with several extra screens.
        val displays by ClusterDisplay.all.collectAsState()
        if (displays.size > 1) {
            var chosen by remember(present) { mutableStateOf(prefs.clusterDisplay) }
            RowTitle("Which screen is the driver display", fontSize = NovaType.Body, modifier = Modifier.padding(top = 12.dp))
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.FilterChip(selected = chosen < 0, onClick = { chosen = -1; ClusterDisplay.use(context, null) },
                    label = { Text("Automatic") })
                displays.forEach { d ->
                    androidx.compose.material3.FilterChip(selected = chosen == d.id, onClick = { chosen = d.id; ClusterDisplay.use(context, d) },
                        label = { Text("#${d.id} ${d.name} ${d.width}x${d.height}") })
                }
            }
            Text("The car's own warning lights must stay visible on the driver display. If Driftwood covers them, pick the other screen or turn this off.",
                color = NovaColors.Warn, fontSize = NovaType.Body, modifier = Modifier.padding(top = 6.dp))
        }
        Text(
            "If Driftwood ever stops drawing the driver display, the box switches it back to the car's own cluster by itself. " +
                "The driver display never shows video or other apps; only the reverse camera, in R.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 8.dp),
        )
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            for (u in Units.entries) FilterChip(
                selected = settings.units == u, onClick = { ClusterConfig.setUnits(context, u) },
                label = { Text(if (u == Units.MI) "Miles (mph, Wh/mi)" else "Kilometres (km/h, Wh/km)") },
            )
        }
        NavAccessRow("Turn-by-turn", "The next turn from Google Maps or Waze shows while they navigate.",
            "Shows the next turn from Google Maps or Waze. Driftwood needs notification access to read their directions.")
        Row(Modifier.padding(top = 12.dp)) {
            OutlinedButton(onClick = { ClusterDisplay.preview(context) }) { Text("Preview driver display on this screen") }
        }

        RowTitle("Warning lights", fontSize = 20.sp, modifier = Modifier.padding(top = 18.dp, bottom = 4.dp))
        Text("Lights you switch off here stay off on the driver display. Safety lights can't be switched off.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        for (t in Telltale.entries) LightRow(t, Telltales.enabled(t, settings.disabledLights)) { ClusterConfig.setLight(context, t, it) }
    }
}

/** Notification access for Maps' and Waze's directions (nav/NavGuidance.kt): what it does, and Allow until it is given. */
@Composable
private fun NavAccessRow(title: String, given: String, ask: String) {
    val context = LocalContext.current
    val access by NavNotifications.access.collectAsState()
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f)) {
            RowTitle(title, fontSize = 20.sp)
            Text(
                if (access == NavAccess.GRANTED) "Allowed. $given"
                else "$ask With it, quick settings also lists the notifications of your other apps (on the car only; Settings, Quick settings).",
                color = NovaColors.Muted, fontSize = NovaType.Secondary,
            )
        }
        if (access != NavAccess.GRANTED) OutlinedButton(onClick = { NavNotifications.askForAccess(context) }) { Text("Allow") }
    }
}

/**
 * Settings, Driver display on the Ocean's ICC (no Nova hardware): the units Nova's directions use, and Nova's
 * directions on the car's own driver display.
 */
@Composable
fun IccDriverDisplaySettings(prefs: Prefs, dev: Boolean) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { ClusterConfig.load(context) }
    val settings by ClusterConfig.settings.collectAsState()
    Group(SettingsSection.DRIVER_DISPLAY) {
        Text("The car draws this display itself. Driftwood can add its directions to it, nothing else.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        IccClusterNavRows(prefs, dev)
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            for (u in Units.entries) FilterChip(
                selected = settings.units == u, onClick = { ClusterConfig.setUnits(context, u) },
                label = { Text(if (u == Units.MI) "Miles and feet" else "Kilometres and metres") },
            )
        }
        // not on the driver display here: what Driftwood does while another app guides (NavSession.say)
        NavAccessRow("Google Maps and Waze", "While they guide, Driftwood's voice stays quiet.",
            "Lets Driftwood's voice stay quiet while they guide. Driftwood needs notification access to read their directions.")
    }
}

/**
 * The switch for Nova's turn-by-turn on the car's own driver display (icc/IccClusterNav.kt), its status line and,
 * with Developer options on, the car-test switches for the turn codes.
 */
@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
fun IccClusterNavRows(prefs: Prefs, dev: Boolean) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { org.oceanlive.nova.icc.IccClusterNav.init(context) }
    var on by remember { mutableStateOf(prefs.iccClusterNav) }
    val status by org.oceanlive.nova.icc.IccClusterNav.status.collectAsState()
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f)) {
            RowTitle("Directions on the car's driver display", fontSize = 20.sp)
            Text(if (on) status.line else org.oceanlive.nova.icc.ClusterNavStatus.OFF.line, color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
        NovaSwitch(checked = on, onCheckedChange = { on = it; org.oceanlive.nova.icc.IccClusterNav.setEnabled(context, it) })
    }
    Text(
        "Driftwood shows its directions on the driver display only while a Driftwood trip is running. CarPlay (CoastPlay) and the " +
            "car's own navigation take priority. If CarPlay guides at the same time as a Driftwood trip, end one of them or " +
            "turn this off.",
        color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 6.dp),
    )
    if (dev) {
        var o by remember { mutableStateOf(org.oceanlive.nova.icc.IccClusterNav.options) }
        fun set(n: org.oceanlive.nova.nav.guide.ClusterTurnMap.Options) { o = n; org.oceanlive.nova.icc.IccClusterNav.setOptions(context, n) }
        RowTitle("Car test: turn codes", fontSize = NovaType.Body, modifier = Modifier.padding(top = 10.dp))
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = o.swapUTurn, onClick = { set(o.copy(swapUTurn = !o.swapUTurn)) }, label = { Text("Swap U-turn 25/26") })
            FilterChip(selected = o.swapRoundabout, onClick = { set(o.copy(swapRoundabout = !o.swapRoundabout)) }, label = { Text("Other roundabout direction") })
            FilterChip(selected = o.offRampCodes, onClick = { set(o.copy(offRampCodes = !o.offRampCodes)) }, label = { Text("Exits as 27/28") })
        }
    }
}

@Composable
private fun LightRow(t: Telltale, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        TelltaleIcon(t, 28.dp, glow = false)
        Column(Modifier.weight(1f)) {
            RowTitle(t.label, fontSize = NovaType.Body)
            if (t.mandatory) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(NovaIcon.LOCK, NovaColors.Muted, 14.dp)
                Text("Required for safety", color = NovaColors.Muted, fontSize = NovaType.Secondary)
            }
        }
        // Mandatory lights: a locked, always-on switch (cluster/Telltales.kt MANDATORY).
        NovaSwitch(
            checked = t.mandatory || enabled, enabled = !t.mandatory, onCheckedChange = onChange,
            modifier = Modifier.semantics { if (t.mandatory) contentDescription = "${t.label}: required for safety, always on" },
        )
    }
}
