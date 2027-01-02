package org.oceanlive.nova.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.BuildConfigInfo
import org.oceanlive.nova.CarFeed
import org.oceanlive.nova.CarMerger
import org.oceanlive.nova.CarSource
import org.oceanlive.nova.FieldSource
import org.oceanlive.nova.Source
import org.oceanlive.nova.obd.Obd
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Why
import kotlin.math.roundToInt
import androidx.compose.ui.layout.layout

private const val TIRE_LOW_PSI = 36.0
private fun psi(kPa: Double?) = kPa?.let { it * 0.145038 }

/** One health line. [viaObd]: in the "Both" mode, read from the OBD adapter (shown as a small "via OBD" tag). */
private data class Line(val label: String, val value: String, val color: Color, val viaObd: Boolean = false, val live: Boolean = false)

private fun health(s: NovaState, sig: Map<String, Double>, appVersion: String, hardware: Boolean, source: Source, sourceLabel: String,
                   from: Map<String, FieldSource> = emptyMap(), units: org.oceanlive.nova.cluster.Units, shown: OpenShown? = null, doors: String? = null): List<Line> {
    val v12 = s.status?.v12mV?.takeIf { it > 0 }
    fun via(vararg keys: String) = keys.any { CarFeed.viaObd(from, it) }
    // In the "Both" mode the adapter's extra lines show while it reads them.
    val both = source == Source.HEAD_UNIT_OBD
    val tires = listOf(CarKeys.TIRE_FL, CarKeys.TIRE_FR, CarKeys.TIRE_RL, CarKeys.TIRE_RR).mapNotNull { psi(sig[it]) }
    // The OBD adapter has no gear, ignition, tires or locks: those lines are left out rather than shown as dashes.
    val obd = source == Source.OBD
    return listOfNotNull(
        Line("12 V battery", volts(v12), when { v12 == null -> NovaColors.Dim; v12 < 11500 -> NovaColors.Bad; v12 < 11900 -> NovaColors.Warn; else -> NovaColors.Good },
            via(CarMerger.V12)),
        // An unknown gear (no proof of Park, e.g. the Car API's ambiguous 0 while standing) says so, never "N" or "P"
        if (obd) null else Line("Gear", s.vehicle?.gear?.let { if (it == Gear.UNKNOWN) "Unknown" else it.letter } ?: "–",
            if (s.vehicle?.gear == Gear.R) NovaColors.Warn else if (s.vehicle == null || s.vehicle?.gear == Gear.UNKNOWN) NovaColors.Dim else NovaColors.Good),
        if (obd) Line("Car", when (sig[CarKeys.DRIVE_STATE]) { 0.0 -> "Parked"; 1.0 -> "Driving"; 2.0 -> "Charging"; else -> "–" },
            if (sig[CarKeys.DRIVE_STATE] == null) NovaColors.Dim else NovaColors.Good)
        else Line("Car", when (s.vehicle?.ignition) { true -> "On"; false -> "Off"; null -> "–" }, if (s.vehicle == null) NovaColors.Dim else NovaColors.Good),
        Line("HV battery", sig[CarKeys.SOC]?.let { "${it.roundToInt()}%" + (sig[CarKeys.HV_TEMP]?.let { t -> " · ${t.roundToInt()}°C" } ?: "") } ?: "–",
            if (sig[CarKeys.SOC] == null) NovaColors.Dim else NovaColors.Good, via(CarKeys.SOC)),   // the tag follows the battery %
        // Battery power: the pack's, so in the "Both" mode only from the adapter (the head unit's is a latched charge rate).
        if (obd || (both && via(CarKeys.POWER_KW))) Line("Battery power", sig[CarKeys.POWER_KW]?.let { "%.1f kW".format(it) } ?: "–",
            if (sig[CarKeys.POWER_KW] == null) NovaColors.Dim else NovaColors.Good, via(CarKeys.POWER_KW), live = true) else null,
        // Odometer: in the "Both" mode only when the adapter has to give it (hidden with the car's own data, as before).
        if (obd || (both && via(CarKeys.ODOMETER_KM))) Line("Odometer", sig[CarKeys.ODOMETER_KM]?.let { "${units.distance(it).roundToInt()} ${units.distance}" } ?: "–",
            if (sig[CarKeys.ODOMETER_KM] == null) NovaColors.Dim else NovaColors.Good, via(CarKeys.ODOMETER_KM)) else null,
        // The Ocean's TPMS works from the ABS wheel speeds, with no pressures: only its warning, on or off. Never "OK"
        // before the car said so (no log access yet, or no link: nothing would arrive with the warning lit either).
        if (shown != null && shown.tires != "–") Line(org.oceanlive.nova.OwnerPreview.guess("Tires", shown.wheelSettled), shown.tires, if (shown.wheels.isNotEmpty() || shown.tires == TireText.CHECK) NovaColors.Warn else NovaColors.Good)
        else if (tires.isEmpty()) {
            if (obd) null else when (TireText.warning(sig, s.linkUp)) {
                true -> Line("Tires", TireText.CHECK, NovaColors.Warn)
                false -> Line("Tires", "OK", NovaColors.Good)
                null -> Line("Tires", "–", NovaColors.Dim)
            }
        } else if (sig[org.oceanlive.nova.icc.HeadUnit.TIRE_WARNING] == 1.0) Line("Tires", TireText.CHECK, NovaColors.Warn)
        else Line("Tires", if (tires.size < 4) "–" else if (tires.any { it < TIRE_LOW_PSI }) "Check pressure" else "OK",
            if (tires.size < 4) NovaColors.Dim else if (tires.any { it < TIRE_LOW_PSI }) NovaColors.Warn else NovaColors.Good),
        if (doors != null && sig[CarKeys.LOCKED] == null) Line("Doors", doors, NovaColors.Good)
        else if (obd && sig[CarKeys.LOCKED] == null) null else Line("Doors", when (sig[CarKeys.LOCKED]) { 1.0 -> "Locked"; 0.0 -> "Unlocked"; else -> "–" },
            if (sig[CarKeys.LOCKED] == null) NovaColors.Dim else NovaColors.Good, via(CarKeys.LOCKED)),
        if (hardware) Line("Driftwood link", if (s.linkUp) "Connected" else "Not connected", if (s.linkUp) NovaColors.Good else NovaColors.Warn)
        else Line("Car data", sourceLabel, if (source == Source.DEMO) NovaColors.Cyan else if (s.linkUp) NovaColors.Good else NovaColors.Warn),
        if (hardware) Line("Screen", when (s.status?.why) { null -> "–"; Why.NONE -> "Driftwood"; else -> "Factory" }, if (s.status == null) NovaColors.Dim else NovaColors.Good) else null,
        Line("Driftwood app", appVersion, NovaColors.Good),
    )
}

