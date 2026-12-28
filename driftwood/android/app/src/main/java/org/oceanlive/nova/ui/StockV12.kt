package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.car.Battery12VGuard
import org.oceanlive.nova.car.V12Grade
import org.oceanlive.nova.car.V12Health
import org.oceanlive.nova.car.V12UiState

/** What the page will show, while there is nothing yet (the facts of [StockV12Facts]). */
private val TO_COME = listOf("Resting voltage" to "How full it is after a rest", "Grade" to "OK, a bit low or weak, in one word",
    "Lowest when the car wakes" to "How far it drops then", "The last 30 days" to "Whether it gets weaker")

/** Pure: the 12 V page's lines under the voltage (StockLookTest). */
internal object StockV12Facts {
    /** The voltage the page is about: at rest, else the last one read. Null: none yet. */
    fun volts(s: V12UiState): Double? = s.verdict.restingV ?: s.lastVolts

    fun of(s: V12UiState, carLine: String?, now: Long): List<Pair<String, String>> = listOfNotNull(
        s.verdict.worstDip?.let { "Lowest when the car wakes" to "%.1f V".format(java.util.Locale.US, it) },
        v12Subline(s, now)?.let { "Measured" to it },
        carLine?.let { "From the car" to it.removePrefix("The car reads ") },
    )
}

/**
 * The 12 V battery on Stock, a page of its own behind Battery: its voltage large, the grade in a word, and the last 30
 * days; without a reading, what helps, and what will stand here. All measured by the guard (car/Battery12VGuard.kt); the
 * big battery's cells and limits are under Energy → Battery → Pack details.
 */
@Composable
internal fun StockV12Page(modifier: Modifier = Modifier, openPack: () -> Unit) {
    val context = LocalContext.current
    val c = Stock.colours
    val s by Battery12VGuard.state.collectAsState()
    val alerts by V12AlertsSetting.flow(context).collectAsState()
    val carLine = LiveText.v12Line(rememberLiveCar())
    val link = carDataLink()
    val volts = StockV12Facts.volts(s)
    val options = listOfNotNull<@Composable () -> Unit>(
        { StockOption("Tell me when it gets weak", "A message, and a card on Home") {
            StockSwitch(alerts, { V12AlertsSetting.set(context, it) }, Modifier.semantics { contentDescription = "Tell me when it gets weak" })
        } },
        { StockOption("The car's own figures", "Its charge and health can be wrong") { StockReadAll("Why, and what helps", V12_SENSOR_NOTE, top = 0.dp) } },
        { StockOption("High-voltage battery", "Pack temperatures and cell readings") {
            StockButton("Pack details", onClick = openPack)
        } },
        if (volts == null) null else { { StockOption("Where the reading comes from", "The car, or an adapter in its diagnostics socket") { StockButton("Choose", onClick = link) } } },
    )
    StockSpread(modifier, options) { wide ->
        if (volts == null) StockToCome("No 12 V reading yet", "It comes from the car, or from an adapter in its diagnostics socket", TO_COME, button = "Choose where from", onClick = link)
        else Column {
            val health = s.verdict.health
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(30.dp)) {
                Text("%.1f V".format(java.util.Locale.US, volts), color = c.ink, fontFamily = Display, fontWeight = FontWeight.Normal, fontSize = stockHeading(StockType.Temp), maxLines = 1)
                if (health != V12Health.Unknown) Text(V12Grade.label(health).replaceFirstChar { it.uppercase() }, color = if (health == V12Health.Ok) c.ink else healthColor(health),
                    fontFamily = Display, fontWeight = FontWeight.Normal, fontSize = stockHeading(StockType.Page), maxLines = 1, modifier = Modifier.padding(bottom = 14.dp))
            }
            v12Advice(s)?.let { StockLine(it, Modifier.padding(start = 10.dp, top = 6.dp, bottom = 10.dp)) }
            if (s.spark.size >= 2) {
                Sparkline(s.spark, c.on, Modifier.padding(start = 10.dp, top = 20.dp).fillMaxWidth().height(if (wide) 180.dp else 90.dp))
                StockLine("The last 30 days", Modifier.padding(start = 10.dp, top = 8.dp), if (c === Stock.Night) NovaColors.Muted else c.quiet)
            }
            for ((name, value) in StockV12Facts.of(s, carLine, System.currentTimeMillis())) StockListRow(name) { StockLine(value) }
        }
    }
}
