package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.oceanlive.nova.road.AccState
import org.oceanlive.nova.road.Lanes
import org.oceanlive.nova.road.LineType
import org.oceanlive.nova.road.ObjClass
import org.oceanlive.nova.road.RoadData
import org.oceanlive.nova.road.RoadObject
import org.oceanlive.nova.road.RoadScene
import org.oceanlive.nova.road.RoadSmoother
import org.oceanlive.nova.road.Status
import org.oceanlive.nova.road.radar.RadarTracks
import org.oceanlive.nova.road.radar.SensorHealth
import org.oceanlive.nova.ui.radar.RadarPalette
import org.oceanlive.nova.ui.radar.RadarRenderer

/*
 * The owner's Road view (BuildConfig.OWNER_PREVIEW_FEATURES only: the iccFast build; the public build keeps
 * RoadScreen's current drawing). A calm, Tesla-style driving visualisation in Driftwood's own drawing
 * (ui/radar/RadarRenderer.kt): a slight 3D view from above and behind our car, smooth car, SUV, lorry, motorcycle,
 * bicycle and pedestrian shapes, glowing lane lines, the path ahead, closing-speed tints, and a sensor health strip.
 * Display only: it draws the scene the Road view already reads (RoadData, read-only) and nothing else.
 */

/** Whether the floating mini radar is on (Road view, Settings; off by default; owner build only). */
object MiniRadarPref {
    private const val KEY = "miniRadar"
    private var flow: kotlinx.coroutines.flow.MutableStateFlow<Boolean>? = null
    fun flow(context: android.content.Context): kotlinx.coroutines.flow.StateFlow<Boolean> = flow
        ?: kotlinx.coroutines.flow.MutableStateFlow(org.oceanlive.nova.OwnerPreview.enabled &&
            context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE).getBoolean(KEY, false)).also { flow = it }
    fun enabled(context: android.content.Context): Boolean = flow(context).value
    fun set(context: android.content.Context, on: Boolean) {
        val v = on && org.oceanlive.nova.OwnerPreview.enabled
        context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE).edit().putBoolean(KEY, v).apply()
        (flow(context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>).value = v
        runCatching { org.oceanlive.nova.icc.MiniRadarOverlay.apply(context) }
    }
}

/** The renderer's colours from the current look: dark at night, light by day, the look's accent, warn and bad. */
@Composable
internal fun rememberRadarPalette(): RadarPalette {
    val light = Themes.current.palette.light
    val accent = NovaColors.Cyan.toArgb()
    val warn = NovaColors.Warn.toArgb()
    val bad = NovaColors.Bad.toArgb()
    return remember(light, accent, warn, bad) { RadarPalette.of(light, accent, warn, bad) }
}

/**
 * The owner's road drawing. Positions come smoothed from [smoother] (between samples, a little ahead, fading in and
 * out); [RadarTracks] keeps each object's shape and closing-speed tint steady. Frames: at most ~30 a second while
 * anything moves or fades, otherwise only when new data comes; none at all while the
 * screen is off or the view is hidden (Compose draws no frames then). [previewShown]: fixed objects (screenshots).
 */
