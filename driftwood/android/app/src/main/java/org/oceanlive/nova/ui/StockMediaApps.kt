package org.oceanlive.nova.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.media.BluetoothAudio
import org.oceanlive.nova.media.Media

/*
 * The Stock look's Media and Apps pages: the song large, or the apps large, and under them the few things that belong
 * there, so neither card stays half empty. The other looks have MediaScreen.kt and AppsScreen.kt.
 */

/**
 * Media: the cover (or the song's words) with the song and its keys, the music apps, where the music comes from, and Watch.
 * [onMore]: the page with the songs played last and the sleep timer (ui/PlayedPage.kt): a key at the foot, or, where there is no
 * height for one, an option like the others.
 */
@Composable
internal fun StockMediaPage(modifier: Modifier = Modifier, extras: List<StockExtra> = emptyList(), onExtra: (StockExtra) -> Unit = {}, onMore: () -> Unit = {}) = BoxWithConstraints(modifier) {
    val key = maxWidth >= 800.dp && maxHeight >= 900.dp
    Column(Modifier.fillMaxSize()) {
        MediaView(Modifier.weight(1f).fillMaxWidth(), extras, onExtra, if (key) null else onMore)
        if (key) Row(Modifier.fillMaxWidth().padding(start = 60.dp, end = 30.dp, bottom = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            val sleep by org.oceanlive.nova.media.SleepTimer.flow.collectAsState()
            StockLine(if (sleep.choice == org.oceanlive.nova.media.SleepTimer.Choice.OFF) "" else sleepLine(sleep), Modifier.weight(1f))
            // Watch beside "More": the music apps have its place on the page
            extras.firstOrNull { it.tab == Tab.WATCH }?.let { w ->
                val parked = Driving.parked(Hub.state.collectAsState().value.vehicle)
                val toast = LocalToast.current
                StockFootKey(w.title, NovaIcon.TV, Modifier.padding(end = 20.dp).alpha(if (parked) 1f else .45f)) { if (parked) onExtra(w) else toast("Video opens when you are in Park") }
            }
            StockMoreKey(onClick = onMore)
        }
    }
}

@Composable
private fun MediaView(modifier: Modifier, extras: List<StockExtra>, onExtra: (StockExtra) -> Unit, onMore: (() -> Unit)?) {
    val context = LocalContext.current
    val n by Media.now.collectAsState()
    val allowed by Media.allowed.collectAsState()
    val karaoke by Karaoke.flow(context).collectAsState()
    val from by BluetoothAudio.source.collectAsState()
    val bluetooth = from == BluetoothAudio.Source.BLUETOOTH
    val toast = LocalToast.current
    val vehicle = Hub.state.collectAsState().value.vehicle
    val c = Stock.colours
    val watch = extras.firstOrNull { it.tab == Tab.WATCH }
    val options = listOfNotNull<@Composable () -> Unit>(
        { StockOption("Music source", if (bluetooth) "Your phone, over Bluetooth" else "The apps on this screen") {
            StockChoices(listOf("Apps", "Bluetooth"), setOf(if (bluetooth) 1 else 0)) { BluetoothAudio.select(context, if (it == 1) BluetoothAudio.Source.BLUETOOTH else BluetoothAudio.Source.APPS) }
        } },
        { StockOption("Karaoke", "The words of the song, in time with it") {
            StockSwitch(karaoke, { Karaoke.set(context, it) }, Modifier.semantics { contentDescription = "Karaoke" })
        } },
        watch?.takeIf { onMore != null }?.let { w -> {
            val parked = Driving.parked(vehicle)
            StockOption(w.title, w.line) { StockButton(if (parked) "Open" else "In Park only", filled = parked) { if (parked) onExtra(w) else toast("Video opens when you are in Park") } }
        } },
        onMore?.let { open -> { StockOption("More", "Last songs, favorites, sleep timer") { StockButton("Open", onClick = open) } } },
    )
    StockSpread(modifier, options) { wide ->
        val art = if (wide) 440.dp else 150.dp
        Column(Modifier.padding(top = if (wide) 10.dp else 0.dp, bottom = 30.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (wide) 50.dp else 20.dp)) {
                if (karaoke && wide) LyricsPanel(n, Modifier.size(art)) else StockCover(n, art, if (wide) 12.dp else 6.dp)
                // the song at the top of the cover, its keys at the foot of it
                Column(Modifier.weight(1f).heightIn(min = art), verticalArrangement = Arrangement.SpaceBetween) {
                    // the song's line never touches the words over it, where the column has no room to spare
                    Column(Modifier.padding(bottom = 12.dp)) {
                        val titleSize = stockHeading(if (wide) StockType.Page else StockType.Title)
                        Text(StockSong.title(n, allowed), color = c.ink, fontFamily = Display, fontWeight = FontWeight.Bold,
                            fontSize = titleSize, lineHeight = titleSize * 1.22f, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        StockLine(StockSong.line(n, allowed), Modifier.padding(top = 8.dp))
                        n?.app?.takeIf { wide && it.isNotBlank() }?.let { StockLine(it, Modifier.padding(top = 2.dp), NovaColors.Muted) }
                    }
                    if (allowed) {
                        Column { Box(Modifier.fillMaxWidth().height(5.dp)) { StockSongLine(n, 2.5.dp) }; StockSongTimes(n, Modifier.padding(top = 8.dp)) }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                            StockSongKeys(n, if (wide) 100.dp else 64.dp, if (wide) 110.dp else 64.dp)
                        }
                    } else StockButton("Allow") { Media.askForAccess(context) }
                }
            }
            if (bluetooth) BluetoothPanel(Modifier.fillMaxWidth().padding(top = 40.dp))
            MusicAppsRow(Modifier.padding(top = if (wide) 14.dp else 0.dp))
        }
    }
}

