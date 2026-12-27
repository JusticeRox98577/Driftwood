package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Demo
import org.oceanlive.nova.Hub
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.car.HealthWatch
import org.oceanlive.nova.car.ServiceBook
import org.oceanlive.nova.icc.CampingMode
import org.oceanlive.nova.icc.DogMode
import org.oceanlive.nova.icc.OpenParts
import org.oceanlive.nova.link.Gear

/**
 * Home's one line: only what matters now, one thing at a time, the most urgent first, and gone when it is over. Chosen from
 * what the rest of Driftwood knows (what is open, the tires, charging, the car's health); nothing is read for it. The choice
 * is pure (HomeNowTest).
 */
internal object HomeNow {
    /**
     * From the most urgent down. [urgent]: said also while the 12 V battery's own card stands, over it; the others wait behind that
     * card. It makes room for an open door alone, and only on the road: a tire's warning may be on for weeks.
     */
    enum class About(val urgent: Boolean) { DOOR(true), TIRE(true), CHARGE_ERROR(true), HEALTH(false), OPEN(false), CHARGED(false), CHARGING(false), NEWS(false);
        val hides12: Boolean get() = this == DOOR
    }

    data class Line(val about: About, val text: String)

    /**
     * What Home says now; null: nothing. [parked]: in Park; [moving]: the gear says it is driven (neither: not known).
     * [meant]: windows are open on purpose. [charge]: what charging does and when it is done ([time], "7:40"). [note]: the
     * health note of this start, or the service job that is due. [weak12]: the 12 V battery's card stands on Home. [news]: the
     * version an update brought, while nobody read what is new in it ([WhatsNew]).
     */
    fun pick(parts: OpenParts.Now?, wheels: List<org.oceanlive.nova.icc.LowTire.Wheel>, tires: String?, parked: Boolean, moving: Boolean, meant: Boolean,
             charge: ChargeWords.Doing?, time: String?, note: String?, weak12: Boolean = false, news: String? = null): Line? {
        val open = parts?.open.orEmpty()
        // on the road only what must be shut there: windows are open because somebody opened them
        val doors = open.filter { it.kind == OpenParts.Kind.DOOR || it.kind == OpenParts.Kind.TRUNK }
        val left = parts?.let { OpenParts.left(it) }.orEmpty()
        fun big(s: String) = s.replaceFirstChar { it.uppercase() }
        val all = listOfNotNull(
            if (moving && doors.isNotEmpty()) Line(About.DOOR, big(OpenParts.names(doors)) + " open") else null,
            org.oceanlive.nova.icc.LowTire.words(wheels)?.let { Line(About.TIRE, it) } ?: if (tires == TireText.CHECK) Line(About.TIRE, "Check the tires") else null,
            if (charge == ChargeWords.Doing.ERROR) Line(About.CHARGE_ERROR, "Charging error. Connect the cable again") else null,
            if (parked) note?.let { Line(About.HEALTH, it) } else null,
            if (parked && !meant && left.isNotEmpty()) Line(About.OPEN, OpenParts.opened(left, parts?.amount.orEmpty())) else null,
            if (charge == ChargeWords.Doing.FINISHED) Line(About.CHARGED, "Charging is finished") else null,
            if (charge == ChargeWords.Doing.CHARGING && time != null) Line(About.CHARGING, "Charging done at $time") else null,
            if (parked) news?.let { Line(About.NEWS, "Driftwood $it: what's new") } else null,
        )
        return all.firstOrNull()?.takeIf { it.about.urgent || !weak12 }
    }

    /** The page a tap opens; null: it stays (that page is hidden, or the news, which open right there). The health page has its own way ([openCarHealth]). */
    fun opens(a: About, tabs: Collection<Tab>): Tab? = when (a) {
        About.DOOR, About.TIRE, About.OPEN, About.HEALTH -> Tab.CAR
        About.CHARGE_ERROR, About.CHARGED, About.CHARGING -> Tab.BATTERY
        About.NEWS -> null
    }?.takeIf { it in tabs }
}

