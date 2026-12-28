package org.oceanlive.nova.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving

/**
 * Only "is the car known to be in Park" from the live car state, for sections that hold text fields: the car state
 * changes several times a second (head-unit poll, OBD, Demo) and collecting all of it recomposed the whole section,
 * fields and all, on every update. This changes only when Park does (as HelpScreen already does it).
 */
@Composable
fun rememberParked(): State<Boolean> =
    remember { Hub.state.map { Driving.parked(it.vehicle) }.distinctUntilChanged() }
        .collectAsState(Driving.parked(Hub.state.value.vehicle))

/** Whether a gear is read at all (Driving.gearRead), recomposing only when that changes. */
@Composable
fun rememberGearRead(): State<Boolean> =
    remember { Hub.state.map { Driving.gearRead(it.vehicle) }.distinctUntilChanged() }
        .collectAsState(Driving.gearRead(Hub.state.value.vehicle))

/**
 * Pure: lets a value through at most once every [intervalMs] (a live preview while a slider is dragged), so a drag
 * that reports 60 moves a second doesn't relayout the app or write prefs 60 times a second. The final value is
 * always saved separately when the drag ends.
 */
class Throttle(private val intervalMs: Long) {
    private var last = Long.MIN_VALUE

    /** True when a value may go through at [nowMs] (and remembers it went). */
    fun ready(nowMs: Long): Boolean {
        if (last != Long.MIN_VALUE && nowMs - last < intervalMs) return false
        last = nowMs
        return true
    }

    /** Lets the next value through at once (after the drag ended and the final value was saved). */
    fun reset() { last = Long.MIN_VALUE }
}

/**
 * Writes a slider's values on [exec], one after the other: while one is being written (and [pause] after it) only the
 * newest waits, so a drag never queues up old values, and the last one always gets written.
 */
internal class LatestWriter<T : Any>(private val exec: java.util.concurrent.Executor, private val pause: () -> Unit, private val write: (T) -> Unit) {
    private val next = java.util.concurrent.atomic.AtomicReference<T?>()

    fun set(v: T) {
        if (next.getAndSet(v) != null) return            // one is queued already: it takes this value
        exec.execute { next.getAndSet(null)?.let { runCatching { write(it) }; pause() } }
    }
}

/**
 * The dock height slider (Settings, Dock position; Onboarding): the dock still moves as it's dragged, but at most
 * every [DOCK_PREVIEW_MS] (each move relays out the whole app), and the "nova" prefs are written once, when the
 * drag ends, instead of on every move.
 */
@Composable
fun DockLiftSlider(modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier, numberSize: androidx.compose.ui.unit.TextUnit = NovaType.Secondary,
                   numberStart: androidx.compose.ui.unit.Dp = 12.dp) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val lift by DockLift.flow(context).collectAsState()
    // Stock: a number with minus and plus, as every number there (a slider is for volume and brightness only)
    if (Stock.on) {
        StockStepper("$lift", modifier.padding(top = 20.dp), less = "Lower", more = "Higher", canLess = lift > 0, canMore = lift < 240) { up ->
            DockLift.set(context, (lift + if (up) 4 else -4).coerceIn(0, 240))
        }
        return
    }
    var drag by remember { androidx.compose.runtime.mutableStateOf<Float?>(null) }
    val throttle = remember { Throttle(DOCK_PREVIEW_MS) }
    // Leaving the screen mid-drag (no onValueChangeFinished) still saves where the slider was, so the dock never
    // keeps an unsaved preview height that the next start would lose.
    val dragNow = androidx.compose.runtime.rememberUpdatedState(drag)
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { dragNow.value?.let { DockLift.set(context, it.toInt()) } } }
    androidx.compose.foundation.layout.Row(modifier, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        androidx.compose.material3.Slider(
            value = drag ?: lift.toFloat(),
            onValueChange = { v ->
                drag = v
                // live preview: the flow the dock padding reads, without a prefs write
                if (throttle.ready(android.os.SystemClock.uptimeMillis()))
                    (DockLift.flow(context) as? kotlinx.coroutines.flow.MutableStateFlow<Int>)?.value = v.toInt()
            },
            onValueChangeFinished = {
                drag?.let { DockLift.set(context, it.toInt()) }
                drag = null; throttle.reset()
            },
            valueRange = 0f..240f, modifier = androidx.compose.ui.Modifier.weight(1f),
        )
        androidx.compose.material3.Text("${drag?.toInt() ?: lift}", color = NovaColors.Muted, fontSize = numberSize,
            modifier = androidx.compose.ui.Modifier.padding(start = numberStart))
    }
}

const val DOCK_PREVIEW_MS = 100L

/** Loads Nova's settings files ahead of time, off the main thread (see SettingsScreen). */
object SettingsWarmUp {
    /** Pure: the prefs file names in a shared_prefs folder listing ("back_button.xml" to "back_button"). */
    fun names(files: List<String>): List<String> =
        files.filter { it.endsWith(".xml") && !it.endsWith(".bak.xml") }.map { it.removeSuffix(".xml") }.filter { it.isNotEmpty() }

    /** Blocking: call off the main thread. Once per process is enough: a loaded file stays in memory. */
    fun prefs(c: android.content.Context) {
        if (done) return
        val dir = java.io.File(c.applicationInfo.dataDir, "shared_prefs")
        for (n in names(dir.list()?.toList().orEmpty())) {
            runCatching { c.getSharedPreferences(n, android.content.Context.MODE_PRIVATE).all }
        }
        done = true
    }

    @Volatile private var done = false
}
