package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Battery12VGuard
import org.oceanlive.nova.car.CarHealth
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.car.HealthWatch
import org.oceanlive.nova.car.ServiceBook
import org.oceanlive.nova.cluster.ClusterConfig
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.icc.BackgroundCar
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.SecondButton

/** The picture tests' own round. */
internal var healthPreview: HealthWatch.Round? by mutableStateOf(null)

/** The picture tests' own answer to "Look again". */
internal var lookPreview: HealthText.Look? = null

/** What the page shows, read by the page itself while it is open. */
private class HealthNow(val round: HealthWatch.Round?, val look: HealthText.Look, val v12: String, val odometer: String, val km: Double?, val parked: Boolean, val units: Units, val now: Long)

/** The page's readings; opening it asks the car for a round ([HealthWatch]). */
@Composable
private fun rememberHealth(): HealthNow {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    val round by HealthWatch.engine.last.collectAsState()
    val v12 by Battery12VGuard.state.collectAsState()
    val s by Hub.state.collectAsState()
    val signals by Hub.signals.collectAsState()
    val units = ClusterConfig.settings.collectAsState().value.units
    val km = signals[CarKeys.ODOMETER_KM]?.takeIf { it > 0 }
    val asked by HealthWatch.engine.question.collectAsState()
    // whether there is a way to ask the car: looked at again with every question
    val bridge by produceState<Boolean?>(null, asked) { if (!preview) value = withContext(Dispatchers.IO) { runCatching { BackgroundCar.canAsk() }.getOrDefault(false) } }
    if (!preview) {
        LaunchedEffect(Unit) { HealthWatch.engine.ask() }
        // the reader answers within seconds, with all its tries; without one nobody ever does
        LaunchedEffect(asked) { if (asked == HealthWatch.Asked.LOOKING) { delay(LOOK_MS); HealthWatch.engine.giveUp() } }
        // the Demo car's odometer is made up: no job is counted from it
        val demo = org.oceanlive.nova.Demo.on.collectAsState().value
        LaunchedEffect(km != null, demo) { withContext(Dispatchers.IO) { ServiceBook.load(context.filesDir); if (!demo) ServiceBook.fill(context.filesDir, km) } }
    }
    return HealthNow(healthPreview ?: round, lookPreview ?: HealthText.look(asked, bridge), v12Headline(v12, s.status?.v12mV).removePrefix("12 V battery").trimStart(' ', '·', ':').replaceFirstChar { it.uppercase() },
        HealthText.odometer(km, units), km, Driving.parked(s.vehicle), units, LocalNow.current?.time ?: System.currentTimeMillis())
}

/** So long "Looking" stands at most: three tries, ten seconds apart. */
private const val LOOK_MS = 40_000L

/** Pure: a few words of the page. */
internal object HealthText {
    /** How the page stands with the car: it is being asked, it has answered, it doesn't, or nothing here can ask it. */
    enum class Look { LOOKING, ANSWERED, NO_ANSWER, NO_WAY }

    /** [bridge]: whether there is a way to the car (null: not known yet). */
    fun look(asked: HealthWatch.Asked?, bridge: Boolean?): Look = when {
        bridge == false -> Look.NO_WAY
        asked == HealthWatch.Asked.LOOKING -> Look.LOOKING
        asked == HealthWatch.Asked.NO_ANSWER -> Look.NO_ANSWER
        else -> Look.ANSWERED
    }

    /** The headline: an older round that found nothing doesn't stand there while the car is asked anew, or doesn't answer. */
    fun headline(r: CarHealth.Result?, l: Look): String = when {
        l == Look.ANSWERED || r != null && r.found.size + r.unclear.size > 0 -> CarHealth.headline(r)
        l == Look.LOOKING -> "Looking…"
        else -> "Not read now"
    }

