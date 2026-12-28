package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import org.oceanlive.nova.icc.LiveCatalog as Catalog
import org.oceanlive.nova.car.*
import org.oceanlive.nova.cluster.Units
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalContext
import org.oceanlive.nova.Prefs
import org.oceanlive.nova.obd.Battery
import java.text.DateFormat
import java.util.Date

internal enum class BatterySection { Overview, Pack, Thermal, Parked }

@Composable internal fun EnergyBattery(
    section: BatterySection, select: (BatterySection) -> Unit, openDetail: (String) -> Unit,
    live: EnergyData, charges: List<ChargeSession>, parking: List<ParkObservation>, units: Units,
    temperature: Metric?, remaining: Metric?, aux: Metric?, fromNow: Boolean = false
) {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    val model = remember(context, preview) { if (preview) Battery.BIG else Battery.of(Prefs(context).obdBattery) }
    val estimate = remember(charges, model) { capacityEstimate(charges, model.usableKwh) }
    val pack = { select(BatterySection.Pack) }
    val ink = energyInk
    val quiet = energyQuiet
    val panel = tile
    if (section != BatterySection.Overview) {
        if (!preview) androidx.activity.compose.BackHandler { select(BatterySection.Overview) }
        EnergyLink(if (fromNow) "‹  Now" else "‹  Battery overview", ink) { select(BatterySection.Overview) }
    }
    if (section == BatterySection.Overview) {
        Column(Modifier.clickable(onClick = pack).then(panel)) {
            Heading("High-voltage battery  ›")
            Metrics(Metric("Charge", live.soc?.let { "%.0f%%".format(it) } ?: "—"),
                remaining ?: Metric("Usable energy", "—"),
                Metric("Battery health", estimate?.let { "%.1f%%".format(it.percent) } ?: "—",
                    if (estimate == null) "Learning" else "Estimated"), stable = true)
            Level(live.soc, reserve = true, showPercent = false)
        }
        val auxStatus = aux ?: Metric("12 V battery", live.auxSoc?.let { "%.0f%%".format(it) } ?: "—",
            live.health?.name, status = when (live.health) {
                V12Health.Weak, V12Health.Critical -> Color(0xffe55751)
                else -> null
            })
        Metrics((temperature ?: Metric("Pack temperature", "—")).copy(onClick = { select(BatterySection.Thermal) }),
            auxStatus.copy(onClick = { openDetail("12v") }), cards = true, stable = true)
        Column(Modifier.clickable { select(BatterySection.Parked) }.then(panel)) {
            Heading("While parked  ›")
            val last = parking.firstOrNull()
            Metrics(Metric("Observed time", last?.let { duration(it.ms) } ?: "—"),
                Metric("Energy used", last?.let { "%.3f kWh".format(it.kwh) } ?: "—"),
                Metric("Average draw", last?.let { "%.0f W".format(it.watts) } ?: "—"), stable = true)
        }
        EnergyLink("BatteryBuddy", ink) { openDetail("dash") }
        return
    }
    if (section == BatterySection.Parked) {
        ParkedDetails(parking)
        return
    }
    @Composable fun Thermal() {
        Column(panel) {
            Heading("Thermal management")
            Metrics(Metric("Coldest", live.cold?.let { energyTemperature(it, units) } ?: "—", tint = packBlue),
                temperature?.copy(label = "Pack average") ?: Metric("Pack average", "—"),
                Metric("Warmest", live.hot?.let { energyTemperature(it, units) } ?: "—", tint = packAmber), stable = true)
            TemperatureBar(live, units)
            Metrics(Metric("Coolant inlet", live.coolant?.let { energyTemperature(it, units) } ?: "—"),
                Metric("Temperature spread", packSpread(live)?.let {
                    if (units == Units.MI) "%.1f °F".format(it * 1.8) else "%.1f °C".format(it)
                } ?: "—"), stable = true)
            val normal = if (units == Units.MI) "59–95 °F" else "15–35 °C"
            Text("White marker shows the average. Dots show the coldest and warmest readings when available.", color = quiet)
            Text("$normal is a general reference range. Follow vehicle warnings.", color = quiet)
        }
    }
    if (section == BatterySection.Thermal) Thermal()
    Column(panel) {
        Heading("Battery health")
        Metrics(Metric("Estimated health", estimate?.let { "%.1f%%".format(it.percent) } ?: "Learning"),
            Metric("Estimated degradation", estimate?.percent?.takeIf { it <= 100 }?.let { "%.1f%%".format(100 - it) } ?: "—"),
            Metric("Qualifying charges", estimate?.samples?.toString() ?: "Fewer than 2"), stable = true)
        Metrics(Metric("Rated usable capacity", "%.1f kWh".format(model.usableKwh), model.label),
            Metric("Estimated usable capacity", estimate?.let { "%.1f kWh".format(it.usable) } ?: "—"), stable = true)
        Text("Uses the median capacity from at least two measured charges that each added 20 percentage points or more. Incomplete and estimated charges are excluded.", color = quiet)
        if (estimate != null && estimate.percent > 100) Text("Above rated capacity. Check the selected battery model.", color = quiet)
    }
    Column(panel) {
        Heading("High-voltage battery")
        Metrics(Metric("Voltage", live.volts?.let { "%.1f V".format(it) } ?: "—", "Unconfirmed".takeIf { Catalog.PACK_V in live.unconfirmed }),
            Metric("Current", live.amps?.let { "%.1f A".format(it) } ?: "—", "Unconfirmed".takeIf { Catalog.PACK_A in live.unconfirmed }), stable = true)
    }
    Column(panel) {
        Heading("Cell balance")
        Metrics(Metric("Voltage spread", live.spread?.let { "%.0f mV".format(it) } ?: "—"),
            Metric("Lowest cell", live.minimum?.let { "%.3f V".format(it) } ?: "—"),
            Metric("Highest cell", live.maximum?.let { "%.3f V".format(it) } ?: "—"), stable = true)
    }
    if (section == BatterySection.Pack) Thermal()
    EnergyLink("Advanced pack readings", ink) { openDetail("pack") }
}

