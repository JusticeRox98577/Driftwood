package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.PulseCompanionOff

/** Under the car data bridge: which app gets the car's data (icc/PulseCompanionOff.kt); nothing where Pulse Companion isn't installed. */
@Composable
internal fun PulseCompanionSwitch() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val toast = LocalToast.current
    var looks by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val pulse = remember(looks) { PulseCompanionOff.isOn(context) } ?: return
    CarDataPick(pulse, !busy) { to ->
        if (!busy && to != pulse) {
            busy = true
            scope.launch { try { toast(withContext(Dispatchers.IO) { PulseCompanionOff.set(context, to) }) } finally { busy = false; looks++ } }
        }
    }
}

@Composable
internal fun CarDataPick(pulse: Boolean, enabled: Boolean = true, set: (Boolean) -> Unit) =
    SettingPick("Car data goes to", PulseCompanionOff.CHOICES, if (pulse) 0 else 1, Modifier.padding(top = 12.dp), line = PulseCompanionOff.LINE, enabled = enabled, icons = SIGNS) { set(it == 0) }

private val SIGNS = listOf(Sign.Pulse, Sign.Driftwood)