/** What the line says now. */
@Composable
internal fun rememberHomeNow(): HomeNow.Line? {
    val shown = rememberOpen()
    val charge = rememberChargeNow(rememberCarSignals(), rememberLiveCar())
    val hub by Hub.state.collectAsState()
    val note by HealthWatch.engine.note.collectAsState()
    val camping by CampingMode.state.collectAsState()
    val dog by DogMode.state.collectAsState()
    val gear = hub.vehicle?.gear
    val parked = Driving.parked(hub.vehicle)
    val health = homeNotePreview ?: note
    val job = rememberJobDue(parked)
    val news by WhatsNew.waiting.collectAsState()
    val moving = gear == Gear.D || gear == Gear.R || gear == Gear.N
    val line = HomeNow.pick(shown.parts, shown.wheels, shown.tires, parked = parked, moving = moving,
        meant = camping.active || dog.active, charge = charge.doing, time = charge.time, note = health ?: job,
        weak12 = says12V(), news = news)
    val context = LocalContext.current
    if (line?.about == HomeNow.About.NEWS) LaunchedEffect(Unit) { WhatsNew.shown() }
    if (news != null && moving) LaunchedEffect(Unit) { WhatsNew.driven(context) }
    // told: it rests for a week from here on, though it stands until the car is driven or its page was opened
    if (line?.about == HomeNow.About.HEALTH) LaunchedEffect(line.text) { if (health != null) HealthWatch.engine.shown() else HealthWatch.jobShown() }
    return line?.let { it.copy(text = OwnerPreview.guess(it.text, confirmed = !guessed(it.about, shown, job = health == null))) }
}

/** Pure: whether what Home says [about] comes from readings nobody has compared with a car yet: [shown] has the parts that are open and the tire that is meant; [job]: it is a service job, which the driver set up. */
internal fun guessed(about: HomeNow.About, shown: OpenShown, job: Boolean): Boolean = when (about) {
    HomeNow.About.DOOR, HomeNow.About.OPEN -> !OpenParts.CONFIRMED && shown.parts.open.any { !it.settled }
    HomeNow.About.TIRE -> !shown.wheelSettled
    HomeNow.About.HEALTH -> !job && !org.oceanlive.nova.car.CarHealth.CONFIRMED
    HomeNow.About.NEWS -> false
    HomeNow.About.CHARGE_ERROR, HomeNow.About.CHARGED, HomeNow.About.CHARGING -> !org.oceanlive.nova.icc.ChargeCodes.CONFIRMED
}

/** The service job that is due, for Home's line: by the date or the odometer alone. Not in Demo, whose odometer is made up. */
@Composable
private fun rememberJobDue(parked: Boolean): String? {
    if (LocalInspectionMode.current) return null
    val context = LocalContext.current
    val plans by ServiceBook.plans.collectAsState()
    val signals by Hub.signals.collectAsState()
    val demo by Demo.on.collectAsState()
    val km = signals[CarKeys.ODOMETER_KM]?.takeIf { it > 0 }
    LaunchedEffect(km != null, demo) { withContext(Dispatchers.IO) { ServiceBook.load(context.filesDir); if (!demo) ServiceBook.fill(context.filesDir, km) } }
    return remember(plans, km?.toInt(), parked, demo) { if (demo) null else HealthWatch.job(plans, km, parked) }
}

/** The picture tests' own health note. */
internal var homeNotePreview: String? = null

/** The line itself: a dot in the colour of what it is about, the words, and a tap to the page that has more. [fill]: in the middle of all the width there is. */
@Composable
internal fun HomeNowLine(line: HomeNow.Line?, modifier: Modifier = Modifier, fill: Boolean = true) {
    // the news are read right here, and stay open though their line is gone then
    var reads by remember { mutableStateOf(false) }
    if (reads) rememberWhatsNew()?.let { LongTextDialog(it) { reads = false } }
    if (line == null) return
    val context = LocalContext.current
    val openTab = LocalOpenTab.current
    val to = HomeNow.opens(line.about, LocalTabs.current)
    val tap = when {
        line.about == HomeNow.About.NEWS -> Modifier.press { reads = true; WhatsNew.seen(context) }
        to == null -> Modifier
        else -> Modifier.press { if (line.about == HomeNow.About.HEALTH) openCarHealth(openTab) else openTab(to) }
    }
    val dot = when (line.about) { HomeNow.About.NEWS -> NovaColors.Cyan; HomeNow.About.CHARGED, HomeNow.About.CHARGING -> NovaColors.Good; else -> if (Stock.on) Stock.colours.amber else NovaColors.Warn }
    if (Stock.on) Box(if (fill) modifier.fillMaxWidth() else modifier, contentAlignment = Alignment.Center) {
        Row(tap.heightIn(min = 56.dp).background(Stock.colours.card, RoundedCornerShape(28.dp)).padding(horizontal = 30.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Dot(dot, 14.dp)
            Text(line.text, color = Stock.colours.ink, fontFamily = Body, fontSize = StockType.Title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    } else Row(modifier.fillMaxWidth().then(tap).heightIn(min = 56.dp).glass(rounded(22.dp)).padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Dot(dot, 10.dp)
        Text(line.text, Modifier.weight(1f), color = NovaColors.Ink, fontFamily = Body, fontWeight = FontWeight.Medium, fontSize = NovaType.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
