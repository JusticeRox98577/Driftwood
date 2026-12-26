package org.oceanlive.nova.ui

import kotlin.math.roundToInt
import androidx.compose.runtime.key

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.obd.Obd
import org.oceanlive.nova.obd.ObdStatus
import org.oceanlive.nova.obd.Snapshot

/**
 * Battery: BatteryBuddy's whole dashboard (bb/, ported from DarrenHD23's BatteryBuddy, MIT License), fed by Nova's
 * data, and Nova's own details of the pack. A small switch at the top picks one; the dashboard is the default.
 */
@Composable
fun BatteryScreen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE) }
    // Dashboard, Details or Trips (car/TripLog.kt); remembered. The older true/false choice still counts.
    var view by remember { mutableStateOf(prefs.getString("batteryView", null) ?: if (prefs.getBoolean("batteryDetails", false)) "details" else "dash") }
    // "show my trips" by voice opens History (voice/VoiceNav.kt)
    val voice by org.oceanlive.nova.voice.VoiceNav.pending.collectAsState()
    var voiceHandled by remember { mutableStateOf(0L) }
    androidx.compose.runtime.LaunchedEffect(voice) {
        org.oceanlive.nova.voice.VoiceNav.take(voice?.takeIf { it.tab == Tab.BATTERY }, voiceHandled)?.let { r ->
            voiceHandled = r.id; r.page?.takeIf { it in setOf("dash", "details", "trips", "energy") }?.let { p -> view = p; prefs.edit().putString("batteryView", p).apply() }
            org.oceanlive.nova.voice.VoiceNav.pendingTaken(r.id)    // applied once: coming back to the tab keeps the owner's choice
        }
    }
    // In previews and screenshot tests there is no real view system for the dashboard: the details are shown there.
    val preview = LocalInspectionMode.current
    var scale by remember { mutableStateOf(org.oceanlive.nova.bb.BbScale.get(context)) }
    // Stock: each part is a page of its own behind Battery's first view, named by the header over it (ui/StockMore.kt)
    if (Stock.on) {
        when (view) {
            "energy" -> EnergyPage()
            "trips" -> TripsPanel(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 20.dp))
            "details" -> StockV12Page(Modifier.fillMaxSize())
            else -> StockDashboard(preview, scale) { scale = it }
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.Center) {
            Row(Modifier.glass(PillShape).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for ((label, v) in listOf("Dashboard" to "dash", "Details" to "details", "History" to "trips", "Energy" to "energy")) {
                    val on = view == v
                    Box(
                        Modifier.press { view = v; prefs.edit().putString("batteryView", v).apply() }
                            .background(if (on) NovaColors.Cyan else androidx.compose.ui.graphics.Color.Transparent, PillShape)
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                    ) { Text(label, color = if (on) NovaColors.OnCyan else NovaColors.Muted, fontSize = NovaType.Secondary, fontWeight = FontWeight.Medium) }
                }
            }
            if (view == "dash" && !preview) {
                // the dashboard's size (BatteryBuddy was laid out for the Pulse's screen): rebuilt at the new size
                Row(Modifier.padding(start = 12.dp).glass(PillShape).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    for ((label, d) in listOf("A−" to -1, "A+" to 1)) {
                        Box(Modifier.press {
                            val v = org.oceanlive.nova.bb.BbScale.step(scale + d * org.oceanlive.nova.bb.BbScale.STEP)
                            if (v != scale) { org.oceanlive.nova.bb.BbScale.set(context, v); scale = v }
                        }.padding(horizontal = 14.dp, vertical = 6.dp)) { Text(label, color = NovaColors.Muted, fontSize = NovaType.Secondary, fontWeight = FontWeight.Medium) }
                    }
                    Text("${(scale * 100).roundToInt()}%", color = NovaColors.Muted, fontSize = NovaType.Label, modifier = Modifier.padding(end = 10.dp))
                }
            }
        }
        // Charging (ui/BatteryCharging.kt): Energy has its own controls, full while plugged in or charging, one line
        // otherwise. Not in previews and screenshot tests (nothing to read there).
        if (!preview && view != "energy") BatteryChargingCard(Modifier.padding(bottom = 12.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                view == "energy" -> EnergyPage()
                view == "trips" -> TripsPanel(Modifier.fillMaxSize().glass().verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 16.dp))
                view == "details" || preview -> BatteryDetails()
                else -> key(scale) { BatteryDashboard() }
            }
        }
    }
}

