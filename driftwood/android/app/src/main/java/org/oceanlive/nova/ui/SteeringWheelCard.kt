package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.SteeringAdjust
import org.oceanlive.nova.icc.WheelTarget
import org.oceanlive.nova.icc.CarProfiles
import org.oceanlive.nova.icc.DriveOverlay
import org.oceanlive.nova.icc.DriverPositions
import org.oceanlive.nova.profile.Profiles
import org.oceanlive.nova.icc.SteeringAdjustRunner

/**
 * Car, Controls, "Steering wheel" (ICC only; icc/SteeringAdjust.kt): Adjust opens four buttons that move the wheel up,
 * down, in and out while they are held; the left scroll wheel and pad do the same until Done (not while Fisker's
 * launcher is there: the car gives it those keys). Shown only while the
 * vehicle-data bridge answers (other cars: one cached check every 30 s, nothing else). Park only, never in Demo; ends
 * by itself after 60 s without use, when the gear leaves Park, and when this card or Driftwood's screen is left.
 */
@Composable
fun SteeringWheelCard(save: Boolean = true) { if (!LocalInspectionMode.current) SteeringWheel(named = true, save = save) }

/**
 * The same as a section of Settings, whose name stands over it already: the four buttons are there at once, and the first one held starts
 * the session (the owner, 2027-01-01). It says so while the car's data isn't there.
 */
@Composable
internal fun SteeringWheelControls(guest: Boolean = false) {
    if (!LocalInspectionMode.current) SteeringWheel(named = false, save = !guest)
}

/** [named]: its name is over it, and it isn't there at all without the car's data. [save]: with the key that keeps the wheel's place for who drives. */
@Composable
private fun SteeringWheel(named: Boolean, save: Boolean = true) {
    var snap by remember { mutableStateOf<SteeringAdjustRunner.Snapshot?>(null) }
    val session by SteeringAdjustRunner.session.collectAsState()
    WhileShown {
        while (true) {
            snap = withContext(Dispatchers.IO) { runCatching { SteeringAdjustRunner.snapshot() }.getOrNull() }
            // no bridge: ask again rarely (VhalBridge caches its own answer); with it: the gear only, from memory
            delay(if (snap?.bridgeUp == true) 2_000 else 30_000)
        }
    }
    // leaving the card (another tab) or Driftwood's screen (another app in front) ends the session
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val watch = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) SteeringAdjustRunner.stop(SteeringAdjust.End.LEFT)
        }
        lifecycle.addObserver(watch)
        onDispose {
            lifecycle.removeObserver(watch)
            // Switching to the recall dialog disposes the manual card.
            if (SteeringAdjustRunner.recallProgress.value == null) SteeringAdjustRunner.stop(SteeringAdjust.End.LEFT)
        }
    }
    if (!session.active && !SteeringAdjust.showRow(snap?.bridgeUp)) { if (!named) SettingNote("Driftwood can't reach the car's own readings now"); return }

    val why = snap?.why
    val idle = session.message ?: why ?: SteeringAdjust.INFO
    // where it stands now, kept for who drives (a guest has nothing kept)
    val driver = org.oceanlive.nova.profile.Profiles.state.collectAsState().value.driver?.takeIf { save }
    val context = androidx.compose.ui.platform.LocalContext.current
    val toast = LocalToast.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val rests = session.moving == null && snap != null && why == null
    fun keep(id: String) { WheelSave.movedBy = null; WheelSave.saving = null; scope.launch { toast(saveMyWheel(context, id)) } }

    val here = rememberHere()
    val saved by CarProfiles.profiles.collectAsState()
    val id = driver?.id
    val climate = driver?.climate
    var target by remember(id, climate, saved) { mutableStateOf<WheelTarget?>(null) }
    var away by remember(id, climate, saved) { mutableStateOf(false) }
    var mine by remember(id) { mutableStateOf(false) }
    if (mine) WheelStops { SteeringAdjustRunner.cancelRecall(); mine = false }
    if (!named && id != null && SteeringAdjustRunner.previewAllowed) {
        LaunchedEffect(session.active) { if (!session.active) mine = false }
        WhileShown(id, climate, saved) {
            val goal = withContext(Dispatchers.IO) { WheelTarget.of(myWheel(context, id)) }
            target = goal
            while (goal != null) {
                if (SteeringAdjustRunner.session.value.moving == null) {
                    val live = withContext(Dispatchers.IO) { DriverPositions.read() }
                    away = mayRecallWheel(true, true, snap?.bridgeUp == true, DriverPositions.parked(),
                        SteeringAdjustRunner.demo(), SteeringAdjustRunner.recallProgress.value != null, goal, live)
                }
                delay(1200)
            }
        }
    }
    val parked = org.oceanlive.nova.car.Driving.parked(org.oceanlive.nova.Hub.state.collectAsState().value.vehicle)
    fun move() { scope.launch {
        val goal = target ?: return@launch
        // moved by hand just now: not to be saved, it goes back
        WheelSave.movedBy = null; WheelSave.saving = null
        if (SteeringAdjustRunner.session.value.active) {
            SteeringAdjustRunner.stop(SteeringAdjust.End.DONE)
            withTimeoutOrNull(4_000) { SteeringAdjustRunner.session.first { !it.active } }
            WheelSave.movedBy = null; WheelSave.saving = null
        }
        val floating = DriveOverlay.showing
        val before = saved
        mine = SteeringAdjustRunner.recall(goal) {
            here() && DriveOverlay.showing == floating && Profiles.state.value.driver?.id == id &&
                CarProfiles.profiles.value === before
        }
        if (!mine) toast("Unable to start. Check Park and vehicle data.")
    } }
    // Keep this section mounted under the modal card. Removing a lazy-list row would dispose its stop observer.
    val recalling = SteeringAdjustRunner.recallProgress.collectAsState().value != null
    if (!named) {
        val ready = snap != null && why == null && !recalling
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            (session.message ?: why)?.let { if (Stock.on) StockLine(it) else Text(it, fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted) }
            WheelButtons(session.moving.takeIf { !recalling }, ready, SteeringAdjustRunner::press)
            if (session.active && !recalling) WheelKeysLine()
            WheelProfileActions(driver?.name, rests && !recalling, (rests && parked && away && !recalling).takeIf { target != null }, session.active && !recalling,
                { driver?.let { keep(it.id) } }, ::move) { SteeringAdjustRunner.stop(SteeringAdjust.End.DONE) }
        }
        return
    }
    if (Stock.on && (!session.active || recalling)) {
        val keys: @Composable () -> Unit = {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                StockButton("Adjust", enabled = snap != null && why == null) { SteeringAdjustRunner.start() }
                driver?.let { d -> StockButton("Save for ${d.name}", enabled = rests) { keep(d.id) } }
            }
        }
        StockOption("Steering wheel", idle) { keys() }
        return
    }
    val controls: @Composable () -> Unit = {
        if (session.active && !recalling) {
            Text(SteeringAdjust.ADJUSTING, fontFamily = Body, fontWeight = FontWeight.SemiBold,
                fontSize = NovaType.Label, color = NovaColors.Ink)
            WheelButtons(session.moving, true, SteeringAdjustRunner::hold)
            WheelKeysLine()
            CardButton("Done", "Done adjusting the steering wheel", enabled = true) {
                SteeringAdjustRunner.stop(SteeringAdjust.End.DONE)
            }
        } else {
            CardButton("Adjust", "Adjust the steering wheel", enabled = snap != null && why == null) {
                SteeringAdjustRunner.start()
            }
            Text(idle, fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
        }
        driver?.let { d -> CardButton("Save for ${d.name}", "Save the steering wheel position for ${d.name}", enabled = rests) { keep(d.id) } }
    }
    SideCard("Steering wheel") { controls() }
}

