package org.oceanlive.nova.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.ClimateControl
import org.oceanlive.nova.icc.ClimateControl.Control
import org.oceanlive.nova.icc.VhalBridge

/**
 * Direct climate controls (icc/ClimateControl.kt) for cars with the owner's VHAL bridge: each tap is sent the way
 * Fisker's own climate service sends it. Toggles are buttons (a second tap turns them off); with [live] (the car's
 * readings, icc/LiveData.kt) each shows the state the car reports, and seat heat and fan show the car's level.
 */
@Composable
fun ClimateControlsPanel(modifier: Modifier = Modifier, live: Map<String, org.oceanlive.nova.icc.LiveCarData.Value> = emptyMap()) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var flash by remember { mutableStateOf<Control?>(null) }
    val levels = remember { mutableStateMapOf<Control, Int>() }   // the last level sent from here (not read back)
    LaunchedEffect(flash) { if (flash != null) { delay(500); flash = null } }
    // the car's own state for each control (icc/LiveData.kt, read through the bridge); null when it isn't known, or when
    // the reading is still unconfirmed (then the tile shows the last level sent, and the reading shows tagged in the card)
    fun state(c: Control): org.oceanlive.nova.icc.LiveCarData.Value? =
        org.oceanlive.nova.icc.LiveCatalog.CLIMATE_STATUS[c]?.takeIf { org.oceanlive.nova.icc.LiveCatalog.byProp[it]?.unconfirmed == false }
            ?.let { live[it] }?.takeIf { it.number != null }

    fun send(c: Control, value: Int) {
        if (busy) return
        busy = true; flash = c; msg = ""
        scope.launch {
            val r = withContext(Dispatchers.IO) { VhalBridge.writeClimate(c, value) }
            if (r is VhalBridge.Result.Err) msg = "${c.label}: ${r.message}" else if (!c.toggle) levels[c] = value
            busy = false
        }
    }

    Column(modifier) {
        LazyVerticalGrid(GridCells.Adaptive(200.dp), Modifier.fillMaxWidth().height(260.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(ClimateControl.TOGGLES) { c ->
                val st = state(c)
                val on = flash == c || st?.number == 1.0
                Column(
                    Modifier.fillMaxWidth().height(110.dp)
                        .glass(rounded(24.dp), if (on) LitFill else CardFill).litEdge(on, rounded(24.dp))
                        .press { send(c, 1) }.padding(18.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(c.label, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, color = NovaColors.Ink)
                    Text(st?.let { "${it.text} · tap to turn ${if (it.number == 1.0) "off" else "on"}" } ?: "Tap to turn on or off",
                        fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
                }
            }
        }
        // the level the car reports when it is known, else the last one sent from here
        fun level(c: Control) = state(c)?.number?.toInt() ?: levels[c]
        LevelRow(Control.DRIVER_SEAT_HEAT, listOf(0 to "Off", 1 to "1", 2 to "2", 3 to "3"), level(Control.DRIVER_SEAT_HEAT), ::send)
        LevelRow(Control.PASSENGER_SEAT_HEAT, listOf(0 to "Off", 1 to "1", 2 to "2", 3 to "3"), level(Control.PASSENGER_SEAT_HEAT), ::send)
        LevelRow(Control.FAN, (1..7).map { it to "$it" }, level(Control.FAN), ::send)
        if (msg.isNotEmpty()) Text(msg, fontFamily = Body, fontSize = NovaType.Label, color = NovaColors.Warn,
            modifier = Modifier.padding(top = 10.dp))
    }
}

@Composable
private fun LevelRow(c: Control, options: List<Pair<Int, String>>, current: Int?, send: (Control, Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(c.label, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, color = NovaColors.Ink,
            modifier = Modifier.width(220.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((v, label) in options) {
                if (current == v) Button(onClick = { send(c, v) }) { Text(label) }
                else OutlinedButton(onClick = { send(c, v) }) { Text(label) }
            }
        }
    }
}
