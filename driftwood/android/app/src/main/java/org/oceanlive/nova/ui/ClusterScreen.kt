package org.oceanlive.nova.ui

import android.os.SystemClock
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.oceanlive.nova.Demo
import org.oceanlive.nova.Hub
import org.oceanlive.nova.cluster.CameraStatus
import org.oceanlive.nova.cluster.ClusterConfig
import org.oceanlive.nova.cluster.ClusterDemo
import org.oceanlive.nova.cluster.ClusterMode
import org.oceanlive.nova.cluster.ClusterModel
import org.oceanlive.nova.cluster.ClusterView
import org.oceanlive.nova.cluster.Camera2ReverseCamera
import org.oceanlive.nova.cluster.DemoReverseCamera
import org.oceanlive.nova.cluster.Efficiency
import org.oceanlive.nova.cluster.ReverseCameraSource
import org.oceanlive.nova.cluster.Telltale
import org.oceanlive.nova.cluster.Trips
import org.oceanlive.nova.cluster.rememberReverseVisible
import org.oceanlive.nova.nav.Maneuver
import org.oceanlive.nova.nav.NavNotifications
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * The driver display (instrument cluster). Same look as the launcher: navy with the blueprint grid,
 * frosted glass, the cyan light bar, Space Grotesk numbers.
 *
 * THE NO-VIDEO RULE: this screen is only Nova's own Compose drawing. No other app's surfaces, no media or
 * video players, no web views, no Presentation of anyone else's content, no casting. The only moving
 * picture is the reverse camera ([ReverseCameraSource.Feed]), composed only while [rememberReverseVisible]
 * says so (gear R, plus a 1 s hold). ClusterNoVideoTest enforces it.
 */

/** The design frame: everything is laid out for a display this many units tall, then scaled to the real one. */
const val CLUSTER_DESIGN_HEIGHT = 480f

/** The live driver display: car data from Hub (or the Demo drive), turn-by-turn, settings, heartbeat. */
@Composable
fun ClusterApp(preview: Boolean = false, onClose: () -> Unit = {}) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { ClusterConfig.load(context); NavNotifications.checkAccess(context) }
    val demoOn by Demo.on.collectAsState()
    val live by Hub.state.collectAsState()
    val signals = rememberCarSignals()          // the car's own live values over the head unit's (icc/LiveData.kt)
    val nav by NavNotifications.maneuver.collectAsState()
    val settings by ClusterConfig.settings.collectAsState()
    // The demo drives (cluster/ClusterDemo.kt); so does the preview when no car is connected.
    val useDemo = demoOn || (preview && !live.linkUp)
    var demo by remember { mutableStateOf<ClusterDemo.Frame?>(null) }
    LaunchedEffect(useDemo) {
        if (!useDemo) { demo = null; return@LaunchedEffect }
        val t0 = SystemClock.elapsedRealtime()
        while (true) {
            demo = ClusterDemo.frame((SystemClock.elapsedRealtime() - t0) / 1000.0)
            delay(200)
        }
    }
    val state = demo?.state ?: live
    // the car's own data has the last charge's rate where the pack's power goes: no power is better than that one
    val source by org.oceanlive.nova.CarSource.current.collectAsState()
    val from by org.oceanlive.nova.CarFeed.from.collectAsState()
    val sig = demo?.signals ?: remember(signals, source, from) {
        ClusterModel.drivePower(signals, org.oceanlive.nova.car.TripLog.powerIsChargeRate(source, from))
    }
    val maneuver = if (demo != null) demo?.maneuver else nav
    // the trip meter, twice a second
    var trip by remember { mutableStateOf(Trips.stats()) }
    val latest by rememberUpdatedState(state to sig)
    // the demo's kilometres and energy never go in the car's trip: a meter of their own; the preview only shows the car's
    val demoTrip = remember(useDemo) { org.oceanlive.nova.cluster.TripMeter() }
    val feed by rememberUpdatedState(if (useDemo) demoTrip else null)
    LaunchedEffect(Unit) {
        while (true) {
            val (st, sg) = latest
            val v = ClusterModel.view(st, sg, null)
            val own = feed
            if (own != null) {
                if (v.ready) own.add(SystemClock.elapsedRealtime(), v.driveKw, st.vehicle?.speedKmh)
                trip = org.oceanlive.nova.cluster.TripStats(own.recentWhPerKm, own.tripWhPerKm, own.tripKm)
            } else {
                if (!preview) Trips.feed(SystemClock.elapsedRealtime(), v.ready, v.driveKw, st.vehicle?.speedKmh, known = st.linkUp && st.vehicle != null)
                trip = Trips.stats()
            }
            delay(500)
        }
    }
    // Fail-safe heartbeat: proves this UI still draws frames. NovaService passes it to the supervisor, which
    // drops the driver display back to the stock cluster when it stops (docs/nova-app.md, "Driver display").
    if (!preview) LaunchedEffect(Unit) {
        while (true) {
            withFrameNanos { Hub.clusterFrame(SystemClock.elapsedRealtime()) }
            delay(100)
        }
    }
    val camera = remember(useDemo) { if (useDemo) DemoReverseCamera() else Camera2ReverseCamera(context) }
    Box(Modifier.fillMaxSize()) {
        // dog mode (icc/DogMode.kt): its calm card in place of the gauges while it runs (Park only), then back
        val dog by org.oceanlive.nova.icc.DogMode.state.collectAsState()
        if (dog.active && !preview) DogClusterCard(dog)
        else ClusterScreen(ClusterModel.view(state, sig, maneuver, settings, trip), camera, demo = useDemo)
        if (preview) {
            Text("Preview · tap to close", fontFamily = Body, fontSize = 13.sp, color = NovaColors.Ink,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp).glass(PillShape, NovaColors.GlassDark)
                    .press(onClick = onClose).padding(horizontal = 16.dp, vertical = 8.dp))
        }
    }
}

