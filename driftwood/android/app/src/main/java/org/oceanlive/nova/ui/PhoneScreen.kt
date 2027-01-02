package org.oceanlive.nova.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Demo
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.DriveConfirm
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.BackButtonService
import org.oceanlive.nova.icc.DriveOverlay
import org.oceanlive.nova.icc.Grants
import org.oceanlive.nova.icc.Setup
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.media.BtDevices
import org.oceanlive.nova.phone.BookRules
import org.oceanlive.nova.phone.CallRules
import org.oceanlive.nova.phone.Calls
import org.oceanlive.nova.phone.CallsUi
import org.oceanlive.nova.phone.EmergencyAsk
import org.oceanlive.nova.phone.Person
import org.oceanlive.nova.phone.PhoneBook
import org.oceanlive.nova.phone.Recent
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** The Phone page's words. */
internal object PhoneText {
    const val WHAT = "Shows your phone's contacts and recent calls. They stay in the car."
    const val NO_NAMES = "Driftwood may not read your contacts, so there are numbers in place of names"
    const val CARPLAY = "In CarPlay, call from CarPlay: the iPhone leaves the car's Bluetooth then"
    const val STANDS = "Turn it on while the car stands"
    const val MAYBE_NO_SOUND = "A call from this screen may have no sound in the car."
    val TO_COME = listOf("Recents" to "Your latest calls", "Contacts" to "Your phone's, from A to Z", "Keypad" to "In Park", "A card when it rings" to "Over any app, with Answer and Decline")
    fun callOnPhone(number: String) = "Call $number on your phone."
    fun ask(number: String) = "I can't reach my phone: ask it to call $number"

    /** Pure: when a call was: the time today, else the day too. */
    fun time(at: Long?, now: Date): String? {
        if (at == null) return null
        fun day(d: Date) = Calendar.getInstance().apply { time = d }.let { it.get(Calendar.YEAR) * 1000 + it.get(Calendar.DAY_OF_YEAR) }
        val t = Date(at)
        return SimpleDateFormat(if (day(t) == day(now)) "H:mm" else "d MMM, H:mm", Locale.US).format(t)
    }

    /** Pure: the line under a recent call's name. */
    fun line(r: Recent, label: String?, now: Date): String = listOfNotNull(label?.ifBlank { null },
        when (r.kind) { Recent.Kind.MISSED -> "Missed"; Recent.Kind.DECLINED -> "Declined"; else -> null }, if (r.times > 1) "${r.times} times" else null, time(r.at, now)).joinToString(", ")
}

/** Whether contacts, the keypad and the whole list are open now, and what is said when they aren't. */
internal data class PhoneOpen(val open: Boolean, val why: String?) {
    companion object {
        private const val SPEED_MS = 2_000L

        /** [speedKmh]: only one that was read. The vehicle's own is 0 where the car gives none, which isn't standing. */
        fun of(v: Vehicle?, speedKmh: Double? = org.oceanlive.nova.icc.HeadUnit.speedRead?.takeIf { (_, at) -> android.os.SystemClock.elapsedRealtime() - at in 0..SPEED_MS }?.first?.div(100.0)): PhoneOpen =
            CallRules.open(Driving.parked(v), Driving.gearRead(v), speedKmh).let { PhoneOpen(it, if (it) null else if (Driving.gearRead(v)) "In Park" else Driving.NO_GEAR) }
    }
}

/** Whether the Phone page is really drawn, in Driftwood's screen or its window: the open tab alone doesn't say so ([OpenTab] may name one that is hidden). */
internal object PhonePage {
    private var drawn by mutableIntStateOf(0)
    val up: Boolean get() = drawn > 0
    @Composable fun Here() = DisposableEffect(Unit) { drawn++; onDispose { drawn-- } }
}

/** Whether there is any call, as Compose state of its own: what only asks this isn't drawn again with every change of one. */
@Composable
internal fun rememberInCall(): Boolean = remember { Calls.ui.map { it.calls.isNotEmpty() }.distinctUntilChanged() }.collectAsState(Calls.ui.value.calls.isNotEmpty()).value

