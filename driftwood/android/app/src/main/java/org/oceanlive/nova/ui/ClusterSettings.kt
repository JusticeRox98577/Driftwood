package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.Prefs
import org.oceanlive.nova.cluster.ClusterConfig
import org.oceanlive.nova.cluster.ClusterDemo
import org.oceanlive.nova.cluster.ClusterDisplay
import org.oceanlive.nova.cluster.ClusterLayout
import org.oceanlive.nova.cluster.ClusterPlaces
import org.oceanlive.nova.cluster.ClusterSettings
import org.oceanlive.nova.cluster.RoadUse
import org.oceanlive.nova.cluster.Telltale
import org.oceanlive.nova.cluster.Telltales
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.nav.NavAccess
import org.oceanlive.nova.nav.NavNotifications
import org.oceanlive.nova.ui.kit.FilterChip
import org.oceanlive.nova.ui.kit.OutlinedButton

/**
 * Settings, Driver display: Nova on the cluster or not, units, turn-by-turn access, a preview on this
 * screen, and the warning lights (optional ones switchable; the safety floor locked on).
 */
@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
fun DriverDisplaySettings(prefs: Prefs) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { ClusterConfig.load(context); NavNotifications.checkAccess(context) }
    val present by ClusterDisplay.present.collectAsState()
    val settings by ClusterConfig.settings.collectAsState()
    var on by remember { mutableStateOf(prefs.clusterOn) }

    Group("Driver display") {
        SettingSwitch("Show Driftwood on driver display", present?.let { "Driver display connected (${it.width} x ${it.height})." }
            ?: "No driver display connected. With Driftwood Harbor's second video card the car's own cluster shows until Driftwood takes over.",
            on, { on = it; prefs.clusterOn = it; ClusterDisplay.refresh(context) }, line = if (present != null) "Connected" else "No driver display connected")
        // A box with several extra screens.
        val displays by ClusterDisplay.all.collectAsState()
        if (displays.size > 1) {
            var chosen by remember(present) { mutableStateOf(prefs.clusterDisplay) }
            SettingPick("Which screen is the driver display", listOf("Automatic") + displays.map { d -> "#${d.id} ${d.name} ${d.width}x${d.height}" }, if (chosen < 0) 0 else displays.indexOfFirst { it.id == chosen } + 1,
                Modifier.padding(top = 12.dp), lay = ChoiceRow.FLOW) { i ->
                val d = displays.getOrNull(i - 1)
                chosen = d?.id ?: -1; ClusterDisplay.use(context, d)
            }
            SettingStatus("The car's own warning lights must stay visible on the driver display. If Driftwood covers them, pick the other screen or turn this off.",
                Modifier.padding(top = 6.dp), NovaColors.Warn, NovaType.Body)
        }
        // only what the box in this car can do today
        val live by org.oceanlive.nova.Hub.state.collectAsState()
        val missing = remember(live.linkUp, live.supervisorVersion) { RoadUse.missing(version = org.oceanlive.nova.Hub.box.supervisorVersion) }
        SettingNote((if (missing.box) "" else "If Driftwood ever stops drawing the driver display, the box switches it back to the car's own by itself. ") +
            "The driver display never shows video or other apps; only the reverse camera, in R.", Modifier.padding(top = 8.dp))
        LayoutPick(ClusterLayout.of(settings.layout, Stock.on), settings) { ClusterConfig.setLayout(context, it) }
        RoadNote(missing)
        SettingPick("Units", Units.entries.map { u -> if (Stock.on) (if (u == Units.MI) "Miles" else "Kilometres") else if (u == Units.MI) "Miles (mph, Wh/mi)" else "Kilometres (km/h, Wh/km)" },
            settings.units.ordinal, stockOnly = true, modifier = Modifier.padding(top = 12.dp)) { ClusterConfig.setUnits(context, Units.entries[it]) }
        NavAccessRow("Turn-by-turn", "The next turn from Google Maps or Waze shows while they navigate.",
            "Shows the next turn from Google Maps or Waze. Driftwood needs notification access to read their directions.")
        Row(Modifier.padding(top = 12.dp)) {
            OutlinedButton(onClick = { ClusterDisplay.preview(context) }) { Text("Preview driver display on this screen") }
        }

        SettingTitle("Warning lights", Modifier.padding(top = 18.dp, bottom = 4.dp), 20.sp, line = "Safety lights can't be switched off, moved or covered")
        SettingNote("Lights you switch off here stay off on the driver display. Safety lights can't be switched off.")
        for (t in Telltale.entries) LightRow(t, Telltales.enabled(t, settings.disabledLights)) { ClusterConfig.setLight(context, t, it) }
    }
}