/**
 * The driver display for one [view]. Resolution-independent: the content is laid out in a frame
 * [CLUSTER_DESIGN_HEIGHT] units tall (as wide as the display's aspect makes it) and scaled to fit, so
 * 1920 x 720, 1280 x 480 and 1440 x 540 all look the same, only sharper or softer.
 */
@Composable
fun ClusterScreen(view: ClusterView, camera: ReverseCameraSource, demo: Boolean = false) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val px = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        CompositionLocalProvider(LocalDensity provides Density(px / CLUSTER_DESIGN_HEIGHT, 1f)) {
            Box(Modifier.fillMaxSize()) {
                Backdrop()
                ClusterFrame(view, camera, demo)
            }
        }
    }
}

@Composable
private fun ClusterFrame(view: ClusterView, camera: ReverseCameraSource, demo: Boolean) {
    // The camera panel follows the gear through the gate: on in R, off 1 s after leaving it.
    val showCamera = rememberReverseVisible(view.gear)
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 26.dp, vertical = 16.dp)) {
        val side = (maxWidth * .29f).coerceIn(280.dp, 420.dp)
        Column(Modifier.fillMaxSize()) {
            TopRow(view)
            Spacer(Modifier.height(10.dp))
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                if (showCamera) {
                    ReverseSide(view, Modifier.width(side).fillMaxHeight())
                    CameraPanel(camera, demo, Modifier.weight(1f).fillMaxHeight())
                } else {
                    when (view.mode) {
                        ClusterMode.PARK, ClusterMode.CHARGING -> TripPanel(view, Modifier.width(side).fillMaxHeight())
                        else -> PowerPanel(view, Modifier.width(side).fillMaxHeight())
                    }
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        if (view.mode == ClusterMode.DRIVE) SpeedBlock(view) else ParkBlock(view)
                    }
                    Column(Modifier.width(side).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        val m = view.maneuver
                        if (m != null) {
                            NavPanel(m, Modifier.weight(1f).fillMaxWidth())
                            BatteryStrip(view, Modifier.fillMaxWidth())
                        } else BatteryPanel(view, Modifier.weight(1f).fillMaxWidth())
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Footer(view, demo)
        }
    }
}

/** Turn signals at the far ends, the warning lights in the middle. */
@Composable
private fun TopRow(view: ClusterView) {
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        TurnSignal(Telltale.TURN_LEFT, view.turnLeft)
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.semantics { contentDescription = "Warning lights" }) {
            for (t in view.lights) TelltaleIcon(t, 34.dp)
        }
        Spacer(Modifier.weight(1f))
        TurnSignal(Telltale.TURN_RIGHT, view.turnRight)
    }
}

/**
 * A turn signal arrow, blinking at 1.5 Hz while on (solid in the screenshot tests). With Motion effects off it still
 * blinks, plainly on and off: two redraws a blink instead of every frame.
 */
