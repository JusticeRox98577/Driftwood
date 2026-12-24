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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.Text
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
import androidx.core.graphics.drawable.toBitmap
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving

private val Ease = CubicBezierEasing(.2f, .8f, .2f, 1f)

/**
 * Apps (design canvas RApps.dc.html): every installed app on big tiles with a search (in Park), the Driftwood Store, and
 * the settings people look for most as big rows that open that section of Settings. Apps that need the driver's eyes
 * open only in Park (car/Driving.kt).
 */
@Composable
fun AppsScreen() {
    val context = LocalContext.current
    val s by Hub.state.collectAsState()
    val pm = context.packageManager
    val toast = LocalToast.current
    // the list (with each label resolved once) is read off the main thread; the last list is shown at once on a later
    // visit while a fresh one loads (an app installed or removed since then appears when it is ready)
    val loaded: List<AppsList.Entry>? by androidx.compose.runtime.produceState(AppsList.last) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { AppsList.load(pm, context.packageName) }
    }
    val apps = loaded ?: emptyList()
    val parked = Driving.parked(s.vehicle)
    var query by rememberSaveable { mutableStateOf("") }
    // no typing while moving: the search empties and hides when the car leaves Park
    LaunchedEffect(parked) { if (!parked) query = "" }
    val shown = remember(apps, query) { apps.filter { AppSearch.matches(it.label, query) } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val landscape = maxWidth > maxHeight
        val grid: @Composable (Modifier) -> Unit = { m ->
            Column(m) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("Apps", fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 34.sp, color = NovaColors.Ink,
                        modifier = Modifier.semantics { heading() })
                    Spacer(Modifier.weight(1f))
                    if (parked) OutlinedTextField(query, { query = it.take(40) }, Modifier.widthIn(max = 360.dp).weight(1f, fill = false),
                        singleLine = true, placeholder = { Text("Search apps") }, shape = PillShape)
                    else Text("${Driving.PARK_ONLY}.", fontFamily = Body, color = NovaColors.Muted, fontSize = NovaType.Secondary)
                }
                if (shown.isEmpty()) Text(if (loaded == null) "Finding apps…" else if (apps.isEmpty()) "No apps installed yet." else "No app called \"$query\".", fontFamily = Body,
                    color = NovaColors.Muted, fontSize = NovaType.Body, modifier = Modifier.padding(top = 24.dp))
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(132.dp), contentPadding = PaddingValues(top = 22.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(22.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    itemsIndexed(shown, key = { _, it -> it.info.activityInfo.packageName + "/" + it.info.activityInfo.name }) { i, entry ->
                        val app = entry.info
                        val pkg = app.activityInfo.packageName
                        AppTile(entry.label, AppsList.icon(pm, app),
                            NovaColors.Tiles.let { it[i % it.size] }, Driving.mayOpen(pkg, s.vehicle), i) {
                            // CoastPlay comes up like Nova does while driving (its drive window, CoastPlaySwap.openFromNova);
                            // any other tile opens its own screen (an app may have two icons)
                            OpenApp.launch(context, pkg, entry.label, android.content.ComponentName(pkg, app.activityInfo.name))?.let(toast)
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
    }
}

/**
 * The launcher apps for Apps, each label resolved once (labels and icons come from other apps' APKs, slow on the head
 * unit), kept for the process so a later visit shows the last list at once.
 */
object AppsList {
    class Entry(val info: ResolveInfo, val label: String)

    /** The last list read (null: not read yet this process). */
    @Volatile var last: List<Entry>? = null
        private set

    /** Blocking: call off the main thread. */
    fun load(pm: android.content.pm.PackageManager, self: String): List<Entry> = runCatching {
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.packageName != self }
            .map { Entry(it, it.loadLabel(pm).toString()) }
            .sortedBy { it.label.lowercase() }
    }.getOrElse { last ?: emptyList() }.also { last = it }

    private val icons = android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(96)

    /** A tile's icon: loaded off the main thread once per app and kept; null (an empty tile) until it is ready. */
    @Composable
    fun icon(pm: android.content.pm.PackageManager, app: ResolveInfo): androidx.compose.ui.graphics.ImageBitmap? {
        val key = app.activityInfo.packageName + "/" + app.activityInfo.name
        val cached = icons.get(key)
        if (cached != null) return cached
        val loaded by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, key) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { app.loadIcon(pm).toBitmap(144, 144).asImageBitmap() }.getOrNull()?.also { icons.put(key, it) }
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

/** A settings row in Apps: its name, the value now, and the Settings section it opens; or [page]: "help", or "send" (Send to car). Neither: Settings itself. */
private data class SettingsRow(val name: String, val value: String, val section: SettingsSection? = null, val page: String? = null)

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
            SettingsRow("Help", "Every space and voice command", page = "help"),
            SettingsRow("Look", look.name, SettingsSection.THEME),
            SettingsRow("Driving", "Driftwood while driving", SettingsSection.DRIVING),
            SettingsRow("Driver display", if (icc) "Driftwood's directions" else "Directions and gauges", SettingsSection.DRIVER_DISPLAY),
            SettingsRow("Profiles", "Who's driving", SettingsSection.PROFILES),
            SettingsRow("Voice", "Talk to Driftwood", SettingsSection.VOICE),
            SettingsRow("Updates", "Version $version", SettingsSection.UPDATES),
            SettingsRow("Send to car", "A file from your phone", page = "send"),
            SettingsRow("All settings", ""),
        ).filter { it.section == null || SettingsSections.shown(it.section, hardware, icc, platformTabs, cluster) }
        for (r in rows) Row(
            Modifier.fillMaxWidth().heightIn(min = 72.dp).press {
                if (r.section != null) SettingsFocus.request(r.section)
                when (r.page) {
                    // Settings opens on its Help page (the same request as saying "help")
                    "help" -> { org.oceanlive.nova.voice.VoiceNav.open(Tab.SETTINGS, "help"); openTab(Tab.SETTINGS) }
                    // its own screen (ui/SendToCarActivity.kt): the local server runs only while it is open
                    "send" -> SendToCarActivity.open(context)
                    else -> openTab(Tab.SETTINGS)
                }
            }.glass(rounded(22.dp)).padding(horizontal = 22.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(r.name, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 19.sp, color = NovaColors.Ink, maxLines = 1)
            // the value takes the room left and ends in "…" before the chevron, which keeps its own 20 dp box
            Text(r.value, fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Secondary, color = NovaColors.Muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(1f))
            Box(Modifier.width(20.dp), contentAlignment = Alignment.Center) { Text("›", fontSize = 26.sp, color = NovaColors.Cyan) }
        }
    }
}

@Composable
fun AppTile(name: String, icon: androidx.compose.ui.graphics.ImageBitmap?, tint: Pair<Color, Color>, enabled: Boolean, index: Int, onOpen: () -> Unit) {
    val motion = LocalMotion.current
    val inn = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(Unit) { if (motion) inn.animateTo(1f, tween(600, delayMillis = (index * 40).coerceAtMost(600), easing = Ease)) }
    Column(
        Modifier.graphicsLayer { alpha = inn.value; translationY = (1 - inn.value) * 16.dp.toPx(); scaleX = .96f + .04f * inn.value; scaleY = scaleX }
            .alpha(if (enabled) 1f else .38f).press(enabled = enabled, onClick = onOpen),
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
