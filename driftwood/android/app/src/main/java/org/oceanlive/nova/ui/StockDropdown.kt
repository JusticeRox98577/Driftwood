package org.oceanlive.nova.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.CarWifi
import org.oceanlive.nova.icc.Wifi
import org.oceanlive.nova.media.BtDevices

/** What opens under a sign of the Stock look's status bar. */
internal enum class StockDrop { CONNECTION, BLUETOOTH }

/** The bar's signs and what hangs under them: one at a time. */
internal class StockBar {
    private var shown: StockDrop? by mutableStateOf(null)
    var open: StockDrop?
        get() = shown
        set(d) { shown = d; ask = null }
    /** A question about the switch of the open card, in place of what stands there. */
    var ask: StockAsk? by mutableStateOf(null)
    /** What the bar's own signs show right now. */
    var radios: StockRadios? by mutableStateOf(null)
    fun toggle(d: StockDrop) { open = if (open == d) null else d }
}

/** Asked before something in use is cut: [words], and whether its button turns the radio [on] or off ([hotspot]: that one, not the Wi-Fi). */
internal data class StockAsk(val words: String, val on: Boolean, val hotspot: Boolean = false) {
    companion object {
        /** Pure: null: nothing to ask. [connected]: the phones on calls or music; [session]: a phone runs in CoastPlay. */
        fun bluetoothOff(connected: List<String>, session: Boolean): StockAsk? =
            if (connected.isNotEmpty()) StockAsk("This disconnects ${connected.joinToString(", ")}.", false) else wifiOff(session)
        fun wifiOff(session: Boolean): StockAsk? = if (session) StockAsk("CoastPlay is in use and may stop.", false) else null
        fun wifiOn(hotspot: Boolean): StockAsk? = if (hotspot) StockAsk("This stops the car's hotspot.", true) else null
        /** Turning the hotspot on ends the Wi-Fi, which CoastPlay may be using too. */
        fun hotspot(on: Boolean, session: Boolean): StockAsk? = wifiOff(session)?.copy(on = on, hotspot = true)
    }
}

/** The way to the internet as Android has it now: what it is [over], whether anything comes [through], and the Wi-Fi's own [link] (null: on none). */
internal data class StockInternet(val link: Wifi.Link? = null, val over: Over? = null, val through: Boolean = false) {
    enum class Over { WIFI, MOBILE, OTHER }

    /** Pure: in words. */
    val words: String get() = when {
        over == null -> "Not connected"
        !through -> "No internet"
        over == Over.WIFI -> "Connected over Wi-Fi"
        over == Over.MOBILE -> "Connected over the mobile network"
        else -> org.oceanlive.nova.icc.WayOnline.THROUGH_CAR
    }

    companion object {
        /** Pure: a signal of [level] 1 to 4 in a word; null: none. */
        fun strength(level: Int?): String? = when { level == null || level <= 0 -> null; level >= 3 -> "Strong"; level == 2 -> "Good"; else -> "Weak" }

        /** Pure: what is worth knowing about the Wi-Fi: "5GHz · Strong · 433Mbps", of what Android tells. [word]: into the reader's language. */
        fun details(link: Wifi.Link, level: Int?, word: (String) -> String = { it }): String =
            listOfNotNull(Wifi.band(link.mhz), strength(level)?.let(word), link.mbps?.let { "${it}Mbps" }).joinToString(" · ")
    }
}
/** Tests and previews: a bar with something open under it, and the way to the internet as it should look. */
internal val LocalStockBar = staticCompositionLocalOf<StockBar?> { null }
internal val LocalStockInternet = staticCompositionLocalOf<StockInternet?> { null }
/** Tests and previews: how both switches stand. */
internal val LocalStockFlip = staticCompositionLocalOf<StockFlip?> { null }
/** The same for the hotspot's. */
internal val LocalHotspotFlip = staticCompositionLocalOf<StockFlip?> { null }

/** A radio's switch: the real state ([on]; null: not read yet, or no such radio), what was asked for and isn't there yet ([want]), and whether that was [refused]. */
internal data class StockFlip(val on: Boolean?, val want: Boolean? = null, val refused: Boolean = false) {
    fun asked(turn: Boolean) = StockFlip(on, turn)
    /** The state was [read]; [last]: there is no more waiting for what was asked. */
    fun read(read: Boolean?, last: Boolean = false): StockFlip = when {
        want == null -> copy(on = read, refused = refused && read == on)
        read == want -> StockFlip(read)
        last -> StockFlip(read, refused = true)
        else -> copy(on = read)
    }
}

/** A switch of the car's: [state], and [turn] for a finger's wish. Nothing else ever turns it. */
internal class Flip(val state: StockFlip, val turn: (Boolean) -> Unit)

/** The hotspot's switch, for every place that has one; its state is null where there is none to switch. */
@Composable
internal fun rememberHotspot(): Flip {
    val context = LocalContext.current
    return rememberFlip(null, { QuickControls.hotspot(context) }, LocalHotspotFlip.current) { Wifi.setHotspot(it) }
}
internal const val HOTSPOT_REFUSED = "Hotspot didn't switch. Try the car's own settings."