/** A square key like "More", with a picture over its word. */
@Composable
private fun StockFootKey(word: String, icon: NovaIcon, modifier: Modifier, onClick: () -> Unit) =
    Column(modifier.press(onClick = onClick).size(100.dp).background(Stock.colours.control, RoundedCornerShape(25.dp)), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.height(54.dp).padding(top = 8.dp), contentAlignment = Alignment.Center) { Icon(icon, Stock.colours.ink, 34.dp) }
        StockWord(word, Stock.colours.ink)
    }

/** Buttons side by side; they slide sideways where there isn't room for all of them. */
@Composable
internal fun StockPills(content: @Composable () -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(15.dp)) { content() }

/** Pure: how [count] apps stand in a place [width] x [height] dp: as large as they all fit in, from 3 to 7 abreast; more of them scroll. */
internal object StockTiles {
    data class Lay(val across: Int, val icon: Float, val row: Float)

    fun of(count: Int, width: Float, height: Float): Lay {
        for (across in 3..7) {
            val icon = (width / across * .62f).coerceAtMost(200f)
            // the icon, its name in up to two lines, and the gap to the next row
            val row = icon + 14f + 52f + 26f
            if (kotlin.math.ceil(count / across.toFloat()) * row <= height || across == 7) return Lay(across, icon, row)
        }
        error("7 is the last")
    }
}

/**
 * Apps: every installed app's picture, as large as they fit, with a search; under them the Store and the two or
 * three settings that are about apps.
 */