private enum class Part { DEMO, OFF, EMERGENCY, CALL, MORE, LISTS }

/** The Phone page: recent calls, contacts, a keypad, and in a call its keys (phone/Calls.kt). */
@Composable
fun PhoneScreen() {
    val context = LocalContext.current
    val switches by Calls.switches.collectAsState()
    val on = LocalInspectionMode.current && Calls.ui.value.on || remember(switches) { Calls.enabled(context) }
    val ui by Calls.ui.collectAsState()
    val book by PhoneBook.book.collectAsState()
    val open by remember { Hub.state.map { PhoneOpen.of(it.vehicle) }.distinctUntilChanged() }.collectAsState(PhoneOpen.of(Hub.state.value.vehicle))
    val demo by Demo.on.collectAsState()
    var more by rememberKept(Tab.PHONE, "PhoneScreen.more") { false }
    val toast = LocalToast.current
    // here and not in the part that has the key: that one is gone as soon as the page is on
    val turnOn = rememberPhoneSwitch { it?.let(toast) }
    PhonePage.Here()
    val part = when {
        demo -> Part.DEMO
        !on -> Part.OFF
        ui.emergency.let { it != null && it.step != EmergencyAsk.Step.CALLING } -> Part.EMERGENCY
        ui.calls.isNotEmpty() -> Part.CALL
        more -> Part.MORE
        else -> Part.LISTS
    }
    Box(if (Stock.on) Modifier.fillMaxSize() else Modifier.fillMaxSize().glass().padding(20.dp)) {
        Steady(part) { when (part) {
            Part.DEMO -> Middle("Phone", "Calls don't work with the Demo car")
            Part.OFF -> TurnOn(turnOn)
            Part.EMERGENCY -> EmergencyPage(ui, ui.emergency!!)
            Part.CALL -> CallScreen(ui)
            Part.MORE -> PhoneMore(ui, book) { more = false }
            Part.LISTS -> Lists(ui, book, open, turnOn) { more = true }
        } }
    }
}

@Composable
private fun Middle(title: String, line: String, keys: @Composable () -> Unit = {}) =
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 30.dp, vertical = 20.dp), Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Icon(NovaIcon.PHONE, if (Stock.on) Stock.colours.ink else NovaColors.Ink, 72.dp)
        PhoneWords(title, StockType.Section, Modifier.semantics { heading() }, bold = true, lines = 2, align = TextAlign.Center)
        PhoneQuiet(line, Modifier.widthIn(max = 760.dp), lines = 5, align = TextAlign.Center)
        keys()
    }

@Composable
internal fun PhoneButton(text: String, modifier: Modifier = Modifier, filled: Boolean = true, onClick: () -> Unit) =
    if (Stock.on) StockButton(text, modifier, filled, onClick = onClick) else BigButton(text, filled, modifier, onClick = onClick)

/**
 * Switches the page on and gets what it reads: through the bridge or the car's ADB, else Android's own question. Not while the
 * car is known to drive. Call it where the screen stays when the page is on: the answer to Android's question comes back here.
 */
@Composable
internal fun rememberPhoneSwitch(say: (String?) -> Unit): () -> Unit {
    val context = LocalContext.current
    if (LocalInspectionMode.current) return {}
    val toast = LocalToast.current
    fun after() { Calls.ui.value.phone?.let { PhoneBook.again(context, it) }; say(if (Grants.phoneBookGranted(context)) null else PhoneText.NO_NAMES) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { after() }
    // Android's question needs Driftwood's own screen, not its window over the driving lock
    val question = { if (DriveOverlay.showing) DriveOverlay.needsActivity?.invoke(); runCatching { ask.launch((Grants.PHONE_BOOK + Grants.PHONE).toTypedArray()) }.onFailure { after() }; Unit }
    return { if (Driving.knownDriving(Hub.state.value.vehicle)) toast(PhoneText.STANDS) else Calls.turnOn(context, question, ::after) }
}

@Composable
private fun TurnOn(tap: () -> Unit) {
    if (Stock.on) BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight), Arrangement.SpaceEvenly) {
            StockBlank(StockPic.PHONE, "Calls on this screen", PhoneText.WHAT, button = "Turn on", onClick = tap)
            for ((name, what) in PhoneText.TO_COME) Column(Modifier.padding(horizontal = 30.dp, vertical = 8.dp)) { StockHeading(name); PhoneQuiet(what, Modifier.padding(top = 6.dp)) }
        }
    }
    else Middle("Calls on this screen", PhoneText.WHAT) { PhoneButton("Turn on", onClick = tap) }
}

