package org.oceanlive.nova.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import androidx.compose.ui.text.style.TextOverflow
import org.oceanlive.nova.CarSource
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Source
import org.oceanlive.nova.obd.Obd
import org.oceanlive.nova.obd.ObdState
import org.oceanlive.nova.obd.ObdStatus
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.nav.NavPhase
import org.oceanlive.nova.nav.NavPlace
import org.oceanlive.nova.nav.NavPlaces
import org.oceanlive.nova.nav.NavSession
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

/**
 * Home (design canvas RHome.dc.html): the beach card with the greeting and a next trip (Go now / Somewhere else), the
 * battery ring with the range and the 12 V, what's playing with its wave, and four big tiles (climate, charge,
 * CoastPlay, Home). Everything else lives in its space: the car drawing in Car, the map in Drive.
 */
@Composable
fun HomeScreen(projected: Boolean = false, openPanel: (() -> Unit)? = null) {
    // the start-up mark "Home drawn" (perf/Perf.kt): after the first frame with Home on it, once per process
    if (!androidx.compose.ui.platform.LocalInspectionMode.current) LaunchedEffect(Unit) {
        androidx.compose.runtime.withFrameNanos { }
        org.oceanlive.nova.perf.Perf.homeDrawn()
    }
    if (Stock.on) { StockHome(); return }        // the Stock look's own Home (ui/StockHome.kt)
    val context = androidx.compose.ui.platform.LocalContext.current
    val tabs = LocalTabs.current
    // favourites and recents (Navigate's places) for the next-trip suggestion and the Home tile, read off the main thread
    // (again when another driver's profile was put in place, profile/Profiles.kt: the places are the driver's)
    val profileApplied = org.oceanlive.nova.profile.Profiles.state.collectAsState().value.applied
    val sample = if (androidx.compose.ui.platform.LocalInspectionMode.current) homePlacesForPreview else null
    val places by androidx.compose.runtime.produceState(sample ?: (emptyList<NavPlace>() to emptyList<NavPlace>()), tabs, profileApplied) {
        if (sample != null) return@produceState
        value = if (Tab.NAVIGATE !in tabs) emptyList<NavPlace>() to emptyList() else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { NavPlaces.favourites(context) to NavPlaces.recents(context) }.getOrDefault(emptyList<NavPlace>() to emptyList())
        }
    }
    // the Road view's card (beta; Settings, Home cards; off by default), only where the Road tab is offered
    val roadCardOn by RoadCardPref.flow(context).collectAsState()
    val roadCard = roadCardOn && Tab.ROAD in tabs
    // one line with what matters now (ui/HomeNow.kt); what charging does stands on the battery's card already
    val line = rememberHomeNow()?.takeIf { it.about != HomeNow.About.CHARGING && it.about != HomeNow.About.CHARGE_ERROR }
    val notes: @Composable () -> Unit = { HomeNowLine(line); if (line?.about?.hides12 != true) Battery12VCompact() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val landscape = !projected && maxWidth > maxHeight
        // the tiles' row: as tall as the design's on the car (about a quarter of the page), a slim row on short screens
        val tileH = (maxHeight * if (landscape) .27f else .14f).coerceIn(88.dp, 190.dp)
        val gap = if (maxHeight < 480.dp) 12.dp else 18.dp
        val roadH = HomeSizes.roadCard(maxHeight.value, tileH.value, gap.value, landscape).dp
        val body = if (projected) Modifier.fillMaxSize().verticalScroll(rememberScrollState()) else Modifier.fillMaxSize()
        Column(body, verticalArrangement = Arrangement.spacedBy(gap)) {
            if (landscape) Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                // with the Road view card the beach gives up some of its width too, so the card is wider as well as taller
                Column(Modifier.weight(if (roadCard) 1f else 1.25f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    HeroCard(places, Modifier.weight(1f).fillMaxWidth())
                    // that line or the 12 V guard's (only when they have something to say) and the copilot's last answer
                    notes()
                    CopilotCard()
                }
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                    BatteryCard(Modifier.weight(1f).fillMaxWidth())
                    NowPlayingCard(Modifier.fillMaxWidth())
                    if (roadCard) RoadCard(Modifier.fillMaxWidth().height(roadH))
                }
            } else {
                val top = Modifier.weight(1f).fillMaxWidth()
                if (!projected && openPanel == null) HeroCard(places, top)
                else if (!projected && openPanel != null) Box(top) {
                    HeroCard(places, Modifier.fillMaxSize())
                    Row(Modifier.align(Alignment.BottomEnd).padding(24.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (Tab.ROAD in tabs) BigButton(if (roadCard) "Hide Road view" else "Show Road view", false) {
                            RoadCardPref.set(context, !roadCard)
                        }
                        BigButton("Open CoastPlay here", true, onClick = openPanel)
                    }
                }
                notes()
                CopilotCard()
                if (roadCard) RoadCard(Modifier.fillMaxWidth().height(roadH))
                BatteryCard(Modifier.fillMaxWidth().height(210.dp))
                NowPlayingCard(Modifier.fillMaxWidth())
            }
            QuickTiles(places, roomy = this@BoxWithConstraints.maxWidth >= 900.dp, Modifier.fillMaxWidth().height(tileH), openPanel)
        }
    }
}

