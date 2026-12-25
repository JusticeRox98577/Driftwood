package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.icc.ScreenSleep
import org.oceanlive.nova.ui.kit.OutlinedButton

/** Pure: the words of "Screen sleep time". */
internal object ScreenSleepText {
    const val WHAT = "How long the center screen stays ready after you leave"
    const val BATTERY = "Longer times use more of the 12 V battery"
    const val FISKERS = "Fisker's launcher is on this car, so only the times it knows are here"

    /** A factory reset and a Fisker update bring its launcher back without Driftwood: said as long as the time shown isn't one that it knows. */
    fun beforeReset(s: ScreenSleep.Shown): String? =
        if (!s.notFiskers) null else "Before a factory reset or a Fisker update, choose " + (s.own ?: setOf(ScreenSleep.DAY)).sorted().map { ScreenSleep.label(it) }.let { t ->
            if (t.size == 1) t[0] else t.dropLast(1).joinToString(", ") + " or " + t.last()
        }

    /** The value between minus and plus. */
    fun value(s: ScreenSleep.Shown): String = s.at?.let { ScreenSleep.label(it) } ?: if (s.asked) "Not read" else "…"

    /** What stands under the pill, the most important first: why it can't be changed, how the last change went, what is offered, what to do before the launcher can come back. */
    fun lines(s: ScreenSleep.Shown, mayChange: Boolean, parked: Boolean, switchOff: String): List<String> = listOfNotNull(
        when {
            s.asked && s.now == null -> ScreenSleep.NO_BRIDGE
            !mayChange -> "To change it, $switchOff"
            s.wanted != null -> "Sending ${ScreenSleep.label(s.wanted)}"
            s.note != null -> s.note
            !parked -> "Change it in Park"
            else -> null
        },
        when {
            s.foreign -> "Fisker's launcher may stop with an error at ${ScreenSleep.label(s.now!!)}. Choose one of its own times"
            s.reads && s.now != null -> FISKERS
            else -> null
        },
        beforeReset(s).takeIf { !s.foreign },
        BATTERY,
    )
}

/** "Screen sleep time": the car's own number between minus and plus (icc/ScreenSleep.kt), and what there is to say about it. */
@Composable
internal fun ScreenSleepControl() {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    val s by ScreenSleep.shown.collectAsState()
    val parked by rememberParked()
    val switched by OwnerPreview.newControlsSwitch.collectAsState()
    val may = remember(switched) { ScreenSleep.mayChange }
    LaunchedEffect(Unit) { if (!preview) ScreenSleep.refresh(context) }
    val can = may && parked
    val less = can && s.step(up = false) != null
    val more = can && s.step(up = true) != null
    val step = { up: Boolean -> ScreenSleep.step(context, up) }
    Column(Modifier.fillMaxWidth()) {
        val keys = @Composable { StockStepper(ScreenSleepText.value(s), less = "Shorter", more = "Longer", canLess = less, canMore = more, onStep = step) }
        // in the one list they stand in the row of its name
        if (Stock.on && LocalStockCompact.current) StockSetting("Screen sleep time", ScreenSleepText.WHAT, keys)
        else if (Stock.on) keys()
        else Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { step(false) }, enabled = less) { Text("−") }
            Text(ScreenSleepText.value(s), fontWeight = FontWeight.SemiBold, fontSize = 20.sp, modifier = Modifier.padding(horizontal = 18.dp))
            OutlinedButton(onClick = { step(true) }, enabled = more) { Text("+") }
        }
        for (l in ScreenSleepText.lines(s, may, parked, OwnerPreview.newControlsOff)) SettingStatus(l, Modifier.padding(top = 6.dp))
    }
}