// ---------------------------------------------------------------- the lists

private const val RECENTS = 0
private const val CONTACTS = 1

@Composable
private fun Lists(ui: CallsUi, book: PhoneBook.Book, open: PhoneOpen, onAllow: () -> Unit, onMore: () -> Unit) {
    var tab by rememberKept(Tab.PHONE, "PhoneScreen.tab") { LAST_FOR_PREVIEW ?: RECENTS }
    var which by rememberKept<Person?>(Tab.PHONE, "PhoneScreen.which", saved = false) { null }
    val toast = LocalToast.current
    val shown = if (open.open) tab else RECENTS
    val dial = { number: String -> which = null; Calls.dial(number); Unit }
    val person = { p: Person -> if (p.numbers.size == 1) dial(p.numbers[0].second) else which = p }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            val names = listOf("Recents", "Contacts", "Keypad")
            val pick = { i: Int -> which = null; if (i == RECENTS || open.open) tab = i else toast(open.why ?: "") }
            if (Stock.on) StockSegments(names, shown, Modifier.weight(1f), onPick = pick)
            else Row(Modifier.weight(1f), Arrangement.spacedBy(12.dp)) { names.forEachIndexed { i, n -> ChoiceChip(n, i == shown, if (i == RECENTS || open.open) Modifier else Modifier.alpha(.45f)) { pick(i) } } }
            if (!Stock.on) ChoiceChip("More", false, onClick = onMore)
        }
        if (!open.open) PhoneQuiet("Contacts and keypad: ${open.why}", Modifier.padding(bottom = 10.dp), lines = 2)
        ui.note?.let { PhoneWords(it, StockType.Body, Modifier.padding(bottom = 10.dp), NovaColors.Warn, lines = 2) }
        if (open.open && !LocalInspectionMode.current) ButtonsHint()
        val p = which
        // a list that has just moved, or taken another's place, is the wrong one for a finger on its way too
        Box(Modifier.weight(1f).fillMaxWidth()) { Steady(listOf(ui.phone, p, shown, open, ui.note == null, book)) {
            when {
                ui.phone == null -> NoPhone(onMore)
                p != null -> Numbers(p, open.open, { which = null }, dial)
                shown == RECENTS -> Recents(ui, book, open.open, onAllow, person, dial)
                shown == CONTACTS -> Contacts(ui, book, onAllow, dial)
                else -> Keypad(dial)
            }
        } }
        if (Stock.on) Row(Modifier.fillMaxWidth().padding(top = 14.dp), Arrangement.End) { StockMoreKey(onClick = onMore) }
    }
}

/** The card over other apps needs the floating buttons' service: said, and switched on, where it is off. */
@Composable
private fun ButtonsHint() {
    val context = LocalContext.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(BackButtonService.isRunning() || Setup.backButtonOn(context)) }
    if (!on) Hint("With the floating Back and Home buttons on, a call also shows over other apps", "Switch on") {
        scope.launch {
            val why = withContext(Dispatchers.IO) { runCatching { Setup.turnOnBackButton(context) }.getOrDefault("") }
            if (why == null) on = true else if (!Setup.accessibilitySettings(context)) toast("Switch them on in Android's Settings, Accessibility")
        }
    }
}

/** A picture test's: which of the three is open. */
internal var LAST_FOR_PREVIEW: Int? = null

