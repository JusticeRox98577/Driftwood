package org.oceanlive.nova.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.*
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.icc.OffPeak
import org.oceanlive.nova.nav.GpsStatus
import org.oceanlive.nova.ui.kit.OutlinedButton
import java.time.LocalDate
import java.time.Month
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

/** What a kWh costs: the home plan with its hours (a utility's, or the driver's own) and the prices on the road. */

/** Pictures and tests: what of the plan is open. */
internal enum class PlanView { PLAN, HOURS, UTILITIES, PLANS }
internal class RatePreview(val view: PlanView, val typed: String = "", val utilities: List<RateBook.Utility> = emptyList(), val plans: List<RateBook.Plan> = emptyList(), val today: LocalDate? = null,
    val areas: UtilityAreas? = null, val at: LatLon? = null, val note: String? = null, val now: Tariff? = null)
internal val LocalRatePreview = staticCompositionLocalOf<RatePreview?> { null }

@Composable private fun RateTile(name: String, price: Double?, modifier: Modifier, mark: Float? = null, edit: () -> Unit) {
    val tint = energyAccent
    Column(modifier.background(energyInk.copy(alpha = .075f), RoundedCornerShape(18.dp))
        .clickable(onClickLabel = "Edit $name", onClick = edit).padding(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (mark != null) Box(Modifier.size(16.dp).background(priceColor(mark), RoundedCornerShape(4.dp)))
            Text(name, color = energyQuiet, fontSize = 22.sp)
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 51.dp), verticalAlignment = Alignment.CenterVertically) {
            if (price == null) Text("+ Set rate", color = tint, fontSize = 27.sp, fontWeight = FontWeight.SemiBold)
            else {
                BoxWithConstraints(Modifier.weight(1f)) {
                    val label = energyMoney.rate(price)
                    val size = (maxWidth.value / (.64f * label.length)).coerceIn(17f, 32f)
                    Text(label, color = energyInk, fontSize = size.sp, fontWeight = FontWeight.SemiBold)
                }
                Canvas(Modifier.size(26.dp)) {
                    val u = size.width / 24f
                    drawLine(tint, Offset(5*u,19*u), Offset(18*u,6*u), 5*u)
                    drawLine(tint, Offset(19*u,5*u), Offset(21*u,3*u), 5*u)
                    drawCircle(tint, u, Offset(3*u,21*u))
                }
            }
        }
    }
}

/** A price to type: what it is called, what it is now, and where it goes. */
private class RateEdit(val name: String, val now: Double?, val save: (Double) -> Unit)

/** The rates by themselves, as the charge schedule opens them. */
@Composable internal fun RatesPage() {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    var rates by remember { mutableStateOf(if (preview) ChargeRates() else ChargeRates.read(context)) }
    EnergyNumberHost {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            RateSettings(rates) { rates = it; if (!preview) ChargeRates.save(context, it) }
        }
    }
}

