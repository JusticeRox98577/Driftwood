package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import org.oceanlive.nova.icc.CampingCarLogic
import org.oceanlive.nova.icc.CampingMode
import org.oceanlive.nova.icc.CampingModeLogic
import org.oceanlive.nova.icc.CampingOptions
import org.oceanlive.nova.icc.CampingPart
import org.oceanlive.nova.icc.GatedWrites
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.Checkbox
import org.oceanlive.nova.ui.kit.OutlinedButton
import org.oceanlive.nova.ui.kit.TextButton

/**
 * Settings, "Camping mode" (ICC only; icc/CampingMode.kt): what it does and doesn't do, the battery minimum, the time
 * limit, the optional parts (icc/CampingCar.kt), Start / Off and its status. The first Start (and the first after the agreement's text changes) opens the agreement; declining
 * leaves camping mode off. Every start condition is checked again in CampingMode.start, not only here.
 */
@Composable
fun CampingModeSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val st by CampingMode.state.collectAsState()
    var floor by remember { mutableIntStateOf(CampingMode.socFloor(context)) }
    var msg by remember { mutableStateOf("") }
    var starting by remember { mutableStateOf(false) }
    var agreement by remember { mutableStateOf(false) }
    /** Workshop Mode's own question, asked at every start that would use it. */
    var askKeepOn by remember { mutableStateOf(false) }
    var o by remember { mutableStateOf(CampingMode.options(context)) }
    /** The vehicle-data bridge answers (null: not looked yet). */
    var bridge by remember { mutableStateOf<Boolean?>(null) }
    /** Workshop Mode reads active although camping mode isn't running. */
    var workshopOn by remember { mutableStateOf(false) }
    var brake by remember { mutableStateOf<Int?>(null) }
    var now by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(st.active) { while (st.active) { now = android.os.SystemClock.elapsedRealtime(); delay(10_000) } }

    // read only, while this screen shows: is the bridge there, was Workshop Mode left on, and the parking brake
    LaunchedEffect(st.active, st.restoring) {
        while (true) {
            val (b, w, e) = withContext(Dispatchers.IO) {
                val up = runCatching { VhalBridge.available() }.getOrDefault(false)
                Triple(up, up && CampingMode.canKeepOn && CampingMode.workshopFeedback() == GatedWrites.FEEDBACK_ACTIVE,
                    if (up && !CampingMode.active) CampingMode.parkingBrake() else null)
            }
            bridge = b; workshopOn = w && !CampingMode.active; brake = e
            delay(5_000)
        }
    }
    fun save(x: CampingOptions) { o = x; CampingMode.setOptions(context, x) }

    /** [tap]: made in the tap that confirmed keeping the car on; null: this start doesn't. */
    fun launchStart(tap: GatedWrites.Token?) {
        if (starting) return
        starting = true
        scope.launch {
            // an unexpected error refuses the start (never crashes Settings, never leaves "Starting…")
            val why = withContext(Dispatchers.IO) { runCatching { CampingMode.start(context, tap) }.getOrElse { "Camping mode didn't start (${it.message ?: "error"})" } }
            starting = false
            if (why != null) msg = why
        }
    }

    // called from the Start (or Agree) tap: the agreement first, then (with "Keep the car on") its own question, each time
    fun start() {
        msg = ""
        CampingMode.quickCheck(context)?.let { if (it != CampingModeLogic.NEED_AGREEMENT) { msg = it; return } }
        if (!CampingMode.agreed(context)) { agreement = true; return }
        if (CampingMode.options(context).keepOn) { askKeepOn = true; return }
        launchStart(null)
    }

    val warnLine = Modifier.padding(top = 6.dp)
    if (workshopOn) {
        SettingStatus("Workshop Mode is on and camping mode isn't running. It keeps the car powered until the batteries are empty.",
            color = NovaColors.Warn, size = NovaType.Label)
        Button(onClick = { scope.launch { withContext(Dispatchers.IO) { CampingMode.workshopOff(context, "turned off in Settings") } } },
            modifier = Modifier.padding(top = 6.dp, bottom = 12.dp)) { Text("Turn Workshop Mode off") }
    }
    val about = "For resting or sleeping in your parked car: Driftwood keeps its screen awake and asks for climate AUTO once, " +
        "then watches the battery. The car powers down by itself, usually after about 10 minutes" +
        (if (CampingMode.canKeepOn && CampingMode.keepOnLocked == null) ", unless you keep it on below." else "; Driftwood can't stop that.") + " Park only."
    val ends = "It turns itself off when the car leaves Park, the battery reaches your minimum, the 12 V battery reads below " +
        "${CampingModeLogic.V12_FLOOR} V, your time limit is over, the car starts powering down, or Driftwood loses its " +
        "connection to the car. Then the lights and sounds go back to how they were. The climate stays on as it is; turn it " +
        "off yourself to save battery."
    if (Stock.on) SettingNote("$about\n\n$ends", line = "For a rest in the parked car. The car may power down by itself.", all = "What it does")
    else { SettingNote(about); SettingNote(ends, Modifier.padding(top = 6.dp)) }
    if (bridge == false && !st.active) SettingStatus("This car has no vehicle-data connection to Driftwood right now. Camping mode can " +
        "only darken the screen and mute Driftwood's own sound. It can't watch the battery or change the climate, the lights or " +
        "the car's sounds.", warnLine, NovaColors.Warn)

    SettingStepper("Turn off at battery", "$floor%", canLess = !st.active, canMore = !st.active,
        onStep = { up -> floor = CampingModeLogic.socFloor(floor + if (up) 5 else -5); CampingMode.setSocFloor(context, floor) }) { Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Turn off at battery", fontSize = 20.sp, modifier = Modifier.weight(1f))
        OutlinedButton(enabled = !st.active, onClick = { floor = CampingModeLogic.socFloor(floor - 5); CampingMode.setSocFloor(context, floor) }) { Text("−") }
        Text("$floor%", fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
        OutlinedButton(enabled = !st.active, onClick = { floor = CampingModeLogic.socFloor(floor + 5); CampingMode.setSocFloor(context, floor) }) { Text("+") }
    } }
    SettingStepper("Turn off after", "${o.maxHours} h", canLess = !st.active, canMore = !st.active,
        onStep = { up -> save(o.copy(maxHours = CampingCarLogic.maxHours(o.maxHours + if (up) 1 else -1))) }) { Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Turn off after", fontSize = 20.sp, modifier = Modifier.weight(1f))
        OutlinedButton(enabled = !st.active, onClick = { save(o.copy(maxHours = CampingCarLogic.maxHours(o.maxHours - 1))) }) { Text("−") }
        Text("${o.maxHours} h", fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
        OutlinedButton(enabled = !st.active, onClick = { save(o.copy(maxHours = CampingCarLogic.maxHours(o.maxHours + 1))) }) { Text("+") }
    } }

    CampingOptionRows(o, enabled = !st.active, bridge = bridge != false, save = ::save)

    if (st.active) {
        Text(CampingModeLogic.chipText(now - st.startedAt, CampingModeLogic.used(st.startSoc, st.soc), st.soc),
            fontSize = 20.sp, color = NovaColors.Ink, modifier = Modifier.padding(top = 12.dp))
        st.hint?.let { SettingStatus(it, Modifier.padding(top = 4.dp), NovaColors.Warn) }
        if (st.noV12) SettingStatus(CampingModeLogic.HINT_NO_V12, Modifier.padding(top = 4.dp), NovaColors.Warn)
        for ((part, line) in st.lines) SettingStatus("${part.label}: ${line.text}", Modifier.padding(top = 4.dp), if (line.warn) NovaColors.Warn else NovaColors.Muted)
        Button(onClick = { scope.launch { withContext(Dispatchers.IO) { CampingMode.stop(CampingModeLogic.ENDED_BY_OWNER) } } },
            modifier = Modifier.padding(top = 8.dp)) { Text("Turn camping mode off") }
    } else {
        if (bridge == true) SettingStatus("${CampingPart.PARKING_BRAKE.label}: ${CampingCarLogic.parkingBrakeText(brake)}", Modifier.padding(top = 12.dp))
        Button(enabled = !starting, onClick = { start() }, modifier = Modifier.padding(top = 12.dp)) {
            Text(if (starting) "Starting…" else "Start camping mode")
        }
        val notice = st.notice
        if (notice != null) SettingStatus(notice, warnLine, NovaColors.Warn)
        else st.endedBy?.let {
            SettingStatus("Last ended: $it." + (if (st.limited || it == CampingModeLogic.ENDED_CAR_OFF) "" else " ${CampingModeLogic.CLIMATE_LEFT_ON}"),
                Modifier.padding(top = 6.dp))
        }
        if (st.restoring) SettingStatus("Putting the car's settings back…", warnLine, NovaColors.Warn)
        st.after?.let { SettingStatus(it, warnLine, NovaColors.Warn, NovaType.Label) }
    }
    if (msg.isNotEmpty()) SettingStatus(msg, Modifier.padding(top = 6.dp), NovaColors.Warn, NovaType.Label)
    if (CampingMode.agreed(context)) TextButton(onClick = { agreement = true }) { RowTitle("Read the agreement again") }

    if (agreement) CampingAgreement(
        alreadyAgreed = CampingMode.agreed(context),
        onAgree = { CampingMode.agree(context); agreement = false; if (!st.active) start() },
        onClose = { agreement = false },
    )
    if (askKeepOn) KeepOnQuestion(
        onKeepOn = { askKeepOn = false; launchStart(GatedWrites.confirm("camping mode, keep the car on")) },
        onWithout = { askKeepOn = false; launchStart(null) },
        onCancel = { askKeepOn = false },
    )
}

