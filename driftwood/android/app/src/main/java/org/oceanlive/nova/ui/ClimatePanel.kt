package org.oceanlive.nova.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.oceanlive.nova.icc.CarButtonsRunner
import org.oceanlive.nova.icc.ClimateActions
import org.oceanlive.nova.icc.ClimateColours
import org.oceanlive.nova.icc.ClimateControl
import org.oceanlive.nova.icc.ClimateControl.Control
import org.oceanlive.nova.icc.ClimateProgram
import org.oceanlive.nova.icc.ClimatePrograms
import org.oceanlive.nova.icc.ClimatePages
import org.oceanlive.nova.icc.LiveCatalog
import org.oceanlive.nova.icc.LiveCarData
import org.oceanlive.nova.icc.StripIcons
import org.oceanlive.nova.icc.VhalBridge

private val Sheen = Brush.verticalGradient(listOf(Color.White.copy(alpha = .05f), Color.Transparent, Color.Black.copy(alpha = .08f)))
/** The panel's quieter words (white, a little faded). */
private val Quiet = Color.White.copy(alpha = .92f)

/**
 * The full climate screen's controls (ui/ClimateScreen.kt, opened from the climate display strip's Climate place): the
 * strip's own colours (icc/ClimateColours.kt: Driftwood's teal) and every control in one place: both temperatures with − and +, fan, A/C, AUTO,
 * recirculation, front and rear defrost, both seat heats, wheel heat, the five airflow modes and MAX A/C. Everything
 * goes through the confirmed paths only (VhalBridge.writeClimate, ClimateControl.setTemp through CarButtonsRunner.temp,
 * ClimateActions), any gear, never in Demo. The states shown are the car's readings ([live]).
 */
