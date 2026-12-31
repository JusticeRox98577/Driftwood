package org.oceanlive.nova.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.oceanlive.nova.update.InstallBoard
import org.oceanlive.nova.update.InstallCenter
import org.oceanlive.nova.update.InstallJob
import org.oceanlive.nova.update.InstallKind
import org.oceanlive.nova.update.InstallPhase
import org.oceanlive.nova.update.InstallText

/**
 * Nova's installer on screen (update/InstallCenter.kt): a compact floating card at the top of every tab and of the
 * driving overlay, with the app's name, a real progress bar, size and speed, and the phase in plain words. With
 * several jobs it shows the one that needs the owner first plus "+N more"; a tap opens the list of all of them.
 * Nothing is drawn while there are no jobs. Settings shows the same rows with [InstallJobsPanel].
 *
 * [hide]: jobs this screen already shows itself (Settings shows all, the Store its own rows), so they aren't drawn
 * twice. [rhd]: right-hand drive; the card goes top left, away from the floating buttons on the driver's edge (it is
 * top right for left-hand drive), clear of the dock in landscape. [closeKey]: an open list closes when it changes
 * (the tab); it also closes by itself after a few seconds.
 */
@Composable
fun InstallProgressHost(
    modifier: Modifier = Modifier, board: InstallBoard = InstallCenter, startExpanded: Boolean = false,
    hide: (InstallJob) -> Boolean = { false }, rhd: Boolean = false, closeKey: Any? = null,
) {
    val all by board.jobs.collectAsState()
    val jobs = all.filterNot(hide)
    var expanded by remember { mutableStateOf(startExpanded) }
    LaunchedEffect(jobs.size) { if (jobs.size < 2) expanded = false }
    LaunchedEffect(closeKey) { if (!startExpanded) expanded = false }
    // an open list (and the scrim that eats the next tap) never stays up for long, in the driving overlay too
    LaunchedEffect(expanded) { if (expanded && !startExpanded) { delay(AUTO_CLOSE_MS); expanded = false } }
    // the last jobs stay on the card while it slides away
    var shown by remember { mutableStateOf(jobs) }
    if (jobs.isNotEmpty()) shown = jobs
    BoxWithConstraints(modifier.fillMaxSize()) {
        // an open list closes with a tap anywhere else (nothing behind it is pressed by that tap)
        if (expanded) Box(Modifier.fillMaxSize().overPanel().clickable(remember { MutableInteractionSource() }, indication = null) { expanded = false })
        val landscape = maxWidth > maxHeight
        // the dock is 120 dp on the left in landscape; the content has a 28-32 dp margin
        val side = if (rhd) (if (landscape) 136.dp else 28.dp) else 28.dp
        val width = minOf(CARD_WIDTH, maxWidth - side - 28.dp).coerceAtLeast(240.dp)
        AnimatedVisibility(
            visible = jobs.isNotEmpty(),
            modifier = Modifier.align(if (rhd) Alignment.TopStart else Alignment.TopEnd)
                .padding(top = 74.dp, start = if (rhd) side else 0.dp, end = if (rhd) 0.dp else side),
            enter = fadeIn(tween(260)) + slideInVertically(spring(dampingRatio = .7f, stiffness = Spring.StiffnessMediumLow)) { -it / 2 },
            exit = fadeOut(tween(220)) + slideOutVertically(tween(260)) { -it / 2 },
        ) {
            InstallCard(shown, board, expanded, width, listMax = maxHeight * .55f) { expanded = !expanded }
        }
    }
}

private val CARD_WIDTH = 420.dp
private const val AUTO_CLOSE_MS = 10_000L

/**
 * Whether the list of jobs is on screen ([InstallJobsPanel]). On Stock it stands in one section of one settings name, so
 * the floating card is left out only while it is really there; the other looks' Settings page always has it.
 */
internal class InstallJobsShown {
    var count by mutableIntStateOf(0)
    fun hidesCard(onSettings: Boolean): Boolean = onSettings && (!Stock.on || count > 0)
}

/** One for each Driftwood on screen (the app, the floating window): NovaApp gives it. */
internal val LocalInstallJobsShown = staticCompositionLocalOf { InstallJobsShown() }

