package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.LiveCamera

/** Car, "Cameras" (ICC only): opens the Cameras page. Shown only on a car whose bridge has cameras ([LiveCamera.offered]). */
@Composable
fun CamerasCard() {
    if (LocalInspectionMode.current) return
    val context = LocalContext.current
    var offered by remember { mutableStateOf(false) }
    WhileShown {
        while (!offered) {
            offered = withContext(Dispatchers.IO) { runCatching { LiveCamera.offered(context) }.getOrDefault(false) }
            if (!offered) delay(30_000)
        }
    }
    if (!offered) return
    SideCard("Cameras") {
        Box(Modifier.fillMaxWidth().height(60.dp).press { LiveCamera.open(context) }
            .background(NovaColors.haze(0x1F), rounded(20.dp))
            .semantics { contentDescription = "Open the cameras" }, contentAlignment = Alignment.Center) {
            Text("Open cameras", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Label, color = NovaColors.Ink, maxLines = 1)
        }
        Text("Left, right, surround and rear, at parking speed.",
            fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
    }
}