@Composable
private fun NoPhone(onPhones: () -> Unit) {
    val context = LocalContext.current
    val coastPlay = rememberCoastPlay()
    val here = rememberHere()
    val autoKit = remember { DriveConfirm.projectionApps.firstOrNull { runCatching { context.packageManager.getLaunchIntentForPackage(it) }.getOrNull() != null } }
    Middle("Connect your phone", if (coastPlay != null || autoKit != null) PhoneText.CARPLAY else "Pair it with the car by Bluetooth, and allow calls and contacts on it") {
        PhoneButton("Phones", onClick = onPhones)
        if (coastPlay != null) PhoneButton("Open CoastPlay", filled = false) { CoastPlayKey.tap(context, coastPlay, here) }
        else if (autoKit != null) PhoneButton("Open AutoKit", filled = false) { openApp(context, autoKit) }
    }
}

private fun openApp(c: Context, pkg: String) { runCatching { c.packageManager.getLaunchIntentForPackage(pkg)?.let { c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } } }

/** What is missing from the lists, and the key that helps. */
@Composable
private fun BookHint(ui: CallsUi, book: PhoneBook.Book, onAllow: () -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    when (book.state) {
        PhoneBook.State.NO_PERMISSION -> Hint(PhoneText.NO_NAMES, "Allow", onAllow)
        PhoneBook.State.NOT_ALLOWED_ON_PHONE -> Hint(BookRules.ASK_PHONE, "Read again") { ui.phone?.let { readAgain(context, it, toast) } }
        else -> Unit
    }
}

internal fun readAgain(c: Context, phone: String, say: (String) -> Unit) {
    PhoneBook.again(c, phone)
    BtDevices.contactsAgain(c, phone) { android.os.Handler(android.os.Looper.getMainLooper()).post { say("Turn your phone's Bluetooth off and on") } }
}

@Composable
private fun Hint(text: String, key: String, onClick: () -> Unit) = Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
    PhoneQuiet(text, Modifier.weight(1f)); PhoneButton(key, filled = false, onClick = onClick)
}

@Composable
private fun Recents(ui: CallsUi, book: PhoneBook.Book, open: Boolean, onAllow: () -> Unit, onPerson: (Person) -> Unit, onDial: (String) -> Unit) {
    val now = LocalNow.current ?: Date()
    val rows = book.recents.take(CallRules.rows(book.recents.size, open))
    LazyColumn(Modifier.fillMaxSize(), userScrollEnabled = open) {
        if (open) item("hint") { BookHint(ui, book, onAllow) }
        if (book.quick.isNotEmpty()) item("quick") {
            Row(Modifier.fillMaxWidth().padding(bottom = 18.dp), Arrangement.SpaceEvenly) {
                for (p in book.quick) Column(Modifier.width(150.dp).press(onClick = steady { onPerson(p) }).semantics { contentDescription = "Call ${p.name}" }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(110.dp).background(if (Stock.on) Stock.colours.on else NovaColors.CyanSoft, CircleShape), contentAlignment = Alignment.Center) {
                        PhoneWords(initials(p.name), StockType.Page, color = if (Stock.on) Stock.colours.onKey else NovaColors.Cyan, bold = true)
                    }
                    PhoneWords(p.name, StockType.Small, Modifier.padding(top = 8.dp), align = TextAlign.Center)
                }
            }
        }
        if (rows.isEmpty()) item("none") { PhoneQuiet(if (book.state == PhoneBook.State.LOADING || book.state == PhoneBook.State.EMPTY) "Reading..." else "No calls yet", Modifier.padding(20.dp)) }
        items(rows.size) { i ->
            val r = rows[i]
            val label = remember(book, r.number) { book.people.firstNotNullOfOrNull { p -> p.numbers.firstOrNull { r.number.isNotEmpty() && it.second.filter(Char::isDigit) == r.number.filter(Char::isDigit) }?.first } }
            // nobody can call back a number that isn't there
            Line(r.name ?: r.number.ifEmpty { CallText.NO_NUMBER }, PhoneText.line(r, label, now), r.number.isNotEmpty(), { onDial(r.number) }) {
                Icon(if (r.kind == Recent.Kind.OUT) NovaIcon.CALL_OUT else NovaIcon.CALL_IN, if (r.kind == Recent.Kind.MISSED) NovaColors.Bad else if (Stock.on) Stock.colours.ink else NovaColors.Muted, 34.dp)
            }
        }
    }
}

