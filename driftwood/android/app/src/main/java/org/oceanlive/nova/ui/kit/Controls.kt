package org.oceanlive.nova.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.ui.InButton
import org.oceanlive.nova.ui.NovaSwitch
import org.oceanlive.nova.ui.Stock
import org.oceanlive.nova.ui.StockChipBox
import org.oceanlive.nova.ui.StockPill

/*
 * Material's buttons, chips, tick box and slider under their own names, for the sections of Settings: exactly Material's
 * in every look but Stock, and there that look's own: a periwinkle pill, a black pill with a bubble, the bubble
 * switch. A section takes them by importing them from here instead of from material3, and needs nothing else
 * (StockSettingsTest: no section of Settings imports Material's).
 */

@Composable
fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    if (Stock.on) StockPill(onClick, modifier.padding(vertical = 8.dp), true, enabled, content = content)
    else androidx.compose.material3.Button(onClick = onClick, modifier = modifier, enabled = enabled, content = { InButton { content() } })

/** On Stock the same pill as [Button]: an action is an action there. (The grey pill is for Cancel and Back: [TextButton].) */
@Composable
fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    if (Stock.on) StockPill(onClick, modifier.padding(vertical = 8.dp), true, enabled, content = content)
    else androidx.compose.material3.OutlinedButton(onClick = onClick, modifier = modifier, enabled = enabled, content = { InButton { content() } })

/** A second, less important action beside a [Button] (Refresh, Use another): Material's outlined one, on Stock the car's grey pill. */
@Composable
fun SecondButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    if (Stock.on) StockPill(onClick, modifier, false, enabled, content = content)
    else androidx.compose.material3.OutlinedButton(onClick = onClick, modifier = modifier, enabled = enabled, content = { InButton { content() } })

@Composable
fun TextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    if (Stock.on) StockPill(onClick, modifier.padding(vertical = 8.dp), false, enabled, content = content)
    else androidx.compose.material3.TextButton(onClick = onClick, modifier = modifier, enabled = enabled, content = { InButton { content() } })

/** One chip on its own (on or off by itself). A choice of one of several is SettingChoices (ui/Components.kt). */
@Composable
fun FilterChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) =
    if (Stock.on) StockChipBox(selected, onClick, modifier, enabled, label)
    else androidx.compose.material3.FilterChip(selected = selected, onClick = onClick, label = label, modifier = modifier, enabled = enabled)

@Composable
fun Checkbox(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) =
    if (Stock.on) NovaSwitch(checked, onCheckedChange, modifier.padding(end = 16.dp), enabled)
    else androidx.compose.material3.Checkbox(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled)

/** On Stock a thick round track with a big thumb, as its volume and brightness; no marks for the steps. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Slider(
    value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0, onValueChangeFinished: (() -> Unit)? = null,
) = org.oceanlive.nova.ui.AsDriven {
    if (!Stock.on) {
        androidx.compose.material3.Slider(value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled, valueRange = valueRange,
            steps = steps, onValueChangeFinished = onValueChangeFinished)
        return@AsDriven
    }
    val c = Stock.colours
    androidx.compose.material3.Slider(value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled, onValueChangeFinished = onValueChangeFinished,
        interactionSource = remember { MutableInteractionSource() }, steps = steps, valueRange = valueRange,
        thumb = { Box(Modifier.size(34.dp).background(c.ink, CircleShape)) },
        track = { s ->
            val f = ((s.value - s.valueRange.start) / (s.valueRange.endInclusive - s.valueRange.start)).coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth().height(12.dp).background(c.track, CircleShape), contentAlignment = Alignment.CenterStart) {
                Box(Modifier.fillMaxWidth(f).height(12.dp).background(c.on, CircleShape))
            }
        })
}