/** "Battery dashboard" on Stock: the dashboard with its size, or every reading of the pack. */
@Composable
private fun StockDashboard(preview: Boolean, scale: Float, onScale: (Float) -> Unit) {
    val context = LocalContext.current
    var details by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            StockSegments(listOf("Dashboard", "Details"), if (details || preview) 1 else 0) { details = it == 1 }
            if (!details && !preview) {
                val step = org.oceanlive.nova.bb.BbScale.STEP
                fun next(d: Int) = org.oceanlive.nova.bb.BbScale.step(scale + d * step)
                StockStepper("${(scale * 100).roundToInt()}%", less = "Smaller", more = "Larger", canLess = next(-1) != scale, canMore = next(1) != scale) { up ->
                    next(if (up) 1 else -1).let { org.oceanlive.nova.bb.BbScale.set(context, it); onScale(it) }
                }
            }
        }
        if (!preview) BatteryChargingCard(Modifier.padding(bottom = 12.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (details || preview) BatteryDetails() else Box(Modifier.fillMaxSize().padding(bottom = 20.dp)) { key(scale) { BatteryDashboard() } }
        }
    }
}

/**
 * BatteryBuddy's dashboard (bb/BbDashboard) in a classic Android view, built when the tab shows and let go of when it
 * leaves. It runs only while the tab is shown and Nova is in front: it is started on the lifecycle's ON_START and stopped
 * on ON_STOP (Nova sent to the background, the screen off), so nothing of it runs in the background. Works in the driving
 * overlay too (its window has its own lifecycle owner, icc/DriveOverlay.kt).
 */
@Composable
private fun BatteryDashboard() {
    val context = LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val host = remember { org.oceanlive.nova.bb.BbHostView(context) }
    DisposableEffect(host) {
        // addObserver replays the events up to the current state: already started means start() right away
        val watch = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> host.start()
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> host.stop()
                else -> {}
            }
        }
        lifecycle.addObserver(watch)
        onDispose { lifecycle.removeObserver(watch); host.destroy() }
    }
    AndroidView(factory = { host }, modifier = Modifier.fillMaxSize().clip(GlassShape))
}

/**
 * Nova's own battery details: the high-voltage pack as the OBD adapter reads it (read-only, obd/ReadOnly.kt): charge,
 * power, cells, temperatures, coolant, isolation and the 12 V battery.
 */
