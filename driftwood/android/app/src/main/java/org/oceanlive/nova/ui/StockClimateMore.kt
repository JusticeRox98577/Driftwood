package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Platform
import org.oceanlive.nova.icc.AutoSeatHeat
import org.oceanlive.nova.icc.AutoSeatHeatRunner
import org.oceanlive.nova.icc.CampingMode
import org.oceanlive.nova.icc.CarButtonsRunner
import org.oceanlive.nova.icc.CarProfilePlanner.Outcome
import org.oceanlive.nova.icc.CarProfiles
import org.oceanlive.nova.icc.ClimateActions
import org.oceanlive.nova.icc.ClimateControl
import org.oceanlive.nova.icc.ClimateControl.Control
import org.oceanlive.nova.icc.ClimateProgram
import org.oceanlive.nova.icc.ClimatePrograms
import org.oceanlive.nova.icc.DogMode
import org.oceanlive.nova.icc.DogModeLogic
import org.oceanlive.nova.icc.DriveSide
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.message.MessageIcon
import org.oceanlive.nova.message.Messages
import org.oceanlive.nova.profile.ProfileIcon
import org.oceanlive.nova.ui.StockClimateLogic.Foot
import org.oceanlive.nova.ui.StockClimateLogic.Head
import org.oceanlive.nova.ui.StockClimateLogic.More
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.TextButton

/**
 * "More climate", behind the footer's "More" key of the Stock look's climate page: what Driftwood has and the stock page
 * hasn't, each as one plain option in the stock shape (ui/StockMore.kt). It works right here, or its button opens the
 * page it has already: camping mode in Settings, the drivers' saved climates in this card ([onDrivers]).
 */
@Composable
internal fun StockClimateMore(r: StockClimate.Readings, note: (String) -> Unit, onBack: () -> Unit, onDrivers: () -> Unit) {
    val icc = LocalPlatform.current == Platform.ICC
    val items = remember(icc) { StockClimateLogic.more(icc) }
    StockMorePage("More climate", onBack, options = items.map { m -> { MoreOption(m, r, note, onDrivers) } })
}

@Composable
private fun MoreOption(m: More, r: StockClimate.Readings, note: (String) -> Unit, onDrivers: () -> Unit) {
    when (m) {
        More.WARM -> Program(ClimateProgram.Kind.WARM, note)
        More.CLEAR -> Program(ClimateProgram.Kind.CLEAR, note)
        More.MAX_AC -> {
            val max by ClimateActions.maxAc.collectAsState()
            Switched("MAX A/C", "Coldest air, full fan", max.engaged) { ClimateActions.pressMaxAc(note); StockClimate.soon() }
        }
        More.FRONT_DEFROST -> Switched("Windshield defrost", "All air to the windshield", r.frontDefrost) {
            stockHeadPress(Head.FRONT, r, note)
        }
        More.REAR_DEFROST -> Switched("Rear defrost", "Clears the back window", r.rearDefrost) {
            stockHeadPress(Head.REAR, r, note)
        }
        More.AUTO_SEATS -> AutoSeats()
        More.VENTS -> StockOption("Vents", "Move all four at once") {
            Buttons {
                StockButton("Center all") { stockVents(StockClimateLogic.Knob.At(0, 0), note) }
                StockButton("Close all") { stockVents(StockClimateLogic.Knob.Closed, note) }
            }
        }
        More.DOG -> Dog(note) { active, open ->
            StockOption("Dog mode", if (active) "Running now" else "A calm message on both screens. Park only.") {
                StockButton(if (active) "Show it" else "Set up", onClick = open)
            }
        }
        More.CAMPING -> {
            val st by CampingMode.state.collectAsState()
            val openTab = LocalOpenTab.current
            StockOption("Camping mode", if (st.active) "Running now" else "For a rest in the parked car") {
                StockButton(if (st.active) "Show it" else "Set up") { SettingsFocus.request("Camping mode"); openTab(Tab.SETTINGS) }
            }
        }
        More.DRIVERS -> Drivers(note, onDrivers)
        More.TEMP_LEFT, More.TEMP_RIGHT -> {
            val rhd by DriveSide.flow(LocalContext.current).collectAsState()
            Temperature(driver = (m == More.TEMP_LEFT) != (rhd == true), r)
        }
        More.FAN -> StockOption("Fan", "How strong the air is") {
            // the step the climate display and the rocker use: lower than 1 turns the A/C off (ClimateControl.fanPlan)
            StockStepper(when (val f = r.fan) { null -> "–"; 0 -> "Off"; else -> "$f" }, less = "Fan slower", more = "Fan faster",
                canLess = (r.fan ?: 0) > 0, canMore = r.fan != null && r.fan < 7) { up -> CarButtonsRunner.fan(if (up) 1 else -1); StockClimate.soon() }
        }
        More.WINDSHIELD -> {
            // the press goes by what the switch shows, not by the airflow alone
            val on = StockClimateLogic.windshieldOnly(r.airflow, r.frontDefrost)
            Switched("Windshield air", "Only to the glass, not to the feet", on) { stockPress(Control.AIRFLOW, StockClimateLogic.windshieldPress(on), "Airflow", note) }
        }
    }
}