/** [read] and [set] ask Android's services, off the main thread; [set] false: refused at once. */
@Composable
private fun rememberFlip(first: Boolean?, read: () -> Boolean?, given: StockFlip? = LocalStockFlip.current, set: (Boolean) -> Boolean): Flip {
    given?.let { return Flip(it) {} }
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(StockFlip(first)) }
    WhileShown { while (true) { val now = withContext(Dispatchers.IO) { read() }; state = state.read(now); delay(if (state.want != null) 500 else 2_000) } }
    return Flip(state) { turn ->
        if (state.want == null) {
            state = state.asked(turn)
            scope.launch {
                val taken = withContext(Dispatchers.IO) { set(turn) }
                var left = if (taken) 24 else 0
                while (state.want != null && left-- > 0) delay(500)
                val now = withContext(Dispatchers.IO) { read() }
                if (state.want != null) state = state.read(now, last = true)
            }
        }
    }
}

/** Blocks: it asks Android's services. */
private fun readInternet(c: Context): StockInternet {
    val caps = runCatching { (c.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).run { getNetworkCapabilities(activeNetwork) } }.getOrNull()
    val over = when {
        caps == null -> null
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> StockInternet.Over.WIFI
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> StockInternet.Over.MOBILE
        else -> StockInternet.Over.OTHER
    }
    return StockInternet(Wifi.link(c), over, caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
}

/**
 * The card under the status bar, on the signs' side of [modifier]'s place, as the car's own notes there look. Part of the
 * screen itself, no window: the floating Driftwood has no activity to open one on (ui/SafeDialogs.kt). The frame closes it
 * with a tap beside it.
 */
@Composable
internal fun StockDropdown(bar: StockBar, small: Boolean, rhd: Boolean, modifier: Modifier = Modifier) {
    val open = bar.open ?: return
    if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler { bar.open = null }
    val c = Stock.colours
    val edge = if (small) 12.dp else 19.dp
    Box(modifier.padding(start = edge, end = edge, bottom = edge), contentAlignment = if (rhd) Alignment.TopStart else Alignment.TopEnd) {
        Column(Modifier.widthIn(max = 700.dp).fillMaxWidth().overPanel(page = true).semantics { paneTitle = if (open == StockDrop.BLUETOOTH) "Bluetooth" else "Wi-Fi" }
            .background(if (!c.day) c.control else c.body, RoundedCornerShape(if (small) 14.dp else 20.dp))
            .pointerInput(Unit) {}                                   // a tap on it isn't one beside it
            .verticalScroll(rememberScrollState()).padding(if (small) 16.dp else 26.dp), verticalArrangement = Arrangement.spacedBy(if (small) 10.dp else 18.dp)) {
            when (open) {
                StockDrop.BLUETOOTH -> Phones(bar)
                StockDrop.CONNECTION -> Connection(bar)
            }
        }
    }
}

/** The card's name and its [line] under it, with its switch at the right. */
@Composable
private fun DropTitle(title: String, line: String, flip: Flip? = null, onFlip: (Boolean) -> Unit = {}) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
    val s = flip?.state
    Column(Modifier.weight(1f)) {
        StockHeading(title, Modifier.semantics { heading() })
        Text(when { s?.want == true -> "Switching on…"; s?.want == false -> "Switching off…"; else -> line }, Modifier.padding(top = 4.dp),
            color = NovaColors.Muted, fontFamily = Body, fontSize = StockType.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (s != null && (s.on != null || s.want != null)) StockSwitch(s.want ?: (s.on == true), onFlip, Modifier.semantics { contentDescription = title }, enabled = s.want == null)
}

/** [ask] in the card: Cancel at the left, going on at the right. */
@Composable
private fun Question(bar: StockBar, ask: StockAsk, turn: (Boolean) -> Unit) {
    StockLine(ask.words)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        StockButton("Cancel", filled = false) { bar.ask = null }
        StockButton(if (ask.on) "Turn on" else "Turn off") { bar.ask = null; turn(ask.on) }
    }
}

/** Whether a phone runs in CoastPlay, as it says itself (ui/HomeMapAuto.kt); it is asked when the card opens. */
@Composable
internal fun coastPlayRuns(): State<CoastPlaySession.Said?> {
    if (!LocalInspectionMode.current) FollowCoastPlaySession()
    return CoastPlaySession.said.collectAsState()
}

@Composable
private fun Phones(bar: StockBar) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { BtDevices.start(context) }
    val paired by BtDevices.paired.collectAsState()
    val status by BtDevices.status.collectAsState()
    val known = rememberKnownPhones(paired)
    val session by coastPlayRuns()
    val flip = rememberFlip(remember { bar.radios?.let { r -> if (r.bluetooth != null) true else if (r.bluetoothOff) false else null } }, QuickControls::bluetoothOn, set = QuickControls::setBluetooth)
    val off = flip.state.on == false
    DropTitle("Bluetooth", if (off) "Bluetooth is off" else BtWords.summary(paired), flip) { turn ->
        val ask = if (turn) null else StockAsk.bluetoothOff(paired.filter { it.audio || it.calls }.map { it.name }, session?.session != null)
        if (ask != null) bar.ask = ask else { bar.ask = null; flip.turn(turn) }
    }
    if (flip.state.refused) StockLine("Bluetooth didn't switch. Try the car's own settings.", color = NovaColors.Warn, small = true)
    bar.ask?.let { Question(bar, it, flip.turn); return }
    if (off || flip.state.want != null) return
    for (d in paired) Row(Modifier.heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        val about = known[d.address]
        val here = d.audio || d.calls
        BtIcon(d, about, if (here) NovaColors.Good else Stock.colours.ink, 34.dp)
        Column(Modifier.weight(1f)) {
            // its own words: never translated
            androidx.compose.material3.Text(d.name, fontFamily = Body, fontSize = StockType.Body, color = Stock.colours.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            androidx.compose.material3.Text(BtWords.line(about?.label, Lang.t(BtWords.state(d))), fontFamily = Body, fontSize = StockType.Small, lineHeight = StockType.Body, color = NovaColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        BtUses(d, 26.dp)
        AsWideAs({ StockButton("Disconnect", slim = true) {} }) {
            StockButton(if (here) "Disconnect" else "Connect", filled = !here, slim = true) { if (here) BtDevices.disconnect(d.address) else BtDevices.connect(d.address) }
        }
    }
    if (status.isNotEmpty()) StockLine(status, color = NovaColors.Muted, small = true)
    StockButton("Pair a new phone") { BtDevices.openPairing(context) }
}

@Composable
private fun Connection(bar: StockBar) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val openTab = LocalOpenTab.current
    val given = LocalStockInternet.current
    var net by remember { mutableStateOf(given) }
    if (given == null) WhileShown { while (true) { net = withContext(Dispatchers.IO) { readInternet(context) }; delay(2_000) } }
    val radios = bar.radios ?: LocalStockRadios.current
    val session by coastPlayRuns()
    val flip = rememberFlip(remember { radios?.let { r -> if (r.wifi != null) true else if (r.wifiOff) false else null } }, { QuickControls.wifiOn(context) }) { QuickControls.setWifi(context, it); true }
    val off = flip.state.on == false
    val hotspot = rememberHotspot()
    DropTitle("Wi-Fi", if (off) "Off" else net?.words ?: "Checking…", flip) { turn ->
        scope.launch {
            val ask = if (turn) StockAsk.wifiOn(withContext(Dispatchers.IO) { Wifi.hotspotOn(context) }) else StockAsk.wifiOff(session?.session != null)
            bar.ask = ask
            if (ask == null) flip.turn(turn)
        }
    }
    if (flip.state.refused) StockLine("Wi-Fi didn't switch. Try the car's own settings.", color = NovaColors.Warn, small = true)
    val on = !off && flip.state.want == null
    net?.link?.takeIf { on && bar.ask == null }?.let { link ->
        val level = radios?.wifi?.takeIf { it > 0 }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            StockStatus.wifi(level)?.let { StockPicture(it, 50.dp, 40.dp) }
            Column(Modifier.weight(1f)) {
                // the network's own name: never translated
                androidx.compose.material3.Text(link.ssid ?: "Wi-Fi", fontFamily = Body, fontSize = StockType.Body, color = Stock.colours.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val more = StockInternet.details(link, level, Lang::t)
                if (more.isNotEmpty()) androidx.compose.material3.Text(more, fontFamily = Body, fontSize = StockType.Small, lineHeight = StockType.Body, color = NovaColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    if (hotspot.state.on != null) DropTitle("Hotspot", if (hotspot.state.on) "On" else "Off", hotspot) { turn ->
        val ask = StockAsk.hotspot(turn, session?.session != null)
        bar.ask = ask
        if (ask == null) hotspot.turn(turn)
    }
    if (hotspot.state.refused) StockLine(HOTSPOT_REFUSED, color = NovaColors.Warn, small = true)
    bar.ask?.let { Question(bar, it, if (it.hotspot) hotspot.turn else flip.turn); return }
    if (radios?.carWifi != null) Reading("The car's own Wi-Fi", "Connected")
    radios?.bars?.let { Reading("Mobile signal", if (it <= 0) "No signal" else "$it of 4", under = radios.network) }
    // Wi-Fi's settings are there on the Ocean's own head unit only
    if (!on || LocalPlatform.current != org.oceanlive.nova.Platform.ICC || LocalHardware.current || Tab.SETTINGS !in LocalTabs.current) return
    fun settings(section: String) { bar.open = null; SettingsFocus.request(section); openTab(Tab.SETTINGS) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        StockButton("Wi-Fi settings") { settings("Wi-Fi") }
        if (CarWifi.offered) StockButton("Car's internet", filled = false) { settings("Car's internet") }
    }
}

/** A reading: its name, its [value] at the right, and what is [under] that. */
@Composable
private fun Reading(name: String, value: String, under: String? = null) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
    StockLine(name)
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
        StockLine(value)
        if (under != null) StockLine(under, color = NovaColors.Muted, small = true)
    }
}
