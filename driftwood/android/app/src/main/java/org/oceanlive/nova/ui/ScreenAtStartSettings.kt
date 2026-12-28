package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.ScreenAtStart
import org.oceanlive.nova.icc.ScreenAtStartRunner
import org.oceanlive.nova.icc.ScreenRotator
import org.oceanlive.nova.ui.kit.OutlinedButton

/**
 * Settings, Car buttons, "Screen orientation" (ICC): the centre screen's orientation after every car start or wake
 * (icc/ScreenAtStart.kt). "Leave as is" by default; "Same as last time" follows the last turn made with Home held.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScreenAtStartSettings() {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(ScreenAtStartRunner.mode(context)) }
    val last = remember { ScreenAtStartRunner.last(context) }

    if (!Stock.on) Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        SettingTitle("Screen orientation")
        SettingNote("The car turns the centre screen back toward portrait when it starts. Driftwood can turn it to your " +
            "orientation once the car is in Park and the screen has stopped moving (at most two turns per start).")
    }
    val modes = ScreenAtStart.Mode.entries
    fun pick(i: Int) { if (modes[i] != mode) { mode = modes[i]; ScreenAtStartRunner.setMode(context, modes[i]) } }
    // on Stock the first view has the choice; what follows is only here
    if (Stock.on) OnFirst(StockFirst.SCREEN) { SettingPick("Screen orientation", modes.map { it.label }, mode.ordinal, line = "How the screen stands when the car has started", onPick = ::pick) }
    else SettingChoices(modes.map { it.label }, mode.ordinal, Modifier.padding(top = 8.dp), buttons = true, lay = ChoiceRow.FLOW, onPick = ::pick)
    if (mode == ScreenAtStart.Mode.LAST && !leftOut(StockFirst.SCREEN)) SettingStatus(last?.let { "Last time: ${it.label}" } ?: "No turn with Home held yet: nothing happens until there is one.")
    // the screen turns one way in left-hand-drive cars and the other in right-hand-drive ones (icc/ScreenRotation.kt)
    val app = context.applicationContext
    SettingTitle("Picture upside down in landscape?", Modifier.padding(top = 12.dp))
    var round by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) { round = withContext(Dispatchers.IO) { runCatching { ScreenRotator.otherWay(app) }.getOrNull() } }
    OutlinedButton(onClick = {
        kotlin.concurrent.thread(isDaemon = true, name = "turn-round") { runCatching { ScreenRotator.turnRound(app); round = ScreenRotator.otherWay(app) } }
    }, modifier = Modifier.padding(top = 6.dp)) { androidx.compose.material3.Text("Turn it round") }
    // a tap while the screen stands upright shows nothing else, and a second one takes it back
    round?.let { SettingStatus(if (it) "Landscape: turned round" else "Landscape: not turned round", Modifier.padding(top = 6.dp)) }
}