@Composable
private fun BatteryDetails() {
    val s by Obd.state.collectAsState()
    val live = s.status == ObdStatus.Live
    // only a live adapter: its last readings stay behind when it rests, and must never go ahead of the car's own
    val b = if (live) s.snapshot else Snapshot()
    val units = org.oceanlive.nova.cluster.ClusterConfig.settings.collectAsState().value.units
    // the age of the last reading counts on when readings stop
    val now by androidx.compose.runtime.produceState(System.currentTimeMillis()) {
        while (true) { value = System.currentTimeMillis(); kotlinx.coroutines.delay(5_000) }
    }
    // The car's own readings through the VHAL bridge (icc/LiveData.kt): they fill in what the OBD adapter doesn't give
    // (the adapter measures the pack directly, so its values come first). Empty on cars without the bridge.
    val car = rememberLiveCar()
    // Only readings checked against the car or observed on the car stand in for the adapter's numbers here;
    // the unconfirmed ones (pack power, voltage, current, temperature, the guessed 12 V) show tagged in the cards below.
    fun n(name: String) = car[name]?.takeIf { org.oceanlive.nova.icc.LiveCatalog.byProp[name]?.unconfirmed == false }?.number
    val soc = b.soc ?: n(org.oceanlive.nova.icc.LiveCatalog.SOC_SHOWN) ?: n(org.oceanlive.nova.icc.LiveCatalog.SOC_USABLE)
    val carBattery = org.oceanlive.nova.icc.LiveCatalog.present(org.oceanlive.nova.icc.LiveCatalog.Group.BATTERY, car).any { it.second.number != null }
    // on Stock the page itself is the card, and the 12 V battery has a page of its own (ui/StockV12.kt)
    val stock = Stock.on
    Column(if (stock) Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 20.dp)
        else Modifier.fillMaxSize().glass().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            SocRing(soc, Modifier.size(180.dp))
            Column(Modifier.weight(1f)) {
                if (!stock) Text("Battery", fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
                Text(if (!live && carBattery) "Live from the car" else BatteryText.status(live, s.status, s.message),
                    color = NovaColors.Muted, fontSize = NovaType.Lead)
                Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Big("Power", BatteryText.kw(b.powerKw ?: n(org.oceanlive.nova.icc.LiveCatalog.PACK_KW)))
                    Big("Pack", BatteryText.v(b.packVolts ?: n(org.oceanlive.nova.icc.LiveCatalog.PACK_V), 0))
                    Big("Current", BatteryText.a(b.packA ?: n(org.oceanlive.nova.icc.LiveCatalog.PACK_A)))
                }
            }
        }
        // The 12 V battery guard (car/Battery12VGuard.kt): resting voltage, wake dips and the 30-day trend.
        if (!stock) Battery12VCard(Modifier.padding(top = 18.dp))
        val pack: List<@Composable (Modifier) -> Unit> = listOf({ m ->
            GlassCard(m) {
                Column {
                    Label("Cells")
                    Fact("Highest", BatteryText.v(b.cellMax, 3), live = true)
                    Fact("Lowest", BatteryText.v(b.cellMin, 3), live = true)
                    Fact("Average", BatteryText.v(b.cellAvg, 3), live = true)
                    Fact("Spread", BatteryText.mv(b.cellSpread), BatteryText.spreadColor(b.cellSpread), live = true)
                }
            }
        }, { m ->
            GlassCard(m) {
                Column {
                    Label("Temperatures")
                    Fact("Pack highest", BatteryText.c(b.tempMax))
                    Fact("Pack average", BatteryText.c(b.tempAvg ?: n(org.oceanlive.nova.icc.LiveCatalog.PACK_TEMP)))
                    Fact("Pack lowest", BatteryText.c(b.tempMin))
                    Fact("Coolant in / out", "${BatteryText.c(b.coolantIn)} / ${BatteryText.c(b.coolantOut)}")
                }
            }
        }, { m ->
            GlassCard(m) {
                Column {
                    Label("Health")
                    Fact("Isolation", BatteryText.kohm(b.isolation))
                    Fact("12 V battery", BatteryText.v(b.aux12v ?: n(org.oceanlive.nova.icc.LiveCatalog.V12_VOLTS)
                        ?: n(org.oceanlive.nova.icc.LiveCatalog.V12_AMP), 1))
                    Fact("Odometer", BatteryText.odometer(b.odometerKm, units))
                    Fact("Updated", BatteryText.age(s.lastUpdate, now), live = true)
                }
            }
        // From published research (obd/Pids.kt); the "likely" ones are not yet checked against the car, hence the note.
        }, { m ->
            GlassCard(m) {
                Column {
                    Label("Cell charge *")
                    Fact("Average", BatteryText.pct(b.socAvgCell))
                    Fact("Highest / lowest", "${BatteryText.pct(b.socMaxCell)} / ${BatteryText.pct(b.socMinCell)}")
                }
            }
        }, { m ->
            GlassCard(m) {
                Column {
                    Label("Limits *")
                    Fact("Discharge", BatteryText.limit(b.dischargeLimitA, b.dischargeLimitKw))
                    Fact("Charge / regen", BatteryText.limit(b.chargeLimitA, b.chargeLimitKw))
                }
            }
        }, { m ->
            GlassCard(m) {
                Column {
                    Label("More")
                    Fact("BMS boards *", "${BatteryText.c(b.balanceTempMax)} / ${BatteryText.c(b.chipTempMax)}")
                    Fact("Isolation − *", BatteryText.kohm(b.isolationNeg))
                    Fact("Speed", BatteryText.speed(b.speedKmh, units), live = true)
                }
            }
        })
        // three abreast; two in Stock's larger words
        for (row in pack.chunked(if (stock) 2 else 3)) Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            for (card in row) card(Modifier.weight(1f))
        }
        Text("* From the BMS's own names for these values; not yet checked against the car.", color = NovaColors.Muted,
            fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 8.dp))
        // From the car itself (VHAL bridge): the pack, the 12 V and charging, each value as the car reports it.
        if (car.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            LiveGroupCard(org.oceanlive.nova.icc.LiveCatalog.Group.BATTERY, car, Modifier.weight(1f), title = "Pack · from the car")
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                ChargingNowCard(car)
                LiveGroupCard(org.oceanlive.nova.icc.LiveCatalog.Group.ENERGY, car)
            }
        }
        if (!live && car.isEmpty()) Text("Connect an OBD adapter (vLinker) in Settings, Car data, to see the battery. Driftwood only reads; " +
            "it never sends anything to the car.", color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 16.dp))
    }
}

