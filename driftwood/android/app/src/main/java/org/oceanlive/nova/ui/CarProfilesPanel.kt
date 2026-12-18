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
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
    var deleting by remember { mutableStateOf<Profile?>(null) }

    // the seat's current position, every 10 s while shown (3 reads; display only)
    LaunchedEffect(list.any { !it.seat.isEmpty }) {
        if (list.none { !it.seat.isEmpty }) return@LaunchedEffect
        while (true) {
            seatNow = withContext(Dispatchers.IO) { CarProfiles.readSeat() }
            delay(10_000)
        }
    }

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

    Column(modifier.glass(rounded(24.dp), CardFill).padding(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Driver profiles", fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, color = NovaColors.Ink)
                Text("Each driver's climate and seat position. Applying sets the climate; the seat is never moved.",
                    fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
            }
            Button(enabled = !busy && CarProfileModel.canAdd(list), onClick = ::saveCurrent) {
                Text(if (CarProfileModel.canAdd(list)) "Save current" else "${CarProfileModel.MAX} saved")
            }
        }
        if (list.isEmpty()) Text("No profiles yet. Set the climate the way you like it, then Save current.", fontFamily = Body,
            fontSize = NovaType.Secondary, color = NovaColors.Muted, modifier = Modifier.padding(top = 12.dp))
        for (p in list) ProfileRow(p, seatNow, busy, onApply = { apply(p) }, onEdit = { editing = ProfileDraft.from(p) }, onDelete = { deleting = p })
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

    editing?.let { d ->
        ProfileEditor(d, onDismiss = { editing = null }, onSave = { p ->
            scope.launch {
                val why = withContext(Dispatchers.IO) { CarProfiles.save(context, p) }
                if (why != null) msg = why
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
internal fun profileSummary(p: Profile): String {
    val c = p.climate
    val parts = buildList {
        if (c.autoStatus != null) add("AUTO")
        if (c.acStatus != null) add("A/C")
        if (c.recircStatus != null) add("Recirculation")
        c.fanLevel?.let { add("Fan $it") }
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

@Composable
private fun ProfileRow(p: Profile, seatNow: CarProfileModel.Seat, busy: Boolean, onApply: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.name, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, color = NovaColors.Ink)
                Text(profileSummary(p), fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = onApply) { Text("Apply") }
                OutlinedButton(enabled = !busy, onClick = onEdit) { Text("Edit") }
                OutlinedButton(enabled = !busy, onClick = onDelete) { Text("Delete") }
            }
        }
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
) {
    fun toProfile(): Profile = Profile(
        id = id ?: CarProfiles.newId(), name = name,
        fobSlot = fob, autoApply = autoApply && fob != null,
        climate = CarProfileModel.Climate(
            acStatus = captured.acStatus.takeIf { useAc }, autoStatus = captured.autoStatus.takeIf { useAuto },
            recircStatus = captured.recircStatus.takeIf { useRecirc }, fanLevel = fan, driverSeatHeat = driverHeat,
            passengerSeatHeat = passengerHeat),
        seat = if (useSeat) seat else CarProfileModel.Seat(),
        autoSeatsOn = autoSeatsOn, autoSeatsLevel = autoSeatsLevel,
    )

    companion object {
        fun fromCapture(c: CarProfiles.Captured, name: String) = ProfileDraft(null, name, c.climate,
            c.climate.acStatus != null, c.climate.autoStatus != null, c.climate.recircStatus != null,
            null, null, null, c.seat, !c.seat.isEmpty, c.fob, null, false)

        fun from(p: Profile) = ProfileDraft(p.id, p.name, p.climate, p.climate.acStatus != null, p.climate.autoStatus != null,
            p.climate.recircStatus != null, p.climate.fanLevel, p.climate.driverSeatHeat, p.climate.passengerSeatHeat,
            p.seat, !p.seat.isEmpty, null, p.fobSlot, p.autoApply, p.autoSeatsOn, p.autoSeatsLevel)
    }
}

@Composable
private fun ProfileEditor(start: ProfileDraft, onDismiss: () -> Unit, onSave: (Profile) -> Unit) {
    val scope = rememberCoroutineScope()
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
                Text("Ticked items are set back to the value read when you saved (raw value shown).", fontSize = NovaType.Label,
                    color = NovaColors.Muted)
                CapturedRow("AUTO", d.captured.autoStatus, d.useAuto) { d = d.copy(useAuto = it) }
                CapturedRow("A/C", d.captured.acStatus, d.useAc) { d = d.copy(useAc = it) }
                CapturedRow("Recirculation", d.captured.recircStatus, d.useRecirc) { d = d.copy(useRecirc = it) }
                OutlinedButton(enabled = !reading, modifier = Modifier.padding(top = 4.dp), onClick = {
                    reading = true
                    scope.launch {
                        val cap = withContext(Dispatchers.IO) { CarProfiles.capture() }
                        d = d.copy(captured = cap.climate, useAc = d.useAc && cap.climate.acStatus != null,
                            useAuto = d.useAuto && cap.climate.autoStatus != null, useRecirc = d.useRecirc && cap.climate.recircStatus != null,
                            seat = cap.seat, useSeat = d.useSeat && !cap.seat.isEmpty, fobNow = cap.fob)
                        reading = false
                    }
                }) { Text(if (reading) "Reading…" else "Read again from the car") }
                LevelPick("Fan", (1..7).map { it to "$it" }, d.fan) { d = d.copy(fan = it) }
                if (d.fan != null && d.useAuto && d.captured.autoStatus != null) {
                    Text("A fan level usually turns AUTO off; AUTO is checked again after the fan is set.",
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
        confirmButton = { Button(onClick = { onSave(d.toProfile()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun CapturedRow(label: String, raw: Int?, on: Boolean, set: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(on && raw != null, set, enabled = raw != null)
        Text("$label: " + (raw?.let { "keep as now (reads $it)" } ?: "no reading, left alone"), fontSize = NovaType.Label)
    }
}

/** One of [options] (null among them: "as in Settings"). */
@Composable
private fun <T> ChoicePick(label: String, options: List<Pair<T, String>>, current: T, set: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(170.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((v, text) in options) {
                if (current == v) Button(onClick = { set(v) }) { Text(text) } else OutlinedButton(onClick = { set(v) }) { Text(text) }
            }
        }
    }
}

/** A level to set, or "Leave" (null). */
@Composable
private fun LevelPick(label: String, options: List<Pair<Int, String>>, current: Int?, set: (Int?) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(170.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val all = listOf<Pair<Int?, String>>(null to "Leave") + options
            for ((v, text) in all) {
                if (current == v) Button(onClick = { set(v) }) { Text(text) } else OutlinedButton(onClick = { set(v) }) { Text(text) }
            }
        }
    }
}
