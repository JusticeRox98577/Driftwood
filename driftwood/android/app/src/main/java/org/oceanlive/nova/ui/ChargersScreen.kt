package org.oceanlive.nova.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.charge.Charger
import org.oceanlive.nova.charge.Chargers
import org.oceanlive.nova.charge.ChargersState
import org.oceanlive.nova.charge.Geo
import org.oceanlive.nova.charge.NearCharger
import org.oceanlive.nova.cluster.ClusterConfig
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.nav.GoWays
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Public chargers around the car (charge/Chargers.kt): a small map drawn on a Canvas (north up, the car in the middle,
 * a scale bar) above a list, nearest first. A "DC fast" filter; tapping a charger (a row or its dot) opens its details
 * with Go (Driftwood's own navigation) and the installed maps app ([rememberGoWays]), and Copy address. Scrolls by itself.
 */
@Composable
fun ChargersScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { ClusterConfig.load(context) }
        Chargers.refresh(context)
    }
    val units = ClusterConfig.settings.collectAsState().value.units
    // the same answer for every charger: asked once for the page, not once a row
    val ways = rememberGoWays()
    val st by Chargers.state.collectAsState()
    var dcOnly by rememberKept(Tab.CHARGE, "ChargersScreen.dcOnly") { false }
    // "find a fast charger" by voice sets the filter (voice/VoiceNav.kt); null leaves it as it is
    val voice by org.oceanlive.nova.voice.VoiceNav.pending.collectAsState()
    var voiceHandled by remember { mutableStateOf(0L) }
    androidx.compose.runtime.LaunchedEffect(voice) {
        org.oceanlive.nova.voice.VoiceNav.take(voice?.takeIf { it.tab == Tab.CHARGE }, voiceHandled)?.let { r ->
            voiceHandled = r.id; r.dcFast?.let { dcOnly = it }
            org.oceanlive.nova.voice.VoiceNav.pendingTaken(r.id)    // applied once: coming back to the tab keeps the owner's choice
        }
    }
    var open by rememberKept<String?>(Tab.CHARGE, "ChargersScreen.open") { null }
    var shown by rememberKept(Tab.CHARGE, "ChargersScreen.shown", dcOnly) { PAGE }
    val list = remember(st.items, dcOnly) { if (dcOnly) st.items.filter { it.charger.dcFast } else st.items }

    // the car's own charging state, power, limit and time left (VHAL bridge, LiveCar.kt); nothing on other cars
    val car = rememberLiveCar()
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp)) {
        ChargingNowCard(car, Modifier.fillMaxWidth().padding(bottom = 16.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // on Stock the header over the page has its name already: how many there are stands here instead
            if (Stock.on) Box(Modifier.weight(1f)) { if (list.isNotEmpty()) StatusLine(st) } else Label("Chargers nearby", Modifier.weight(1f))
            Toggle("DC fast", dcOnly) { dcOnly = !dcOnly }
            Toggle(if (busy(st)) "Loading…" else "Refresh", false) { if (!busy(st)) Chargers.refresh(context, force = true) }
        }
        if (Stock.on && list.isEmpty()) {
            Spacer(Modifier.height(20.dp))
            val gps = if (st.status != ChargersState.Status.NO_LOCATION) null else gpsNow()
            val why = when {
                dcOnly && st.items.isNotEmpty() -> "No DC fast chargers nearby"
                st.status == ChargersState.Status.READY -> "No public chargers within ${ChargerText.distance(st.radiusKm, units)}"
                gps == org.oceanlive.nova.nav.GpsState.NO_PERMISSION -> "Driftwood may not see where the car is"
                gps == org.oceanlive.nova.nav.GpsState.LOCATION_OFF -> "The car's position is switched off"
                else -> statusText(st, gps).ifEmpty { "Chargers near you" }.trimEnd('…', '.')
            }
            StockNoChargers(why, busy(st), st.status == ChargersState.Status.NO_LOCATION, live = st.live || st.ocm) { Chargers.refresh(context, force = true) }
            return@Column
        }
        if (!Stock.on) StatusLine(st)
        Spacer(Modifier.height(12.dp))
        val here = st.here
        if (here != null && list.isNotEmpty()) {
            ChargerMap(list.take(MAP_DOTS), open, units, Modifier.fillMaxWidth().height(400.dp)) { open = if (open == it) null else it }
        }
        if (list.isEmpty() && st.status == ChargersState.Status.READY) {
            Empty(if (dcOnly && st.items.isNotEmpty()) "No DC fast chargers nearby. Turn off the filter to see all."
                  else "No public chargers found within ${st.radiusKm.roundToInt()} km.")
        }
        for (n in list.take(shown)) ChargerRow(n, units, open == n.charger.id, ways) { open = if (open == n.charger.id) null else n.charger.id }
        if (list.size > shown) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.Center) { Toggle("Show more", false) { shown += PAGE } }
        }
        if (!st.live) Text(if (st.ocm) "Live charger status isn't available right now." else "Live charger status: add an Open Charge Map key in Settings, Chargers.",
            color = NovaColors.Dim, fontFamily = Body, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 16.dp))
        Text("Charger data © OpenStreetMap contributors" + (if (st.ocm) ", Open Charge Map" else ""),
            color = NovaColors.Dim, fontFamily = Body, fontSize = NovaType.Caption, modifier = Modifier.padding(top = 16.dp))
    }
}

