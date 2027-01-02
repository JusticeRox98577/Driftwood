package org.oceanlive.nova.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.CarProfileModel
import org.oceanlive.nova.icc.CarProfileModel.Profile
import org.oceanlive.nova.icc.CarProfiles
import org.oceanlive.nova.icc.ClimateControl
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.Checkbox
import org.oceanlive.nova.ui.kit.OutlinedButton
import org.oceanlive.nova.ui.kit.SecondButton
import org.oceanlive.nova.ui.kit.TextButton

/**
 * "Driver profiles" on the Climate screen (only with the owner's VHAL bridge): each driver's preferred climate and
 * seat snapshot (icc/CarProfiles.kt). Apply presses climate controls through VhalBridge.writeClimate only; the seat
 * is never moved, its saved position is only compared with the current one.
 */
@Composable
fun CarProfilesSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { CarProfiles.load(context) } }
    val list by CarProfiles.profiles.collectAsState()
    val lastAuto by CarProfiles.lastAuto.collectAsState()
    var seatNow by remember { mutableStateOf(CarProfileModel.Seat()) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<CarProfiles.Report?>(null) }
    var editing by remember { mutableStateOf<ProfileDraft?>(null) }
    var positions by remember { mutableStateOf<Profile?>(null) }
    var deleting by remember { mutableStateOf<Profile?>(null) }

    // the seat's current position, every 10 s while shown (3 reads; display only)
    val seats = list.any { !it.seat.isEmpty }
    WhileShown(seats, positions) {
        while (seats && positions == null) {
            seatNow = withContext(Dispatchers.IO) { CarProfiles.readSeat() }
            delay(bridgeWait(10_000))
        }
    }

    // a guest may put one on, but what the drivers saved stays as it is (it is on their accounts too)
    val guest = org.oceanlive.nova.profile.Profiles.state.collectAsState().value.active == org.oceanlive.nova.profile.Profile.GUEST

    fun saveCurrent() {
        if (busy) return
        busy = true; msg = ""
        scope.launch {
            val cap = withContext(Dispatchers.IO) { CarProfiles.capture() }
            busy = false
            editing = ProfileDraft.fromCapture(cap, "Driver ${list.size + 1}")
        }
    }

    fun apply(p: Profile) {
        if (busy) return
        busy = true; msg = ""; results = null
        scope.launch {
            results = withContext(Dispatchers.IO) { CarProfiles.apply(p) }
            busy = false
        }
    }

    Column(if (Stock.on) modifier else modifier.glass(rounded(24.dp), CardFill).padding(18.dp)) {
        // on Stock the header over the page has its name already, and the page is the box
        if (!Stock.on) Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Driver profiles", fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, color = NovaColors.Ink)
                Text("Each driver's climate and seat position. Applying sets the climate; the seat is never moved.",
                    fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
            }
            if (!guest) Button(enabled = !busy && CarProfileModel.canAdd(list), onClick = ::saveCurrent) {
                Text(if (CarProfileModel.canAdd(list)) "Save current" else "${CarProfileModel.MAX} saved")
            }
        }
        if (list.isEmpty() && Stock.on && !guest) StockBlank(StockPic.CLIMATE, "No driver's climate saved yet", "Set the climate the way you like it, then save it",
            Modifier.padding(top = 10.dp), if (busy) "Reading the car…" else "Save current", ::saveCurrent)
        else if (list.isEmpty()) Text("No profiles yet. Set the climate the way you like it, then Save current.", fontFamily = Body,
            fontSize = NovaType.Secondary, color = NovaColors.Muted, modifier = Modifier.padding(top = 12.dp))
        for (p in list) ProfileRow(p, seatNow, busy, guest, onPositions = { positions = p }, onApply = { apply(p) }, onEdit = { editing = ProfileDraft.from(p) }, onDelete = { deleting = p })
        if (Stock.on && !guest && CarProfileModel.canAdd(list) && list.isNotEmpty()) StockButton("Save current", Modifier.padding(top = 26.dp), enabled = !busy, onClick = ::saveCurrent)
        results?.let { r ->
            Column(Modifier.padding(top = 12.dp)) {
                Text("${r.profile}:", fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body, color = NovaColors.Ink)
                if (r.refused != null) Text(r.refused, fontFamily = Body, fontSize = NovaType.Label, color = NovaColors.Warn)
                else if (r.items.isEmpty()) Text("Nothing to set.", fontFamily = Body, fontSize = NovaType.Label, color = NovaColors.Muted)
                for (it in r.items) Text(it.text, fontFamily = Body, fontSize = NovaType.Label,
                    color = if (it.outcome == org.oceanlive.nova.icc.CarProfilePlanner.Outcome.DONE ||
                        it.outcome == org.oceanlive.nova.icc.CarProfilePlanner.Outcome.ALREADY) NovaColors.Muted else NovaColors.Warn)
            }
        }
        lastAuto?.let { Text(it, fontFamily = Body, fontSize = NovaType.Label, color = NovaColors.Muted, modifier = Modifier.padding(top = 10.dp)) }
        if (msg.isNotEmpty()) Text(msg, fontFamily = Body, fontSize = NovaType.Label, color = NovaColors.Warn, modifier = Modifier.padding(top = 10.dp))
    }

    positions?.let { original ->
        DriverPositionGuide(original, { positions = null }) { updated ->
            withContext(Dispatchers.IO) {
                if (original !in CarProfiles.load(context)) "Profile changed. Reopen positions."
                else CarProfiles.save(context, updated)
            }
        }
    }
    editing?.let { d ->
        ProfileEditor(d, onDismiss = { editing = null }, onSave = { p, driver ->
            scope.launch {
                val why = withContext(Dispatchers.IO) { CarProfiles.save(context, p) }
                if (why != null) msg = why
                // whose own climate it is (profile/Profiles.kt): nobody else's any more
                else for (o in org.oceanlive.nova.profile.Profiles.state.value.profiles) {
                    if (o.id == driver) org.oceanlive.nova.profile.Profiles.setClimate(o.id, p.id)
                    else if (o.climate == p.id) org.oceanlive.nova.profile.Profiles.setClimate(o.id, null)
                }
                editing = null
            }
        })
    }
    deleting?.let { p ->
        NovaAlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete \"${p.name}\"?") },
            confirmButton = { Button(onClick = {
                scope.launch { withContext(Dispatchers.IO) { CarProfiles.delete(context, p.id) }; deleting = null }
            }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } })
    }
}