/** The doors in a few words, from the car's own readings. Pure, so tested. */
internal object CarDoors {
    private val DOORS = org.oceanlive.nova.icc.OpenParts.Part.entries.filter { it.kind == org.oceanlive.nova.icc.OpenParts.Kind.DOOR }
    const val LOCK = "FISKER_BUS1_BCM_CENLOCKSWTSTS"

    /** "Closed · Locked", "Driver's door open · Unlocked"; what isn't read is left out, null: nothing is. */
    fun words(raw: (String) -> String?): String? {
        fun code(prop: String) = raw(prop)?.trim()?.toDoubleOrNull()
        val said = DOORS.associateWith { code(it.prop) }
        val open = said.filterValues { it == 1.0 }.keys.toList()
        val shut = when { open.isNotEmpty() -> org.oceanlive.nova.icc.OpenParts.opened(open, emptyMap()); said.values.all { it == 0.0 } -> Lang.t("Closed"); else -> null }
        val lock = when (code(LOCK)) { 0.0 -> Lang.t("Locked"); 1.0 -> Lang.t("Unlocked"); else -> null }
        return listOfNotNull(shut, lock).joinToString(" · ").ifEmpty { null }
    }
}

/** What the car says about its tires, for the health list and the car drawing. Pure, so tested. */
internal object TireText {
    const val CHECK = "Check tires"
    const val OK = "Tires OK"
    private val PRESSURES = listOf(CarKeys.TIRE_FL, CarKeys.TIRE_FR, CarKeys.TIRE_RL, CarKeys.TIRE_RR)

