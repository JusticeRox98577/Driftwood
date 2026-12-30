package org.oceanlive.nova.ui

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import org.oceanlive.nova.cluster.ChargeFace
import org.oceanlive.nova.cluster.ClusterCharge
import org.oceanlive.nova.cluster.ClusterConfig
import org.oceanlive.nova.cluster.ClusterDemo
import org.oceanlive.nova.cluster.ClusterLayout
import org.oceanlive.nova.cluster.ClusterMode
import org.oceanlive.nova.cluster.ClusterModel
import org.oceanlive.nova.cluster.ClusterPlaces
import org.oceanlive.nova.cluster.ClusterTrip
import org.oceanlive.nova.cluster.ClusterView
import org.oceanlive.nova.cluster.Camera2ReverseCamera
import org.oceanlive.nova.cluster.DemoReverseCamera
import org.oceanlive.nova.cluster.Efficiency
import org.oceanlive.nova.cluster.LampCheck
import org.oceanlive.nova.cluster.ReverseCameraSource
import org.oceanlive.nova.cluster.RoadGate
import org.oceanlive.nova.cluster.RoadUse
import org.oceanlive.nova.cluster.Telltale
import org.oceanlive.nova.cluster.TelltaleColor
import org.oceanlive.nova.cluster.Trips
import org.oceanlive.nova.cluster.rememberReverseVisible
import org.oceanlive.nova.nav.Maneuver
import org.oceanlive.nova.nav.NavNotifications
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * The driver display (instrument cluster): the live one, and its first layout, Gauges, in the look of the launcher. The
 * other layouts are in ui/ClusterThirds.kt (the car's own flat display) and ui/ClusterBoard.kt (a taller one), the lights of
 * all of them in ui/ClusterLamps.kt.
 *
 * THE NO-VIDEO RULE: this screen is only Nova's own Compose drawing and, in "Map, speed, turns", Driftwood's own map
 * (ui/ClusterMap.kt). No other app's surfaces, no media or video players, no web views, no Presentation of anyone
 * else's content, no casting; of the song only its still cover. The only camera picture is the reverse camera
 * ([ReverseCameraSource.Feed]), composed only while [rememberReverseVisible] says so (gear R, plus a 1 s hold). ClusterNoVideoTest enforces it.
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
    val layout = ClusterLayout.of(settings.layout, Stock.on)
    // the car's own data has the last charge's rate where the pack's power goes: no power is better than that one
    val source by org.oceanlive.nova.CarSource.current.collectAsState()
    val from by org.oceanlive.nova.CarFeed.from.collectAsState()
    val sig = demo?.signals ?: remember(signals, source, from) {
        ClusterModel.drivePower(signals, org.oceanlive.nova.car.TripLog.powerIsChargeRate(source, from, signals))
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
            val v = ClusterModel.view(st, sg, null, speedSent = speedSent(source))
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
    val view = ClusterModel.view(state, sig, maneuver, settings, trip, speedSent = useDemo || speedSent(source))
    // Fail-safe heartbeat: proves this UI still draws frames. NovaService passes it to the supervisor, which
    // drops the driver display back to the stock cluster when it stops (docs/nova-app.md, "Driver display").
    // It is also what gives the road to the car's own display while Driftwood can't read every light (cluster/RoadUse.kt).
    var back by remember { mutableStateOf(false) }
    val shown by rememberUpdatedState(view)
    val sample by rememberUpdatedState(useDemo)
    val real by rememberUpdatedState(live.vehicle.takeIf { source != org.oceanlive.nova.Source.NOVA && !useDemo })
    if (!preview) LaunchedEffect(Unit) {
        // where there is a box controller of ours there is a car, also while nothing is heard from it
        val gate = RoadGate(box = Demo.hardwarePresent(context))
        val missing = RoadUse.missing()
        while (true) {
            withFrameNanos { }
            val now = SystemClock.elapsedRealtime()
            // the box's own word on the car, the Demo or not; on a box without its supervisor, the source's
            val ours = gate.may(now, sample, Hub.box.vehicle ?: real, missing.copy(box = !RoadUse.canSwitchBack(Hub.box.supervisorVersion)), RoadUse.unread(shown))
            if (ours) Hub.clusterFrame(now) else Hub.clusterBack()
            back = !ours
            delay(100)
        }
    }
    val check = rememberLampCheck(view, preview)
    val way = rememberTrip(demo, nav, settings.units, view)
    val charge = rememberCharge(demo, view, signals)
    val song by org.oceanlive.nova.media.Media.now.collectAsState()
    val rhd by org.oceanlive.nova.icc.DriveSide.flow(context).collectAsState()
    val camera = remember(useDemo) { if (useDemo) DemoReverseCamera() else Camera2ReverseCamera(context) }
    val display by org.oceanlive.nova.cluster.ClusterDisplay.present.collectAsState()
    // the preview stands on another screen in the shape of the driver display, not in that screen's
    val shape = display?.let { it.width / it.height.toFloat() } ?: (ClusterPlaces.FLAT_W / ClusterPlaces.FLAT_H)
    Box(if (preview) Modifier.fillMaxSize().background(NovaColors.Deep) else Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(if (preview) Modifier.aspectRatio(shape) else Modifier.fillMaxSize()) {
            // dog mode (icc/DogMode.kt): its calm card in place of the gauges while it runs (Park only), then back
            val dog by org.oceanlive.nova.icc.DogMode.state.collectAsState()
            if (dog.active && !preview) DogClusterCard(dog)
            else ClusterScreen(view, camera, demo = useDemo, x = ClusterExtras(layout, way, song ?: ClusterDemoSong.takeIf { useDemo }, rhd == true, drawnMap = useDemo, charge = charge, back = back, check = check, preview = preview))
        }
        if (preview) {
            Text("Preview · tap to close", fontFamily = LookBody, fontSize = 13.sp, color = NovaColors.Ink,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp).glass(PillShape, NovaColors.GlassDark)
                    .press(onClick = onClose).padding(horizontal = 16.dp, vertical = 8.dp))
        }
    }
}