@Composable
fun ClimateFullPanel(live: Map<String, LiveCarData.Value>, fahrenheit: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var msg by remember { mutableStateOf("") }
    LaunchedEffect(msg) { if (msg.isNotEmpty()) { delay(4000); msg = "" } }
    val seats by ClimateActions.seats.collectAsState()
    val max by ClimateActions.maxAc.collectAsState()
    fun raw(prop: String) = live[prop]?.raw
    val driverT = ClimatePages.tempOf(raw(ClimateControl.Temp.DRIVER.status))
    val passengerT = ClimatePages.tempOf(raw(ClimateControl.Temp.PASSENGER.status))
    val fan = ClimatePages.intOf(raw(LiveCatalog.FAN), 0..7)
    val airflow = ClimatePages.intOf(raw(ClimateControl.AIRFLOW_DRIVER_STATUS), 1..5)
    fun on(c: Control): Boolean? = LiveCatalog.CLIMATE_STATUS[c]?.let { ClimatePages.onOff(raw(it)) }
    LaunchedEffect(live) {
        ClimateActions.observe(ClimatePages.Readings(driverT = driverT, passengerT = passengerT, fan = fan, airflow = airflow,
            toggles = Control.entries.filter { it.toggle }.associateWith { on(it) }))
    }
    fun result(label: String): (VhalBridge.Result) -> Unit = { r -> if (r is VhalBridge.Result.Err) msg = "$label: ${r.message}" }

    val look = LocalNovaLook.current
    val colours = remember(look) { ClimateColours.of(look) }
    val ground = remember(colours) { Brush.horizontalGradient(listOf(colours.end, colours.mid, colours.end)) }
    CompositionLocalProvider(LocalClimateColours provides colours) {
    Column(modifier.background(ground, RoundedCornerShape(28.dp)).background(Sheen, RoundedCornerShape(28.dp)).padding(22.dp)) {
        // temperatures and fan
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            TempBlock("Driver", driverT, fahrenheit) { CarButtonsRunner.temp(true, it) }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Fan", color = Quiet, fontSize = NovaType.Body)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    // through the fan step the strip and the rocker use: lower than 1 turns the A/C off (ClimateControl.fanPlan)
                    RoundKey("−", "Fan slower") { CarButtonsRunner.fan(-1) }
                    Icon(Modifier.size(40.dp), on = (fan ?: 0) > 0) { c, p, x, y, s -> StripIcons.fan(c, p, x, y, s) }
                    Text(fan?.let { if (it == 0) "Off" else "$it" } ?: "-", color = Color.White, fontSize = 30.sp,
                        fontWeight = FontWeight.Bold, modifier = Modifier.widthIn(min = 44.dp), textAlign = TextAlign.Center)
                    RoundKey("+", "Fan faster") { CarButtonsRunner.fan(1) }
                }
            }
            TempBlock("Passenger", passengerT, fahrenheit) { CarButtonsRunner.temp(false, it) }
        }
        // ten minutes each, then the climate from before comes back (icc/ClimatePrograms.kt)
        val program by ClimatePrograms.state.collectAsState()
        val busy by ClimatePrograms.busy.collectAsState()
        Row(Modifier.fillMaxWidth().padding(top = 22.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (k in ClimateProgram.Kind.entries) {
                val runs = ClimatePrograms.shows(k, program, busy)
                Tile(if (runs && program.kind == k) "${k.title}: ${programLine(k, program)}" else k.title, runs, Modifier.weight(1f),
                    if (k == ClimateProgram.Kind.WARM) ({ c, p, x, y, s -> StripIcons.seatHeat(c, p, x, y, s, 0, mirror = false) }) else ({ c, p, x, y, s -> StripIcons.frontDefrost(c, p, x, y, s) })) {
                    ClimatePrograms.press(k) { _, words -> msg = words }
                }
            }
        }
        // toggles
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Tile("A/C", on(Control.AC), Modifier.weight(1f), { c, p, x, y, s -> StripIcons.snowflake(c, p, x, y, s) }) { ClimateActions.send(Control.AC, 1, result("A/C")) }
            Tile("AUTO", on(Control.AUTO), Modifier.weight(1f), null) { ClimateActions.send(Control.AUTO, 1, result("AUTO")) }
            Tile("Recirculate", on(Control.RECIRC), Modifier.weight(1f), { c, p, x, y, s -> StripIcons.recirc(c, p, x, y, s) }) { ClimateActions.send(Control.RECIRC, 1, result("Recirculate")) }
            Tile("MAX A/C", max.engaged, Modifier.weight(1f), { c, p, x, y, s -> StripIcons.snowflake(c, p, x, y, s) }) { ClimateActions.pressMaxAc { msg = it } }
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Tile("Front defrost", on(Control.FRONT_DEFROST), Modifier.weight(1f), { c, p, x, y, s -> StripIcons.frontDefrost(c, p, x, y, s) }) { ClimateActions.frontDefrost(on(Control.FRONT_DEFROST), result("Front defrost")) }
            Tile("Rear defrost", on(Control.REAR_DEFROST), Modifier.weight(1f), { c, p, x, y, s -> StripIcons.rearDefrost(c, p, x, y, s) }) { ClimateActions.send(Control.REAR_DEFROST, 1, result("Rear defrost")) }
            Tile("Wheel heat", on(Control.WHEEL_HEAT), Modifier.weight(1f), { c, p, x, y, s -> StripIcons.wheelHeat(c, p, x, y, s) }) { ClimateActions.send(Control.WHEEL_HEAT, 1, result("Wheel heat")) }
        }
        // seats
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (driver in listOf(true, false)) {
                val level = seats[driver]           // null: no seat press seen since Driftwood started, so not known
                val c = if (driver) Control.DRIVER_SEAT_HEAT else Control.PASSENGER_SEAT_HEAT
                Tile(Lang.t(if (driver) "Driver seat" else "Passenger seat") + " " + when (level) { null -> "–"; 0 -> Lang.t("off"); else -> "$level" },
                    level?.let { it > 0 }, Modifier.weight(1f),
                    { cv, p, x, y, s -> StripIcons.seatHeat(cv, p, x, y, s, level ?: 0, mirror = !driver) }) {
                    ClimateActions.send(c, ClimatePages.seatNext(level), result(c.label))
                }
            }
        }
        // airflow
        Text(Lang.t("Airflow") + (ClimateControl.airflowLabel(airflow)?.let { ": ${Lang.t(it)}" } ?: ""), color = Quiet,
            fontSize = NovaType.Body, modifier = Modifier.padding(top = 18.dp))
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (m in 1..5) {
                Tile(ClimateControl.airflowLabel(m)?.let { Lang.t(it) } ?: "$m", airflow == m, Modifier.weight(1f),
                    { c, p, x, y, s -> StripIcons.airflow(c, p, x, y, s, m, mirror = false) }, small = true) {
                    ClimateActions.send(Control.AIRFLOW, m, result("Airflow"))
                }
            }
        }
        if (msg.isNotEmpty()) Text(msg, color = Color(0xFFFFE6B0), fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 12.dp))
    }
    }
}