    /** Whether a tire's measured pressure is low; one that isn't measured isn't. */
    fun low(kPa: Double?): Boolean = psi(kPa)?.let { it < TIRE_LOW_PSI } == true

    /** Whether a source reports tire pressures (the demo car does; the Ocean's own TPMS has none). */
    fun hasPressures(sig: Map<String, Double>): Boolean = PRESSURES.any { it in sig }

    /** The car's tire warning: on, off, or null when it hasn't said (or nothing is connected to hear it). */
    fun warning(sig: Map<String, Double>, linkUp: Boolean): Boolean? = when (sig[org.oceanlive.nova.icc.HeadUnit.TIRE_WARNING]) {
        1.0 -> true
        0.0 -> if (linkUp) false else null
        else -> null
    }

    /** The words on the car drawing: the car's warning first, then its pressures; null when it reports neither. */
    fun onCar(sig: Map<String, Double>): String? = when {
        sig[org.oceanlive.nova.icc.HeadUnit.TIRE_WARNING] == 1.0 -> CHECK
        !hasPressures(sig) -> null
        PRESSURES.any { k -> low(sig[k]) } -> CHECK
        else -> OK
    }
}

private fun headline(s: NovaState, sig: Map<String, Double>, shown: OpenShown? = null, found: org.oceanlive.nova.car.CarHealth.Result? = null): String {
    val v12 = s.status?.v12mV?.takeIf { it > 0 }
    val tires = listOf(CarKeys.TIRE_FL, CarKeys.TIRE_FR, CarKeys.TIRE_RL, CarKeys.TIRE_RR).mapNotNull { psi(sig[it]) }
    return when {
        !s.linkUp -> "Waiting for the car"
        v12 != null && v12 < 11500 -> "12 V battery is low"
        shown?.wheelWords != null -> shown.wheelWords!!
        tires.any { it < TIRE_LOW_PSI } || sig[org.oceanlive.nova.icc.HeadUnit.TIRE_WARNING] == 1.0 -> "A tire is low"
        found != null && found.found.size + found.unclear.size > 0 -> HealthText.summary(found)
        else -> "Everything looks good"
    }
}

/**
 * Car, Controls (design canvas RCar.dc.html): the car drawing on a sky-to-sand panel with its controls as big chips on
 * it (windows, locks, battery, tires, the screen switch); on the right the cabin temperature and climate buttons, the
 * battery, and the car's health list. Battery, Climate and Status are the space's other segments.
 */