/** Whether the vehicle message brings a speed: the box's own firmware doesn't yet, every other source does. */
private fun speedSent(source: org.oceanlive.nova.Source) = source != org.oceanlive.nova.Source.NOVA || org.oceanlive.nova.link.Vehicle.SPEED_SENT

/** Every light lit for a moment after the car was switched on in Park ([LampCheck]); not in the preview. */
@Composable
private fun rememberLampCheck(view: ClusterView, preview: Boolean): Boolean {
    val check = remember { LampCheck() }
    var lit by remember { mutableStateOf(false) }
    val parked = view.gear == org.oceanlive.nova.link.Gear.P
    if (!preview) LaunchedEffect(view.ignition, parked) {
        lit = check.update(view.ignition, parked, SystemClock.elapsedRealtime())
        check.msUntilChange(SystemClock.elapsedRealtime())?.let { delay(it + 1); lit = check.update(view.ignition, parked, SystemClock.elapsedRealtime()) }
    }
    return lit
}

/** The way ahead (cluster/ClusterTrip.kt): Driftwood's own trip, else the other app's turn; in the Demo, the Demo's. */
@Composable
private fun rememberTrip(demo: ClusterDemo.Frame?, other: Maneuver?, units: org.oceanlive.nova.cluster.Units, view: ClusterView): ClusterTrip? {
    val ui by org.oceanlive.nova.nav.NavSession.ui.collectAsState()
    var old by remember { mutableStateOf(false) }
    // a new position is a new guidance; none for a while although the car moves: the distances aren't true any more
    val moving = (view.speed ?: 0) > 5
    LaunchedEffect(ui.guidance, moving) { old = false; if (moving && ui.guidance != null) { delay(ClusterTrip.OLD_MS); old = true } }
    if (view.mode != ClusterMode.DRIVE) return null
    if (demo != null) return demo.maneuver?.let { ClusterDemo.trip(it, System.currentTimeMillis(), units) }
    // Driftwood's own turn goes through the same notice board as another app's; its trip says more
    return ClusterTrip.of(ui, other, units, System.currentTimeMillis(), old)
}

