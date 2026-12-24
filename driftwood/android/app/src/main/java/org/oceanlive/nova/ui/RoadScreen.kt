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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.road.AccState
import org.oceanlive.nova.road.LineType
import org.oceanlive.nova.road.ObjClass
import org.oceanlive.nova.road.RawSample
import org.oceanlive.nova.road.RoadData
import org.oceanlive.nova.road.RoadDecode
import org.oceanlive.nova.road.RoadProjection
import org.oceanlive.nova.road.RoadProps
import org.oceanlive.nova.road.RoadScene
import org.oceanlive.nova.road.RoadSmoother
import org.oceanlive.nova.road.RoadTrack
import org.oceanlive.nova.road.Status

/*
 * The Road view (beta): what driver assist sees, drawn like a Tesla's driving visualisation. A passive display
 * (allowed while driving, like the map): no video, nothing to touch while driving, calm (no flashing, slow fades).
 * The data comes read-only from road/RoadPoller.kt; on cars without the vehicle-data bridge it says so.
 */

/** Whether the small Road card shows on Home (Settings, Home cards; off by default). */
object RoadCardPref {
    private const val KEY = "roadCard"
    private var flow: kotlinx.coroutines.flow.MutableStateFlow<Boolean>? = null
    fun flow(context: android.content.Context): kotlinx.coroutines.flow.StateFlow<Boolean> = flow
        ?: kotlinx.coroutines.flow.MutableStateFlow(context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE)
            .getBoolean(KEY, false)).also { flow = it }
    fun set(context: android.content.Context, on: Boolean) {
        context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        (flow(context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>).value = on
    }
}

/** Pure words for the Road view (unit-tested). */
object RoadText {
    const val TITLE = "Road view"
    const val SUBTITLE = "What driver assist sees. For information only."

    /**
     * The line over the road: [quiet] ones are drawn small and muted; [note] and [hint] smaller lines under it (the
     * note first). [short]: the text for the small Home card.
     */
    data class StatusLine(val text: String, val quiet: Boolean = false, val hint: String? = null, val note: String? = null,
                          val short: String = text)

    const val ACC_HINT = "Vehicles show best with adaptive cruise on"
    /**
     * Nothing reported is not an empty road: seen on the car 2026-12-18, driver assist forwards only a few objects
     * (mostly ahead, going our way; oncoming traffic never), the more so with the cruise off.
     */
    const val NONE_REPORTED = "Driver assist isn't reporting any vehicles"
    const val NONE_REPORTED_SHORT = "No vehicles reported"
    /** Objects are reported, but each one stands off the road (a post, a hydrant): hidden, so nothing is drawn. */
    const val ONLY_ROADSIDE = "Only objects beside the road right now"
    const val ONLY_ROADSIDE_SHORT = "Roadside only"
    const val SHARES_FEW = "The car only shares a few vehicles, mostly ahead of you in your direction"

    /**
     * The honest line over the road for [s] (null: nothing to say): the bridge missing, the reads failing, or quietly
     * that driver assist reports no vehicle ([NONE_REPORTED], never that the road is empty), with what the car shares
     * ([SHARES_FEW]) and the cruise hint when [acc] reads off ([RoadDecode.accHint]).
     */
    fun statusLine(s: Status, acc: AccState = AccState.UNKNOWN): StatusLine? = when (s) {
        Status.NO_BRIDGE -> StatusLine("Vehicle data bridge not connected")
        Status.READS_FAILING -> StatusLine("Driver assist data unavailable")
        Status.WAITING -> StatusLine("Connecting to driver assist\u2026", quiet = true)
        Status.NO_OBJECTS -> StatusLine(NONE_REPORTED, quiet = true, hint = if (RoadDecode.accHint(s, acc)) ACC_HINT else null,
            note = SHARES_FEW, short = NONE_REPORTED_SHORT)
        Status.ONLY_ROADSIDE -> StatusLine(ONLY_ROADSIDE, quiet = true, short = ONLY_ROADSIDE_SHORT)
        Status.PAUSED -> StatusLine("Road view resumes when the car is on")
        Status.OK -> null
    }

    /** The line's text alone for [s] (null: nothing to say). */
    fun status(s: Status): String? = statusLine(s)?.text

    /**
     * The lead car's small label: its distance in whole metres and, when [heldKmh] isn't 0 ([LeadSpeed]: steadied), whether
     * we close in on it (-) or it pulls away (+). In miles ([units]): feet, to the nearest 10 (the reading is no finer),
     * and mph, as the speed beside it is shown.
     */
    fun leadLabel(longM: Float, heldKmh: Int, units: Units = Units.KM): String {
        val d = if (units == Units.MI) "${kotlin.math.round(longM / FOOT_M / 10).toInt() * 10} ft" else "${kotlin.math.round(longM).toInt()} m"
        val k = kotlin.math.round(units.speed(kotlin.math.abs(heldKmh).toDouble())).toInt()
        return when {
            heldKmh == 0 -> d
            heldKmh < 0 -> "$d \u00b7 closing $k ${units.speed}"
            else -> "$d \u00b7 pulling away $k ${units.speed}"
        }
    }

    private const val FOOT_M = 0.3048f

    /** The speed part appears from this relative speed (km/h) ... */
    const val SPEED_SHOW_KMH = 3f
    /** ... and goes again only under this (hysteresis: following a car at about its speed, the label stays put). */
    const val SPEED_HIDE_KMH = 1.5f
    /** The speed is shown in steps of this many km/h (at least one step) ... */
    const val SPEED_STEP_KMH = 5
    /** ... and changes at most once in this long (ms). */
    const val SPEED_MIN_CHANGE_MS = 1_000L
    /** An unknown speed (the filter briefly unsure) keeps the last text this long before the speed part goes (ms). */
    const val SPEED_UNKNOWN_HOLD_MS = 1_500L

