package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.DrivingCameras
import org.oceanlive.nova.icc.LiveCamera

/** Car, "Cameras": a tap on a side asks for it at once. Only on the Ocean's own screen, on a car with a bridge ([LiveCamera.offered]). */
@Composable
fun CamerasCard() { if (camerasOffered(true)) CamerasBox() }

@Composable
internal fun CamerasBox() {
    val context = LocalContext.current
    SideCard("Cameras") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (v in LiveCamera.View.entries) Box(Modifier.weight(1f).height(60.dp).press { LiveCamera.open(context, v) }.background(NovaColors.haze(0x1F), rounded(20.dp))
                .semantics { contentDescription = "${v.label} camera" }, contentAlignment = Alignment.Center) {
                Text(v.label, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Label, color = NovaColors.Ink, maxLines = 1)
            }
        }
        Text("${camerasLine(DrivingCameras.on.collectAsState().value)}.", fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
    }
}

/** Pure: what the cameras are, on Car's card and the "More" page; [driving]: "Side cameras while driving" is on. */
internal fun camerasLine(driving: Boolean): String = "The car's own side views, " + if (driving) "while you drive too" else "at parking speed"

/** Whether this car has a bridge to ask for its cameras (off the main thread, again every half minute until there is one). [ask] false: not here. */
@Composable
internal fun camerasOffered(ask: Boolean): Boolean {
    if (!ask || LocalInspectionMode.current) return false
    val context = LocalContext.current
    var offered by remember { mutableStateOf(camerasSeen) }
    WhileShown {
        while (!offered) {
            offered = withContext(Dispatchers.IO) { runCatching { LiveCamera.offered(context) }.getOrDefault(false) }
            camerasSeen = offered
            if (!offered) delay(30_000)
        }
    }
    return offered
}

/** The last answer: the cameras don't come and go with every page. */
@Volatile private var camerasSeen = false
