package org.oceanlive.nova.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.CarProfileModel
import org.oceanlive.nova.icc.CarProfiles
import org.oceanlive.nova.icc.ClimateControl
import org.oceanlive.nova.media.BtDevices
import org.oceanlive.nova.profile.Profile
import org.oceanlive.nova.profile.Profiles
import org.oceanlive.nova.profile.WhoDrives
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.OutlinedButton

/*
 * Every driver's own phone, key and climate (profile/WhoDrives.kt, icc/CarProfiles.kt): the line that says who got in, the
 * section "Knows you by your phone" in Settings, Profiles, and "My climate". The phone's address never shows.
 */

/** How long the line about who got in stays. */
private const val KNOWN_MS = 8_000L

/** Where that line stands over every page: at the top, under the clock and Driftwood's short messages. */
@Composable
internal fun BoxScope.knownPlace(): Modifier {
    // a low screen has Home's own line a little further down
    val low = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 600
    // the CoastPlay key's answer stands there too (ui/StockFrame.kt), and keeps its line
    val answer = CoastPlayKey.line.collectAsState().value != null && Stock.on
    return Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = (if (low) 56.dp else 90.dp) + (if (!answer) 0.dp else if (low) 88.dp else 70.dp), start = 20.dp, end = 20.dp)
}

/** "Jane is driving. Known by your phone", with "Change", for a few seconds after somebody was known. */
@Composable
internal fun ProfileKnownHost(modifier: Modifier = Modifier) {
    val s by Profiles.state.collectAsState()
    val known = s.known ?: return
    val p = s.profiles.firstOrNull { it.id == known.id } ?: return
    LaunchedEffect(known) { delay((KNOWN_MS - (android.os.SystemClock.elapsedRealtime() - known.at)).coerceIn(0, KNOWN_MS)); Profiles.knownSeen() }
    KnownLine(p, known.by, modifier) { Profiles.knownSeen(); Profiles.showPicker() }
}

@Composable
internal fun KnownLine(p: Profile, by: WhoDrives.By, modifier: Modifier = Modifier, onChange: () -> Unit) {
    val c = Stock.colours
    val stock = Stock.on
    Row(modifier.widthIn(max = 760.dp).background(if (stock) c.control else NovaColors.Panel.copy(alpha = 1f), RoundedCornerShape(if (stock) 45.dp else 40.dp)).padding(horizontal = 18.dp, vertical = 10.dp)
        .semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        ProfileInitial(p, 52.dp)
        Column(Modifier.weight(1f, fill = false)) {
            Text("${p.name} is driving", color = if (stock) c.ink else NovaColors.Ink, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = if (stock) stockHeading(StockType.Body) else NovaType.Lead,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (by == WhoDrives.By.PHONE) "Known by the phone" else "Known by the key", color = if (stock) c.quiet else NovaColors.Muted, fontFamily = Body, fontSize = if (stock) StockType.Small else NovaType.Secondary)
        }
        OutlinedButton(onClick = onChange) { Text("Change") }
    }
}

/** Pure: how the car knows a driver, in a few words ([key]: the number of their key). */
internal fun knownWords(p: Profile, key: Int?): String =
    listOfNotNull(p.phoneName?.takeIf { p.phone != null } ?: p.phone?.let { Lang.t("A phone") }, key?.let { Lang.t("Key $it") }).joinToString(" · ").ifEmpty { Lang.t("Not yet") }