private const val PAGE = 20
private const val MAP_DOTS = 60

private fun busy(st: ChargersState) = st.status == ChargersState.Status.LOCATING || st.status == ChargersState.Status.LOADING

/** Why there's no position for the chargers (the Navigate tab has the button that fixes access or location). */
internal fun noLocationLine(gps: org.oceanlive.nova.nav.GpsState): String = when (gps) {
    org.oceanlive.nova.nav.GpsState.NO_PERMISSION -> "Driftwood doesn't have location access. Open Navigate and tap Allow location."
    org.oceanlive.nova.nav.GpsState.LOCATION_OFF -> "Location is turned off. Open Navigate and tap Turn on location."
    else -> "No location yet. The car needs a GPS fix; try again in a moment."
}

@Composable
private fun gpsNow(): org.oceanlive.nova.nav.GpsState =
    if (androidx.compose.ui.platform.LocalInspectionMode.current) org.oceanlive.nova.nav.GpsState.NO_FIX_YET
    else org.oceanlive.nova.nav.GpsStatus.state(androidx.compose.ui.platform.LocalContext.current, hasFix = false)

/** What the search is doing, or why there is no list. [gps]: asked only while there is no position. */
private fun statusText(st: ChargersState, gps: org.oceanlive.nova.nav.GpsState?): String = when {
        st.status == ChargersState.Status.LOCATING -> "Finding the car's position…"
        st.status == ChargersState.Status.LOADING -> if (st.items.isEmpty()) "Looking for chargers…" else "Updating…"
        st.status == ChargersState.Status.NO_LOCATION -> noLocationLine(gps ?: org.oceanlive.nova.nav.GpsState.NO_FIX_YET)
        st.status == ChargersState.Status.ERROR -> "Offline, and no saved chargers for this area yet."
        st.offline -> "Offline - showing saved results" + (st.savedAt?.let { " from ${ChargerText.age(it, System.currentTimeMillis())}" } ?: "")
        st.status == ChargersState.Status.READY ->
            (if (st.partial) "${st.items.size} found; some ${if (st.radiusKm >= 1) "beyond ${st.radiusKm.roundToInt()} km " else ""}are missing"
             else "${st.items.size} within ${st.radiusKm.roundToInt()} km") + (st.savedAt?.let { " · updated ${ChargerText.age(it, System.currentTimeMillis())}" } ?: "")
        else -> ""
    }

@Composable
private fun StatusLine(st: ChargersState) {
    val text = statusText(st, if (st.status == ChargersState.Status.NO_LOCATION) gpsNow() else null)
    val bad = st.status == ChargersState.Status.NO_LOCATION || st.status == ChargersState.Status.ERROR || st.offline
    if (text.isNotEmpty()) Text(text, color = if (bad) NovaColors.Warn else NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary,
        modifier = Modifier.padding(top = 8.dp))
}

