package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.car.TripLog

private class Entry(val title: String, val current: Double?, val save: (Double) -> Unit, val close: () -> Unit)
private val LocalEntry = staticCompositionLocalOf<MutableState<Entry?>> { error("No energy editor host") }

// The activity and the driving overlay both use this bounded layer, outside the page's scroll column.
@Composable internal fun EnergyNumberHost(content: @Composable () -> Unit) {
    val editor = remember { mutableStateOf<Entry?>(null) }
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalEntry provides editor) { content() }
        editor.value?.let { e ->
            key(e) {
                if (!LocalInspectionMode.current) androidx.activity.compose.BackHandler { e.close() }
                EnergyKeypad(e.title, e.current, e.save, e.close)
            }
        }
    }
}

/** Whether the home plan has more than one price: those are changed on its own page, with their hours. */
@Composable internal fun rememberPlanHours(): Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    val price by TripLog.pricePerKwh.collectAsState()
    val preview = LocalInspectionMode.current
    return remember(price) { !preview && org.oceanlive.nova.car.ChargeRates.read(context).home.let { it.prices.size > 1 && it.priced } }
}

@Composable internal fun EnergyPriceDialog(close: () -> Unit) {
    val price by TripLog.pricePerKwh.collectAsState()
    if (rememberPlanHours()) { LaunchedEffect(Unit) { org.oceanlive.nova.voice.VoiceNav.open(Tab.BATTERY, "rates"); close() }; return }
    EnergyNumberDialog("${Lang.t("Home plan")} · ${energyMoney.code}/kWh", { TripLog.setPricePerKwh(it) }, price, close)
}

@Composable internal fun EnergyNumberDialog(title: String, save: (Double) -> Unit, current: Double? = null, close: () -> Unit) {
    val editor = LocalEntry.current
    val accept by rememberUpdatedState(save)
    val cancel by rememberUpdatedState(close)
    DisposableEffect(editor, title) {
        val entry = Entry(title, current, { accept(it) }, { cancel() })
        editor.value = entry
        onDispose { if (editor.value === entry) editor.value = null }
    }
}

internal fun priceKey(input: String, digit: Char): String = when {
    digit == '⌫' -> input.dropLast(1)
    input.length >= 8 -> input
    digit == '.' && '.' !in input -> if (input.isEmpty()) "0." else input + digit
    digit in '0'..'9' -> input + digit
    else -> input
}

@Composable internal fun EnergyKeypad(title: String, current: Double?, save: (Double) -> Unit, close: () -> Unit) {
    var input by remember { mutableStateOf("") }
    val value = TripText.parsePrice(input)
    val ink = energyInk
    val accent = energyAccent
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .66f))
        .pointerInput(Unit) { detectTapGestures { } }.padding(12.dp), contentAlignment = Alignment.Center) {
        val compact = maxHeight < 490.dp
        val gap = if (compact) 5.dp else 10.dp
        val keyHeight = ((maxHeight - (if (compact) 104.dp else 156.dp)) / 5).coerceIn(40.dp, 84.dp)
        Column(Modifier.widthIn(max = 530.dp).fillMaxWidth().semantics { paneTitle = title }
            .background(if (Stock.on) Stock.colours.body else NovaColors.Panel.copy(alpha = 1f), RoundedCornerShape(22.dp))
            .padding(if (compact) 10.dp else 20.dp), verticalArrangement = Arrangement.spacedBy(gap),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, color = ink, fontSize = if (compact) 20.sp else 25.sp, fontWeight = FontWeight.SemiBold)
            Text(input.ifEmpty { current?.let { "%.3f".format(it) } ?: "0.000" }, color = if (input.isEmpty()) energyQuiet else accent,
                fontSize = if (compact) 28.sp else 40.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            for (line in listOf("123", "456", "789", ".0⌫")) Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                for (digit in line) Box(Modifier.weight(1f).height(keyHeight)
                    .background(ink.copy(alpha = .09f), RoundedCornerShape(12.dp))
                    .clickable { input = priceKey(input, digit) }, contentAlignment = Alignment.Center) {
                    Text(digit.toString(), color = ink, fontSize = 28.sp)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                Box(Modifier.weight(1f).height(keyHeight).clickable { close() }, contentAlignment = Alignment.Center) {
                    Text("Cancel", color = ink, fontSize = 24.sp)
                }
                Box(Modifier.weight(1f).height(keyHeight).background(if (value != null) accent else ink.copy(alpha = .14f),
                    RoundedCornerShape(12.dp)).clickable(enabled = value != null) { value?.let { save(it); close() } },
                    contentAlignment = Alignment.Center) {
                    Text("Save", color = if (value == null) energyQuiet else if (accent.luminance() > .45f) Color.Black else Color.White,
                        fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