/** The charge that runs in Park (cluster/ClusterCharge.kt): what the car gives of it, from the same readings the Battery page has; null while there is none. */
@Composable
private fun rememberCharge(demo: ClusterDemo.Frame?, view: ClusterView, signals: Map<String, Double>): ClusterCharge? {
    val face = remember { ChargeFace() }
    var on by remember { mutableStateOf(false) }
    val gear by rememberUpdatedState(view.gear)
    LaunchedEffect(view.charging, view.gear) {
        on = face.show(view.charging, gear, SystemClock.elapsedRealtime())
        if (!on && view.charging) { delay(ChargeFace.AFTER_MS); on = face.show(true, gear, SystemClock.elapsedRealtime()) }
    }
    if (!on) return null
    if (demo != null) return ClusterDemo.charge(view, System.currentTimeMillis())
    val live = rememberLiveCar()
    val now = rememberChargeNow(signals, live)
    val run by org.oceanlive.nova.car.TripLog.live.collectAsState()
    val nav by org.oceanlive.nova.nav.NavSession.ui.collectAsState()
    return ClusterCharge.of(view.driveKw, ChargeWords.energy(run), live[org.oceanlive.nova.icc.LiveCatalog.CHARGE_LIMIT]?.number, now.doneAt,
        planned = nav.phase == org.oceanlive.nova.nav.NavPhase.GUIDING)
}

/** The Demo's song, while nothing plays. */
internal val ClusterDemoSong = org.oceanlive.nova.media.NowPlaying("Midnight Coastline", "Harbor Lights", "Demo", "", true, 84_000, 0, 0f, 221_000, null)

/**
 * The driver display for one [view]. Resolution-independent: the content is laid out in a frame
 * [CLUSTER_DESIGN_HEIGHT] units tall (as wide as the display's aspect makes it) and scaled to fit. The car's own display
 * is 1920 x 360, for which every layout has its own places ([ClusterPlaces]).
 */
@Composable
fun ClusterScreen(view: ClusterView, camera: ReverseCameraSource, demo: Boolean = false, x: ClusterExtras = ClusterExtras()) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val px = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        CompositionLocalProvider(LocalDensity provides Density(px / CLUSTER_DESIGN_HEIGHT, 1f)) {
            Box(Modifier.fillMaxSize()) {
                // the other layouts stand on the look's plain ground
                if (x.layout == ClusterLayout.GAUGES) Backdrop() else Box(Modifier.fillMaxSize().background(NovaColors.Deep))
                ClusterFrame(view, camera, demo, x)
            }
        }
    }
}

@Composable
private fun ClusterFrame(view: ClusterView, camera: ReverseCameraSource, demo: Boolean, x: ClusterExtras) {
    // The camera panel follows the gear through the gate: on in R, off 1 s after leaving it.
    val showCamera = rememberReverseVisible(view.gear)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
        // on the car's own flat display every layout is the board; on a taller one Gauges is its own
        val flat = ClusterPlaces.isFlat(w, h)
        // There the camera has the left third, which is as wide and high as its picture. One board for both, so that going into and
        // out of reverse changes that third and nothing else: speed, gear and lights are never built anew on the road.
        if (flat) {
            ClusterBoard(view, x, demo, camera = if (!showCamera) null else ({
                CompositionLocalProvider(LocalDensity provides Density(h / 240f, 1f)) { CameraPanel(camera, demo, Modifier.fillMaxSize()) }
            }))
            return@BoxWithConstraints
        }
        if (!showCamera && (x.layout != ClusterLayout.GAUGES || x.back)) { ClusterBoard(view, x, demo); return@BoxWithConstraints }
        if (x.layout == ClusterLayout.GAUGES) { GaugesFrame(view, camera, demo, showCamera, x.check, null); return@BoxWithConstraints }
        // in reverse every layout is this one: the camera, with speed, gear and battery; the lights stay where they are in the others
        val p = remember(constraints) { ClusterPlaces.of(x.layout, w, h, x.rhd) }
        GaugesFrame(view, camera, demo, showCamera, x.check, p.band?.let { (it.bottom * p.frame.unit / LocalDensity.current.density).dp })
        CompositionLocalProvider(LocalDensity provides Density(p.frame.unit, 1f)) { Box(Modifier.fillMaxSize()) { LampBand(view, p, x.check) } }
    }
}

