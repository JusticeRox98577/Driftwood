package org.oceanlive.nova.ui

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.net.wifi.WifiManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.CarSource
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Source
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.VhalProps
import org.oceanlive.nova.media.BtDevices
import org.oceanlive.nova.profile.Profiles
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Pure: the words and pictures of the Stock look's status bar. */
internal object StockStatus {
    /** "16:59", or "4:59" on a 12 hour clock (the stock bar shows no am or pm either). */
    fun clock(now: Date, hours24: Boolean): String = SimpleDateFormat(if (hours24) "HH:mm" else "h:mm", Locale.getDefault()).format(now)

    /** "OV Oops OS 2.5.2": the look, as if it were the car's own system, and Driftwood's [version]; without one, the name alone. */
    fun os(version: String): String = NovaLooks.Stock.title + if (version.isBlank() || version == "?") "" else " OS $version"

    /** The Wi-Fi picture for a level: 0 (on, not connected) to 4; null, off: none. */
    fun wifi(level: Int?): StockPic? = when {
        level == null -> null
        level <= 0 -> StockPic.WIFI_0
        level == 1 -> StockPic.WIFI_1
        level == 2 -> StockPic.WIFI_2
        level == 3 -> StockPic.WIFI_3
        else -> StockPic.WIFI_FULL
    }

    /**
     * What stands for the way to the internet: the car's mobile signal and Wi-Fi, side by side when there are both. Wi-Fi is
     * the screen's own while that is connected ([wifi] 1 to 4), else the one the car's modem is on ([carWifi]). Without a
     * Wi-Fi the mobile signal alone ([bars]), as the car's own bar does it; no signal isn't shown beside a Wi-Fi that works.
     * Nothing known of the car: Wi-Fi as it is, null for none.
     */
    fun net(wifi: Int?, bars: Int?, carWifi: Int? = null): Pair<StockPic?, StockPic?> {
        val on = wifi?.takeIf { it > 0 } ?: carWifi
        return if (on != null) signal(bars?.takeIf { it > 0 }) to wifi(on) else if (bars != null) signal(bars) to null else null to wifi(wifi)
    }

    /** The picture of [bars] of 4; null: none. */
    fun signal(bars: Int?): StockPic? = if (bars == null) null else when {
        bars <= 0 -> StockPic.SIGNAL_0
        bars <= 2 -> StockPic.SIGNAL_2
        bars == 3 -> StockPic.SIGNAL_3
        else -> StockPic.SIGNAL_4
    }

    /** The bars, of 4, for the car's reading of its mobile signal: 1 weak, 2 good, 3 full, anything else none; null: not read. */
    fun bars(raw: String?): Int? = raw?.trim()?.toDoubleOrNull()?.let { when (it.toInt()) { 1 -> 2; 2 -> 3; 3 -> 4; else -> 0 } }
    /**
     * The Wi-Fi the car's modem is on, 1 to 4, for its two readings; null: on none, or not read. Nobody has seen the scale of
     * its [strength] yet: 1 to 4 are taken as they are, anything else is a connected Wi-Fi's full sign.
     */
    fun carWifi(connected: String?, strength: String?): Int? =
        if (connected?.trim()?.toDoubleOrNull()?.toInt() != 1) null else strength?.trim()?.toDoubleOrNull()?.toInt()?.takeIf { it in 1..4 } ?: 4
    /** "4G" for the car's reading of its network; null: none, or not read. */
    fun network(raw: String?): String? = when (raw?.trim()?.toDoubleOrNull()?.toInt()) { 1 -> "3G"; 2 -> "4G"; 5, 6, 7 -> "5G"; else -> null }
    fun mobileWords(bars: Int, network: String?): String = if (bars <= 0) "No mobile signal" else "Mobile signal, $bars of 4" + (network?.let { ", $it" } ?: "")

    const val CAR_WIFI = "The car is on Wi-Fi"
    fun wifiWords(level: Int): String = if (level <= 0) "Wi-Fi on, not connected" else "Wi-Fi, $level of 4"

    /** What must never be hidden by a look that is this quiet: the Demo car, and a car that says nothing. */
    fun word(source: Source, linkUp: Boolean): String? = when {
        source == Source.DEMO -> "Demo"
        !linkUp -> "No car data"
        else -> null
    }
}

/**
 * What the radios say: [wifi] 1..4 connected, 0 on without a network, null off; [bluetooth] whether a phone is connected,
 * null off; [bars] 0..4 of the car's own mobile signal and its [network], null not read (they need the vehicle-data bridge);
 * [carWifi] 1..4 the Wi-Fi the car's modem is on, null on none or not read.
 */
