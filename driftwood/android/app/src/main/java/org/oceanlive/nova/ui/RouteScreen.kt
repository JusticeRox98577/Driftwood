package org.oceanlive.nova.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.cluster.ClusterConfig
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.nav.GoKind
import org.oceanlive.nova.nav.GoWays
import org.oceanlive.nova.route.Place
import org.oceanlive.nova.route.PlanResult
import org.oceanlive.nova.route.PlannerState
import org.oceanlive.nova.route.RouteException
import org.oceanlive.nova.route.RoutePlanner
import org.oceanlive.nova.route.RoutePrefs
import org.oceanlive.nova.route.StopPlanner
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The energy-aware route planner (route/RoutePlanner.kt): search a destination (typed only in Park; recents and
 * favourites work any time), then a result card with arrival battery, drive and charge time, the charging stops,
 * a battery-along-the-route strip, and Go (Driftwood's own navigation; the installed maps app, within the driving
 * allow-list, is the second button, or the only one where Navigate can't work: [RouteText.buttons]).
 * The copilot's plan_route plans quietly (no progress here, no recent added); its finished plan is shown here only
 * when the screen has nothing of its own.
 */
@Composable
fun RouteScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { ClusterConfig.load(context) }
        RoutePlanner.start(context)
    }
    val units = ClusterConfig.settings.collectAsState().value.units
    val st by RoutePlanner.state.collectAsState()
    val vehicle = Hub.state.collectAsState().value.vehicle
    val parked = Driving.parked(vehicle)
    val copilotReady = org.oceanlive.nova.copilot.Copilot.status.collectAsState().value.ready
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Place>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var searchedFor by remember { mutableStateOf("") }
    var searchMs by remember { mutableLongStateOf(0L) }
    // a business search asks the web through the map gateway and takes a few seconds: say so
    LaunchedEffect(searching) {
        val t0 = android.os.SystemClock.elapsedRealtime()
        searchMs = 0L
        while (searching) { kotlinx.coroutines.delay(250); searchMs = android.os.SystemClock.elapsedRealtime() - t0 }
    }
    var placesRev by remember { mutableIntStateOf(0) }
    var places by remember { mutableStateOf<Pair<List<Place>, List<Place>>>(emptyList<Place>() to emptyList()) }
    // Prefs read off the main thread; again after a plan (it adds a recent) or a favourite change.
    // and when another driver's profile was put in place (profile/Profiles.kt)
    val profileApplied = org.oceanlive.nova.profile.Profiles.state.collectAsState().value.applied
    LaunchedEffect(placesRev, st is PlannerState.Done, profileApplied) {
        places = withContext(Dispatchers.IO) { RoutePrefs(context).let { it.favourites to it.recents } }
    }

    var searchNote by remember { mutableStateOf<String?>(null) }
    // one address at more than one map point: the gateway's note over the list (the driver picks; nothing is chosen)
    var conflictNote by remember { mutableStateOf<String?>(null) }
    // leaving Park: no result list while driving; a search still running is cancelled, and one that lands after the
    // car left Park is dropped (favourites and recents stay, as before)
    var searchJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val parkedNow by rememberUpdatedState(parked)
    LaunchedEffect(parked) { if (!parked) { searchJob?.cancel(); results = emptyList(); searchNote = null; conflictNote = null } }

    fun submit() {
        val q = query.trim()
        if (q.length < 2 || searching) return
        searching = true; searchError = null; searchNote = null; conflictNote = null; searchedFor = q; results = emptyList()
        searchJob = scope.launch {
            // the list only: the driver taps one (never the first result by itself)
            try {
                val found = RoutePlanner.search(context, q)
                if (!parkedNow) return@launch                    // the car moved off while it searched: no list
                results = found.places
                searchNote = org.oceanlive.nova.nav.PlaceList.note(found.smartUnavailable)
                conflictNote = found.conflictNote
                if (results.isEmpty()) searchError = "Nothing found for \"$q\"."
            }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: RouteException) { searchError = e.message }
            catch (e: Exception) { searchError = "Search failed." }
            finally { searching = false }
        }
    }
    fun go(p: Place) { results = emptyList(); RoutePlanner.planAsync(context, p) }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp)) {
        val stop: @Composable () -> Unit = {
            if (st !is PlannerState.Idle) RouteButton(if (st is PlannerState.Working) "Cancel" else "Clear", false) {
                if (st is PlannerState.Working) RoutePlanner.cancel() else RoutePlanner.clear()
            }
        }
        // on Stock the header over the page has its name already
        if (!Stock.on) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Label("Plan a trip", Modifier.weight(1f))
                stop()
            }
            Spacer(Modifier.height(10.dp))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val hint = if (parked) (if (Stock.on) "A place, address or lat, lon" else "Destination: a place, address or lat, lon")
                else if (copilotReady) "Type a destination in Park, or ask Driftwood" else "Type a destination in Park"
            if (Stock.on) StockSearch(query, { query = it.take(200) }, hint, Modifier.weight(1f), enabled = parked) { submit() }
            else OutlinedTextField(query, { query = it.take(200) }, Modifier.weight(1f), singleLine = true, enabled = parked,
                label = { Text(hint) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }))
            RouteButton(if (searching) org.oceanlive.nova.nav.PlaceList.searchingLabel(searchedFor, searchMs) else "Search", true) {
                if (parked) submit()
                else toast(if (copilotReady) "Type in Park, or tap the mic and ask \"plan a trip to…\""
                           else "Pick a favourite or recent, or type in Park")
            }
            if (Stock.on) stop()
        }
        if (searching && org.oceanlive.nova.nav.PlaceList.likelyWeb(searchedFor) && searchMs >= org.oceanlive.nova.nav.PlaceList.WEB_AFTER_MS)
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PingDot(); Note("Searching the web for \"${searchedFor.take(40)}\" near the car. This takes a few seconds.")
            }
        searchError?.let { Note(it, warn = true) }
        if (results.isNotEmpty()) {
            conflictNote?.let { Note(it, warn = true) }
            Note(if (results.size == 1) "1 place: tap it to plan" else "${results.size} places, best matches first: tap one")
            searchNote?.let { Note(it) }
        }
        for (p in results) PlaceRow(p, units, fav = null, conflict = org.oceanlive.nova.nav.PlaceList.conflictLabel(p, results)) { go(p) }

        when (val s = st) {
            is PlannerState.Working -> {
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PingDot()
                    Note((s.destination?.let { "To ${RoutePlanner.label(it)}: " } ?: "") + s.step, live = true)
                }
            }
            is PlannerState.Failed -> {
                Spacer(Modifier.height(16.dp)); Note(s.message, warn = true)
                s.destination?.let { d -> Row(Modifier.padding(top = 8.dp)) { RouteButton("Try again", true) { go(d) } } }
            }
            is PlannerState.Done -> { Spacer(Modifier.height(16.dp)); ResultCard(s.result, units, parked) }
            PlannerState.Idle -> {}
        }

        val (favs, recents) = places
        if (results.isEmpty() && st !is PlannerState.Working) {
            if (favs.isNotEmpty()) {
                SectionTitle("Favourites")
                for (p in favs) PlaceRow(p, units, fav = true, onFav = { scope.launch { withContext(Dispatchers.IO) { RoutePrefs(context).setFavourite(p, false) }; placesRev++ } }) { go(p) }
            }
            if (recents.isNotEmpty()) {
                SectionTitle("Recent")
                for (p in recents) {
                    val isFav = favs.any { kotlin.math.abs(it.lat - p.lat) < 0.001 && kotlin.math.abs(it.lon - p.lon) < 0.001 }
                    PlaceRow(p, units, fav = isFav, onFav = { scope.launch { withContext(Dispatchers.IO) { RoutePrefs(context).setFavourite(p, !isFav) }; placesRev++ } },
                        onRemove = { scope.launch { withContext(Dispatchers.IO) { RoutePrefs(context).removeRecent(p) }; placesRev++ } }) { go(p) }
                }
                // two taps: they're gone for good (from a linked profile's account too, at its next save, unless another car
                // changed its own places after this)
                var sure by remember { mutableStateOf(false) }
                LaunchedEffect(sure) { if (sure) { kotlinx.coroutines.delay(5_000); sure = false } }
                Row(Modifier.padding(top = 8.dp)) {
                    RouteButton(if (sure) "Tap again to clear" else "Clear recents", sure) {
                        if (!sure) sure = true else {
                            sure = false
                            scope.launch { withContext(Dispatchers.IO) { RoutePrefs(context).clearRecents() }; placesRev++ }
                        }
                    }
                }
            }
        }
        // Stock: nothing planned yet, so the choices a plan is made with stand here instead of an empty card
        if (Stock.on && results.isEmpty() && st is PlannerState.Idle) {
            if (favs.isEmpty() && recents.isEmpty()) StockBlank(StockPic.NAV, "Where to?", "Type a place in Park, or say \"plan a trip to\" and its name. Places you go to stay here.",
                Modifier.padding(top = 36.dp, bottom = 10.dp))
            RoutePlannerSettings()
        }
        Text("Routes © OpenStreetMap contributors (ODbL), FOSSGIS Valhalla; weather Open-Meteo; chargers OpenStreetMap",
            color = NovaColors.Dim, fontFamily = Body, fontSize = NovaType.Caption, modifier = Modifier.padding(top = 20.dp))
    }
}