@Composable
private fun TurnSignal(t: Telltale, on: Boolean) {
    val motion = LocalMotion.current
    // the blink is applied in the layer (read while drawing): no recomposition of the cluster row per frame
    val blink: androidx.compose.runtime.State<Float>? = if (on && motion) {
        rememberInfiniteTransition(label = "blink").animateFloat(1f, .12f,
            infiniteRepeatable(tween(330, easing = LinearEasing), RepeatMode.Reverse), label = "blink")
    } else null
    val lit = remember { mutableStateOf(true) }
    val still = androidx.compose.ui.platform.LocalInspectionMode.current
    if (on && !motion && !still) LaunchedEffect(Unit) {
        lit.value = true
        while (true) { delay(330); lit.value = !lit.value }
    }
    Box(Modifier.size(width = 64.dp, height = 44.dp), contentAlignment = Alignment.Center) {
        if (on) TelltaleIcon(t, 44.dp, when {
            blink != null -> Modifier.graphicsLayer { alpha = blink.value }
            still -> Modifier
            else -> Modifier.graphicsLayer { alpha = if (motion || lit.value) 1f else .12f }
        })
    }
}

/** Big speed, its unit, the gear and the ready state, over the light bar. */
@Composable
private fun SpeedBlock(view: ClusterView) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(view.speed?.toString() ?: "–", fontFamily = Display, fontWeight = FontWeight.Light, fontSize = 150.sp,
            letterSpacing = (-6).sp, color = NovaColors.Ink, maxLines = 1,
            modifier = Modifier.semantics { contentDescription = "Speed ${view.speed ?: "unknown"} ${view.units.speed}" })
        Text(view.units.speed, fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 20.sp, letterSpacing = 2.sp,
            color = NovaColors.Muted, modifier = Modifier.offset(y = (-14).dp))
        LightBar(Modifier.width(300.dp).offset(y = (-14).dp))
        GearSelector(view.gear)
        Spacer(Modifier.height(10.dp))
        ReadyLine(view)
        view.cruise?.let { Spacer(Modifier.height(8.dp)); CruiseLine(it, view.units) }
    }
}

/** The car's own adaptive cruise: state, set speed, gap and the car ahead. Shows only what the ICC reports. */
@Composable
private fun CruiseLine(c: org.oceanlive.nova.cluster.CruiseView, units: org.oceanlive.nova.cluster.Units) {
    val color = when (c.status) {
        org.oceanlive.nova.icc.Cruise.Status.ACTIVE -> NovaColors.Good
        org.oceanlive.nova.icc.Cruise.Status.OVERRIDE, org.oceanlive.nova.icc.Cruise.Status.FAULT -> NovaColors.Warn
        else -> NovaColors.Muted
    }
    val text = c.text(units)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.semantics { contentDescription = text }) {
        Dot(color)
        Text(text, fontFamily = Body, fontSize = 15.sp, color = color, maxLines = 1)
    }
}

@Composable
private fun ReadyLine(view: ClusterView) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Dot(if (view.charging) NovaColors.Good else if (view.ready) NovaColors.Good else NovaColors.Warn)
        Text(view.stateText, fontFamily = Body, fontSize = 15.sp, color = NovaColors.Muted, maxLines = 1)
    }
}

/** Parked or charging: the car in light, the gear and the state. */
@Composable
private fun ParkBlock(view: ClusterView) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(contentAlignment = Alignment.BottomCenter) {
            CarDrawing(Modifier.width(400.dp), animate = false)
            LightBar(Modifier.width(360.dp).offset(y = 18.dp))
        }
        Spacer(Modifier.height(18.dp))
        GearSelector(view.gear)
        Spacer(Modifier.height(10.dp))
        ReadyLine(view)
    }
}

private val PanelShape: androidx.compose.ui.graphics.Shape @Composable get() = rounded(26.dp)

/** Power and efficiency: a gauge from regen to full power, and Wh per mile (or km) now, recently and for the trip. */
@Composable
private fun PowerPanel(view: ClusterView, modifier: Modifier) {
    val kw = view.driveKw
    Column(modifier.glass(PanelShape).padding(horizontal = 20.dp, vertical = 16.dp)) {
        Label("Power")
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            PowerGauge(kw, Modifier.fillMaxSize())
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.offset(y = 10.dp)) {
                Text(kw?.let { (if (it < 0) "−" else "") + abs(it).roundToInt() } ?: "–",
                    fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 46.sp, letterSpacing = (-1).sp,
                    color = if (view.regen) NovaColors.Good else NovaColors.Ink)
                Text(if (view.regen) "kW regen" else "kW", fontFamily = Body, fontSize = 13.sp,
                    color = if (view.regen) NovaColors.Good else NovaColors.Muted)
            }
        }
        EfficiencyRows(view)
    }
}