/** The layouts, each as a small picture of itself with the Demo's numbers. Speed, gear and lights are in all of them. */
@Composable
internal fun LayoutPick(chosen: ClusterLayout, settings: ClusterSettings, onPick: (ClusterLayout) -> Unit) {
    SettingTitle("Layout", Modifier.padding(top = 18.dp, bottom = 6.dp), line = "Speed, gear, battery and warning lights stay in every one")
    if (!Stock.on) SettingNote("Speed, gear, battery and warning lights stay in every one.", Modifier.padding(bottom = 10.dp))
    val rhd by org.oceanlive.nova.icc.DriveSide.flow(LocalContext.current).collectAsState()
    BoxWithConstraints(Modifier.padding(top = if (Stock.on) 20.dp else 0.dp)) {
        // the display is more than five times as wide as high: one under the other, else nothing in them can be seen
        val gap = 16.dp
        val w = minOf(maxWidth, 780.dp)
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            for (l in ClusterLayout.offered(Stock.on)) LayoutCard(l, l == chosen, settings, rhd == true, Modifier.width(w)) { onPick(l) }
        }
    }
}

@Composable
private fun LayoutCard(l: ClusterLayout, on: Boolean, settings: ClusterSettings, rhd: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val ink = BoardInk.of(LocalNovaLook.current)
    val shape = RoundedCornerShape(20.dp)
    Column(modifier.background(if (Stock.on) Stock.colours.ground else NovaColors.Glass, shape)
        .then(if (on) Modifier.border(4.dp, ink.on, shape) else Modifier)
        .press(onClick = onClick).semantics { selected = on; role = Role.RadioButton }.padding(14.dp)) {
        val view = remember(settings) { ClusterDemo.still(settings) }
        // as wide as the car's own display is
        Box(Modifier.fillMaxWidth().aspectRatio(ClusterPlaces.FLAT_W / ClusterPlaces.FLAT_H).clip(RoundedCornerShape(10.dp)).clearAndSetSemantics { }) {
            ClusterScreen(view, NoCamera, x = ClusterExtras(l, ClusterDemo.trip(ClusterDemo.TURN, LocalNow.current?.time ?: System.currentTimeMillis(), settings.units), ClusterDemoSong, rhd, drawnMap = true))
        }
        Text(l.title, Modifier.padding(top = 12.dp), color = NovaColors.Ink, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 22.sp)
        Text(l.line, color = NovaColors.Muted, fontFamily = Body, fontSize = 18.sp)
    }
}

/** For the small previews: they never show reverse. */
private object NoCamera : org.oceanlive.nova.cluster.ReverseCameraSource {
    override val status = kotlinx.coroutines.flow.MutableStateFlow(org.oceanlive.nova.cluster.CameraStatus.OFF)
    @Composable override fun Feed(modifier: Modifier) {}
}

/** Why Driftwood isn't the driver display on the road yet, and what that is about (cluster/RoadUse.kt). */
@Composable
internal fun RoadNote(missing: RoadUse.Missing = remember { RoadUse.missing() }) {
    if (missing.none) return
    val things = missing.numbers.size + missing.lamps.size
    SettingTitle("Not for the road yet", Modifier.padding(top = 18.dp), line = "In Park, in the Demo and as a preview only")
    if (missing.box) SettingStatus("This box can't switch back to the car's own display yet. Use it in Park only.", Modifier.padding(top = 4.dp), NovaColors.Warn, NovaType.Body)
    if (things == 0) return
    SettingStatus((if (things == 1) "Driftwood can't read one thing on this car" else "Driftwood can't read $things things on this car") + " that a driver display must show.", Modifier.padding(top = 4.dp), NovaColors.Muted, NovaType.Body)
    for ((what, list) in listOf("Numbers" to missing.numbers, "Lights" to missing.lamps)) if (list.isNotEmpty())
        SettingStatus("$what: " + list.joinToString(", ") { if (it.getOrNull(1)?.isUpperCase() == true) it else it.replaceFirstChar(Char::lowercase) } + ".", Modifier.padding(top = 6.dp), NovaColors.Muted, NovaType.Body)
}

/** Notification access for Maps' and Waze's directions (nav/NavGuidance.kt): what it does, and Allow until it is given. */
@Composable
private fun NavAccessRow(title: String, given: String, ask: String) {
    val context = LocalContext.current
    val access by NavNotifications.access.collectAsState()
    if (Stock.on) {
        StockSetting(title, if (access == NavAccess.GRANTED) "Allowed. $given" else ask.substringBefore(". "),
            if (access == NavAccess.GRANTED) null else ({ StockButton("Allow") { NavNotifications.askForAccess(context) } }))
        return
    }
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f)) {
            RowTitle(title, fontSize = 20.sp)
            Text(
                if (access == NavAccess.GRANTED) "Allowed. $given"
                else "$ask With it, quick settings also lists the notifications of your other apps (on the car only; Settings, Quick settings).",
                color = NovaColors.Muted, fontSize = NovaType.Secondary,
            )
        }
        if (access != NavAccess.GRANTED) OutlinedButton(onClick = { NavNotifications.askForAccess(context) }) { Text("Allow") }
    }
}

