package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.car.Tariff
import org.oceanlive.nova.icc.OffPeak
import java.time.LocalDate
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale

/** A plan's day, as the rates and the charge schedule show it: one bar, low and green where a kWh costs least, high and red where it costs most. */

/** Pure: how dear price [number] is among [all] of a season, 0 the least, 1 the most. */
internal fun dearness(all: List<Int>, number: Int): Float = if (all.size < 2) 0f else 1f - all.indexOf(number).coerceAtLeast(0) / (all.size - 1f)

/** Pure: what a season's prices are called, dearest first. More than three have no names of their own: null. */
internal fun priceNames(count: Int): List<String>? = when (count) {
    1 -> listOf("All day")
    2 -> listOf("Peak", "Off-peak")
    3 -> listOf("Peak", "Off-peak", "Super off-peak")
    else -> null
}

@Composable
internal fun priceColor(dear: Float): Color {
    val night = energyInk.luminance() > .5f
    val gold = if (night) chargeGold else Color(0xffc98a1b); val red = if (night) Color(0xffef6f5e) else Color(0xffc23b2e)
    return if (dear <= .5f) lerp(mint, gold, dear * 2) else lerp(gold, red, dear * 2 - 1)
}

/** Pure: a season's months in words: "Jun – Oct", or each of them where they don't follow each other. */
internal fun seasonName(t: Tariff, season: Int): String {
    val m = t.inOrder(season).ifEmpty { return "" }
    fun name(i: Int) = Month.of(i + 1).getDisplayName(TextStyle.SHORT, Locale.getDefault()).trimEnd('.')
    val run = m.zipWithNext().all { (a, b) -> b == (a + 1) % 12 }
    return when { m.size == 1 -> name(m[0]); run -> "${name(m.first())} – ${name(m.last())}"; else -> m.joinToString(", ") { name(it) } }
}

/** What the two kinds of days of a plan are called. */
internal fun weekName(t: Tariff): String = if (t.workSaturday) "Monday to Saturday" else "Weekdays"
internal fun weekendName(t: Tariff): String = if (t.workSaturday) "Sundays" else "Weekends"

/** Weekdays and the weekend of [season]; one bar where they are the same. [minute]: now, on the bar of [today]. */
@Composable
internal fun PlanBars(t: Tariff, season: Tariff.Season, h24: Boolean, today: LocalDate? = null, minute: Int? = null) {
    val all = t.numbers(season)
    val off = today != null && t.countsAsWeekend(today)
    if (season.week == season.weekend) PlanBar("Every day", t, season.week, all, h24, minute)
    else {
        PlanBar(weekName(t), t, season.week, all, h24, minute.takeIf { !off }, times = false)
        PlanBar(weekendName(t), t, season.weekend, all, h24, minute.takeIf { off })
    }
}

@Composable
private fun PlanBar(name: String, t: Tariff, day: Tariff.Day, all: List<Int>, h24: Boolean, minute: Int?, times: Boolean = true) {
    val money = energyMoney
    val colors = day.parts.map { priceColor(dearness(all, it.price)) }
    val ink = energyInk
    val spoken = Lang.t(name) + ": " + day.parts.mapIndexed { i, p -> "${OffPeak.clock(p.from, h24)}, ${money.rate(t.price(p.price))}" }.joinToString(". ")
    Column(Modifier.fillMaxWidth().padding(top = 16.dp).semantics { contentDescription = spoken }) {
        Text(name, color = energyQuiet, fontSize = 20.sp, modifier = Modifier.padding(bottom = 4.dp))
        Canvas(Modifier.fillMaxWidth().height(40.dp)) {
            val gap = 2.dp.toPx()
            day.parts.forEachIndexed { i, p ->
                val h = size.height * (.35f + .65f * dearness(all, p.price))
                val x = size.width * p.from / Tariff.DAY; val w = size.width * (day.end(i) - p.from) / Tariff.DAY
                drawRoundRect(colors[i], Offset(x + gap / 2, size.height - h), Size((w - gap).coerceAtLeast(1f), h), CornerRadius(4.dp.toPx()))
            }
            val w = 4.dp.toPx()
            if (minute != null) drawRoundRect(ink, Offset((size.width * minute / Tariff.DAY - w / 2).coerceIn(0f, size.width - w), 0f), Size(w, size.height), CornerRadius(w / 2))
        }
        if (times) DayTimes(h24)
    }
}

@Composable
internal fun DayTimes(h24: Boolean) = Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
    for (at in listOf(0, 360, 720, 1080, 1440)) Text(OffPeak.clock(at % 1440, h24), color = NovaColors.Muted, fontFamily = Body, fontSize = if (Stock.on) StockType.Small else NovaType.Label)
}

/** What the colors stand for: each price with its name. */
@Composable
internal fun PlanPrices(t: Tariff, season: Tariff.Season) {
    val all = t.numbers(season); val names = priceNames(all.size); val money = energyMoney
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(26.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        all.forEachIndexed { i, n ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(16.dp).background(priceColor(dearness(all, n)), RoundedCornerShape(4.dp)))
                Text(listOfNotNull(names?.get(i)?.let { Lang.t(it) }, Lang.value(money.rate(t.price(n)))).joinToString("  "), color = energyInk, fontSize = 20.sp)
            }
        }
    }
}