/** The picture tests' favourites and recent places. */
internal var homePlacesForPreview: Pair<List<NavPlace>, List<NavPlace>>? = null

/** How Home shares its height, in dp. Pure, for the tests. */
object HomeSizes {
    /** The Road card's least height: all it gets on a small screen, where the beach has little to give. */
    const val ROAD_MIN = 200f
    const val ROAD_MAX = 560f
    /** Home upright: the battery card's height; and what a now-playing card takes, about. */
    const val BATTERY = 210f
    const val PLAYING = 120f

    /**
     * The Road card's height on a page [page] high with tiles of [tiles] and gaps of [gap]. The car's screen is so tall
     * (about 2000 dp upright) that a fixed card was a thin strip under a very big beach: upright it takes a good third
     * of what the two share, and turned ([landscape]) half of what it shares with the battery card.
     */
    fun roadCard(page: Float, tiles: Float, gap: Float, landscape: Boolean): Float {
        val shared = if (landscape) (page - tiles - PLAYING - 3 * gap) * .5f else (page - tiles - BATTERY - PLAYING - 4 * gap) * .36f
        return shared.coerceIn(ROAD_MIN, ROAD_MAX)
    }
}

/** Pure bits of Home, for the tests. */
object HomeText {
    /** What the range means for today, in plain words. */
    fun rangeSentence(rangeKm: Double?, charging: Boolean): String = when {
        charging -> "Charging now."
        rangeKm == null -> "Range shows when the car reports it."
        rangeKm >= 150 -> "Enough for today and back."
        rangeKm >= 60 -> "Enough for local trips."
        else -> "Time to charge soon."
    }

    /** The trip to suggest: the latest recent place, else the first favourite that isn't Home, else none. */
    fun suggestion(favourites: List<NavPlace>, recents: List<NavPlace>): NavPlace? =
        recents.firstOrNull { !isHome(it) } ?: favourites.firstOrNull { !isHome(it) }

    /** The favourite called Home (any case), for the Home tile. */
    fun home(favourites: List<NavPlace>): NavPlace? = favourites.firstOrNull(::isHome)

    /** The favourite called Work: a tile of its own where there is room for five. */
    fun work(favourites: List<NavPlace>): NavPlace? = NavPlaces.named(favourites, NavPlaces.WORK, null)?.place

    /** What a tap on the Home tile says while no Home is saved: in Park the Navigate page has the button. */
    fun saveHome(parked: Boolean): String = if (parked) "Are you at home? Tap Save this place as Home" else "Stop at home once, then save it on the Navigate page"

    private fun isHome(p: NavPlace) = p.name.trim().equals("home", ignoreCase = true)

    /** Straight-line distance in metres (the suggestion's "12 mi away" before any route is asked for). */
    fun metres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1); val dLon = Math.toRadians(lon2 - lon1)
        val a = kotlin.math.sin(dLat / 2).let { it * it } +
            kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) * kotlin.math.sin(dLon / 2).let { it * it }
        return 2 * r * kotlin.math.asin(kotlin.math.sqrt(a.coerceIn(0.0, 1.0)))
    }

    /** "Tuesday · 10:42" and the outside temperature when the car gives it. */
    fun dayLine(now: Date, outsideC: Double?, fahrenheit: Boolean): String {
        val day = java.text.SimpleDateFormat("EEEE", java.util.Locale.getDefault()).format(now)
        val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(now)
        val temp = outsideC?.let { if (fahrenheit) Lang.t("${(it * 9 / 5 + 32).roundToInt()}°F outside") else Lang.t("${it.roundToInt()}°C outside") }
        return listOfNotNull(day, time, temp).joinToString(" · ")
    }
}

