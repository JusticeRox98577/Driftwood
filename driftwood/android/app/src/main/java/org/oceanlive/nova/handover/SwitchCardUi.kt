package org.oceanlive.nova.handover

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.oceanlive.nova.Hub
import org.oceanlive.nova.ui.NovaColors

/** The words on the card (the owner's text; docs/nova-switch.md calls the card "Move to the regular Nova"). */
const val SWITCH_TITLE = "Move to the regular Driftwood (formerly Nova)"
const val SWITCH_TEXT = "This car has a private test version of Nova, now called Driftwood. Tap Switch to move to the public Driftwood. " +
    "It takes 3 taps; your layout and favourites come with you; phone pairing needs redoing."
/** The second question, before anything is installed or removed: what Android will ask, in the order it asks it. */
const val SWITCH_CONFIRM_TITLE = "Switch now?"
const val SWITCH_CONFIRM_TEXT = "This removes the test copy of Nova and installs the public Driftwood. Stay in Park: it takes " +
    "about 2 minutes. Android will ask you to tap Install (Driftwood Switch), Remove the test copy, OK, and Install (the public Driftwood)."

/**
 * The full-screen "move to public Nova" card (SwitchOut): only in the owner's test build, only when the update server
 * offered the move for this car, never on Nova OS, and only while the car is in Park (it goes away at once when the
 * car leaves Park, and comes back in Park), and never on a car marked as the owner's own (Developer tools). Switch asks
 * once more (what Android will ask), then starts the move; Later asks again the next day.
 */
@Composable
fun SwitchCardHost() {
    if (!org.oceanlive.nova.BuildConfig.NOVA_ICC_TEST) return
    val context = LocalContext.current
    LaunchedEffect(Unit) { SwitchOut.load(context) }
    val s by SwitchOut.state.collectAsState()
    val car by Hub.state.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
    val v = SwitchOut.realVehicle(car.vehicle)
    val show = SwitchDecision.card(true, remember { SwitchOut.systemApp(context) }, s.offer != null, v?.gear, v?.speedCentiKmh,
        s.laterUntil, now, s.ownerOverride) == SwitchCard.SHOW
    if (!show) return
    SwitchCard(s,
        onLater = { SwitchOut.later(context) }, onAsk = { SwitchOut.askConfirm() },
        onCancel = { SwitchOut.cancelConfirm() }, onStart = { SwitchOut.start(context) })
}

/** The card itself, for [state] (also drawn by the screenshot tests). */
@Composable
internal fun SwitchCard(s: SwitchOut.State, onLater: () -> Unit, onAsk: () -> Unit, onCancel: () -> Unit, onStart: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(NovaColors.Deep)
            // the card is the whole screen: nothing behind it takes a tap
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.safeDrawingPadding().padding(40.dp).widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            // its own line height: the title can take two lines ("… (formerly Nova)")
            Text(if (s.confirm) SWITCH_CONFIRM_TITLE else SWITCH_TITLE, color = NovaColors.Ink, fontSize = 34.sp, lineHeight = 40.sp,
                fontFamily = org.oceanlive.nova.ui.Display, fontWeight = FontWeight.SemiBold)
            Text(if (s.confirm) SWITCH_CONFIRM_TEXT else SWITCH_TEXT, color = NovaColors.Ink, fontSize = 22.sp, lineHeight = 32.sp)
            when {
                s.busy -> Text(org.oceanlive.nova.ui.liveNumbers(s.line ?: "Working…"), color = NovaColors.Cyan, fontSize = 20.sp)
                s.error != null -> Text(s.error!!, color = NovaColors.Warn, fontSize = 20.sp)
                s.line != null -> Text(s.line!!, color = NovaColors.Muted, fontSize = 20.sp)
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (s.confirm) {
                    OutlinedButton(onClick = onCancel, enabled = !s.busy, modifier = Modifier.weight(1f).height(72.dp)) {
                        Text("Cancel", fontSize = 22.sp)
                    }
                    Button(onClick = onStart, enabled = !s.busy, modifier = Modifier.weight(1f).height(72.dp)) {
                        Text("Yes, switch now", fontSize = 22.sp)
                    }
                } else {
                    OutlinedButton(onClick = onLater, enabled = !s.busy, modifier = Modifier.weight(1f).height(72.dp)) {
                        Text("Later", fontSize = 22.sp)
                    }
                    // the first tap only asks again (SWITCH_CONFIRM_TEXT); a retry after an error was already confirmed
                    Button(onClick = { if (s.error != null) onStart() else onAsk() }, enabled = !s.busy,
                        modifier = Modifier.weight(1f).height(72.dp)) {
                        Text(if (s.error != null) "Try again" else "Switch", fontSize = 22.sp)
                    }
                }
            }
        }
    }
}
