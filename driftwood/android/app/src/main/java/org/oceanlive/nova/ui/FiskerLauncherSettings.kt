package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.FiskerLauncher
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.OutlinedButton
import org.oceanlive.nova.ui.kit.TextButton

/** Pure: whether the launcher is off the screen, so that the car may have a screen sleep time it doesn't know. */
internal fun sleepWarning(state: FiskerLauncher.State?): Boolean = state == FiskerLauncher.State.REMOVED || state == FiskerLauncher.State.UNINSTALLED
internal const val SLEEP_WARNING = "Before a factory reset, a Fisker update or bringing it back by hand, set Screen sleep time to one of Fisker's own times. Its launcher may stop with an error at any other."

/**
 * Settings, Fisker's launcher (the ICC only): whether Fisker's home app is installed or hidden, and one button for the other
 * state (Hide / Bring back), each behind a confirmation. The work is in icc/FiskerLauncher.kt; the state is read
 * off the main thread, the command is sent off it, and both buttons need the car known to be in Park.
 */
@Composable
fun FiskerLauncherSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<FiskerLauncher.State?>(null) }
    var isHome by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var confirming by remember { mutableStateOf<FiskerLauncher.Command?>(null) }
    val carParked by rememberParked()
    val demo by org.oceanlive.nova.Demo.on.collectAsState()
    // known Park only (car/Driving: an unknown gear is not Park), never Demo's sample P
    val parked = !demo && carParked

    // whether the vehicle-data bridge answers: without it neither button can work, so they say so before the dialog
    var bridge by remember { mutableStateOf(org.oceanlive.nova.icc.VhalBridge.availableCached() != false) }
    suspend fun refresh() {
        val (s, h) = withContext(Dispatchers.IO) {
            FiskerLauncher.state(context) to org.oceanlive.nova.icc.Setup.novaIsHome(context)
        }
        bridge = withContext(Dispatchers.IO) { org.oceanlive.nova.icc.VhalBridge.available() }
        state = s; isHome = h
    }
    LaunchedEffect(Unit) { refresh() }

    SettingNote("Hides Fisker's own home app for this profile, so only Driftwood is left, or brings it back. Reversible: " +
        "nothing on the screen's system changes. Needs the vehicle data bridge with SH, Park, and Driftwood as the home screen.",
        line = "Reversible. Needs Park and Driftwood as the home screen")
    SettingStatus(state?.let { FiskerLauncher.stateText(it) } ?: "Fisker's launcher: checking…", Modifier.padding(top = 8.dp), NovaColors.Ink, NovaType.Body)
    val cmd = state?.let { FiskerLauncher.commandFor(it) }
    if (cmd != null) {
        val why = FiskerLauncher.gate(cmd, icc = true, parked = parked, driftwoodIsHome = isHome, bridge = bridge)
        if (cmd == FiskerLauncher.Command.REMOVE) {
            for (w in FiskerLauncher.warnings(isHome, org.oceanlive.nova.icc.CarButtonsRunner.enabled(context)))
                SettingStatus(w, Modifier.padding(top = 4.dp), NovaColors.Warn)
        }
        OutlinedButton(enabled = why == null && !busy, onClick = { confirming = cmd }, modifier = Modifier.padding(top = 6.dp)) {
            Text(FiskerLauncher.buttonText(cmd))
        }
        if (why != null) SettingStatus(why)
        // hiding needs Driftwood as the home screen: both ways to make it that, right here
        if (cmd == FiskerLauncher.Command.REMOVE && !isHome) Row(Modifier.padding(top = 6.dp)) {
            OutlinedButton(enabled = parked && !busy, onClick = {
                busy = true; msg = ""
                scope.launch {
                    val app = context.applicationContext
                    val said = withContext(Dispatchers.IO) {
                        org.oceanlive.nova.icc.HomeRecovery.setOwnerChoseFisker(app, false)
                        org.oceanlive.nova.icc.Setup.makeNovaHome(app)
                    }
                    msg = said ?: "Driftwood is the home screen now"
                    refresh()
                    busy = false
                }
            }) { Text("Make Driftwood the home screen") }
            OutlinedButton(enabled = parked && !busy, modifier = Modifier.padding(start = 8.dp), onClick = {
                if (!org.oceanlive.nova.icc.Setup.homeSettings(context)) msg = "Android's list of home apps didn't open"
            }) { Text("Pick it myself") }
        }
    }
    // back from Android's list of home apps: the button above follows the choice
    WhileShown { while (true) { kotlinx.coroutines.delay(2_000); isHome = withContext(Dispatchers.IO) { org.oceanlive.nova.icc.Setup.novaIsHome(context) } } }
    // ---- Pulse Companion: step Driftwood back so a companion app can take over for a while ----
    var pulseActive by remember { mutableStateOf(org.oceanlive.nova.icc.PulseCompanion.active(context)) }
    var pulseStatus by remember { mutableStateOf(org.oceanlive.nova.icc.PulseCompanion.statusText(context)) }
    var pulseConfirm by remember { mutableStateOf(false) }

    Spacer(Modifier.height(16.dp))
    SettingNote("Gives the screen to Fisker's launcher so a companion app (like Pulse) can run as the home. " +
        "Driftwood comes back automatically after ${org.oceanlive.nova.icc.PulseCompanion.DEFAULT_RESTARTS} car restarts.",
        line = "Allow Pulse Companion", whole = true)
    if (pulseStatus.isNotEmpty()) SettingStatus(pulseStatus, Modifier.padding(top = 4.dp))
    if (!pulseActive) {
        // with the companion here the bridge is off, and the gear may not be told: not known to drive is enough, as for the way back
        val here = remember { org.oceanlive.nova.icc.BridgeSetup.companionHere(context) }
        val drives = org.oceanlive.nova.car.Driving.knownDriving(org.oceanlive.nova.Hub.state.collectAsState().value.vehicle)
        val pulseWhy = when {
            here && !demo && !drives -> null
            !parked -> "Needs Park"
            !bridge -> "Needs the vehicle data bridge"
            else -> null
        }
        OutlinedButton(enabled = pulseWhy == null && !busy, onClick = { pulseConfirm = true }, modifier = Modifier.padding(top = 6.dp)) {
            Text("Allow Pulse Companion")
        }
        if (pulseWhy != null) SettingStatus(pulseWhy)
    } else {
        // not only in a known Park: without the bridge, which this mode stops, the gear may not be told
        val driving = org.oceanlive.nova.car.Driving.knownDriving(org.oceanlive.nova.Hub.state.collectAsState().value.vehicle)
        OutlinedButton(enabled = !driving && !demo && !busy, onClick = {
            busy = true; msg = ""
            scope.launch {
                val why = withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                    org.oceanlive.nova.icc.PulseCompanion.disable(context)
                }
                pulseActive = org.oceanlive.nova.icc.PulseCompanion.active(context)
                pulseStatus = org.oceanlive.nova.icc.PulseCompanion.statusText(context)
                refresh()
                busy = false
                msg = why ?: "Driftwood is back"
            }
        }, modifier = Modifier.padding(top = 6.dp)) {
            Text("Bring Driftwood back now")
        }
    }
    if (pulseConfirm) {
        NovaAlertDialog(onDismissRequest = { pulseConfirm = false },
            title = { Text("Allow Pulse Companion") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("This will:\n" +
                        "\u2022 Bring back Fisker's launcher as the home screen\n" +
                        "\u2022 Turn off the bridge's auto-start\n" +
                        "\u2022 Step Driftwood back\n\n" +
                        "Driftwood comes back automatically after ${org.oceanlive.nova.icc.PulseCompanion.DEFAULT_RESTARTS} car restarts, " +
                        "or you can bring it back from Settings.", fontSize = NovaType.Secondary)
                }
            },
            confirmButton = { Button(onClick = {
                pulseConfirm = false
                busy = true; msg = ""
                scope.launch {
                    val err = withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                        org.oceanlive.nova.icc.PulseCompanion.enable(context)
                    }
                    msg = err ?: "Pulse Companion mode is on"
                    pulseActive = org.oceanlive.nova.icc.PulseCompanion.active(context)
                    pulseStatus = org.oceanlive.nova.icc.PulseCompanion.statusText(context)
                    refresh()
                    busy = false
                }
            }) { Text("Allow") } },
            dismissButton = { TextButton(onClick = { pulseConfirm = false }) { Text("Cancel") } })
    }

    // The commands themselves, to run by hand (bridge SH, ADB from a computer, or a shell app): always shown, both ways.
    // On Stock behind a button: words for a computer have no place on that page.
    var commands by remember { mutableStateOf(false) }
    if (Stock.on) StockButton(if (commands) "Hide the commands" else "Commands for a computer", Modifier.padding(top = 20.dp), filled = false) { commands = !commands }
    SettingNote("Commands (run them yourself over ADB or the bridge):", Modifier.padding(top = 10.dp))
    if (!Stock.on || commands) for (c in FiskerLauncher.Command.values()) {
        val line = FiskerLauncher.adbCommand(c)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            Text(line, fontFamily = FontFamily.Monospace, fontSize = NovaType.Secondary, modifier = Modifier.weight(1f))
            TextButton(onClick = {
                val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Fisker launcher command", line))
                msg = "Copied: $line"
            }) { Text("Copy") }
        }
    }
    // only "Bring back" sets the screen sleep time right first (FiskerLauncher.run)
    if (sleepWarning(state)) SettingStatus(SLEEP_WARNING, Modifier.padding(top = 6.dp))
    if (busy) SettingStatus("Working…")
    if (msg.isNotEmpty()) SettingStatus(msg, Modifier.padding(top = 4.dp), NovaColors.Warn)

    confirming?.let { c ->
        NovaAlertDialog(onDismissRequest = { confirming = null },
            title = { Text(FiskerLauncher.confirmTitle(c)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(FiskerLauncher.confirmText(c), fontSize = NovaType.Secondary)
                }
            },
            confirmButton = { Button(onClick = {
                confirming = null
                busy = true; msg = ""
                scope.launch {
                    // Fisker's launcher hidden: its climate bar goes with it, so Driftwood's comes back now if Fisker's
                    // was chosen (icc/ClimateBar.kt). Brought back, Fisker's bar returns after the screen's restart: the
                    // bar on screen stays until then, only Driftwood's defaults that stood in for it step back now.
                    // Together and to the end, also when this page is left before the car answers.
                    val app = context.applicationContext
                    val o = withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                        FiskerLauncher.run(app, c).also {
                            // whatever it answered: one without an answer may have run, and both apps would act on the car's keys
                            org.oceanlive.nova.icc.ClimateOverlay.refreshLauncher(app, keepBar = c == FiskerLauncher.Command.BRING_BACK)
                        }
                    }
                    msg = FiskerLauncher.message(o)
                    refresh()
                    busy = false
                }
            }) { Text(if (c == FiskerLauncher.Command.REMOVE) "Hide" else "Bring back") } },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text("Cancel") } })
    }
}