/**
 * The plan, built for a glance: the three big numbers, then (when it can't be done) why, in warn colour, then the
 * main button, then the details. While driving the planning details (energy, confidence, leaving with) are hidden.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ResultCard(r: PlanResult, units: Units, parked: Boolean) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val ways = rememberGoWays()
    val goTo = rememberGoTo()
    val metric = units == Units.KM
    GlassCard(Modifier.fillMaxWidth()) {
        Column {
            androidx.compose.material3.Text(RoutePlanner.label(r.destination), color = NovaColors.Ink, fontFamily = Display, fontSize = 26.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
            val arrive = r.arrivalSocPct.roundToInt()
            Row(horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.Bottom) {
                Big(if (r.feasible) "$arrive %" else "–", "on arrival", if (!r.feasible || arrive < 10) NovaColors.Warn else NovaColors.Cyan)
                Big(RouteText.duration(r.totalMinutes), "total")
                Big(RouteText.distance(r.profile.totalKm, metric), "distance")
            }
            // Not feasible: the reason right under the numbers (PlanBuilder puts it first in the notes).
            val reason = if (!r.feasible) r.notes.firstOrNull() else null
            reason?.let { Text(it, color = NovaColors.Warn, fontFamily = Body, fontSize = NovaType.Lead, modifier = Modifier.padding(top = 6.dp)) }
            androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val to = r.destination
                for (b in RouteText.buttons(ways, r.feasible, r.stops.isNotEmpty())) when (b.act) {
                    // Never lead the driver into a trip the battery can't finish: the charger list instead.
                    RouteText.Act.CHARGERS -> RouteButton(b.text, b.main) { org.oceanlive.nova.voice.VoiceActions.openTab(context, Tab.CHARGE, dcFast = true) }
                    RouteText.Act.STOP -> r.stops.first().charger.charger.let { c -> RouteButton(b.text, b.main) { openMaps(context, c.lat, c.lon, c.name)?.let(toast) } }
                    RouteText.Act.WAY -> RouteButton(b.text, b.main) { goTo(b.kind!!, to.name, to.lat, to.lon) }
                }
            }
            if (ways.own && r.feasible && r.stops.isNotEmpty())
                Note("Go looks for the charging stops itself and shows them, so they may be other ones")
            Spacer(Modifier.height(10.dp))
            Fact("Driving", RouteText.duration(r.driveMinutes + r.detourMinutes))
            if (r.stops.isNotEmpty()) Fact("Charging", RouteText.duration(r.chargeMinutes + r.stops.size * StopPlanner.STOP_OVERHEAD_MIN) +
                " · ${r.stops.size} stop" + (if (r.stops.size > 1) "s" else ""))
            if (parked) {
                Fact("Energy", String.format(Locale.US, "%.0f ± %.0f kWh", r.energyKwh, r.energySdKwh) + " · " +
                    RouteText.efficiency(r.energyKwh, r.profile.totalKm, units))
                Fact("Leaving with", "${r.startSocPct.roundToInt()} %")
                Fact("Confidence", r.confidence.name.lowercase().replaceFirstChar { it.uppercase() })
            }
            Spacer(Modifier.height(12.dp))
            BatteryStrip(r, Modifier.fillMaxWidth().height(120.dp))
            for ((i, s) in r.stops.withIndex()) {
                Spacer(Modifier.height(12.dp))
                val c = s.charger.charger
                androidx.compose.material3.Text("${i + 1}. ${c.name}", color = NovaColors.Ink, fontFamily = Body, fontSize = 18.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(RouteText.distance(s.charger.kmAlong, metric) + " in · " + (c.maxKw?.let { "${it.roundToInt()} kW" } ?: "DC") +
                    " · arrive ${s.arriveSocPct.roundToInt()} % → ${s.departSocPct.roundToInt()} % · ${RouteText.duration(s.chargeMinutes)}",
                    color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (b in ways.buttons()) when (b.kind) {
                        GoKind.GO -> RouteButton("Go here", false) { goTo(b.kind, c.name, c.lat, c.lon) }
                        GoKind.MAPS -> RouteButton(if (ways.own) b.text else "Navigate here", false) { goTo(b.kind, c.name, c.lat, c.lon) }
                        else -> {}
                    }
                }
            }
            for (n in r.notes) if (n !== reason) Note(n)
        }
    }
}

/** Battery % along the route: the expected line, the reserve, and a tick at each stop. */
@Composable
private fun BatteryStrip(r: PlanResult, modifier: Modifier) {
    val accent = NovaColors.Cyan; val warn = NovaColors.Warn; val dim = NovaColors.haze(0x30); val ink = NovaColors.Ink
    val pts = remember(r) { RouteText.socLine(r) }
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val total = max(0.1, r.profile.totalKm)
        fun x(km: Double) = (km / total * w).toFloat()
        fun y(pct: Double) = (h - pct.coerceIn(0.0, 100.0) / 100.0 * h).toFloat()
        drawLine(dim, Offset(0f, y(0.0)), Offset(w, y(0.0)), 1f)
        drawLine(warn.copy(alpha = 0.6f), Offset(0f, y(r.reservePct)), Offset(w, y(r.reservePct)), 1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
        val path = Path()
        pts.forEachIndexed { i, (km, pct) -> if (i == 0) path.moveTo(x(km), y(pct)) else path.lineTo(x(km), y(pct)) }
        drawPath(path, if (r.feasible) accent else warn, style = Stroke(width = 4f))
        for (s in r.stops) drawCircle(ink, 7f, Offset(x(s.charger.kmAlong), y(s.departSocPct)))
    }
}