/** The jobs as rows with their bars, for Settings (nothing when there are none, or [empty] when given). */
@Composable
fun InstallJobsPanel(modifier: Modifier = Modifier, board: InstallBoard = InstallCenter, empty: String? = null) {
    val jobs by board.jobs.collectAsState()
    val here = LocalInstallJobsShown.current
    DisposableEffect(here) { here.count++; onDispose { here.count-- } }
    Column(modifier.fillMaxWidth().animateContentSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (jobs.isEmpty() && empty != null) Text(empty, fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
        for (job in InstallText.ordered(jobs)) {
            JobRow(job, board, Modifier.fillMaxWidth().glass(rounded(20.dp), CardFill).padding(16.dp))
        }
    }
}

@Composable
private fun InstallCard(
    jobs: List<InstallJob>, board: InstallBoard, expanded: Boolean, width: androidx.compose.ui.unit.Dp,
    listMax: androidx.compose.ui.unit.Dp, onToggle: () -> Unit,
) {
    val first = InstallText.headline(jobs) ?: return
    val more = jobs.size - 1
    val shape = rounded(26.dp)
    Column(
        Modifier.width(width).overPanel().glass(shape, NovaColors.Toast)
            .then(if (more > 0) Modifier.clickable(remember { MutableInteractionSource() }, indication = null, onClick = onToggle) else Modifier)
            .animateContentSize(spring(dampingRatio = .85f, stiffness = Spring.StiffnessMediumLow))
            .padding(18.dp),
    ) {
        if (!expanded) {
            JobRow(first, board)
            if (more > 0) {
                Spacer(Modifier.height(12.dp))
                Text("+$more more", fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body, color = NovaColors.Cyan,
                    modifier = Modifier.background(NovaColors.CyanSoft, PillShape).padding(horizontal = 16.dp, vertical = 10.dp))
            }
        } else {
            Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                Label("Installing · ${jobs.size}", Modifier.weight(1f))
                Box(Modifier.height(48.dp).press(onClick = onToggle).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                    Text("Close", fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Secondary, color = NovaColors.Muted)
                }
            }
            Spacer(Modifier.height(8.dp))
            Column(Modifier.heightIn(max = listMax).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (job in InstallText.ordered(jobs)) {
                    JobRow(job, board, Modifier.fillMaxWidth().glass(rounded(20.dp), CardFill).padding(14.dp))
                }
            }
        }
    }
}

/**
 * One job: icon, name, phase in words, the bar, and the numbers. The ✕ only ever hides the card (the work goes on);
 * stopping a download is the labelled Cancel, and a failure has Retry.
 */