/** Settings, Profiles: the phone or key of each driver. */
@Composable
internal fun KnowsYou(profiles: List<Profile>) {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    val icc = LocalPlatform.current == org.oceanlive.nova.Platform.ICC
    val climates by CarProfiles.profiles.collectAsState()
    LaunchedEffect(Unit) { if (!preview) withContext(Dispatchers.IO) { CarProfiles.load(context) } }
    var open by remember { mutableStateOf<String?>(null) }
    SettingTitle("Knows you by your phone", Modifier.padding(top = 18.dp), size = NovaType.Lead, line = "Picks you by itself when you get in, by your phone or your key")
    if (!Stock.on) SettingNote("The driver whose phone connects, or whose key is in the car, is chosen by itself in the first minute after the car starts, before it moves: " +
        "their look and places, and their own climate if they saved one. Two of you at once: Driftwood asks, as before. Which phone it is stays in this car.")
    for (p in profiles) {
        val words = knownWords(p, p.climate?.let { id -> climates.firstOrNull { it.id == id }?.fobSlot })
        val button = @Composable { OutlinedButton(onClick = { open = p.id }) { Text("Choose") } }
        if (Stock.on) StockListRow(p.name, words, air = 22.dp) { button() }
        else Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { androidx.compose.material3.Text(p.name, fontSize = NovaType.Body, color = NovaColors.Ink); Text(words, fontSize = NovaType.Secondary, color = NovaColors.Muted) }
            button()
        }
    }
    profiles.firstOrNull { it.id == open }?.let { p ->
        LaunchedEffect(Unit) { BtDevices.start(context) }
        val phones by BtDevices.paired.collectAsState()
        // the key that is in the car now, read once as this opens
        val key by produceState<Int?>(null) { if (icc && !preview) value = withContext(Dispatchers.IO) { runCatching { CarProfiles.readFob() }.getOrNull() } }
        val scope = rememberCoroutineScope()
        val toast = LocalToast.current
        // a new phone is paired from here too: how that goes, and what was found, until this closes
        var pairs by remember { mutableStateOf(false) }
        val status by BtDevices.status.collectAsState()
        val found by BtDevices.found.collectAsState()
        NovaDialog(onDismissRequest = { open = null }) {
            KnownChoice(p, phones.filter { it.phone }, p.climate?.let { id -> climates.firstOrNull { it.id == id }?.fobSlot }, key,
                onPhone = { d -> Profiles.setPhone(p.id, d?.address, d?.name) },
                onKey = { k -> scope.launch { withContext(Dispatchers.IO) { setKey(context, p, k) }?.let { toast("The key wasn't saved. $it") } } },
                // only the pairing: where the music plays from stays as it is
                onPair = { pairs = true; BtDevices.openPairing(context) },
                pairing = if (pairs) Pairing(status, found.filter { f -> f.phone && phones.none { it.address == f.address } }) { BtDevices.pair(it.address) } else null) { open = null }
        }
    }
}

/** A phone being paired: how that goes ([status]), and the phones around the car, to pick one. */
internal class Pairing(val status: String, val found: List<BtDevices.Device>, val onPick: (BtDevices.Device) -> Unit)

/** The phones that are paired, and the key in the car now ([mine]: the one this driver has, [now]: the one the car reports). */
@Composable
internal fun KnownChoice(p: Profile, phones: List<BtDevices.Device>, mine: Int?, now: Int?, onPhone: (BtDevices.Device?) -> Unit, onKey: (Int?) -> Unit, onPair: () -> Unit, pairing: Pairing? = null, onDone: () -> Unit) {
    val stock = Stock.on
    val c = Stock.colours
    Column(Modifier.background(if (stock) c.body else NovaColors.Panel.copy(alpha = 1f), if (stock) RoundedCornerShape(20.dp) else rounded(28.dp)).padding(if (stock) 32.dp else 22.dp).heightIn(max = 860.dp)) {
        Text("How the car knows ${p.name}", color = if (stock) c.ink else NovaColors.Ink, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = if (stock) stockHeading(StockType.Section) else NovaType.Lead)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = 14.dp)) {
            for (d in phones) PickRow(d.name, d.address == p.phone) { onPhone(if (d.address == p.phone) null else d) }
            // a phone that isn't paired any more can still be taken away
            if (p.phone != null && phones.none { it.address == p.phone }) PickRow(p.phoneName ?: "A phone", true, "Not paired any more") { onPhone(null) }
            if (phones.isEmpty() && p.phone == null) Text("No phone is paired with the car yet", Modifier.padding(vertical = 12.dp), color = NovaColors.Muted, fontFamily = Body, fontSize = if (stock) StockType.Body else NovaType.Body)
            for (k in listOfNotNull(mine, now).distinct()) PickRow("Key $k", k == mine, if (k == now) "The one in the car now" else null, guess = !CarProfiles.KEY_CONFIRMED) { onKey(if (k == mine) null else k) }
            if (pairing != null) {
                if (pairing.status.isNotEmpty()) Text(pairing.status, Modifier.padding(top = 18.dp, bottom = 6.dp), color = NovaColors.Muted, fontFamily = Body, fontSize = if (stock) StockType.Small else NovaType.Secondary)
                for (d in pairing.found) PickRow(d.name, false, "New, tap to pair it") { pairing.onPick(d) }
            }
        }
        Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onDone) { Text("Done") }
            OutlinedButton(onClick = onPair) { Text("Pair a phone") }
        }
    }
}