/** Up over Down and In over Out, moving while they are held. */
@Composable
internal fun WheelButtons(moving: SteeringAdjust.Move?, enabled: Boolean, hold: (SteeringAdjust.Move) -> Unit) {
    for (pair in listOf(SteeringAdjust.Move.UP to SteeringAdjust.Move.IN, SteeringAdjust.Move.DOWN to SteeringAdjust.Move.OUT)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (m in pair.toList()) HoldButton(m, moving == m, enabled, hold, Modifier.weight(1f))
        }
    }
}

/** What the wheel's own keys do during a session. */
@Composable
private fun WheelKeysLine() {
    val launcher by org.oceanlive.nova.icc.ClimateOverlay.launcher.collectAsState()
    SteeringAdjust.wheelHint(launcher)?.let { Text(it, fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted) }
}

/**
 * Save, back to the saved place and Done, together; a long translated label wraps onto the next row. [name] null: a guest, who has nothing
 * kept; [moveEnabled] null: nothing is saved yet. After Done a new place is saved by itself (ui/WheelSave.kt).
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun WheelProfileActions(name: String?, saveEnabled: Boolean, moveEnabled: Boolean?, doneEnabled: Boolean, save: () -> Unit, move: () -> Unit, done: () -> Unit) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (name != null) org.oceanlive.nova.ui.kit.Button(save, enabled = saveEnabled) { Text("Save for $name") }
        if (moveEnabled != null) org.oceanlive.nova.ui.kit.Button(move, enabled = moveEnabled) { Text("Move to saved position") }
        org.oceanlive.nova.ui.kit.Button(done, enabled = doneEnabled) { Text("Done") }
    }
}

/**
 * Moves the wheel [move]'s way while it is held. Letting go, sliding off it and the card going away all end it; the
 * page doesn't scroll under the finger. An accessibility service's click is one notch: it can't hold.
 */
@Composable
private fun HoldButton(move: SteeringAdjust.Move, moving: Boolean, enabled: Boolean, hold: (SteeringAdjust.Move) -> Unit, modifier: Modifier) {
    Box(modifier.height(72.dp)
        .pointerInput(move, enabled) {
            if (enabled) awaitEachGesture {
                val finger = awaitFirstDown().also { it.consume() }.id
                hold(move)
                try {
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == finger } ?: break
                        if (!c.pressed || c.isConsumed || c.isOutOfBounds(size, extendedTouchPadding)) break
                        c.consume()
                    }
                } finally { SteeringAdjustRunner.release(move) }
            }
        }
        .background(if (moving) pillFill(true) else NovaColors.haze(if (enabled) 0x1F else 0x0A), rounded(20.dp))
        .semantics(mergeDescendants = true) {
            role = Role.Button
            contentDescription = "Move the steering wheel ${move.label.lowercase()}, hold"
            if (enabled) onClick { if (SteeringAdjustRunner.adjusting) SteeringAdjustRunner.notch(move) else SteeringAdjustRunner.start(); true } else disabled()
        }, contentAlignment = Alignment.Center) {
        Text(move.label, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Label,
            color = if (moving) pillInk(true) else if (enabled) NovaColors.Ink else NovaColors.Dim, maxLines = 1)
    }
}

@Composable
private fun CardButton(text: String, spoken: String, enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(60.dp).press(enabled = enabled, onClick = onClick)
        .background(NovaColors.haze(if (enabled) 0x1F else 0x0A), rounded(20.dp))
        .semantics { contentDescription = spoken }, contentAlignment = Alignment.Center) {
        Text(text, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Label,
            color = if (enabled) NovaColors.Ink else NovaColors.Dim, maxLines = 1)
    }
}