    /**
     * The lead car's relative speed as the label shows it (pure, unit-tested; no allocation): signed km/h in
     * [SPEED_STEP_KMH] steps, 0 for none. It appears at [SPEED_SHOW_KMH], goes under [SPEED_HIDE_KMH] (closing or
     * pulling away is kept until then), changes at most once per [SPEED_MIN_CHANGE_MS], and outlasts a brief unknown
     * by [SPEED_UNKNOWN_HOLD_MS]. A new lead starts afresh.
     */
    class LeadSpeed {
        var shown = 0; private set
        private var slot: Int? = null
        private var changedAt = Long.MIN_VALUE
        private var knownAt = Long.MIN_VALUE

        /**
         * The lead in [leadSlot] has relative speed [relKmh] (+ pulling away; null: unknown) at [nowMs]. Not
         * [confident] (RoadTrack.speedShown: too few real samples, unsteady, or stale): nothing is shown, at once.
         */
        fun update(leadSlot: Int?, relKmh: Float?, nowMs: Long, confident: Boolean = true): Int {
            if (leadSlot != slot) { slot = leadSlot; shown = 0; changedAt = Long.MIN_VALUE; knownAt = Long.MIN_VALUE }
            if (!confident) {
                if (shown != 0) changedAt = nowMs
                shown = 0; knownAt = Long.MIN_VALUE
                return 0
            }
            val want = if (relKmh == null || !relKmh.isFinite()) {
                if (knownAt != Long.MIN_VALUE && nowMs - knownAt <= SPEED_UNKNOWN_HOLD_MS) shown else 0
            } else {
                knownAt = nowMs
                val dir = if (shown > 0) 1 else if (shown < 0) -1 else 0
                when {
                    dir != 0 && dir * relKmh >= SPEED_HIDE_KMH -> dir * step(kotlin.math.abs(relKmh))
                    kotlin.math.abs(relKmh) >= SPEED_SHOW_KMH -> (if (relKmh < 0f) -1 else 1) * step(kotlin.math.abs(relKmh))
                    else -> 0
                }
            }
            if (want != shown && (changedAt == Long.MIN_VALUE || nowMs - changedAt >= SPEED_MIN_CHANGE_MS)) {
                shown = want; changedAt = nowMs
            }
            return shown
        }

        private fun step(kmh: Float): Int =
            (kotlin.math.round(kmh / SPEED_STEP_KMH).toInt() * SPEED_STEP_KMH).coerceAtLeast(SPEED_STEP_KMH)
    }

    /** The debug panel's tracking line: the cruise's targets and state, the lead car, the filter's rejections. */
    fun trackingSummary(scene: RoadScene, leadSlot: Int?, rejected: Int, gated: Int, moved: Int): String =
        "acc ${scene.accState.name.lowercase()} \u00b7 target id ${scene.accPrimaryId ?: "-"}, next ${scene.accSecondaryId ?: "-"}" +
            " \u00b7 lead slot ${leadSlot ?: "-"} \u00b7 rejected $rejected (gate $gated) \u00b7 moved $moved"

    /** One track's filter state for the debug panel. */
    fun trackLine(d: RoadSmoother.TrackDebug): String {
        fun f(v: Float, n: Int = 1) = "%.${n}f".format(java.util.Locale.ROOT, v)
        return "slot ${d.slot} id ${d.id ?: "-"}${if (d.confirmed) "" else " (candidate)"}: long ${f(d.longM)} m \u00b1${f(d.longStdM)}" +
            " v ${f(d.vLongMps)} m/s (${d.longUpdates}) \u00b7 lat ${f(d.latRoadM)} m \u00b1${f(d.latStdM)} v ${f(d.vLatMps, 2)} m/s" +
            " (${d.latUpdates}) \u00b7 lane ${d.lane ?: "-"} \u00b7 ${d.cls}${if (d.cutIn) " \u00b7 cutting in" else ""}" +
            (d.groundMps?.let { " \u00b7 ground ${f(it)} m/s" } ?: "") + (if (d.clutter) " \u00b7 roadside, hidden" else "")
    }

    /**
     * The raw-values panel only opens with the car stopped (the head unit's speed reads 0): it is dense text, not for
     * driving. Starting a recording needs Park as well, when the gear is known (an unknown gear with speed 0 counts:
     * this head unit may never report P). A recording started stopped keeps going while driving (calibration needs
     * driving data); the panel then shrinks to one calm line.
     */
    fun debugAllowed(v: org.oceanlive.nova.link.Vehicle?): Boolean = v != null && v.speedCentiKmh == 0
    fun recordAllowed(v: org.oceanlive.nova.link.Vehicle?): Boolean =
        debugAllowed(v) && !org.oceanlive.nova.car.Driving.knownDriving(v)

    /** The one line shown instead of the panel while driving with a recording on. */
    fun recordingLine(rows: Int): String = "Recording\u2026 $rows rows"

    /** "12 ms" / "3.4 s" for the debug panel's ages. */
    fun age(ms: Long): String = if (ms < 1000) "$ms ms" else "%.1f s".format(java.util.Locale.ROOT, ms / 1000.0)
}

/**
 * The live scene while the caller is shown and the app is in front (subscribes on ON_START, lets go on ON_STOP), or
 * [preview] as it is (screenshots: nothing is polled in inspection mode).
 */
@Composable
fun rememberRoadScene(preview: RoadScene? = null): RoadScene {
    if (preview != null || LocalInspectionMode.current) return preview ?: RoadScene(Status.NO_BRIDGE)
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    // no polling in a safe start after repeated crashes (CrashGuard.kt) until the owner resumes
    val paused by org.oceanlive.nova.SafeStart.pausedFlow.collectAsState()
    DisposableEffect(lifecycle, paused) {
        if (paused) return@DisposableEffect onDispose {}
        var handle: AutoCloseable? = null
        val watch = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> if (handle == null) handle = RoadData.subscribe()
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> { handle?.close(); handle = null }
                else -> {}
            }
        }
        lifecycle.addObserver(watch)
        onDispose { lifecycle.removeObserver(watch); handle?.close(); handle = null }
    }
    val s by RoadData.scene.collectAsState()
    return s
}

