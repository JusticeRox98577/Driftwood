package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.icc.ButtonLights
import org.oceanlive.nova.icc.ButtonLightsRunner
import org.oceanlive.nova.ui.kit.Button

/**
 * Settings, Car buttons, "Button lights" (ICC): the floating buttons' backlight (icc/ButtonLights.kt). On by default at
 * Max (255). Off sends nothing. Saved as it changes; the new level is sent at once.
 */
@Composable
fun ButtonLightsSettings() {
    val context = LocalContext.current
    var s by remember { mutableStateOf(ButtonLightsRunner.load(context)) }
    fun save(x: ButtonLights.Settings) { s = ButtonLights.sanitize(x); ButtonLightsRunner.save(context, s) }

    OnFirst(StockFirst.LIGHTS) { SettingSwitch("Button lights", "The backlight of the floating buttons. Fisker's launcher used to switch these on; Driftwood does now.",
        s.on, { save(s.copy(on = it)) }, Modifier.padding(top = 16.dp), size = NovaType.Body) }
    val out = leftOut(StockFirst.LIGHTS)
    val levels = ButtonLights.Preset.entries
    fun pick(i: Int) { if (levels[i].level != s.level) save(s.copy(level = levels[i].level)) }
    // where the switch stands apart (the first view, the one list's row), the choice has a name of its own
    if (s.on && (out || LocalStockCompact.current)) SettingPick(if (out) "Button lights" else "Brightness", levels.map { it.label }, levels.indexOfFirst { it.level == s.level }, line = "How bright they are", modifier = Modifier.padding(top = 8.dp), onPick = ::pick)
    else if (out) SettingTitle("Button lights", line = "Off now")
    else if (s.on) SettingChoices(levels.map { it.label }, levels.indexOfFirst { it.level == s.level }, Modifier.padding(top = 8.dp), buttons = true, onPick = ::pick)
    if (s.on && ButtonLights.presetOf(s.level) == null) SettingStatus("Level: " + ButtonLights.label(s.level))
}
