package org.oceanlive.nova.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.CarProfileModel
import org.oceanlive.nova.icc.DriverPositions
import org.oceanlive.nova.icc.PositionAxis
import org.oceanlive.nova.icc.PositionValues
import org.oceanlive.nova.icc.SteeringAdjustRunner
import org.oceanlive.nova.profile.Profiles

/**
 * The steering wheel's new place is kept for the driver who moved it, by itself: once they are done with it or left its page. A card
 * says so for [UNDO_MS], with a button that leaves the old place as it was (the owner, 2027-01-01). Never for a guest.
 */
internal object WheelSave {
    /** The column has come to rest and says so. */
    const val REST_MS = 900L
    /** So long it can still be called off. */
    const val UNDO_MS = 6_000L
    private val WHEEL = listOf(PositionAxis.TILT, PositionAxis.REACH)

    /** Who drove as it was moved by hand; null: it wasn't, or it is dealt with. It is kept for nobody else. */
    var movedBy by mutableStateOf<String?>(null)
    /** The page that compares a driver's places is open (ui/DriverPositionGuide.kt): that one saves by itself. */
    var elsewhere by mutableStateOf(false)

    /** [at] goes to the driver [id] at [until] (elapsed realtime). Here, so that it does also where Driftwood's other screen takes over. */
    data class Saving(val id: String, val at: PositionValues, val until: Long)
    var saving by mutableStateOf<Saving?>(null)

    /** Pure: whether [now] is worth saving: read in full, and further from what is [saved] than the readings vary. */
    fun asks(saved: PositionValues, now: PositionValues): Boolean = WHEEL.all { it in now } &&
        WHEEL.any { CarProfileModel.seatMatch(saved[it], now[it]) != CarProfileModel.SeatMatch.MATCHES }
}

/** Over every page, so that it is saved also after the wheel's own was left. */
@Composable
internal fun WheelSaveHost(modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val session by SteeringAdjustRunner.session.collectAsState()
    val recall by SteeringAdjustRunner.recallProgress.collectAsState()
    val driver = Profiles.state.collectAsState().value.driver
    val parked = org.oceanlive.nova.car.Driving.parked(org.oceanlive.nova.Hub.state.collectAsState().value.vehicle)
    val saving = WheelSave.saving
    LaunchedEffect(session.active, session.moving, WheelSave.movedBy, WheelSave.elsewhere, driver?.id) {
        // moved again: what counts is where it ends up
        if (session.moving != null) { if (recall == null && WheelSave.movedBy == null) WheelSave.movedBy = driver?.id; WheelSave.saving = null; return@LaunchedEffect }
        val who = WheelSave.movedBy ?: return@LaunchedEffect
        if (WheelSave.elsewhere || driver?.id != who) { WheelSave.movedBy = null; return@LaunchedEffect }
        if (session.active) return@LaunchedEffect             // not done with it yet
        delay(WheelSave.REST_MS)
        val (saved, now) = withContext(Dispatchers.IO) { myWheel(context, who) to DriverPositions.read() }
        if (WheelSave.asks(saved, now)) WheelSave.saving = WheelSave.Saving(who, now, android.os.SystemClock.elapsedRealtime() + WheelSave.UNDO_MS)
        WheelSave.movedBy = null
    }
    LaunchedEffect(saving, driver?.id) {
        val s = saving ?: return@LaunchedEffect
        if (driver?.id != s.id) { WheelSave.saving = null; return@LaunchedEffect }          // somebody else drives now
        delay((s.until - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
        if (WheelSave.saving !== s) return@LaunchedEffect            // called off in this very moment
        // (taking it away ends this very effect, so the rest isn't left to it)
        withContext(kotlinx.coroutines.NonCancellable) { WheelSave.saving = null; toast(saveMyWheel(context, s.id, s.at)) }
    }
    if (driver == null) return
    DropAsk(NovaIcon.WHEEL, Lang.t("Saving the steering wheel position for ${driver.name}"), null, null, modifier, no = "Don't save", show = saving != null && parked,
        onNo = { WheelSave.saving = null })
}