/**
 * The Road page: title (long-press: the raw values), the road, and a calm status line when there's nothing to draw.
 * [ownerDesign]: the owner's redesigned drawing (ui/RadarScreen.kt), only in the owner's build
 * (BuildConfig.OWNER_PREVIEW_FEATURES); every other build keeps this page as it is. [ownerPreview]: a fixed scene for
 * the owner design's screenshots.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RoadScreen(previewScene: RoadScene? = null, ownerDesign: Boolean = org.oceanlive.nova.OwnerPreview.enabled,
               ownerPreview: RadarPreview.Scene? = null) {
    @Suppress("NAME_SHADOWING") val previewScene = ownerPreview?.scene ?: previewScene
    val scene = rememberRoadScene(previewScene)
    val live = previewScene == null && !LocalInspectionMode.current
    val context = LocalContext.current
    val rec = if (live) remember { RoadData.recorder(context) } else null
    // open again when a recording is running (started on this page before the floating Driftwood took over)
    var debug by remember { mutableStateOf(rec?.recording == true) }
    // the car stopped / in Park (from the head unit), only as often as that changes
    val stopped by produceState(!live || RoadText.debugAllowed(org.oceanlive.nova.Hub.state.value.vehicle)) {
        if (live) org.oceanlive.nova.Hub.state.collect { value = RoadText.debugAllowed(it.vehicle) }
    }
    val parked by produceState(!live || RoadText.recordAllowed(org.oceanlive.nova.Hub.state.value.vehicle)) {
        if (live) org.oceanlive.nova.Hub.state.collect { value = RoadText.recordAllowed(it.vehicle) }
    }
    var recording by remember { mutableStateOf(false) }
    var recRows by remember { mutableStateOf(0) }
    if (live && debug) WhileShown {
        while (true) { recording = rec?.recording == true; recRows = rec?.rows ?: 0; delay(1000) }
    }
    // moving: the panel closes, unless a recording started in Park is running (then one line, nothing to touch)
    LaunchedEffect(stopped, recording, debug) {
        if (!stopped && debug && rec?.recording != true) debug = false
    }
    if (live) DisposableEffect(debug) {
        RoadData.debug = debug
        onDispose { RoadData.debug = false }
    }
    // Leaving the page doesn't end a recording: driving off swaps this screen for the floating Driftwood, whose Road page
    // carries on with it. It ends by itself after 3 minutes (RoadRecorder); what is there so far goes to the file.
    if (rec != null) DisposableEffect(Unit) { onDispose { RoadData.io { rec.flush() } } }
    val smoother = remember { RoadSmoother() }
    val status = rememberShownStatus(scene, smoother, live)
    if (ownerDesign) {
        OwnerRoadPage(scene, status, smoother, preview = previewScene != null, previewShown = ownerPreview?.shown,
            previewHealth = ownerPreview?.health ?: if (previewScene != null) org.oceanlive.nova.road.radar.SensorHealth.Health.OFF else null,
            onTitleLongPress = { if (debug) { debug = false; RoadData.io { rec?.stop() } } else if (stopped) debug = true }) {
            if (debug && stopped) RoadDebugPanel(if (live) null else scene, Modifier.fillMaxSize(), recordAllowed = parked,
                smoother = smoother) { debug = false; RoadData.io { rec?.stop() } }
            else if (debug) Box(Modifier.fillMaxSize()) {
                Text(liveNumbers(RoadText.recordingLine(recRows)), fontFamily = Body, fontSize = NovaType.Caption, color = NovaColors.Muted,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp))
            }
        }
        return
    }
    Column(Modifier.fillMaxSize().glass().padding(horizontal = 24.dp, vertical = 18.dp)) {
        Row(
            Modifier.combinedClickable(onClick = {}, onLongClick = {
                if (debug) { debug = false; RoadData.io { rec?.stop() } } else if (stopped) debug = true
            })
                .semantics { contentDescription = "Road view, beta. Long-press for raw values" },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(RoadText.TITLE, fontFamily = Display, fontSize = 30.sp, color = NovaColors.Ink)
            BetaPill()
        }
        Text(RoadText.SUBTITLE, fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            RoadCanvas(scene, Modifier.fillMaxSize(), compact = false, preview = previewScene != null, smoother = smoother)
            RoadText.statusLine(status, scene.accState)?.let { line ->
                Column(Modifier.align(Alignment.TopCenter).padding(top = 48.dp, start = 24.dp, end = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(line.text, fontFamily = Body, fontSize = if (line.quiet) NovaType.Caption else NovaType.Body,
                        color = if (line.quiet) NovaColors.Muted.copy(alpha = .75f) else NovaColors.Muted, textAlign = TextAlign.Center)
                    line.note?.let { Text(it, fontFamily = Body, fontSize = NovaType.Caption, color = NovaColors.Muted.copy(alpha = .55f),
                        textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp)) }
                    line.hint?.let { Text(it, fontFamily = Body, fontSize = NovaType.Caption, color = NovaColors.Muted.copy(alpha = .6f),
                        textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp)) }
                }
            }
            if (debug && stopped) RoadDebugPanel(if (live) null else scene, Modifier.fillMaxSize(), recordAllowed = parked,
                smoother = smoother) { debug = false; RoadData.io { rec?.stop() } }
            else if (debug) Text(liveNumbers(RoadText.recordingLine(recRows)), fontFamily = Body, fontSize = NovaType.Caption, color = NovaColors.Muted,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp))
        }
    }
}

@Composable
private fun BetaPill() {
    Text("Beta", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Caption, color = NovaColors.Ink,
        modifier = Modifier.background(NovaColors.CyanSoft, PillShape).padding(horizontal = 12.dp, vertical = 4.dp))
}

/** For the screenshot tests: the scene Home's Road card draws (null, always in the app: the car's own). */
internal val LocalRoadPreview = androidx.compose.runtime.staticCompositionLocalOf<RoadScene?> { null }