private fun initials(name: String): String = name.split(' ').filter { it.isNotEmpty() }.let { w -> (listOfNotNull(w.firstOrNull()) + listOfNotNull(w.lastOrNull().takeIf { w.size > 1 })).joinToString("") { it.take(1).uppercase() } }

@Composable
private fun Line(name: String, line: String, enabled: Boolean, onClick: () -> Unit, end: (@Composable () -> Unit)? = null, start: @Composable () -> Unit) =
    Row(Modifier.fillMaxWidth().then(if (enabled) Modifier.press(onClick = steady(onClick)) else Modifier).height(100.dp).padding(horizontal = 14.dp), Arrangement.spacedBy(22.dp), Alignment.CenterVertically) {
        Box(Modifier.size(50.dp), contentAlignment = Alignment.Center) { start() }
        Column(Modifier.weight(1f)) { PhoneWords(name, StockType.Title, bold = true); if (line.isNotEmpty()) PhoneQuiet(line, lines = 1) }
        end?.invoke()
    }

@Composable
private fun CallSign(says: String, onClick: () -> Unit) = Box(Modifier.size(80.dp).press(onClick = steady(onClick)).background(CallText.GREEN, CircleShape).semantics { contentDescription = says }, contentAlignment = Alignment.Center) {
    Icon(NovaIcon.PHONE, androidx.compose.ui.graphics.Color.White, 36.dp)
}

@Composable
private fun Contacts(ui: CallsUi, book: PhoneBook.Book, onAllow: () -> Unit, onDial: (String) -> Unit) {
    // not kept with the page: what is typed here goes nowhere, not even into Android's saved state
    var find by rememberKept(Tab.PHONE, "PhoneScreen.find", saved = false) { "" }
    var more by remember { mutableStateOf<Person?>(null) }
    val people = remember(book.people, find) { book.people.filter { p -> AppSearch.matches(p.name, find) || find.filter(Char::isDigit).let { d -> d.length >= 3 && p.numbers.any { d in it.second.filter(Char::isDigit) } } } }
    Column(Modifier.fillMaxSize()) {
        if (Stock.on) StockSearch(find, { find = it }, "Search contacts", Modifier.fillMaxWidth(), onClear = { find = "" })
        else androidx.compose.material3.OutlinedTextField(find, { find = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search contacts") })
        BookHint(ui, book, onAllow)
        if (people.isEmpty()) PhoneQuiet(if (book.state == PhoneBook.State.LOADING) "Reading..." else if (book.people.isNotEmpty()) "Nobody by that name" else "", Modifier.padding(20.dp))
        Steady(find to more) { LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp)) {
            items(people) { p ->
                val tap = { if (p.numbers.size == 1) onDial(p.numbers[0].second) else more = p.takeIf { it != more } }
                Line(p.name, p.numbers.singleOrNull()?.first ?: "${p.numbers.size} numbers", true, tap, end = { if (p.numbers.size == 1) CallSign("Call ${p.name}", tap) }) {
                    Box(Modifier.size(50.dp).background(if (Stock.on) Stock.colours.control else NovaColors.haze(0x1A), CircleShape), contentAlignment = Alignment.Center) { PhoneWords(initials(p.name), StockType.Small) }
                }
                if (more == p) for ((label, n) in p.numbers) Line(n, label, true, { onDial(n) }, end = { CallSign("Call $label") { onDial(n) } }) {}
            }
        } }
    }
}