@Composable
fun CarScreen() {
    // its health is a page of its own; on Stock ui/StockMore.kt opens it
    var healthOpen by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val asked by org.oceanlive.nova.voice.VoiceNav.pending.collectAsState()
    androidx.compose.runtime.LaunchedEffect(asked) {
        asked?.takeIf { !Stock.on && it.tab == Tab.CAR && it.page == StockMore.HEALTH && org.oceanlive.nova.voice.VoiceNav.fresh(it) }?.let { healthOpen = true; org.oceanlive.nova.voice.VoiceNav.pendingTaken(it.id) }
    }
    if (healthOpen && !Stock.on) { CarHealthWhole { healthOpen = false }; return }
    val s by Hub.state.collectAsState()
    val sig = rememberCarSignals()      // with the car's live battery %, range and outside temperature (LiveCar.kt)
    val live = rememberLiveCar()        // the car's own readings through the VHAL bridge (empty on other cars)
    val source by CarSource.current.collectAsState()
    val obd by Obd.state.collectAsState()
    val hardware = LocalHardware.current
    val context = LocalContext.current
    val version = remember { BuildConfigInfo.version(context) }
    val units = org.oceanlive.nova.cluster.ClusterConfig.settings.collectAsState().value.units
    // Short value for the list (the header says more): "OBD adapter" / "Demo car", the dot shows connected or not.
    val from by CarFeed.from.collectAsState()
    val obdLive = obd.status == org.oceanlive.nova.obd.ObdStatus.Live
    val sourceLabel = when {
        source == Source.OBD && !obdLive -> "Not connected"
        source == Source.HEAD_UNIT_OBD && !obdLive -> "Car (OBD not connected)"
        else -> CarSource.name(source)
    }
    // what is open and which tire the car means, read more often while this page is in front (ui/OpenCar.kt)
    WatchOpen()
    val shown = rememberOpen()
    val lines = health(s, sig, version, hardware, source, sourceLabel, from, units, shown, CarDoors.words { live[it]?.raw })
    val round by org.oceanlive.nova.car.HealthWatch.engine.last.collectAsState()
    val headline = headline(s, sig, shown, (healthPreview ?: round)?.result)
    // The tire row only when a source reports pressures (the demo car does; the Ocean's ABS-based TPMS has none).
    val showTires = TireText.hasPressures(sig)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val landscape = maxWidth > maxHeight
        val cards: @Composable (Modifier) -> Unit = { m ->
            Column(m.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                // Stock: Climate has its own key, with the car's own readings; the number here is the one Driftwood keeps
                if (!Stock.on) ClimateBox(live)
                BatteryBox(sig, s.status?.v12mV)
                // the car's own windows (% open) and doors, then every live reading (only with the VHAL bridge)
                WindowsDoorsCard(live, shown)
                // the car's side cameras on Driftwood's own page (ICC with a bridge; hidden elsewhere)
                if (LocalPlatform.current == org.oceanlive.nova.Platform.ICC && !hardware) CamerasCard()
                // the steering column's electric adjust (ICC with the VHAL bridge only; hidden elsewhere)
                if (LocalPlatform.current == org.oceanlive.nova.Platform.ICC && !hardware) SteeringWheelCard()
                HealthBox(headline, lines)
                if (!Stock.on && LocalPlatform.current == org.oceanlive.nova.Platform.ICC && !hardware) CarHealthCard { healthOpen = true }
                LiveCarDataCard(live)
            }
        }
        // Narrow landscape screens (1024 x 600, 800 x 480): a narrower column so the car keeps its room.
        val side = (maxWidth * .36f).coerceIn(280.dp, 400.dp)
        if (landscape) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            CarStage(s, sig, showTires, Modifier.weight(1f).fillMaxHeight(), headline, shown)
            cards(Modifier.width(side).fillMaxHeight())
        } else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            // (on OV Oops the car stands over the page already: a smaller one here)
            CarStage(s, sig, showTires, Modifier.weight(if (LocalStockFrame.current?.carPicture == true) .6f else 1f).fillMaxWidth(), headline, shown)
            cards(Modifier.weight(1f).fillMaxWidth())
        }
    }
}

/** A card on the right of Car: white on Driftwood by day, the look's card elsewhere. */
@Composable
internal fun SideCard(title: String, modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().glass(rounded(28.dp)).padding(horizontal = 22.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Secondary, color = NovaColors.Muted,
            modifier = Modifier.semantics { heading() })
        content()
    }
}