/** Pure: one line saying what a profile sets ("AUTO · A/C · Fan 3 · Driver seat heat 2"). */
internal fun profileSummary(p: Profile, fahrenheit: Boolean = false): String {
    val c = p.climate
    val parts = buildList {
        tempWords(c, fahrenheit)?.let { add(it) }
        if (c.autoStatus != null) add("AUTO")
        if (c.acStatus != null) add("A/C")
        if (c.recircStatus != null) add("Recirculation")
        c.fanLevel?.let { add("Fan $it") }
        ClimateControl.airflowLabel(c.airflow)?.let { add("Air: ${it.lowercase()}") }
        if (c.vents.isNotEmpty()) add("Vents")
        c.driverSeatHeat?.let { add("Driver seat heat ${if (it == 0) "off" else it}") }
        c.passengerSeatHeat?.let { add("Passenger seat heat ${if (it == 0) "off" else it}") }
        when (p.autoSeatsOn) {
            false -> add("Automatic heated seats off")
            true -> add("Automatic heated seats on" + (p.autoSeatsLevel?.let { " ($it)" } ?: ""))
            null -> p.autoSeatsLevel?.let { add("Automatic heated seats level $it") }
        }
    }
    val fob = p.fobSlot?.let { " · key fob $it" + if (p.autoApply) " (auto in Park)" else "" } ?: ""
    return (parts.joinToString(" · ").ifEmpty { "Climate left alone" }) + fob
}

/** Pure: both sides' temperature ("72°", or "72° and 70°"); null: neither is kept. */
internal fun tempWords(c: CarProfileModel.Climate, fahrenheit: Boolean): String? =
    listOfNotNull(c.driverC, c.passengerC).map { ClimateControl.tempDisplay(it, fahrenheit) }.distinct().joinToString(" and ").ifEmpty { null }

