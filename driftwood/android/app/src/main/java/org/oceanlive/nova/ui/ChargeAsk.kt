package org.oceanlive.nova.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.car.ChargePlace
import org.oceanlive.nova.car.ChargeRates
import org.oceanlive.nova.car.ChargeSession
import org.oceanlive.nova.car.ChargeSource
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.car.TripLog
import org.oceanlive.nova.car.billedKwh
import org.oceanlive.nova.nav.NavPlaces
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.TextButton

/**
 * A charge has begun: a card in the middle of the screen, over whatever is there, says where Driftwood thinks it is and what its kWh will
 * cost, to confirm or to change (the owner, 2027-01-01). It goes by itself after [SHOWN_MS]; the same is on the Charging page while it
 * runs, and with the charge in the history afterwards.
 */
internal object ChargeAsk {
    const val SHOWN_MS = 60_000L
    private const val PREF = "chargeAsk"

    /** The charge of [plug] is to be asked about, [since] (elapsedRealtime). */
    data class Ask(val plug: Long, val since: Long)
    private val dueState = kotlinx.coroutines.flow.MutableStateFlow<Ask?>(null)
    /** null: none is. */
    val due: kotlinx.coroutines.flow.StateFlow<Ask?> get() = dueState

    fun on(c: Context) = prefs(c).getBoolean(PREF, true)
    fun set(c: Context, on: Boolean) = prefs(c).edit().putBoolean(PREF, on).apply()
    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    /** The plug just went in (any thread). A card that is up for the same [plug] stays as it is, with what is typed on it. */
    fun began(c: Context, plug: Long) {
        if (on(c)) plugged(plug, android.os.SystemClock.elapsedRealtime())
    }
    /** Waits while a price is typed for the plug before: that is finished first. */
    private var next: Ask? = null
    @Synchronized internal fun plugged(plug: Long, now: Long) {
        if (dueState.value?.plug == plug) return
        if (dueState.value != null && typing) next = Ask(plug, now) else { next = null; dueState.value = Ask(plug, now) }
    }
    /** The card of [ask] is answered or over; one that waited comes now. Said late, of a card that is gone already, it is nothing. */
    @Synchronized fun done(ask: Ask, now: Long = android.os.SystemClock.elapsedRealtime()) { if (dueState.value != ask) return; typing = false; dueState.value = next?.copy(since = now); next = null }
    /** In Park, and not rolling whatever the gear says. */
    fun stands(v: org.oceanlive.nova.link.Vehicle? = org.oceanlive.nova.Hub.state.value.vehicle) = Driving.parked(v) && !Driving.knownDriving(v)
    /** null: not read. */
    fun charging(): Boolean? = org.oceanlive.nova.icc.BackgroundCar.signals()[org.oceanlive.nova.car.CarKeys.CHARGING]?.let { it >= .5 }

    /** No charge came of [plug]: its card goes, a price typed there would be for nothing. */
    @Synchronized fun gone(plug: Long) { if (next?.plug == plug) next = null; dueState.value?.takeIf { it.plug == plug }?.let { done(it) } }
    /** The charge of a plug as it was last seen, also for a card that the camera took away meanwhile. */
    var seen: Pair<Long, ChargeSession>? = null
    /** Home or not, as the driver said it on the card of that plug. */
    var said: Pair<Long, Boolean>? = null

    /** A price is being typed: that gets its time. */
    @Volatile var typing = false

    /** Pure: whether what began at [since] is over at [now]: the car [stands] no more, hasn't charged for [idleMs] (a charger may pause as it begins), or nobody answered. A price being typed is still for the charge that just ended. */
    fun over(since: Long, now: Long, stands: Boolean, idleMs: Long, typing: Boolean = this.typing): Boolean =
        !stands || !typing && idleMs > IDLE_MS || now - since > if (typing) TYPING_MS else SHOWN_MS
    const val TYPING_MS = 5 * 60_000L
    const val IDLE_MS = 10_000L
}

