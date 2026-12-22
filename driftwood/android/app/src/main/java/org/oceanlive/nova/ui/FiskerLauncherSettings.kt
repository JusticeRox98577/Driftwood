package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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

/**
 * Settings, Fisker's launcher (the ICC only): whether Fisker's home app is installed or hidden, and one button for the other
 * state (Remove / Bring back), each behind a confirmation. The work is in icc/FiskerLauncher.kt; the state is read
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

    Text("Hides Fisker's own home app for this profile, so only Driftwood is left, or brings it back. Reversible: " +
        "nothing on the screen's system changes. Needs the vehicle data bridge with SH, Park, and Driftwood as the home screen.",
        color = NovaColors.Muted, fontSize = NovaType.Secondary)
    Text(state?.let { FiskerLauncher.stateText(it) } ?: "Fisker's launcher: checking…", fontSize = NovaType.Body,
        modifier = Modifier.padding(top = 8.dp))
    val cmd = state?.let { FiskerLauncher.commandFor(it) }
    if (cmd != null) {
        val why = FiskerLauncher.gate(cmd, icc = true, parked = parked, driftwoodIsHome = isHome, bridge = bridge)
        if (cmd == FiskerLauncher.Command.REMOVE) {
            for (w in FiskerLauncher.warnings(isHome, org.oceanlive.nova.icc.CarButtonsRunner.enabled(context)))
                Text(w, color = NovaColors.Warn, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 4.dp))
        }
        OutlinedButton(enabled = why == null && !busy, onClick = { confirming = cmd }, modifier = Modifier.padding(top = 6.dp)) {
            Text(FiskerLauncher.buttonText(cmd))
        }
        if (why != null) Text(why, color = NovaColors.Muted, fontSize = NovaType.Secondary)
    }
    // The commands themselves, to run by hand (bridge SH, ADB from a computer, or a shell app): always shown, both ways.
    Text("Commands (run them yourself over ADB or the bridge):", color = NovaColors.Muted, fontSize = NovaType.Secondary,
        modifier = Modifier.padding(top = 10.dp))
    for (c in FiskerLauncher.Command.values()) {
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
    if (busy) Text("Working…", color = NovaColors.Muted, fontSize = NovaType.Secondary)
    if (msg.isNotEmpty()) Text(msg, color = NovaColors.Warn, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 4.dp))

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
                        FiskerLauncher.run(c).also {
                            if (it is FiskerLauncher.Outcome.Done)
                                org.oceanlive.nova.icc.ClimateOverlay.refreshLauncher(app, keepBar = it.command == FiskerLauncher.Command.BRING_BACK)
                        }
                    }
                    msg = FiskerLauncher.message(o)
                    refresh()
                    busy = false
                }
            }) { Text(if (c == FiskerLauncher.Command.REMOVE) "Remove" else "Bring back") } },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text("Cancel") } })
    }
}