    /** The line under the headline: what was looked at and when, or how it goes. */
    fun line(r: HealthWatch.Round?, l: Look, now: Long): String {
        val known = if (r == null || r.result.read == 0) null else CarHealth.line(r.result) + readAt(r, now)
        return when (l) {
            Look.LOOKING -> if (r != null && r.result.found.size + r.result.unclear.size > 0) "Looking…" else "Lights, brake pads, coolant and the key's battery"
            Look.ANSWERED -> known ?: CarHealth.line(null)
            Look.NO_ANSWER -> "The car didn't answer. Try again in a moment" + (r?.takeIf { known != null }?.let { ". Last read at " + clock(it.at) } ?: "")
            Look.NO_WAY -> "Driftwood can't reach the car's own readings now" + (r?.takeIf { it.result.read > 0 }?.let { ". Last read at " + clock(it.at) } ?: "")
        }
    }
    private fun clock(at: Long) = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(at))

    fun odometer(km: Double?, units: Units): String = km?.let { String.format(java.util.Locale.US, "%,d %s", (units.distance(it) + 1e-3).toInt(), units.distance) } ?: "–"
    /** ". Read just now", or ". Read at 8:39" for a round the car hasn't renewed since the page was opened. */
    fun readAt(r: HealthWatch.Round?, now: Long): String =
        if (r == null || r.result.read == 0) "" else if (now - r.at in 0..2 * 60_000L) ". Read just now" else ". Read at " + clock(r.at)
    /** Settings' line, and the other looks' card: what was found, else what the headline says. */
    fun summary(r: CarHealth.Result?): String = r?.found?.firstOrNull()?.found?.substringBefore(". ")?.let { first -> if (r.found.size > 1) "$first, and ${r.found.size - 1} more" else first } ?: CarHealth.headline(r)
    /** While nobody has compared the car's signals with a car. */
    const val GUESS = "What these signals mean is unconfirmed: the car's own warnings count"
    /** A job that hasn't been set up yet. */
    const val CHOOSE = "Not set up yet"
}

/**
 * Car health: what the car itself noticed that one can't see from the seat, its 12 V battery and odometer, and the service
 * jobs with "Done today". Every look has the same page in its own controls (ui/kit): on Stock two abreast on the page's card.
 */
@Composable
internal fun CarHealthPage(modifier: Modifier = Modifier) = BoxWithConstraints(modifier) {
    val wide = maxWidth >= 800.dp
    val side = if (wide) 30.dp else 6.dp
    val least = maxHeight
    // the other looks give it the whole high screen: there the car itself stands on it, as large as the rest leaves room
    val car = if (Stock.on) 0.dp else (least - 1000.dp).coerceAtMost(900.dp)
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = least).padding(start = side, end = side, top = 14.dp), verticalArrangement = Arrangement.SpaceBetween) { HealthContent(wide, car) }
}

/** The page's parts one under the other, for a column that scrolls. [car]: how high the car from above is drawn; too little: not at all. */
@Composable
private fun HealthContent(wide: Boolean, car: Dp = 0.dp) {
    val h = rememberHealth()
    Findings(h, wide)
    if (car >= 240.dp) Box(Modifier.fillMaxWidth().padding(vertical = 20.dp), contentAlignment = Alignment.Center) { OpenCar(rememberOpen(), car * OpenShapes.WIDE, car) }
    if (wide) Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(30.dp)) {
        HealthFact("12 V battery", h.v12, Modifier.weight(1f)); HealthFact("Odometer", h.odometer, Modifier.weight(1f))
    } else { HealthFact("12 V battery", h.v12, Modifier.padding(top = 14.dp)); HealthFact("Odometer", h.odometer, Modifier.padding(vertical = 14.dp)) }
    if (!h.parked) HealthWords("Set up and ticked off in Park only", Modifier.padding(start = 10.dp, bottom = 14.dp))
    for (row in ServiceBook.Job.entries.chunked(if (wide) 2 else 1)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(30.dp)) {
        for (j in row) Box(Modifier.weight(1f)) { ServiceJob(j, h) }
    }
}

/** The page in the looks without Stock's frame round it: with its own way back to Car. */
@Composable
internal fun CarHealthWhole(onBack: () -> Unit) {
    if (androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current != null) androidx.activity.compose.BackHandler { onBack() }
    Column(Modifier.fillMaxSize().glass().padding(horizontal = 22.dp, vertical = 14.dp)) {
        SecondButton(onClick = onBack) { Text("‹  Back to Car") }
        CarHealthPage(Modifier.weight(1f).fillMaxWidth())
    }
}