internal data class StockRadios(val wifi: Int?, val bluetooth: Boolean?, val bars: Int? = null, val network: String? = null, val wifiOff: Boolean = false, val bluetoothOff: Boolean = false,
                                val carWifi: Int? = null)
/** Tests and previews: Driftwood's version beside the clock, where no package is installed. */
internal val LocalOsVersion = staticCompositionLocalOf<String?> { null }
/** A sign whose radio is off. */
private const val FAINT = .4f
/** Tests and previews: the radios as they should look. */
internal val LocalStockRadios = staticCompositionLocalOf<StockRadios?> { null }

private val MOBILE = listOf("FISKER_BUS1_TBOX_4GSIGIND", "FISKER_BUS1_TBOX_CONN_TYP", "FISKER_BUS1_TBOX_WIFI_CONNECTSTS", "FISKER_BUS1_TBOX_WIFI_CONNECTSTRGTHSTS").mapNotNull { VhalProps.byName[it] }
/** Blocks: the car's mobile signal and network, its modem's Wi-Fi and that one's strength, as it writes them; null: no bridge, or no answer. */
private fun readMobile(): List<String?>? {
    if (VhalBridge.availableCached() != true) return null
    val r = runCatching { VhalBridge.readBatch(MOBILE) }.getOrNull() ?: return null
    return List(4) { (r.getOrNull(it) as? VhalBridge.Result.Ok)?.value }.takeIf { it[0] != null || it[2] != null }
}

/** Blocks (both ask Android's services). */
@Suppress("DEPRECATION", "MissingPermission")
private fun readRadios(c: Context): StockRadios {
    val m = runCatching { c.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager }.getOrNull()
    val a = runCatching { BluetoothAdapter.getDefaultAdapter() }.getOrNull()
    val wifi = runCatching {
        if (m?.isWifiEnabled != true) null else m.connectionInfo?.takeIf { it.networkId != -1 }?.let { WifiManager.calculateSignalLevel(it.rssi, 5).coerceAtLeast(1) } ?: 0
    }.getOrNull()
    val bluetooth = runCatching {
        if (a?.isEnabled != true) null
        // the head unit is the phone's loudspeaker and hands-free set (media/BtDevices.kt)
        else listOf(BtDevices.A2DP_SINK, BtDevices.HEADSET_CLIENT).any { a.getProfileConnectionState(it) == BluetoothProfile.STATE_CONNECTED }
    }.getOrNull()
    return StockRadios(wifi, bluetooth, wifiOff = m != null && wifi == null, bluetoothOff = a != null && bluetooth == null)
}

@Composable
private fun rememberRadios(): StockRadios {
    LocalStockRadios.current?.let { return it }
    if (LocalInspectionMode.current) return StockRadios(4, false)
    val context = LocalContext.current
    var r by remember { mutableStateOf(StockRadios(null, null)) }
    WhileShown {
        var mobile: List<String?>? = null; var missed = 0; var n = 0
        while (true) {
            r = withContext(Dispatchers.IO) {
                val now = readRadios(context)
                // the car's modem: every 10 s; one missed answer changes nothing
                if (n++ % 5 == 0) readMobile().let { m -> if (m != null) { mobile = m; missed = 0 } else if (++missed > 2) mobile = null }
                now.copy(bars = StockStatus.bars(mobile?.get(0)), network = StockStatus.network(mobile?.get(1)), carWifi = StockStatus.carWifi(mobile?.get(2), mobile?.get(3)))
            }
            delay(2_000)
        }
    }
    return r
}

/**
 * The Stock look's status bar: who is driving on the driver's side, the clock and the outside temperature either side
 * of the middle, the passenger airbag mark, Wi-Fi and Bluetooth on the other side. What isn't known is left out.
 */
@Composable
internal fun StockStatusBar(small: Boolean, rhd: Boolean, modifier: Modifier = Modifier, showClock: Boolean = true, bar: StockBar = remember { StockBar() }) {
    val k = if (small) .7f else 1f
    val end = (if (small) 14 else 36).dp
    Box(modifier) {
        if (showClock) StockClock(k, Modifier.align(Alignment.Center).absoluteOffset(x = 1.dp), rhd)
        val driver = Modifier.align(if (rhd) Alignment.CenterEnd else Alignment.CenterStart).padding(horizontal = (if (small) 12 else 35).dp)
        val icons = Modifier.align(if (rhd) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = end)
        Row(driver, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (rhd) DriverSide(k, reversed = true) else DriverSide(k, reversed = false)
        }
        Row(icons, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy((if (small) 6 else 20).dp)) { Radios(k, reversed = rhd, bar) }
    }
}

