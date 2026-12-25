package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.icc.VentsAtStartRunner
import org.oceanlive.nova.ui.StockClimateLogic.Knob
import org.oceanlive.nova.ui.kit.FilterChip
import org.oceanlive.nova.ui.kit.OutlinedButton

/**
 * The four electric air vents on the climate page of the looks that don't follow the car's own (that one has a knob on each:
 * ui/StockClimateScreen.kt): open or closed, and where each one points, in steps with big keys. The same commands and the same
 * memory of where a vent stands as those knobs (StockClimateLogic.VentPlace).
 */
@Composable
fun VentsCard(modifier: Modifier = Modifier) {
    if (!StockClimate.offers.vents) return
    val r = rememberStockClimate()
    var note by remember { mutableStateOf("") }
    LaunchedEffect(note) { if (note.isNotEmpty()) { delay(5_000); note = "" } }
    Column(modifier.glass(rounded(24.dp), CardFill).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Vents", fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, color = NovaColors.Ink, modifier = Modifier.semantics { heading() })
        // two abreast, as they sit in the dash: the driver's pair and the passenger's
        for (pair in StockClimate.Vent.entries.chunked(2)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            for (v in pair) VentTile(v, StockClimateLogic.knob(r.vents[v]), Modifier.weight(1f)) { note = it }
        }
        if (note.isNotEmpty()) Text(note, color = NovaColors.Warn, fontSize = NovaType.Secondary)
        VentsAtStartSetting()
    }
}

@Composable
private fun VentTile(v: StockClimate.Vent, read: Knob, modifier: Modifier, note: (String) -> Unit) {
    val stands = rememberVentPlace(v)
    // looked at again at every reading, after every press, and once the car has had its time to follow
    var pressed by remember(v) { mutableIntStateOf(0) }
    var settled by remember(v) { mutableIntStateOf(0) }
    LaunchedEffect(pressed) { delay(StockClimateLogic.SETTLE_MS); settled++ }
    val knob = remember(read, pressed, settled) { stands.shown(read, StockClimate.clock()) }
    fun go(k: Knob) { sendVent(v, k, stands, note) { settled++ }; pressed++ }
    val shut = knob == Knob.Closed
    val p = LocalNovaLook.current.palette
    Column(modifier.background(NovaColors.Ink.copy(alpha = .05f), rounded(20.dp)).padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(v.label, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body, color = NovaColors.Ink)
        Text(StockClimateLogic.words(knob).replaceFirstChar { it.uppercase() }, color = NovaColors.Muted, fontSize = NovaType.Secondary, textAlign = TextAlign.Center, minLines = 2, maxLines = 2)
        VentKey("▲", "${v.label} up", !shut) { go(StockClimateLogic.nudge(knob, 0, -1)) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            VentKey("◀", "${v.label} left", !shut) { go(StockClimateLogic.nudge(knob, -1, 0)) }
            Box(Modifier.heightIn(min = 60.dp).background(if (shut) p.primary else p.ink.copy(alpha = .08f), PillShape)
                .press { go(StockClimateLogic.tapped(knob, stands.lastOpen)) }
                .semantics { contentDescription = "${if (shut) "Open" else "Close"} the ${v.label.lowercase()}" }.padding(horizontal = 22.dp), contentAlignment = Alignment.Center) {
                Text(if (shut) "Open" else "Close", fontWeight = FontWeight.Bold, fontSize = NovaType.Body, color = if (shut) p.onPrimary else p.ink)
            }
            VentKey("▶", "${v.label} right", !shut) { go(StockClimateLogic.nudge(knob, 1, 0)) }
        }
        VentKey("▼", "${v.label} down", !shut) { go(StockClimateLogic.nudge(knob, 0, 1)) }
    }
}

@Composable
private fun VentKey(sign: String, spoken: String, enabled: Boolean, onClick: () -> Unit) {
    val ink = NovaColors.Ink.copy(alpha = if (enabled) 1f else .3f)
    Box(Modifier.size(60.dp).border(1.5.dp, ink.copy(alpha = ink.alpha * .5f), CircleShape).then(if (enabled) Modifier.press(onClick = onClick) else Modifier)
        .semantics { contentDescription = spoken }, contentAlignment = Alignment.Center) {
        Text(sign, fontSize = 22.sp, color = ink)
    }
}

/** "Open the vents again when the car starts" (icc/VentsAtStart.kt), with which ones, and once right now to see whether it helps. */
@Composable
fun VentsAtStartSetting(modifier: Modifier = Modifier) {
    if (!StockClimate.offers.vents) return
    val context = LocalContext.current
    var on by remember { mutableStateOf(VentsAtStartRunner.on(context)) }
    var which by remember { mutableStateOf(VentsAtStartRunner.which(context)) }
    val said by VentsAtStartRunner.status.collectAsState()
    Column(modifier) {
        SettingSwitch("Open the vents again when the car starts", "For a vent that stays shut after the start although it says it is open: Driftwood closes it and opens it again as it was, " +
            "once per start. A vent you closed stays closed.", on, { on = it; VentsAtStartRunner.setOn(context, it) }, line = "For a vent that stays shut although it says it is open", size = NovaType.Body)
        if (on) {
            val all = StockClimate.Vent.entries
            SettingTitle("Which vents", Modifier.padding(top = 10.dp))
            if (Stock.on) StockChoices(all.map { it.label }, all.indices.filter { all[it] in which }.toSet(), many = true) { i -> which = flip(which, all[i]); VentsAtStartRunner.setWhich(context, which) }
            else Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (v in all) FilterChip(v in which, { which = flip(which, v); VentsAtStartRunner.setWhich(context, which) }, { Text(v.label) })
            }
            val now = { VentsAtStartRunner.now(context) }
            OutlinedButton(now, Modifier.padding(top = 8.dp)) { Text("Do it now") }
            said?.let { SettingStatus(it, Modifier.padding(top = 6.dp)) }
        }
    }
}

private fun flip(s: Set<StockClimate.Vent>, v: StockClimate.Vent) = if (v in s) s - v else s + v
