package org.oceanlive.nova.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import org.oceanlive.nova.icc.RegenLevel

/** Settings, "Regenerative braking": the level Driftwood sets again at every car start, in Park (icc/RegenLevel.kt). */
@Composable
fun RegenSettings() {
    val context = LocalContext.current
    val regen = RegenLevel
    val levels = remember { regen.LEVELS.toList() + regen.DISABLED }
    var level by remember { mutableStateOf(regen.savedLevel(context)) }
    val car by regen.state.collectAsState()
    LaunchedEffect(Unit) { regen.refresh(context, apply = false) }
    Group("Regenerative braking") {
        SettingPick("Level at start", levels.map { regen.label(it) }, levels.indexOf(level), line = "The car goes back to High at every start") { picked ->
            level = levels[picked]
            regen.save(context, level)
            regen.refresh(context, apply = true)
        }
        SettingNote("Driftwood sets your level again at every start, in Park. If you drive off at once, it waits for the next time you park.",
            line = "Set again at every start, in Park")
        car.current?.let { SettingStatus("The car is on ${regen.label(it)}") }
        when (car.said) {
            RegenLevel.Said.REFUSED -> SettingStatus("Not sent yet: waiting for Park")
            RegenLevel.Said.NOT_TAKEN -> SettingStatus("Sent, but the car kept its own level")
            else -> Unit
        }
    }
}