@Composable internal fun RateSettings(r: ChargeRates, save: (ChargeRates)->Unit) {
    val preview = LocalRatePreview.current
    var editor by remember { mutableStateOf<RateEdit?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var view by rememberKept(Tab.BATTERY, "ElectricityRates.view") { preview?.view ?: PlanView.PLAN }
    if (view == PlanView.UTILITIES || view == PlanView.PLANS) {
        PlanPicker(view == PlanView.PLANS, { view = PlanView.PLAN }) { t ->
            // the plan is for home: an AC charge goes by it, unless the driver said otherwise before
            save(r.copy(home = t, ac = r.ac ?: ChargeSource.Home)); view = PlanView.PLAN
        }
        return
    }
    var hasHome by remember { mutableStateOf(false) }
    Column(tile) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Heading("Electricity rates") }
            val currency = energyMoney.code
            Dropped("Currency", currency, { Text(currency) }) { close ->
                val choices = EnergyMoney.choices
                DropList(choices, choices.indexOf(currency).takeIf { it >= 0 }, null) { i ->
                    TripLog.setCurrencyCode(choices[i])
                    close()
                }
            }
        }
    }
    HomePlan(r.home, view == PlanView.HOURS, { view = if (it) PlanView.HOURS else PlanView.PLAN }, { view = PlanView.UTILITIES }, { editor = it }, { ChargeHomeRow { hasHome = it } }) { t ->
        // the first price of the home plan: from now on an AC charge goes by it, as with a utility's
        save(r.copy(home = t, ac = r.ac ?: ChargeSource.Home.takeIf { r.home.prices.all { it == null } && t.prices.any { it != null } }))
    }
    Column(tile) {
        Heading("Optional rates")
        Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            RateTile("Public AC", r.publicAc, Modifier.weight(1f)) { editor = RateEdit("Public AC", r.publicAc) { save(r.copy(publicAc = it)) } }
            RateTile("DC fast", r.fast, Modifier.weight(1f)) { editor = RateEdit("DC fast", r.fast) { save(r.copy(fast = it)) } }
        }
        val selected = (r.ac ?: ChargeSource.Home).label
        // where Home is known, the place decides
        if (!hasHome) Row(Modifier.fillMaxWidth().clickable { choosing = !choosing }.padding(vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("Use for AC charging", Modifier.weight(1f), color = energyInk, fontSize = 23.sp)
            Text(Lang.t(selected) + if (choosing) "  ▴" else "  ▾", color = energyAccent, fontSize = 24.sp)
        }
        if (choosing && !hasHome) EnergyTabs(listOf("Home AC","Public AC"), selected) { label ->
            save(r.copy(ac=ChargeSource.entries.find { it.label == label }))
            choosing = false
        }
        val context = LocalContext.current
        var asks by remember { mutableStateOf(ChargeAsk.on(context)) }
        SettingSwitch("Ask when charging starts", "A card with the place and the price, to change them. It goes away by itself.", asks, { asks = it; ChargeAsk.set(context, it) }, Modifier.padding(top = 14.dp))
    }
    editor?.let { e -> EnergyNumberDialog("${Lang.t(e.name)} · ${energyMoney.code}/kWh", e.save, e.now) { editor = null } }
}