@Composable
fun RadarCanvas(scene: RoadScene, modifier: Modifier = Modifier, compact: Boolean = false, preview: Boolean = false,
                smoother: RoadSmoother = remember { RoadSmoother() }, previewShown: List<RoadSmoother.Shown>? = null) {
    val still = preview || previewShown != null || LocalInspectionMode.current
    val frameAt = remember { mutableLongStateOf(0L) }
    val staticShown = if (still) previewShown ?: roadStaticShown(scene) else null
    if (!still) {
        val objects = rememberUpdatedState(scene.objects)
        val target = rememberUpdatedState(scene.accPrimaryId)
        val ego = rememberUpdatedState(scene.egoSpeedMps)
        val road = rememberUpdatedState(org.oceanlive.nova.road.RoadTrack.roadFrame(scene.lanes))
        // new samples wake the frame loop below; with nothing to draw it sleeps until one comes
        val wake = remember(smoother) { kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED) }
        LaunchedEffect(smoother) {
            snapshotFlow { objects.value }.collect { list ->
                smoother.update(list, RoadData.now(), road.value, target.value, ego.value)
                frameAt.longValue = RoadData.now()
                wake.trySend(Unit)
            }
        }
        WhileShown(smoother) {
            while (true) {
                if (smoother.busy()) {
                    withFrameMillis { }
                    val t = RoadData.now()
                    if (t - frameAt.longValue >= RADAR_FRAME_MS) frameAt.longValue = t
                } else wake.receive()
            }
        }
    }
    val renderer = remember { RadarRenderer() }
    val tracks = remember { RadarTracks() }
    val leadSpeed = remember { RoadText.LeadSpeed() }
    val label = remember { LeadLabelCache() }
    val palette = rememberRadarPalette()
    val density = LocalDensity.current.density
    Canvas(modifier.semantics { contentDescription = radarDescription(scene) }) {
        val now = if (still) 0L else maxOf(frameAt.longValue, RoadData.now())
        val shown = staticShown ?: smoother.frame(now)
        tracks.update(shown, scene.egoSpeedMps, now)
        var lead: RoadSmoother.Shown? = null
        for (o in shown) if (o.lead) { lead = o; break }
        val held = leadSpeed.update(lead?.slot, lead?.relSpeedKmh, now, confident = lead?.speedConfident == true)
        val text = lead?.let { label.text(it.longM, held) }
        renderer.setPalette(palette)
        drawIntoCanvas { c -> renderer.draw(c.nativeCanvas, size.width, size.height, scene.lanes, shown, tracks, compact, density, text) }
    }
}

/** The lead label's words, made again only when its whole metres or its steadied speed change (no string per frame). */
internal class LeadLabelCache {
    private var m = Int.MIN_VALUE
    private var k = Int.MIN_VALUE
    private var u: org.oceanlive.nova.cluster.Units? = null
    private var s = ""
    fun text(longM: Float, heldKmh: Int, units: org.oceanlive.nova.cluster.Units = org.oceanlive.nova.cluster.ClusterConfig.settings.value.units): String {
        val metres = kotlin.math.round(longM).toInt()
        if (metres != m || heldKmh != k || units != u) { m = metres; k = heldKmh; u = units; s = RoadText.leadLabel(longM, heldKmh, units) }
        return s
    }
}

private const val RADAR_FRAME_MS = 33L

private fun radarDescription(s: RoadScene): String =
    RoadText.statusLine(s.status, s.accState)?.text ?: "${s.objects.size} road users around the car"

/**
 * The sensor health strip's state, from the reads the Road view already makes (RoadData.raw), looked at once a second;
 * recomposes only when it changes. [preview]: fixed (screenshots).
 */
@Composable
fun rememberSensorHealth(scene: RoadScene, preview: SensorHealth.Health? = null): SensorHealth.Health {
    if (preview != null || LocalInspectionMode.current) return preview ?: SensorHealth.Health.OFF
    var health by remember { mutableStateOf(SensorHealth.Health.OFF) }
    val current = rememberUpdatedState(scene)
    WhileShown {
        val tracker = SensorHealth.Tracker()
        while (true) {
            val s = current.value
            health = tracker.assess(RoadData.raw.value, s.status, s.lanes.valid, s.egoSpeedMps, RoadData.now(), RoadData.periods)
            delay(1_000)
        }
    }
    return health
}

/** Two small dots for the camera and the radar, and one calm line when one of them isn't reporting. */
@Composable
fun SensorStrip(health: SensorHealth.Health, modifier: Modifier = Modifier) {
    if (health == SensorHealth.Health.OFF) return
    Row(modifier.background(NovaColors.Panel.copy(alpha = .72f), PillShape).padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SensorDot("Camera", health.camera)
        SensorDot("Radar", health.radar)
        health.note?.let { Text(it, fontFamily = Body, fontSize = NovaType.Caption, color = NovaColors.Ink) }
    }
}