@Composable
internal fun StockAppsPage(modifier: Modifier = Modifier, extras: List<StockExtra> = emptyList(), onExtra: (StockExtra) -> Unit = {}) {
    val context = LocalContext.current
    val pm = context.packageManager
    val toast = LocalToast.current
    val openTab = LocalOpenTab.current
    val vehicle = Hub.state.collectAsState().value.vehicle
    val icc = LocalPlatform.current == org.oceanlive.nova.Platform.ICC && !LocalHardware.current
    val tabs = LocalTabs.current
    val storeHidden = DockTabs.isHidden(Tab.STORE, DockTabs.platformTabs(LocalHardware.current, LocalPlatform.current), tabs)
    // read off the main thread; a picture test's list is there already
    val preview = LocalInspectionMode.current
    val loaded: List<AppsList.Entry>? by produceState(AppsList.last) { if (!preview) value = withContext(Dispatchers.IO) { AppsList.load(pm, context.packageName, context) } }
    val apps = loaded.orEmpty()
    var query by rememberSaveable { mutableStateOf("") }
    val arranged by AppsArranged.flow(context).collectAsState()
    // the search looks through all of them, the hidden ones too
    var all by rememberSaveable { mutableStateOf(AppsList.showAllForPreview) }
    val shown = remember(apps, query, arranged, all) { AppsList.shown(query, arranged, all) }
    var held by remember { mutableStateOf<HeldApp?>(null) }
    val places = remember { HoldPlaces() }
    fun settings(group: String) { SettingsFocus.request(group); openTab(Tab.SETTINGS) }
    val under = extras.filter { it == StockMore.ARRANGE }.map<StockExtra, @Composable () -> Unit> { e -> { StockOption(e.title, e.line) {
        StockButton(e.button) { onExtra(e) }
    } } } + stockExtraOptions(extras - StockMore.ARRANGE, onExtra) + listOfNotNull<@Composable () -> Unit>(
        if (!storeHidden) null else { { StockOption("Store", "Hidden in Settings, Pages") { StockButton("Show it") { DockTabs.setShown(context, Tab.STORE, true) } } } },
        { StockOption("Files from your phone", "Sends a file to this screen") { StockButton("Open") { SendToCarActivity.open(context) } } },
        if (!icc) null else { { StockOption("Start with the car", "Opens your apps by itself when you get in") { StockButton("Choose") { settings("Start with the car") } } } },
        if (!icc) null else { { StockOption("Close background apps", "Closes apps you have left") { StockButton("Choose") { settings("Close background apps") } } } },
    )
    BoxWithConstraints(modifier.onGloballyPositioned { places.page = it }) {
        val wide = maxWidth >= 800.dp
        val side = if (wide) 50.dp else 20.dp
        val head = if (wide) 100.dp else 72.dp
        // under the tiles: rows of two options, 206 dp each; a third row waits below the card's edge, the apps don't shrink for it
        val foot = 206.dp * ((under.size + if (wide) 1 else 0) / if (wide) 2 else 1).coerceAtMost(if (wide) 2 else 4)
        val room = (maxHeight - head - foot - 20.dp).coerceAtLeast(300.dp)
        val lay = remember(shown.size, maxWidth, room) { StockTiles.of(shown.size, (maxWidth - side * 2).value, room.value) }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = side)) {
            Row(Modifier.fillMaxWidth().height(head), verticalAlignment = Alignment.CenterVertically) {
                StockHeading("Apps", Modifier.weight(1f).padding(start = 10.dp), page = wide)
                if (apps.isNotEmpty()) StockSegments(AppsList.WHICH, if (all) 1 else 0, Modifier.padding(end = 16.dp), height = 56.dp, minTab = 90.dp) { all = it == 1 }
                StockSearch(query, { query = it.take(40) }, "Search", Modifier.width(if (wide) 380.dp else 200.dp))
            }
            Column(Modifier.fillMaxWidth().heightIn(min = room), verticalArrangement = Arrangement.Center) {
                if (shown.isEmpty()) StockBlank(StockPic.APPS, when { loaded == null -> "Finding your apps"; apps.isEmpty() -> "No apps installed yet"; query.isBlank() -> "All your apps are hidden"; else -> "No app called \"$query\"" },
                    if (apps.isEmpty() && loaded != null) "The Store has apps that run on this screen" else if (apps.isNotEmpty() && query.isBlank()) "Arrange shows them again" else null,
                    button = if (apps.isEmpty() && loaded != null && Tab.STORE in tabs) "Open the Store" else null) { openTab(Tab.STORE) }
                for (row in shown.chunked(lay.across)) Row(Modifier.fillMaxWidth().padding(vertical = 13.dp)) {
                    for (e in row) StockAppTile(e, lay.icon.dp, Driving.mayOpen(e.info.activityInfo.packageName, vehicle), Modifier.weight(1f), faded = e.off, onHold = { at -> if (!e.off) held = places.held(e, at) }) {
                        if (e.off) { AppsList.tellOff(e, openTab, toast); return@StockAppTile }
                        val a = e.info.activityInfo
                        OpenApp.launch(context, a.packageName, e.label, android.content.ComponentName(a.packageName, a.name))?.let(toast)
                    }
                    if (row.size < lay.across) Spacer(Modifier.weight((lay.across - row.size).toFloat()))
                }
            }
            StockGrid(under)
        }
        held?.let { h -> AppMenu(h, icc) { held = null } }
    }
}