/** The card on Home (off by default): the road within 60 m; a tap opens the Road page. [ownerDesign]: as RoadScreen. */
@Composable
fun RoadCard(modifier: Modifier = Modifier, previewScene: RoadScene? = LocalRoadPreview.current,
             ownerDesign: Boolean = org.oceanlive.nova.OwnerPreview.enabled) {
    val scene = rememberRoadScene(previewScene)
    val open = LocalOpenTab.current
    val smoother = remember { RoadSmoother() }
    val status = rememberShownStatus(scene, smoother, previewScene == null && !LocalInspectionMode.current)
    if (ownerDesign) { OwnerRoadCard(scene, status, smoother, preview = previewScene != null, modifier = modifier); return }
    Box(modifier.glass().clickable { open(Tab.ROAD) }.semantics { contentDescription = "Road view, beta. Opens the Road page" }) {
        // the road is drawn on past its canvas toward the viewer: cut at the card's edge (a plain rectangle: rounded
        // clips are slow on the ICC, and the road never reaches the card's corners)
        RoadCanvas(scene, Modifier.fillMaxSize().padding(1.dp).clipToBounds().padding(7.dp), compact = true, preview = previewScene != null, smoother = smoother)
        Row(Modifier.align(Alignment.TopStart).padding(start = 18.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(RoadText.TITLE, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Label, color = NovaColors.Ink)
            BetaPill()
        }
        RoadText.statusLine(status, scene.accState)?.let { line ->
            Text(line.short, fontFamily = Body, fontSize = NovaType.Caption,
                color = if (line.quiet) NovaColors.Muted.copy(alpha = .75f) else NovaColors.Muted,
                modifier = Modifier.align(Alignment.TopEnd).padding(end = 18.dp, top = 14.dp))
        }
    }
}

/**
 * The status the screen shows ([RoadDecode.shownStatus]): the scene's, or [Status.ONLY_ROADSIDE] while every object
 * driver assist reports is hidden as roadside clutter (never "none reported": objects ARE reported). Checked twice a
 * second; recomposes only when that changes.
 */
@Composable
private fun rememberShownStatus(scene: RoadScene, smoother: RoadSmoother, live: Boolean): Status {
    var onlyClutter by remember { mutableStateOf(false) }
    if (live) WhileShown(smoother) {
        while (true) {
            onlyClutter = RoadDecode.shownStatus(Status.OK, smoother.onlyClutterSince, RoadData.now()) == Status.ONLY_ROADSIDE
            delay(STATUS_CHECK_MS)
        }
    }
    return if (onlyClutter && scene.status == Status.OK) Status.ONLY_ROADSIDE else scene.status
}

private const val STATUS_CHECK_MS = 500L

/**
 * The road itself. Positions are smoothed between samples ([RoadSmoother]); frames are drawn (at most ~30 a second)
 * only while something is shown or fading, otherwise only when new data comes, to spare the head unit's CPU.
 */
@Composable
fun RoadCanvas(scene: RoadScene, modifier: Modifier = Modifier, compact: Boolean = false, preview: Boolean = false,
               smoother: RoadSmoother = remember { RoadSmoother() }) {
    val still = preview || LocalInspectionMode.current
    // the frame clock is read only inside the draw lambda below: a new frame redraws, it doesn't recompose
    val frameAt = remember { mutableLongStateOf(0L) }
    val staticShown = if (still) roadStaticShown(scene) else null
    if (!still) {
        val objects = rememberUpdatedState(scene.objects)
        val target = rememberUpdatedState(scene.accPrimaryId)
        val ego = rememberUpdatedState(scene.egoSpeedMps)
        // the road to snap to: lane width, curve and our offset in the lane, as the lane lines are drawn
        val road = rememberUpdatedState(org.oceanlive.nova.road.RoadTrack.roadFrame(scene.lanes))
        // new samples wake the frame loop below; with nothing to draw it sleeps until one comes
        val wake = remember(smoother) { kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED) }
        LaunchedEffect(smoother) {
            // new samples go to the smoother off the composition, once per change of the objects
            snapshotFlow { objects.value }.collect { list ->
                smoother.update(list, RoadData.now(), road.value, target.value, ego.value)
                frameAt.longValue = RoadData.now()
                wake.trySend(Unit)
            }
        }
        WhileShown(smoother) {
            // at most ~30 frames a second while something is shown or fading; idle otherwise
            while (true) {
                if (smoother.busy()) {
                    withFrameMillis { }
                    val t = RoadData.now()
                    if (t - frameAt.longValue >= FRAME_MS) frameAt.longValue = t
                } else wake.receive()
            }
        }
    }
    val light = org.oceanlive.nova.ui.Themes.current.palette.light
    val ink = NovaColors.Ink
    val muted = NovaColors.Muted
    val cyan = NovaColors.Cyan
    val warn = NovaColors.Warn
    val bad = NovaColors.Bad
    val edge = NovaColors.Edge
    val haze = { a: Int -> NovaColors.haze(a) }
    val panel = NovaColors.Panel
    val measurer = rememberTextMeasurer(cacheSize = 8)
    val leadSpeed = remember { RoadText.LeadSpeed() }
    val labelStyle = TextStyle(fontFamily = Body, fontSize = NovaType.Caption, color = ink)
    Canvas(modifier.semantics { contentDescription = roadDescription(scene) }) {
        val now = maxOf(frameAt.longValue, RoadData.now())
        val shown = staticShown ?: smoother.frame(now)
        val proj = if (compact) RoadProjection.compact(size.width, size.height) else RoadProjection.page(size.width, size.height)
        val lanes = scene.lanes
        val c = lanes.curvature1pm
        val laneW = lanes.laneWidthM
        val outer = laneW * 1.5f
        // 1. the road surface: a soft band fading into the distance
        roadBand(proj, c, lanes.leftOffsetM + laneW, lanes.rightOffsetM + laneW, Brush.verticalGradient(
            listOf(haze(0), haze(if (light) 30 else 22), haze(if (light) 38 else 30)), startY = proj.horizonY, endY = size.height))
        if (!lanes.valid) roadBand(proj, c, outer / 2.5f, outer / 2.5f, Brush.verticalGradient(
            listOf(haze(4), haze(16)), startY = proj.horizonY, endY = size.height))
        // 2. lane lines
        val lineCol = if (light) ink.copy(alpha = .5f) else haze(150)
        if (lanes.valid) {
            laneLine(proj, c, lanes.leftOffsetM, lanes.leftType, lineCol)
            laneLine(proj, c, -lanes.rightOffsetM, lanes.rightType, lineCol)
            // the next lanes' outer lines, faint
            laneLine(proj, c, lanes.leftOffsetM + laneW, LineType.DASHED, lineCol.copy(alpha = lineCol.alpha * .35f))
            laneLine(proj, c, -lanes.rightOffsetM - laneW, LineType.DASHED, lineCol.copy(alpha = lineCol.alpha * .35f))
        }
        // 3. the cruise gap band ahead (static)
        scene.gap?.let { g ->
            val half = (minOf(lanes.leftOffsetM, lanes.rightOffsetM) - .35f).coerceAtLeast(.6f)
            val p = bandPath(proj, c, 3f, minOf(g.lengthM, proj.maxLongM), half, half)
            if (p != null) {
                drawPath(p, cyan.copy(alpha = .14f))
                drawPath(p, cyan.copy(alpha = .35f), style = Stroke(width = 2.dp.toPx()))
            }
        }
        // 4. road works: small cones at the right edge
        scene.construction?.distM?.let { d ->
            for (k in 0..2) cone(proj, -(lanes.rightOffsetM + .5f) + RoadProjection.bend(c, d + k * 4f), d + k * 4f, warn)
        }
        // 5. the other road users, far to near
        for (o in shown) {
            if (compact && o.longM > 60f) continue
            vehicle(proj, o, ink, muted, edge, bad, haze, light, cyan)
            if (o.cutIn) cutInMarker(proj, o, warn)
        }
        // the lead car's label (distance, closing speed) over it, drawn last so nothing covers it
        val lead = shown.firstOrNull { it.lead && !(compact && it.longM > 60f) }
        // the speed part steadied (hysteresis, steps, at most one change a second): no flickering, resizing label
        // and only while the estimate is confident (RoadTrack.speedShown): stale or unsteady, it goes at once
        val heldKmh = leadSpeed.update(lead?.slot, lead?.relSpeedKmh, now, confident = lead?.speedConfident == true)
        lead?.let { leadLabel(proj, it, heldKmh, measurer, labelStyle, panel, cyan) }
        // 6. our car
        ownCar(proj, ink, cyan, light)
    }
}