@Composable
private fun Big(label: String, value: String) = Column {
    Text(label, color = NovaColors.Muted, fontSize = NovaType.Secondary)
    Text(liveNumbers(value), fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
}

/** The state of charge as a ring, the number in the middle. */
@Composable
private fun SocRing(soc: Double?, modifier: Modifier) {
    val track = NovaColors.Glass
    val fill = NovaColors.Cyan
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.minDimension * 0.09f
            val inset = w / 2
            val arc = Size(size.minDimension - w, size.minDimension - w)
            drawArc(track, 135f, 270f, false, Offset(inset, inset), arc, style = Stroke(w, cap = StrokeCap.Round))
            soc?.let { drawArc(fill, 135f, 270f * (it / 100.0).coerceIn(0.0, 1.0).toFloat(), false, Offset(inset, inset), arc, style = Stroke(w, cap = StrokeCap.Round)) }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(soc?.let { "%.0f%%".format(it) } ?: "–", fontSize = 40.sp, fontWeight = FontWeight.SemiBold)
            Text("charge", color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.height(20.dp))
        }
    }
}

/** Pure text for the Battery screen (unit-tested). */
object BatteryText {
    fun status(live: Boolean, status: ObdStatus, message: String?): String = when {
        live -> "Live from the OBD adapter"
        message != null -> message
        status == ObdStatus.Idle -> "No OBD adapter connected"
        else -> "OBD adapter: ${status.name.lowercase()}…"
    }
    fun kw(v: Double?) = v?.let { "%.1f kW".format(it) } ?: "–"
    fun v(v: Double?, decimals: Int) = v?.let { "%.${decimals}f V".format(it) } ?: "–"
    fun a(v: Double?) = v?.let { "%.0f A".format(it) } ?: "–"
    fun c(v: Double?) = v?.let { "%.0f °C".format(it) } ?: "–"
    fun mv(spreadV: Double?) = spreadV?.let { "%.0f mV".format(it * 1000) } ?: "–"
    fun pct(v: Double?) = v?.let { "%.1f %%".format(it) } ?: "–"
    fun limit(a: Double?, kw: Double?) = when {
        a == null -> "–"
        kw == null -> "%.0f A".format(a)
        else -> "≈%.0f kW".format(kw)   // amps × the present pack voltage: an estimate
    }
    fun kohm(v: Double?) = v?.let { if (it >= 1000) "%.1f MΩ".format(it / 1000) else "%.0f kΩ".format(it) } ?: "–"
    /** How old the last reading is; [now] moves in steps, so a reading can be a little newer than it. */
    fun age(at: Long, now: Long): String = if (at <= 0) "never" else ((now - at) / 1000).let { when {
        it < 6 -> "just now"
        it < 90 -> "$it s ago"
        it < 90 * 60 -> "${it / 60} min ago"
        it < 48 * 3600 -> "${it / 3600} h ago"
        else -> "${it / 86_400} days ago"
    } }
    fun odometer(km: Double?, u: org.oceanlive.nova.cluster.Units) = km?.let { "%,.0f ${u.distance}".format(u.distance(it)) } ?: "–"
    fun speed(kmh: Double?, u: org.oceanlive.nova.cluster.Units) = kmh?.let { "%.0f ${u.speed}".format(u.speed(it)) } ?: "–"
    /** Cell spread: under 30 mV is normal, 30–80 worth watching, over 80 worth a look. */
    fun spreadLevel(spreadV: Double?): Int = when { spreadV == null -> 0; spreadV * 1000 < 30 -> 0; spreadV * 1000 <= 80 -> 1; else -> 2 }
    @Composable
    fun spreadColor(spreadV: Double?) = when (spreadLevel(spreadV)) { 2 -> NovaColors.Warn; else -> NovaColors.Ink }
}

@Suppress("unused")
private fun previewSnapshot() = Snapshot(soc = 72.0, packV = 398.0, packA = -12.0, cellMax = 3.912, cellMin = 3.897)