/**
 * The map: the car in the middle, chargers as dots (DC fast in the accent colour, AC muted, the open one larger and
 * ringed), north up with an "N", and a scale bar. Plain Canvas drawing; positions are worked out once per list.
 */
@Composable
private fun ChargerMap(items: List<NearCharger>, selected: String?, units: Units, modifier: Modifier, onTap: (String) -> Unit) {
    // the furthest shown charger sets the scale (2 km at least), with a margin
    val extentKm = remember(items) { ((items.maxOfOrNull { it.km } ?: 2.0) * 1.1).coerceAtLeast(2.0) }
    val offsets = remember(items) {
        items.map { n -> Triple(n.charger.id, sin(Math.toRadians(n.bearing)) * n.km, cos(Math.toRadians(n.bearing)) * n.km) }
    }
    val fast = remember(items) { items.map { it.charger.dcFast } }
    val accent = NovaColors.Cyan; val muted = NovaColors.Muted; val ink = NovaColors.Ink; val dim = NovaColors.Dim
    val textStyle = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textAlign = android.graphics.Paint.Align.CENTER } }
    Box(modifier.glass(rounded(22.dp), CardFill)) {
        Canvas(Modifier.fillMaxSize().pointerInput(offsets, extentKm) {
            detectTapGestures { p ->
                val r = minOf(size.width, size.height) / 2f - 24.dp.toPx()
                val c = Offset(size.width / 2f, size.height / 2f)
                val best = offsets.minByOrNull { (_, e, n) ->
                    val x = c.x + (e / extentKm * r).toFloat(); val y = c.y - (n / extentKm * r).toFloat()
                    (x - p.x) * (x - p.x) + (y - p.y) * (y - p.y)
                }
                if (best != null) {
                    val x = c.x + (best.second / extentKm * r).toFloat(); val y = c.y - (best.third / extentKm * r).toFloat()
                    if ((x - p.x) * (x - p.x) + (y - p.y) * (y - p.y) < (36.dp.toPx() * 36.dp.toPx())) onTap(best.first)
                }
            }
        }) {
            val r = minOf(size.width, size.height) / 2f - 24.dp.toPx()
            val c = center
            // range rings at half and full extent
            drawCircle(dim.copy(alpha = .35f), r, c, style = Stroke(1.dp.toPx()))
            drawCircle(dim.copy(alpha = .25f), r / 2, c, style = Stroke(1.dp.toPx()))
            val dot = 6.dp.toPx()
            var sel: Offset? = null
            offsets.forEachIndexed { i, (id, e, n) ->
                val o = Offset(c.x + (e / extentKm * r).toFloat(), c.y - (n / extentKm * r).toFloat())
                if (id == selected) sel = o
                else drawCircle(if (fast[i]) accent else muted, dot, o)
            }
            sel?.let {
                drawCircle(accent.copy(alpha = .25f), dot * 3, it)
                drawCircle(ink, dot * 1.6f, it)
                drawCircle(accent, dot * 1.1f, it)
            }
            // the car: a small arrow pointing north (the map is north up; heading isn't known here)
            val s = 10.dp.toPx()
            val car = Path().apply { moveTo(c.x, c.y - s); lineTo(c.x + s * .7f, c.y + s * .8f); lineTo(c.x, c.y + s * .35f); lineTo(c.x - s * .7f, c.y + s * .8f); close() }
            drawPath(car, ink)
            // north marker
            textStyle.color = ink.toArgb()
            textStyle.textSize = 15.sp.toPx()
            drawContext.canvas.nativeCanvas.drawText("N", size.width - 24.dp.toPx(), 28.dp.toPx(), textStyle)
            // scale bar, bottom left, in the driver's units
            val pxPerKm = r / extentKm
            val maxUnit = units.distance(size.width * .3 / pxPerKm)
            val barUnit = Geo.niceScale(maxUnit)
            if (barUnit > 0) {
                val barPx = (barUnit / units.distance(1.0) * pxPerKm).toFloat()
                val y = size.height - 18.dp.toPx(); val x0 = 18.dp.toPx()
                val th = 2.dp.toPx()
                drawLine(ink, Offset(x0, y), Offset(x0 + barPx, y), th)
                drawLine(ink, Offset(x0, y - 6.dp.toPx()), Offset(x0, y + th / 2), th)
                drawLine(ink, Offset(x0 + barPx, y - 6.dp.toPx()), Offset(x0 + barPx, y + th / 2), th)
                textStyle.textSize = 13.sp.toPx()
                drawContext.canvas.nativeCanvas.drawText(ChargerText.scale(barUnit, units), x0 + barPx / 2, y - 8.dp.toPx(), textStyle)
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ChargerRow(n: NearCharger, units: Units, expanded: Boolean, ways: GoWays, onClick: () -> Unit) {
    val c = n.charger
    val context = LocalContext.current
    val toast = LocalToast.current
    val goTo = rememberGoTo()
    Column(Modifier.fillMaxWidth().padding(top = 10.dp).press(onClick = onClick).glass(rounded(22.dp), if (expanded) LitFill else CardFill)
        .padding(horizontal = 20.dp, vertical = 14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                androidx.compose.material3.Text(c.name, color = NovaColors.Ink, fontFamily = Body, fontSize = NovaType.Lead, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(c.operator?.takeIf { it != c.name }, c.status).joinToString(" · ").ifEmpty { if (c.dcFast) "DC fast" else "AC" },
                    color = if (c.operational == false) NovaColors.Warn else NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(ChargerText.distance(n.km, units), color = NovaColors.Ink, fontFamily = Body, fontSize = NovaType.Lead, fontWeight = FontWeight.SemiBold)
                Text(ChargerText.kw(c.maxKw), color = if (c.dcFast) NovaColors.Cyan else NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
            }
        }
        val network by org.oceanlive.nova.network.OceanNetwork.on.collectAsState()
        val told by org.oceanlive.nova.network.OceanNetwork.results.collectAsState()
        if (network) org.oceanlive.nova.network.NetworkRules.serverId(c.id)?.let { told[it] }?.let { r ->
            Text(org.oceanlive.nova.network.NetworkRules.words(r), color = if (org.oceanlive.nova.network.NetworkRules.doubtful(r)) NovaColors.Warn else NovaColors.Good,
                fontFamily = Body, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 4.dp))
        }
        if (c.plugs.isNotEmpty()) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in c.plugs) Text(p.label, color = if (p.dc) NovaColors.Cyan else NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Label,
                modifier = Modifier.glass(PillShape, NovaColors.haze(0x10)).padding(horizontal = 12.dp, vertical = 5.dp))
        }
        if (expanded) {
            Spacer(Modifier.height(6.dp))
            c.address?.let { Fact("Address", it) }
            c.capacity?.let { Fact("Charging points", "$it") }
            c.access?.let { Fact("Access", it) }
            c.fee?.let { Fact("Fee", if (it) "Paid" else "Free") }
            c.openingHours?.let { Fact("Hours", if (it == "24/7") "Open 24/7" else it) }
            androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (b in ways.buttons()) Toggle(b.text, b.main) { goTo(b.kind, c.name, c.lat, c.lon) }
                Toggle("Copy address", false) { if (copy(context, c)) toast("Address copied") }
                // only for a charger the car is at: nobody marks one from afar
                if (network && c.dcFast && n.km <= 0.3) Toggle("Didn't charge here", false) {
                    org.oceanlive.nova.network.OceanNetwork.share(context, c, null); toast("Thanks, other Oceans will see it")
                }
            }
        }
    }
}