@Composable
private fun JobRow(job: InstallJob, board: InstallBoard, modifier: Modifier = Modifier) {
    val phase = job.phase
    val label = InstallText.phaseLabel(phase, job.kind)
    val tone = when (phase) {
        is InstallPhase.Failed -> NovaColors.Bad
        is InstallPhase.Done -> NovaColors.Good
        is InstallPhase.WaitingForPark, InstallPhase.WaitingForYou -> NovaColors.Warn
        else -> NovaColors.Cyan
    }
    val pct = (phase as? InstallPhase.Downloading)?.let { InstallText.percent(it.bytes, it.total) }
    Column(modifier.semantics { contentDescription = "${job.title}: $label" + (pct?.let { ", $it percent" } ?: "") }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(44.dp).background(tone.copy(alpha = .16f), PillShape), contentAlignment = Alignment.Center) {
                Icon(kindIcon(job.kind), tone, 22.dp)
            }
            Column(Modifier.weight(1f)) {
                Text(job.title, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Lead, color = NovaColors.Ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(label, fontFamily = Body, fontWeight = FontWeight.Medium, fontSize = NovaType.Body, color = tone,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (pct != null) Text(liveNumbers("$pct%"), fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, color = NovaColors.Ink)
            CloseButton(if (phase.finished) "Dismiss" else "Hide") { board.dismiss(job.id) }
        }
        // waiting for Park can last a whole drive: no bar, a smaller card
        if (phase !is InstallPhase.Failed && phase !is InstallPhase.WaitingForPark && phase != InstallPhase.ReadyToInstall) {
            Spacer(Modifier.height(12.dp))
            Bar(InstallText.fraction(phase), tone)
        }
        val numbers = InstallText.progressLine(job)
        val detail = InstallText.detailLine(job)
        // the numbers move with the download; the detail (a version, a reason) stands still and keeps its font
        val line = buildAnnotatedString {
            if (numbers != null) append(liveNumbers(numbers))
            if (detail != null) { if (length > 0) append("  ·  "); append(detail) }
        }
        val action: Pair<String, () -> Unit>? = when {
            phase is InstallPhase.Failed && job.retry != null -> "Retry" to { board.retry(job.id) }
            // held because another app was in front: the owner's tap opens Android's install screen now
            phase == InstallPhase.ReadyToInstall && job.retry != null -> "Install" to { board.retry(job.id) }
            job.cancel != null && !phase.finished -> "Cancel" to { board.cancel(job.id) }
            else -> null
        }
        if (line.isNotEmpty() || action != null) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(line, fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
                if (action != null) {
                    val primary = action.first == "Retry" || action.first == "Install"
                    Box(
                        Modifier.height(48.dp).press(onClick = action.second)
                            .background(if (primary) pillFill(true) else NovaColors.haze(0x1F), PillShape).padding(horizontal = 22.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(action.first, fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body,
                            color = if (primary) pillInk(true) else NovaColors.Ink)
                    }
                }
            }
        }
    }
}

/** Determinate (animated to the new value) when [fraction] is known, indeterminate otherwise. */
@Composable
private fun Bar(fraction: Float?, color: Color) {
    val m = Modifier.fillMaxWidth().height(8.dp).clip(PillShape)
    val track = NovaColors.haze(0x1F)
    if (fraction != null) {
        val shown by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(450), label = "install")
        LinearProgressIndicator(gapSize = 0.dp, drawStopIndicator = {}, progress = { shown }, modifier = m, color = color, trackColor = track, strokeCap = StrokeCap.Round)
    } else {
        LinearProgressIndicator(modifier = m, color = color, trackColor = track, strokeCap = StrokeCap.Round)
    }
}

/** A round 48 dp ✕ (a big enough target for the car's screen). */
@Composable
private fun CloseButton(what: String, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).press(onClick = onClick).semantics { contentDescription = what }, contentAlignment = Alignment.Center) {
        val c = NovaColors.Muted
        Canvas(Modifier.size(14.dp)) {
            val w = 2.dp.toPx()
            drawLine(c, androidx.compose.ui.geometry.Offset(0f, 0f), androidx.compose.ui.geometry.Offset(size.width, size.height), w, StrokeCap.Round)
            drawLine(c, androidx.compose.ui.geometry.Offset(size.width, 0f), androidx.compose.ui.geometry.Offset(0f, size.height), w, StrokeCap.Round)
        }
    }
}

private fun kindIcon(kind: InstallKind) = when (kind) {
    InstallKind.NOVA_APP -> NovaIcon.HOME
    InstallKind.COAST_PLAY -> NovaIcon.SCREEN
    InstallKind.STORE_APP -> NovaIcon.STORE
    InstallKind.FROM_FILE -> NovaIcon.APPS
    InstallKind.FIRMWARE -> NovaIcon.BOLT
    InstallKind.ANDROID_OTA -> NovaIcon.SETTINGS
    InstallKind.OTHER -> NovaIcon.APPS
}

/** Design-time demo only: three jobs on a board of their own (never the real InstallCenter). */
@androidx.compose.ui.tooling.preview.Preview(widthDp = 900, heightDp = 700)
@Composable
private fun InstallProgressPreview() {
    val demo = remember {
        InstallBoard({ System.currentTimeMillis() }, { _, _ -> }).apply {
            start("CoastPlay", InstallKind.COAST_PLAY, id = "coastplay", phase = InstallPhase.Downloading(12_300_000, 20_500_000), cancel = {})
            start("Driftwood", InstallKind.NOVA_APP, id = "nova", detail = "Version 0.1.42").waitingForPark("Driftwood installs when parked")
            start("Spotify", InstallKind.STORE_APP, id = "spotify").fail("No connection", retry = {})
        }
    }
    NovaTheme { Box(Modifier.fillMaxSize().background(NovaColors.Deep)) { InstallProgressHost(board = demo) } }
}