@Composable
private fun EfficiencyRows(view: ClusterView) {
    val u = view.units
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Stat("Now", Efficiency.format(view.instantWhPerKm, u), u.efficiency,
            if ((view.instantWhPerKm ?: 0.0) < 0) NovaColors.Good else NovaColors.Ink)
        Stat("5 min", Efficiency.format(view.trip.recentWhPerKm, u), u.efficiency)
        Stat("Trip", Efficiency.format(view.trip.tripWhPerKm, u), u.efficiency)
    }
}

@Composable
private fun Stat(label: String, value: String, unit: String, color: Color = NovaColors.Ink) {
    Column {
        Text(label.uppercase(), fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 13.sp, letterSpacing = 1.5.sp, color = NovaColors.Dim)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 24.sp, color = color)
            Text(" $unit", fontFamily = Body, fontSize = 13.sp, color = NovaColors.Muted, modifier = Modifier.padding(bottom = 4.dp))
        }
    }
}

/** Regen range on the left (green), drive power to the right (cyan); zero a quarter of the way round. */
private const val REGEN_MAX_KW = 80.0
private const val DRIVE_MAX_KW = 240.0

@Composable
private fun PowerGauge(kw: Double?, modifier: Modifier) {
    Canvas(modifier) {
        val stroke = 12.dp.toPx()
        val d = minOf(size.width * .84f, size.height * 1.45f)
        val tl = Offset((size.width - d) / 2, size.height * .1f + stroke)
        val box = Size(d, d)
        val start = 160f; val sweep = 220f
        val zero = start + sweep * .25f
        drawArc(NovaColors.haze(0x14), start, sweep, false, tl, box, style = Stroke(stroke, cap = StrokeCap.Round))
        // a tick across the track at zero
        val c = Offset(tl.x + d / 2, tl.y + d / 2)
        val a = Math.toRadians(zero.toDouble())
        fun at(r: Float) = Offset(c.x + r * kotlin.math.cos(a).toFloat(), c.y + r * kotlin.math.sin(a).toFloat())
        drawLine(NovaColors.Muted, at(d / 2 - stroke), at(d / 2 + stroke), 2.dp.toPx(), StrokeCap.Round)
        if (kw != null && abs(kw) > .3) {
            val regen = kw < 0
            val f = if (regen) (-kw / REGEN_MAX_KW).coerceAtMost(1.0) else (kw / DRIVE_MAX_KW).coerceAtMost(1.0)
            val s = (if (regen) -sweep * .25f else sweep * .75f) * f.toFloat()
            val color = if (regen) NovaColors.Good else NovaColors.Cyan
            drawArc(color.copy(alpha = .2f), zero, s, false, tl, box, style = Stroke(stroke * 2.2f, cap = StrokeCap.Round))
            drawArc(color, zero, s, false, tl, box, style = Stroke(stroke, cap = StrokeCap.Round))
        }
    }
}

/** Parked: what the last drive used, and charging power while charging. */
@Composable
private fun TripPanel(view: ClusterView, modifier: Modifier) {
    val u = view.units
    Column(modifier.glass(PanelShape).padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Label(if (view.charging) "Charging" else "Last drive")
        Spacer(Modifier.weight(1f))
        if (view.charging) {
            val kw = view.driveKw?.let { -it }?.takeIf { it > 0 }
            Row(verticalAlignment = Alignment.Bottom) {
                Text(kw?.roundToInt()?.toString() ?: "–", fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 64.sp,
                    letterSpacing = (-2).sp, color = NovaColors.Good)
                Text(" kW", fontFamily = Display, fontSize = 22.sp, color = NovaColors.Muted, modifier = Modifier.padding(bottom = 12.dp))
            }
            Text("into the battery", fontFamily = Body, fontSize = 15.sp, color = NovaColors.Muted)
        } else {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(Efficiency.format(view.trip.tripWhPerKm, u), fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 64.sp,
                    letterSpacing = (-2).sp, color = NovaColors.Ink)
                Text(" ${u.efficiency}", fontFamily = Display, fontSize = 20.sp, color = NovaColors.Muted, modifier = Modifier.padding(bottom = 12.dp))
            }
            Text(if (view.trip.tripKm > 0.05) "over %.1f %s".format(u.distance(view.trip.tripKm), u.distance) else "No drive yet",
                fontFamily = Body, fontSize = 15.sp, color = NovaColors.Muted)
        }
        Spacer(Modifier.weight(1f))
    }
}

