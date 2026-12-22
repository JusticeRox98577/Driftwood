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
import androidx.compose.material3.TextButton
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
import kotlinx.coroutines.delay
import org.oceanlive.nova.icc.HomeArbiter
import org.oceanlive.nova.icc.NovaLaunch

/** The hint's title (HomeArbiterTest). */
const val HOME_HINT_TITLE = "Make Driftwood the home screen"
const val HOME_HINT_TEXT = "Press Home, pick Driftwood and tap \"Always\". If Home goes straight to Fisker's screen, " +
    "choose Driftwood under Android's Settings, Apps, Default apps, Home app. Until then Driftwood doesn't open by itself."
private const val SEEN = "homeHintShown"

/**
 * When the owner opens Driftwood on a car where Fisker's home (or nobody yet) is the default home: a small card, once
 * ever, saying how to make Driftwood the home screen. Not a dialog and nothing automatic: Driftwood no longer comes
 * to the front by itself over another default home (icc/HomeArbiter.kt), so this is how the owner gets it back.
 * It goes by itself after 30 s, or with "Got it".
 */
@Composable
fun HomeHint(modifier: Modifier = Modifier, icc: Boolean, tourShowing: Boolean) {
    if (!icc) return
    val context = LocalContext.current
    val owner by NovaLaunch.homeFlow.collectAsState()
    val prefs = remember { context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE) }
    var shownBefore by remember { mutableStateOf(prefs.getBoolean(SEEN, false)) }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { NovaLaunch.homeOwner(context) }       // read again now (off the main thread)
    val wanted = HomeArbiter.showHomeHint(icc, owner, shownBefore, tourShowing)
    LaunchedEffect(wanted) {
        if (!wanted) return@LaunchedEffect
        // once ever: counted as soon as it shows
        prefs.edit().putBoolean(SEEN, true).apply()
        shownBefore = true
        visible = true
    }
    // its own effect: showing it ends "wanted" at once, which would cancel a wait there
    LaunchedEffect(visible) { if (visible) { delay(30_000); visible = false } }
    if (!visible) return
    Surface(modifier.widthIn(max = 640.dp).padding(horizontal = 16.dp), shape = RoundedCornerShape(18.dp),
        color = NovaColors.Panel.copy(alpha = 1f), border = BorderStroke(1.dp, NovaColors.Muted), shadowElevation = 6.dp) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f, fill = false)) {
                Text(HOME_HINT_TITLE, color = NovaColors.Ink, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Secondary)
                Text(HOME_HINT_TEXT, color = NovaColors.Muted, fontSize = NovaType.Label)
            }
            TextButton(onClick = {
                runCatching {
                    context.startActivity(android.content.Intent(android.provider.Settings.ACTION_HOME_SETTINGS)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }) { Text("Settings") }
            Button(onClick = { visible = false }) { Text("Got it") }
        }
    }
}