/** The static (preview) objects, with lanes and the lead car worked out as the live view does. */
internal fun roadStaticShown(scene: RoadScene): List<RoadSmoother.Shown> {
    val frame = RoadTrack.roadFrame(scene.lanes)
    val list = scene.objects.map { o ->
        RoadSmoother.Shown(o.slot, o.id, o.longM, o.latM, o.widthM, o.lengthM, o.heightM ?: RoadDecode.defaultHeight(o.cls),
            o.cls, o.headingRad ?: 0f, if (o.brake) 1f else 0f, 1f,
            lane = RoadTrack.laneIndex(frame.toRoad(o.latM, o.longM), frame.laneWidthM))
    }.sortedByDescending { it.longM }.toMutableList()
    RoadTrack.pickLead(list, scene.accPrimaryId)?.let { list[it] = list[it].copy(lead = true) }
    return list
}

/** The lead car's small label over its roof: a soft pill, no motion of its own (calm). */
private fun DrawScope.leadLabel(proj: RoadProjection, o: RoadSmoother.Shown, heldKmh: Int, measurer: TextMeasurer, style: TextStyle,
                                panel: Color, accent: Color) {
    val alpha = o.alpha.coerceIn(0f, 1f)
    if (alpha <= 0.05f) return
    val at = proj.toScreenUp(o.latM, o.longM - o.lengthM / 2f, o.heightM + .5f) ?: return
    val layout = measurer.measure(liveNumbers(RoadText.leadLabel(o.longM, heldKmh, org.oceanlive.nova.cluster.ClusterConfig.settings.value.units)), style)
    val padX = 8.dp.toPx(); val padY = 3.dp.toPx()
    val w = layout.size.width + 2 * padX
    val h = layout.size.height + 2 * padY
    val left = (at.first - w / 2f).coerceIn(0f, (size.width - w).coerceAtLeast(0f))
    val top = (at.second - h - 4.dp.toPx()).coerceAtLeast(0f)
    drawRoundRect(panel.copy(alpha = .82f * alpha), topLeft = Offset(left, top), size = androidx.compose.ui.geometry.Size(w, h),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(h / 2f))
    drawRoundRect(accent.copy(alpha = .6f * alpha), topLeft = Offset(left, top), size = androidx.compose.ui.geometry.Size(w, h),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(h / 2f), style = Stroke(width = 1.dp.toPx()))
    drawText(layout, topLeft = Offset(left + padX, top + padY), alpha = alpha)
}