@Composable
private fun ProfileRow(p: Profile, seatNow: CarProfileModel.Seat, busy: Boolean, guest: Boolean, onPositions: () -> Unit, onApply: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (Stock.on) StockHeading(p.name) else androidx.compose.material3.Text(p.name, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, color = NovaColors.Ink)
                Text(profileSummary(p, cabinFahrenheit()), fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = onApply) { Text("Apply") }
                if (!guest) SecondButton(enabled = !busy, onClick = onEdit) { Text("Edit") }
                if (!guest) SecondButton(enabled = !busy, onClick = onDelete) { Text("Delete") }
            }
        }
        if (!guest) SecondButton(enabled = !busy, onClick = onPositions) { Text("Seat, mirrors & steering wheel") }
        if (!p.seat.isEmpty) {
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Seat  " + seatLine("track", p.seat.track, seatNow.track) + "  ·  " + seatLine("height", p.seat.height, seatNow.height) +
                    "  ·  " + seatLine("back", p.seat.back, seatNow.back), fontFamily = Body, fontSize = NovaType.Label,
                    color = NovaColors.Muted, modifier = Modifier.weight(1f, fill = false))
                UnconfirmedTag(Modifier.padding(start = 8.dp))
            }
        }
    }
}

/** Pure: "track 9 (now 10, matches)". */
internal fun seatLine(what: String, saved: Int?, now: Int?): String {
    val m = CarProfileModel.seatMatch(saved, now)
    return "$what ${saved ?: LiveDash}" + if (now == null) "" else " (now $now, ${m.text})"
}

private const val LiveDash = "—"

/** The editor's state: the captured raw statuses are kept, each item is ticked to be part of the profile or not. */
internal data class ProfileDraft(
    val id: String?,
    val name: String,
    val captured: CarProfileModel.Climate,
    val useAc: Boolean, val useAuto: Boolean, val useRecirc: Boolean,
    val fan: Int?, val driverHeat: Int?, val passengerHeat: Int?,
    val seat: CarProfileModel.Seat, val useSeat: Boolean,
    val fobNow: Int?, val fob: Int?, val autoApply: Boolean,
    val autoSeatsOn: Boolean? = null, val autoSeatsLevel: Int? = null,
    val mirrorAndWheel: org.oceanlive.nova.icc.PositionValues = emptyMap(),
    val useTemps: Boolean = false, val useAir: Boolean = false, val useVents: Boolean = false,
) {
    fun toProfile(): Profile = Profile(
        id = id ?: CarProfiles.newId(), name = name,
        fobSlot = fob, autoApply = autoApply && fob != null,
        climate = CarProfileModel.Climate(
            acStatus = captured.acStatus.takeIf { useAc }, autoStatus = captured.autoStatus.takeIf { useAuto },
            recircStatus = captured.recircStatus.takeIf { useRecirc }, fanLevel = fan, driverSeatHeat = driverHeat,
            passengerSeatHeat = passengerHeat, driverC = captured.driverC.takeIf { useTemps }, passengerC = captured.passengerC.takeIf { useTemps },
            airflow = captured.airflow.takeIf { useAir }, vents = if (useVents) captured.vents else emptyMap()),
        mirrorAndWheel = mirrorAndWheel,
        seat = if (useSeat) seat else CarProfileModel.Seat(),
        autoSeatsOn = autoSeatsOn, autoSeatsLevel = autoSeatsLevel,
    )

    companion object {
        fun fromCapture(c: CarProfiles.Captured, name: String) = ProfileDraft(null, name, c.climate,
            c.climate.acStatus != null, c.climate.autoStatus != null, c.climate.recircStatus != null,
            c.fan, null, null, c.seat, !c.seat.isEmpty, c.fob, null, false,
            useTemps = tempWords(c.climate, false) != null, useAir = c.climate.airflow != null, useVents = c.climate.vents.isNotEmpty())

        fun from(p: Profile) = ProfileDraft(p.id, p.name, p.climate, p.climate.acStatus != null, p.climate.autoStatus != null,
            p.climate.recircStatus != null, p.climate.fanLevel, p.climate.driverSeatHeat, p.climate.passengerSeatHeat,
            p.seat, !p.seat.isEmpty, null, p.fobSlot, p.autoApply, p.autoSeatsOn, p.autoSeatsLevel,
            mirrorAndWheel = p.mirrorAndWheel,
            useTemps = tempWords(p.climate, false) != null, useAir = p.climate.airflow != null, useVents = p.climate.vents.isNotEmpty())
    }
}

