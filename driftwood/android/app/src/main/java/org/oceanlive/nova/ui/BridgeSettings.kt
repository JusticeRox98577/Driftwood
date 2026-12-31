package org.oceanlive.nova.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.BridgeSetup
import org.oceanlive.nova.ui.kit.OutlinedButton

/**
 * The car data bridge in Settings, Updates (OV Oops: Software): its version, whether it runs, and the button that checks
 * and updates it now, or installs it where it isn't there (icc/BridgeSetup.kt). Android asks the driver to tap Update.
 */
internal class BridgeRowState(private val context: Context, private val scope: CoroutineScope) {
    var look by mutableStateOf<BridgeSetup.Look?>(null)
    /** What is going on, or what the last press came to; it goes when the bridge itself has changed. */
    var said by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
        private set

    val line: String get() = line(look, said ?: BridgeSetup.COMPANION_HAS_IT.takeIf { look?.up == false && BridgeSetup.companionHere(context) })
    val button: String get() = if (look?.installed == 0L) "Install" else "Update now"
    /** Installed and not answering: it can be started from here as well. */
    val canStart: Boolean get() = look.let { it != null && it.installed > 0 && !it.up } && !BridgeSetup.companionHere(context)

    fun update() = run { BridgeSetup.updateNow(context) { said = it } }
    fun start() = run {
        if (!BridgeSetup.mayUpdate(org.oceanlive.nova.Hub.state.value.vehicle?.gear)) BridgeSetup.IN_PARK
        else BridgeSetup.startAndGrant(context) { said = it } ?: BridgeSetup.DONE
    }

    private fun run(what: () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                said = withContext(Dispatchers.IO) { runCatching(what).getOrDefault(BridgeSetup.NO_ANSWER) }
                read()
            } finally { busy = false }
        }
    }

    suspend fun read() {
        val now = withContext(Dispatchers.IO) { runCatching { BridgeSetup.look(context) }.getOrNull() } ?: return
        if (!busy && look != null && look != now) said = null
        look = now
    }

    companion object {
        /** Pure: the bridge as it is, and after a press what came of it (a waiting restart is said once). */
        fun line(look: BridgeSetup.Look?, said: String?): String = when {
            look == null -> said ?: "Checking…"
            said == null -> look.line
            look.waits && BridgeSetup.RESTART in said -> look.line
            else -> look.line.trimEnd('.') + ". " + said
        }
    }
}

/** How often the row looks again while it is on screen: an update finishes on Android's own screen. */
private const val LOOK_AGAIN_MS = 5_000L

@Composable
internal fun rememberBridge(): BridgeRowState {
    val context = LocalContext.current.let { it.applicationContext ?: it }
    val scope = rememberCoroutineScope()
    val state = remember { BridgeRowState(context, scope) }
    if (!LocalInspectionMode.current) LaunchedEffect(state) { while (true) { state.read(); delay(LOOK_AGAIN_MS) } }
    return state
}

/** The row in the section Updates. */
@Composable
internal fun BridgeRow(modifier: Modifier = Modifier) {
    val b = rememberBridge()
    Column(modifier) {
        SettingTitle("Car data bridge", line = "Its version, and a button to update it")
        SettingNote("The small app that gives Driftwood the car's live data.")
        SettingStatus(b.line, live = b.busy)
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { b.update() }, enabled = !b.busy) { Text(b.button) }
            if (b.canStart) OutlinedButton(onClick = { b.start() }, enabled = !b.busy) { Text("Start") }
        }
    }
}