private fun duration(ms: Long): String {
    val minutes = ms / 60000
    return if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
}

@Composable private fun ParkedDetails(parking: List<ParkObservation>) {
    Column(tile) {
        Heading("While parked")
        val time = parking.sumOf { it.ms }
        val total = parking.sumOf { it.kwh }
        val days = remember(parking) { if (parking.isEmpty()) 0 else observedDays(parking) }
        Metrics(Metric("Observed time", if (time > 0) duration(time) else "—"),
            Metric("Energy used", if (time > 0) "%.3f kWh".format(total) else "—"), stable = true)
        Metrics(Metric("Average draw", if (time > 0) "%.0f W".format(total * 3_600_000_000.0 / time) else "—"),
            Metric("Average per observed day", if (days > 0) "%.3f kWh".format(total / days) else "—"), stable = true)
        Text(if (time > 0) "Observed time in Park only. Charging, sleep and gaps are excluded."
            else "Waiting for a minute of parked readings.", color = energyQuiet)
    }
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    for (sample in parking) Column(tile) {
        Heading("Through " + date.format(Date(sample.end)))
        Metrics(Metric("Observed time", duration(sample.ms)), Metric("Energy used", "%.3f kWh".format(sample.kwh)),
            Metric("Average draw", "%.0f W".format(sample.watts)), stable = true)
    }
}

internal val packBlue = Color(0xff53acfa)
private val packAmber = Color(0xffffad46)

internal fun packSpread(live: EnergyData): Double? {
    val low = live.cold ?: return null
    val high = live.hot ?: return null
    return (high - low).takeIf { it.isFinite() && it >= 0 }
}

// Fixed scale so that the same temperature stays in the same place across readings.
// Clamp only the graphic. Numbers above it always show the actual readings.
internal fun temperaturePosition(c: Double) = (c / 50.0).coerceIn(0.0, 1.0).toFloat()

@Composable private fun TemperatureBar(live: EnergyData, units: Units) {
    val average = live.temperature?.takeIf { it.isFinite() }
    val confirmed = Catalog.PACK_TEMP !in live.unconfirmed
    val marker = if (confirmed) average else null
    val neutral = energyQuiet.copy(alpha = .3f)
    val green = mint
    val spread = packSpread(live)
    Column(Modifier.fillMaxWidth().padding(bottom = 18.dp)) {
        Canvas(Modifier.fillMaxWidth().padding(horizontal = 10.dp).height(46.dp)) {
            fun x(c: Double) = temperaturePosition(c) * size.width
            val brush = if (marker == null && spread == null) Brush.horizontalGradient(listOf(neutral, neutral))
                else Brush.horizontalGradient(0f to packBlue, .27f to packBlue, .33f to green, .67f to green,
                    .73f to packAmber, 1f to packAmber)
            drawRoundRect(brush, topLeft = Offset(0f, center.y - 9.dp.toPx()),
                size = androidx.compose.ui.geometry.Size(size.width, 18.dp.toPx()), cornerRadius = CornerRadius(9.dp.toPx()))
            if (spread != null) {
                val start = Offset(x(live.cold!!), center.y)
                val end = Offset(x(live.hot!!), center.y)
                drawLine(Color.Black.copy(alpha = .65f), start, end, 4.dp.toPx())
                for (point in listOf(start, end)) drawCircle(Color.Black, 5.dp.toPx(), point)
            }
            marker?.let {
                val a = Offset(x(it), 4.dp.toPx())
                val b = Offset(x(it), size.height - a.y)
                drawLine(Color.Black, a, b, 10.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
                drawLine(Color.White, a, b, 5.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().height(34.dp)) {
            for (c in listOf(0, 15, 35, 50)) {
                val label = if (units == Units.MI) "${c * 9 / 5 + 32} °F" else "$c °C"
                val left = (maxWidth - 20.dp) * temperaturePosition(c.toDouble()) + 10.dp - 46.dp
                Text(label, color = energyQuiet, fontSize = 20.sp,
                    modifier = Modifier.offset(x = left.coerceIn(0.dp, (maxWidth - 92.dp).coerceAtLeast(0.dp))).width(92.dp),
                    textAlign = when (c) {
                        0 -> androidx.compose.ui.text.style.TextAlign.Start
                        50 -> androidx.compose.ui.text.style.TextAlign.End
                        else -> androidx.compose.ui.text.style.TextAlign.Center
                    })
            }
        }
    }
}