/**
 * Settings, Driver display on the Ocean's ICC (no Nova hardware): the units Nova's directions use, and Nova's
 * directions on the car's own driver display.
 */
@Composable
fun IccDriverDisplaySettings(prefs: Prefs, dev: Boolean) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { ClusterConfig.load(context) }
    val settings by ClusterConfig.settings.collectAsState()
    Group("Driver display") {
        SettingNote("The car draws this display itself. Driftwood can add its directions to it, nothing else.")
        IccClusterNavRows(prefs, dev)
        OnFirst(StockFirst.UNITS) {
            SettingPick("Units", Units.entries.map { if (it == Units.MI) "Miles and feet" else "Kilometres and metres" }, settings.units.ordinal, stockOnly = true, modifier = Modifier.padding(top = 12.dp)) {
                ClusterConfig.setUnits(context, Units.entries[it])
            }
        }
        // not on the driver display here: what Driftwood does while another app guides (NavSession.say)
        NavAccessRow("Google Maps and Waze", "While they guide, Driftwood's voice stays quiet.",
            "Lets Driftwood's voice stay quiet while they guide. Driftwood needs notification access to read their directions.")
    }
}

/**
 * The switch for Nova's turn-by-turn on the car's own driver display (icc/IccClusterNav.kt), its status line and,
 * with Developer options on, the car-test switches for the turn codes.
 */
@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
fun IccClusterNavRows(prefs: Prefs, dev: Boolean) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { org.oceanlive.nova.icc.IccClusterNav.init(context) }
    var on by remember { mutableStateOf(prefs.iccClusterNav) }
    val status by org.oceanlive.nova.icc.IccClusterNav.status.collectAsState()
    val now = if (on) status.line else org.oceanlive.nova.icc.ClusterNavStatus.OFF.line
    OnFirst(StockFirst.DIRECTIONS) { SettingSwitch("Directions on the car's driver display", now, on, { on = it; org.oceanlive.nova.icc.IccClusterNav.setEnabled(context, it) }, Modifier.padding(top = 12.dp),
        line = "Shows your next turn behind the wheel", stockTitle = "Directions") }
    if (Stock.on && on) SettingStatus(now)
    SettingNote("Driftwood shows its directions on the driver display only while a Driftwood trip is running. CarPlay (CoastPlay) and the " +
        "car's own navigation take priority. If CarPlay guides at the same time as a Driftwood trip, end one of them or " +
        "turn this off.", Modifier.padding(top = 6.dp))
    if (dev) {
        var o by remember { mutableStateOf(org.oceanlive.nova.icc.IccClusterNav.options) }
        fun set(n: org.oceanlive.nova.nav.guide.ClusterTurnMap.Options) { o = n; org.oceanlive.nova.icc.IccClusterNav.setOptions(context, n) }
        SettingTitle("Car test: turn codes", Modifier.padding(top = 10.dp))
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = o.swapUTurn, onClick = { set(o.copy(swapUTurn = !o.swapUTurn)) }, label = { Text("Swap U-turn 25/26") })
            FilterChip(selected = o.swapRoundabout, onClick = { set(o.copy(swapRoundabout = !o.swapRoundabout)) }, label = { Text("Other roundabout direction") })
            FilterChip(selected = o.offRampCodes, onClick = { set(o.copy(offRampCodes = !o.offRampCodes)) }, label = { Text("Exits as 27/28") })
        }
    }
}

/** A light on its own dark ground: its colour is made for that, not for a white page. */
@Composable
private fun LampTile(t: Telltale, size: androidx.compose.ui.unit.Dp) =
    Box(Modifier.background(LampGround, RoundedCornerShape(10.dp)).padding(6.dp)) { TelltaleIcon(t, size, glow = false) }

@Composable
private fun LightRow(t: Telltale, enabled: Boolean, onChange: (Boolean) -> Unit) {
    if (Stock.on) {
        StockListRow(t.label, if (t.mandatory) "Required for safety" else null, { LampTile(t, 34.dp) }) {
            NovaSwitch(t.mandatory || enabled, onChange, Modifier.semantics { if (t.mandatory) contentDescription = "${t.label}: required for safety, always on" }, !t.mandatory)
        }
        return
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        LampTile(t, 28.dp)
        Column(Modifier.weight(1f)) {
            RowTitle(t.label, fontSize = NovaType.Body)
            if (t.mandatory) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(NovaIcon.LOCK, NovaColors.Muted, 14.dp)
                Text("Required for safety", color = NovaColors.Muted, fontSize = NovaType.Secondary)
            }
        }
        // Mandatory lights: a locked, always-on switch (cluster/Telltales.kt MANDATORY).
        NovaSwitch(
            checked = t.mandatory || enabled, enabled = !t.mandatory, onCheckedChange = onChange,
            modifier = Modifier.semantics { if (t.mandatory) contentDescription = "${t.label}: required for safety, always on" },
        )
    }
}