/** Pure: "At home", "Public AC charging"; as far as it is known. */
internal fun chargeTitle(source: ChargeSource?, home: Boolean?): String? = when {
    source == ChargeSource.Fast -> "DC fast charging"
    home == true -> "Charging at home"
    home == false -> "Public AC charging"
    else -> null
}

/** What a kWh of [c] costs: as the driver said, else by where and how it charges. */
internal fun ChargeRates.now(c: ChargeSession): Double? = c.detail.rate ?: rate(source(c), c.start, maxOf(c.end, c.start + 60_000))

/** In Driftwood's own screens, where the buttons service isn't there to show it over everything (icc/ChargeCard.kt). */
@Composable
internal fun ChargeAskHost() {
    val due by ChargeAsk.due.collectAsState()
    val parked = ChargeAsk.stands(org.oceanlive.nova.Hub.state.collectAsState().value.vehicle)
    val wheel by WheelBack.busyState.collectAsState()
    val column by org.oceanlive.nova.icc.SteeringAdjustRunner.session.collectAsState()
    val camera by org.oceanlive.nova.icc.LiveCamera.open.collectAsState()
    LaunchedEffect(due, parked) {
        // (also while the buttons service shows it: that can stop)
        val of = due ?: return@LaunchedEffect
        var idle: Long? = null
        while (true) {
            val now = android.os.SystemClock.elapsedRealtime()
            idle = if (ChargeAsk.charging() == false) idle ?: now else null
            if (ChargeAsk.over(of.since, now, parked, idle?.let { now - it } ?: 0)) break
            delay(1_000)
        }
        ChargeAsk.done(of)
    }
    val ask = due
    if (ask == null || !parked || camera || wheel || column.active || org.oceanlive.nova.icc.BackButtonService.overlayService() != null) return
    Box(Modifier.fillMaxSize().overPanel()) { key(ask) { ChargeAskModal(ask.plug) { ChargeAsk.done(ask) } } }
}

@Composable
internal fun ChargeAskModal(plug: Long, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val live by TripLog.live.collectAsState()
    // (the recorder has the charge a few seconds after the plug; everything said is for the charge of this plug, also if it ends meanwhile)
    val running = live?.takeIf { plug in it.plugs }?.session
    SideEffect { if (running != null) ChargeAsk.seen = plug to running }
    val charges by TripLog.charges.collectAsState()
    // (finished, it is in the history with all that was said of it)
    val finished = if (running == null) TripLog.finishedOf(plug, charges) else null
    val c = running ?: finished ?: ChargeAsk.seen?.takeIf { it.first == plug }?.second
    var typing by remember { mutableStateOf(false) }
    SideEffect { ChargeAsk.typing = typing }
    var said by remember { mutableStateOf(ChargeAsk.said?.takeIf { it.first == plug }?.second) }
    var words by remember { mutableStateOf<String?>(null) }
    val found by produceState<Boolean?>(null) { value = withContext(Dispatchers.IO) { ChargePlace.look(context, TripLog.trips.value.firstOrNull()?.end) } }
    val hasHome by produceState(true) { value = withContext(Dispatchers.IO) { ChargePlace.home(context) != null } }
    val fallback by TripLog.pricePerKwh.collectAsState()
    val rates = remember { ChargeRates.read(context) }
    val input = c?.detail?.input ?: org.oceanlive.nova.icc.BackgroundCar.chargeState(org.oceanlive.nova.icc.BackgroundCar::raw).let { org.oceanlive.nova.car.ChargeInput.reported(it.status, null) }
    val home = said ?: c?.detail?.home ?: found
    val source = rates.source(c?.peakKw ?: 0.0, input, home) ?: home?.let { if (it) ChargeSource.Home else ChargeSource.Public }
    val now = remember(c?.start) { System.currentTimeMillis() }
    // finished, it costs what the history says
    val rate = if (finished != null) finished.detail.rate ?: finished.cost?.takeIf { finished.billedKwh > 0 }?.div(finished.billedKwh) else c?.detail?.rate ?: rates.rate(source, c?.start ?: now, maxOf(c?.end ?: now, (c?.start ?: now) + 60_000)) ?: fallback
    if (typing) {
        EnergyKeypad(Lang.t("Price of this charge") + " · ${energyMoney.code}/kWh", rate, { TripLog.sayOfPlug(plug, rate = it); close() }) { typing = false }
        return
    }
    ChargeAskCard(source, home, rate, hasHome, words,
        at = { at ->
            said = at; ChargeAsk.said = plug to at
            TripLog.sayOfPlug(plug, home = at)
            if (at && !hasHome) scope.launch { words = withContext(Dispatchers.IO) { NavPlaces.saveHere(context, NavPlaces.HOME) }.words }
        }, type = { typing = true }, close = close) { if (home != null) TripLog.sayOfPlug(plug, home = home); close() }
}

