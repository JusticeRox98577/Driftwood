package org.oceanlive.nova.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.SafeStart

/** The notice's text (SafeStartTest). */
const val SAFE_START_TEXT = "Driftwood restarted after repeated crashes - some features paused"

/**
 * Safe start (CrashGuard.kt): a small notice while the overlays, strips and pollers are paused after repeated crashes,
 * with Resume to bring them back. Nothing otherwise.
 */
@Composable
fun SafeStartNotice(modifier: Modifier = Modifier) {
    val paused by SafeStart.pausedFlow.collectAsState()
    if (!paused) return
    val context = LocalContext.current
    Surface(modifier.widthIn(max = 640.dp).padding(horizontal = 16.dp), shape = RoundedCornerShape(18.dp),
        color = NovaColors.Panel.copy(alpha = 1f), border = BorderStroke(1.dp, NovaColors.Warn), shadowElevation = 6.dp) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(Modifier.weight(1f, fill = false)) {
                Text(SAFE_START_TEXT, color = NovaColors.Ink, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Secondary)
                Text("The Drive overlay, quick settings strip, voice panel and Road view wait until you resume, or " +
                    "come back by themselves after 5 minutes without a crash. The climate strip and car buttons keep working.", color = NovaColors.Muted, fontSize = NovaType.Label)
            }
            Button(onClick = { SafeStart.resume(context) }) { Text("Resume") }
        }
    }
}
