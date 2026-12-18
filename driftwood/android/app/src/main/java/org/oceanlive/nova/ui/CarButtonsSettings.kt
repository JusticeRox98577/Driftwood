package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.icc.CarButtons
import org.oceanlive.nova.icc.CarButtonsRunner

/**
 * Settings, Car buttons (the ICC): the car's hardware buttons that Driftwood now handles (icc/CarButtons.kt). Each
 * button shows live while it is pressed, so the owner can see it working; each one's action is chosen from a short
 * list ("Nothing" included), and each rocker can be flipped (if up and down come out the wrong way round). Saved as it
 * changes; the poller picks it up at once.
 */
@Composable
fun CarButtonsSettings() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(CarButtonsRunner.enabled(context)) }
    var cfg by remember { mutableStateOf(CarButtonsRunner.load(context)) }
    val held by CarButtonsRunner.held.collectAsState()
    val last by CarButtonsRunner.last.collectAsState()
    val status by CarButtonsRunner.status.collectAsState()
    fun save(c: CarButtons.Config) { cfg = c; CarButtonsRunner.save(context, c) }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Use the car's buttons", fontSize = NovaType.Body)
            Text("Temperature, fan, volume and home under the climate display, and the steering-wheel pads. Read " +
                "through the vehicle-data bridge; temperature and fan use the same controls as the climate strip. " +
                "Temperature changes are sent only in Park for now (not yet approved while driving).",
                color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
        NovaSwitch(checked = on, onCheckedChange = { on = it; CarButtonsRunner.setEnabled(context, it) })
    }
    Text(status + (last?.let { " · last: $it" } ?: ""), color = NovaColors.Muted, fontSize = NovaType.Secondary,
        modifier = Modifier.padding(top = 6.dp))

    CarButtons.BUTTONS.forEachIndexed { i, b ->
        val pressed = held and (1 shl i) != 0
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // the live dot: lit while the car reports the button pressed
            Box(Modifier.size(14.dp).background(if (pressed) NovaColors.Cyan else NovaColors.Muted.copy(alpha = .25f), CircleShape))
            Text(b.label, fontSize = NovaType.Body, modifier = Modifier.weight(1f))
            when (b.kind) {
                CarButtons.Kind.ROCKER -> {
                    val now = cfg.rockers[b] ?: CarButtons.Rocker.NOTHING
                    Choice(now.label, CarButtons.ROCKER_CHOICES.map { it.label }) { k ->
                        save(cfg.copy(rockers = cfg.rockers + (b to CarButtons.ROCKER_CHOICES[k])))
                    }
                    val flipped = cfg.isFlipped(b)
                    OutlinedButton(onClick = {
                        save(cfg.copy(flipped = if (flipped) cfg.flipped - b else cfg.flipped + b))
                    }) { Text(if (flipped) "Flipped" else "Flip") }
                }
                CarButtons.Kind.PUSH -> {
                    val now = cfg.pushes[b] ?: CarButtons.Action.NOTHING
                    Choice(now.label, CarButtons.PUSH_CHOICES.map { it.label }) { k ->
                        save(cfg.copy(pushes = cfg.pushes + (b to CarButtons.PUSH_CHOICES[k])))
                    }
                }
            }
        }
    }
    Text("A rocker that turns the wrong way round: Flip. Held, temperature, fan and volume repeat. The volume rocker " +
        "and the left wheel pad may never light up: the car can handle them itself.",
        color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 12.dp))
    OutlinedButton(onClick = { save(CarButtons.DEFAULTS) }, modifier = Modifier.padding(top = 6.dp)) { Text("Back to the defaults") }
}

/** A button showing [current]; a tap opens the [options] list. */
@Composable
private fun Choice(current: String, options: List<String>, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text(current) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEachIndexed { k, o ->
                DropdownMenuItem(text = { Text(o) }, onClick = { open = false; onPick(k) })
            }
        }
    }
}