/** The optional parts, each remembered; they can be changed while camping mode is off. */
@Composable
private fun CampingOptionRows(o: CampingOptions, enabled: Boolean, bridge: Boolean, save: (CampingOptions) -> Unit) {
    @Composable
    fun row(title: String, sub: String, on: Boolean, usable: Boolean = true, line: String? = null, set: (Boolean) -> Unit) =
        SettingSwitch(title, sub, on, set, Modifier.padding(top = 12.dp), line, enabled = enabled && usable, end = 12.dp)
    val untested = "Not confirmed on this car yet."
    if (CampingMode.canKeepOn) {
        val locked = CampingMode.keepOnLocked != null
        row("Keep the car on", if (locked) "Locked until it is tested in the car. It uses the car's Workshop Mode, which may " +
            "release the park lock, so the car could roll." else "Uses the car's Workshop Mode, if the car offers it, until camping " +
            "mode ends. There is no other limit, and it uses the batteries all the time. The car could roll: level ground and the " +
            "parking brake only. Asked again at every start. $untested", o.keepOn && !locked, bridge && !locked,
            // the danger in the short line as well
            line = if (locked) "Locked until it is tested in the car" else "Until camping mode ends. The car could roll: level ground, parking brake on.") { save(o.copy(keepOn = it)) }
    }
    row("Screen off", "The centre screen goes black at its lowest backlight. Touch it to wake it for 30 seconds.",
        o.screenOff) { save(o.copy(screenOff = it)) }
    row("Quiet", if (bridge) "Mutes the car and Driftwood, and turns the chimes and alerts down as far as the car allows. The " +
        "car's own safety warnings may still sound. $untested" else "Mutes Driftwood's own voice and music. The car's sounds stay on.",
        o.quiet, line = if (bridge) "Mutes the car and Driftwood; safety warnings may still sound" else null) { save(o.copy(quiet = it)) }
    row("Lights off", "Ambient lighting off and the interior lamps on their shortest timer. Shows whether the footwell light " +
        "went down with them. $untested", o.lightsOff, bridge, line = "Ambient lighting and cabin lamps off") { save(o.copy(lightsOff = it)) }
    row("Keep fresh air", "Checks the air setting every few seconds and asks for outside air if the car recirculates. It " +
        "doesn't measure the air: keep a window slightly open too.", o.freshAir, bridge, line = "Asks for outside air. Keep a window slightly open too.") { save(o.copy(freshAir = it)) }
    val dry = CampingCarLogic.DRY_CHOICES
    if (!Stock.on) {
        SettingTitle("Dry mode", Modifier.padding(top = 12.dp), 20.sp)
        SettingNote("Runs the A/C against fogged windows. The car has no humidity sensor, so choose how long. The temperature, the air " +
            "source and the vents stay as they are.")
    }
    fun pick(i: Int) { if (dry[i] != o.dryMinutes) save(o.copy(dryMinutes = dry[i])) }
    if (Stock.on) SettingPick("Dry mode", dry.map { CampingCarLogic.dryLabel(it) }, dry.indexOfFirst { it == o.dryMinutes }, line = "Runs the A/C against fogged windows", enabled = enabled && bridge, onPick = ::pick)
    else SettingChoices(dry.map { CampingCarLogic.dryLabel(it) }, dry.indexOfFirst { it == o.dryMinutes }, Modifier.fillMaxWidth().padding(top = 6.dp),
        enabled = enabled && bridge, buttons = true, lay = ChoiceRow.SCROLL, onPick = ::pick)
}

