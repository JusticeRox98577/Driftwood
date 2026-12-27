package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.CoastPlayInstall
import org.oceanlive.nova.icc.CoastPlayOff

/** CoastPlay off or on (icc/CoastPlayOff.kt) for the pages: [off] as Android says it, [set] with a word afterwards. */
internal class CoastPlayOffState(val offered: Boolean, val off: Boolean, val busy: Boolean, val set: (Boolean) -> Unit)

@Composable
internal fun rememberCoastPlayOff(): CoastPlayOffState {
    val context = LocalContext.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    val offered = remember { CoastPlayOff.offered(context) }
    var looks by remember { mutableIntStateOf(0) }
    var off by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    OnAppsChanged { looks++ }
    LaunchedEffect(looks) { if (offered) off = withContext(Dispatchers.IO) { CoastPlayInstall.hidden(context.packageManager) } }
    return CoastPlayOffState(offered, off, busy) { to ->
        if (!busy) { busy = true; scope.launch { try { toast(withContext(Dispatchers.IO) { CoastPlayOff.set(context, to) }) } finally { busy = false; looks++ } } }
    }
}

/** The same as a button beside "Update CoastPlay now"; nothing where there is no CoastPlay. */
@Composable
internal fun CoastPlayOffButton(there: Boolean) {
    val s = rememberCoastPlayOff()
    if (!s.offered || (!there && !s.off)) return
    OutlinedButton(enabled = !s.busy, onClick = { s.set(!s.off) }, modifier = Modifier.padding(top = 8.dp)) { RowTitle(if (s.off) "Turn CoastPlay on" else "Turn CoastPlay off") }
}