/** The home plan: where [home] is, whose the plan is, its prices, and the day with them for weekdays and weekends; [hours]: opened to change them. */
@Composable private fun HomePlan(t: Tariff, hours: Boolean, open: (Boolean) -> Unit, choose: () -> Unit, edit: (RateEdit) -> Unit, home: @Composable () -> Unit, save: (Tariff) -> Unit) {
    val context = LocalContext.current
    val today = LocalRatePreview.current?.today ?: LocalDate.now()
    val h24 = remember(context) { runCatching { android.text.format.DateFormat.is24HourFormat(context) }.getOrDefault(true) }
    var chosen by remember { mutableIntStateOf(t.months[today.monthValue - 1]) }
    val season = chosen.coerceIn(t.seasons.indices)
    val s = t.seasons[season]
    val all = t.numbers(s)
    val names = priceNames(all.size)
    val driving = Driving.knownDriving(Hub.state.collectAsState().value.vehicle)
    fun name(n: Int) = names?.get(all.indexOf(n)) ?: "Price ${all.indexOf(n) + 1}"
    Column(tile) {
        Heading("Home plan")
        home()
        Spacer(Modifier.height(22.dp))
        val whose: @Composable () -> Unit = {
            PlanName(t.plan ?: Lang.t("Your own rates"), 23)
            t.utility?.let { PlanName(it, 20, energyQuiet) }
        }
        val utility = t.utility
        if (utility == null) whose()
        else {
            val listed = LocalRatePreview.current?.utilities
            val number by produceState(listed?.let { l -> l.firstOrNull { it.name == utility }?.number.orEmpty() }, utility) { if (listed == null) value = withContext(Dispatchers.IO) { RateBook.number(context, utility) } }
            WithIcon(number) { whose() }
        }
        if (t.utility != null) {
            // what the list has for it today: its dates while nothing differs, and its prices on a tap
            val preview = LocalRatePreview.current
            val now by key(t.utility, t.plan, t.part) { produceState(preview?.now) { if (preview == null) value = withContext(Dispatchers.IO) { RateBook.today(context, t) } } }
            val fresh = now?.takeIf { t.untouched }
            val changed = fresh != null && t.changedIn(fresh)
            PlanAge(if (fresh != null && !changed) fresh else t, today)
            if (fresh != null && changed) Row(Modifier.padding(top = 10.dp)) { EnergyLink("New prices: ${priceRange(fresh)}. Use them  ›", energyAccent) { if (!driving) save(fresh) } }
        }
        if (t.part) PlanNote("Listed as delivery only: add the supply price if your bill is higher", NovaColors.Warn)
        if (t.tiered) PlanNote("Only the first price step is used")
        if (t.demand) PlanNote("The charge for peak power isn't included")
        Row(Modifier.padding(top = 10.dp)) { EnergyLink("Choose your utility  ›", energyInk) { if (!driving) choose() } }
        if (driving) PlanNote("In Park only")
        if (t.seasons.size > 1) Box(Modifier.padding(top = 16.dp)) { EnergyTabs(t.seasons.indices.map { seasonName(t, it) }, seasonName(t, season)) { label -> chosen = t.seasons.indices.first { seasonName(t, it) == label } } }
        PlanBars(t, s, h24)
        Column(Modifier.padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val across = if (all.size == 3) 3 else 2
            for (row in all.chunked(across)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                for (n in row) RateTile(name(n), t.prices[n], Modifier.weight(1f), dearness(all, n)) { edit(RateEdit(name(n), t.prices[n]) { save(t.withPrice(n, it)) }) }
                if (row.size < across && all.size > across) Spacer(Modifier.weight((across - row.size).toFloat()))
            }
        }
        Row(Modifier.padding(top = 14.dp)) { EnergyLink(if (hours) "Done" else "Change the hours  ›", energyInk) { open(!hours) } }
        if (hours) PlanHours(t, season, { chosen = it }, ::name, h24, save)
        Text("The charging schedule uses these hours only when it is set to Cheapest.",
            modifier = Modifier.padding(top = 14.dp),color=energyQuiet,fontSize=20.sp)
        Text("Used for solar savings, for charges without a price of their own, and for driving costs until your charges have one. Changing currency keeps all amounts unchanged.",
            color = energyQuiet, fontSize = 20.sp, modifier = Modifier.padding(top = 12.dp))
        if (t.utility != null) Text(RateBook.CREDIT, color = energyQuiet, fontSize = NovaType.Label, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable private fun PlanNote(words: String, color: androidx.compose.ui.graphics.Color = energyQuiet) = Text(words, color = color, fontSize = 20.sp, modifier = Modifier.padding(top = 4.dp))

/** A utility's or a plan's own name, in no language but its own. */
@Composable internal fun PlanName(name: String, size: Int, color: androidx.compose.ui.graphics.Color = energyInk, weight: FontWeight? = null, lines: Int = Int.MAX_VALUE) =
    androidx.compose.material3.Text(name, color = color, fontSize = size.sp, lineHeight = (size * 1.3f).sp, fontFamily = Body, fontWeight = weight, maxLines = lines, overflow = TextOverflow.Ellipsis)

private fun day(d: LocalDate) = d.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
/** "Price of December 2026": the month before the one from which it is another. */
private fun priceOf(t: Tariff) = "Price of ${t.changes!!.minusMonths(1).format(DateTimeFormatter.ofPattern("LLLL yyyy"))}"
/** Since when it is in force; whether it was checked in the utility's tariff, as long as it is that plan; one that nobody has looked at for long says so. */
@Composable private fun PlanAge(t: Tariff, today: LocalDate) {
    val updated = t.updated
    if (t.since != null) PlanNote("In force since ${day(t.since)}")
    if (t.untouched && t.over(today)) PlanNote(priceOf(t), NovaColors.Warn)
    else if (updated != null && t.untouched && t.surelyNow(today)) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PlanNote("Checked in ${updated.year}"); Icon(NovaIcon.CHECK, energyQuiet, 22.dp)
    }
    if (updated != null && oldPlan(updated, today)) PlanNote("Old, from ${updated.year}: check the prices on your bill", NovaColors.Warn)
}

/** The hours of a season by hand: each part's start and price, for weekdays and weekends; the months; and the days that count as weekend. */
@Composable private fun PlanHours(t: Tariff, season: Int, show: (Int) -> Unit, name: (Int) -> String, h24: Boolean, save: (Tariff) -> Unit) {
    val s = t.seasons[season]
    var weekend by remember { mutableStateOf(false) }
    val same = s.week == s.weekend
    val day = if (weekend) s.weekend else s.week
    fun set(d: Tariff.Day) = save(t.withSeason(season, if (weekend) s.copy(weekend = d) else if (same && !weekend) Tariff.Season(d) else s.copy(week = d)))
    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        EnergyTabs(listOf(weekName(t), weekendName(t)), if (weekend) weekendName(t) else weekName(t)) { weekend = it == weekendName(t) }
        val money = energyMoney
        // a price no hour has yet is among them, so that it can be given to one
        val labels = t.prices.indices.map { n -> (if (t.seasons[season].let { n in t.numbers(it) }) name(n) else "New price").let { Lang.t(it) } + "  " + Lang.value(money.rate(t.price(n))) }
        day.parts.forEachIndexed { i, p ->
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val from: @Composable () -> Unit = {
                    if (i == 0) Text(OffPeak.clock(0, h24), color = energyInk, fontSize = 24.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp))
                    else EnergyStepper(OffPeak.clock(p.from, h24), day.mayMove(i, false), day.mayMove(i, true)) { set(day.move(i, it)) }
                }
                val costs: @Composable () -> Unit = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DropButton("Price", labels, p.price) { set(day.priced(i, it)) }
                        if (day.parts.size > 1) { val words = Lang.t("Remove these hours"); OutlinedButton(onClick = { set(day.without(i)) }, modifier = Modifier.semantics { contentDescription = words }) { Text("✕") } }
                    }
                }
                if (maxWidth >= 760.dp) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) { from(); costs() }
                else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { from(); costs() }
            }
        }
        Row {
            EnergyLink("Add hours", energyInk) { (if (t.prices.size < 2) t.morePrices() else t).let { x -> val d = day.split(x.prices.size); save(x.withSeason(season, if (weekend) s.copy(weekend = d) else if (same) Tariff.Season(d) else s.copy(week = d))) } }
            if (t.prices.size < Tariff.MOST_PRICES && t.prices.indices.all { t.used(it) }) EnergyLink("Add a price", energyInk) { save(t.morePrices()) }
            t.prices.indices.firstOrNull { it > 0 && !t.used(it) }?.let { n -> EnergyLink("Remove the unused price", energyInk) { save(t.withoutPrice(n)) } }
            if (weekend && !same) EnergyLink("Same as weekdays", energyInk) { save(t.withSeason(season, s.copy(weekend = s.week))) }
        }
        Heading("Months")
        for (row in (0..11).chunked(6)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            for (m in row) {
                val mine = t.months[m] == season
                Box(Modifier.weight(1f).heightIn(min = 54.dp).background(if (mine) energyAccent.copy(alpha = .35f) else energyInk.copy(alpha = .08f), RoundedCornerShape(16.dp))
                    .clickable(enabled = !mine) { val x = t.withMonth(m, season); save(x); show(x.months[m]) }, contentAlignment = Alignment.Center) {
                    Text(Month.of(m + 1).getDisplayName(TextStyle.SHORT, Locale.getDefault()), color = if (mine) energyInk else energyQuiet, fontSize = 20.sp)
                }
            }
        }
        Row {
            if (t.seasons.size < Tariff.MOST_SEASONS && t.months.count { it == season } > 1) EnergyLink("Add a season", energyInk) { val x = t.moreSeasons(season); save(x); show(x.seasons.size - 1) }
            if (t.seasons.size > 1) EnergyLink("Remove this season", energyInk) { save(t.withoutSeason(season)); show(0) }
        }
        if (t.seasons.any { it.week != it.weekend }) {
            Row { Chip("Saturday counts as a weekday", t.workSaturday) { save(t.copy(workSaturday = !t.workSaturday)) } }
            Heading("Holidays charged as weekends")
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (h in Holiday.entries) { val on = h in t.holidays; Chip(h.label, on) { save(t.copy(holidays = if (on) t.holidays - h else t.holidays + h)) } }
            }
            if (t.holidays.isNotEmpty()) Row { Chip("One on a Sunday counts on Monday", t.onMonday) { save(t.copy(onMonday = !t.onMonday)) } }
        }
    }
}