/** Asked at every start that would keep the car on: Workshop Mode is never switched on by a remembered switch alone. */
@Composable
private fun KeepOnQuestion(onKeepOn: () -> Unit, onWithout: () -> Unit, onCancel: () -> Unit) = NovaAlertDialog(
    onDismissRequest = onCancel,
    title = { Text("Keep the car on with Workshop Mode?") },
    text = {
        Text("Workshop Mode may release the car's park lock, so the car could roll. Go on only if the car stands on level ground " +
            "and the parking brake is on.\n\nIt keeps the car powered and uses its batteries until camping mode ends.", fontSize = 20.sp)
    },
    confirmButton = { Button(onClick = onKeepOn) { Text("The brake is on, keep it on") } },
    dismissButton = {
        TextButton(onClick = onCancel) { Text("Cancel") }
        TextButton(onClick = onWithout) { Text("Start without it") }
    },
)

/**
 * The agreement: full screen, the text scrolls, an unticked box, Agree enabled only once it's ticked. Neither button
 * touches the car (Agree saves the version, then the ordinary Start runs with all its checks).
 */
@Composable
private fun CampingAgreement(alreadyAgreed: Boolean, onAgree: () -> Unit, onClose: () -> Unit) {
    var ticked by remember { mutableStateOf(false) }
    NovaDialog(onDismissRequest = onClose, fullScreen = true) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 32.dp)) {
                Text(CampingModeLogic.AGREEMENT_TITLE, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 30.sp)
                Column(Modifier.weight(1f).fillMaxWidth().padding(vertical = 18.dp).verticalScroll(rememberScrollState())) {
                    Text(CampingModeLogic.agreementText(CampingMode.canKeepOn), fontSize = 20.sp, lineHeight = 28.sp)
                }
                if (alreadyAgreed) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { Button(onClick = onClose) { Text("Close") } }
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = ticked, onCheckedChange = { ticked = it })
                        Text(CampingModeLogic.AGREE_CHECKBOX, fontSize = 20.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = onClose) { Text("Decline") }
                        Button(enabled = ticked, onClick = onAgree, modifier = Modifier.padding(start = 12.dp)) { Text("Agree") }
                    }
                }
            }
        }
    }
}
