package org.oceanlive.nova.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.AutoSeatHeat
import org.oceanlive.nova.icc.AutoSeatHeatRunner

/**
 * Settings, "Automatic heated seats" (ICC only; icc/AutoSeatHeat.kt): off by default. Every change is saved at once
 * and used from the next car start.
 */
@Composable
fun AutoSeatHeatSettings() {
    val context = LocalContext.current
    var s by remember { mutableStateOf(AutoSeatHeatRunner.load(context)) }
    val f = remember { AutoSeatHeatRunner.fahrenheit() }
    val live by AutoSeatHeatRunner.status.collectAsState()
    val drive = live ?: remember { AutoSeatHeatRunner.statusNow(context) }
    fun set(n: AutoSeatHeat.Settings) { s = AutoSeatHeat.sanitize(n); AutoSeatHeatRunner.save(context, s) }

    Text("Once per car start, when it's cold outside, Driftwood turns the seat heating on for you. If you change a seat's " +
        "heating yourself (here, on the climate strip, or in the car), Driftwood leaves that seat alone for the rest of " +
        "the drive. Nothing happens without the car's climate bridge.", color = NovaColors.Muted, fontSize = NovaType.Secondary)
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Automatic heated seats", fontSize = 20.sp, modifier = Modifier.weight(1f))
        NovaSwitch(checked = s.on, onCheckedChange = { set(s.copy(on = it)) })
    }
    if (!s.on) {
        Text("A driver profile (Climate, Driver profiles) can switch it on for its driver.", color = NovaColors.Muted,
            fontSize = NovaType.Label, modifier = Modifier.padding(top = 4.dp))
    }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Turn on below", fontWeight = FontWeight.SemiBold, modifier = Modifier.width(190.dp))
        OutlinedButton(onClick = { set(s.copy(belowC = AutoSeatHeat.stepBelow(s.belowC, -1, f))) }) { Text("−") }
        Text(AutoSeatHeat.shownText(s.belowC, f) + " outside", fontSize = 18.sp, modifier = Modifier.padding(horizontal = 14.dp))
        OutlinedButton(onClick = { set(s.copy(belowC = AutoSeatHeat.stepBelow(s.belowC, 1, f))) }) { Text("+") }
    }
    Choice("Driver seat", AutoSeatHeat.LEVELS.map { it to "Level $it" }, s.driverLevel) { set(s.copy(driverLevel = it)) }
    Choice("Passenger seat", AutoSeatHeat.Passenger.entries.map { it to it.label }, s.passenger) { set(s.copy(passenger = it)) }
    if (s.passenger == AutoSeatHeat.Passenger.OCCUPIED) {
        var seen by remember { mutableStateOf<Boolean?>(null) }
        var read by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            while (true) {
                seen = withContext(Dispatchers.IO) { AutoSeatHeatRunner.readOccupied() }
                read = true
                delay(10_000)
            }
        }
        Text("The passenger seat sensor (the seat belt reminder) reads: " + when {
            !read -> "…"
            seen == true -> "someone in the seat"
            seen == false -> "nobody"
            else -> "no reading (then the passenger seat isn't heated)"
        } + ". Not yet checked on the car: if it's wrong, choose Off or Same as driver.",
            color = NovaColors.Muted, fontSize = NovaType.Label, modifier = Modifier.padding(top = 4.dp))
    }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Also heat the steering wheel", fontSize = NovaType.Secondary)
            Text("Only when the car reads it as off.", color = NovaColors.Muted, fontSize = NovaType.Label)
        }
        NovaSwitch(checked = s.wheel, onCheckedChange = { set(s.copy(wheel = it)) })
    }
    Choice("Step down", AutoSeatHeat.StepDown.entries.map { it to it.label }, s.stepDown) { set(s.copy(stepDown = it)) }
    if (s.stepDown == AutoSeatHeat.StepDown.STANDARD) {
        Text("Like Tesla: your level for 10 minutes, then 2, then 1 after 20 minutes, off after 30 (the wheel too).",
            color = NovaColors.Muted, fontSize = NovaType.Label, modifier = Modifier.padding(top = 4.dp))
    }
    drive?.let { Text(it, color = NovaColors.Muted, fontSize = NovaType.Label, modifier = Modifier.padding(top = 8.dp)) }
}

@Composable
private fun <T> Choice(label: String, options: List<Pair<T, String>>, current: T, set: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(190.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((v, text) in options) {
                if (current == v) Button(onClick = { set(v) }) { Text(text) } else OutlinedButton(onClick = { set(v) }) { Text(text) }
            }
        }
    }
}