/** The cabin temperature with big − and +, then the climate strip's buttons on the Ocean's screen (icc/ClimateStrip.kt). */
@Composable
private fun ClimateBox(live: Map<String, org.oceanlive.nova.icc.LiveCarData.Value> = emptyMap()) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val set by CabinTemp.flow(context).collectAsState()
    val f = cabinFahrenheit()
    val icc = LocalPlatform.current == org.oceanlive.nova.Platform.ICC && !LocalHardware.current
    // in the car itself: what the car is set to, stepped as on the Climate tab, never the number Driftwood keeps
    val car = if (icc && !androidx.compose.ui.platform.LocalInspectionMode.current) LiveText.driverSet(live, f) else null
    var msg by remember { androidx.compose.runtime.mutableStateOf("") }
    // a press on Fisker's strip only while Driftwood's own window isn't up: on that one the same spot is another control
    fun fiskers() = org.oceanlive.nova.icc.ClimateBar.tapFiskers(org.oceanlive.nova.icc.ClimateOverlay.shown.value,
        org.oceanlive.nova.icc.ClimateOverlay.decision(context).shown, org.oceanlive.nova.icc.VhalBridge.availableCached())
    fun press(b: org.oceanlive.nova.icc.ClimateStrip.Button, c: org.oceanlive.nova.icc.ClimateControl.Control) {
        msg = ""
        if (fiskers()) org.oceanlive.nova.icc.ClimateStrip.press(b) { e -> msg = e }
        else org.oceanlive.nova.icc.ClimateActions.send(c, 1) { r -> msg = (r as? org.oceanlive.nova.icc.VhalBridge.Result.Err)?.message.orEmpty() }
    }
    SideCard("Climate") {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            for (up in listOf(false, true)) {
                if (up) Text(car ?: CabinTemp.text(set, f), fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 48.sp, color = NovaColors.Ink,
                    modifier = Modifier.semantics { contentDescription = car?.let { "Driver temperature $it" } ?: CabinTemp.spoken(set, f) })
                val cool = !up
                Box(Modifier.size(64.dp).press {
                    if (car != null) { org.oceanlive.nova.icc.CarButtonsRunner.temp(true, if (up) 1 else -1); return@press }
                    CabinTemp.set(context, CabinTemp.step(set, up, f))
                    if (!CabinTemp.canSend) toast("Saved. The car's own buttons set the temperature until Driftwood Harbor")
                }.background(if (LocalNovaLook.current.scenery && LocalNovaLook.current.palette.light) (if (cool) Color(0xFFE2F5F9) else Color(0xFFFFE7B8)) else NovaColors.haze(0x1F), CircleShape)
                    .semantics { contentDescription = if (cool) "Cooler" else "Warmer" }, contentAlignment = Alignment.Center) {
                    Text(if (cool) "−" else "+", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 30.sp,
                        color = if (LocalNovaLook.current.scenery && LocalNovaLook.current.palette.light) (if (cool) DEEP_SEA else Color(0xFF8A5300)) else NovaColors.Ink)
                }
            }
        }
        // what the car itself reports (outside, the set temperatures), with the VHAL bridge
        LiveText.climateLine(live, f)?.let { Text(it, fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Ink) }
        if (icc) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for ((b, c) in listOf(
                        org.oceanlive.nova.icc.ClimateStrip.Button.AC to org.oceanlive.nova.icc.ClimateControl.Control.AC,
                        org.oceanlive.nova.icc.ClimateStrip.Button.FRONT_DEFROST to org.oceanlive.nova.icc.ClimateControl.Control.FRONT_DEFROST,
                        org.oceanlive.nova.icc.ClimateStrip.Button.REAR_DEFROST to org.oceanlive.nova.icc.ClimateControl.Control.REAR_DEFROST)) {
                    Box(Modifier.weight(1f).height(60.dp).press { press(b, c) }
                        .background(NovaColors.haze(0x14), rounded(20.dp)), contentAlignment = Alignment.Center) {
                        Text(b.label.replace(" defrost", " heat"), fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Label,
                            color = NovaColors.Ink, maxLines = 1)
                    }
                }
            }
            if (msg.isNotEmpty()) Text("Couldn't press: $msg", fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Warn)
        }
        Text(if (icc) "Fan: the car's buttons below the screen, or the Climate tab."
            else "Fan and modes from Driftwood come with Driftwood Harbor.", fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
    }
}

