package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.oceanlive.nova.icc.*
import org.oceanlive.nova.icc.CarProfileModel.Profile
import org.oceanlive.nova.ui.kit.*

/** Read only while this page is visible. Save re-reads the selected axes before committing. */
@Composable
internal fun DriverPositionGuide(profile: Profile, close: () -> Unit, save: suspend (Profile) -> String?) {
    val scope = rememberCoroutineScope()
    val target = remember(profile) { DriverPositions.saved(profile) }
    var live by remember { mutableStateOf<PositionValues>(emptyMap()) }
    var selection by remember { mutableStateOf(PositionGroup.values().toSet()) }
    var choosing by remember { mutableStateOf(target.isEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val steering by SteeringAdjustRunner.session.collectAsState()
    var parked by remember { mutableStateOf(false) }
    WhileShown(profile.id, busy) {
        try {
            while (!busy) {
                val sample = withContext(Dispatchers.IO) { DriverPositions.read() }
                parked = DriverPositions.parked()
                live = if (parked) sample else emptyMap()
                delay(1200)
            }
        } finally { live = emptyMap() }
    }
    val matched = target.count { (a, v) -> CarProfileModel.seatMatch(v, live[a]) == CarProfileModel.SeatMatch.MATCHES }
    NovaAlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text("Positions · ${profile.name}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(when {
                    busy -> "Checking positions…"
                    !parked -> "Waiting for Park and zero speed"
                    live.isEmpty() -> "Waiting for position readings"
                    choosing -> "Save selected groups. Other positions stay unchanged."
                    else -> "$matched of ${target.size} within 2 units"
                }, fontSize = 18.sp)
                Text("Use the car’s controls to adjust. No automatic movement.", color = NovaColors.Muted)
                for (group in PositionGroup.values()) {
                    val axes = DriverPositions.axes.filter { it.group == group }
                    if (!choosing && axes.none { it in target }) continue
                    Row(Modifier.padding(top = 14.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        if (choosing) Checkbox(group in selection, { on ->
                            selection = if (on) selection + group else selection - group
                        }, enabled = !busy)
                        Text(group.label, fontSize = 20.sp)
                    }
                    Row(Modifier.fillMaxWidth()) {
                        for (a in axes) Column(Modifier.weight(1f)) {
                            val now = live[a]
                            val saved = target[a]
                            val match = CarProfileModel.seatMatch(saved, now)
                            Text(a.label, color = NovaColors.Muted)
                            Text("Now ${now ?: "—"}", fontSize = 18.sp)
                            Text("Saved ${saved ?: "—"}")
                            Text(when (match) {
                                CarProfileModel.SeatMatch.MATCHES -> "Match"
                                CarProfileModel.SeatMatch.DIFFERS -> "Δ %+d".format(saved!!.toLong() - now!!)
                                else -> "—"
                            }, color = if (match == CarProfileModel.SeatMatch.DIFFERS) NovaColors.Warn else NovaColors.Muted)
                        }
                    }
                }
                if (parked && !choosing && PositionAxis.REACH in target && PositionAxis.TILT in target &&
                    PositionAxis.REACH in live && PositionAxis.TILT in live &&
                    LocalPlatform.current == org.oceanlive.nova.Platform.ICC && !LocalHardware.current) {
                    SteeringWheelCard()
                }
                if (error.isNotEmpty()) Text(error, color = NovaColors.Warn)
            }
        }, confirmButton = {
            if (!choosing) Button(enabled = !steering.active, onClick = { choosing = true }) { Text("Update…") }
            else Button(enabled = !busy && parked && DriverPositions.update(profile, selection, live) != null, onClick = {
                busy = true
                val groups = selection
                scope.launch {
                    try {
                        val fresh = withContext(Dispatchers.IO) { DriverPositions.read() }
                        val updated = DriverPositions.update(profile, groups, fresh)
                        if (updated == null || !DriverPositions.parked()) error = "Readings unavailable. Nothing saved."
                        else {
                            val problem = save(updated)
                            if (problem == null) close() else error = problem
                        }
                    } finally { busy = false }
                }
            }) { Text("Save positions") }
        }, dismissButton = { TextButton(onClick = { if (!busy) close() }) { Text("Close") } })
}
