package org.oceanlive.nova.ui

import androidx.compose.ui.graphics.drawscope.translate
import android.content.Intent
import android.content.pm.ResolveInfo
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.imageResource
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving

private val Ease = CubicBezierEasing(.2f, .8f, .2f, 1f)

/**
 * Apps (design canvas RApps.dc.html): every installed app on big tiles with a search, the Driftwood Store, and
 * the settings people look for most as big rows that open that section of Settings. Apps that need the driver's eyes
 * open only in Park (car/Driving.kt).
 */
@Composable
fun AppsScreen() {
    val context = LocalContext.current
    val s by Hub.state.collectAsState()
    val pm = context.packageManager
    val toast = LocalToast.current
    val preview = androidx.compose.ui.platform.LocalInspectionMode.current      // a picture test's list is there already
    // the list (with each label resolved once) is read off the main thread; the last list is shown at once on a later
    // visit while a fresh one loads (an app installed or removed since then appears when it is ready)
    val loaded: List<AppsList.Entry>? by androidx.compose.runtime.produceState(AppsList.last) {
        if (!preview) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { AppsList.load(pm, context.packageName, context) }
    }
    val apps = loaded ?: emptyList()
    var query by rememberKept(Tab.APPS, "AppsScreen.query") { "" }
    val arranged by AppsArranged.flow(context).collectAsState()
    // the search looks through all of them, the hidden ones too
    var all by rememberKept(Tab.APPS, "AppsScreen.all") { AppsList.showAllForPreview }
    val openTab = LocalOpenTab.current
    val shown = remember(apps, query, arranged, all) { AppsList.shown(query, arranged, all) }
    var arranging by rememberKept(Tab.APPS, "AppsScreen.arranging") { false }
    // asked for from the settings search; OV Oops has a page of its own for it (ui/StockMore.kt)
    val asked by org.oceanlive.nova.voice.VoiceNav.pending.collectAsState()
    LaunchedEffect(asked) {
        asked?.takeIf { !Stock.on && it.tab == Tab.APPS && it.page == StockMore.ARRANGE.page && org.oceanlive.nova.voice.VoiceNav.fresh(it) }?.let { arranging = true; org.oceanlive.nova.voice.VoiceNav.pendingTaken(it.id) }
    }
    val icc = LocalPlatform.current == org.oceanlive.nova.Platform.ICC && !LocalHardware.current
    var held by remember { mutableStateOf<HeldApp?>(null) }
    val places = remember { HoldPlaces() }
    BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { places.page = it }) {
        val landscape = maxWidth > maxHeight
        val grid: @Composable (Modifier) -> Unit = { m ->
            BoxWithConstraints(m) {
              // no room for all three on a small screen: the space's own key says "Apps" there already
              val named = arranging || maxWidth >= 620.dp
              Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (named) Text(if (arranging) "Arrange your apps" else "Apps", fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 34.sp, color = NovaColors.Ink,
                        modifier = Modifier.semantics { heading() })
                    if (named && !arranging && apps.isNotEmpty()) AppsList.WHICH.forEachIndexed { i, text -> SegmentChip(text, all == (i == 1)) { all = i == 1 } }
                    if (named) Spacer(Modifier.weight(1f))
                    if (!named && apps.isNotEmpty()) ChoiceChip(AppsList.WHICH[1], on = all) { all = !all }
                    if (apps.isNotEmpty()) ChoiceChip(if (arranging) "Done" else "Arrange", on = arranging) { arranging = !arranging }
                    if (arranging) Unit
                    else OutlinedTextField(query, { query = it.take(40) }, Modifier.widthIn(max = 360.dp).weight(1f, fill = !named),
                        singleLine = true, placeholder = { Text("Search apps") }, shape = PillShape)
                }
                if (arranging) { ArrangeApps(Modifier.weight(1f)) { arranging = false }; return@Column }
                if (shown.isEmpty()) Text(if (loaded == null) "Finding apps…" else if (apps.isEmpty()) "No apps installed yet." else if (query.isBlank()) "All your apps are hidden. Arrange shows them." else "No app called \"$query\".", fontFamily = Body,
                    color = NovaColors.Muted, fontSize = NovaType.Body, modifier = Modifier.padding(top = 24.dp))
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(132.dp), contentPadding = PaddingValues(top = 22.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(22.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    itemsIndexed(shown, key = { _, it -> it.info.activityInfo.packageName + "/" + it.info.activityInfo.name }) { i, entry ->
                        val app = entry.info
                        val pkg = app.activityInfo.packageName
                        val at = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
                        AppTile(entry.label, AppsList.icon(pm, app),
                            NovaColors.Tiles.let { it[i % it.size] }, Driving.mayOpen(pkg, s.vehicle), i, Modifier.onGloballyPositioned { at[0] = it }, faded = entry.off,
                            onHold = { if (!entry.off) held = places.held(entry, at[0]) }) {
                            if (entry.off) { AppsList.tellOff(entry, openTab, toast); return@AppTile }
                            // CoastPlay comes up like Nova does while driving (its drive window, CoastPlaySwap.openFromNova);
                            // any other tile opens its own screen (an app may have two icons)
                            OpenApp.launch(context, pkg, entry.label, android.content.ComponentName(pkg, app.activityInfo.name))?.let(toast)
                        }
                    }
                }
              }
            }
        }
        val sideW = (maxWidth * .34f).coerceIn(280.dp, 400.dp)
        if (landscape) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(26.dp)) {
            grid(Modifier.weight(1f).fillMaxHeight())
            SettingsColumn(Modifier.width(sideW).fillMaxHeight().verticalScroll(rememberScrollState()))
        } else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            grid(Modifier.weight(1f).fillMaxWidth())
            SettingsColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()))
        }
        held?.let { h -> AppMenu(h, icc) { held = null } }
    }
}