@Composable private fun Chip(name: String, on: Boolean, tap: () -> Unit) =
    Box(Modifier.heightIn(min = 50.dp).background(if (on) energyAccent.copy(alpha = .35f) else energyInk.copy(alpha = .08f), RoundedCornerShape(25.dp))
        .semantics { selected = on }.clickable(onClick = tap).padding(horizontal = 20.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
        Text(name, color = if (on) energyInk else energyQuiet, fontSize = 19.sp)
    }

/** The utility by its name, then its plan; both from the file that comes with Driftwood (car/RateBook.kt), read only now. */
@Composable private fun PlanPicker(atPlans: Boolean, back: () -> Unit, take: (Tariff) -> Unit) {
    val context = LocalContext.current
    val preview = LocalRatePreview.current
    val today = preview?.today ?: LocalDate.now()
    // all of it before the first row is drawn, so that the nearest ones never push the list away under a finger
    var at by remember { mutableStateOf(preview?.at) }
    var areas by remember { mutableStateOf(preview?.areas) }
    val all by produceState(preview?.utilities) {
        if (preview == null) value = withContext(Dispatchers.IO) { at = UtilityPlace.known(context); areas = UtilityAreas.read(context); RateBook.utilities(context) }
    }
    var typed by rememberKept(Tab.BATTERY, "ElectricityRates.typed") { preview?.typed.orEmpty() }
    var utility by rememberKept(Tab.BATTERY, "ElectricityRates.utility", saved = false) { if (atPlans) preview?.utilities?.firstOrNull() else null }
    val named = remember(all) { all.orEmpty().associateBy { it.name } }
    // the 2,700 names are gone through a moment after the last letter, and never where the letters are drawn
    fun search(names: List<RateBook.Utility>): FoundUtilities {
        val zip = UtilityAreas.zip(typed)
        return FoundUtilities(if (zip != null) areas?.at(zip).orEmpty().mapNotNull(named::get) else RateBook.find(names, if (UtilityAreas.zipBegun(typed)) "" else typed), zip != null)
    }
    var found by remember { mutableStateOf(preview?.utilities?.let(::search)) }
    if (preview == null) LaunchedEffect(all, areas, typed) {
        val names = all ?: return@LaunchedEffect
        if (found != null) kotlinx.coroutines.delay(TYPED_MS)
        found = withContext(Dispatchers.Default) { search(names) }
    }
    var most by remember(found, utility) { mutableIntStateOf(ROWS) }
    val up = { if (utility != null) utility = null else back() }
    if (!LocalInspectionMode.current) androidx.activity.compose.BackHandler { up() }
    Row { EnergyLink(if (utility != null) "‹  Choose your utility" else "‹  Electricity rates", energyInk) { up() } }
    Column(tile) {
        val u = utility
        if (u == null) {
            Heading("Choose your utility")
            var note by remember { mutableStateOf(preview?.note) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(typed, { typed = it.take(40) }, Modifier.weight(1f), singleLine = true, label = { Text("Name, initials or ZIP code, United States only") })
                if (all != null && at == null) PlaceKey({ note = it }) { at = it; typed = "" }
            }
            note?.let { PlanNote(it) }
            val begun = UtilityAreas.zipBegun(typed)
            val near = remember(named, areas, at) { at?.let { p -> areas?.near(p.lat, p.lon) }.orEmpty().mapNotNull(named::get) }
            if (near.isNotEmpty() && (typed.isBlank() || begun)) {
                Heading("Near you", Modifier.padding(top = 22.dp))
                PlanNote(MAYBE)
                for (x in near) UtilityRow(x, today) { utility = x }
                Heading("All utilities", Modifier.padding(top = 30.dp))
            }
            val rows = found?.rows
            val byZip = found?.byZip == true
            if (rows == null) PlanNote("Reading the plans…")
            else if (rows.isEmpty() && byZip) PlanNote("No plans here for this ZIP code. Search by name instead.")
            else if (rows.isEmpty()) PlanNote("Nothing found. You can enter your own rates instead.")
            else {
                if (byZip) PlanNote(MAYBE)
                for (x in rows.take(most)) UtilityRow(x, today) { utility = x }
                if (rows.size > most) EnergyLink("Show more", energyInk) { most += ROWS }
            }
        } else {
            WithIcon(u.number) { PlanName(u.name, 25, weight = FontWeight.SemiBold) }
            val plans by produceState(preview?.plans, u) { if (preview == null) value = withContext(Dispatchers.IO) { RateBook.plans(context, u) } }
            val list = plans
            if (list == null) PlanNote("Reading the plans…")
            else {
                for (p in list.take(most)) PickRow(p, today) { take(p.tariff) }
                if (list.size > most) EnergyLink("Show more", energyInk) { most += ROWS }
            }
        }
        Text(RateBook.CREDIT, color = energyQuiet, fontSize = NovaType.Label, modifier = Modifier.padding(top = 14.dp))
    }
}
private const val ROWS = 12
/** So long after the last letter the list follows. */
private const val TYPED_MS = 350L
/** What the list shows, and whether it is that of a ZIP code. */
private class FoundUtilities(val rows: List<RateBook.Utility>, val byZip: Boolean)
/** Above those of a place: the sources go by counties, and not every utility has plans here. */
private const val MAYBE = "These may deliver there. Yours can be missing."

/** The utilities near the car on a press, where its position isn't known yet; only the press asks Android for the location. [found]: the position, which goes no further than this list. */
@Composable private fun PlaceKey(say: (String?) -> Unit, found: (LatLon) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val look: () -> Unit = {
        busy = true; say("Finding the car's position…")
        scope.launch { val p = UtilityPlace.look(context); busy = false; say(if (p == null) "No position now" else null); if (p != null) found(p) }
    }
    val ask = if (LocalInspectionMode.current) null else rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.any { it }) look() else say(NO_ACCESS)
    }
    val name = Lang.t("Near you")
    Box(Modifier.size(56.dp).background(energyInk.copy(alpha = .09f), RoundedCornerShape(28.dp)).semantics { contentDescription = name }.clickable(enabled = !busy) {
        if (GpsStatus.hasPermission(context)) look()
        else runCatching { ask!!.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }.onFailure { say(NO_ACCESS) }
    }, contentAlignment = Alignment.Center) { Icon(NovaIcon.PIN, energyInk, 28.dp) }
}
private const val NO_ACCESS = "Driftwood doesn't have location access."