/** Car's card for it in those looks. */
@Composable
internal fun CarHealthCard(onOpen: () -> Unit) {
    val round by HealthWatch.engine.last.collectAsState()
    val r = (healthPreview ?: round)?.result
    SideCard("Car health", Modifier.press(onClick = onOpen)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (r != null && r.found.size + r.unclear.size > 0) Dot(NovaColors.Warn, 10.dp)
            Text(HealthText.summary(r), Modifier.weight(1f), color = NovaColors.Ink, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Lead)
            Text("›", color = NovaColors.Cyan, fontSize = 26.sp)
        }
        Text("Lights, brake pads, coolant and the next service", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
    }
}

/** What was found, or that nothing was; and the way to look again. */
@Composable
private fun Findings(h: HealthNow, wide: Boolean) {
    val r = h.round?.result
    val words: @Composable (Modifier) -> Unit = { m ->
        Column(m) {
            HealthHeading(HealthText.headline(r, h.look), large = true)
            for (c in r?.found.orEmpty()) Row(Modifier.padding(start = 10.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Dot(if (Stock.on) Stock.colours.amber else NovaColors.Warn, 12.dp)
                HealthWords(c.found, quiet = false)
            }
            CarHealth.unclear(r)?.let {
                Row(Modifier.padding(start = 10.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Dot(if (Stock.on) Stock.colours.amber else NovaColors.Warn, 12.dp)
                    HealthWords(it, quiet = false)
                }
            }
            HealthWords(HealthText.line(h.round, h.look, h.now), Modifier.padding(start = 10.dp, top = 12.dp))
            if (org.oceanlive.nova.OwnerPreview.tellsGuess(CarHealth.CONFIRMED) && h.look != HealthText.Look.NO_WAY) HealthWords(HealthText.GUESS, Modifier.padding(start = 10.dp, top = 4.dp))
        }
    }
    val where = carDataLink()
    val again: @Composable () -> Unit = {
        if (h.look == HealthText.Look.NO_WAY) Button(onClick = where) { Text("Choose where from") }
        else Button(onClick = { HealthWatch.engine.ask() }, enabled = h.look != HealthText.Look.LOOKING) { Text("Look again") }
    }
    if (wide) Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(30.dp), verticalAlignment = Alignment.CenterVertically) { words(Modifier.weight(1f)); again() }
    else Column(Modifier.padding(bottom = 14.dp)) { words(Modifier); Box(Modifier.padding(top = 10.dp)) { again() } }
}

/** A job: when it is due, "Done today", and how often, in Park only. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ServiceJob(j: ServiceBook.Job, h: HealthNow) {
    val context = LocalContext.current
    val plans by ServiceBook.plans.collectAsState()
    val p = plans[j] ?: ServiceBook.Plan()
    var open by remember { mutableStateOf(healthOpenPreview == j) }
    // the plan as it was before "Done today", for the way back while the page is open
    var before by remember { mutableStateOf<ServiceBook.Plan?>(null) }
    val words = ServiceBook.words(p, h.km, h.now, h.units)
    val due = ServiceBook.left(p, h.km, h.now).due
    // Stock's lit pill has air of its own over and under it, the grey one hasn't
    val level = if (Stock.on) Modifier.padding(vertical = 8.dp) else Modifier
    fun set(next: ServiceBook.Plan) = ServiceBook.set(context.filesDir, j, next)
    Column(Modifier.fillMaxWidth().padding(bottom = 26.dp)) {
        HealthHeading(j.title)
        Row(Modifier.padding(start = 10.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (due) Dot(if (Stock.on) Stock.colours.amber else NovaColors.Warn, 10.dp)
            HealthWords(if (before != null) "Done today. ${words ?: ""}".trim() else words ?: HealthText.CHOOSE, quiet = words == null)
        }
        FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (p.set && !open) {
                val was = before
                if (was != null) SecondButton(onClick = { set(was); before = null }, level, enabled = h.parked) { Text("Undo") }
                // without an odometer the miles would have nothing to count from
                else Button(onClick = { before = p; set(ServiceBook.done(p, h.km, h.now)) }, Modifier.semantics { contentDescription = "${j.title}: done today" },
                    enabled = h.parked && (p.everyKm == null || h.km != null)) { Text("Done today") }
            }
            if (!p.set && !open) Button(onClick = { open = true }, Modifier.semantics { contentDescription = "${j.title}: remind me" }, enabled = h.parked) { Text("Remind me") }
            else SecondButton(onClick = { open = !open; before = null }, level.semantics { contentDescription = "${j.title}: " + if (open) "close" else "how often" }, enabled = h.parked || open) { Text(if (open) "Close" else "How often") }
        }
        if (open) {
            JobStepper("Distance", p.everyKm?.let { ServiceBook.every(it, h.units) } ?: "Off", h.parked, p.everyKm != null) { up ->
                set(ServiceBook.change(p, ServiceBook.stepKm(p.everyKm, up, h.units), p.everyMonths, h.km, h.now))
            }
            JobStepper("Time", p.everyMonths?.let { ServiceBook.months(it) } ?: "Off", h.parked, p.everyMonths != null) { up ->
                set(ServiceBook.change(p, p.everyKm, ServiceBook.stepMonths(p.everyMonths, up), h.km, h.now))
            }
            HealthWords(if (p.done) "Counted from the last time it was done" else "Counted from the day you set it up", Modifier.padding(start = 10.dp, top = 12.dp))
        }
    }
}

/** The picture tests: the job whose steps are open. */
internal var healthOpenPreview: ServiceBook.Job? = null

@Composable
private fun JobStepper(name: String, value: String, can: Boolean, canLess: Boolean, onStep: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 10.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        HealthWords(name, Modifier.weight(1f), quiet = false)
        if (Stock.on) StockStepper(value, less = "$name: less", more = "$name: more", canLess = can && canLess, canMore = can, onStep = onStep)
        else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SecondButton(onClick = { onStep(false) }, Modifier.semantics { contentDescription = "$name: less" }, enabled = can && canLess) { Text("−") }
            HealthWords(value, quiet = false)
            SecondButton(onClick = { onStep(true) }, Modifier.semantics { contentDescription = "$name: more" }, enabled = can) { Text("+") }
        }
    }
}