/** One of several, a ring at its end: full while it is chosen. [guess]: what the car says about it isn't confirmed yet. */
@Composable
private fun PickRow(name: String, on: Boolean, sub: String? = null, guess: Boolean = false, onClick: () -> Unit) {
    val stock = Stock.on
    val c = Stock.colours
    val ink = if (stock) c.ink else NovaColors.Ink
    val lit = if (stock) c.on else NovaColors.Cyan
    Row(Modifier.fillMaxWidth().press(role = Role.Checkbox, onClick = onClick).semantics { selected = on }.heightIn(min = 72.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(name, Modifier.weight(1f, fill = false), color = ink, fontFamily = Body, fontSize = if (stock) StockType.Body else NovaType.Lead, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (guess) UnconfirmedTag()
            }
            if (sub != null) Text(sub, color = NovaColors.Muted, fontFamily = Body, fontSize = if (stock) StockType.Small else NovaType.Secondary)
        }
        Box(Modifier.size(34.dp).drawBehind {
            drawCircle(if (on) lit else ink.copy(alpha = .5f), size.minDimension / 2 - 2.dp.toPx(), style = Stroke(2.5.dp.toPx()))
            if (on) drawCircle(lit, size.minDimension / 2 - 8.dp.toPx())
        })
    }
}

/** The climates that belong to another driver than [p]. */
private fun othersClimates(p: Profile): Set<String> = Profiles.state.value.profiles.filter { it.id != p.id }.mapNotNull { it.climate }.toSet()

/**
 * [key] is [p]'s from now on (null: none any more): it is kept with their own climate ([CarProfileModel.giveKey]). Null when saved,
 * else why not. Off the main thread.
 */
private fun setKey(context: Context, p: Profile, key: Int?): String? {
    val (own, others) = CarProfileModel.giveKey(CarProfiles.load(context), p.climate, othersClimates(p), p.name, key, CarProfiles.newId()) ?: return null
    CarProfiles.save(context, own)?.let { return it }
    for (o in others) CarProfiles.save(context, o)
    Profiles.setClimate(p.id, own.id)
    return null
}

// ---- my climate ----

/** Pure: a saved climate in a few words: "72° and 70°, air to the face, vents". */
internal fun climateWords(c: CarProfileModel.Climate, fahrenheit: Boolean): String = buildList {
    listOfNotNull(c.driverC, c.passengerC).map { ClimateControl.tempDisplay(it, fahrenheit) }.distinct().let { if (it.isNotEmpty()) add(it.joinToString(" and ")) }
    if (c.autoStatus == 1) add("AUTO") else if (c.acStatus == 1) add("A/C")
    c.fanLevel?.let { add("fan $it") }
    ClimateControl.airflowLabel(c.airflow)?.let { add("air to the ${it.lowercase()}") }
    if (c.vents.isNotEmpty()) add("vents")
}.joinToString(", ").ifEmpty { "nothing yet" }

/** [climateWords] with each part in the current language, for the line under My climate. */
internal fun climateWordsShown(c: CarProfileModel.Climate, fahrenheit: Boolean): String = buildList {
    listOfNotNull(c.driverC, c.passengerC).map { ClimateControl.tempDisplay(it, fahrenheit) }.distinct().let { if (it.isNotEmpty()) add(it.joinToString(Lang.t(" and "))) }
    if (c.autoStatus == 1) add("AUTO") else if (c.acStatus == 1) add("A/C")
    c.fanLevel?.let { add(Lang.t("fan $it")) }
    ClimateControl.airflowLabel(c.airflow)?.let { add(Lang.t("air to the ${it.lowercase()}")) }
    if (c.vents.isNotEmpty()) add(Lang.t("vents"))
}.joinToString(", ").ifEmpty { Lang.t("nothing yet") }

/** The climate as it is now becomes the driver's own; the words for it. */
internal suspend fun saveMyClimate(context: Context, fahrenheit: Boolean): String = withContext(Dispatchers.IO) {
    val s = Profiles.state.value
    val me = s.driver ?: return@withContext "Choose a driver first"
    val got = CarProfiles.capture()
    if (got.climate.isEmpty) return@withContext "The climate can't be read right now"
    val p = CarProfileModel.mine(CarProfiles.load(context), me.climate, othersClimates(me), me.name, CarProfiles.newId(), got)
    CarProfiles.save(context, p)?.let { return@withContext it }
    Profiles.setClimate(me.id, p.id)
    "Saved for ${me.name}: ${climateWordsShown(p.climate, fahrenheit)}"
}

/** The climate pages' key that makes the climate as it is now the driver's own ([saveMyClimate]); a second tap waits for the first. What came of it is said as a toast. */
@Composable
internal fun rememberSaveMyClimate(): () -> Unit {
    val context = LocalContext.current
    val toast by rememberUpdatedState(LocalToast.current)
    val fahrenheit by rememberUpdatedState(cabinFahrenheit())
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    return { if (!busy) { busy = true; scope.launch { try { toast(saveMyClimate(context, fahrenheit)) } finally { busy = false } } } }
}

