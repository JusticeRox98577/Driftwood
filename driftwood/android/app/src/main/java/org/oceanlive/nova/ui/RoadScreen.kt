package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.road.AccState
import org.oceanlive.nova.road.LineType
import org.oceanlive.nova.road.ObjClass
import org.oceanlive.nova.road.RawSample
import org.oceanlive.nova.road.RoadData
import org.oceanlive.nova.road.RoadDecode
import org.oceanlive.nova.road.RoadProps
import org.oceanlive.nova.road.RoadScene
import org.oceanlive.nova.road.RoadSmoother
import org.oceanlive.nova.road.RoadTrack
import org.oceanlive.nova.road.Status
import org.oceanlive.nova.ui.kit.SecondButton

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

/**
 * "Left and right are swapped" (Settings, Road view; off by default), for a car that signs its objects' sides the other
 * way round ([RoadDecode.LAT_POSITIVE_LEFT]). It goes for every Road view at once, as they all draw the same scene.
 */
object RoadSidesPref {
    private const val KEY = "roadSidesSwapped"
    private var flow: kotlinx.coroutines.flow.MutableStateFlow<Boolean>? = null
    fun flow(context: android.content.Context): kotlinx.coroutines.flow.StateFlow<Boolean> = flow
        ?: kotlinx.coroutines.flow.MutableStateFlow(context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE)
            .getBoolean(KEY, false)).also { flow = it }
    /** Hands the setting to the reading side; before a Road view starts to read. */
    fun apply(context: android.content.Context) { RoadData.swapped = flow(context).value }
    fun set(context: android.content.Context, on: Boolean) {
        context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        (flow(context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>).value = on
        RoadData.swapped = on
        org.oceanlive.nova.icc.DriveLog.add("Road view: \"Left and right are swapped\" ${if (on) "on" else "off"}")
    }
}

/** Pure words for the Road view (unit-tested). */
object RoadText {
    const val TITLE = "Road view"
    const val SUBTITLE = "What driver assist sees. For information only."

    /**
     * "Beta, unconfirmed": on the page, the card and the mini radar while nobody has compared the drawing with the road; null:
     * that is done, or this is the car it is being compared in.
     */
    val GUESS: String? = if (org.oceanlive.nova.OwnerPreview.tellsGuess(RoadDecode.CONFIRMED)) "Beta, unconfirmed" else null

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
    val context = LocalContext.current
    // no polling in a safe start after repeated crashes (CrashGuard.kt) until the owner resumes
    val paused by org.oceanlive.nova.SafeStart.pausedFlow.collectAsState()
    DisposableEffect(lifecycle, paused) {
        if (paused) return@DisposableEffect onDispose {}
        var handle: AutoCloseable? = null
        val watch = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> if (handle == null) { RoadSidesPref.apply(context); handle = RoadData.subscribe() }
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> { handle?.close(); handle = null }
                else -> {}
            }
        }
        lifecycle.addObserver(watch)
        onDispose { lifecycle.removeObserver(watch); handle?.close(); handle = null }
    }
    // where the others are goes straight to the drawing (RoadMotion): the page is composed again only for the rest
    val s by remember { RoadData.scene.map { it.forPage() }.distinctUntilChanged() }.collectAsState(RoadData.scene.value.forPage())
    return s
}

/**
 * The Road page (ui/RadarScreen.kt draws it): title (long-press: the raw values), the road, and a calm status line when
 * there's nothing to draw. [preview]: a fixed scene, for the screenshots.
 */
@Composable
fun RoadScreen(preview: RadarPreview.Scene? = null) {
    val scene = rememberRoadScene(preview?.scene)
    val live = preview == null && !LocalInspectionMode.current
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
    RoadPage(scene, status, smoother, preview = preview != null, previewShown = preview?.shown, previewHealth = preview?.health,
        onTitleLongPress = { if (debug) { debug = false; RoadData.io { rec?.stop() } } else if (stopped) debug = true }) {
        if (debug && stopped) RoadDebugPanel(if (live) null else scene, Modifier.fillMaxSize(), recordAllowed = parked,
            smoother = smoother) { debug = false; RoadData.io { rec?.stop() } }
        else if (debug) Box(Modifier.fillMaxSize()) {
            Text(liveNumbers(RoadText.recordingLine(recRows)), fontFamily = Body, fontSize = NovaType.Caption, color = NovaColors.Muted,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp))
        }
    }
}

/** For the screenshot tests: the scene Home's Road card draws (null, always in the app: the car's own). */
internal val LocalRoadPreview = androidx.compose.runtime.staticCompositionLocalOf<RoadScene?> { null }

/** The card on Home (off by default): the road within 60 m; a tap opens the Road page. */
@Composable
fun RoadCard(modifier: Modifier = Modifier, previewScene: RoadScene? = LocalRoadPreview.current) {
    val scene = rememberRoadScene(previewScene)
    val smoother = remember { RoadSmoother() }
    val status = rememberShownStatus(scene, smoother, previewScene == null && !LocalInspectionMode.current)
    RoadCardFace(scene, status, smoother, preview = previewScene != null, modifier = modifier)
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
            SecondButton(onClick = onClose) { Text("Close") }
        }
        Text("Reads ${"%.1f".format(java.util.Locale.ROOT, scene.readsPerSec)}/s · status ${scene.status.name.lowercase()}" +
            " · ${scene.objects.size} drawn", fontFamily = mono, fontSize = NovaType.Caption, color = NovaColors.Muted)
        if (rec != null) Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val on = rec.recording.also { tick.hashCode() }
            SecondButton(enabled = on || recordAllowed, onClick = {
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