// ---- the same words in each look's own type ----

@Composable
private fun HealthHeading(text: String, large: Boolean = false) {
    if (Stock.on) StockHeading(text, Modifier.padding(start = 10.dp).semantics { heading() }, page = large)
    else Text(text, Modifier.padding(start = 10.dp).semantics { heading() }, color = NovaColors.Ink, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = if (large) 28.sp else NovaType.Lead)
}

@Composable
private fun HealthWords(text: String, modifier: Modifier = Modifier, quiet: Boolean = true) {
    val c = if (!quiet) NovaColors.Ink else if (Stock.on && Stock.colours !== Stock.Night) Stock.colours.quiet else NovaColors.Muted
    if (Stock.on) StockLine(text, modifier, color = if (quiet) c else Stock.colours.ink) else Text(text, modifier, color = c, fontFamily = Body, fontSize = NovaType.Body)
}

@Composable
private fun HealthFact(name: String, value: String, modifier: Modifier) = Column(modifier) {
    HealthWords(name, Modifier.padding(start = 10.dp))
    HealthHeading(value)
}

/** Settings, "Car health": what the last round found, and the way to the page. */
@Composable
internal fun CarHealthLink() {
    val round by HealthWatch.engine.last.collectAsState()
    val openTab = LocalOpenTab.current
    val here = Tab.CAR in LocalTabs.current
    val r = (healthPreview ?: round)?.result
    // its page belongs to Car: without that one it stands here itself
    if (!here) {
        // the one list leaves the section's heading to its first option (StockList.ONE)
        if (LocalStockCompact.current) StockSetting("Car health", null, null)
        Column(Modifier.padding(top = 12.dp)) { HealthContent(wide = false) }
        return
    }
    if (Stock.on) StockSetting("Car health", HealthText.summary(r) + ". Lights, brake pads, coolant and the next service") { StockButton("Open") { openCarHealth(openTab) } }
    else Column {
        SettingNote("Lights that don't work, worn brake pads, low coolant, a weak key battery, and when the next service job is due. Now: ${HealthText.summary(r).replaceFirstChar { it.lowercase() }}.")
        Button(onClick = { openCarHealth(openTab) }, modifier = Modifier.padding(top = 8.dp)) { Text("Open") }
    }
}

/** To the health page, from anywhere: it is a part of Car. */
internal fun openCarHealth(openTab: (Tab) -> Unit) { org.oceanlive.nova.voice.VoiceNav.open(Tab.CAR, StockMore.HEALTH); openTab(Tab.CAR) }
