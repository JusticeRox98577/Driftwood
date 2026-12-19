package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.SteeringAdjust
import org.oceanlive.nova.icc.SteeringAdjustRunner

/**
 * Car, Controls, "Steering wheel" (ICC only; icc/SteeringAdjust.kt): Adjust turns on the car's electric column adjust
 * so the left scroll wheel moves the wheel, with the column's positions live and a Done button. Shown only while the
 * vehicle-data bridge answers (other cars: one cached check every 30 s, nothing else). Park only, never in Demo; ends
 * by itself after 60 s, when the gear leaves Park, and when this card or Driftwood's screen is left.
 */
@Composable
fun SteeringWheelCard() {
    if (LocalInspectionMode.current) return
    var snap by remember { mutableStateOf<SteeringAdjustRunner.Snapshot?>(null) }
    val session by SteeringAdjustRunner.session.collectAsState()
    LaunchedEffect(Unit) {
        while (true) {
            snap = withContext(Dispatchers.IO) { runCatching { SteeringAdjustRunner.snapshot() }.getOrNull() }
            // no bridge: ask again rarely (VhalBridge caches its own answer); with it: the gear only, from memory
            delay(if (snap?.bridgeUp == true) 2_000 else 30_000)
        }
    }
    // leaving the card (another tab) or Driftwood's screen (another app in front) ends adjust mode
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val watch = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) SteeringAdjustRunner.stop(SteeringAdjust.End.LEFT)
        }
        lifecycle.addObserver(watch)
        onDispose {
            lifecycle.removeObserver(watch)
            SteeringAdjustRunner.stop(SteeringAdjust.End.LEFT)
        }
    }
    if (!session.active && !SteeringAdjust.showRow(snap?.bridgeUp)) return

    SideCard("Steering wheel") {
        if (session.active) {
            Text(session.message ?: SteeringAdjust.ADJUSTING, fontFamily = Body, fontWeight = FontWeight.SemiBold,
                fontSize = NovaType.Label, color = NovaColors.Ink)
            session.column?.let {
                Text(SteeringAdjust.describe(it), fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
            }
            CardButton("Done", "Done adjusting the steering wheel", enabled = true) {
                SteeringAdjustRunner.stop(SteeringAdjust.End.DONE)
            }
        } else {
            val why = snap?.why
            CardButton("Adjust", "Adjust the steering wheel", enabled = snap != null && why == null) {
                SteeringAdjustRunner.start()
            }
            val note = session.message ?: why ?: SteeringAdjust.INFO
            Text(note, fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
        }
    }
}

@Composable
private fun CardButton(text: String, spoken: String, enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(60.dp).press(enabled = enabled, onClick = onClick)
        .background(NovaColors.haze(if (enabled) 0x1F else 0x0A), rounded(20.dp))
        .semantics { contentDescription = spoken }, contentAlignment = Alignment.Center) {
        Text(text, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Label,
            color = if (enabled) NovaColors.Ink else NovaColors.Dim, maxLines = 1)
    }
}
