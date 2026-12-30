package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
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

internal fun mayRecallWheel(preview: Boolean, icc: Boolean, bridge: Boolean, parked: Boolean, demo: Boolean,
                            busy: Boolean, target: WheelTarget?, live: PositionValues): Boolean {
    if (!preview || !icc || !bridge || !parked || demo || busy || target == null) return false
    val y = live[PositionAxis.TILT]?.takeIf { it in 0..100 } ?: return false
    val z = live[PositionAxis.REACH]?.takeIf { it in 0..100 } ?: return false
    return kotlin.math.abs(y - target.tilt) > 2 || kotlin.math.abs(z - target.reach) > 2
}

/** The stop control is outside the scrolling position guide. */
@Composable
internal fun WheelProgress(progress: SteeringAdjustRunner.Progress, move: SteeringAdjust.Move?, launcher: FiskerLauncher.State?,
                           stop: () -> Unit) {
    val axis = when (move) {
        SteeringAdjust.Move.UP, SteeringAdjust.Move.DOWN -> "Adjusting tilt"
        SteeringAdjust.Move.IN, SteeringAdjust.Move.OUT -> "Adjusting reach"
        null -> "Checking position…"
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(onClick = stop, modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp)) {
            Text("Stop", fontSize = 26.sp)
        }
        Text(axis, fontSize = 22.sp)
        val c = progress.column
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for ((label, now, saved) in listOf(Triple("Tilt", c.yPos, progress.target.tilt),
                    Triple("Reach", c.zPos, progress.target.reach))) {
                Column(Modifier.weight(1f)) {
                    Text(label, fontSize = 18.sp)
                    Text("Now ${now ?: "—"}", fontSize = 23.sp)
                    Text("Saved $saved", fontSize = 18.sp, color = NovaColors.Muted)
                }
            }
        }
        Text(if (SteeringAdjust.wheelHint(launcher) == SteeringAdjust.WHEEL_HINT)
            "Tap Stop or press a left steering wheel button."
            else "Use Stop on this screen. Wheel buttons may be unavailable.", color = NovaColors.Muted)
    }
}

/** Poll only while the guide is visible and idle. Re-read the selected groups before saving. */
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
    val recall by SteeringAdjustRunner.recallProgress.collectAsState()
    val wheel = remember(profile) { WheelTarget.from(profile) }
    var requested by remember(profile.id) { mutableStateOf(false) }
    val launcher by ClimateOverlay.launcher.collectAsState()
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, profile.id) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) SteeringAdjustRunner.cancelRecall()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            SteeringAdjustRunner.cancelRecall()
        }
    }
    recall?.let { active ->
        NovaAlertDialog(onDismissRequest = { SteeringAdjustRunner.cancelRecall() },
            modifier = Modifier.pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    SteeringAdjustRunner.cancelRecall()
                }
            },
            title = { Text("Steering wheel") },
            text = { WheelProgress(active, steering.moving, launcher) { SteeringAdjustRunner.cancelRecall() } },
            confirmButton = {})
        return
    }
    var parked by remember { mutableStateOf(false) }
    WhileShown(profile.id, busy, steering.active) {
        try {
            while (!busy && !steering.active) {
                val sample = withContext(Dispatchers.IO) { DriverPositions.read() }
                parked = DriverPositions.parked()
                live = if (parked) sample else emptyMap()
                delay(1200)
            }
        } finally { if (!steering.active) live = emptyMap() }
    }
    val onCar = LocalPlatform.current == org.oceanlive.nova.Platform.ICC && !LocalHardware.current
    val offer = mayRecallWheel(SteeringAdjustRunner.previewAllowed, onCar, VhalBridge.availableCached() == true,
        parked, SteeringAdjustRunner.demo(), steering.active || choosing || busy, wheel, live)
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
                if (requested && !steering.active) steering.message?.let { Text(it, fontSize = 18.sp) }
                Text("Adjust the seat and mirrors by hand.", color = NovaColors.Muted)
                if (offer && wheel != null) {
                    Button(onClick = {
                        requested = SteeringAdjustRunner.recall(wheel)
                        error = if (requested) "" else "Unable to start. Check Park and vehicle data."
                    }) { Text("Move wheel to saved position") }
                }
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
                if (onCar && !choosing && wheel != null && (steering.active ||
                    (parked && PositionAxis.REACH in live && PositionAxis.TILT in live))) {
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
