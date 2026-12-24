package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.icc.AmbientLight
import org.oceanlive.nova.icc.AmbientLightRunner

/**
 * Settings, Car buttons, "Ambient lighting" (ICC): the cabin's ambient lamps (icc/AmbientLight.kt). On by default at
 * brightness 4 (0..15). Off sends nothing. Saved when the slider is let go; the new brightness is sent at once. Shows
 * what the overhead console reports.
 */
@Composable
fun AmbientLightSettings() {
    val context = LocalContext.current
    var s by remember { mutableStateOf(AmbientLightRunner.load(context)) }
    var drag by remember { mutableStateOf<Float?>(null) }
    val reading by AmbientLightRunner.reading.collectAsState()
    LaunchedEffect(Unit) { AmbientLightRunner.refresh() }
    // CoastPlay may have changed it (SettingsProvider); each send ends in a new reading
    LaunchedEffect(reading) { s = AmbientLightRunner.load(context) }
    fun save(x: AmbientLight.Settings) { s = AmbientLight.sanitize(x); AmbientLightRunner.save(context, s) }

    Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            RowTitle("Ambient lighting", fontSize = NovaType.Body)
            Text("Fisker's launcher used to switch the ambient lighting on; Driftwood does now.",
                color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
        NovaSwitch(checked = s.on, onCheckedChange = { save(s.copy(on = it)) })
    }
    if (s.on) Row(verticalAlignment = Alignment.CenterVertically) {
        val r = AmbientLight.RANGE
        Slider(value = drag ?: s.brightness.toFloat(), onValueChange = { drag = it },
            onValueChangeFinished = { drag?.let { save(s.copy(brightness = Math.round(it))) }; drag = null },
            valueRange = r.first.toFloat()..r.last.toFloat(), steps = r.last - r.first - 1, modifier = Modifier.weight(1f))
        Text("${drag?.let { Math.round(it) } ?: s.brightness}", color = NovaColors.Muted, fontSize = NovaType.Secondary,
            modifier = Modifier.padding(start = 12.dp))
    }
    Text(AmbientLight.describe(reading), color = NovaColors.Muted, fontSize = NovaType.Secondary)
}