/** The first layout on a taller display, and every layout's reverse there. [band]: how far down the other layouts' lights reach, which are drawn over this; null: its own. */
@Composable
private fun GaugesFrame(view: ClusterView, camera: ReverseCameraSource, demo: Boolean, showCamera: Boolean, check: Boolean, band: androidx.compose.ui.unit.Dp?) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 26.dp, vertical = 16.dp)) {
        val side = (maxWidth * .29f).coerceIn(280.dp, 420.dp)
        Column(Modifier.fillMaxSize()) {
            if (band == null) { TopRow(view, check); Spacer(Modifier.height(10.dp)) } else Spacer(Modifier.height(band - 6.dp))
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
            if (band == null) { Spacer(Modifier.height(8.dp)); Footer(view, demo, check) }
        }
    }
}

/**
 * Turn signals at the far ends, the warning lights between them (ui/ClusterLamps.kt), in their own colours and on their own
 * dark ground in every look.
 */
@Composable
private fun TopRow(view: ClusterView, check: Boolean) {
    val lit = if (check) view.copy(lights = ClusterPlaces.ORDER, turnLeft = true, turnRight = true) else view
    Row(Modifier.fillMaxWidth().height(48.dp).background(LampGround, PillShape).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(64.dp), contentAlignment = Alignment.Center) { Arrow(Telltale.TURN_LEFT, lit.turnLeft, Telltale.TURN_LEFT in view.unread, 44.dp) }
        LampRow(lit, 34.dp, Modifier.weight(1f).semantics { contentDescription = "Warning lights" })
        Box(Modifier.width(64.dp), contentAlignment = Alignment.Center) { Arrow(Telltale.TURN_RIGHT, lit.turnRight, Telltale.TURN_RIGHT in view.unread, 44.dp) }
    }
}

/** Big speed, its unit, the gear and the ready state, over the light bar. */
@Composable
private fun SpeedBlock(view: ClusterView) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(view.speed?.toString() ?: "–", fontFamily = LookDisplay, fontWeight = FontWeight.Light, fontSize = 150.sp,
            letterSpacing = (-6).sp, color = NovaColors.Ink, maxLines = 1,
            modifier = Modifier.semantics { contentDescription = "Speed ${view.speed ?: "unknown"} ${view.units.speed}" })
        Text(view.units.speed, fontFamily = LookDisplay, fontWeight = FontWeight.Medium, fontSize = 20.sp, letterSpacing = 2.sp,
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
        Text(text, fontFamily = LookBody, fontSize = 15.sp, color = color, maxLines = 1)
    }
}

@Composable
private fun ReadyLine(view: ClusterView) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Dot(if (view.charging) NovaColors.Good else if (view.ready) NovaColors.Good else NovaColors.Warn)
        Text(view.stateText, fontFamily = LookBody, fontSize = 15.sp, color = NovaColors.Muted, maxLines = 1)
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
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            // small, but never missing
            Text("${view.speed ?: "–"} ${view.units.speed}", fontFamily = LookDisplay, fontWeight = FontWeight.Medium, fontSize = 22.sp, color = NovaColors.Ink, maxLines = 1,
                modifier = Modifier.semantics { contentDescription = "Speed ${view.speed ?: "unknown"} ${view.units.speed}" })
            ReadyLine(view)
        }
    }
}

private val PanelShape: androidx.compose.ui.graphics.Shape @Composable get() = rounded(26.dp)

