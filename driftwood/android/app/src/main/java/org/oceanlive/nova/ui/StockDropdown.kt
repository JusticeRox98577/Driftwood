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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.CarWifi
import org.oceanlive.nova.icc.Wifi
import org.oceanlive.nova.media.BtDevices

/** What opens under a sign of the Stock look's status bar. */
internal enum class StockDrop { CONNECTION, BLUETOOTH }

/** The bar's signs and what hangs under them: one at a time. */
internal class StockBar {
    var open: StockDrop? by mutableStateOf(null)
    /** What the bar's own signs show right now. */
    var radios: StockRadios? by mutableStateOf(null)
    fun toggle(d: StockDrop) { open = if (open == d) null else d }
}

/** The way to the internet as Android has it now: the [network]'s name (null: hidden from us, or none), what it is [over], and whether anything comes [through]. */
internal data class StockInternet(val network: String? = null, val over: Over? = null, val through: Boolean = false) {
    enum class Over { WIFI, MOBILE, OTHER }

    /** Pure: in words. */
    val words: String get() = when {
        over == null -> "Not connected"
        !through -> "Connected, but no internet"
        over == Over.WIFI -> "Connected over Wi-Fi"
        over == Over.MOBILE -> "Connected over the mobile network"
        else -> "Connected"
    }

    companion object {
        /** Pure: the Wi-Fi's own line: [level] as in [StockRadios.wifi]. */
        fun wifi(level: Int?, network: String?): String = when {
            level == null -> "Off"
            level <= 0 -> "On, not connected"
            else -> network ?: "Connected"
        }
    }
}
/** Tests and previews: a bar with something open under it, and the way to the internet as it should look. */
internal val LocalStockBar = staticCompositionLocalOf<StockBar?> { null }
internal val LocalStockInternet = staticCompositionLocalOf<StockInternet?> { null }

/** Blocks: it asks Android's services. */
private fun readInternet(c: Context): StockInternet {
    val caps = runCatching { (c.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).run { getNetworkCapabilities(activeNetwork) } }.getOrNull()
    val over = when {
        caps == null -> null
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> StockInternet.Over.WIFI
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> StockInternet.Over.MOBILE
        else -> StockInternet.Over.OTHER
    }
    return StockInternet(Wifi.current(c), over, caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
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
        Column(Modifier.widthIn(max = 700.dp).fillMaxWidth().semantics { paneTitle = if (open == StockDrop.BLUETOOTH) "Bluetooth" else "Connection" }
            .background(if (c === Stock.Night) c.control else c.body, RoundedCornerShape(if (small) 14.dp else 20.dp))
            .pointerInput(Unit) {}                                   // a tap on it isn't one beside it
            .verticalScroll(rememberScrollState()).padding(if (small) 16.dp else 26.dp), verticalArrangement = Arrangement.spacedBy(if (small) 10.dp else 18.dp)) {
            when (open) {
                StockDrop.BLUETOOTH -> Phones()
                StockDrop.CONNECTION -> Connection(bar)
            }
        }
    }
}

@Composable
private fun DropTitle(title: String, line: String) = Column {
    StockHeading(title, Modifier.semantics { heading() })
    StockLine(line, Modifier.padding(top = 4.dp), color = NovaColors.Muted)
}

@Composable
private fun Phones() {
    val context = LocalContext.current
    LaunchedEffect(Unit) { BtDevices.start(context) }
    val paired by BtDevices.paired.collectAsState()
    val status by BtDevices.status.collectAsState()
    val known = rememberKnownPhones(paired)
    DropTitle("Bluetooth", BtWords.summary(paired))
    for (d in paired) Row(Modifier.heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        val about = known[d.address]
        val here = d.audio || d.calls
        BtIcon(d, about, if (here) NovaColors.Good else Stock.colours.ink, 34.dp)
        Column(Modifier.weight(1f)) {
            // its own words: never translated
            androidx.compose.material3.Text(d.name, fontFamily = Body, fontSize = StockType.Body, color = Stock.colours.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            androidx.compose.material3.Text(BtWords.line(about?.label, Lang.t(BtWords.state(d))), fontFamily = Body, fontSize = StockType.Small, lineHeight = StockType.Body, color = NovaColors.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        StockButton(if (here) "Disconnect" else "Connect", filled = !here, slim = true) { if (here) BtDevices.disconnect(d.address) else BtDevices.connect(d.address) }
    }
    if (status.isNotEmpty()) StockLine(status, color = NovaColors.Muted, small = true)
    StockButton("Pair a new phone") { BtDevices.openPairing(context) }
}

@Composable
private fun Connection(bar: StockBar) {
    val context = LocalContext.current
    val openTab = LocalOpenTab.current
    val given = LocalStockInternet.current
    var net by remember { mutableStateOf(given) }
    if (given == null) WhileShown { while (true) { net = withContext(Dispatchers.IO) { readInternet(context) }; delay(2_000) } }
    val radios = bar.radios
    DropTitle("Connection", net?.words ?: "Checking…")
    val level = radios?.wifi
    Reading("Wi-Fi", StockInternet.wifi(level, net?.network), said = net?.network == null || (level ?: 0) <= 0, under = level?.takeIf { it > 0 }?.let { "Signal $it of 4" })
    // the car only tells its own signal while Wi-Fi isn't connected (ui/StockStatusBar.kt)
    radios?.bars?.let { Reading("Mobile signal", if (it <= 0) "No signal" else "$it of 4", under = radios.network) }
    // Wi-Fi's settings are there on the Ocean's own head unit only
    if (LocalPlatform.current != org.oceanlive.nova.Platform.ICC || LocalHardware.current || Tab.SETTINGS !in LocalTabs.current) return
    fun settings(section: String) { bar.open = null; SettingsFocus.request(section); openTab(Tab.SETTINGS) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        StockButton("Wi-Fi settings") { settings("Wi-Fi") }
        if (CarWifi.offered) StockButton("Car's internet", filled = false) { settings("Car's internet") }
    }
}

/** A reading: its name, and its [value] at the right. [said]: the value is Driftwood's own word, not a network's name. */
@Composable
private fun Reading(name: String, value: String, said: Boolean = true, under: String? = null) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
    StockLine(name)
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
        androidx.compose.material3.Text(if (said) Lang.t(value) else value, fontFamily = Body, fontSize = StockType.Body, color = Stock.colours.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (under != null) StockLine(under, color = NovaColors.Muted, small = true)
    }
}