/** Where the steering wheel stands ([now], read from the car) becomes [id]'s own, as long as they drive; the words for it. */
internal suspend fun saveMyWheel(context: Context, id: String, now: org.oceanlive.nova.icc.PositionValues? = null): String = withContext(Dispatchers.IO) {
    val me = Profiles.state.value.driver?.takeIf { it.id == id } ?: return@withContext "Choose a driver first"
    val p = CarProfileModel.of(CarProfiles.load(context), me.climate, othersClimates(me), me.name) ?: CarProfileModel.Profile(CarProfiles.newId(), CarProfileModel.cleanName(me.name))
    val kept = org.oceanlive.nova.icc.DriverPositions.update(p, setOf(org.oceanlive.nova.icc.PositionGroup.WHEEL), now ?: org.oceanlive.nova.icc.DriverPositions.read())
        ?: return@withContext "The steering wheel position can't be read right now"
    if (Profiles.state.value.driver?.id != id) return@withContext "Choose a driver first"        // changed while the wheel was read
    CarProfiles.save(context, kept)?.let { return@withContext it }
    Profiles.setClimate(me.id, kept.id)
    "Steering wheel position saved for ${me.name}"
}

/** Where the wheel stands for [id], as saved; empty: not yet. */
internal fun myWheel(context: Context, id: String): org.oceanlive.nova.icc.PositionValues {
    val me = Profiles.state.value.driver?.takeIf { it.id == id } ?: return emptyMap()
    return CarProfileModel.of(CarProfiles.load(context), me.climate, othersClimates(me), me.name)?.let { org.oceanlive.nova.icc.DriverPositions.saved(it) }.orEmpty()
}

/** What that key is called, for who can't see its sign. */
internal const val SAVE_MY_CLIMATE = "Save my climate"

/** "My climate": saves it as it is now, sets it, and leads to everyone's ([onAll]). [buttons] gets the line about it and its buttons. */
@Composable
internal fun MyClimate(onAll: () -> Unit, buttons: @Composable (line: String, content: @Composable () -> Unit) -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val preview = LocalInspectionMode.current
    val scope = rememberCoroutineScope()
    val fahrenheit = cabinFahrenheit()
    LaunchedEffect(Unit) { if (!preview) withContext(Dispatchers.IO) { CarProfiles.load(context) } }
    val s by Profiles.state.collectAsState()
    val list by CarProfiles.profiles.collectAsState()
    // one saved under their name before the drivers had their own is shown as theirs, and is with the first tap on it
    val own = s.current?.let { me -> CarProfileModel.of(list, me.climate, othersClimates(me), me.name) }
    val mine = own?.takeIf { !it.climate.isEmpty }
    var busy by remember { mutableStateOf(false) }
    fun run(job: suspend () -> String) { if (!busy) { busy = true; scope.launch { toast(job()); busy = false } } }
    buttons(mine?.let { climateWordsShown(it.climate, fahrenheit).replaceFirstChar { c -> c.uppercaseChar() } } ?: "Set the air the way you like it, then save it") {
        Button(enabled = !busy, onClick = { run { saveMyClimate(context, fahrenheit) } }) { Text("Save now") }
        if (mine != null) OutlinedButton(enabled = !busy, onClick = { run { s.current?.let { Profiles.setClimate(it.id, mine.id) }; stockReport(withContext(Dispatchers.IO) { CarProfiles.apply(mine) }) } }) { Text("Use mine") }
        OutlinedButton(onClick = onAll) { Text("All") }
    }
    val driver = s.driver
    if (driver != null && !preview && LocalPlatform.current == org.oceanlive.nova.Platform.ICC && !LocalHardware.current) {
        var show by remember(driver.id) { mutableStateOf(false) }
        OutlinedButton(enabled = !busy, onClick = { show = true }) { Text("Seat, mirrors & steering wheel") }
        if (show) {
            val starting = remember(driver.id) { own ?: CarProfileModel.Profile(CarProfiles.newId(), driver.name) }
            DriverPositionGuide(starting, { show = false }) { updated ->
                withContext(Dispatchers.IO) {
                    val current = Profiles.state.value.current
                    val latest = CarProfileModel.of(CarProfiles.load(context), driver.climate, othersClimates(driver), driver.name)
                    if (current?.id != driver.id || current.climate != driver.climate || latest != own ||
                        (latest != null && latest != starting)) "Driver changed. Reopen positions."
                    else CarProfiles.save(context, updated) ?: kotlin.run {
                        Profiles.setClimate(driver.id, updated.id)
                        null
                    }
                }
            }
        }
    }
}