/** "Jun 1, 2026 · $0.12 to $0.79/kWh": since when, and from the least to the most. */
@Composable private fun planLine(p: RateBook.Plan, today: LocalDate): String {
    val age = if (p.tariff.over(today) && !oldPlan(p.updated, today)) Lang.t(priceOf(p.tariff)) else if (oldPlan(p.updated, today)) p.updated?.let { Lang.t("Old, from ${it.year}") } else p.since?.let { day(it) }
    return listOfNotNull(age, priceRange(p.tariff), if (p.tariff.part) Lang.t("Delivery only") else null).joinToString("  ·  ")
}

@Composable private fun priceRange(t: Tariff): String {
    val prices = t.prices.filterNotNull(); val money = energyMoney
    return if (prices.size > 1) "${money.money(prices.min(), 2)} – ${money.money(prices.max(), 2)}/kWh" else "${money.money(prices.max(), 2)}/kWh"
}

@Composable private fun PickRow(p: RateBook.Plan, today: LocalDate, pick: () -> Unit) {
    val warn = oldPlan(p.updated, today) || p.tariff.part || p.tariff.over(today)
    Row(Modifier.fillMaxWidth().clickable(onClick = pick).padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            PlanName(p.name, 23)
            Text(planLine(p, today), color = if (warn) NovaColors.Warn else energyQuiet, fontSize = 20.sp)
        }
        if (p.tariff.surelyNow(today)) PlanYear(p.updated, true, today)
    }
    RowLine()
}
@Composable private fun RowLine() = Box(Modifier.fillMaxWidth().height(1.dp).background(energyInk.copy(alpha = .1f)))