@Composable
private fun distanceAway(p: NavPlace): String? {
    val here by org.oceanlive.nova.nav.LiveMap.location.collectAsState()
    val h = here ?: return null
    return org.oceanlive.nova.nav.guide.NavFormat.distance(HomeText.metres(h.latitude, h.longitude, p.lat, p.lon), NavSession.imperial()) + " " + Lang.t("away")
}

/** The beach card (the scene on Driftwood, the look's card elsewhere) with the greeting panel and the next trip. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun HeroCard(places: Pair<List<NavPlace>, List<NavPlace>>, modifier: Modifier) {
    val fixed = LocalNow.current
    var now by remember { mutableStateOf(fixed ?: Date()) }
    // The clock always runs, Motion effects or not; it only changes once a minute, so wake at the minute.
    if (fixed == null) LaunchedEffect(Unit) { while (true) { now = Date(); delay(60_000 - System.currentTimeMillis() % 60_000) } }
    val context = androidx.compose.ui.platform.LocalContext.current
    val openTab = LocalOpenTab.current
    val tabs = LocalTabs.current
    val signals = rememberCarSignals()      // with the car's live battery %, range and outside temperature (LiveCar.kt)
    val nav by NavSession.ui.collectAsState()
    val look = LocalNovaLook.current
    val night = !look.palette.light
    val shape = rounded(32.dp)
    BoxWithConstraints(modifier.clip(shape)
        .then(if (look.scenery) Modifier.beachScene(night) else Modifier.glass(shape))) {
        val small = maxWidth < 460.dp || maxHeight < 300.dp
        val hour = java.util.Calendar.getInstance().apply { time = now }.get(java.util.Calendar.HOUR_OF_DAY)
        val canNav = Tab.NAVIGATE in tabs
        val guiding = nav.phase == NavPhase.GUIDING
        val trip = HomeText.suggestion(places.first, places.second)
        Column(
            Modifier.padding(if (small) 14.dp else 26.dp).widthIn(max = 560.dp)
                .background(NovaColors.GlassDark, rounded(26.dp)).padding(horizontal = if (small) 18.dp else 28.dp, vertical = if (small) 14.dp else 24.dp),
            verticalArrangement = Arrangement.spacedBy(if (small) 6.dp else 10.dp),
        ) {
            Text(HomeText.dayLine(now, signals[CarKeys.OUTSIDE_C], cabinFahrenheit()), fontFamily = Body, fontWeight = FontWeight.Bold,
                fontSize = NovaType.Body, color = NovaColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(greeting(hour), fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = if (small) 32.sp else 46.sp,
                lineHeight = if (small) 34.sp else 48.sp, color = NovaColors.Ink, maxLines = 1, modifier = Modifier.semantics { heading() })
            val dest = nav.destination?.name?.ifBlank { null }
            Text(
                when {
                    guiding && dest != null -> "On the way to $dest."
                    trip != null -> "Head to ${trip.name}?" + (distanceAway(trip)?.let { " $it." } ?: "")
                    canNav -> "Where to today? Search, or just ask Driftwood."
                    else -> "Have a lovely drive."
                },
                fontFamily = Body, fontSize = if (small) NovaType.Body else 20.sp, lineHeight = if (small) 24.sp else 28.sp, color = NovaColors.Ink,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (canNav) androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = if (small) 2.dp else 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // as the tiles below: the way there starts by itself, with Cancel
                val goTo = rememberGoTo(byItself = true)
                val go: () -> Unit = { if (!guiding && trip != null) goTo(org.oceanlive.nova.nav.GoKind.GO, trip.name, trip.lat, trip.lon) else openTab(Tab.NAVIGATE) }
                BigButton(if (guiding) "Open the map" else if (trip != null) "Go now" else "Plan a trip", filled = true, onClick = go)
                if (!guiding && trip != null) BigButton("Somewhere else", filled = false) { openTab(Tab.NAVIGATE) }
            }
        }
    }
}

/** A 64 dp pill: filled in the brand's button colour, or outlined. */
@Composable
fun BigButton(text: String, filled: Boolean, modifier: Modifier = Modifier, height: androidx.compose.ui.unit.Dp = 64.dp, onClick: () -> Unit) {
    val p = LocalNovaLook.current.palette
    Box(modifier.press(onClick = onClick).height(height)
        .then(if (filled) Modifier.background(p.primary, PillShape) else Modifier.background(NovaColors.Glass, PillShape).edge(2.dp, p.primary, PillShape))
        .padding(horizontal = 28.dp), contentAlignment = Alignment.Center) {
        Text(text, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 20.sp, color = if (filled) p.onPrimary else
            (if (LocalNovaLook.current.scenery && p.light) p.primary else NovaColors.Ink), maxLines = 1)
    }
}

