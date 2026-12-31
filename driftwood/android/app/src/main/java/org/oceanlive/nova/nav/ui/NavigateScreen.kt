package org.oceanlive.nova.nav.ui

import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.ui.NovaType
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import org.oceanlive.nova.ui.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.nav.LiveMap
import org.oceanlive.nova.nav.NavApi
import org.oceanlive.nova.nav.NavHandoff
import org.oceanlive.nova.nav.NavLocation
import org.oceanlive.nova.nav.NavPhase
import org.oceanlive.nova.nav.NavPlace
import org.oceanlive.nova.nav.NavPlaces
import org.oceanlive.nova.nav.NavSession
import org.oceanlive.nova.nav.guide.CarLimit
import org.oceanlive.nova.nav.guide.PromptScheduler
import org.oceanlive.nova.nav.NavUi
import org.oceanlive.nova.nav.guide.ManeuverMap
import org.oceanlive.nova.nav.guide.NavFormat
import org.oceanlive.nova.nav.map.NavMap
import org.oceanlive.nova.nav.map.NavMapGate
import org.oceanlive.nova.ui.Body
import org.oceanlive.nova.ui.Display
import org.oceanlive.nova.ui.Label
import org.oceanlive.nova.ui.LocalNow
import org.oceanlive.nova.ui.LocalOpenTab
import org.oceanlive.nova.ui.LocalToast
import org.oceanlive.nova.ui.NovaColors
import org.oceanlive.nova.ui.PillShape
import org.oceanlive.nova.ui.Tab
import org.oceanlive.nova.ui.TurnArrow
import org.oceanlive.nova.ui.glass
import org.oceanlive.nova.ui.press

/**
 * The Navigate tab: Nova's own turn-by-turn. Search (typed only in Park, sent only on the Search press), favourites and
 * recents, a route preview with Start, then the map with the next-turn banner, lanes, speed limit and arrival strip.
 * The map (MapLibre) is made when this screen opens and freed when it closes; if it can't start, the same guidance
 * shows as a list of upcoming turns. All trip state is in [NavSession], so guidance and voice go on when the tab closes.
 */
@Composable
fun NavigateScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val ui by NavSession.ui.collectAsState()
    // re-checked whenever the copilot's status changes (a sign-out shows the sign-in card again)
    val copilot = org.oceanlive.nova.copilot.Copilot.status.collectAsState().value
    val signedIn = copilot.signedIn || remember(copilot) { NavApi.signedIn(context) }
    val vehicle = Hub.state.collectAsState().value.vehicle
    val parked = Driving.parked(vehicle)
    val inspect = LocalInspectionMode.current

    // GPS once a second while this screen is open and showing, not behind another app (the trip keeps its own hold)
    if (!inspect) LifecycleStartEffect(Unit) {
        NavLocation.acquire(context, "screen")
        org.oceanlive.nova.nav.phone.PhoneTripPoll.wake()     // a trip just sent from the phone shows quickly
        onStopOrDispose { NavLocation.release(context, "screen") }
    }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { org.oceanlive.nova.cluster.ClusterConfig.load(context) } }

    // map or list: the list when the map can't run here (or the driver picked it)
    var mapProblem by remember { mutableStateOf(if (inspect) "preview" else NavMapGate.blocked(context)) }
    var listView by rememberSaveable { mutableStateOf(false) }
    var follow by remember { mutableStateOf(true) }
    var lastGesture by remember { mutableLongStateOf(0L) }
    // after a pan, follow again by itself 10 s later (nothing to fiddle with while driving)
    LaunchedEffect(lastGesture) { if (lastGesture != 0L) { delay(10_000); follow = true } }
    // Recenter while not guiding: the car's area or the whole route again (counted, so each tap does it)
    var recenter by remember { mutableIntStateOf(0) }
    val retryMap = { NavMapGate.reset(context); mapProblem = NavMapGate.blocked(context) }
    // the style couldn't be downloaded (no coverage and no copy on disk): tried again by itself once the internet works
    val noStyle = mapProblem == NavMap.NO_STYLE
    var styleTries by remember { mutableIntStateOf(0) }
    if (noStyle) LaunchedEffect(Unit) {
        delay(MapRetry.waitMs(styleTries++))
        while (!withContext(Dispatchers.IO) { NavMap.online(context) }) delay(5_000)
        mapProblem = NavMapGate.blocked(context)
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val guiding = ui.phase == NavPhase.GUIDING || ui.phase == NavPhase.ARRIVED
        val showMap = mapProblem == null && !(listView && guiding)   // only a guiding trip has the list and its buttons
        // the list / map button while guiding: also the way to try a map whose style didn't download again
        val listShown = listView || noStyle
        val toggleList = { if (noStyle) { listView = false; retryMap() } else listView = !listView }
        // Drive (design canvas RDrive.dc.html): on a wide screen the map fills the page and the trip sits in a panel on
        // the left (turn card, next steps, charge advice, arrival bar), with round map buttons on the right.
        val wide = maxWidth > maxHeight && maxWidth >= 760.dp
        val panelW = (maxWidth * .4f).coerceIn(340.dp, 440.dp)
        val liveMap: @Composable (Modifier) -> Unit = { m ->
            MapHost(ui, follow, recenter, onGesture = { follow = false; lastGesture = System.currentTimeMillis() }, onFailed = { mapProblem = it }, m)
        }
        // the Stock look's page is a map in every state: while this one can't run, the map of its card
        val stockMap: @Composable (Modifier, androidx.compose.ui.graphics.Color) -> Unit = { m, foot ->
            org.oceanlive.nova.ui.StockMapView(m, org.oceanlive.nova.ui.Stock.colours.ground, foot)
        }
        if (org.oceanlive.nova.ui.Stock.on && !signedIn && !guiding) {
            org.oceanlive.nova.ui.StockMapSignedOut({ m ->
                if (!showMap) stockMap(m, org.oceanlive.nova.ui.Stock.colours.card)
                else Box(m) { liveMap(Modifier.fillMaxSize()); MapCredit(Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 4.dp)) }
            }) {
                val gps = rememberGpsProblem()
                gps.value?.let { g -> Box(Modifier.padding(bottom = 40.dp)) { GpsCard(g) { gps.value = it } } }
            }
            LimitBadge(null)
            return@BoxWithConstraints
        }
        if (showMap) {
            liveMap(Modifier.fillMaxSize().clip(org.oceanlive.nova.ui.rounded(32.dp)))
            MapCredit(Modifier.align(if (wide) Alignment.BottomEnd else Alignment.BottomStart)
                .padding(start = 8.dp, end = if (wide) 20.dp else 0.dp, bottom = if (guiding && !wide) 132.dp else 4.dp))
        } else if (org.oceanlive.nova.ui.Stock.on && !guiding) {
            stockMap(Modifier.fillMaxSize(), org.oceanlive.nova.ui.Stock.colours.ground)
        } else if (wide) Box(Modifier.fillMaxSize().clip(org.oceanlive.nova.ui.rounded(32.dp)).background(NovaColors.Panel))
        if (wide) {
            Column(Modifier.width(panelW).fillMaxHeight().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!signedIn && !guiding) {
                    SignedOut()
                    return@Column
                }
                if (guiding) {
                    Banner(ui, panel = true)
                    NextSteps(ui, parked, Modifier.weight(1f).fillMaxWidth())
                    ui.chargeCard?.let { (stop, here) -> ChargeCard(stop, here, ui) }
                    ArrivalBar(ui, mapOk = mapProblem == null || noStyle, listView = listShown, onToggleList = toggleList)
                } else {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Planner(ui, parked, Modifier.fillMaxWidth())
                        if (ui.phase == NavPhase.PREVIEW || ui.phase == NavPhase.PLANNING) Preview(ui, parked)
                        else ChargersCard()
                        if (mapProblem != null && !inspect) MapProblem(mapProblem!!) { retryMap() }
                    }
                }
            }
            // round map buttons on the right: chargers, the turn list, recentre
            Column(Modifier.align(Alignment.TopEnd).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val open = LocalOpenTab.current
                val tabs = org.oceanlive.nova.ui.LocalTabs.current
                if (Tab.CHARGE in tabs) RoundMapButton("kW", "Chargers", false) { open(Tab.CHARGE) }
                if (guiding && (mapProblem == null || noStyle)) RoundMapButton(if (listShown) "Map" else "≡", if (listShown) "Show the map" else "Show the turns", false) { toggleList() }
                if (showMap) RoundMapButton("◎", "Recenter", true) { follow = true; recenter++ }
            }
        } else Column(Modifier.fillMaxSize()) {
            if (!signedIn && !guiding) {
                SignedOut()
                return@Column
            }
            if (guiding) {
                Banner(ui)
                if (!showMap) TurnList(ui, parked, Modifier.weight(1f).fillMaxWidth().padding(top = 10.dp))
                else Spacer(Modifier.weight(1f))
                if (showMap) MapButtons(follow, onRecenter = { follow = true }, onList = { listView = true })
                ui.chargeCard?.let { (stop, here) -> ChargeCard(stop, here, ui) }
                EtaStrip(ui, mapOk = mapProblem == null || noStyle, listView = listShown, onToggleList = toggleList)
            } else {
                Planner(ui, parked, Modifier.fillMaxWidth())
                Spacer(Modifier.weight(1f))
                if (mapProblem != null && !inspect) MapProblem(mapProblem!!) { retryMap() }
                if (ui.phase == NavPhase.PREVIEW || ui.phase == NavPhase.PLANNING) Preview(ui, parked)
            }
        }
        LimitBadge(if (guiding) ui.guidance?.speedLimit?.kmh?.let { NavFormat.speedLimit(it, NavSession.imperial()) } else null)
        // a trip from the phone started by itself: a short note with Undo, over the screen (never blocking it)
        ui.phoneNote?.let { PhoneTripNote(it, Modifier.align(Alignment.TopCenter).padding(top = if (guiding) 150.dp else 16.dp)) }
    }
}