private fun socColor(soc: Double?, charging: Boolean) = when {
    charging -> NovaColors.Good
    soc != null && soc <= 10 -> NovaColors.Bad
    soc != null && soc <= 20 -> NovaColors.Warn
    else -> NovaColors.Cyan
}

private fun rangeText(view: ClusterView): String =
    view.rangeKm?.let { (if (view.rangeEstimated) "≈ " else "") + "${view.units.distance(it).roundToInt()} ${view.units.distance}" } ?: "– ${view.units.distance}"

/** The battery: charge as a glowing bar and number, range in the driver's units. */
@Composable
private fun BatteryPanel(view: ClusterView, modifier: Modifier) {
    Column(modifier.glass(PanelShape).padding(horizontal = 20.dp, vertical = 16.dp)) {
        Label("Battery")
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(view.socPct?.roundToInt()?.toString() ?: "–", fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 72.sp,
                letterSpacing = (-2).sp, color = NovaColors.Ink)
            Text("%", fontFamily = Display, fontSize = 26.sp, color = NovaColors.Muted, modifier = Modifier.padding(bottom = 14.dp, start = 2.dp))
            Spacer(Modifier.weight(1f))
            Text(rangeText(view), fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 28.sp, color = NovaColors.Ink,
                modifier = Modifier.padding(bottom = 12.dp))
        }
        SocBar(view.socPct, socColor(view.socPct, view.charging), Modifier.fillMaxWidth().height(14.dp))
        Spacer(Modifier.height(10.dp))
        Text(if (view.charging) "Charging" else "Range", fontFamily = Body, fontSize = 14.sp, color = NovaColors.Muted)
        Spacer(Modifier.weight(1f))
    }
}

/** The battery in one line, under the turn-by-turn panel. */
@Composable
private fun BatteryStrip(view: ClusterView, modifier: Modifier) {
    Row(modifier.glass(PanelShape).padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Text((view.socPct?.roundToInt()?.toString() ?: "–") + "%", fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 26.sp, color = NovaColors.Ink)
        SocBar(view.socPct, socColor(view.socPct, view.charging), Modifier.weight(1f).height(10.dp))
        Text(rangeText(view), fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 20.sp, color = NovaColors.Ink)
    }
}

@Composable
private fun SocBar(soc: Double?, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(NovaColors.haze(0x14), cornerRadius = r)
        val f = ((soc ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)
        if (f > 0f) {
            val w = maxOf(size.height, size.width * f)
            drawRoundRect(color.copy(alpha = .22f), topLeft = Offset(-3.dp.toPx(), -3.dp.toPx()),
                size = Size(w + 6.dp.toPx(), size.height + 6.dp.toPx()), cornerRadius = CornerRadius(size.height))
            drawRoundRect(Brush.horizontalGradient(listOf(color.copy(alpha = .75f), color, Color.White.copy(alpha = .9f)), endX = w),
                size = Size(w, size.height), cornerRadius = r)
        }
    }
}