/**
 * A 60 dp field round a status picture (48 on small screens). A finger has more: the bar's whole height, and halfway to the
 * next sign on both sides.
 */
@Composable
private fun StatusKey(label: String, small: Boolean, enabled: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.size(if (small) 48.dp else 60.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.requiredSize(if (small) 54.dp else 80.dp, if (small) 48.dp else 80.dp).then(if (enabled) Modifier.stockTap(onClick = onClick) else Modifier)
            .semantics { contentDescription = label }, contentAlignment = Alignment.Center) { content() }
    }
}

@Composable
private fun DriverSide(k: Float, reversed: Boolean) {
    val preview = LocalInspectionMode.current
    val profiles by Profiles.state.collectAsState()
    val source by CarSource.current.collectAsState()
    val linkUp = Hub.state.collectAsState().value.linkUp
    val parts = listOf<@Composable () -> Unit>(
        {
            // no driver set up yet: the picker would stay shut
            if (preview || profiles.profiles.isNotEmpty())
                StatusKey(profiles.current?.let { "Driver: ${it.name}. Tap to change." } ?: "Driver", k < 1f, true, { Profiles.showPicker() }) {
                    // the plain sign of the stock bar, unless this driver chose a picture of their own; without that sign their letter
                    val sign = BackupDrawings.own != null || rememberCarsOwn(StockPic.PROFILE, 40 * k, 40 * k) != false
                    val own = profiles.current?.takeIf { it.picture.isNotEmpty() || !sign }
                    if (own != null) ProfileInitial(own, (40 * k).dp) else StockPicture(StockPic.PROFILE, (40 * k).dp, (40 * k).dp)
                }
        },
        // as in the other looks' header: hidden while voice is off and while the floating microphone is up
        { if (!preview && !org.oceanlive.nova.icc.BackButtonService.micFloating()) VoiceMicButton(size = (44 * k).dp, touch = if (k < 1f) 48.dp else 60.dp) },
        {
            StockStatus.word(source, linkUp)?.let {
                StockWord(it, if (source == Source.DEMO) NovaColors.Cyan else NovaColors.Warn, if (k < 1f) NovaType.Label else StockType.Small)
            }
        },
    )
    for (p in if (reversed) parts.reversed() else parts) p()
}

@Composable
private fun Radios(k: Float, reversed: Boolean, bar: StockBar) {
    val radios = rememberRadios()
    SideEffect { bar.radios = radios }
    val airbag = rememberAirbag()
    val parts = listOf<@Composable () -> Unit>(
        {
            // nobody has compared it with the car's own mark yet: it says so where it stands
            if (airbag != null) Row(verticalAlignment = Alignment.CenterVertically) {
                StockPicture(if (airbag) StockPic.AIRBAG_ON else StockPic.AIRBAG_OFF, (126 * k).dp, (30 * k).dp,
                    description = if (airbag) "Passenger airbag on" else "Passenger airbag off")
                if (org.oceanlive.nova.OwnerPreview.tellsGuess(org.oceanlive.nova.icc.ClimateControl.AIRBAG_CONFIRMED)) StockWord("unconfirmed", NovaColors.Muted, NovaType.Label * k)
            }
        },
        {
            // switched off, a sign stays there faint: its tap is the way to switch it on again
            val off = radios.wifiOff && radios.bars == null && radios.carWifi == null
            val (signal, wifi) = StockStatus.net(radios.wifi, radios.bars, radios.carWifi)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (signal != null) {
                    radios.network?.takeIf { (radios.bars ?: 0) > 0 }?.let { StockWord(it, Stock.colours.ink, if (k < 1f) NovaType.Label else StockType.Small) }
                    StatusKey(StockStatus.mobileWords(radios.bars ?: 0, radios.network), k < 1f, true, { bar.toggle(StockDrop.CONNECTION) }) {
                        StockPicture(signal, (44 * k).dp, (34 * k).dp, Modifier.absoluteOffset(y = k.dp))
                    }
                }
                (wifi ?: StockPic.WIFI_0.takeIf { off })?.let { pic ->
                    val own = radios.wifi ?: 0
                    StatusKey(if (off) "Wi-Fi is off" else if (own <= 0 && radios.carWifi != null) StockStatus.CAR_WIFI else StockStatus.wifiWords(own), k < 1f, true,
                        { bar.toggle(StockDrop.CONNECTION) }) {
                        StockPicture(pic, (50 * k).dp, (40 * k).dp, if (off) Modifier.alpha(FAINT) else Modifier)
                    }
                }
            }
        },
        {
            val on = radios.bluetooth
            if (on != null || radios.bluetoothOff) {
                StatusKey(when (on) { true -> "Bluetooth, a phone is connected"; false -> "Bluetooth on"; null -> "Bluetooth is off" }, k < 1f, true, { bar.toggle(StockDrop.BLUETOOTH) }) {
                    StockPicture(if (on == true) StockPic.BLUETOOTH_ON else StockPic.BLUETOOTH, (24 * k).dp, (38 * k).dp, if (on == null) Modifier.alpha(FAINT) else Modifier)
                }
            }
        },
    )
    for (p in if (reversed) parts.reversed() else parts) p()
}

