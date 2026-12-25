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
import org.oceanlive.nova.StockTrial

/** The notice's text (SafeStartTest). */
const val SAFE_START_TEXT = "Driftwood restarted after repeated crashes - some features paused"
/** Its first line when only the Stock look was the trouble, and the line about that look (StockTrialTest). */
const val STOCK_GAVE_UP_TEXT = "The OV Oops look didn't start properly a few times"
const val STOCK_GAVE_UP_LINE = "The Driftwood look is back. OV Oops is in Settings, Theme, if you want to try it again."

/**
 * Safe start (CrashGuard.kt): a small notice while the overlays, strips and pollers are paused after repeated crashes,
 * with Resume to bring them back; and, until it was read, that Driftwood went back from the Stock look by itself
 * ([StockTrial]). Nothing otherwise.
 */
@Composable
fun SafeStartNotice(modifier: Modifier = Modifier) {
    val paused by SafeStart.pausedFlow.collectAsState()
    val gaveUp by StockTrial.gaveUp.collectAsState()
    if (!paused && !gaveUp) return
    val context = LocalContext.current
    Surface(modifier.widthIn(max = 640.dp).padding(horizontal = 16.dp), shape = RoundedCornerShape(18.dp),
        color = NovaColors.Panel.copy(alpha = 1f), border = BorderStroke(1.dp, NovaColors.Warn), shadowElevation = 6.dp) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(Modifier.weight(1f, fill = false)) {
                Text(if (paused) SAFE_START_TEXT else STOCK_GAVE_UP_TEXT, color = NovaColors.Ink, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Secondary)
                if (gaveUp) Text(STOCK_GAVE_UP_LINE, color = NovaColors.Ink, fontSize = NovaType.Secondary)
                if (paused) Text("The Drive overlay, quick settings strip, voice panel and Road view wait until you resume, or " +
                    "come back by themselves after 5 minutes without a crash. The climate strip and car buttons keep working.", color = NovaColors.Muted, fontSize = NovaType.Label)
            }
            Button(onClick = { if (paused) SafeStart.resume(context); StockTrial.seen(context) }) { Text(if (paused) "Resume" else "OK") }
        }
    }
}
