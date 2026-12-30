package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.SteeringAdjust
import org.oceanlive.nova.icc.SteeringAdjustRunner

/**
 * Car, Controls, "Steering wheel" (ICC only; icc/SteeringAdjust.kt): Adjust opens four buttons that move the wheel up,
 * down, in and out while they are held; the left scroll wheel and pad do the same until Done (not while Fisker's
 * launcher is there: the car gives it those keys). Shown only while the
 * vehicle-data bridge answers (other cars: one cached check every 30 s, nothing else). Park only, never in Demo; ends
 * by itself after 60 s without use, when the gear leaves Park, and when this card or Driftwood's screen is left.
 */
@Composable
fun SteeringWheelCard() {
    if (LocalInspectionMode.current) return
    var snap by remember { mutableStateOf<SteeringAdjustRunner.Snapshot?>(null) }
    val session by SteeringAdjustRunner.session.collectAsState()
    WhileShown {
        while (true) {
            snap = withContext(Dispatchers.IO) { runCatching { SteeringAdjustRunner.snapshot() }.getOrNull() }
            // no bridge: ask again rarely (VhalBridge caches its own answer); with it: the gear only, from memory
            delay(if (snap?.bridgeUp == true) 2_000 else 30_000)
        }
    }
    // leaving the card (another tab) or Driftwood's screen (another app in front) ends the session
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val watch = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) SteeringAdjustRunner.stop(SteeringAdjust.End.LEFT)
        }
        lifecycle.addObserver(watch)
        onDispose {
            lifecycle.removeObserver(watch)
            // Switching to the recall dialog disposes the manual card.
            if (SteeringAdjustRunner.recallProgress.value == null) SteeringAdjustRunner.stop(SteeringAdjust.End.LEFT)
        }
    }
    if (!session.active && !SteeringAdjust.showRow(snap?.bridgeUp)) return

    if (Stock.on && !session.active) {
        val why = snap?.why
        StockOption("Steering wheel", session.message ?: why ?: SteeringAdjust.INFO) {
            StockButton("Adjust", enabled = snap != null && why == null) {
                SteeringAdjustRunner.start()
            }
        }
        return
    }
    SideCard("Steering wheel") {
        if (session.active) {
            Text(SteeringAdjust.ADJUSTING, fontFamily = Body, fontWeight = FontWeight.SemiBold,
                fontSize = NovaType.Label, color = NovaColors.Ink)
            for (pair in listOf(SteeringAdjust.Move.UP to SteeringAdjust.Move.DOWN, SteeringAdjust.Move.IN to SteeringAdjust.Move.OUT)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HoldButton(pair.first, session.moving == pair.first, Modifier.weight(1f))
                    HoldButton(pair.second, session.moving == pair.second, Modifier.weight(1f))
                }
            }
            val launcher by org.oceanlive.nova.icc.ClimateOverlay.launcher.collectAsState()
            SteeringAdjust.wheelHint(launcher)?.let {
                Text(it, fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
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

/**
 * Moves the wheel [move]'s way while it is held. Letting go, sliding off it and the card going away all end it; the
 * page doesn't scroll under the finger. An accessibility service's click is one notch: it can't hold.
 */
@Composable
private fun HoldButton(move: SteeringAdjust.Move, moving: Boolean, modifier: Modifier) {
    Box(modifier.height(72.dp)
        .pointerInput(move) {
            awaitEachGesture {
                val finger = awaitFirstDown().also { it.consume() }.id
                SteeringAdjustRunner.hold(move)
                try {
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == finger } ?: break
                        if (!c.pressed || c.isConsumed || c.isOutOfBounds(size, extendedTouchPadding)) break
                        c.consume()
                    }
                } finally { SteeringAdjustRunner.release(move) }
            }
        }
        .background(if (moving) pillFill(true) else NovaColors.haze(0x1F), rounded(20.dp))
        .semantics(mergeDescendants = true) {
            role = Role.Button
            contentDescription = "Move the steering wheel ${move.label.lowercase()}, hold"
            onClick { SteeringAdjustRunner.notch(move); true }
        }, contentAlignment = Alignment.Center) {
        Text(move.label, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Label,
            color = if (moving) pillInk(true) else NovaColors.Ink, maxLines = 1)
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
