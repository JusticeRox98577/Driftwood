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
import org.oceanlive.nova.icc.CarKeys
import kotlinx.coroutines.launch

/**
 * Settings, Car buttons (the ICC): the car's hardware buttons that Driftwood now handles. Two kinds:
 *  - keys Android receives (icc/CarKeys.kt: the volume roller, the left scroll wheel, the wheel presses), handled in
 *    Driftwood's screens and, with the "Driftwood car keys" accessibility service on, over any app;
 *  - buttons read as properties (icc/CarButtons.kt: the temperature and fan rockers, Home, the wheel pads), each
 *    shown live while pressed.
 * Learn mode shows the last key or button seen and lets the owner give it any action (Nothing included). Saved as it
 * changes; the poller and the key handling pick it up at once.
 */
@Composable
fun CarButtonsSettings() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(CarButtonsRunner.enabled(context)) }
    var cfg by remember { mutableStateOf(CarButtonsRunner.load(context)) }
    var keys by remember { mutableStateOf(CarButtonsRunner.loadKeys(context)) }
    val held by CarButtonsRunner.held.collectAsState()
    val last by CarButtonsRunner.last.collectAsState()
    val status by CarButtonsRunner.status.collectAsState()
    val seen by CarButtonsRunner.seen.collectAsState()
    var learning by remember { mutableStateOf(false) }
    var service by remember { mutableStateOf(org.oceanlive.nova.icc.CarKeysService.switchedOn(context)) }
    var serviceMsg by remember { mutableStateOf("") }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    fun save(c: CarButtons.Config) { cfg = c; CarButtonsRunner.save(context, c) }
    fun saveKeys(k: CarKeys.Config) { keys = k; CarButtonsRunner.saveKeys(context, k) }
    val actions = CarButtons.PUSH_CHOICES

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Use the car's buttons", fontSize = NovaType.Body)
            Text("The volume roller and the steering-wheel scroll wheel (keys), and temperature, fan and Home under the " +
                "climate display. Temperature and fan use the same controls as the climate strip, in any gear. " +
                "Hold Home in Park to turn the screen. The right wheel's cruise and drive mode buttons are the car's own.",
                color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
        NovaSwitch(checked = on, onCheckedChange = { on = it; CarButtonsRunner.setEnabled(context, it) })
    }
    Text(status + (last?.let { " · last: $it" } ?: ""), color = NovaColors.Muted, fontSize = NovaType.Secondary,
        modifier = Modifier.padding(top = 6.dp))

    // ---- the car keys service ----
    Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(14.dp).background(if (service) NovaColors.Cyan else NovaColors.Muted.copy(alpha = .25f), CircleShape))
        Column(Modifier.weight(1f)) {
            Text("Keys over other apps: " + if (service) "on" else "off", fontSize = NovaType.Body)
            Text(if (service) "The \"Driftwood car keys\" accessibility service is on: the keys work over Spotify, maps and the rest."
                else "Without it the keys work only while Driftwood is in front. Turn on \"Driftwood car keys\" in Android's " +
                    "Accessibility settings, or here through the car's ADB. It only sees key presses and passes every key it isn't given.",
                color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
    }
    if (!service) Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = {
            serviceMsg = "Switching it on…"
            scope.launch {
                val why = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { org.oceanlive.nova.icc.CarKeysService.turnOn(context) }
                service = org.oceanlive.nova.icc.CarKeysService.switchedOn(context)
                serviceMsg = why ?: ""
            }
        }) { Text("Turn on") }
        OutlinedButton(onClick = { org.oceanlive.nova.icc.CarKeysService.openSettings(context) }) { Text("Open Android's settings") }
    }
    if (serviceMsg.isNotEmpty()) Text(serviceMsg, color = NovaColors.Warn, fontSize = NovaType.Secondary)

    // ---- learn mode ----
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Press a button", fontSize = NovaType.Body)
            Text("Learn mode: press any button in the car and give it an action here. A key nobody gave an action is never taken.",
                color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
        NovaSwitch(checked = learning, onCheckedChange = { learning = it })
    }
    if (learning) {
        val s = seen
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(s?.label ?: "Waiting for a press…", fontSize = NovaType.Body, modifier = Modifier.weight(1f))
            when (s) {
                is CarKeys.Seen.Key -> {
                    val now = keys.action(s.code)
                    Choice(now?.label ?: "Not taken", actions.map { it.label }) { k -> saveKeys(keys.with(s.code, actions[k])) }
                }
                is CarKeys.Seen.Prop -> when (s.button.kind) {
                    CarButtons.Kind.PUSH -> Choice((cfg.pushes[s.button] ?: CarButtons.Action.NOTHING).label, actions.map { it.label }) { k ->
                        save(cfg.copy(pushes = cfg.pushes + (s.button to actions[k])))
                    }
                    CarButtons.Kind.ROCKER -> Choice((cfg.rockers[s.button] ?: CarButtons.Rocker.NOTHING).label, CarButtons.ROCKER_CHOICES.map { it.label }) { k ->
                        save(cfg.copy(rockers = cfg.rockers + (s.button to CarButtons.ROCKER_CHOICES[k])))
                    }
                }
                null -> {}
            }
        }
    }

    // ---- keys ----
    Text("Keys", fontSize = NovaType.Body, modifier = Modifier.padding(top = 16.dp))
    for (code in keys.codes()) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(CarKeys.label(code), fontSize = NovaType.Body, modifier = Modifier.weight(1f))
            val now = keys.action(code)
            Choice(now?.label ?: "Not taken", actions.map { it.label }) { k -> saveKeys(keys.with(code, actions[k])) }
        }
    }
    Text("Media next and previous (likely the left pad) go to the app that plays, or to Driftwood's own player while it plays.",
        color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 6.dp))

    // ---- buttons read as properties ----
    Text("Buttons", fontSize = NovaType.Body, modifier = Modifier.padding(top = 16.dp))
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
                    Choice(now.label, actions.map { it.label }) { k ->
                        save(cfg.copy(pushes = cfg.pushes + (b to actions[k])))
                    }
                    if (b == CarButtons.Button.HOME) {
                        val hold = cfg.longs[b] ?: CarButtons.Action.NOTHING
                        Choice("Held: " + hold.label, actions.map { it.label }) { k ->
                            save(cfg.copy(longs = cfg.longs + (b to actions[k])))
                        }
                    }
                }
            }
        }
    }
    Text("A rocker that turns the wrong way round: Flip. Held, temperature, fan and volume repeat. The volume rocker " +
        "and the wheel pads may never light up: the car sends them as keys, or handles them itself.",
        color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 12.dp))
    OutlinedButton(onClick = { save(CarButtons.DEFAULTS); saveKeys(CarKeys.Config()) }, modifier = Modifier.padding(top = 6.dp)) {
        Text("Back to the defaults")
    }
    ButtonLightsSettings()   // the floating buttons' backlight (icc/ButtonLights.kt)
    AmbientLightSettings()   // the cabin's ambient lighting (icc/AmbientLight.kt)
    ScreenAtStartSettings()  // the centre screen's orientation after every start (icc/ScreenAtStart.kt)
}

/** A button showing [current]; a tap opens the [options] list. */
@Composable
private fun Choice(current: String, options: List<String>, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text(current) }
        NovaDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEachIndexed { k, o ->
                DropdownMenuItem(text = { Text(o) }, onClick = { open = false; onPick(k) })
            }
        }
    }
}