/** The battery: a flat ring with the charge, the range in big type, what it's good for, the car's state and the 12 V. */
@Composable
private fun BatteryCard(modifier: Modifier) {
    val s by Hub.state.collectAsState()
    val signals = rememberCarSignals()      // with the car's live battery %, range and outside temperature (LiveCar.kt)
    val source by CarSource.current.collectAsState()
    val obd by Obd.state.collectAsState()
    val v12 by org.oceanlive.nova.car.Battery12VGuard.state.collectAsState()
    val openTab = LocalOpenTab.current
    val tabs = LocalTabs.current
    val soc = signals[CarKeys.SOC]
    val now = rememberChargeNow(signals, rememberLiveCar())
    val charging = signals[CarKeys.CHARGING] == 1.0 || now.charging == true
    val rangeKm = signals[CarKeys.RANGE_KM]
    val metric = org.oceanlive.nova.cluster.ClusterConfig.settings.collectAsState().value.units == org.oceanlive.nova.cluster.Units.KM
    val (dot, ready) = readiness(s, source, obd, signals)
    BoxWithConstraints(modifier.glass(rounded(32.dp)).press(enabled = Tab.BATTERY in tabs) { openTab(Tab.BATTERY) }
        .padding(horizontal = 26.dp, vertical = 18.dp)) {
        val ring = minOf(maxHeight, maxWidth * .42f, 170.dp).coerceAtLeast(84.dp)
        // a narrow text column: the lines may take two lines each instead of being cut
        val tight = maxWidth - ring - 22.dp < 280.dp
        // a short card (800 x 480: about 75 dp inside): the range and the car's state only; the 12 V is in the header chip
        val short = maxHeight < 110.dp
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            FlatRing(soc, charging, Modifier.size(ring))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
                Text(rangeKm?.let { (if (signals[CarKeys.RANGE_ESTIMATED] == 1.0) "≈ " else "") + if (metric) "${it.roundToInt()} km" else "${(it * 0.621371).roundToInt()} mi" } ?: "–",
                    fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = if (ring < 120.dp) 26.sp else 40.sp, color = NovaColors.Ink, maxLines = 1, softWrap = false)
                if (!short) Text(now.takeIf { it.matters }?.headline ?: HomeText.rangeSentence(rangeKm, charging), fontFamily = Body, fontSize = NovaType.Body, color = NovaColors.Muted,
                    maxLines = if (tight) 2 else 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Dot(dot)
                    // short: the state without its source ("Parked", not "Parked · from the OBD adapter"); Car › Status has it
                    Text(if (short) now.brief ?: ready.substringBefore(" · ") else ready, fontFamily = Body, fontSize = NovaType.Body, color = NovaColors.Muted,
                        maxLines = if (tight && !short) 2 else 1, overflow = TextOverflow.Ellipsis)
                }
                if (!short) Text(v12Headline(v12, s.status?.v12mV), fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted, maxLines = if (tight) 2 else 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** The design's flat battery ring: a pale track and the charge in Lagoon (Good while charging), the percent inside. */
@Composable
fun FlatRing(soc: Double?, charging: Boolean, modifier: Modifier) {
    val look = LocalNovaLook.current
    val track = if (look.scenery && look.palette.light) Color(0xFFE8EFE9) else NovaColors.haze(0x1F)
    val fill = if (charging) NovaColors.Good else if (look.scenery) (if (look.palette.light) LAGOON else SEA_FOAM) else NovaColors.Cyan
    BoxWithConstraints(modifier.semantics { contentDescription = if (soc == null) "Battery level not known yet" else "Battery ${soc.roundToInt()} percent" },
        contentAlignment = Alignment.Center) {
        val big = maxWidth >= 140.dp
        Canvas(Modifier.fillMaxSize()) {
            val w = size.minDimension * .1f
            val inset = w / 2
            val box = Size(size.width - inset * 2, size.height - inset * 2)
            drawArc(track, 0f, 360f, false, Offset(inset, inset), box, style = Stroke(w))
            val f = ((soc ?: 0.0) / 100).toFloat().coerceIn(0f, 1f)
            if (f > 0f) drawArc(fill, -90f, 360f * f, false, Offset(inset, inset), box, style = Stroke(w, cap = StrokeCap.Round))
        }
        Text(soc?.let { "${it.roundToInt()}%" } ?: "–", fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = if (big) 36.sp else 24.sp,
            color = NovaColors.Ink, maxLines = 1)
    }
}

/** What's playing: the art, the song, the brand's wave for the progress, and play / pause. A tap opens Media. */
@Composable
private fun NowPlayingCard(modifier: Modifier) {
    val n by Media.now.collectAsState()
    val allowed by Media.allowed.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val openTab = LocalOpenTab.current
    val mediaShown = Tab.MEDIA in LocalTabs.current
    val look = LocalNovaLook.current
    // Driftwood: a Deep sea card by day (Shell text), the night card at night; the other looks their own card
    val deep = look.scenery && look.palette.light
    val ink = if (deep) SHELL else NovaColors.Ink
    val muted = if (deep) Color(0xFFD6ECEE) else NovaColors.Muted
    val shape = rounded(32.dp)
    BoxWithConstraints(modifier.then(if (deep) Modifier.background(DEEP_SEA, shape) else Modifier.glass(shape))
        .press(enabled = mediaShown) { openTab(Tab.MEDIA) }) {
    // narrow cards (small screens): no artwork, so the song keeps its room
    val art = maxWidth >= 380.dp
    Row(Modifier.fillMaxWidth().padding(horizontal = if (art) 22.dp else 16.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (art) 18.dp else 12.dp)) {
        if (art) Artwork(n, 84.dp, 22.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // without the artwork (a narrow card) the title may take two lines rather than lose its end
            androidx.compose.material3.Text(n?.title?.ifEmpty { null } ?: Lang.t(if (allowed) "Nothing playing" else "Music"), fontFamily = Body, fontWeight = FontWeight.Bold,
                fontSize = if (art) 22.sp else 20.sp, lineHeight = if (art) 28.sp else 24.sp, color = ink, maxLines = if (art) 1 else 2, overflow = TextOverflow.Ellipsis)
            androidx.compose.material3.Text(
                when {
                    n != null -> listOf(n?.artist.orEmpty(), n?.app.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
                    allowed -> Lang.t("Start Spotify or any music app")
                    else -> Lang.t("Allow notification access to see what's playing")
                },
                fontFamily = Body, fontSize = NovaType.Body, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (n != null) {
                val f = songFraction(n)
                WaveProgress(f, if (look.scenery) SEA_FOAM else NovaColors.Cyan, if (deep) Color(0xFF2C6F88) else NovaColors.haze(0x26),
                    Modifier.fillMaxWidth().height(16.dp).padding(top = 2.dp), stroke = 4.dp, label = "Song progress ${(f * 100).roundToInt()} percent")
            }
        }
        if (allowed) {
            val playing = n?.playing == true
            Box(Modifier.size(if (art) 72.dp else 60.dp).press { Media.playPause() }.background(if (deep) SHELL else NovaColors.Ink, CircleShape)
                .semantics { contentDescription = if (playing) "Pause" else "Play" }, contentAlignment = Alignment.Center) {
                Icon(if (playing) NovaIcon.PAUSE else NovaIcon.PLAY, if (deep) DEEP_SEA else NovaColors.Deep, 30.dp)
            }
        } else BigButton("Allow", filled = true, height = 56.dp) { Media.askForAccess(context) }
    }
    }
}

/** Pure: how often the line of a song of [durationMs] is redrawn: about a pixel at a time, never more than four times a second. */
internal fun songStepMs(durationMs: Long): Long = (durationMs / 800).coerceIn(250, 1000)

/** How far through the song [n] is, 0..1 (moves on by itself while it plays, see [songStepMs]). */
@Composable
fun songFraction(n: org.oceanlive.nova.media.NowPlaying?): Float {
    var now by remember { mutableStateOf(android.os.SystemClock.elapsedRealtime()) }
    if (n?.playing == true) LaunchedEffect(n) { while (true) { now = android.os.SystemClock.elapsedRealtime(); delay(songStepMs(n.durationMs)) } }
    return if (n != null && n.durationMs > 0) (n.positionNow(now).toFloat() / n.durationMs).coerceIn(0f, 1f) else 0f
}

/** One of Home's four big tiles. [short]: the subtitle for a narrow tile (800 x 480, portrait), whole rather than cut. */
private data class QuickTile(val title: String, val sub: String, val icon: NovaIcon, val well: Color, val short: String = sub, val onClick: () -> Unit)

/** The CoastPlay app Home's tile last found (null: none, or not asked yet). */
@Volatile private var coastPlay: String? = null

/**
 * The four big tiles: climate, charge, CoastPlay (or Apps), Home (or Media), each to a tab the owner's dock shows; and a
 * fifth for Work once it is saved, where there is room ([roomy]). Home and Work start the way there with that one tap.
 */
@Composable
private fun QuickTiles(places: Pair<List<NavPlace>, List<NavPlace>>, roomy: Boolean, modifier: Modifier, openPanel: (() -> Unit)?) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val openTab = LocalOpenTab.current
    val tabs = LocalTabs.current
    val cabin by CabinTemp.flow(context).collectAsState()
    val f = cabinFahrenheit()
    // which CoastPlay is installed, asked off the main thread (the last answer meanwhile)
    val coast by androidx.compose.runtime.produceState(coastPlay) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            org.oceanlive.nova.icc.CoastPlaySwap.PACKAGES.firstOrNull { p -> runCatching { context.packageManager.getLaunchIntentForPackage(p) }.getOrNull() != null }
        }
        coastPlay = value
    }
    val home = HomeText.home(places.first)
    val homeAway = home?.let { distanceAway(it) }
    val work = if (roomy) HomeText.work(places.first) else null
    val workAway = work?.let { distanceAway(it) }
    val goTo = rememberGoTo(byItself = true)
    val toast = LocalToast.current
    val climateTab = DockTabs.firstShown(tabs, Tab.CLIMATE, Tab.CAR)
    val batteryTab = DockTabs.firstShown(tabs, Tab.BATTERY, Tab.CAR)
    val coastPkg = coast
    // a tile whose tabs are all hidden (Settings, Dock tabs) is left out: a tap on it would do nothing
    val tiles = listOfNotNull(
        // the saved cabin temperature only once Driftwood can send it (Driftwood Harbor); until then it isn't the car's
        climateTab?.let { t ->
            if (CabinTemp.canSend) QuickTile("Climate", "Cabin set to ${CabinTemp.text(cabin, f)}", NovaIcon.CLIMATE, SHELL, short = CabinTemp.text(cabin, f)) { openTab(t) }
            else QuickTile("Climate", "A/C and defrost", NovaIcon.CLIMATE, SHELL, short = "A/C, defrost") { openTab(t) }
        },
        if (Tab.CHARGE in tabs) QuickTile("Charge", "Chargers near you", NovaIcon.PLUG, SEA_FOAM, short = "Nearby") { openTab(Tab.CHARGE) }
        else batteryTab?.let { t -> QuickTile("Battery", "Range, trips and 12 V", NovaIcon.BOLT, SEA_FOAM, short = "Range, 12 V") { openTab(t) } },
        if (coastPkg != null) QuickTile("CoastPlay", "CarPlay and Android Auto", NovaIcon.SCREEN, LAGOON, short = "CarPlay") {
            if (openPanel != null) openPanel() else org.oceanlive.nova.icc.CoastPlaySwap.openFromNova(context, coastPkg)
        } else if (Tab.APPS in tabs) QuickTile("Apps", "Everything installed", NovaIcon.APPS, LAGOON, short = "All apps") { openTab(Tab.APPS) } else null,
        if (Tab.NAVIGATE in tabs) QuickTile("Home", if (home == null) "Not saved yet" else homeAway ?: "Take me home", NovaIcon.HOME, SAND,
            short = if (home == null) "Not saved" else homeAway ?: "Go home") {
            // signed out, the Navigate page says so; the button that saves it is there in Park only
            if (home != null) goTo(org.oceanlive.nova.nav.GoKind.GO, home.name, home.lat, home.lon)
            else { toast(HomeText.saveHome(org.oceanlive.nova.car.Driving.parked(org.oceanlive.nova.Hub.state.value.vehicle))); openTab(Tab.NAVIGATE) }
        } else if (Tab.MEDIA in tabs) QuickTile("Media", "Music and video", NovaIcon.MUSIC, SAND, short = "Music") { openTab(Tab.MEDIA) } else null,
        if (work == null || Tab.NAVIGATE !in tabs) null else QuickTile("Work", workAway ?: "Take me to work", NovaIcon.NAVIGATE, SHELL, short = workAway ?: "Go to work") {
            goTo(org.oceanlive.nova.nav.GoKind.GO, work.name, work.lat, work.lon)
        },
    )
    if (tiles.isEmpty()) return
    val look = LocalNovaLook.current
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = androidx.compose.ui.platform.LocalDensity.current
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        tiles.forEachIndexed { i, t ->
            // the first tile in Sunshine on Driftwood (the design's highlight), the others on the look's cards
            val sunny = i == 0 && look.scenery
            val shape = rounded(28.dp)
            BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()
                .then(if (sunny) Modifier.background(SUNSHINE, shape) else Modifier.glass(shape))
                .press(onClick = t.onClick).semantics(mergeDescendants = true) { }
                .padding(horizontal = 20.dp, vertical = 16.dp)) {
                val ink = if (sunny) INK else NovaColors.Ink
                val sub = if (sunny) INK else NovaColors.Muted
                val wellColour = if (look.scenery) t.well else NovaColors.Tiles[i % NovaColors.Tiles.size].second.copy(alpha = .3f)
                val tall = maxHeight >= 140.dp
                val roomy = maxWidth >= 200.dp
                // the full subtitle when it fits the tile's width (beside the well in a short roomy tile), else the short one
                val room = with(density) { (if (tall || !roomy) maxWidth else maxWidth - 62.dp).roundToPx() }
                val subText = if (measurer.measure(t.sub, TextStyle(fontFamily = Body, fontSize = NovaType.Secondary)).size.width <= room) t.sub else t.short
                val well: @Composable () -> Unit = {
                    Box(Modifier.size(if (tall) 54.dp else 48.dp).background(wellColour, rounded(18.dp)), contentAlignment = Alignment.Center) {
                        Icon(t.icon, if (look.scenery) INK else NovaColors.Ink, 28.dp)
                    }
                }
                val words: @Composable () -> Unit = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(t.title, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 22.sp, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(subText, fontFamily = Body, fontSize = NovaType.Secondary, color = sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (tall) Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) { well(); words() }
                else Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (roomy) well()
                    words()
                }
            }
        }
    }
}

