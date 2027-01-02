package org.oceanlive.nova.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.DriveOverlay
import org.oceanlive.nova.icc.DriverPositions
import org.oceanlive.nova.icc.PositionAxis
import org.oceanlive.nova.icc.SteeringAdjustRunner
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.WheelTarget
import org.oceanlive.nova.profile.Profiles

/**
 * Another driver than before: the steering wheel goes back to where they saved it, after one tap. Never by itself: it moves
 * toward whoever sits there. In Park only, and only where [SteeringAdjustRunner.previewAllowed].
 */
internal object WheelBack {
    /** Who drove at the last look, a guest too, for as long as Driftwood runs; null: nobody was looked at yet. */
    var seen: String? = null
    /** The wheel is about to move, or moves: nothing else may lie over its Stop. */
    val busyState = kotlinx.coroutines.flow.MutableStateFlow(false)
    var busy: Boolean get() = busyState.value; set(v) { busyState.value = v }
    /** So often the wheel is read before it is left alone: just after the car woke it isn't known yet. */
    const val LOOKS = 5
    const val EVERY_MS = 1_500L

    /** Pure: whether [now] came after somebody else. The one who drives as Driftwood starts didn't. */
    fun another(seen: String?, now: String?, guest: Boolean): Boolean = seen != null && now != null && now != seen && !guest
}

/** Over every page, as the driver is changed from any of them. */
@Composable
internal fun WheelBackHost(modifier: Modifier = Modifier, page: Tab? = null) {
    if (!SteeringAdjustRunner.previewAllowed) return
    val context = LocalContext.current
    val toast = LocalToast.current
    val state by Profiles.state.collectAsState()
    val driver = state.driver
    val active = state.active
    val moving by SteeringAdjustRunner.recallProgress.collectAsState()
    val parked = org.oceanlive.nova.car.Driving.parked(org.oceanlive.nova.Hub.state.collectAsState().value.vehicle)
    var ask by remember(active) { mutableStateOf<WheelTarget?>(null) }
    // Stop is available even during the preflight read.
    var going by remember(active) { mutableStateOf<WheelTarget?>(null) }
    LaunchedEffect(active) {
        val id = active ?: return@LaunchedEffect
        if (WheelBack.another(WheelBack.seen, id, id == org.oceanlive.nova.profile.Profile.GUEST)) for (look in 1..WheelBack.LOOKS) {
            val (target, live) = withContext(Dispatchers.IO) { WheelTarget.of(myWheel(context, id)) to DriverPositions.read() }
            if (target == null) break
            if (mayRecallWheel(true, true, VhalBridge.availableCached() == true, DriverPositions.parked(), SteeringAdjustRunner.demo(),
                    SteeringAdjustRunner.session.value.active, target, live)) { ask = target; break }
            if (PositionAxis.TILT in live && PositionAxis.REACH in live && DriverPositions.parked()) break       // it stands there already
            delay(WheelBack.EVERY_MS)
        }
        WheelBack.seen = id
    }
    val here = rememberHere()
    val camera by org.oceanlive.nova.icc.LiveCamera.open.collectAsState()
    val busy = moving != null || going != null
    androidx.compose.runtime.SideEffect { WheelBack.busy = busy }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { WheelBack.busy = false } }
    if (busy) {
        androidx.compose.runtime.key(page, active) {
            WheelStops { SteeringAdjustRunner.cancelRecall(); going = null }
        }
        if (!parked || camera) {
            LaunchedEffect(Unit) { SteeringAdjustRunner.cancelRecall(); going = null }
            return
        }
        WheelMoving(Modifier) { if (!SteeringAdjustRunner.cancelRecall()) going = null }
    }
    LaunchedEffect(going) {
        val target = going ?: return@LaunchedEffect
        val floating = DriveOverlay.showing
        // saved anew meanwhile (the account's copy came in): not to the old place, and not on to it either
        val cars = org.oceanlive.nova.icc.CarProfiles
        withContext(Dispatchers.IO) { cars.load(context) }
        val saved = cars.profiles.value
        val now = withContext(Dispatchers.IO) { active?.let { WheelTarget.of(myWheel(context, it)) } }
        val started = now != null && now.tilt == target.tilt && now.reach == target.reach && SteeringAdjustRunner.recall(target) {
            going === target && here() && Profiles.state.value.driver?.id == active && DriveOverlay.showing == floating && cars.profiles.value === saved
        }
        if (started) SteeringAdjustRunner.session.first { !it.active }.message?.let { toast(it) }
        else toast("Unable to start. Check Park and vehicle data.")
        going = null
    }
    if (busy) return
    val target = ask ?: return
    if (driver == null || !parked) return
    DropAsk(NovaIcon.WHEEL, Lang.t("Move the steering wheel to where ${driver.name} had it?"), Lang.t(WHEEL_CLEAR),
        "Move it", modifier, atOnce = true, onNo = { ask = null }) { WheelBack.busy = true; ask = null; going = target }
}