/** Somebody of the quick row with several numbers: which one. */
@Composable
private fun Numbers(p: Person, open: Boolean, onBack: () -> Unit, onDial: (String) -> Unit) = Column(Modifier.fillMaxSize()) {
    if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler { onBack() }
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) { PhoneWords(p.name, StockType.Section, Modifier.weight(1f), bold = true); PhoneButton("Back", filled = false, onClick = onBack) }
    for ((label, n) in p.numbers.take(CallRules.rows(p.numbers.size, open))) Line(n, label, true, { onDial(n) }, end = { CallSign("Call $label") { onDial(n) } }) {}
}

@Composable
private fun Keypad(onDial: (String) -> Unit) {
    var number by rememberKept(Tab.PHONE, "PhoneScreen.number", saved = false) { "" }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 700.dp && maxHeight >= 640.dp
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight), Arrangement.spacedBy(if (wide) 22.dp else 8.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            Row(Modifier.width(if (wide) 560.dp else 280.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                PhoneWords(number.ifEmpty { "Type a number" }, if (wide) 40.sp else 26.sp, Modifier.weight(1f), align = TextAlign.Center)
                if (number.isNotEmpty()) PhoneButton("Clear", filled = false) { number = number.dropLast(1) }
            }
            KeyPad(wide) { if (number.length < 32) number += it }
            CallKey("Call", NovaIcon.PHONE, Modifier.width(if (wide) 430.dp else 272.dp).height(if (wide) 100.dp else 60.dp), CallText.GREEN, number.isNotEmpty(), wide = true) { onDial(number) }
        }
    }
}

// ---------------------------------------------------------------- emergency numbers

/** At once, whatever else is on: the car doesn't call emergency numbers well, the phone does. */
@Composable
private fun EmergencyPage(ui: CallsUi, e: EmergencyAsk) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 30.dp, vertical = 20.dp), Arrangement.spacedBy(24.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
    PhoneWords(PhoneText.callOnPhone(e.number), 60.sp, Modifier.semantics { heading() }, bold = true, lines = 3, align = TextAlign.Center)
    PhoneWords(PhoneText.MAYBE_NO_SOUND, StockType.Section, lines = 3, align = TextAlign.Center)
    if (ui.phone != null) when (e.step) {
        EmergencyAsk.Step.ASKING -> PhoneQuiet("Asking your phone...")
        else -> {
            if (e.step == EmergencyAsk.Step.FAILED) PhoneWords("Your phone didn't start the call.", StockType.Section, color = NovaColors.Warn, lines = 2, align = TextAlign.Center)
            CallKey(PhoneText.ask(e.number), null, Modifier.fillMaxWidth().widthIn(max = 900.dp).height(110.dp), CallText.RED, wide = true) { Calls.askPhoneForEmergency(e.number) }
        }
    }
    PhoneButton("Back", filled = false) { Calls.closeEmergency() }
    // another call that runs meanwhile can still be ended from here
    ui.front?.let { c -> Steady(keysOf(ui.calls)) { CallBar(ui, c, Modifier.fillMaxWidth().widthIn(max = 900.dp)) } }
}

// ---------------------------------------------------------------- More

@Composable
private fun PhoneMore(ui: CallsUi, book: PhoneBook.Book, onBack: () -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler { onBack() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), Arrangement.spacedBy(18.dp)) {
        PhoneButton("Back", filled = false, onClick = onBack)
        if (ui.phones.size > 1) {
            PhoneWords("Call with", StockType.Title, bold = true)
            for (p in ui.phones) PhoneButton(phoneName(p) ?: "Phone", Modifier.fillMaxWidth(), filled = p == ui.phone) { Calls.choose(p) }
        }
        if (LocalInspectionMode.current) Unit else {
            val paired by BtDevices.paired.collectAsState()
            for (d in paired) if (d.phone && !d.calls) PhoneButton("Use ${d.name} for calls", filled = false) { BtDevices.connectCalls(d.address) }
            BluetoothPanel(Modifier.fillMaxWidth())
        }
        if (ui.phone != null) Hint(if (book.people.isEmpty()) BookRules.ASK_PHONE else "${book.people.size} contacts", "Read again") { readAgain(context, ui.phone, toast) }
        LaunchedEffect(Unit) { Calls.look() }
        PhoneWheel()
    }
}