@Composable
internal fun ProfileEditor(start: ProfileDraft, onDismiss: () -> Unit, onSave: (Profile, driver: String?) -> Unit) {
    val scope = rememberCoroutineScope()
    val drivers = org.oceanlive.nova.profile.Profiles.state.collectAsState().value
    var driver by remember { mutableStateOf(if (start.id == null) null else drivers.profiles.firstOrNull { it.climate == start.id }?.id) }
    val fahrenheit = cabinFahrenheit()
    var d by remember { mutableStateOf(start) }
    var reading by remember { mutableStateOf(false) }
    NovaAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (start.id == null) "New driver profile" else "Edit \"${start.name}\"") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(d.name, { d = d.copy(name = it.take(CarProfileModel.NAME_MAX)) }, label = { Text("Name") }, singleLine = true)
                Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Climate as read from the car", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    UnconfirmedTag()
                }
                Text("What is on here is set again, the way it was when you saved it.", fontSize = NovaType.Label,
                    color = NovaColors.Muted)
                KeptRow("Temperature", tempWords(d.captured, fahrenheit), d.useTemps) { d = d.copy(useTemps = it) }
                KeptRow("Air", ClimateControl.airflowLabel(d.captured.airflow), d.useAir) { d = d.copy(useAir = it) }
                KeptRow("Vents", d.captured.vents.size.takeIf { it > 0 }?.let { "where they point now" }, d.useVents) { d = d.copy(useVents = it) }
                CapturedRow("AUTO", d.captured.autoStatus, d.useAuto) { d = d.copy(useAuto = it) }
                CapturedRow("A/C", d.captured.acStatus, d.useAc) { d = d.copy(useAc = it) }
                CapturedRow("Recirculation", d.captured.recircStatus, d.useRecirc) { d = d.copy(useRecirc = it) }
                OutlinedButton(enabled = !reading, modifier = Modifier.padding(top = 4.dp), onClick = {
                    reading = true
                    scope.launch {
                        val cap = withContext(Dispatchers.IO) { CarProfiles.capture() }
                        d = d.copy(captured = cap.climate, useAc = d.useAc && cap.climate.acStatus != null,
                            useAuto = d.useAuto && cap.climate.autoStatus != null, useRecirc = d.useRecirc && cap.climate.recircStatus != null,
                            useTemps = tempWords(cap.climate, false) != null, useAir = cap.climate.airflow != null, useVents = cap.climate.vents.isNotEmpty(),
                            fobNow = cap.fob)
                        reading = false
                    }
                }) { Text(if (reading) "Reading…" else "Refresh climate and key") }
                LevelPick("Fan", (1..7).map { it to "$it" }, d.fan) { d = d.copy(fan = it) }
                if ((d.fan != null || d.useAir && d.captured.airflow != null) && d.useAuto && d.captured.autoStatus == 1) {
                    Text("A fan level or an air direction usually turns AUTO off; AUTO is checked again after they are set.",
                        fontSize = NovaType.Label, color = NovaColors.Warn)
                }
                LevelPick("Driver seat heat", listOf(0 to "Off", 1 to "1", 2 to "2", 3 to "3"), d.driverHeat) { d = d.copy(driverHeat = it) }
                LevelPick("Passenger seat heat", listOf(0 to "Off", 1 to "1", 2 to "2", 3 to "3"), d.passengerHeat) { d = d.copy(passengerHeat = it) }
                // Automatic heated seats (Settings) for this driver: used at the car start when this profile's key fob is reported
                ChoicePick("Automatic heated seats", listOf<Pair<Boolean?, String>>(null to "As in Settings", true to "On", false to "Off"),
                    d.autoSeatsOn) { d = d.copy(autoSeatsOn = it) }
                if (d.autoSeatsOn != false) ChoicePick("Heated seats level", listOf<Pair<Int?, String>>(null to "As in Settings") +
                    CarProfileModel.AUTO_SEATS_LEVELS.map { it to "$it" }, d.autoSeatsLevel) { d = d.copy(autoSeatsLevel = it) }
                if ((d.autoSeatsOn != null || d.autoSeatsLevel != null) && d.fob == null) {
                    Text("Used only when this profile is linked to a key fob (below): the car start's fob picks the profile.",
                        fontSize = NovaType.Label, color = NovaColors.Warn)
                }
                Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(d.useSeat && !d.seat.isEmpty, { d = d.copy(useSeat = it) }, enabled = !d.seat.isEmpty)
                    Text("Seat position: track ${d.seat.track ?: "—"}, height ${d.seat.height ?: "—"}, back ${d.seat.back ?: "—"} " +
                        "(shown only, never moved)", fontSize = NovaType.Label, modifier = Modifier.weight(1f))
                }
                // this driver's own: set when the car knows them, or when somebody chooses them (profile/WhoDrives.kt)
                if (drivers.profiles.isNotEmpty()) ChoicePick("Whose it is", listOf<Pair<String?, String>>(null to "Nobody's") + drivers.profiles.map { it.id to it.name }, driver) { driver = it }
                val linkable = d.fob ?: d.fobNow
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(d.fob != null, { on -> d = d.copy(fob = if (on) linkable else null, autoApply = d.autoApply && on) },
                        enabled = linkable != null)
                    Text(when {
                        d.fob != null -> "Linked to key fob ${d.fob}"
                        linkable != null -> "Link to key fob $linkable (the one the car reports now)"
                        else -> "Link to a key fob (the car didn't report one)"
                    }, fontSize = NovaType.Label, modifier = Modifier.weight(1f))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    NovaSwitch(d.autoApply && d.fob != null, { d = d.copy(autoApply = it) }, enabled = d.fob != null)
                    Text("Apply when this key fob is detected (Park only)", fontSize = NovaType.Label,
                        modifier = Modifier.padding(start = 10.dp).weight(1f))
                }
            }
        },
        confirmButton = { Button(onClick = { onSave(d.toProfile(), driver) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun KeptRow(label: String, value: String?, on: Boolean, set: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(on && value != null, set, enabled = value != null)
        Text("$label: " + (value ?: "left alone"), fontSize = NovaType.Label)
    }
}

@Composable
private fun CapturedRow(label: String, raw: Int?, on: Boolean, set: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(on && raw != null, set, enabled = raw != null)
        Text("$label: " + when (raw) { null -> "not read, left alone"; 1 -> "on"; 0 -> "off"; else -> "as now (reads $raw)" }, fontSize = NovaType.Label)
    }
}

/** One of [options] (null among them: "as in Settings"). */
@Composable
private fun <T> ChoicePick(label: String, options: List<Pair<T, String>>, current: T, set: (T) -> Unit) {
    // Stock's two buttons look alike: its own bubbles say which one is chosen
    if (Stock.on) {
        Text(label, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 16.dp, bottom = 6.dp))
        StockChoices(options.map { it.second }, setOf(options.indexOfFirst { it.first == current })) { set(options[it].first) }
        return
    }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(170.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((v, text) in options) {
                if (current == v) Button(onClick = { set(v) }) { Text(text) } else OutlinedButton(onClick = { set(v) }) { Text(text) }
            }
        }
    }
}

/** A level to set, or "Leave as is" (null). */
@Composable
private fun LevelPick(label: String, options: List<Pair<Int, String>>, current: Int?, set: (Int?) -> Unit) =
    ChoicePick(label, listOf<Pair<Int?, String>>(null to "Leave as is") + options, current, set)