private fun readiness(s: NovaState, source: Source, obd: ObdState, signals: Map<String, Double>): Pair<Color, String> {
    val v = s.vehicle
    // The adapter's words: with the OBD source, and in the "Both" mode while only the adapter is reading the car.
    val adapterOnly = source == Source.OBD || (source == Source.HEAD_UNIT_OBD && v == null && obd.status == ObdStatus.Live)
    if (adapterOnly) return when {
        obd.status == ObdStatus.Live -> NovaColors.Good to when (signals[CarKeys.DRIVE_STATE]) {
            1.0 -> "Driving"; 2.0 -> "Charging"; else -> "Parked"
        } + " · from the OBD adapter"
        obd.resting -> NovaColors.Muted to "Car asleep · reconnects when the car wakes"
        obd.adapterAddress == null -> NovaColors.Warn to "Choose your OBD adapter in Settings"
        obd.status == ObdStatus.Error -> NovaColors.Warn to "Can't reach the OBD adapter"
        else -> NovaColors.Warn to "Looking for the OBD adapter"
    }
    return when {
        !s.linkUp -> NovaColors.Warn to "Not connected to the car yet"
        v == null -> NovaColors.Warn to "Waiting for the car"
        v.ignition -> NovaColors.Good to (if (v.gear == Gear.P) "Ready · parked" else "Ready")
        else -> NovaColors.Muted to "Car is off"
    }
}