/**
 * The launcher apps for Apps, each label resolved once (labels and icons come from other apps' APKs, slow on the head
 * unit), kept for the process so a later visit shows the last list at once.
 */
object AppsList {
    /** [off]: Android has the app turned off; it can't open, and only "All" shows it. */
    class Entry(val info: ResolveInfo, val label: String, val off: Boolean = false)

    /** What the page shows: the apps that can open, or also the ones turned off and the ones hidden in Arrange. */
    val WHICH = listOf("Running", "All")

    /** The last list read (null: not read yet this process). */
    @Volatile var last: List<Entry>? = null
        private set
    /** The same with the ones that are turned off. */
    @Volatile private var whole: List<Entry> = emptyList()

    /** The tiles for the page: [all] of them, or the driver's own; the search looks through the hidden ones too. */
    internal fun shown(query: String, arranged: AppOrder.Arranged, all: Boolean): List<Entry> {
        val from = if (all) whole else last.orEmpty()
        if (query.isNotBlank()) return from.filter { AppSearch.matches(it.label, query) }
        val pkg = { e: Entry -> e.info.activityInfo.packageName }
        return if (all) AppOrder.all(from, arranged, pkg) else AppOrder.grid(from, arranged, pkg)
    }

    /** A tap on an app that is turned off: Pulse Companion's switch is in Settings; of the others it is said. */
    internal fun tellOff(e: Entry, openTab: (Tab) -> Unit, toast: (String) -> Unit) {
        if (e.info.activityInfo.packageName == org.oceanlive.nova.icc.PulseCompanionOff.PKG) { SettingsFocus.request("Updates"); openTab(Tab.SETTINGS) }
        else toast("${e.label} is turned off")
    }

    /** For the picture tests: the page opens on "All". */
    internal var showAllForPreview = false

    /** For the picture tests; [drawn]: the apps' pictures, by package. */
    internal fun setForPreview(list: List<Entry>?, drawn: Map<String, androidx.compose.ui.graphics.ImageBitmap> = emptyMap()) { last = list?.filter { !it.off }; whole = list.orEmpty(); previews = drawn }
    private var previews: Map<String, androidx.compose.ui.graphics.ImageBitmap> = emptyMap()
    internal fun preview(pkg: String): androidx.compose.ui.graphics.ImageBitmap? = previews[pkg]