/** A subtle, steady chevron on the road beside an object cutting in, pointing toward our lane. */
private fun DrawScope.cutInMarker(proj: RoadProjection, o: RoadSmoother.Shown, col: Color) {
    val lane = o.lane ?: return
    val alpha = o.alpha.coerceIn(0f, 1f)
    if (alpha <= 0.05f) return
    // toward our lane: right for a car on the left (already drawn in our lane: by the side it is still on)
    val dir = when { lane > 0 -> -1f; lane < 0 -> 1f; o.latM > .2f -> -1f; o.latM < -.2f -> 1f; else -> return }
    val inner = o.latM + dir * (o.widthM / 2f + .35f)
    val tip = proj.toScreen(inner + dir * .5f, o.longM) ?: return
    val a = proj.toScreen(inner, o.longM + .7f) ?: return
    val b = proj.toScreen(inner, o.longM - .7f) ?: return
    drawPath(Path().apply { moveTo(a.first, a.second); lineTo(tip.first, tip.second); lineTo(b.first, b.second) },
        col.copy(alpha = .7f * alpha), style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
}

private const val FRAME_MS = 33L

private fun roadDescription(s: RoadScene): String =
    RoadText.statusLine(s.status, s.accState)?.let { l -> l.text + (l.note?.let { ". $it" } ?: "") + (l.hint?.let { ". $it" } ?: "") }
        ?: "${s.objects.size} road users around the car"

/** A path around the road between [leftM] (to the left) and [rightM] (to the right), bending with [c]. */
private fun bandPath(proj: RoadProjection, c: Float, fromLong: Float, toLong: Float, leftM: Float, rightM: Float): Path? {
    val ls = ArrayList<Pair<Float, Float>>()
    val rs = ArrayList<Pair<Float, Float>>()
    var l = fromLong
    while (l <= toLong + .01f) {
        val b = RoadProjection.bend(c, l)
        proj.toScreen(leftM + b, l)?.let { ls += it }
        proj.toScreen(-rightM + b, l)?.let { rs += it }
        l += if (l < 30f) 2f else 5f
    }
    if (ls.size < 2 || rs.size < 2) return null
    return Path().apply {
        moveTo(ls[0].first, ls[0].second)
        for (p in ls.drop(1)) lineTo(p.first, p.second)
        for (p in rs.reversed()) lineTo(p.first, p.second)
        close()
    }
}

private fun DrawScope.roadBand(proj: RoadProjection, c: Float, leftM: Float, rightM: Float, brush: Brush) {
    bandPath(proj, c, proj.minLongM, proj.maxLongM, leftM, rightM)?.let { drawPath(it, brush) }
}

/** One lane line at [offsetM] (to the left), tapering with distance; dashes 3 m on, 6 m off (static: calm). */
private fun DrawScope.laneLine(proj: RoadProjection, c: Float, offsetM: Float, type: LineType, col: Color) {
    if (type == LineType.NONE) return
    val color = if (type == LineType.UNKNOWN) col.copy(alpha = col.alpha * .45f) else col
    val dashed = type == LineType.DASHED || type == LineType.UNKNOWN
    val offsets = if (type == LineType.DOUBLE) listOf(offsetM - .12f, offsetM + .12f) else listOf(offsetM)
    for (off in offsets) {
        var l = proj.minLongM
        while (l < proj.maxLongM) {
            val step = if (l < 30f) 1f else if (l < 90f) 3f else 6f
            val inDash = !dashed || ((l - proj.minLongM) % 9f + 9f) % 9f < 3f
            if (inDash) {
                val a = proj.toScreen(off + RoadProjection.bend(c, l), l)
                val b = proj.toScreen(off + RoadProjection.bend(c, l + step), l + step)
                if (a != null && b != null) {
                    val w = (proj.scaleAt(l) * .14f).coerceIn(1.2f, 14f)
                    // fading into the distance
                    val far = (l / proj.maxLongM).coerceIn(0f, 1f)
                    drawLine(color.copy(alpha = color.alpha * (1f - .75f * far * far)), Offset(a.first, a.second),
                        Offset(b.first, b.second), strokeWidth = w, cap = StrokeCap.Butt)
                }
            }
            l += step
        }
    }
}

private fun DrawScope.cone(proj: RoadProjection, latM: Float, longM: Float, col: Color) {
    val base = proj.toScreen(latM, longM) ?: return
    val s = proj.scaleAt(longM)
    val h = .75f * s
    val w = .45f * s
    val p = Path().apply {
        moveTo(base.first, base.second - h); lineTo(base.first + w / 2, base.second); lineTo(base.first - w / 2, base.second); close()
    }
    drawPath(p, col.copy(alpha = .85f))
}

private fun quad(a: Pair<Float, Float>, b: Pair<Float, Float>, c: Pair<Float, Float>, d: Pair<Float, Float>) = Path().apply {
    moveTo(a.first, a.second); lineTo(b.first, b.second); lineTo(c.first, c.second); lineTo(d.first, d.second); close()
}

/** Another road user: a soft shadow, the visible side, the top and the rear, brake lights glowing steadily. */
private fun DrawScope.vehicle(
    proj: RoadProjection, o: RoadSmoother.Shown, ink: Color, muted: Color, edge: Color, bad: Color,
    haze: (Int) -> Color, light: Boolean, accent: Color,
) {
    val small = o.cls == ObjClass.MOTO || o.cls == ObjClass.PED
    val w = if (small) o.widthM.coerceAtMost(.9f) else o.widthM
    val len = o.lengthM
    val h = o.heightM
    val rear = o.longM - len / 2f
    val front = o.longM + len / 2f
    val l = o.latM + w / 2f
    val r = o.latM - w / 2f
    val alpha = o.alpha.coerceIn(0f, 1f)
    if (alpha <= 0.01f) return
    val base = when (o.cls) {
        ObjClass.CAR -> muted.copy(alpha = .85f)
        ObjClass.TRUCK -> lerp(muted, ink, .3f).copy(alpha = .88f)
        ObjClass.MOTO, ObjClass.PED -> muted.copy(alpha = .8f)
        ObjClass.UNKNOWN -> haze(120)
    }
    fun pt(lat: Float, long: Float, up: Float) = proj.toScreenUp(lat, long, up)
    val rbl = pt(l, rear, 0f) ?: return
    val rbr = pt(r, rear, 0f) ?: return
    val rtl = pt(l, rear, h) ?: return
    val rtr = pt(r, rear, h) ?: return
    val ftl = pt(l, front, h)
    val ftr = pt(r, front, h)
    val fbl = pt(l, front, 0f)
    val fbr = pt(r, front, 0f)
    // shadow on the road (the lead car: a soft accent glow under it instead)
    if (fbl != null && fbr != null) drawPath(quad(rbl, rbr, fbr, fbl),
        if (o.lead) accent.copy(alpha = .22f * alpha) else Color.Black.copy(alpha = (if (light) .10f else .22f) * alpha))
    // the side we can see (the one facing the centre line)
    val sideCol = lerp(base, Color.Black, .18f).copy(alpha = base.alpha * alpha)
    if (o.latM > .3f && fbr != null && ftr != null) drawPath(quad(rbr, fbr, ftr, rtr), sideCol)
    if (o.latM < -.3f && fbl != null && ftl != null) drawPath(quad(rbl, fbl, ftl, rtl), sideCol)
    // the top
    if (ftl != null && ftr != null) drawPath(quad(rtl, rtr, ftr, ftl), lerp(base, ink, .18f).copy(alpha = base.alpha * alpha))
    // the rear face
    val rearPath = quad(rbl, rbr, rtr, rtl)
    drawPath(rearPath, base.copy(alpha = base.alpha * alpha))
    if (o.cls == ObjClass.UNKNOWN)
        drawPath(rearPath, edge.copy(alpha = alpha), style = Stroke(width = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))))
    else drawPath(rearPath, edge.copy(alpha = edge.alpha * alpha), style = Stroke(width = 1.dp.toPx()))
    // the lead car: outlined in the accent, steady
    if (o.lead) drawPath(rearPath, accent.copy(alpha = .85f * alpha), style = Stroke(width = 2.dp.toPx()))
    // brake lights: two small lamps and a soft, steady glow
    if (!small && o.brake > 0.01f) {
        val s = proj.scaleAt(rear)
        val lampUp = h * .62f
        for (side in listOf(l - .28f, r + .28f)) {
            val c = pt(side, rear, lampUp) ?: continue
            val glowR = (.75f * s).coerceAtLeast(4f)
            drawCircle(Brush.radialGradient(listOf(bad.copy(alpha = .35f * o.brake * alpha), Color.Transparent),
                center = Offset(c.first, c.second), radius = glowR), radius = glowR, center = Offset(c.first, c.second))
            drawRoundRect(bad.copy(alpha = o.brake * alpha), topLeft = Offset(c.first - .16f * s, c.second - .06f * s),
                size = androidx.compose.ui.geometry.Size(.32f * s, .12f * s),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(.05f * s))
        }
    }
}

