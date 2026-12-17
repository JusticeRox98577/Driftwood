package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.media.BtDevices

/**
 * The car's Bluetooth phones, run by Nova (media/BtDevices.kt). [forgetInPark]: while driving (the quick settings sheet),
 * "Forget" waits for Park, so one touch can't unpair the driver's phone on the move.
 */
@Composable
fun BluetoothPanel(modifier: Modifier = Modifier, forgetInPark: Boolean = false) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { BtDevices.start(context) }
    val paired by BtDevices.paired.collectAsState()
    val status by BtDevices.status.collectAsState()
    Column(modifier.glass().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Label("Phones")
        if (paired.isEmpty()) Text("No paired phones yet.", fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
        for (d in paired) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Dot(if (d.audio) NovaColors.Good else NovaColors.Dim, 9.dp)
            Column(Modifier.weight(1f)) {
                Text(d.name, fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body, color = NovaColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (d.audio) "Playing in the car" else "Paired", fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
            }
            BtPill(if (d.audio) "Disconnect" else "Connect", on = !d.audio) { if (d.audio) BtDevices.disconnect(d.address) else BtDevices.connect(d.address) }
            if (forgetInPark) Text("Forget in Park", fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted, maxLines = 1)
            else BtPill("Forget", on = false) { BtDevices.forget(d.address) }
        }
        // Pairing needs the car's own confirmation, which only Fisker's software can give: Fisker's screen comes up
        // (BtDevices.openPairing), and Nova comes back once the phone is paired.
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 6.dp)) {
            BtPill("Pair a new phone", on = true) { BtDevices.openPairing(context) }
        }
        if (status.isNotEmpty()) Text(status, fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
    }
}

@Composable
private fun BtPill(text: String, on: Boolean, onClick: () -> Unit) = ChoiceChip(text, on, onClick = onClick)