/** The line of [k], a program of ten minutes: what it does, or how long it still runs. */
@Composable
internal fun programLine(k: ClimateProgram.Kind, s: ClimateProgram.State): String {
    var at by remember(s.since, s.kind) { mutableStateOf(ClimatePrograms.clock()) }
    if (s.kind == k && !LocalInspectionMode.current) WhileShown { while (true) { at = ClimatePrograms.clock(); delay(5_000) } }
    return ClimateProgram.line(k, s, at)
}

/** The panel's colours, for its tiles. */
private val LocalClimateColours = staticCompositionLocalOf { ClimateColours.of(NovaLooks.Driftwood) }

private typealias IconDraw = (android.graphics.Canvas, Paint, Float, Float, Float) -> Unit

@Composable
internal fun MaxAcSymbol(modifier: Modifier, colour: Color) =
    Icon(modifier, true, colour, StripIcons::snowflake)

@Composable
private fun Icon(modifier: Modifier, on: Boolean?, colour: Color = Color.White, draw: IconDraw) {
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE } }
    Canvas(modifier) {
        paint.color = colour.toArgb()
        paint.alpha = if (on == true) 255 else 180
        paint.strokeWidth = size.minDimension / 14f
        drawIcon(paint, draw)
    }
}

private fun DrawScope.drawIcon(paint: Paint, draw: IconDraw) {
    drawIntoCanvas { draw(it.nativeCanvas, paint, center.x, center.y, size.minDimension * .9f) }
}

@Composable
private fun RoundKey(text: String, description: String, onClick: () -> Unit) {
    Box(Modifier.size(56.dp).border(1.5.dp, Color.White.copy(alpha = .6f), CircleShape).press(onClick = onClick)
        .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        Text(text, color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun TempBlock(who: String, celsius: Double?, fahrenheit: Boolean, step: (Int) -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(who, color = Quiet, fontSize = NovaType.Body)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RoundKey("−", "$who cooler") { step(-1) }
            Text(ClimateControl.tempDisplay(celsius, fahrenheit), color = Color.White, fontSize = 44.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.widthIn(min = 96.dp).semantics { contentDescription = "$who temperature ${ClimateControl.tempDisplay(celsius, fahrenheit)}" },
                textAlign = TextAlign.Center)
            RoundKey("+", "$who warmer") { step(1) }
        }
    }
}

@Composable
private fun Tile(label: String, on: Boolean?, modifier: Modifier, icon: IconDraw?, small: Boolean = false, onClick: () -> Unit) {
    // on: a lit tile in the look's bright colour (Sea foam) with dark words, so its state reads at a glance
    val c = LocalClimateColours.current
    val words = if (on == true) c.onText else Quiet
    val h: Dp = if (small) 96.dp else 84.dp
    val shape = RoundedCornerShape(20.dp)
    Column(modifier.heightIn(min = h)
        .background(if (on == true) c.onFill else Color.White.copy(alpha = .06f), shape)
        .border(1.dp, if (on == true) c.onFill else Color.White.copy(alpha = .3f), shape)
        .press(onClick = onClick)
        .semantics { contentDescription = "$label, ${when (on) { true -> "on"; false -> "off"; null -> "state not known" }}" }
        .padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        if (icon != null) Icon(Modifier.size(if (small) 40.dp else 34.dp), on, words, icon)
        Text(label, color = words, fontSize = if (small) NovaType.Caption else NovaType.Body,
            fontWeight = if (on == true) FontWeight.Bold else FontWeight.Normal, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = if (icon != null) 6.dp else 0.dp))
    }
}