/** Our car at the bottom centre: a simple Ocean-like body (roof and rear), outlined in the accent colour. */
private fun DrawScope.ownCar(proj: RoadProjection, ink: Color, cyan: Color, light: Boolean) {
    val w = 1.99f; val len = 4.78f; val h = 1.55f
    val rear = -len / 2f; val front = len / 2f
    val l = w / 2f; val r = -w / 2f
    fun pt(lat: Float, long: Float, up: Float) = proj.toScreenUp(lat, long, up)
    val rbl = pt(l, rear, 0f) ?: return
    val rbr = pt(r, rear, 0f) ?: return
    val rtl = pt(l, rear, h) ?: return
    val rtr = pt(r, rear, h) ?: return
    val ftl = pt(l, front, h * .85f) ?: return
    val ftr = pt(r, front, h * .85f) ?: return
    val fbl = pt(l, front, 0f) ?: return
    val fbr = pt(r, front, 0f) ?: return
    // light: a white car outlined in the accent; at night a pale one, so it stands apart from the others
    val body = if (light) Color.White else lerp(ink, Color.White, .3f)
    drawPath(quad(rbl, rbr, fbr, fbl), Color.Black.copy(alpha = if (light) .12f else .25f))
    drawPath(quad(rtl, rtr, ftr, ftl), body.copy(alpha = .95f))
    // the glass roof
    val gl = pt(l - .25f, rear + .9f, h)
    val gr = pt(r + .25f, rear + .9f, h)
    val gfr = pt(r + .25f, front - 1.4f, h * .9f)
    val gfl = pt(l - .25f, front - 1.4f, h * .9f)
    if (gl != null && gr != null && gfr != null && gfl != null) drawPath(quad(gl, gr, gfr, gfl), lerp(body, cyan, .35f).copy(alpha = .9f))
    val rearPath = quad(rbl, rbr, rtr, rtl)
    drawPath(rearPath, lerp(body, Color.Black, if (light) .06f else .14f))
    drawPath(rearPath, cyan.copy(alpha = .9f), style = Stroke(width = 2.dp.toPx()))
    drawPath(quad(rtl, rtr, ftr, ftl), cyan.copy(alpha = .7f), style = Stroke(width = 1.5.dp.toPx()))
    // the full-width light bar
    val bl = pt(l - .1f, rear, h * .7f)
    val br = pt(r + .1f, rear, h * .7f)
    if (bl != null && br != null) drawLine(cyan.copy(alpha = .8f), Offset(bl.first, bl.second), Offset(br.first, br.second),
        strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
}

/**
 * The raw values (long-press the title): each slot's signals as read and how old, what was decoded or why not, the
 * scene signals, the read rate, and "Record 3 min" for working out the encodings. For the owner, in Park.
 */
@Composable
fun RoadDebugPanel(previewScene: RoadScene?, modifier: Modifier = Modifier, recordAllowed: Boolean = true,
                   smoother: RoadSmoother? = null, onClose: () -> Unit) {
    val still = LocalInspectionMode.current
    val context = LocalContext.current
    var tick by remember { mutableLongStateOf(0L) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    WhileShown { while (true) { delay(1000); tick++ } }
    // sampled once a second (not on every read): ~140 rows of text, on a 2018-era head unit
    val raw = remember(tick) { if (still) emptyMap<String, RawSample>() else RoadData.raw.value }
    val decoded = remember(tick) { if (still) emptyMap<Int, RoadDecode.Decoded>() else RoadData.decoded.value }
    val scene = remember(tick) { previewScene ?: if (still) RoadScene(Status.NO_BRIDGE) else RoadData.scene.value }
    val rec = if (still) null else remember { RoadData.recorder(context) }
    val tracks = remember(tick) { smoother?.debugTracks().orEmpty() }
    val now = if (still) 0L else RoadData.now().also { tick.hashCode() }
    val mono = FontFamily.Monospace
    Column(modifier.glass(fill = NovaColors.Panel).verticalScroll(rememberScrollState()).padding(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Raw values (beta)", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Label,
                color = NovaColors.Ink, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = onClose) { Text("Close") }
        }
        Text("Reads ${"%.1f".format(java.util.Locale.ROOT, scene.readsPerSec)}/s · status ${scene.status.name.lowercase()}" +
            " · ${scene.objects.size} drawn", fontFamily = mono, fontSize = NovaType.Caption, color = NovaColors.Muted)
        if (rec != null) Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val on = rec.recording.also { tick.hashCode() }
            OutlinedButton(enabled = on || recordAllowed, onClick = {
                val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date())
                scope.launch {                                // files: off the main thread
                    withContext(Dispatchers.IO) { if (on) rec.stop() else if (recordAllowed) rec.start(stamp) }
                    tick++
                }
            }) { Text(if (on) "Stop" else "Record 3 min") }
            val f = rec.file
            if (on) Text(liveNumbers("Recording ${RoadText.age(rec.elapsedMs())}, ${rec.rows} rows"), fontFamily = Body, fontSize = NovaType.Caption, color = NovaColors.Muted)
            else Text(when {
                f != null -> "Saved ${f.absolutePath}"
                !recordAllowed -> "Recording starts in Park"
                else -> "Saves the raw samples on this head unit only"
            }, fontFamily = Body, fontSize = NovaType.Caption, color = NovaColors.Muted)
        }
        fun line(name: String): String {
            val s = raw[name] ?: return "\u2013"
            val v = s.raw ?: "ERR ${s.err}"
            val d = RoadDecode.describe(name, s.raw)
            return "$v${if (d.isNotEmpty()) " ($d)" else ""} \u00b7 ${RoadText.age((now - s.atMs).coerceAtLeast(0))}"
        }
        SectionTitle("Scene")
        val l = scene.lanes
        Text("lanes ${if (l.valid) "valid" else "not seen"}: left ${l.leftType} ${"%.2f".format(java.util.Locale.ROOT, l.leftOffsetM)} m, " +
            "right ${l.rightType} ${"%.2f".format(java.util.Locale.ROOT, l.rightOffsetM)} m, width ${"%.2f".format(java.util.Locale.ROOT, l.laneWidthM)} m, " +
            "curvature ${"%.5f".format(java.util.Locale.ROOT, l.curvature1pm)} 1/m; gap ${scene.gap?.level ?: "-"}; works ${scene.construction?.type ?: "-"}",
            fontFamily = mono, fontSize = NovaType.Caption, color = NovaColors.Ink)
        SectionTitle("Tracking")
        Text(RoadText.trackingSummary(scene, smoother?.leadSlot, smoother?.rejectedJumps ?: 0, smoother?.gatedSamples ?: 0,
            smoother?.movedTracks ?: 0), fontFamily = mono, fontSize = NovaType.Caption, color = NovaColors.Ink)
        for (d in tracks) Text(RoadText.trackLine(d), fontFamily = mono, fontSize = NovaType.Caption,
            color = if (d.confirmed) NovaColors.Ink else NovaColors.Muted)
        for (p in RoadProps.Scene.ALL) Text("${p.name.removePrefix("FISKER_BUS2_ADAS_")}  ${line(p.name)}", fontFamily = mono, fontSize = NovaType.Caption,
            color = NovaColors.Ink)
        for (s in RoadProps.SLOTS) {
            SectionTitle("Object ${s.n}")
            val d = decoded[s.n]
            Text(when {
                d?.obj != null -> d.obj.let { o -> "drawn: ${o.cls} at ${"%.1f".format(java.util.Locale.ROOT, o.longM)} m ahead, " +
                    "${"%.1f".format(java.util.Locale.ROOT, o.latM)} m left${if (o.brake) ", braking" else ""}" }
                d?.reason != null -> "not drawn: ${d.reason}"
                else -> "not decoded yet"
            }, fontFamily = mono, fontSize = NovaType.Caption, color = if (d?.obj != null) NovaColors.Good else NovaColors.Muted)
            for (p in s.all) if (raw[p.name] != null) Text("${p.name.removePrefix("FISKER_BUS2_ADAS_")}  ${line(p.name)}",
                fontFamily = mono, fontSize = NovaType.Caption, color = NovaColors.Ink)
        }
    }
}