@Composable
private fun SensorDot(what: String, s: SensorHealth.State) {
    val c = when (s) {
        SensorHealth.State.OK -> NovaColors.Good
        SensorHealth.State.LATE, SensorHealth.State.NO_LANES -> NovaColors.Warn
        SensorHealth.State.STALE -> NovaColors.Bad
        SensorHealth.State.OFF -> NovaColors.Dim
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier.semantics { contentDescription = SensorHealth.label(what, s) }) {
        Box(Modifier.size(8.dp).background(c, PillShape))
        Text(what, fontFamily = Body, fontSize = NovaType.Caption, color = NovaColors.Muted)
    }
}

/**
 * The owner's Road page: the road full-bleed with the title, the sensor strip and the mini radar switch over it, and
 * the same calm status line, raw-values panel (long-press the title, stopped) and recording line as the public page.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun OwnerRoadPage(
    scene: RoadScene, status: Status, smoother: RoadSmoother, preview: Boolean, previewShown: List<RoadSmoother.Shown>?,
    previewHealth: SensorHealth.Health?, onTitleLongPress: () -> Unit, overlay: @Composable () -> Unit,
) {
    val health = rememberSensorHealth(scene, previewHealth)
    val context = LocalContext.current
    val mini by MiniRadarPref.flow(context).collectAsState()
    var details by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(28.dp))) {
        RadarCanvas(scene, Modifier.fillMaxSize(), compact = false, preview = preview, smoother = smoother, previewShown = previewShown)
        Column(Modifier.align(Alignment.TopStart).padding(start = 24.dp, top = 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.combinedClickable(onClick = {}, onLongClick = onTitleLongPress)
                .semantics { contentDescription = "Road view, beta. Long-press for raw values" },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(RoadText.TITLE, fontFamily = Display, fontSize = 28.sp, color = NovaColors.Ink)
                Text("Beta", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Caption, color = NovaColors.Ink,
                    modifier = Modifier.background(NovaColors.CyanSoft, PillShape).padding(horizontal = 12.dp, vertical = 4.dp))
            }
            SensorStrip(health)
        }
        Row(Modifier.align(Alignment.TopEnd).padding(end = 20.dp, top = 22.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // what each object slot reads and why it is drawn or not (owner build only; off each time the page opens)
            if (org.oceanlive.nova.OwnerPreview.enabled) OwnerPill(if (details) "Details on" else "Details", details,
                "Detection details, ${if (details) "on" else "off"}") { details = !details }
            // the floating mini radar over other apps (off by default)
            OwnerPill(if (mini) "Mini radar on" else "Mini radar", mini,
                "Floating mini radar over other apps, ${if (mini) "on" else "off"}") { MiniRadarPref.set(context, !mini) }
        }
        if (details && org.oceanlive.nova.OwnerPreview.enabled)
            DetectionDetails(scene, smoother, preview, Modifier.align(Alignment.BottomStart).padding(start = 16.dp, bottom = 16.dp, end = 16.dp))
        RoadText.statusLine(status, scene.accState)?.let { line ->
            Column(Modifier.align(Alignment.TopCenter).padding(top = 120.dp, start = 24.dp, end = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(line.text, fontFamily = Body, fontSize = if (line.quiet) NovaType.Caption else NovaType.Body,
                    color = NovaColors.Muted, textAlign = TextAlign.Center)
                line.note?.let { Text(it, fontFamily = Body, fontSize = NovaType.Caption, color = NovaColors.Muted.copy(alpha = .6f),
                    textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp)) }
                line.hint?.let { Text(it, fontFamily = Body, fontSize = NovaType.Caption, color = NovaColors.Muted.copy(alpha = .6f),
                    textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp)) }
            }
        }
        overlay()
    }
}

@Composable
private fun OwnerPill(text: String, on: Boolean, description: String, onClick: () -> Unit) {
    Text(text, fontFamily = Body, fontSize = NovaType.Caption, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
        color = if (on) NovaColors.OnCyan else NovaColors.Ink,
        modifier = Modifier.background(if (on) NovaColors.Cyan else NovaColors.Panel.copy(alpha = .72f), PillShape)
            .clickable(onClick = onClick).semantics { contentDescription = description }
            .padding(horizontal = 14.dp, vertical = 6.dp))
}

/**
 * The owner's "Detection details" (OwnerPreview only): each object slot's raw values from the latest snapshot and why
 * it is drawn or dropped ([RoadDetails]), refreshed twice a second from what the Road view already reads (nothing extra
 * is read). Small and calm: one line per slot.
 */
