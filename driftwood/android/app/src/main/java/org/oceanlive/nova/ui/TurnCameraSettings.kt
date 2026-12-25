package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.icc.DrivingCameras
import org.oceanlive.nova.icc.TurnCamera

/** Pure: the words of "Side camera with the turn signal" (icc/TurnCamera.kt). */
internal object TurnCameraText {
    const val LINE = "Signal below 14 km/h (9 mph) and that side's camera opens"
    /** When it closes, where [WHAT] isn't shown. */
    const val ENDS = "It closes 2 seconds after the signal, and above 16 km/h (10 mph)."
    const val WHAT = "Signal left or right below 14 km/h (9 mph) and that side's camera opens over Driftwood. " + ENDS +
        " Close it yourself and it stays closed until you signal again."
    const val NOT = "Not in Park or reverse, not with the hazard lights, not over another app, and not during a phone call: the car mutes the " +
        "call while a camera is open."
    const val AID = "A parking aid, not a blind-spot camera. Look around the car yourself too."
    /** As long as no car has shown it: with the one thing to look at. */
    const val NEW = "${OwnerPreview.NEW}. Check once, on an empty lot, that the rear camera still comes at once in reverse. If not, turn this off."
    fun last(line: String): String = "Last signal, $line"

    // ---- "Side cameras while driving" (icc/DrivingCameras.kt): the switch itself, and what it changes in the lines above ----

    const val DRIVING_LINE = "Left and Right work at any forward speed, by hand and with the signal"
    const val DRIVING_WHAT = "Left and Right also open above 14 km/h (9 mph): by hand for 30 seconds at most, with the signal for 15."
    /** The one known risk: before anything else under the switch. */
    const val DRIVING_RISK = "The computer that makes this picture also runs the car's emergency braking. Nobody knows yet whether it brakes as quickly with the picture up, and Driftwood can't tell."
    const val DRIVING_UNTRIED = "Not tried at speed yet: start on an empty road, with somebody beside you who looks at the screen."
    const val DRIVING_MIRRORS = "Mirrors and a look over your shoulder first. Cars further away can look different in the picture or be missing."
    const val DRIVING_GUARD = "If the car reports a change in its brakes or driver assistance meanwhile, the picture closes and this may turn itself off."

    fun line(driving: Boolean): String = if (driving) "Signal, and that side's camera opens, while you drive too" else LINE
    fun ends(driving: Boolean): String = if (driving) "It closes 2 seconds after the signal, and while you drive after 15 seconds at the latest." else ENDS
    fun what(driving: Boolean): String = if (driving) WHAT.replace(" below 14 km/h (9 mph)", "").replace(ENDS, ends(true)) else WHAT
}

/** The section, in the looks that fold theirs and in OV Oops' one list. */
@Composable
internal fun TurnCameraSettings() {
    val context = LocalContext.current
    val on by TurnCamera.on(context).collectAsState()
    val driving by DrivingCameras.on.collectAsState()
    SettingSwitch("Open that side when I signal", TurnCameraText.what(driving), on, { TurnCamera.set(context, it) }, line = TurnCameraText.line(driving))
    // OV Oops leaves the long text out, in its one list too
    if (Stock.on) SettingStatus(TurnCameraText.ends(driving), Modifier.padding(top = 8.dp))
    TurnCameraWords(on, Modifier.padding(top = 8.dp))
    DrivingCamerasSettings()
}

/** The switch as one option of OV Oops' settings page. */
@Composable
internal fun TurnCameraSwitch() {
    val context = LocalContext.current
    val on by TurnCamera.on(context).collectAsState()
    val driving by DrivingCameras.on.collectAsState()
    Column(Modifier.fillMaxWidth()) {
        StockSwitch(on, { TurnCamera.set(context, it) }, Modifier.semantics { contentDescription = TurnCamera.TITLE })
        SettingStatus(TurnCameraText.ends(driving))
        TurnCameraWords(on)
        DrivingCamerasSettings()
    }
}

/** "Side cameras while driving", under the turn signal's: only on the owner's car. It says too why it went off by itself, didn't go on, or waits. */
@Composable
private fun DrivingCamerasSettings() {
    if (!DrivingCameras.offeredHere) return
    val context = LocalContext.current
    LaunchedEffect(Unit) { DrivingCameras.load(context) }
    val on by DrivingCameras.on.collectAsState()
    val shut by DrivingCameras.shut.collectAsState()
    val answer by DrivingCameras.answer.collectAsState()
    val waits by DrivingCameras.waits.collectAsState()
    val gap = Modifier.padding(top = 8.dp)
    SettingSwitch(DrivingCameras.TITLE, TurnCameraText.DRIVING_WHAT, on, { DrivingCameras.set(context, it) }, Modifier.padding(top = 24.dp), line = TurnCameraText.DRIVING_LINE)
    SettingStatus(TurnCameraText.DRIVING_RISK, gap, NovaColors.Ink)
    for (t in listOfNotNull(shut, answer, waits)) SettingStatus(t, gap, NovaColors.Warn)
    for (t in listOf(TurnCameraText.DRIVING_UNTRIED, TurnCameraText.DRIVING_MIRRORS, TurnCameraText.DRIVING_GUARD)) SettingStatus(t, gap)
}

/** When it doesn't open, what it is, and what the last signal did. */
@Composable
private fun TurnCameraWords(on: Boolean, modifier: Modifier = Modifier) {
    val last by TurnCamera.last.collectAsState()
    SettingStatus(TurnCameraText.NOT, modifier)
    SettingStatus(TurnCameraText.AID, modifier)
    if (!TurnCamera.CONFIRMED) SettingStatus(TurnCameraText.NEW, modifier)
    last?.takeIf { on }?.let { SettingStatus(TurnCameraText.last(it), modifier, NovaColors.Ink) }
}