/** The battery: the charge big, the range, a bar, and the 12 V. A tap opens Battery. */
@Composable
private fun BatteryBox(sig: Map<String, Double>, hubMv: Int?) {
    val openTab = LocalOpenTab.current
    val tabs = LocalTabs.current
    val v12 by org.oceanlive.nova.car.Battery12VGuard.state.collectAsState()
    val soc = sig[CarKeys.SOC]
    val metric = org.oceanlive.nova.cluster.ClusterConfig.settings.collectAsState().value.units == org.oceanlive.nova.cluster.Units.KM
    SideCard("Battery", Modifier.press(enabled = Tab.BATTERY in tabs) { openTab(Tab.BATTERY) }) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(soc?.let { "${it.roundToInt()}%" } ?: "–", fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 38.sp, color = NovaColors.Ink)
            sig[CarKeys.RANGE_KM]?.let { Text(if (metric) "${it.roundToInt()} km" else "${(it * 0.621371).roundToInt()} mi", fontFamily = Body,
                fontSize = NovaType.Body, color = NovaColors.Ink, modifier = Modifier.padding(bottom = 6.dp)) }
        }
        val look = LocalNovaLook.current
        Box(Modifier.fillMaxWidth().height(14.dp).background(if (look.scenery && look.palette.light) Color(0xFFE8EFE9) else NovaColors.haze(0x1F), CircleShape)) {
            Box(Modifier.fillMaxWidth(((soc ?: 0.0) / 100).toFloat().coerceIn(0f, 1f)).height(14.dp)
                .background(if (sig[CarKeys.CHARGING] == 1.0) NovaColors.Good else if (look.scenery) (if (look.palette.light) LAGOON else SEA_FOAM) else NovaColors.Cyan, CircleShape))
        }
        Text(v12Headline(v12, hubMv), fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
    }
}