/** The credit of the style on screen: Ocean Live's own (Protomaps) or OpenFreeMap's. */
@Composable
private fun MapCredit(modifier: Modifier) {
    val mapKind by org.oceanlive.nova.nav.map.MapStyleChoice.Session.active.collectAsState()
    Text(org.oceanlive.nova.nav.map.MapStyleChoice.attribution(mapKind), color = NovaColors.Muted, fontSize = NovaType.Caption,
        modifier = modifier.background(NovaColors.Deep.copy(alpha = .6f)).padding(horizontal = 4.dp))
}

/** Pure: how long the screen waits before it tries a map style that didn't download again, by [tries] so far. */
internal object MapRetry {
    fun waitMs(tries: Int): Long = (10_000L shl tries.coerceIn(0, 5)).coerceAtMost(300_000L)
}

/** "New trip from your phone" with one big Undo button, while [PhoneNote.untilMs] lasts (about 15 s). */
@Composable
private fun PhoneTripNote(note: org.oceanlive.nova.nav.PhoneNote, modifier: Modifier) {
    val context = LocalContext.current
    var left by remember(note) { mutableLongStateOf(note.untilMs - android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(note) {
        while (left > 0) { delay(250); left = note.untilMs - android.os.SystemClock.elapsedRealtime() }
    }
    if (left <= 0 && !LocalInspectionMode.current) return
    Row(modifier.glass(PillShape).padding(start = 22.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(note.text, color = NovaColors.Ink, fontFamily = Body, fontSize = 18.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        NavButton("Undo", true) { NavSession.undoPhoneTrip(context) }
    }
}

/** A 68 dp round button on the map (the design's search / chargers / recentre). [dark]: filled in the brand's button colour. */
@Composable
private fun RoundMapButton(glyph: String, label: String, dark: Boolean, onClick: () -> Unit) {
    val p = org.oceanlive.nova.ui.LocalNovaLook.current.palette
    Box(Modifier.size(68.dp).press(onClick = onClick).background(if (dark) p.primary else NovaColors.Glass, CircleShape)
        .border(1.dp, NovaColors.Edge, CircleShape).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Text(glyph, color = if (dark) p.onPrimary else NovaColors.Ink, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 22.sp)
    }
}

/** Idle: the chargers near you, one tap to the Charge page. */
@Composable
private fun ChargersCard() {
    val open = LocalOpenTab.current
    val tabs = org.oceanlive.nova.ui.LocalTabs.current
    if (Tab.CHARGE !in tabs) return
    Row(Modifier.fillMaxWidth().glass().press { open(Tab.CHARGE) }.padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Chargers near you", color = NovaColors.Ink, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Lead)
            Text("Fast chargers first, with how busy they are", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
        }
        Text("›", fontSize = 26.sp, color = NovaColors.Cyan)
    }
}

/** While guiding, in the wide panel: the next turns ("Then") and the battery at arrival with the stop, if any. */
@Composable
private fun NextSteps(ui: NavUi, parked: Boolean, modifier: Modifier) {
    Column(modifier.glass().padding(horizontal = 18.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Then", color = NovaColors.Muted, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Secondary)
        // the turn card above already shows the next maneuver: the list starts at the one after it
        Box(Modifier.weight(1f).fillMaxWidth()) { TurnRows(ui, parked, skipNext = true) }
        ui.energy?.let { e ->
            Column(Modifier.fillMaxWidth().background(NovaColors.CyanSoft, org.oceanlive.nova.ui.rounded(20.dp)).padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text("Arrive with ${Math.round(e.arrivalPct).coerceAtLeast(0)}%" + (e.stopName?.let { " at $it" } ?: ""), color = NovaColors.Ink,
                    fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(e.warning ?: if (e.stopName != null) "Then on to ${ui.destination?.name?.ifBlank { null } ?: "the destination"}" else "No charging stop needed",
                    color = if (e.warning != null) NovaColors.Warn else NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary, maxLines = 2)
            }
        }
    }
}

/** Now, for arrival times: the pinned [LocalNow] in previews and screenshot tests, otherwise the wall clock. */
@Composable
private fun clockNow(): Long = LocalNow.current?.time ?: System.currentTimeMillis()

/** The arrival bar in the wide panel: arrival time big, time and distance left, Mute and End (tap twice). */
@Composable
private fun ArrivalBar(ui: NavUi, mapOk: Boolean, listView: Boolean, onToggleList: () -> Unit) {
    val context = LocalContext.current
    val g = ui.guidance
    val imperial = NavSession.imperial()
    var confirmEnd by remember { mutableStateOf(false) }
    LaunchedEffect(confirmEnd) { if (confirmEnd) { delay(4000); confirmEnd = false } }
    Row(Modifier.fillMaxWidth().glass(fill = NovaColors.Deep).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            if (g != null) {
                val leftS = g.remainingS + ui.chargeMinLeft * 60
                Text(NavFormat.arrival(clockNow(), leftS), color = NovaColors.Ink, fontFamily = Display, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                Text(NavFormat.duration(leftS) + " · " + NavFormat.distance(g.remainingM, imperial), color = NovaColors.Muted, fontFamily = Body,
                    fontSize = NovaType.Secondary, maxLines = 1)
            } else Text("Arrival", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Body)
        }
        NavButton(if (ui.muted) "Unmute" else "Mute", false) { NavSession.setMuted(!ui.muted) }
        // End in Coral, the design's stop colour (two taps: no dialog while driving)
        Box(Modifier.heightIn(min = 60.dp).press { if (confirmEnd) NavSession.end(context) else confirmEnd = true }
            .background(org.oceanlive.nova.ui.CORAL, PillShape).semantics { contentDescription = if (confirmEnd) "Tap again to end the trip" else "End the trip" }
            .padding(horizontal = 22.dp), contentAlignment = Alignment.Center) {
            Text(if (confirmEnd) "Tap to end" else "End", color = org.oceanlive.nova.ui.INK, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 1)
        }
    }
}

/**
 * Signed out: the sign-in card and, when location is off or not allowed, the button that fixes it. The Charge tab works
 * without an account and sends people here for it.
 */
@Composable
private fun SignedOut() {
    val context = LocalContext.current
    var gps by remember { mutableStateOf(org.oceanlive.nova.nav.GpsState.OK) }
    if (!LocalInspectionMode.current) LaunchedEffect(Unit) {
        while (true) { gps = withContext(Dispatchers.IO) { org.oceanlive.nova.nav.GpsStatus.state(context) }; delay(3000) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SignInCard()
        if (gps == org.oceanlive.nova.nav.GpsState.NO_PERMISSION || gps == org.oceanlive.nova.nav.GpsState.LOCATION_OFF) GpsCard(gps) { gps = it }
    }
}

/** Why there is no position, while that can be fixed here (permission, location switched off); asked every 3 s. */
@Composable
private fun rememberGpsProblem(): androidx.compose.runtime.MutableState<org.oceanlive.nova.nav.GpsState?> {
    val context = LocalContext.current
    val s = remember { mutableStateOf<org.oceanlive.nova.nav.GpsState?>(null) }
    if (!LocalInspectionMode.current) LaunchedEffect(Unit) {
        while (true) {
            s.value = withContext(Dispatchers.IO) { org.oceanlive.nova.nav.GpsStatus.state(context) }
                .takeIf { it == org.oceanlive.nova.nav.GpsState.NO_PERMISSION || it == org.oceanlive.nova.nav.GpsState.LOCATION_OFF }
            delay(3000)
        }
    }
    return s
}

@Composable
private fun SignInCard() {
    val open = LocalOpenTab.current
    Column(Modifier.fillMaxWidth().glass().padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Label("Navigate")
        Text(NavApi.SIGN_IN, color = NovaColors.Ink, fontFamily = Body, fontSize = 22.sp)
        Text("Routes and search come from Ocean Live's map service, so navigation needs the same sign-in as the copilot.",
            color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
        NavButton("Open Settings", true) { open(Tab.SETTINGS) }
    }
}

/** Search (Park only), results, favourites and recents. While moving: no text field at all, three places at most. */
@Composable
private fun Planner(ui: NavUi, parked: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<NavPlace>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var searchNote by remember { mutableStateOf<String?>(null) }
    // one address at more than one map point: the gateway's note over the list (the driver picks; nothing is chosen)
    var conflictNote by remember { mutableStateOf<String?>(null) }
    var searchedFor by remember { mutableStateOf("") }
    var searchMs by remember { mutableLongStateOf(0L) }
    // a business search asks the web through the gateway and takes a few seconds: say so on the button
    LaunchedEffect(searching) {
        val t0 = android.os.SystemClock.elapsedRealtime()
        searchMs = 0L
        while (searching) { delay(250); searchMs = android.os.SystemClock.elapsedRealtime() - t0 }
    }
    var places by remember { mutableStateOf<Pair<List<NavPlace>, List<NavPlace>>>(emptyList<NavPlace>() to emptyList()) }
    var saved by remember { mutableIntStateOf(0) }
    LaunchedEffect(ui.phase, saved) {
        places = withContext(Dispatchers.IO) { runCatching { NavPlaces.favourites(context) to NavPlaces.recents(context) }.getOrDefault(emptyList<NavPlace>() to emptyList()) }
    }
    // leaving Park: the keyboard goes, and so do the results (no lists to read while driving); a search still
    // running is cancelled, and one that lands after the car left Park is dropped (below)
    var searchJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val parkedNow by rememberUpdatedState(parked)
    LaunchedEffect(parked) {
        if (!parked) { focus.clearFocus(force = true); searchJob?.cancel(); results = emptyList(); searchNote = null; conflictNote = null }
    }

    fun submit() {
        val q = query.trim()
        if (q.length < 2 || searching) return
        searching = true; searchError = null; searchNote = null; conflictNote = null; searchedFor = q; results = emptyList()
        searchJob = scope.launch {
            try {
                val here = org.oceanlive.nova.nav.GpsStatus.freshest(NavLocation.last, LiveMap.location.value)
                // the list only: the driver taps one (Nova never routes to the first result by itself)
                val found = NavApi.search(context, q, here?.latitude, here?.longitude)
                if (!parkedNow) return@launch                    // the car moved off while it searched: no list
                results = found.places
                searchNote = org.oceanlive.nova.nav.PlaceList.note(found.smartUnavailable)
                conflictNote = found.conflictNote
                if (results.isEmpty()) searchError = "Nothing found for \"$q\"."
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: NavApi.NavError) { searchError = e.message }
            catch (e: Exception) { searchError = "Search failed: no connection?" }
            finally { searching = false }
        }
    }
    fun go(p: NavPlace) { results = emptyList(); searchNote = null; conflictNote = null; focus.clearFocus(); NavSession.plan(context, p) }

    Column(modifier.glass().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (parked) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (org.oceanlive.nova.ui.Stock.on) org.oceanlive.nova.ui.StockSearch(query, { query = it.take(200) }, "Where to?", Modifier.weight(1f)) { submit() }
                else OutlinedTextField(query, { query = it.take(200) }, Modifier.weight(1f), singleLine = true,
                    label = { Text("Where to?") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }))
                NavButton(if (searching) org.oceanlive.nova.nav.PlaceList.searchingLabel(searchedFor, searchMs) else "Search", true) { submit() }
            }
            if (searching && org.oceanlive.nova.nav.PlaceList.likelyWeb(searchedFor) && searchMs >= org.oceanlive.nova.nav.PlaceList.WEB_AFTER_MS)
                Text("Looking up \"${searchedFor.take(40)}\" on the web near you. This takes a few seconds.", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
            searchError?.let { Text(it, color = NovaColors.Warn, fontFamily = Body, fontSize = NovaType.Body) }
        } else {
            Text("Search in Park, or ask Driftwood to navigate.", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Lead)
        }
        // no position for planning: why, and the button that fixes it (also before a plan, when it's already clear)
        val inspect = LocalInspectionMode.current
        var liveGps by remember { mutableStateOf(org.oceanlive.nova.nav.GpsState.OK) }
        if (!inspect) {
            val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
            LaunchedEffect(lifecycle) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {   // not behind another app
                    while (true) {
                        liveGps = withContext(Dispatchers.IO) {
                            // access granted meanwhile (the car's ADB at start, Android's settings): ask for updates again
                            if (!org.oceanlive.nova.nav.NavLocation.registered && org.oceanlive.nova.nav.GpsStatus.hasPermission(context))
                                org.oceanlive.nova.nav.NavLocation.refresh(context)
                            org.oceanlive.nova.nav.GpsStatus.state(context)
                        }
                        delay(3000)
                    }
                }
            }
            org.oceanlive.nova.ui.OnResume {
                // back from Android's location settings or app info: ask for updates again and go on with the plan
                val st = org.oceanlive.nova.nav.GpsStatus.state(context)
                liveGps = st
                if (ui.gps != null && (st == org.oceanlive.nova.nav.GpsState.OK || st == org.oceanlive.nova.nav.GpsState.NO_FIX_YET) &&
                    ui.gps != org.oceanlive.nova.nav.GpsState.NO_FIX_YET) NavSession.retry(context)
            }
        }
        val gpsShown = ui.gps ?: liveGps.takeIf { it == org.oceanlive.nova.nav.GpsState.NO_PERMISSION || it == org.oceanlive.nova.nav.GpsState.LOCATION_OFF }
        if (gpsShown != null && !inspect) GpsCard(gpsShown) { liveGps = it }
        if (ui.gps == null) ui.error?.let { Text(it, color = NovaColors.Warn, fontFamily = Body, fontSize = NovaType.Lead) }
        val list: List<Pair<String, NavPlace>> = if (results.isNotEmpty()) results.map { "" to it }
            else places.first.map { "★" to it } + places.second.map { "" to it }
        // three at most while moving, no scrolling (driver distraction rules)
        val shown = if (parked) list.take(8) else list.take(3)
        if (results.isEmpty() && shown.isNotEmpty()) Label(if (places.first.isNotEmpty()) "Favourites and recent" else "Recent")
        if (results.isNotEmpty()) {
            conflictNote?.let { Text(it, color = NovaColors.Warn, fontFamily = Body, fontSize = NovaType.Body, fontWeight = FontWeight.SemiBold) }
            Label(if (results.size == 1) "1 place: tap it to see the route" else "${results.size} places, best matches first: tap one")
            searchNote?.let { Text(it, color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary) }
        }
        for ((mark, p) in shown) PlaceRow(mark, p, if (results.isNotEmpty()) org.oceanlive.nova.nav.PlaceList.conflictLabel(p, results) else null) { go(p) }
        // on Stock this is in Home's "More", with the way there (ui/HomeWork.kt)
        if (parked && results.isEmpty() && ui.phase == NavPhase.IDLE && !org.oceanlive.nova.ui.Stock.on)
            org.oceanlive.nova.ui.SaveHomeWork(onSaved = { saved++ }) { text, onClick -> NavButton(text, false, onClick = onClick) }
    }
}

/**
 * No position for planning, and the fix: location access (the car's ADB first, else Android's own dialog), location
 * on (the car's ADB first, else Android's location settings), or another try when there's no fix yet. [onState]
 * gets the state after a fix was tried.
 */
@Composable
private fun GpsCard(state: org.oceanlive.nova.nav.GpsState, onState: (org.oceanlive.nova.nav.GpsState) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var note by remember(state) { mutableStateOf<String?>(null) }
    fun after() {
        val st = org.oceanlive.nova.nav.GpsStatus.state(context)
        onState(st)
        if (st != org.oceanlive.nova.nav.GpsState.NO_PERMISSION && st != org.oceanlive.nova.nav.GpsState.LOCATION_OFF) NavSession.retry(context)
        else org.oceanlive.nova.nav.NavLocation.refresh(context)
    }
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.any { it }) { note = null; after() }
        else note = "Android didn't give Driftwood location access. Allow it in Android's Settings: Apps, Driftwood, Permissions, Location."
    }
    Column(Modifier.fillMaxWidth().glass(org.oceanlive.nova.ui.rounded(22.dp), NovaColors.GlassDark).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        org.oceanlive.nova.nav.GpsStatus.message(state)?.let {
            Text(it, color = NovaColors.Warn, fontFamily = Body, fontSize = NovaType.Lead, fontWeight = FontWeight.SemiBold)
        }
        val why = when (state) {
            org.oceanlive.nova.nav.GpsState.NO_PERMISSION -> "Navigate needs the car's position to plan a route."
            org.oceanlive.nova.nav.GpsState.LOCATION_OFF -> "Navigate needs the GPS to plan a route and guide you."
            else -> null
        }
        why?.let { Text(it, color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary) }
        note?.let { Text(it, color = NovaColors.Warn, fontFamily = Body, fontSize = NovaType.Secondary) }
        val label = org.oceanlive.nova.nav.GpsStatus.action(state) ?: return@Column
        NavButton(if (busy) "Asking the car…" else label, true) {
            if (busy) return@NavButton
            when (state) {
                org.oceanlive.nova.nav.GpsState.NO_PERMISSION -> { busy = true; scope.launch {
                    // the car's ADB grants it with no dialog; elsewhere (or when it doesn't answer) Android asks
                    val r = withContext(Dispatchers.IO) { org.oceanlive.nova.icc.Grants.grantLocation(context) }
                    busy = false
                    if (r == null) after()
                    else runCatching {
                        ask.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION))
                    }.onFailure { note = "Allow location in Android's Settings: Apps, Driftwood, Permissions." }
                } }
                org.oceanlive.nova.nav.GpsState.LOCATION_OFF -> { busy = true; scope.launch {
                    val on = withContext(Dispatchers.IO) {
                        org.oceanlive.nova.nav.LiveMap.enableGpsOverAdb(context) && org.oceanlive.nova.nav.GpsStatus.gpsEnabled(context)
                    }
                    busy = false
                    if (on) after()
                    else runCatching {
                        context.startActivity(android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.onFailure { note = "Turn on location in Android's Settings: Security & location, Location." }
                } }
                else -> NavSession.retry(context)
            }
        }
    }
}

@Composable
private fun PlaceRow(mark: String, p: NavPlace, conflict: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().press(onClick = onClick).glass(PillShape, NovaColors.GlassDark).padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (mark.isNotEmpty()) Text(mark, color = NovaColors.Cyan, fontSize = 20.sp)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.Text(p.name, color = NovaColors.Ink, fontFamily = Body, fontSize = 19.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (p.hit?.web == true) WebBadge()
                if (conflict != null) ConflictBadge(conflict)
            }
            val address = p.label.takeIf { it.isNotBlank() && it != p.name }
            if (address != null) androidx.compose.material3.Text(address, color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val far = p.hit?.far == true
        org.oceanlive.nova.nav.PlaceList.distanceText(p.km, NavSession.imperial(), far)?.let {
            Text(it, color = if (far) NovaColors.Warn else NovaColors.Muted, fontSize = NovaType.Secondary, fontWeight = if (far) FontWeight.SemiBold else FontWeight.Normal)
        }
    }
}

/** The small "web" mark on a result the gateway's web search found (a business named on the web, then geocoded). */
@Composable
private fun WebBadge() {
    Text("web", color = NovaColors.Cyan, fontFamily = Body, fontSize = NovaType.Caption, fontWeight = FontWeight.Medium,
        modifier = Modifier.border(1.dp, NovaColors.Cyan, PillShape).padding(horizontal = 6.dp, vertical = 1.dp))
}

/** The small amber "2 map points" mark: the gateway found this address at more than one point, far apart. */
@Composable
private fun ConflictBadge(text: String) {
    Text(text, color = NovaColors.Warn, fontFamily = Body, fontSize = NovaType.Caption, fontWeight = FontWeight.Medium, maxLines = 1,
        modifier = Modifier.border(1.dp, NovaColors.Warn, PillShape).padding(horizontal = 6.dp, vertical = 1.dp))
}

/** The route preview: destination, distance, time, arrival time; Start, Cancel, and the copilot's external-app offer. */
@Composable
private fun Preview(ui: NavUi, parked: Boolean) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val imperial = NavSession.imperial()
    Column(Modifier.fillMaxWidth().glass().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        androidx.compose.material3.Text(ui.destination?.name?.ifBlank { null } ?: org.oceanlive.nova.ui.Lang.t("Destination"), color = NovaColors.Ink, fontFamily = Display,
            fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        ui.notice?.let { Text(it, color = NovaColors.Warn, fontFamily = Body, fontSize = 18.sp) }
        val r = ui.route
        val opt = ui.options.getOrNull(ui.selected)
        if (r == null && ui.gpsWaitMs != null) {
            // no fix yet: how long so far, out of the ~45 s planning waits
            val waited = ui.gpsWaitMs
            Text(org.oceanlive.nova.nav.GpsStatus.waitingLine(waited), color = NovaColors.Muted, fontFamily = Body, fontSize = 18.sp)
            androidx.compose.material3.LinearProgressIndicator(
                gapSize = 0.dp, drawStopIndicator = {}, progress = { (waited.toFloat() / org.oceanlive.nova.nav.GpsStatus.FIX_WAIT_MS).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(), color = NovaColors.Cyan, trackColor = NovaColors.Glass)
        }
        else if (r == null) Text("Planning the route…", color = NovaColors.Muted, fontFamily = Body, fontSize = 18.sp)
        else if (ui.options.size >= 2) {
            // Fastest and Eco side by side: drive time and arrival battery for each; the owner taps one
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ui.options.forEachIndexed { i, o -> OptionCard(o, i == ui.selected, imperial, ui.findingStops, Modifier.weight(1f)) { NavSession.choose(i) } }
            }
        } else Row(horizontalArrangement = Arrangement.spacedBy(22.dp), verticalAlignment = Alignment.Bottom) {
            val total = opt?.minutes ?: r.totalMin
            Stat(NavFormat.duration(total * 60), if (opt != null && opt.chargeMinutes > 0) "with charging" else "drive")
            Stat(NavFormat.distance(r.totalKm * 1000, imperial), "distance")
            Stat(NavFormat.arrival(clockNow(), total * 60), "arrive")
            opt?.arrivalPct?.let { BatteryStat(it, opt.rangeText ?: "est. at arrival", opt.reserve, pending = ui.findingStops && opt.needsCharging) }
        }
        if (r != null && ui.approxStart)
            Text("Start is approximate: the car's last known position (no GPS fix yet).", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
        if (opt != null) {
            val finding = ui.findingStops && opt.needsCharging
            // while the stops are being found, the direct route's "not enough battery" isn't the trip's outcome
            if (!finding) opt.warning?.let { Text(it, color = NovaColors.Warn, fontFamily = Body, fontSize = NovaType.Lead, fontWeight = FontWeight.SemiBold) }
            if (finding) Text(org.oceanlive.nova.nav.NavEnergy.findingText(opt, ui.reservePct), color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
            // the charging stops of the picked route: three at most (the preview doesn't scroll), then a count
            for ((k, st) in opt.stops.take(MAX_STOP_ROWS).withIndex()) StopRow(k + 1, st)
            if (opt.stops.size > MAX_STOP_ROWS) {
                val more = opt.stops.size - MAX_STOP_ROWS
                Text("+$more more charging ${if (more == 1) "stop" else "stops"}", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
            }
            opt.stopsNote?.let { Text(it, color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary) }
        }
        // a voice request starts by itself: show the countdown on the Start button (Cancel stops it)
        var left by remember { mutableLongStateOf(0L) }
        LaunchedEffect(ui.autoStartAt) {
            val at = ui.autoStartAt ?: run { left = 0L; return@LaunchedEffect }
            while (true) {
                left = maxOf(0L, at - android.os.SystemClock.elapsedRealtime())
                if (left == 0L) break
                delay(250)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            // a voice trip that needs charging waits for its stops after the countdown: say so (it hasn't failed)
            val startLabel = when {
                ui.autoStartAt != null && left > 0 -> "Starting in ${(left + 999) / 1000}"
                ui.autoStartAt != null && ui.findingStops -> "Finding charging stops…"
                else -> "Start"
            }
            if (r != null) NavButton(startLabel, true) { NavSession.start(context) }
            NavButton("Cancel", false) { NavSession.clear() }
            ui.external?.let { (app, uri) ->
                NavButton("Open in $app", false) { NavHandoff.openExternal(context, uri)?.let(toast) }
            }
        }
    }
}

/** One route in the preview (Fastest or Eco): time with charging, arrival battery, and Eco's difference. */
@Composable
private fun OptionCard(o: org.oceanlive.nova.nav.RouteOption, picked: Boolean, imperial: Boolean, findingStops: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(modifier.press(onClick = onClick).background(if (picked) NovaColors.CyanSoft else NovaColors.GlassDark, shape)
        .border(2.dp, if (picked) NovaColors.Cyan else NovaColors.GlassDark, shape).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // Eco's saving assumes driving at most the eco costing's top speed: the title says so
        val eco = o.kind == org.oceanlive.nova.nav.OptionKind.ECO
        // only the eco costing's own route is capped at its top speed; an alternate of the fastest answer isn't
        Text(if (eco && o.capped) "Eco · max ${ecoTopSpeed(imperial)}" else if (eco) "Eco" else "Fastest", color = if (picked) NovaColors.Ink else NovaColors.Muted,
            fontFamily = Body, fontSize = NovaType.Lead, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Bottom) {
            Stat(NavFormat.duration(o.minutes * 60), if (o.chargeMinutes > 0) "with charging" else NavFormat.distance(o.route.totalKm * 1000, imperial))
            o.arrivalPct?.let { BatteryStat(it, o.rangeText ?: "est. at arrival", o.reserve, pending = findingStops && o.needsCharging) }
        }
        o.delta?.let { Text(it, color = NovaColors.Cyan, fontFamily = Body, fontSize = NovaType.Body, fontWeight = FontWeight.SemiBold, maxLines = 1) }
    }
}

/** "105 km/h" or "65 mph": the eco route's top speed in the car's units. */
internal fun ecoTopSpeed(imperial: Boolean): String =
    if (imperial) "${Math.round(NavApi.ECO_TOP_SPEED_KMH / 1.609344)} mph" else "${NavApi.ECO_TOP_SPEED_KMH} km/h"

/** The preview lists this many charging stops at most (it doesn't scroll), then "+N more". */
private const val MAX_STOP_ROWS = 3

/**
 * A battery % with its caption, amber below the reserve and red when the car may not get there. [pending]: the
 * direct route's figure while charging stops are still being found, muted and captioned as such (not an alarm).
 */
@Composable
private fun BatteryStat(pct: Double, label: String, level: org.oceanlive.nova.nav.energy.ReserveLevel, pending: Boolean = false) {
    if (pending) {
        Column {
            Text("${Math.round(pct).coerceAtLeast(0)}%", color = NovaColors.Muted, fontFamily = Display, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
            Text("without charging", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
        }
        return
    }
    val color = when (level) {
        org.oceanlive.nova.nav.energy.ReserveLevel.OK -> NovaColors.Ink
        org.oceanlive.nova.nav.energy.ReserveLevel.BELOW_RESERVE -> NovaColors.Warn
        org.oceanlive.nova.nav.energy.ReserveLevel.CANNOT_REACH -> NovaColors.Bad
    }
    Column {
        // an estimate: "≈", and the label carries its spread ("est. 10–34%")
        Text("≈${Math.round(pct).coerceAtLeast(0)}%", color = color, fontFamily = Display, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
        Text(label, color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
    }
}

/** A charging stop in the preview: one line. */
@Composable
private fun StopRow(n: Int, st: org.oceanlive.nova.nav.energy.ChargeStop) {
    Row(Modifier.fillMaxWidth().background(NovaColors.GlassDark, PillShape).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("⚡$n", color = NovaColors.Cyan, fontFamily = Body, fontSize = NovaType.Body, fontWeight = FontWeight.Bold)
        androidx.compose.material3.Text(st.name, color = NovaColors.Ink, fontFamily = Body, fontSize = NovaType.Body, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f))
        st.arrivePct?.let { Text("arrive ${Math.round(it).coerceAtLeast(0)}%", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary) }
        Text(st.cardText, color = NovaColors.Ink, fontFamily = Body, fontSize = NovaType.Body, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** While guiding, near and at a charging stop: "Charge to 80% (~25 min)", then on to the destination. */
@Composable
private fun ChargeCard(stop: org.oceanlive.nova.nav.energy.ChargeStop, here: Boolean, ui: NavUi) {
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp).glass(fill = NovaColors.Panel).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(if (here) "Charging stop" else "Next: charging stop", color = NovaColors.Cyan, fontFamily = Body, fontSize = NovaType.Body, fontWeight = FontWeight.Bold)
        androidx.compose.material3.Text(stop.name, color = NovaColors.Ink, fontFamily = Body, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(stop.cardText, color = NovaColors.Ink, fontFamily = Display, fontSize = 30.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        if (here) {
            val dest = ui.destination?.name?.ifBlank { null } ?: "the destination"
            Text("Then continue to $dest", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Stat(value: String, label: String) {
    Column {
        Text(value, color = NovaColors.Ink, fontFamily = Display, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
        Text(label, color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
    }
}

/** The next-turn banner: big arrow, distance, street (one line), "then" hint, rerouting/notice line, lanes. */
@Composable
private fun Banner(ui: NavUi, panel: Boolean = false) {
    val g = ui.guidance
    val r = ui.route
    val imperial = NavSession.imperial()
    // the design's turn card on Driftwood: Deep sea with a Sunshine arrow and Shell words
    val brand = panel && org.oceanlive.nova.ui.LocalNovaLook.current.scenery
    val ink = if (brand) org.oceanlive.nova.ui.SHELL else NovaColors.Ink
    val arrow = if (brand) org.oceanlive.nova.ui.SUNSHINE else NovaColors.Cyan
    Column(Modifier.fillMaxWidth().then(if (brand) Modifier.background(org.oceanlive.nova.ui.DEEP_SEA, org.oceanlive.nova.ui.rounded(30.dp)) else Modifier.glass(fill = NovaColors.Panel))
        .padding(horizontal = 20.dp, vertical = 16.dp)) {
        if (ui.phase == NavPhase.ARRIVED) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                TurnArrow(org.oceanlive.nova.nav.Turn.ARRIVE, arrow, 96.dp)
                Text("You have arrived", color = ink, fontFamily = Display, fontSize = 34.sp, fontWeight = FontWeight.Bold)
            }
            return@Column
        }
        if (g == null || r == null) {
            Text("Waiting for GPS…", color = NovaColors.Muted, fontFamily = Body, fontSize = 22.sp)
            return@Column
        }
        val step = r.steps.getOrNull(g.nextIdx) ?: r.steps.lastOrNull()
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            TurnArrow(step?.turn ?: org.oceanlive.nova.nav.Turn.STRAIGHT, if (g.offRoute) NovaColors.Warn else arrow, if (panel) 80.dp else 104.dp)
            Column(Modifier.weight(1f)) {
                Text(NavFormat.distance(g.distToNextM, imperial), color = ink, fontFamily = Display, fontSize = 48.sp,
                    fontWeight = FontWeight.Bold, maxLines = 1)
                val street = listOfNotNull(step?.exitNumber?.let { "Exit $it" }, step?.street?.ifBlank { null } ?: step?.exitToward ?: step?.instruction)
                    .joinToString(" · ")
                androidx.compose.material3.Text(street, color = ink, fontFamily = Body, fontSize = if (panel) 22.sp else 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            // the maneuver the voice says with this one ("… Then turn left"): its arrow only
            PromptScheduler.thenIndex(r, g.nextIdx, g.speedMps)?.let { k ->
                Column(Modifier.background(NovaColors.GlassDark, RoundedCornerShape(14.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Then", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
                    TurnArrow(r.steps[k].turn, NovaColors.Ink, 44.dp)
                }
            }
        }
        val line = ui.notice ?: if (ui.replanning) "Planning the new route…" else if (g.offRoute) "Off route" else ui.energy?.warning
        line?.let { Text(it, color = NovaColors.Warn, fontFamily = Body, fontSize = 18.sp, modifier = Modifier.padding(top = 6.dp)) }
        // say why Nova is silent (a leftover Google Maps or Waze trip takes the voice)
        if (ui.voiceBlocked && !ui.muted) Text("Voice off: another maps app is guiding", color = NovaColors.Muted, fontFamily = Body,
            fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 4.dp))
        // lanes: from 2 km before a motorway maneuver, 500 m in town, only when some lanes are wrong for the route
        if (step != null && ManeuverMap.lanesWorthShowing(step.lanes) &&
            g.distToNextM <= (if (ManeuverMap.isHighway(step.type)) 2000.0 else 500.0)) {
            LaneStrip(step.lanes, Modifier.padding(top = 10.dp))
        }
    }
}

@Composable
private fun LaneStrip(lanes: List<org.oceanlive.nova.nav.guide.NavLane>, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().background(NovaColors.GlassDark, PillShape).padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.Center) {
        for (l in lanes) {
            val c = if (l.valid) NovaColors.Ink else NovaColors.Ink.copy(alpha = .35f)
            TurnArrow(ManeuverMap.laneArrow(l), c, 44.dp, Modifier.padding(horizontal = 4.dp))
        }
    }
}

/** The picture tests: the limit the car knows. */
internal var carLimitPreview: CarLimit.Limit? = null

/**
 * The speed limit: the one the car itself reads (its camera and map, nav/guide/CarLimit.kt), also without a route, else the
 * route's ([map]). On the passenger side, clear of the floating buttons on the driver's edge. Shown, never a warning.
 */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.LimitBadge(map: String?) {
    val rhd = org.oceanlive.nova.icc.DriveSide.flow(LocalContext.current).collectAsState().value == true
    if (!LocalInspectionMode.current) {
        LifecycleStartEffect(Unit) { val h = CarLimit.subscribe(); onStopOrDispose { h.close() } }
        // the reader may stop (Demo, no bridge): an old limit goes by itself
        org.oceanlive.nova.ui.WhileShown { while (true) { delay(1_000); CarLimit.trim(android.os.SystemClock.elapsedRealtime()) } }
    }
    val car by CarLimit.now.collectAsState()
    val read = carLimitPreview ?: car
    CarLimit.shown(read, map, NavSession.imperial())?.let {
        SpeedBadge(it, guess = read != null && OwnerPreview.tellsGuess(CarLimit.CONFIRMED), Modifier.align(if (rhd) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = 12.dp))
    }
}

/** Advisory speed limit (the car's own, or OpenStreetMap data): Nova's own dark tile with a "limit" caption, not a road-sign look. [guess]: what the car says there wasn't compared with the signs yet. */
@Composable
private fun SpeedBadge(text: String, guess: Boolean, modifier: Modifier = Modifier) {
    Column(modifier.then(if (guess) Modifier.size(108.dp, 92.dp) else Modifier.size(76.dp)).background(NovaColors.Panel, RoundedCornerShape(16.dp)).border(2.dp, NovaColors.Muted, RoundedCornerShape(16.dp)),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(text, color = NovaColors.Ink, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = if (text.length > 2) 24.sp else 28.sp)
        Text("limit", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Caption)
        if (guess) Text("unconfirmed", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Caption, maxLines = 1, softWrap = false)
    }
}

/** Recentre and list view: on the passenger side, low, away from the floating buttons on the driver edge. */
@Composable
private fun MapButtons(follow: Boolean, onRecenter: () -> Unit, onList: () -> Unit) {
    val rhd = org.oceanlive.nova.icc.DriveSide.flow(LocalContext.current).collectAsState().value == true
    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = if (rhd) Arrangement.Start else Arrangement.End) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!follow) NavButton("Recenter", true, onClick = onRecenter)
            NavButton("Turns", false, onClick = onList)
        }
    }
}

/** Arrival time, time and distance left, Mute (here so it shows in the map and list views alike), End (tap twice: no dialog while driving). */
@Composable
private fun EtaStrip(ui: NavUi, mapOk: Boolean, listView: Boolean, onToggleList: () -> Unit) {
    val context = LocalContext.current
    val g = ui.guidance
    val imperial = NavSession.imperial()
    var confirmEnd by remember { mutableStateOf(false) }
    LaunchedEffect(confirmEnd) { if (confirmEnd) { delay(4000); confirmEnd = false } }
    Row(Modifier.fillMaxWidth().glass(fill = NovaColors.Panel).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        if (g != null) {
            // the stops still ahead charge for a while: the arrival time counts it, as the preview did
            val leftS = g.remainingS + ui.chargeMinLeft * 60
            Stat(NavFormat.arrival(clockNow(), leftS), "arrive")
            Stat(NavFormat.duration(leftS), if (ui.chargeMinLeft > 0.5) "with charging" else "left")
            Stat(NavFormat.distance(g.remainingM, imperial), "to go")
            ui.energy?.let { e -> BatteryStat(e.arrivalPct, if (e.stopName != null) "at stop" else "at arrival", e.level) }
        }
        Spacer(Modifier.weight(1f))
        NavButton(if (ui.muted) "Unmute" else "Mute", false) { NavSession.setMuted(!ui.muted) }
        if (listView && mapOk) NavButton("Map", false, onClick = onToggleList)
        NavButton(if (confirmEnd) "Tap to end" else "End", confirmEnd) {
            if (confirmEnd) NavSession.end(context) else confirmEnd = true
        }
    }
}

/**
 * The no-map guidance view: upcoming turns with the distance to each. In Park it scrolls; while moving it shows the
 * next three, one line each, with no scrolling (driver distraction rules). After the last turn, only the arrival row.
 */
@Composable
private fun TurnList(ui: NavUi, parked: Boolean, modifier: Modifier) {
    if (ui.route == null) return
    Box(modifier.glass().padding(12.dp)) { TurnRows(ui, parked) }
}

/**
 * The rows of [TurnList] (in Park a scrolling list, while moving three fixed rows). [skipNext]: leave out the next
 * maneuver, for the wide panel where the turn card already shows it.
 */
@Composable
private fun TurnRows(ui: NavUi, parked: Boolean, skipNext: Boolean = false) {
    val r = ui.route ?: return
    val g = ui.guidance
    val imperial = NavSession.imperial()
    val along = g?.alongM ?: 0.0
    // while moving: three rows of one line each (arrow, distance, street), nothing to read twice
    val rows = turnRows(r.steps.size, g?.nextIdx, if (parked) 40 else 3, skipNext)
    @Composable fun row(k: Int) {
        val s = r.steps[k]
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            TurnArrow(s.turn, NovaColors.Cyan, 44.dp)
            Text(NavFormat.distance(r.stepM[k] - along, imperial), color = NovaColors.Ink, fontFamily = Display,
                fontSize = 22.sp, modifier = Modifier.width(110.dp))
            androidx.compose.material3.Text(if (parked) s.instruction else s.street.ifBlank { s.instruction }, color = NovaColors.Ink, fontFamily = Body,
                fontSize = 18.sp, maxLines = if (parked) 2 else 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (parked) {
        LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(rows) { k -> row(k) }
        }
    } else {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (k in rows) row(k)
        }
    }
}

/**
 * Pure: the step indexes the turn list shows. From the next maneuver (or the first after the start, before any fix),
 * at most [max]; after the last maneuver ([next] = -1) only the arrival (the last step). [skipNext] starts one later
 * (the wide panel's "Then" list, under the turn card that shows the next maneuver).
 */
internal fun turnRows(steps: Int, next: Int?, max: Int, skipNext: Boolean = false): List<Int> {
    if (steps <= 1) return emptyList()
    // after the last maneuver the turn card shows the arrival itself: nothing left to list under it
    if (next != null && next < 0) return if (skipNext) emptyList() else listOf(steps - 1)
    // before a fix the turn card waits for GPS and shows no maneuver, so nothing is skipped
    val from = (next ?: 1).coerceIn(1, steps - 1) + if (skipNext && next != null) 1 else 0
    return (from until steps).take(max)
}

@Composable
private fun MapProblem(why: String, onRetry: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).glass().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("$why Guidance works without it (turn list).", color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary, modifier = Modifier.weight(1f))
        NavButton("Try the map again", false, onClick = onRetry)
    }
}

@Composable
private fun NavButton(text: String, on: Boolean, onClick: () -> Unit) {
    if (org.oceanlive.nova.ui.Stock.on) { org.oceanlive.nova.ui.StockButton(text, filled = on, slim = true, onClick = onClick); return }
    Row(Modifier.press(onClick = onClick).glass(PillShape, if (on) NovaColors.CyanSoft else NovaColors.Glass)
        .padding(horizontal = 22.dp, vertical = 14.dp)) {
        Text(text, color = if (on) NovaColors.Ink else NovaColors.Muted, fontFamily = Body, fontSize = 18.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/**
 * The navigation's own map outside the Navigate page (the map card of ui/StockMapCard.kt): the route, and the road ahead
 * up, following the car. Only a picture: whoever draws it takes the touches. The same map, freed the same way ([MapHost]).
 */
@Composable
internal fun NavTripMap(ui: NavUi, onFailed: (String) -> Unit, modifier: Modifier) =
    MapHost(ui, follow = true, recenter = 0, onGesture = {}, onFailed = onFailed, modifier = modifier)

/**
 * The MapLibre view, alive only while this composable is: made on first composition (MapLibre's native library loads
 * here, not at Nova's start), follows the screen's lifecycle, destroyed on dispose. Any failure to start (no GL,
 * missing library) switches the screen to the turn list via [onFailed].
 */
@Composable
private fun MapHost(ui: NavUi, follow: Boolean, recenter: Int, onGesture: () -> Unit, onFailed: (String) -> Unit, modifier: Modifier) {
    // Only one live map on the ICC: NovaApp is composed in the main screen and in the driving overlay, and the hidden
    // one is STOPPED. A stopped screen frees its map (GL surface, tiles, style) and makes a new one when it starts.
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    var started by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_START) started = true
            if (e == Lifecycle.Event.ON_STOP) started = false
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    if (started) LiveMapHost(ui, follow, recenter, onGesture, onFailed, modifier)
    else Box(modifier.background(NovaColors.Deep))   // the look's ground (Shell by day on Driftwood), not a black flash
}

@Composable
private fun LiveMapHost(ui: NavUi, follow: Boolean, recenter: Int, onGesture: () -> Unit, onFailed: (String) -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    val failed by rememberUpdatedState(onFailed)
    val gesture by rememberUpdatedState(onGesture)
    // the map is painted in the current look (its colour tokens, read once when the map opens)
    val tokens = org.oceanlive.nova.nav.map.MapPalette.Tokens(
        background = NovaColors.Deep.toArgb(), surface = NovaColors.Navy.toArgb(), panel = NovaColors.Panel.toArgb(),
        ink = NovaColors.Ink.toArgb(), muted = NovaColors.Muted.toArgb(), accent = NovaColors.Cyan.toArgb())
    val map = remember {
        try { NavMap(context, onFailed = { failed(it) }, onUserGesture = { gesture() }, tokens = tokens) }
        catch (t: Throwable) { NavMapGate.closed(context); null }
    }
    if (map == null) { LaunchedEffect(Unit) { failed("The map couldn't start on this screen.") }; return }
    DisposableEffect(lifecycle, map) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> map.onStart()
                Lifecycle.Event.ON_RESUME -> map.onResume()
                Lifecycle.Event.ON_PAUSE -> map.onPause()
                Lifecycle.Event.ON_STOP -> map.onStop()
                else -> {}
            }
        }
        lifecycle.addObserver(obs)   // replays ON_START / ON_RESUME when already there
        onDispose { lifecycle.removeObserver(obs); map.destroy() }
    }
    AndroidView({ map.view }, modifier)
    LaunchedEffect(ui.routeRev, ui.route) { map.showRoute(ui.route, ui.routeRev) }
    val guiding = ui.phase == NavPhase.GUIDING || ui.phase == NavPhase.ARRIVED
    val g = ui.guidance
    LaunchedEffect(g, follow, guiding) {
        if (guiding && g != null) map.showCar(g.lat, g.lon, g.bearing, g.speedMps, follow)
    }
    // not guiding: the car where the GPS says, and the whole route north-up in the preview
    val here by LiveMap.location.collectAsState()
    LaunchedEffect(here, guiding) {
        val h = here ?: return@LaunchedEffect
        if (!guiding) map.showCar(h.latitude, h.longitude, if (h.hasBearing()) h.bearing.toDouble() else null, 0.0, follow = false)
    }
    LaunchedEffect(ui.phase, ui.routeRev, here == null, recenter) {
        if (!guiding) map.overview(ui.route, here?.latitude, here?.longitude)
    }
}