/** What Gauges has beside the speed on the car's flat display: power and efficiency, in Park what the last drive took. */
@Composable
internal fun GaugesThird(view: ClusterView) {
    val d = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(d.density * 1.3f, 1f)) {
        if (view.mode == ClusterMode.PARK || view.mode == ClusterMode.CHARGING) TripPanel(view, Modifier.fillMaxSize()) else PowerPanel(view, Modifier.fillMaxSize())
    }
}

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
                    fontFamily = LookDisplay, fontWeight = FontWeight.Medium, fontSize = 46.sp, letterSpacing = (-1).sp,
                    color = if (view.regen) NovaColors.Good else NovaColors.Ink)
                Text(if (view.regen) "kW regen" else "kW", fontFamily = LookBody, fontSize = 13.sp,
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
        Text(label.uppercase(), fontFamily = LookDisplay, fontWeight = FontWeight.Medium, fontSize = 13.sp, letterSpacing = 1.5.sp, color = NovaColors.Dim)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, fontFamily = LookDisplay, fontWeight = FontWeight.Medium, fontSize = 24.sp, color = color)
            Text(" $unit", fontFamily = LookBody, fontSize = 13.sp, color = NovaColors.Muted, modifier = Modifier.padding(bottom = 4.dp))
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
                Text(kw?.roundToInt()?.toString() ?: "–", fontFamily = LookDisplay, fontWeight = FontWeight.Medium, fontSize = 64.sp,
                    letterSpacing = (-2).sp, color = NovaColors.Good)
                Text(" kW", fontFamily = LookDisplay, fontSize = 22.sp, color = NovaColors.Muted, modifier = Modifier.padding(bottom = 12.dp))
            }
            Text("into the battery", fontFamily = LookBody, fontSize = 15.sp, color = NovaColors.Muted)
        } else {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(Efficiency.format(view.trip.tripWhPerKm, u), fontFamily = LookDisplay, fontWeight = FontWeight.Medium, fontSize = 64.sp,
                    letterSpacing = (-2).sp, color = NovaColors.Ink)
                Text(" ${u.efficiency}", fontFamily = LookDisplay, fontSize = 20.sp, color = NovaColors.Muted, modifier = Modifier.padding(bottom = 12.dp))
            }
            Text(if (view.trip.tripKm > 0.05) "over %.1f %s".format(u.distance(view.trip.tripKm), u.distance) else "No drive yet",
                fontFamily = LookBody, fontSize = 15.sp, color = NovaColors.Muted)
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
            Text(view.socPct?.roundToInt()?.toString() ?: "–", fontFamily = LookDisplay, fontWeight = FontWeight.Medium, fontSize = 72.sp,
                letterSpacing = (-2).sp, color = NovaColors.Ink)
            Text("%", fontFamily = LookDisplay, fontSize = 26.sp, color = NovaColors.Muted, modifier = Modifier.padding(bottom = 14.dp, start = 2.dp))
            Spacer(Modifier.weight(1f))
            Text(rangeText(view), fontFamily = LookDisplay, fontWeight = FontWeight.Medium, fontSize = 28.sp, color = NovaColors.Ink,
                modifier = Modifier.padding(bottom = 12.dp))
        }
        SocBar(view.socPct, socColor(view.socPct, view.charging), Modifier.fillMaxWidth().height(14.dp))
        Spacer(Modifier.height(10.dp))
        Text(if (view.charging) "Charging" else "Range", fontFamily = LookBody, fontSize = 14.sp, color = NovaColors.Muted)
        Spacer(Modifier.weight(1f))
    }
}