/** [hasHome]: the map knows Home; if not, "This is home" saves it there too. [words]: what came of that. */
@Composable
internal fun ChargeAskCard(source: ChargeSource?, home: Boolean?, rate: Double?, hasHome: Boolean, words: String? = null,
                           at: (Boolean) -> Unit, type: () -> Unit, close: () -> Unit, confirm: () -> Unit) {
    val stock = Stock.on
    val ink = if (stock) Stock.colours.ink else NovaColors.Ink
    val quiet = if (stock) Stock.colours.quiet else NovaColors.Muted
    val shape = RoundedCornerShape(40.dp)
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .6f)).clickable(interactionSource = null, indication = null, onClick = close), contentAlignment = Alignment.Center) {
        Column(Modifier.fillMaxWidth(.82f).widthIn(max = 860.dp).background(if (stock) Stock.colours.control else NovaColors.Panel.copy(alpha = 1f), shape)
            .clickable(interactionSource = null, indication = null) { }.padding(44.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Icon(NovaIcon.BOLT, if (stock) Stock.colours.on else NovaColors.Cyan, 76.dp)
            Text("Charging started", color = ink, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 42.sp)
            chargeTitle(source, home)?.let { Text(it, color = quiet, fontFamily = Body, fontSize = 28.sp) }
            Text(if (rate == null) "No price set" else energyMoney.rate(rate), color = ink, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 54.sp)
            words?.let { Text(it, color = quiet, fontFamily = Body, fontSize = 22.sp) }
            Button(onClick = if (rate == null) type else confirm, modifier = Modifier.fillMaxWidth().heightIn(min = 104.dp)) { Text(if (rate == null) "Enter price" else "Confirm", fontSize = 32.sp) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (source != ChargeSource.Fast) TextButton(onClick = { at(home != true) }, modifier = Modifier.weight(1f).heightIn(min = 84.dp)) { Text(if (home == true) "Not at home" else if (hasHome) "I'm at home" else "This is home", fontSize = 24.sp) }
                TextButton(onClick = if (rate == null) close else type, modifier = Modifier.weight(1f).heightIn(min = 84.dp)) { Text(if (rate == null) "Not now" else "Change price", fontSize = 24.sp) }
            }
        }
    }
}

