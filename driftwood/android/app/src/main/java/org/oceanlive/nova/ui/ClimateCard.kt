package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.icc.ClimateStrip

/** The climate strip's touch buttons, pressed for you (icc/ClimateStrip.kt). Temperature and fan stay on the car's buttons. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClimateCard(modifier: Modifier = Modifier) {
    var msg by remember { mutableStateOf("") }
    Column(modifier) {
        Label("Climate")
        FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (b in ClimateStrip.Button.entries) {
                Text(b.label, fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body, color = NovaColors.Ink,
                    modifier = Modifier.press { msg = ""; ClimateStrip.press(b) { e -> msg = e } }
                        .background(NovaColors.haze(0x1A), PillShape).padding(horizontal = 18.dp, vertical = 12.dp))
            }
        }
        Text(if (msg.isNotEmpty()) "Couldn't press: $msg" else "Temperature and fan: the car's buttons below the screen.",
            fontFamily = Body, fontSize = NovaType.Secondary, color = if (msg.isNotEmpty()) NovaColors.Warn else NovaColors.Dim, modifier = Modifier.padding(top = 10.dp))
    }
}