/** The battery in one line, under the turn-by-turn panel. */
@Composable
private fun BatteryStrip(view: ClusterView, modifier: Modifier) {
    Row(modifier.glass(PanelShape).padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Text((view.socPct?.roundToInt()?.toString() ?: "–") + "%", fontFamily = LookDisplay, fontWeight = FontWeight.Medium, fontSize = 26.sp, color = NovaColors.Ink)
        SocBar(view.socPct, socColor(view.socPct, view.charging), Modifier.weight(1f).height(10.dp))
        Text(rangeText(view), fontFamily = LookDisplay, fontWeight = FontWeight.Medium, fontSize = 20.sp, color = NovaColors.Ink)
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
                Text(m.distance ?: "", fontFamily = LookDisplay, fontWeight = FontWeight.Medium, fontSize = 40.sp, letterSpacing = (-1).sp,
                    color = NovaColors.Ink, maxLines = 1)
                androidx.compose.material3.Text(m.street, fontFamily = LookBody, fontWeight = FontWeight.Medium, fontSize = 18.sp, color = NovaColors.Ink,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.weight(1f))
        Text(m.app, fontFamily = LookBody, fontSize = 13.sp, color = NovaColors.Dim)
    }
}

/** In reverse: speed, gear and battery stay on the left; the camera gets the rest. */
@Composable
private fun ReverseSide(view: ClusterView, modifier: Modifier) {
    Column(modifier.glass(PanelShape).padding(horizontal = 20.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(view.speed?.toString() ?: "–", fontFamily = LookDisplay, fontWeight = FontWeight.Light, fontSize = 84.sp,
                letterSpacing = (-3).sp, color = NovaColors.Ink)
            Text(" ${view.units.speed}", fontFamily = LookDisplay, fontSize = 18.sp, color = NovaColors.Muted, modifier = Modifier.padding(bottom = 18.dp))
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
                fontFamily = LookDisplay, fontWeight = FontWeight.Medium, fontSize = 24.sp, color = LampInk)      // its ground is black in light looks too
            Text("Check your mirrors and surroundings", fontFamily = LookBody, fontSize = 15.sp, color = LampInk)
        }
        Row(Modifier.align(Alignment.TopStart).padding(14.dp).glass(PillShape, NovaColors.GlassDark).padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Dot(if (status == CameraStatus.LIVE) NovaColors.Warn else NovaColors.Dim, 7.dp)
            Text(if (demo) "Rear camera · demo picture" else "Rear camera", fontFamily = LookBody, fontWeight = FontWeight.SemiBold,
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
        // on the camera's picture, not on a page: the same bright colours in every look
        val bands = listOf(TelltaleColor.GREEN to (.42f to .62f), TelltaleColor.AMBER to (.62f to .8f), TelltaleColor.RED to (.8f to .97f)).map { (c, r) -> c.color() to r }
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

/** Time and the drive mode along the bottom; a warning's words go before the drive mode. */
@Composable
private fun Footer(view: ClusterView, demo: Boolean, check: Boolean) {
    val fixed = LocalNow.current
    var now by remember { mutableStateOf(fixed ?: Date()) }
    if (LocalMotion.current && fixed == null) LaunchedEffect(Unit) { while (true) { now = Date(); delay(1000) } }
    Row(Modifier.fillMaxWidth().height(26.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(now), fontFamily = LookDisplay, fontWeight = FontWeight.Medium,
            fontSize = 16.sp, color = NovaColors.Muted)
        Spacer(Modifier.weight(1f))
        val mode = when (view.driveMode) { 0 -> "EARTH" to NovaColors.Good; 1 -> "FUN" to NovaColors.Cyan; 2 -> "HYPER" to NovaColors.Bad; else -> null }
        val says = check || org.oceanlive.nova.cluster.WarningWords.of(view.lights, view.unread).text.isNotEmpty()
        if (says) Box(Modifier.background(LampGround, PillShape).padding(horizontal = 14.dp)) { WarningLine(view, check, small = true) }
        else if (mode != null) Text(mode.first, fontFamily = LookDisplay, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, letterSpacing = 3.sp, color = mode.second)
        Spacer(Modifier.weight(1f))
        if (demo) {
            Text("Demo car", fontFamily = LookBody, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = NovaColors.Cyan)
            Spacer(Modifier.width(14.dp))
        }
        Text("Ocean Live", fontFamily = LookDisplay, fontWeight = FontWeight.Medium, fontSize = 14.sp, color = NovaColors.Dim)
    }
}
