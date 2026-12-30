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

/** Settings, Car buttons, "Button lights" (ICC): the floating buttons' backlight (icc/ButtonLights.kt). On by default at Max (255). Off sends nothing. */
@Composable
fun ButtonLightsSettings() = OnFirst(StockFirst.LIGHTS) { OneLine("Button lights", Modifier.padding(top = 16.dp), line = "Light behind the floating buttons") { ButtonLightsButton() } }

/** Off, or how bright. Saved as it changes; the new level is sent at once. A level that is none of these (an older choice) is said as it is. */
@Composable
internal fun ButtonLightsButton() {
    val context = LocalContext.current
    var s by remember { mutableStateOf(ButtonLightsRunner.load(context)) }
    val levels = ButtonLights.Preset.entries
    val at = levels.indexOfFirst { it.level == s.level }
    DropButton("Button lights", listOf("Off") + levels.map { it.label } + listOfNotNull(ButtonLights.label(s.level).takeIf { at < 0 }), if (!s.on) 0 else if (at < 0) levels.size + 1 else at + 1) { i ->
        val level = levels.getOrNull(i - 1)?.level ?: s.level
        s = ButtonLights.sanitize(s.copy(on = i > 0, level = level)); ButtonLightsRunner.save(context, s)
    }
}
