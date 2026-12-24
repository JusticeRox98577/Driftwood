package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.icc.ButtonLights
import org.oceanlive.nova.icc.ButtonLightsRunner

/**
 * Settings, Car buttons, "Button lights" (ICC): the floating buttons' backlight (icc/ButtonLights.kt). On by default at
 * Max (255). Off sends nothing. Saved as it changes; the new level is sent at once.
 */
@Composable
fun ButtonLightsSettings() {
    val context = LocalContext.current
    var s by remember { mutableStateOf(ButtonLightsRunner.load(context)) }
    fun save(x: ButtonLights.Settings) { s = ButtonLights.sanitize(x); ButtonLightsRunner.save(context, s) }

    Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            RowTitle("Button lights", fontSize = NovaType.Body)
            Text("The backlight of the floating buttons. Fisker's launcher used to switch these on; Driftwood does now.",
                color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
        NovaSwitch(checked = s.on, onCheckedChange = { save(s.copy(on = it)) })
    }
    if (s.on) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (p in ButtonLights.Preset.entries) {
            if (s.level == p.level) Button(onClick = {}) { Text(p.label) }
            else OutlinedButton(onClick = { save(s.copy(level = p.level)) }) { Text(p.label) }
        }
    }
    if (s.on && ButtonLights.presetOf(s.level) == null)
        Text("Level: " + ButtonLights.label(s.level), color = NovaColors.Muted, fontSize = NovaType.Secondary)
}
