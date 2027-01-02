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
import org.oceanlive.nova.icc.DriveSide
import org.oceanlive.nova.icc.ClimateStrip
import org.oceanlive.nova.icc.ClimateStrip.Button

/**
 * Driftwood's climate screen on the Ocean's ICC (opened from the Climate tab and from the climate display strip's
 * Climate place): the full set of controls in the strip's colours (ClimateFullPanel), sent directly through the
 * owner's VHAL bridge on the confirmed paths only. Fisker's home app and its strip are disabled on the car, so there is
 * nothing to press underneath: without the bridge the screen says so.
 */
@Composable
fun ClimateScreen() {
    var bridge by remember { mutableStateOf(org.oceanlive.nova.icc.VhalBridge.availableCached()) }
    // asked again until it answers: it may still be starting when the screen opens, just after the car does
    WhileShown {
        while (true) {
            bridge = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { org.oceanlive.nova.icc.VhalBridge.available() }
            if (bridge == true) break
            delay(3_000)
        }
    }
    // the look that follows the car's own launcher has that launcher's climate page (ui/StockClimateScreen.kt)
    if (Stock.on) { StockClimateScreen(bridge); return }
    if (bridge == true) {
        // the car's own climate readings (outside, set temperatures, each control's state), read-only (LiveCar.kt)
        val car = rememberLiveCar()
        val f = cabinFahrenheit()
        var note by remember { mutableStateOf("") }
        LaunchedEffect(note) { if (note.isNotEmpty()) { delay(4_000); note = "" } }
        Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            ClimateTitle()
            // (the set temperatures stand in the panel, where a tap shows at once)
            LiveText.climateLine(car.filterKeys { it == org.oceanlive.nova.icc.LiveCatalog.OUTSIDE }, f)?.let {
                Text(it, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, color = NovaColors.Ink,
                    modifier = Modifier.padding(top = 10.dp))
            }
            ClimateFullPanel(rememberStockClimate(), f, Modifier.fillMaxWidth().padding(top = 18.dp)) { note = it }
            // the four electric vents: open, closed, and where they point (ui/VentsCard.kt)
            VentsCard(Modifier.fillMaxWidth().padding(top = 22.dp))
            // each driver's climate and seat snapshot (icc/CarProfiles.kt); applying only presses climate controls
            CarProfilesSection(Modifier.fillMaxWidth().padding(top = 22.dp))
            LiveGroupCard(org.oceanlive.nova.icc.LiveCatalog.Group.CLIMATE, car, Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 8.dp),
                title = "Climate · from the car")
        }
            if (note.isNotEmpty()) ClimateNote(note, Modifier.align(Alignment.TopCenter).padding(top = 8.dp))
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Label("Climate")
        Row(Modifier.fillMaxWidth().padding(top = 16.dp).glass(rounded(22.dp), CardFill).padding(18.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(if (bridge == null) "Checking the vehicle-data bridge…"
                else "Driftwood's climate controls need the vehicle-data bridge, which isn't answering yet.",
                fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted, textAlign = TextAlign.Start)
        }
    }
}

/** The page's first line, and at the driver's end of it the key that makes this climate the driver's own. */
@Composable
internal fun ClimateTitle() {
    val rhd by DriveSide.flow(androidx.compose.ui.platform.LocalContext.current).collectAsState()
    val save = rememberSaveMyClimate()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Label("Climate", if (rhd == true) Modifier.weight(1f) else Modifier)
        androidx.compose.material3.OutlinedButton(onClick = save, modifier = Modifier.height(56.dp)) {
            Icon(NovaIcon.PERSON, NovaColors.Ink, 24.dp); Icon(NovaIcon.DOWNLOAD, NovaColors.Ink, 22.dp, Modifier.padding(start = 6.dp, end = 10.dp))
            Text(SAVE_MY_CLIMATE, color = NovaColors.Ink, fontFamily = Body, fontSize = NovaType.Body, maxLines = 1)
        }
    }
}