@Composable
internal fun DetectionDetails(scene: RoadScene, smoother: RoadSmoother, preview: Boolean, modifier: Modifier = Modifier) {
    val still = preview || LocalInspectionMode.current
    var tick by remember { mutableLongStateOf(0L) }
    if (!still) WhileShown { while (true) { delay(DETAILS_REFRESH_MS); tick++ } }
    val lines = remember(tick, still) {
        val now = if (still) 0L else RoadData.now()
        val decoded = if (still) emptyMap() else RoadData.decoded.value
        val rows = org.oceanlive.nova.road.RoadDetails.rows(if (still) emptyMap() else RoadData.raw.value, decoded,
            smoother.debugTracks(), now)
        listOf(org.oceanlive.nova.road.RoadDetails.summary(scene, rows, decoded.values.count { it.obj != null }) to true) +
            rows.map { r -> "${r.slot}  ${r.verdict}\n   ${r.values}" to r.shown }
    }
    Column(modifier.background(NovaColors.Panel.copy(alpha = .86f), RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 8.dp)
        .semantics { contentDescription = "Detection details" }) {
        for ((i, l) in lines.withIndex()) Text(l.first, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            fontSize = 10.sp, lineHeight = 12.sp,
            color = if (i == 0) NovaColors.Muted else if (l.second) NovaColors.Good else NovaColors.Ink)
    }
}

private const val DETAILS_REFRESH_MS = 500L

/** The owner's Home card: the same drawing, compact. */
@Composable
internal fun OwnerRoadCard(scene: RoadScene, status: Status, smoother: RoadSmoother, preview: Boolean, modifier: Modifier) {
    val open = LocalOpenTab.current
    Box(modifier.clip(RoundedCornerShape(24.dp)).clickable { open(Tab.ROAD) }
        .semantics { contentDescription = "Road view, beta. Opens the Road page" }) {
        RadarCanvas(scene, Modifier.fillMaxSize(), compact = true, preview = preview, smoother = smoother)
        Text(RoadText.TITLE, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Label, color = NovaColors.Ink,
            modifier = Modifier.align(Alignment.TopStart).padding(start = 18.dp, top = 12.dp))
        RoadText.statusLine(status, scene.accState)?.let { line ->
            Text(line.short, fontFamily = Body, fontSize = NovaType.Caption, color = NovaColors.Muted,
                modifier = Modifier.align(Alignment.TopEnd).padding(end = 18.dp, top = 14.dp))
        }
    }
}

/**
 * Fixed scenes for the owner's Road view previews (screenshots): a highway with four vehicles, one closing in fast; a
 * city street with a pedestrian and a cyclist; and a camera fault. Each with the smoother's view of it ([shown]: the
 * closing speeds and times to reach the live view works out) and the sensor health.
 */
object RadarPreview {
    data class Scene(val scene: RoadScene, val shown: List<RoadSmoother.Shown>, val health: SensorHealth.Health)

    private fun obj(slot: Int, long: Float, lat: Float, w: Float, l: Float, h: Float, cls: ObjClass, brake: Boolean = false) =
        RoadObject(slot, 20 + slot, long, lat, w, l, h, cls, brake, 0f, 90, 0)