@Composable
private fun Big(value: String, label: String, color: androidx.compose.ui.graphics.Color = NovaColors.Ink) {
    Column {
        Text(value, color = color, fontFamily = Display, fontSize = 34.sp)
        Text(label, color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
    }
}

@Composable
private fun PlaceRow(p: Place, units: Units, fav: Boolean?, onFav: (() -> Unit)? = null, conflict: String? = null, onRemove: (() -> Unit)? = null,
                     onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).press(onClick = onClick).glass().padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.Text(p.name, color = NovaColors.Ink, fontFamily = Body, fontSize = 18.sp, fontWeight = if (p.hit != null) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (p.hit?.web == true) Text("web", color = NovaColors.Cyan, fontFamily = Body, fontSize = NovaType.Caption, fontWeight = FontWeight.Medium,
                    modifier = Modifier.border(1.dp, NovaColors.Cyan, PillShape).padding(horizontal = 6.dp, vertical = 1.dp))
                if (conflict != null) Text(conflict, color = NovaColors.Warn, fontFamily = Body, fontSize = NovaType.Caption, fontWeight = FontWeight.Medium,
                    maxLines = 1, modifier = Modifier.border(1.dp, NovaColors.Warn, PillShape).padding(horizontal = 6.dp, vertical = 1.dp))
            }
            p.detail?.takeIf { it != p.name }?.let { Text(it, color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        val far = p.hit?.far == true
        org.oceanlive.nova.nav.PlaceList.distanceText(p.hit?.km, units == Units.MI, far)?.let {
            Text(it, color = if (far) NovaColors.Warn else NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary,
                fontWeight = if (far) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.padding(start = 10.dp))
        }
        if (fav != null && onFav != null) RouteButton(if (fav) "★" else "☆", fav, onFav)
        if (onRemove != null) Box(Modifier.padding(start = 8.dp).semantics { contentDescription = "Remove ${p.name} from Recent" }) {
            RouteButton("✕", false, onRemove)
        }
    }
}

@Composable
private fun RouteButton(text: String, on: Boolean, onClick: () -> Unit) {
    if (Stock.on) { StockButton(text, filled = on, slim = text.length < 2, onClick = onClick); return }
    Row(Modifier.press(onClick = onClick).glass(PillShape, if (on) NovaColors.CyanSoft else NovaColors.Glass)
        .padding(horizontal = 22.dp, vertical = 12.dp)) {
        Text(text, color = if (on) NovaColors.Ink else NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun Note(text: String, warn: Boolean = false, live: Boolean = false) =
    Text(liveNumbers(text, live), color = if (warn) NovaColors.Warn else NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 8.dp))

/**
 * Opens [lat],[lon] in the installed maps app with a geo: link, only an app the driving allow-list lets open while
 * moving. Returns a message for a toast when it couldn't, else null.
 */
internal fun openMaps(context: Context, lat: Double, lon: Double, name: String): String? {
    val geo = Intent(Intent.ACTION_VIEW, Uri.parse(RouteText.geoUri(lat, lon, name)))
    val pm = context.packageManager
    val maps = runCatching { pm.resolveActivity(geo, 0)?.activityInfo?.packageName }.getOrNull()
        ?.takeIf { it != "android" && it != context.packageName }
        ?: runCatching { pm.queryIntentActivities(geo, 0).firstOrNull()?.activityInfo?.packageName }.getOrNull()?.takeIf { it != context.packageName }
        ?: return "No navigation app is installed."
    if (!Driving.mayOpen(maps, Hub.state.value.vehicle)) return "That maps app only opens in Park."
    geo.setPackage(maps).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return if (runCatching { context.startActivity(geo) }.isSuccess) null else "Couldn't open the maps app."
}

/** The route screen's text, apart from Compose (unit-tested). */
object RouteText {
    /** What a button under the plan does: the fast chargers, the first charging stop in the maps app, or the way to the destination. */
    enum class Act { CHARGERS, STOP, WAY }
    /** [kind]: which way, for [Act.WAY]. */
    data class PlanButton(val act: Act, val text: String, val main: Boolean, val kind: GoKind? = null)

    /**
     * Pure: the buttons under a plan, by what leads to a place here ([ways]). A plan the battery can't finish has the
     * chargers only. A maps app knows nothing of the plan's charging stops, so there the first stop comes first.
     */
    fun buttons(ways: GoWays, feasible: Boolean, stops: Boolean): List<PlanButton> = when {
        !feasible -> listOf(PlanButton(Act.CHARGERS, "Find a fast charger", true))
        ways.own || ways.maps == null -> ways.buttons().map { PlanButton(Act.WAY, it.text, it.main, it.kind) }
        stops -> listOf(PlanButton(Act.STOP, "Navigate to stop 1", true),
            PlanButton(Act.WAY, "Navigate to destination", false, GoKind.MAPS))
        else -> listOf(PlanButton(Act.WAY, "Navigate", true, GoKind.MAPS))
    }

    fun duration(min: Double): String {
        val m = max(0, min.roundToInt())
        return if (m < 60) "$m min" else "${m / 60} h " + String.format(Locale.US, "%02d", m % 60)
    }

    fun distance(km: Double, metric: Boolean): String {
        val d = if (metric) km else km / Units.KM_PER_MI
        val u = if (metric) "km" else "mi"
        return if (d < 10) String.format(Locale.US, "%.1f %s", d, u) else "${d.roundToInt()} $u"
    }

    fun efficiency(kwh: Double, km: Double, units: Units): String =
        if (km <= 0) "–" else "${units.whPer(kwh * 1000 / km).roundToInt()} ${units.efficiency}"

    fun geoUri(lat: Double, lon: Double, name: String): String {
        val ll = String.format(Locale.US, "%.6f,%.6f", lat, lon)
        return "geo:$ll?q=$ll(" + java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20") + ")"
    }

    /** Points (km, battery %) of the expected battery line: down along the route, up at each stop. */
    fun socLine(r: PlanResult): List<Pair<Double, Double>> {
        if (r.socTrace.size >= 2) return r.socTrace
        val p = r.profile
        val out = ArrayList<Pair<Double, Double>>()
        // Linear between known points: start, each stop's arrival and departure, the end.
        out.add(0.0 to r.startSocPct)
        for (s in r.stops) { out.add(s.charger.kmAlong to s.arriveSocPct); out.add(s.charger.kmAlong to s.departSocPct) }
        out.add(p.totalKm to (if (r.feasible) r.arrivalSocPct else r.arrivalSocPct.coerceAtLeast(0.0)))
        return out
    }
}
