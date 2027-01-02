package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.input.pointer.pointerInput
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

/** While the wheel goes to its saved place: that it does, and Stop. How it gets there is nobody's business (the owner, 2027-01-01). */
@Composable
internal fun WheelProgress(stop: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
        Text("Adjusting steering wheel", fontSize = 32.sp, modifier = Modifier.padding(vertical = 14.dp))
        Button(onClick = stop, modifier = Modifier.fillMaxWidth().heightIn(min = 130.dp)) { Text("Stop", fontSize = 36.sp) }
    }
}

/** Leaving the page the wheel is moved from stops it: [stop], also where it was only about to move. */
@Composable
internal fun WheelStops(stop: () -> Unit = { SteeringAdjustRunner.cancelRecall() }) {
    val end by rememberUpdatedState(stop)
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) end()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            end()
        }
    }
}

internal const val WHEEL_CLEAR = "Keep your hands and legs clear. Tap Stop to stop the wheel."

/** The one Stop card lives above both hosts, outside every scrolling page and dialog. */
@Composable
internal fun WheelMoving(modifier: Modifier, stop: () -> Unit) {
    Box(Modifier.fillMaxSize().overPanel().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .45f))
        .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } })
    Box(modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
        DropCard(Modifier.fillMaxWidth(.8f).overPanel()) { WheelProgress(stop) }
    }
}

/** Poll only while the guide is visible and idle. Re-read the selected groups before saving. */
@Composable
internal fun DriverPositionGuide(profile: Profile, close: () -> Unit, save: suspend (Profile) -> String?) {
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) { WheelSave.elsewhere = true; onDispose { WheelSave.elsewhere = false; WheelSave.movedBy = null } }
    val target = remember(profile) { DriverPositions.saved(profile) }
    var live by remember { mutableStateOf<PositionValues>(emptyMap()) }
    var selection by remember { mutableStateOf(PositionGroup.values().toSet()) }
    var choosing by remember { mutableStateOf(target.isEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val steering by SteeringAdjustRunner.session.collectAsState()
    val wheel = remember(profile) { WheelTarget.from(profile) }
    var requested by remember(profile.id) { mutableStateOf(false) }
    val here = rememberHere()
    val driver = org.oceanlive.nova.profile.Profiles.state.collectAsState().value.active
    if (requested) WheelStops()
    if (SteeringAdjustRunner.recallProgress.collectAsState().value != null) return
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
                        val floating = DriveOverlay.showing
                        val saved = CarProfiles.profiles.value
                        requested = SteeringAdjustRunner.recall(wheel) {
                            here() && driver == org.oceanlive.nova.profile.Profiles.state.value.active &&
                                DriveOverlay.showing == floating && CarProfiles.profiles.value === saved
                        }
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
                    SteeringWheelCard(save = false)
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