/** The next maneuver: arrow, distance, street, and which app is guiding. */
@Composable
private fun NavPanel(m: Maneuver, modifier: Modifier) {
    Column(modifier.glass(PanelShape).padding(horizontal = 20.dp, vertical = 16.dp)) {
        Label("Next")
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Box(Modifier.size(84.dp).drawBehind { drawCircle(NovaColors.Cyan.copy(alpha = .1f), radius = size.width * .62f) }
                .background(NovaColors.Cyan, rounded(24.dp)), contentAlignment = Alignment.Center) {
                TurnArrow(m.turn, NovaColors.OnCyan, 56.dp)
            }
            Column {
                Text(m.distance ?: "", fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 40.sp, letterSpacing = (-1).sp,
                    color = NovaColors.Ink, maxLines = 1)
                Text(m.street, fontFamily = Body, fontWeight = FontWeight.Medium, fontSize = 18.sp, color = NovaColors.Ink,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.weight(1f))
        Text(m.app, fontFamily = Body, fontSize = 13.sp, color = NovaColors.Dim)
    }
}

/** In reverse: speed, gear and battery stay on the left; the camera gets the rest. */
@Composable
private fun ReverseSide(view: ClusterView, modifier: Modifier) {
    Column(modifier.glass(PanelShape).padding(horizontal = 20.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(view.speed?.toString() ?: "–", fontFamily = Display, fontWeight = FontWeight.Light, fontSize = 84.sp,
                letterSpacing = (-3).sp, color = NovaColors.Ink)
            Text(" ${view.units.speed}", fontFamily = Display, fontSize = 18.sp, color = NovaColors.Muted, modifier = Modifier.padding(bottom = 18.dp))
        }
        GearSelector(view.gear)
        Spacer(Modifier.height(10.dp))
        ReadyLine(view)
        Spacer(Modifier.weight(1f))
        BatteryStrip(view, Modifier.fillMaxWidth())
    }
}

/**
 * The reverse camera, with Nova's own guide lines over it. Without a picture (no capture hardware yet,
 * or the camera failed) it says so plainly and shows nothing that could pass for a camera image.
 */
@Composable
private fun CameraPanel(camera: ReverseCameraSource, demo: Boolean, modifier: Modifier) {
    val status by camera.status.collectAsState()
    Box(modifier.clip(PanelShape).background(Color.Black).semantics { contentDescription = "Rear camera" }) {
        // the one moving picture on the driver display (cluster/ReverseCamera.kt)
        camera.Feed(Modifier.fillMaxSize())
        if (status == CameraStatus.LIVE) GuideLines(Modifier.fillMaxSize())
        else Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (status == CameraStatus.STARTING) "Starting the rear camera" else "Rear camera not available",
                fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 24.sp, color = NovaColors.Ink)
            Text("Check your mirrors and surroundings", fontFamily = Body, fontSize = 15.sp, color = NovaColors.Muted)
        }
        Row(Modifier.align(Alignment.TopStart).padding(14.dp).glass(PillShape, NovaColors.GlassDark).padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Dot(if (status == CameraStatus.LIVE) NovaColors.Warn else NovaColors.Dim, 7.dp)
            Text(if (demo) "Rear camera · demo picture" else "Rear camera", fontFamily = Body, fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp, color = NovaColors.Ink)
        }
        // a hairline glass edge, like the other panels
        Box(Modifier.fillMaxSize().edge(1.dp, NovaColors.Edge, PanelShape))
    }
}

/** Distance guides: green near... red at the bumper, in perspective. Static: Nova doesn't know the steering angle yet. */
@Composable
private fun GuideLines(modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val bands = listOf(NovaColors.Good to (.42f to .62f), NovaColors.Warn to (.62f to .8f), NovaColors.Bad to (.8f to .97f))
        fun x(left: Boolean, y: Float): Float {
            // lines run from the bumper corners (wide, bottom) to the far end (narrow, top)
            val t = (y - .42f) / (.97f - .42f)
            val half = .14f + (.34f - .14f) * t
            return w * (.5f + if (left) -half else half)
        }
        for ((c, r) in bands) {
            val (y0, y1) = r
            val st = Stroke(4.dp.toPx(), cap = StrokeCap.Round)
            drawLine(c, Offset(x(true, y0), h * y0), Offset(x(true, y1), h * y1), st.width, StrokeCap.Round)
            drawLine(c, Offset(x(false, y0), h * y0), Offset(x(false, y1), h * y1), st.width, StrokeCap.Round)
            drawLine(c, Offset(x(true, y0), h * y0), Offset(x(true, y0) + w * .04f, h * y0), st.width, StrokeCap.Round)
            drawLine(c, Offset(x(false, y0), h * y0), Offset(x(false, y0) - w * .04f, h * y0), st.width, StrokeCap.Round)
        }
    }
}

/** Time and the drive mode along the bottom. */
@Composable
private fun Footer(view: ClusterView, demo: Boolean) {
    val fixed = LocalNow.current
    var now by remember { mutableStateOf(fixed ?: Date()) }
    if (LocalMotion.current && fixed == null) LaunchedEffect(Unit) { while (true) { now = Date(); delay(1000) } }
    Row(Modifier.fillMaxWidth().height(26.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(now), fontFamily = Display, fontWeight = FontWeight.Medium,
            fontSize = 16.sp, color = NovaColors.Muted)
        Spacer(Modifier.weight(1f))
        val mode = when (view.driveMode) { 0 -> "EARTH" to NovaColors.Good; 1 -> "FUN" to NovaColors.Cyan; 2 -> "HYPER" to NovaColors.Bad; else -> null }
        if (mode != null) Text(mode.first, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, letterSpacing = 3.sp, color = mode.second)
        Spacer(Modifier.weight(1f))
        if (demo) {
            Text("Demo car", fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = NovaColors.Cyan)
            Spacer(Modifier.width(14.dp))
        }
        Text("Ocean Live", fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 14.sp, color = NovaColors.Dim)
    }
}