/** A fixed scene for the screenshots and previews: three cars, one braking, a truck, lanes and the cruise gap. */
object RoadPreview {
    fun demo(): RoadScene = RoadScene(
        Status.OK,
        objects = listOf(
            org.oceanlive.nova.road.RoadObject(1, 11, 24f, 0.2f, 1.85f, 4.6f, 1.5f, ObjClass.CAR, true, 0f, 90, 0),
            org.oceanlive.nova.road.RoadObject(2, 12, 42f, 3.6f, 2.5f, 11f, 3.4f, ObjClass.TRUCK, false, 0f, 90, 0),
            org.oceanlive.nova.road.RoadObject(3, 13, 9f, -3.5f, 1.85f, 4.7f, 1.5f, ObjClass.CAR, false, 0f, 90, 0),
            org.oceanlive.nova.road.RoadObject(4, 14, 63f, -0.3f, 1.8f, 4.4f, null, ObjClass.UNKNOWN, false, null, 60, 0),
        ),
        lanes = org.oceanlive.nova.road.Lanes(LineType.DASHED, LineType.SOLID, 1.8f, 1.8f, 3.6f, 0.0015f, true),
        gap = org.oceanlive.nova.road.AccGap(2, 34f),
        accPrimaryId = 11, accState = AccState.ON,
    )

    fun empty(): RoadScene = RoadScene(Status.NO_OBJECTS,
        lanes = org.oceanlive.nova.road.Lanes(LineType.DASHED, LineType.DASHED, 1.8f, 1.8f, 3.6f, 0f, true),
        accState = AccState.OFF)
}