/** Main page shortcuts use the same actions and confirmation flow as More. */
@Composable
internal fun StockClimateShortcut(key: Foot, modifier: Modifier, note: (String) -> Unit) {
    @Composable fun button(label: String, on: Boolean, press: () -> Unit) {
        val c = Stock.colours
        val ink = if (on) c.onKey else c.ink
        Column(modifier.stockTap(onClick = press).background(if (on) c.on else c.control, RoundedCornerShape(25.dp))
            .semantics { contentDescription = "$label, ${stockState(on)}" },
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)) {
            when (key) {
                Foot.MAX_AC -> MaxAcSymbol(Modifier.size(39.dp), ink)
                Foot.DOG -> ProfileIconLines(ProfileIcon.PAW, 43.dp, ink)
                Foot.WARM -> ProfileIconLines(ProfileIcon.FLAME, 43.dp, ink)
                else -> Unit
            }
            StockWord(label, ink, StockType.Small)
        }
    }
    when (key) {
        Foot.DOG -> Dog(note) { active, open -> button("Dog mode", active, open) }
        Foot.WARM -> {
            val kind = ClimateProgram.Kind.WARM
            val state by ClimatePrograms.state.collectAsState()
            val busy by ClimatePrograms.busy.collectAsState()
            button(kind.title, ClimatePrograms.shows(kind, state, busy)) { ClimatePrograms.press(kind) { _, words -> note(words) } }
        }
        Foot.MAX_AC -> {
            val max by ClimateActions.maxAc.collectAsState()
            button("MAX A/C", max.engaged) { ClimateActions.pressMaxAc(note); StockClimate.soon() }
        }
        else -> Unit
    }
}

/** A program of ten minutes (icc/ClimatePrograms.kt): its switch is on while it runs, its line says how long that still is. */
@Composable
private fun Program(k: ClimateProgram.Kind, note: (String) -> Unit) {
    val s by ClimatePrograms.state.collectAsState()
    val busy by ClimatePrograms.busy.collectAsState()
    Switched(k.title, programLine(k, s), ClimatePrograms.shows(k, s, busy)) { ClimatePrograms.press(k) { _, words -> note(words) } }
}

/** An on / off option that shows the car's reading; not read: the bubble stands in the middle and says nothing. */
@Composable
private fun Switched(title: String, line: String, on: Boolean?, onPress: () -> Unit) = StockOption(title, line) {
    val c = Stock.colours
    if (on != null) StockSwitch(on, { onPress() }, Modifier.semantics { contentDescription = title })
    else Box(Modifier.stockTap(onClick = onPress).semantics { contentDescription = "$title, state not known" }.size(180.dp, 70.dp)
        .background(c.ground, RoundedCornerShape(35.dp)), contentAlignment = Alignment.Center) {
        Box(Modifier.size(100.dp, 60.dp).background(c.control, RoundedCornerShape(30.dp)), contentAlignment = Alignment.Center) { StockWord("–", c.ink) }
    }
}

/** Buttons side by side; they slide sideways where there isn't room for all of them. */
@Composable
private fun Buttons(content: @Composable () -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(15.dp)) { content() }

@Composable
private fun Temperature(driver: Boolean, r: StockClimate.Readings) {
    val f = cabinFahrenheit()
    val who = if (driver) "Driver" else "Passenger"
    val at = if (driver) r.driverC else r.passengerC
    StockOption("$who temperature", if (r.sync == true) "Both sides together" else null) {
        StockStepper(ClimateControl.tempDisplay(at, f), less = "$who cooler", more = "$who warmer",
            canLess = at != null && ClimateControl.stepTemp(at, -1) != null, canMore = at != null && ClimateControl.stepTemp(at, 1) != null) { up ->
            CarButtonsRunner.temp(driver, if (up) 1 else -1); StockClimate.soon()
        }
    }
}

/** The switch of Settings, "Automatic heated seats" (icc/AutoSeatHeat.kt); its levels stay there. */
@Composable
private fun AutoSeats() {
    val context = LocalContext.current
    var s by remember { mutableStateOf(AutoSeatHeatRunner.load(context)) }
    StockOption("Automatic heated seats", "Warms your seat when it is cold outside") {
        StockSwitch(s.on, { on -> s = AutoSeatHeat.sanitize(s.copy(on = on)); AutoSeatHeatRunner.save(context, s) },
            Modifier.semantics { contentDescription = "Automatic heated seats" })
    }
}