/** P R N D, the car's gear lit up. Reverse lights amber. Unknown gear: nothing lit. */
@Composable
fun GearSelector(gear: Gear?) {
    Row(Modifier.glass(PillShape).padding(5.dp).semantics { contentDescription = "Gear ${gear?.letter ?: "unknown"}" },
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (g in listOf(Gear.P, Gear.R, Gear.N, Gear.D)) {
            val on = g == gear
            val t by animateFloatAsState(if (on) 1f else 0f, spring(dampingRatio = .6f), label = "gear")
            val lit = if (g == Gear.R) NovaColors.Warn else NovaColors.Ink
            val look = LocalNovaLook.current
            val pill = PillShape
            Box(
                Modifier.size(40.dp)
                    .drawBehind {
                        if (t > 0f) {
                            // the glow in the control's own corners on the square fun looks (Arcade's steps), round otherwise
                            if (look.squareControls) halo(pill, lit.copy(alpha = .28f * t), size.width * .1f)
                            else drawCircle(lit.copy(alpha = .28f * t), radius = size.width * .6f)
                        }
                    }
                    .background(lit.copy(alpha = t), pill),
                contentAlignment = Alignment.Center,
            ) {
                Text(g.letter, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Secondary,
                    color = lerp(NovaColors.Dim, NovaColors.Deep, t))
            }
        }
    }
}