/** A utility on one line: its picture, its name, and at the edge the year its tariff was checked, or else that of its newest plan. */
@Composable private fun UtilityRow(u: RateBook.Utility, today: LocalDate, pick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 62.dp).clickable(onClick = pick).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { WithIcon(u.number) { PlanName(u.name, 23, lines = 1) } }
        PlanYear(u.checked ?: u.updated, u.checked != null && (u.changes == null || today < u.changes), today)
    }
    RowLine()
}

/** The year at a row's edge; the check mark only for what was read in the utility's own tariff, until its prices change. */
@Composable private fun PlanYear(day: LocalDate?, checked: Boolean, today: LocalDate) {
    if (day == null) return
    val old = oldPlan(day, today)
    val said = if (old) Lang.t("Old, from ${day.year}") else if (checked) Lang.t("Checked in ${day.year}") else "${day.year}"
    Row(Modifier.padding(start = 20.dp).clearAndSetSemantics { contentDescription = said }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // as the book has it in every language; digits of one width, so that the years stand under each other
        androidx.compose.material3.Text(buildAnnotatedString { withStyle(OwnNumberStyle) { append("${day.year}") } }, color = if (old) NovaColors.Warn else energyQuiet, fontSize = 20.sp)
        Box(Modifier.size(22.dp)) { if (checked && !old) Icon(NovaIcon.CHECK, energyQuiet, 22.dp) }
    }
}

/** The utility's picture, then the words; they start at the same place with a picture, without one and while it is being read (number null). */
@Composable private fun WithIcon(number: String?, words: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        UtilityIcon(number)
        Column(Modifier.weight(1f)) { words() }
    }
}

/** A utility's picture straight on the card, or the plug for one without. */
@Composable private fun UtilityIcon(number: String?) {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    val px = with(LocalDensity.current) { ICON.roundToPx() }
    val want = number?.let { UtilityIcons.Want(it, dark = energyInk.luminance() > .5f, px) }
    Box(Modifier.size(ICON), contentAlignment = Alignment.Center) {
        // a row that now shows another utility starts anew, so that it never has the last one's picture
        if (want != null) key(want) {
            val made by produceState(if (preview) UtilityIcons.make(context, want) else UtilityIcons.kept(want)) { if (value == null) value = withContext(Dispatchers.IO) { UtilityIcons.make(context, want) } }
            made?.let { m ->
                val picture = remember(m) { m.bitmap?.asImageBitmap() }
                if (picture != null) Image(picture, null, Modifier.size(ICON)) else Icon(NovaIcon.PLUG, energyQuiet, ICON)
            }
        }
    }
}
private val ICON = 48.dp