    private fun shown(o: RoadObject, lane: Int, rel: Float, ttc: Float?, lead: Boolean = false) = RoadSmoother.Shown(
        o.slot, o.id, o.longM, o.latM, o.widthM, o.lengthM, o.heightM ?: 1.5f, o.cls, 0f, if (o.brake) 1f else 0f, 1f,
        lane = lane, relSpeedKmh = rel, timeToReachS = ttc, lead = lead, speedConfident = true)

    /** A three-lane highway bending gently left; we are in the middle lane at 110 km/h. */
    fun highway(): Scene {
        val lanes = Lanes(LineType.DASHED, LineType.DASHED, 1.75f, 1.85f, 3.6f, 0.0011f, true)
        val lead = obj(1, 21f, 0.25f, 1.82f, 4.6f, 1.45f, ObjClass.CAR, brake = true)        // closing in fast
        val truck = obj(2, 38f, 3.85f, 2.5f, 12f, 3.6f, ObjClass.TRUCK)
        val suv = obj(3, 6.5f, -3.55f, 1.95f, 4.8f, 1.72f, ObjClass.CAR)
        val far = obj(4, 66f, -3.2f, 1.8f, 4.5f, 1.48f, ObjClass.CAR)
        val objects = listOf(lead, truck, suv, far)
        val shown = listOf(shown(far, -1, 2f, null), shown(truck, 1, 4f, null), shown(lead, 0, -33f, 2.3f, lead = true),
            shown(suv, -1, -2f, null)).sortedByDescending { it.longM }
        return Scene(RoadScene(Status.OK, objects, lanes, atMs = 0L, accPrimaryId = 21, accState = AccState.ON, egoSpeedMps = 30.5f),
            shown, SensorHealth.Health.OK)
    }

    /** A city street at 30 km/h: a pedestrian crossing ahead, a cyclist at the kerb, a car stopped at the lights. */
    fun city(): Scene {
        val lanes = Lanes(LineType.DOUBLE, LineType.SOLID, 1.6f, 1.6f, 3.2f, 0f, true)
        val ped = obj(1, 14f, 0.45f, 0.55f, 0.5f, 1.75f, ObjClass.PED)
        val bike = obj(2, 8.5f, -2.35f, 0.6f, 1.75f, 1.75f, ObjClass.MOTO)
        val car = obj(3, 31f, -0.1f, 1.85f, 4.7f, 1.62f, ObjClass.CAR, brake = true)
        val van = obj(4, 47f, 3.3f, 2.1f, 7.8f, 2.7f, ObjClass.TRUCK)
        val objects = listOf(ped, bike, car, van)
        val shown = listOf(shown(van, 1, -1f, null), shown(car, 0, -30f, 3.6f, lead = true), shown(ped, 0, -30f, 1.7f),
            shown(bike, -1, -12f, null)).sortedByDescending { it.longM }
        return Scene(RoadScene(Status.OK, objects, lanes, atMs = 0L, accState = AccState.OFF, egoSpeedMps = 8.3f),
            shown, SensorHealth.Health.OK)
    }

    /** The owner's car's sensor fault: the camera stopped reporting (no lanes), the radar still sees two cars. */
    fun cameraFault(): Scene {
        val a = obj(1, 27f, 0.2f, 1.85f, 4.7f, 1.5f, ObjClass.CAR)
        val b = obj(2, 12f, 3.5f, 1.9f, 4.8f, 1.7f, ObjClass.CAR)
        val shown = listOf(shown(a, 0, -3f, null, lead = true), shown(b, 1, 1f, null))
        return Scene(RoadScene(Status.OK, listOf(a, b), Lanes.NONE, atMs = 0L, egoSpeedMps = 22f), shown,
            SensorHealth.Health(SensorHealth.State.STALE, SensorHealth.State.OK))
    }
}