/** The drivers' saved climates (icc/CarProfiles.kt): one tap on a name sets it; saving and changing them is a page of its own. */
@Composable
private fun Drivers(note: (String) -> Unit, onDrivers: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { CarProfiles.load(context) } }
    val list by CarProfiles.profiles.collectAsState()
    var busy by remember { mutableStateOf(false) }
    StockOption("Driver profiles", if (list.isEmpty()) "Each driver's own climate, saved" else "Sets a driver's saved climate") {
        Buttons {
            for (p in list) StockButton(p.name) {
                if (busy) return@StockButton
                busy = true
                scope.launch {
                    val done = withContext(Dispatchers.IO) { CarProfiles.apply(p) }
                    StockClimate.soon()
                    note(stockReport(done))
                    busy = false
                }
            }
            StockButton(if (list.isEmpty()) "Set up" else "Change", filled = list.isEmpty(), onClick = onDrivers)
        }
    }
}

/** Pure: a driver's saved climate, set or not, in one line. */
internal fun stockReport(r: CarProfiles.Report): String {
    val not = r.items.filter { it.outcome != Outcome.DONE && it.outcome != Outcome.ALREADY }
    return r.refused ?: when {
        r.items.isEmpty() -> "${r.profile}: nothing to set"
        not.isEmpty() -> "${r.profile}: climate set"
        // said once, not for each key
        not.all { it.outcome == Outcome.LEFT_TO_DEFROST } -> "${r.profile}: set. The air stays with the windshield defrost"
        not.all { it.outcome == Outcome.LEFT_UNREAD } -> "${r.profile}: set, but for the air: the windshield defrost can't be read"
        else -> "${r.profile}: " + not.joinToString { it.text }
    }
}

/** The drivers' saved climates, the same section the other looks have on their climate page. */
@Composable
internal fun StockClimateDrivers(onBack: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val tall = maxHeight >= 560.dp
        val room = maxHeight - (if (tall) 120.dp else 68.dp)
        Column(Modifier.fillMaxSize()) {
            StockBackHeader("Driver profiles", tall = tall, onBack = onBack)
            // what room is left goes between the rows, down to the foot of the card
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = room).padding(if (tall) 30.dp else 16.dp),
                verticalArrangement = Arrangement.SpaceBetween) {
                CarProfilesSection(Modifier.fillMaxWidth())
                // what a saved climate keeps, as the car has it at this moment (the seats as the page's own keys show them)
                val sent by ClimateActions.seats.collectAsState()
                StockHeading("What it keeps, as it is now", Modifier.padding(start = 10.dp, top = 40.dp, bottom = 4.dp))
                for ((name, value) in StockClimateLogic.kept(rememberStockClimate(), sent, cabinFahrenheit())) StockListRow(name) { StockLine(value) }
            }
        }
    }
}

/**
 * Dog mode (icc/DogMode.kt): the same question before it starts, the same start and the same page as the other looks'
 * card (DogModeEntry), as one stock option.
 */
@Composable
private fun Dog(note: (String) -> Unit, trigger: @Composable (Boolean, () -> Unit) -> Unit) {
    val context = LocalContext.current
    val left = remember { java.util.concurrent.atomic.AtomicBoolean() }
    DisposableEffect(Unit) { onDispose { left.set(true) } }
    var confirm by remember { mutableStateOf(false) }
    val running by DogMode.state.collectAsState()
    trigger(running.active) {
        if (running.active) DogModeActivity.open(context)
        else {
            val why = DogMode.mayStart()
            if (why != null) note(why) else confirm = true
        }
    }
    if (!confirm) return
    var min by remember { mutableIntStateOf(DogMode.batteryMin(context)) }
    var starting by remember { mutableStateOf(false) }
    NovaAlertDialog(
        onDismissRequest = { if (!starting) confirm = false },
        title = { Text("Dog mode") },
        text = {
            Column {
                Text(DogModeLogic.CONFIRM)
                Text("Battery warning below", Modifier.padding(top = 16.dp, bottom = 10.dp))
                StockStepper("$min%", canLess = DogModeLogic.batteryMin(min - 5) != min, canMore = DogModeLogic.batteryMin(min + 5) != min) { up ->
                    min = DogModeLogic.batteryMin(if (up) min + 5 else min - 5)
                }
            }
        },
        confirmButton = {
            Button(enabled = !starting, onClick = {
                starting = true
                DogMode.setBatteryMin(context, min)
                val app = context.applicationContext
                val main = android.os.Handler(android.os.Looper.getMainLooper())
                // not in this page's scope: it starts even if the page is left meanwhile, and its own page (or why it
                // didn't start) still has to show
                kotlin.concurrent.thread(isDaemon = true, name = "dog-mode-start") {
                    val why = runCatching { DogMode.start(app) }.getOrElse { "Dog mode didn't start: ${it.message}" }
                    main.post {
                        starting = false; confirm = false
                        if (why == null) runCatching { DogModeActivity.open(app) }
                        else { note(why); if (left.get()) Messages.show(app, why, MessageIcon.WARNING) }
                    }
                }
            }) { Text("Start") }
        },
        dismissButton = { TextButton(enabled = !starting, onClick = { confirm = false }) { Text("Cancel") } },
    )
}
