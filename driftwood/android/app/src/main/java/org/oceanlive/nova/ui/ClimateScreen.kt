package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.oceanlive.nova.icc.ClimateStrip
import org.oceanlive.nova.icc.ClimateStrip.Button

/**
 * Nova's own climate screen on the Ocean's ICC: big tiles for the climate strip's touch buttons, each pressed
 * for the owner (icc/ClimateStrip.kt); Fisker's strip below shows the result. Nova can't read the climate
 * state on the ICC, so the tiles are buttons, not switches. Temperature and fan are the car's physical buttons.
 */
@Composable
fun ClimateScreen() {
    var flash by remember { mutableStateOf<Button?>(null) }
    var msg by remember { mutableStateOf("") }
    LaunchedEffect(flash) { if (flash != null) { delay(500); flash = null } }
    val context = androidx.compose.ui.platform.LocalContext.current
    val rhd by org.oceanlive.nova.icc.DriveSide.flow(context).collectAsState()
    val link = Triple(Button.LINK, "⇄", "Driver and passenger together")
    val passenger = Triple(Button.PASSENGER_UNLINK, "⇉", "Passenger on their own")
    // The driver's Link tile on the driver's side of its row, the passenger's on theirs.
    val tiles = listOf(
        Triple(Button.AC, "❄", "A/C on or off"),
        Triple(Button.FRONT_DEFROST, "⛆", "Front windscreen"),
        Triple(Button.REAR_DEFROST, "▦", "Rear window"),
    ) + (if (rhd == true) listOf(passenger, link) else listOf(link, passenger)) + Triple(Button.MUTE, "🔇", "Sound on or off")
    // With the owner's VHAL bridge, Driftwood sends climate commands directly (ui/ClimateControls.kt).
    var bridge by remember { mutableStateOf(org.oceanlive.nova.icc.VhalBridge.availableCached()) }
    LaunchedEffect(Unit) {
        bridge = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { org.oceanlive.nova.icc.VhalBridge.available() }
    }
    if (bridge == true) {
        // the car's own climate readings (outside, set temperatures, each control's state), read-only (LiveCar.kt)
        val car = rememberLiveCar()
        val f = cabinFahrenheit()
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Label("Climate")
            LiveText.climateLine(car, f)?.let {
                Text(it, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, color = NovaColors.Ink,
                    modifier = Modifier.padding(top = 10.dp))
            }
            Text(if (car.isEmpty()) "Driftwood sends these to the car directly. Fisker's screen shows the result."
                else "Driftwood sends these to the car directly. Each tile shows what the car reports.", fontFamily = Body,
                fontSize = NovaType.Secondary, color = NovaColors.Muted, modifier = Modifier.padding(top = 10.dp))
            ClimateControlsPanel(Modifier.padding(top = 22.dp), live = car)
            // each driver's climate and seat snapshot (icc/CarProfiles.kt); applying only presses climate controls
            CarProfilesSection(Modifier.fillMaxWidth().padding(top = 22.dp))
            // a calm message on both screens while a pet waits in the car (Park only; ui/DogModeActivity.kt)
            DogModeEntry(Modifier.fillMaxWidth().padding(top = 22.dp))
            LiveGroupCard(org.oceanlive.nova.icc.LiveCatalog.Group.CLIMATE, car, Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 8.dp),
                title = "Climate · from the car")
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Label("Climate")
        Text("Tap a tile: Driftwood presses that button on the strip below the screen.", fontFamily = Body, fontSize = NovaType.Secondary,
            color = NovaColors.Muted, modifier = Modifier.padding(top = 10.dp))
        LazyVerticalGrid(GridCells.Adaptive(260.dp), Modifier.padding(top = 22.dp).weight(1f),
            horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            items(tiles) { (b, glyph, sub) ->
                val on = flash == b
                Column(
                    Modifier.fillMaxWidth().height(190.dp)
                        .glass(rounded(28.dp), if (on) LitFill else CardFill).litEdge(on, rounded(28.dp))
                        .press { flash = b; msg = ""; ClimateStrip.press(b) { e -> msg = e } }
                        .padding(22.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(Modifier.background(Brush.radialGradient(listOf(NovaColors.Cyan.copy(alpha = if (on) .5f else .18f), Color.Transparent)),
                        if (LocalNovaLook.current.squareControls) PillShape else RoundedCornerShape(50)).padding(10.dp)) {
                        Text(glyph, fontSize = 40.sp, color = if (on) NovaColors.Ink else NovaColors.Cyan)
                    }
                    Column {
                        Text(b.label, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, color = NovaColors.Ink)
                        Text(sub, fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
                    }
                }
            }
        }
        if (msg.isNotEmpty()) Text("Couldn't press: $msg", fontFamily = Body, fontSize = NovaType.Label, color = NovaColors.Warn, modifier = Modifier.padding(top = 10.dp))
        Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp).glass(rounded(22.dp), CardFill).padding(18.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("Temperature and fan are the car's own buttons below the screen. Changing them from Driftwood comes with Driftwood Harbor.",
                fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted, textAlign = TextAlign.Start)
        }
    }
}