/** The same on the Charging page while it runs: [source] and its price, each to be changed. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChargeNowPrice(c: ChargeSession, source: ChargeSource?, rate: Double?) {
    var typing by remember(c.start) { mutableStateOf(false) }
    FlowRow(Modifier.fillMaxWidth()) {
        EnergyLink(Lang.t(source?.label ?: "Charging") + "  ·  " + if (rate == null) Lang.t("No price set") else energyMoney.rate(rate), energyInk) { typing = true }
        if (source != ChargeSource.Fast) EnergyLink(if (c.detail.home == true) "Not at home" else "I'm at home", energyInk) { TripLog.sayOfCharge(c.start, home = c.detail.home != true) }
    }
    if (typing) EnergyNumberDialog(Lang.t("Price of this charge") + " · ${energyMoney.code}/kWh", { TripLog.sayOfCharge(c.start, rate = it) }, rate) { typing = false }
}

/**
 * The home the prices go by: the map's own, so that there is only one. Its address stands here once it is set, with a tick. Where none is saved, the
 * car's place now or an address looked up.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChargeHomeRow(changed: (Boolean) -> Unit) {
    val context = LocalContext.current
    val preview = androidx.compose.ui.platform.LocalInspectionMode.current
    val scope = rememberCoroutineScope()
    val toast = LocalToast.current
    var rev by remember { mutableIntStateOf(0) }
    val home by produceState(homeForPreview.takeIf { preview }, rev) { if (!preview) value = withContext(Dispatchers.IO) { ChargePlace.home(context) }.also { changed(it != null) } }
    var asking by remember { mutableStateOf(false) }
    home?.let { h ->
        Row(Modifier.fillMaxWidth().padding(top = 10.dp).background(energyInk.copy(alpha = .09f), RoundedCornerShape(20.dp)).padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(NovaIcon.HOME, energyInk, 34.dp)
            Column(Modifier.weight(1f)) {
                Text("Your home", color = energyQuiet, fontSize = 19.sp)
                androidx.compose.material3.Text(h.label.ifBlank { Lang.t("Saved on the map") }, color = energyInk, fontSize = 24.sp, fontFamily = Body, fontWeight = FontWeight.SemiBold)
            }
            Icon(NovaIcon.CHECK, energyAccent, 30.dp)
        }
    }
    if (home == null) Text("Your home", color = energyInk, fontSize = 23.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
    TripLine(if (home != null) "AC charging here is priced as Home AC, elsewhere as Public AC" else "Save it, and Driftwood tells home and public charging apart. The map uses the same one.")
    FlowRow(Modifier.fillMaxWidth()) {
        EnergyLink("The car is at home now", energyInk) { scope.launch {
            val done = withContext(Dispatchers.IO) { NavPlaces.saveHere(context, NavPlaces.HOME) }
            toast(done.words); rev++
            // the address to it, asked for on this press alone
            if (done is NavPlaces.Saved.Done && withContext(Dispatchers.IO) { NavPlaces.nameHome(context) }) rev++
        } }
        EnergyLink(if (home != null) "Change address" else "Enter address", energyInk) { asking = true }
    }
    if (asking) HomeAddressDialog({ asking = false }) { rev++ }
}
/** The picture tests' home. */
internal var homeForPreview: org.oceanlive.nova.nav.NavPlace? = null

/** An address is looked up on a press only, and the driver picks the right one. In Park, as every text field. */
@Composable
private fun HomeAddressDialog(close: () -> Unit, saved: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val toast = LocalToast.current
    var typed by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var words by remember { mutableStateOf<String?>(null) }
    var found by remember { mutableStateOf(emptyList<org.oceanlive.nova.nav.NavPlace>()) }
    fun look() {
        if (typed.isBlank() || busy) return
        busy = true; words = null
        scope.launch {
            val here = org.oceanlive.nova.nav.LiveMap.location.value
            try {
                found = org.oceanlive.nova.nav.NavApi.search(context, typed, here?.latitude, here?.longitude).places
                if (found.isEmpty()) words = "Nothing found"
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { words = e.message ?: "Nothing found" }
            busy = false
        }
    }
    NovaAlertDialog(onDismissRequest = close, title = { Text("Home address") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.material3.OutlinedTextField(typed, { typed = it.take(120) }, Modifier.fillMaxWidth(), singleLine = true)
            if (busy) Text("Searching…", color = NovaColors.Muted) else words?.let { Text(it, color = NovaColors.Muted) }
            for (p in found) Column(Modifier.fillMaxWidth().clickable {
                scope.launch { toast(withContext(Dispatchers.IO) { NavPlaces.saveAs(context, NavPlaces.HOME, p) }.words); saved(); close() }
            }.padding(vertical = 8.dp)) {
                androidx.compose.material3.Text(p.name, color = NovaColors.Ink, fontFamily = Body, fontSize = NovaType.Body)
                if (p.label.isNotBlank()) androidx.compose.material3.Text(p.label, color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
            }
        }
    }, confirmButton = { Button(onClick = ::look, enabled = !busy && typed.isNotBlank()) { Text("Search") } }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}