/** Settings, Chargers: the optional Open Charge Map key (live status of the chargers). */
@Composable
fun ChargersSettingsPanel() {
    val context = LocalContext.current
    val toast = LocalToast.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // the saved key, read each time; what was being typed stays over a floating Nova made again, unless a key was saved
    // since (in the real Nova): then that one shows, and Save never writes the old one back
    var stored by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { stored = withContext(Dispatchers.IO) { Chargers.ocmKey(context).orEmpty() } }
    var key by rememberDraft(stored)
    if (Stock.on) StockSetting("Chargers", "With a free Open Charge Map key you also see which chargers work", null)
    else Text("Optional: with a free Open Charge Map API key, the Charge tab also shows which chargers are working.",
        color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(key, { key = it }, Modifier.weight(1f).settingsRow("Open Charge Map key"), singleLine = true, label = { Text("Open Charge Map key") },
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
        val save = {
            val k = key.trim()
            scope.launch {
                withContext(Dispatchers.IO) { Chargers.setOcmKey(context, k.ifEmpty { null }) }
                Chargers.refreshLiveStatus(context)   // only Open Charge Map again; the OpenStreetMap list stays cached
            }
            toast(if (k.isEmpty()) "Open Charge Map key removed" else "Open Charge Map key saved")
        }
        if (Stock.on) StockButton("Save", onClick = save) else Toggle("Save", false, save)
    }
    if (org.oceanlive.nova.network.OceanNetwork.available) OceanNetworkSetting()
}

/** The Ocean network's switch (network/OceanNetwork.kt), and taking back what was shared. */
@Composable
private fun OceanNetworkSetting() {
    val context = LocalContext.current
    val toast = LocalToast.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val on by org.oceanlive.nova.network.OceanNetwork.on.collectAsState()
    SettingSwitch("Ocean network", "See how fast chargers worked for other Oceans, and share how they worked for yours: the public charger, " +
        "whether it charged, its highest speed, the energy, the minutes and the day. Never you, your car, the time, or a charge at home.",
        on, { org.oceanlive.nova.network.OceanNetwork.setOn(context, it) }, Modifier.padding(top = 16.dp).settingsRow("Ocean network"),
        line = "Shares how chargers worked for you, never you or your car", whole = true)
    Toggle("Delete what I shared", false) {
        scope.launch {
            val why = withContext(Dispatchers.IO) { org.oceanlive.nova.network.OceanNetwork.forget(context) }
            toast(why ?: "Deleted")
        }
    }
}

@Composable
private fun Toggle(text: String, on: Boolean, onClick: () -> Unit) {
    // what switches is a bubble that lights, what acts a grey pill
    if (Stock.on) { if (text == "DC fast") StockChipBox(on, onClick) { Text(text) } else StockButton(text, filled = on, onClick = onClick); return }
    Row(Modifier.press(onClick = onClick).glass(PillShape, if (on) NovaColors.CyanSoft else NovaColors.Glass)
        .padding(horizontal = 22.dp, vertical = 12.dp)) {
        Text(text, color = if (on) NovaColors.Ink else NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun Empty(text: String) = Text(text, color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary, modifier = Modifier.padding(vertical = 8.dp))

private fun copy(context: Context, c: Charger): Boolean = runCatching {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return false
    cm.setPrimaryClip(ClipData.newPlainText("Charger address", c.addressOrCoords))
}.isSuccess

/** The charger screen's text, apart from Compose (unit-tested). */
object ChargerText {
    fun distance(km: Double, units: Units): String {
        val d = units.distance(km)
        return if (d < 10) String.format(Locale.US, "%.1f %s", d, units.distance) else "${d.roundToInt()} ${units.distance}"
    }

    fun kw(kw: Double?): String = when {
        kw == null -> "– kW"
        kw >= 10 -> "${kw.roundToInt()} kW"
        else -> String.format(Locale.US, "%.1f kW", kw)
    }

    /** A scale bar's label: "500 m", "2 km", "0.5 mi", "10 mi". */
    fun scale(value: Double, units: Units): String =
        if (value < 1 && units == Units.KM) "${(value * 1000).roundToInt()} m"
        else java.math.BigDecimal(value).round(java.math.MathContext(2)).stripTrailingZeros().toPlainString() + " " + units.distance

    /** "just now", "12 min ago", "3 h ago", "2 days ago". */
    fun age(savedAt: Long, now: Long): String {
        val m = ((now - savedAt) / 60_000).coerceAtLeast(0)
        return when {
            m < 1 -> "just now"
            m < 60 -> "$m min ago"
            m < 48 * 60 -> "${m / 60} h ago"
            else -> "${m / (24 * 60)} days ago"
        }
    }

    /** A geo: link maps apps open at the charger, with its name as the label. */
    fun geoUri(c: Charger): String {
        val ll = String.format(Locale.US, "%.6f,%.6f", c.lat, c.lon)
        return "geo:$ll?q=$ll(" + java.net.URLEncoder.encode(c.name, "UTF-8").replace("+", "%20") + ")"
    }
}
