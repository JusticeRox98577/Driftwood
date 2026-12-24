package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.icc.ScreenAtStart
import org.oceanlive.nova.icc.ScreenAtStartRunner

/**
 * Settings, Car buttons, "Screen at start" (ICC): the centre screen's orientation after every car start or wake
 * (icc/ScreenAtStart.kt). "Leave as is" by default; "Same as last time" follows the last turn made with Home held.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScreenAtStartSettings() {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(ScreenAtStartRunner.mode(context)) }
    val last = remember { ScreenAtStartRunner.last(context) }

    Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        RowTitle("Screen at start", fontSize = NovaType.Body)
        Text("The car turns the centre screen back toward portrait when it starts. Driftwood can turn it to your " +
            "orientation once the car is in Park and the screen has stopped moving (at most two turns per start).",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
    }
    FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (m in ScreenAtStart.Mode.entries) {
            if (m == mode) Button(onClick = {}) { Text(m.label) }
            else OutlinedButton(onClick = { mode = m; ScreenAtStartRunner.setMode(context, m) }) { Text(m.label) }
        }
    }
    if (mode == ScreenAtStart.Mode.LAST)
        Text(last?.let { "Last time: ${it.label}" } ?: "No turn with Home held yet: nothing happens until there is one.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
    // the screen turns one way in left-hand-drive cars and the other in right-hand-drive ones (icc/ScreenRotation.kt)
    Text("Is the picture upside down when the screen lies in landscape?", fontSize = NovaType.Body, modifier = Modifier.padding(top = 12.dp))
    val app = context.applicationContext
    OutlinedButton(onClick = { kotlin.concurrent.thread(isDaemon = true, name = "turn-round") { runCatching { org.oceanlive.nova.icc.ScreenRotator.turnRound(app) } } },
        modifier = Modifier.padding(top = 6.dp)) { Text("Turn it round") }
}