    /** Blocking: call off the main thread. [c]: what is gone from the car also leaves the driver's own order (ui/AppOrder.kt) and their music apps (ui/MusicRow.kt). */
    fun load(pm: android.content.pm.PackageManager, self: String, c: android.content.Context): List<Entry> = runCatching {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val on = pm.queryIntentActivities(launcher, 0)
        // Android leaves out what is turned off, unless it is asked for
        val off = runCatching { pm.queryIntentActivities(launcher, android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS) }.getOrDefault(emptyList())
            .filter { !it.activityInfo.applicationInfo.enabled }
        (on + off)
            .filter { it.activityInfo.packageName != self && !org.oceanlive.nova.icc.WorkshopTools.isOne(it.activityInfo.packageName) }
            .also { found -> found.map { it.activityInfo.packageName }.toSet().let { AppsArranged.installed(c, it); MusicRowKept.installed(c, it) } }
            .map { Entry(it, it.loadLabel(pm).toString(), it in off) }
            .sortedBy { it.label.lowercase() }
            .also { whole = it }.filter { !it.off }
    }.getOrElse { last ?: emptyList() }.also { last = it }

    private val icons = android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(96)

    /** A tile's icon: loaded off the main thread once per app and kept; null (an empty tile) until it is ready. */
    @Composable
    fun icon(pm: android.content.pm.PackageManager, app: ResolveInfo): androidx.compose.ui.graphics.ImageBitmap? {
        AppPictures.of(app.activityInfo.packageName)?.let { return androidx.compose.ui.graphics.ImageBitmap.imageResource(it) }
        if (androidx.compose.ui.platform.LocalInspectionMode.current) return previews[app.activityInfo.packageName]
        val key = app.activityInfo.packageName + "/" + app.activityInfo.name
        val cached = icons.get(key)
        if (cached != null) return cached
        val loaded by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, key) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { org.oceanlive.nova.icc.SwapIcon.plain(app.loadIcon(pm), 144).asImageBitmap() }.getOrNull()?.also { icons.put(key, it) }
            }
        }
        return loaded
    }
}

/** Pure: an app matches the search when every word typed starts a word of its name (any case); nothing typed matches all. */
object AppSearch {
    fun matches(name: String, query: String): Boolean {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val parts = name.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        return words.all { w -> parts.any { it.startsWith(w) } || name.lowercase().contains(w) && w.length >= 3 }
    }
}

/** A settings row in Apps: its name, the value now, and the Settings section it opens. */
private data class SettingsRow(val name: String, val value: String, val group: String?)