/** How the car is: the headline and the health list (12 V, gear, tires, doors, the link, this app). */
@Composable
private fun HealthBox(headline: String, lines: List<Line>) {
    val look = LocalNovaLook.current
    Column(Modifier.fillMaxWidth()
        .then(if (look.scenery && look.palette.light) Modifier.background(Color(0xFFEAF6F3), rounded(28.dp)) else Modifier.glass(rounded(28.dp)))
        .padding(horizontal = 22.dp, vertical = 16.dp)) {
        Text(headline, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Lead, color = NovaColors.Ink)
        for ((i, l) in lines.withIndex()) {
            // Stock's own row height: with its few lines the list still reaches down its card
            Row(Modifier.fillMaxWidth().padding(vertical = if (look.stock) 23.dp else 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Dot(l.color)
                Text(l.label, fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted, modifier = Modifier.padding(start = 10.dp).weight(1f))
                if (l.viaObd) ViaObdTag(Modifier.padding(end = 8.dp))
                Text(liveNumbers(l.value, live = l.live), fontFamily = Body, fontWeight = FontWeight.SemiBold,
                    fontSize = NovaType.Body, color = NovaColors.Ink)
            }
            if (i < lines.lastIndex) Box(Modifier.fillMaxWidth().height(1.dp).background(NovaColors.haze(0x12)))
        }
    }
}

/** A control on the car drawing: a 56 dp pill in the brand's button colour, placed at a fraction of the stage. */
@Composable
private fun Hotspot(text: String, spoken: String, modifier: Modifier, on: Boolean = true, icon: NovaIcon? = null, onClick: () -> Unit) {
    val p = LocalNovaLook.current.palette
    val ink = if (on) p.onPrimary else NovaColors.Ink
    Row(modifier.press(onClick = onClick).heightIn(min = 56.dp)
        .background(if (on) p.primary else NovaColors.Glass, PillShape).then(if (on) Modifier else Modifier.edge(2.dp, p.primary, PillShape))
        .semantics { contentDescription = spoken }.padding(horizontal = 20.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        if (icon != null) Icon(icon, ink, 26.dp)
        Text(text, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Label, color = ink, maxLines = 1)
    }
}

@Composable
private fun CarStage(s: NovaState, sig: Map<String, Double>, showTires: Boolean, modifier: Modifier, headline: String, shown: OpenShown? = null) {
    val motion = LocalMotion.current
    val toast = LocalToast.current
    val openTab = LocalOpenTab.current
    val tabs = LocalTabs.current
    val hardware = LocalHardware.current
    // The turn is read only inside the drawing below: a frame of the spin redraws the rings, not the whole stage.
    val spin: androidx.compose.runtime.State<Float> = if (motion) rememberInfiniteTransition(label = "wheels").animateFloat(0f, 360f, infiniteRepeatable(tween(20000, easing = LinearEasing)), label = "wheels")
        else androidx.compose.runtime.remember { androidx.compose.runtime.mutableFloatStateOf(20f) }
    val rear = listOf(psi(sig[CarKeys.TIRE_RL]), psi(sig[CarKeys.TIRE_RR]))
    val front = listOf(psi(sig[CarKeys.TIRE_FL]), psi(sig[CarKeys.TIRE_FR]))
    // seen from the side both wheels of an axle are one; which of them is meant stands in the words
    val meant = shown?.wheels.orEmpty().map { it.name.startsWith("FRONT") }
    fun ringColor(p: List<Double?>) = if (p.any { it != null && it < TIRE_LOW_PSI } || (p === front) in meant) NovaColors.Warn else NovaColors.Cyan
    val look = LocalNovaLook.current
    val shape = rounded(32.dp)
    val windows by org.oceanlive.nova.car.CarControls.windows.collectAsState()
    val wantsNova by Hub.wantsNova.collectAsState()
    Box(modifier.clip(shape)
        .then(if (look.scenery) Modifier.background(androidx.compose.ui.graphics.Brush.verticalGradient(
            if (look.palette.light) listOf(Color(0xFFE2F5F9), Color(0xFFF8EEDB)) else listOf(Color(0xFF0D3B4F), Color(0xFF062A3A))), shape)
            else Modifier.glass(shape))
        .semantics { contentDescription = "Your Ocean: $headline" }) {
        Column(Modifier.fillMaxSize().padding(top = 70.dp, bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            TouchCar(Modifier.fillMaxWidth(.84f), animate = false, onTapCar = { if (Tab.BATTERY in tabs) openTab(Tab.BATTERY) }) { sc ->
                for ((c, color, dir) in listOf(Triple(OceanOutline.rearWheel, ringColor(rear), 1f), Triple(OceanOutline.frontWheel, ringColor(front), -1f))) {
                    rotate(spin.value * dir, pivot = c) {
                        drawCircle(color.copy(alpha = .75f), radius = OceanOutline.WHEEL_R + 18f, center = c,
                            style = Stroke(2.dp.toPx() / sc, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx() / sc, 10.dp.toPx() / sc))))
                    }
                }
            }
            if (showTires) Row(Modifier.fillMaxWidth(.84f).padding(top = 14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                TirePair("Rear", rear)
                TirePair("Front", front)
            }
            // the hint on a panel, never straight on the sky-to-sand ground (brand rule: words on a solid or 92% Shell panel)
            Text(if (hardware) "Tap a window to roll it · drag to turn" else "Tap the car for the battery · drag to turn it",
                fontFamily = Body, color = NovaColors.Muted, fontSize = NovaType.Secondary,
                modifier = Modifier.padding(top = 8.dp)
                    .background(if (look.scenery && look.palette.light) SHELL.copy(alpha = .92f) else NovaColors.Panel, rounded(18.dp))
                    .padding(horizontal = 16.dp, vertical = 8.dp))
        }
        // the controls (the design's hotspots, RCar.dc.html): each at a fraction of the stage over the drawing; on a
        // narrow stage (800 x 480) where they would overlap, a row along the top instead
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val placed = maxWidth >= 640.dp && maxHeight >= 420.dp
            val w = constraints.maxWidth
            val h = constraints.maxHeight
            val edge = with(androidx.compose.ui.platform.LocalDensity.current) { 16.dp.roundToPx() }
            fun at(fx: Float, fy: Float): Modifier = if (!placed) Modifier else Modifier.layout { m, _ ->
                val p = m.measure(androidx.compose.ui.unit.Constraints())
                val x = (fx * w).roundToInt().coerceAtMost(w - p.width - edge).coerceAtLeast(edge)
                val y = (fy * h).roundToInt().coerceAtMost(h - p.height - edge).coerceAtLeast(edge)
                layout(p.width, p.height) { p.place(x, y) }
            }
            val spots: @Composable () -> Unit = {
                val locked = sig[CarKeys.LOCKED]
                if (locked != null) Hotspot(if (locked == 1.0) "Locked" else "Unlocked", "Doors " + if (locked == 1.0) "locked" else "unlocked", at(.06f, .12f), on = locked == 1.0, icon = if (locked == 1.0) NovaIcon.LOCK else NovaIcon.UNLOCK) {
                    toast(if (locked == 1.0) "The car is locked" else "The car is unlocked. Locks from Driftwood come with Driftwood Harbor")
                }
                val cali = windows.values.all { it > .5f }
                if (hardware) Hotspot(if (cali) "Windows down" else "Windows", if (cali) "California Mode on: windows down" else "California Mode: all windows down", at(.40f, .08f), on = cali, icon = NovaIcon.WINDOWS) {
                    org.oceanlive.nova.car.CarControls.california(!cali)
                    toast("California Mode ${if (!cali) "on" else "off"}" + if (org.oceanlive.nova.car.CarControls.canSend) "" else " (preview)")
                }
                if (hardware) Hotspot(if (wantsNova) "Driftwood screen" else "Factory screen", if (wantsNova) "Screen: Driftwood. Tap for the factory screen" else "Screen: factory. Tap for Driftwood", at(.74f, .08f), on = wantsNova) {
                    Hub.setWantsNova(!wantsNova)
                }
                if (Tab.BATTERY in tabs) Hotspot(sig[CarKeys.SOC]?.let { "Battery ${it.roundToInt()}%" } ?: "Battery", "Open Energy", at(.74f, .30f)) { openTab(Tab.BATTERY) }
                // the longer words, with the wheel in them, stand lower: clear of the car's tail
                val wheel = shown?.wheelWords
                val tireText = wheel ?: TireText.onCar(sig)
                if (tireText != null) Hotspot(tireText, tireText, at(.04f, if (wheel != null) .68f else .50f), on = tireText == TireText.OK) {
                    if (Tab.STATUS in tabs) openTab(Tab.STATUS) else toast(tireText)
                }
            }
            if (placed) spots()
            else Row(Modifier.fillMaxWidth().padding(16.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) { spots() }
        }
    }
}

@Composable
private fun TirePair(axle: String, psi: List<Double?>) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for ((side, p) in listOf("left", "right").zip(psi)) {
            val low = p != null && p < TIRE_LOW_PSI
            Column(Modifier.glass(rounded(18.dp), NovaColors.GlassDark).padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text("$axle $side", fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
                Text(p?.let { "${it.roundToInt()} psi" } ?: "– psi", fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 22.sp,
                    color = if (low) NovaColors.Warn else if (p == null) NovaColors.Dim else NovaColors.Ink)
            }
        }
    }
}

/** "via OBD": a value read from the OBD adapter in the "Both" mode (the car's own data didn't have it, or went quiet). */
@Composable
internal fun ViaObdTag(modifier: Modifier = Modifier) {
    Text("via OBD", fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Caption, color = NovaColors.Muted, maxLines = 1,
        modifier = modifier.background(NovaColors.haze(0x1A), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 2.dp))
}