/** The Store without a list ([says]: what is going on, and why): the button that helps, and the ways to an app that work without it. */
@Composable
internal fun StockNoStore(says: Pair<String, String?>, button: String?, onClick: () -> Unit) {
    val context = LocalContext.current
    val openTab = LocalOpenTab.current
    val tabs = LocalTabs.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 30.dp)) {
        StockBlank(StockPic.APPS, says.first, says.second, Modifier.padding(top = 30.dp, bottom = 50.dp), button, onClick)
        StockGrid(listOfNotNull<@Composable () -> Unit>(
            { StockOption("Files from your phone", "Sends an app to this screen") { StockButton("Open") { SendToCarActivity.open(context) } } },
            if (Tab.WATCH !in tabs) null else { { StockOption("Watch", "Video apps, for when you are parked") { StockButton("Open") { openTab(Tab.WATCH) } } } },
            { StockOption("CoastPlay", "CarPlay and Android Auto") { StockButton("Open Settings") { SettingsFocus.request("Updates"); openTab(Tab.SETTINGS) } } },
            { StockOption("Wi-Fi", "Apps are loaded over your phone's hotspot, or at home") { StockButton("Choose network") { SettingsFocus.request("Wi-Fi"); openTab(Tab.SETTINGS) } } },
        ))
    }
}

/** An all white icon can't be seen on the day's light page, nor an all black one at night: such a one is drawn the other way round. */
@Composable
private fun turned(icon: ImageBitmap, day: Boolean): Boolean {
    val tone = remember(icon) { org.oceanlive.nova.icc.SwapIcon.tone(IntArray(icon.width * icon.height).also { icon.readPixels(it) }) }
    return tone == if (day) 1 else -1
}
private val TURNED = ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)))

/** One app: its picture with nothing behind it (on a square key where a [ground] is given, as Media's), its name under it; dim while it may not open on the move. */
@Composable
internal fun StockAppTile(e: AppsList.Entry, size: Dp, may: Boolean, modifier: Modifier, holds: String = "Close, show first or hide", ground: Color = Color.Transparent, faded: Boolean = false, onHold: (LayoutCoordinates?) -> Unit, onOpen: () -> Unit) {
    val c = Stock.colours
    val at = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val icon = AppsList.icon(LocalContext.current.packageManager, e.info)
    Column(modifier.onGloballyPositioned { at[0] = it }.pressHold(may, holds, { onHold(at[0]) }, onOpen).alpha(if (may && !faded) 1f else .38f), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(size).background(ground, RoundedCornerShape(size / 4)), contentAlignment = Alignment.Center) {
            if (icon != null) Image(icon, contentDescription = null, modifier = Modifier.size(size * if (ground == Color.Transparent) .84f else .62f), colorFilter = if (turned(icon, c.day)) TURNED else null)
            else Text(e.label.take(1).uppercase(), color = c.ink, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = StockType.Page)
        }
        Text(e.label, Modifier.padding(top = 14.dp).height(52.dp).widthIn(max = size + 40.dp), color = c.ink, fontFamily = Body, fontSize = StockType.Small, lineHeight = StockType.Body,
            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

/** The owner's shortcuts (Settings, Shortcuts) as an option of Home's "More": the same actions as on the dock's strip in the other looks. */
@Composable
internal fun StockShortcuts() {
    val context = LocalContext.current
    val toast = LocalToast.current
    val openTab = LocalOpenTab.current
    val vehicle = Hub.state.collectAsState().value.vehicle
    val list = rememberShortcuts()
    val look = QuickControls.lookOf(org.oceanlive.nova.nav.map.MapTheme.mode.collectAsState().value)
    var states by remember { mutableStateOf(StripStates()) }
    if (!LocalInspectionMode.current) WhileShown { while (true) { states = withContext(Dispatchers.IO) { readStates(context) }; delay(2000) } }
    fun go(tab: Tab, focus: String?) { if (focus != null) SettingsFocus.request(focus); openTab(tab) }
    val host = StripHost(context, toast, go = { t, f -> go(t, f) }, teachAuto = { toast("Teach Driftwood AUTO first, in Settings"); go(Tab.SETTINGS, "Driftwood while driving") })
    StockOption("Shortcuts", if (list.isEmpty()) "Up to four of your own" else "One tap each, as you chose them") {
        StockPills {
            for (s in list) StockButton(if (s.id == ShortcutId.APP) shortcutAppName(s.pkg) else s.id.short) {
                states = StripActions.run(host, s, Driving.parked(vehicle), vehicle, look, states)
            }
            StockButton(if (list.isEmpty()) "Choose" else "Change", filled = list.isEmpty()) { go(Tab.SETTINGS, "Dock shortcuts") }
        }
    }
}