/** The Store card (or, when the Store is hidden, a row that brings it back) and the settings rows on the right of Apps. */
@Composable
private fun SettingsColumn(modifier: Modifier) {
    val context = LocalContext.current
    val openTab = LocalOpenTab.current
    val tabs = LocalTabs.current
    val hardware = LocalHardware.current
    val platform = LocalPlatform.current
    val icc = platform == org.oceanlive.nova.Platform.ICC
    val platformTabs = DockTabs.platformTabs(hardware, platform)
    val cluster = org.oceanlive.nova.cluster.ClusterDisplay.present.collectAsState().value != null ||
        org.oceanlive.nova.CarSource.current.collectAsState().value == org.oceanlive.nova.Source.DEMO
    val look = LocalNovaLook.current
    val version = remember { org.oceanlive.nova.BuildConfigInfo.version(context) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (Tab.STORE in tabs) {
            val deep = look.scenery && look.palette.light
            Column(Modifier.fillMaxWidth().then(if (deep) Modifier.background(DEEP_SEA, rounded(28.dp)) else Modifier.glass(rounded(28.dp)))
                .padding(horizontal = 22.dp, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Driftwood Store", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 20.sp, color = if (deep) SHELL else NovaColors.Ink)
                Text("Apps for the car, and their updates.", fontFamily = Body, fontSize = NovaType.Body, color = if (deep) Color(0xFFD6ECEE) else NovaColors.Muted)
                Box(Modifier.padding(top = 8.dp).press { openTab(Tab.STORE) }.height(58.dp)
                    .background(if (look.scenery) SUNSHINE else NovaColors.Cyan, PillShape).padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
                    Text("Open Store", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Body, color = if (look.scenery) INK else NovaColors.OnCyan)
                }
            }
        } else if (DockTabs.isHidden(Tab.STORE, platformTabs, tabs)) {
            // Hidden in Settings (Dock tabs), or by the look an Ocean Live account brought in when a profile was linked:
            // say so and give the way back here, or the Store just seems to be gone.
            Row(
                Modifier.fillMaxWidth().heightIn(min = 72.dp).press { DockTabs.setShown(context, Tab.STORE, true) }
                    .glass(rounded(22.dp)).padding(horizontal = 22.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Store is hidden", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 19.sp, color = NovaColors.Ink, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text("Tap to show", fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Secondary, color = NovaColors.Cyan, maxLines = 1)
            }
        }
        Text("Settings", fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 24.sp, color = NovaColors.Ink,
            modifier = Modifier.padding(top = 6.dp).semantics { heading() })
        val rows = listOf(
            SettingsRow("Help", "Every space and voice command", "help"),
            SettingsRow("Look", look.title, "Theme"),
            SettingsRow("Driving", "Driftwood while driving", "Driftwood while driving"),
            SettingsRow("Driver display", if (icc) "Driftwood's directions" else "Directions and gauges", "Driver display"),
            SettingsRow("Profiles", "Who's driving", "Profiles"),
            SettingsRow("Voice", "Talk to Driftwood", "Voice"),
            SettingsRow("Updates", "Version $version", "Updates"),
            SettingsRow("Send to car", "A file from your phone", "send"),
            SettingsRow("All settings", "", null),
        ).filter { it.group == null || it.group == "help" || it.group == "send" || SettingsSections.shown(it.group, hardware, icc, platformTabs, cluster) }
        for (r in rows) Row(
            Modifier.fillMaxWidth().heightIn(min = 72.dp).press {
                when (r.group) {
                    null -> openTab(Tab.SETTINGS)
                    // Settings opens on its Help page (the same request as saying "help")
                    "help" -> { org.oceanlive.nova.voice.VoiceNav.open(Tab.SETTINGS, "help"); openTab(Tab.SETTINGS) }
                    // its own screen (ui/SendToCarActivity.kt): the local server runs only while it is open
                    "send" -> SendToCarActivity.open(context)
                    else -> { SettingsFocus.request(r.group); openTab(Tab.SETTINGS) }
                }
            }.glass(rounded(22.dp)).padding(horizontal = 22.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            androidx.compose.material3.Text(r.name, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 19.sp, color = NovaColors.Ink, maxLines = 1)
            // the value takes the room left and ends in "…" before the chevron, which keeps its own 20 dp box
            Text(r.value, fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Secondary, color = NovaColors.Muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(1f))
            Box(Modifier.width(20.dp), contentAlignment = Alignment.Center) { Text("›", fontSize = 26.sp, color = NovaColors.Cyan) }
        }
    }
}

@Composable
fun AppTile(name: String, icon: androidx.compose.ui.graphics.ImageBitmap?, tint: Pair<Color, Color>, enabled: Boolean, index: Int, modifier: Modifier = Modifier, holds: String = "Close, show first or hide", faded: Boolean = false, onHold: () -> Unit = {}, onOpen: () -> Unit) {
    val motion = LocalMotion.current
    val inn = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(Unit) { if (motion) inn.animateTo(1f, tween(600, delayMillis = (index * 40).coerceAtMost(600), easing = Ease)) }
    Column(
        modifier.graphicsLayer { alpha = inn.value; translationY = (1 - inn.value) * 16.dp.toPx(); scaleX = .96f + .04f * inn.value; scaleY = scaleX }
            .alpha(if (enabled && !faded) 1f else .38f).pressHold(enabled, holds, onHold, onOpen),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val shape = rounded(32.dp)
        val look = LocalNovaLook.current
        Box(
            Modifier.size(96.dp)
                .drawBehind {
                    if (look.squareControls) translate(0f, 6.dp.toPx()) { halo(shape, tint.second.copy(alpha = .18f), size.width * .12f) }
                    else drawCircle(tint.second.copy(alpha = .18f), radius = size.width * .62f, center = center.copy(y = center.y + 6.dp.toPx()))
                }
                .background(Brush.linearGradient(listOf(tint.second, tint.first)), shape)
                .drawBehind {
                    // the shine, in the tile's own shape (its corners scale with the look)
                    drawOutline(shape.createOutline(size, layoutDirection, this),
                        Brush.radialGradient(listOf(Color(0x59FFFFFF), Color.Transparent), center = center.copy(x = size.width * .3f, y = size.height * .2f), radius = size.width * .6f))
                },
            contentAlignment = Alignment.Center,
        ) {
            if (icon != null) Image(icon, contentDescription = null, modifier = Modifier.size(58.dp))
        }
        Text(name, fontFamily = Body, fontWeight = FontWeight.Medium, fontSize = NovaType.Label, color = NovaColors.Ink, maxLines = 2,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}