/** The clock and the outside temperature, either side of a thin line at the middle; without a temperature the clock alone. */
@Composable
private fun StockClock(k: Float, modifier: Modifier, rhd: Boolean) {
    val fixed = LocalNow.current
    val context = LocalContext.current
    var now by remember { mutableStateOf(fixed ?: Date()) }
    var hours24 by remember { mutableStateOf(true) }
    // wakes on the minute only
    if (fixed == null) LaunchedEffect(Unit) {
        while (true) {
            hours24 = runCatching { android.text.format.DateFormat.is24HourFormat(context) }.getOrDefault(true)
            now = Date()
            delay(60_000 - System.currentTimeMillis() % 60_000)
        }
    }
    val outside = rememberCarSignals()[CarKeys.OUTSIDE_C]
    val temp = outside?.let { LiveText.temp(it, cabinFahrenheit()) }
    val c = Stock.colours
    // the bar's words stand a little under its middle, their line at it
    val down = Modifier.absoluteOffset(y = (2.5f * k).dp)
    // the look's name and version stand beside the clock, on the driver's side: the signs need the other. No room on a small screen
    val shown = LocalOsVersion.current
    val os: @Composable () -> Unit = {
        if (k >= 1f) Text(remember { StockStatus.os(shown ?: installedVersion(context)) }, down, color = c.ink, fontFamily = Body, fontSize = StockType.Small, maxLines = 1, softWrap = false)
    }
    if (temp == null) {
        Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OS_GAP)) {
            if (!rhd) os(); ClockText(StockStatus.clock(now, hours24), c.ink, k, down); if (rhd) os()
        }
        return
    }
    // both sides as wide as each other, so the line stands at the very middle whatever the words
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Beside(k, Alignment.End) { if (!rhd) os(); ClockText(StockStatus.clock(now, hours24), c.ink, k, down) }
        Box(Modifier.padding(horizontal = (20 * k).dp).width((2.5f * k).dp).height((30 * k).dp).background(c.faint.copy(alpha = .7f), CircleShape))
        Beside(k, Alignment.Start) { ClockText(temp, c.ink, k, down.semantics { contentDescription = "Outside $temp" }); if (rhd) os() }
    }
}

private val OS_GAP = 26.dp
/** One side of the clock's line: always as wide as the other, whatever stands in it; it may reach out over its outer edge. */
@Composable
private fun Beside(k: Float, from: Alignment.Horizontal, content: @Composable () -> Unit) = Box(Modifier.width((190 * k).dp)) {
    Row(Modifier.align(if (from == Alignment.End) Alignment.CenterEnd else Alignment.CenterStart).wrapContentWidth(from, unbounded = true),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OS_GAP)) { content() }
}

/** Driftwood's version as Android has it installed ("2.5.2"), without a build's own ending. */
private fun installedVersion(c: Context): String =
    runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull()?.substringBefore('-').orEmpty()

@Composable
private fun ClockText(text: String, ink: Color, k: Float, modifier: Modifier = Modifier) =
    // Inter's digits run wider than the car's own: a little smaller and closer, they take the same room
    Text(text, modifier, color = ink, fontFamily = Body, fontWeight = FontWeight.Normal, fontSize = (StockType.Page.value * k * if (Body !== Inter) 1f else .94f).sp,
        letterSpacing = if (Body !== Inter) androidx.compose.ui.unit.TextUnit.Unspecified else (-1.2f * k).sp, maxLines = 1, softWrap = false)