private val RingEase = CubicBezierEasing(.2f, .8f, .2f, 1f)

/** The battery, as a glowing ring that sweeps up to the charge level. A dash until the car reports it. */
@Composable
fun BatteryRing(soc: Double?, rangeKm: Double?, charging: Boolean, modifier: Modifier = Modifier, estimate: Boolean = false) {
    val motion = LocalMotion.current
    // the units setting (Route settings), as the cluster and trips screens use it
    val metric = org.oceanlive.nova.cluster.ClusterConfig.settings.collectAsState().value.units == org.oceanlive.nova.cluster.Units.KM
    val target = ((soc ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)
    val p = remember { Animatable(if (motion) 0f else target) }
    LaunchedEffect(target) { if (motion) p.animateTo(target, tween(2200, delayMillis = 400, easing = RingEase)) else p.snapTo(target) }
    Box(modifier.semantics { contentDescription = if (soc == null) "Battery level not known yet" else "Battery ${soc.roundToInt()} percent" },
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = 12.dp.toPx()
            val inset = w / 2 + 6.dp.toPx()
            val box = Size(size.width - inset * 2, size.height - inset * 2)
            val tl = Offset(inset, inset)
            drawArc(NovaColors.haze(0x14), 0f, 360f, false, tl, box, style = Stroke(w))
            if (p.value > 0f) {
                val sweep = 360f * p.value
                val color = if (charging) NovaColors.Good else NovaColors.Cyan
                drawArc(color.copy(alpha = .18f), -90f, sweep, false, tl, box, style = Stroke(w * 2.2f, cap = StrokeCap.Round))
                drawArc(Brush.sweepGradient(listOf(color, Color.White, color)), -90f, sweep, false, tl, box, style = Stroke(w, cap = StrokeCap.Round))
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(soc?.let { "${(it * p.value / target.coerceAtLeast(.0001f)).roundToInt().coerceAtMost(it.roundToInt())}" } ?: "–",
                    fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 50.sp, letterSpacing = (-1.5).sp, color = NovaColors.Ink)
                Text("%", fontFamily = Display, fontSize = 22.sp, color = NovaColors.Muted, modifier = Modifier.padding(bottom = 9.dp, start = 2.dp))
            }
            Text(
                when {
                    soc == null -> "battery"
                    rangeKm != null -> (if (estimate) "≈ " else "") + (if (metric) "${rangeKm.roundToInt()} km" else "${(rangeKm * 0.621371).roundToInt()} mi") +
                        if (charging) " · charging" else ""
                    charging -> "charging"
                    else -> "battery"
                },
                fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted,
            )
        }
    }
}

