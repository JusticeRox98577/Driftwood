package org.oceanlive.nova.ui

import android.content.ComponentName
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.CoastPlaySwap
import org.oceanlive.nova.media.BluetoothAudio
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying

internal enum class MusicSource(val title: String, val tint: Color) {
    COAST("CoastPlay", Color(0xff5967a7)), RADIO("Radio", Color(0xff276a7b)),
    PODCASTS("Podcasts", Color(0xff915aa6)), USB("USB", Color(0xff426b61)),
    BT("Bluetooth", Color(0xff396caa));

    // App labels differ between releases. Only open a unique match or an explicit choice.
    fun matches(pkg: String, label: String): Boolean {
        val words = label.lowercase().split(' ', '-', '_')
        return when (this) {
            COAST -> pkg in CoastPlaySwap.PACKAGES
            RADIO -> "radio" in words || pkg in setOf("tunein.player", "org.y20k.transistor")
            PODCASTS -> words.any { it == "podcast" || it == "podcasts" } ||
                pkg in setOf("de.danoeh.antennapod", "au.com.shiftyjelly.pocketcasts")
            USB -> "usb" in words && (words.size == 1 || words.any { it in listOf("audio", "player", "music") })
            BT -> false
        }
    }

    fun resolve(apps: Map<String, String>, preferred: String?): String? =
        preferred?.takeIf { it in apps } ?: apps.filter { matches(it.key, it.value) }.keys.singleOrNull()
}

/** In the lower card so opening Source never covers the map or steals the projection window. */
@Composable
internal fun StockSources(n: NowPlaying?, close: () -> Unit) {
    val context = LocalContext.current
    val c = Stock.colours
    val toast = LocalToast.current
    val seen = rememberMusicSeen()
    val apps = seen?.apps.orEmpty()
    val labels = remember(seen) { apps.mapValues { it.value.label } }
    val coast = rememberCoastPlay()
    val openPanel = LocalOpenCoastPlayPanel.current
    val here = rememberHere()
    val prefs = remember(context) { context.getSharedPreferences("nova", 0) }
    val from by BluetoothAudio.source.collectAsState()
    val bluetooth = from == BluetoothAudio.Source.BLUETOOTH
    val parked = Driving.parked(Hub.state.collectAsState().value.vehicle)
    val edit = LocalMusicEdit.current
    var showApps by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf<MusicSource?>(null) }
    var phones by rememberSaveable { mutableStateOf(false) }
    fun done() { edit?.end(); close() }
    fun chooseApps(pkg: String) {
        if (bluetooth) BluetoothAudio.select(context, BluetoothAudio.Source.APPS)
        Media.selectSession(pkg)
        done()
    }
    fun coastPlay() {
        if (coast == null) { toast("CoastPlay isn’t installed or available yet"); return }
        // it doesn't open over the camera: then the source stays as it is, too
        if (OreoPanel.entry() == OreoPanel.Entry.BLOCKED) { toast("Close the camera and try again"); return }
        chooseApps(coast)
        if (openPanel != null) openPanel() else CoastPlayKey.tap(context, coast, here)
    }
    fun launch(entry: AppsList.Entry, pin: MusicSource? = null) {
        val a = entry.info.activityInfo
        if (a.packageName in CoastPlaySwap.PACKAGES) { coastPlay(); return }
        val error = OpenApp.launch(context, a.packageName, entry.label, ComponentName(a.packageName, a.name))
        if (error != null) { toast(error); return }
        if (pin != null) prefs.edit().putString("player_${pin.name}", a.packageName).apply()
        chooseApps(a.packageName)
    }
    val targets = remember(seen, prefs) {
        MusicSource.entries.associateWith { it.resolve(labels, prefs.getString("player_${it.name}", null)) }
    }
    val selected = when {
        bluetooth -> MusicSource.BT
        n == null -> null
        n.packageName in CoastPlaySwap.PACKAGES -> MusicSource.COAST
        else -> targets.entries.firstOrNull { it.value == n.packageName }?.key
    }
    val picking = choosing
    val sub = showApps || phones || picking != null
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .55f))) {
        Box(Modifier.fillMaxSize().stockTap(label = "Close Source") { done() })
        val small = maxWidth < 820.dp || maxHeight < 540.dp
        val gap = if (small) 10.dp else 18.dp
        val width = ((maxWidth - gap * 8) / 5).coerceAtLeast(124.dp)
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = maxHeight)
            .background(c.body, RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp))
            .stockTap { }.padding(horizontal = gap * 2).verticalScroll(rememberScrollState()).padding(vertical = gap),
            verticalArrangement = Arrangement.spacedBy(gap)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
                StockHeading(when { picking != null -> "Choose a player for ${picking.title}"; phones -> "Bluetooth"; else -> "Source" },
                    Modifier.weight(1f), page = !small)
                if (!sub) {
                    if (bluetooth) StockButton("Phones", slim = true, filled = false) { phones = true }
                    StockButton("Music apps", slim = true, filled = false) { showApps = true }
                } else StockButton("Back", slim = true, filled = false) {
                    edit?.end(); showApps = false; choosing = null; phones = false
                }
                StockButton("Done", slim = true) { done() }
            }
            when {
                phones -> BluetoothPanel()
                showApps -> {
                    MusicAppsRow { launch(it) }
                    StockLine("Choose a player for each source")
                    StockPills {
                        for (s in listOf(MusicSource.RADIO, MusicSource.PODCASTS, MusicSource.USB))
                            StockButton(s.title, slim = true) { showApps = false; choosing = s }
                    }
                }
                picking != null -> {
                    val own by MusicRowKept.flow(context).collectAsState()
                    val choices = remember(seen, own, picking) {
                        apps.filter { (pkg, entry) -> pkg !in CoastPlaySwap.PACKAGES &&
                            (pkg in own.orEmpty() || pkg in seen?.music.orEmpty() || picking.matches(pkg, entry.label) ||
                                picking == MusicSource.USB && pkg == "org.videolan.vlc") }
                    }
                    if (choices.isEmpty()) StockLine("Add a player in Music apps, or install one from the Store.")
                    for ((_, entry) in choices) StockButton(entry.label, Modifier.fillMaxWidth(), filled = false) { launch(entry, picking) }
                    StockButton("Music apps", slim = true) { choosing = null; showApps = true }
                }
                else -> Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    for (s in MusicSource.entries) {
                        val active = selected == s
                        Column(Modifier.width(width).height(if (small) 152.dp else 240.dp)
                            .background(if (active) c.on else if (c.day) c.card else c.control, RoundedCornerShape(26.dp))
                            .semantics { this.selected = active }.stockTap {
                                when (s) {
                                    MusicSource.COAST -> coastPlay()
                                    MusicSource.BT -> {
                                        if (bluetooth) phones = true else {
                                            BluetoothAudio.select(context, BluetoothAudio.Source.BLUETOOTH)
                                            done()
                                        }
                                    }
                                    else -> {
                                        val app = targets[s]?.let { apps[it] }
                                        if (app == null) choosing = s else launch(app)
                                    }
                                }
                            }, horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically)) {
                            val side = if (small) 58.dp else 94.dp
                            Box(Modifier.size(side).background(s.tint, RoundedCornerShape(side / 4)), contentAlignment = Alignment.Center) {
                                when (s) {
                                    MusicSource.BT -> Icon(NovaIcon.BLUETOOTH, Color.White, side * .63f)
                                    MusicSource.USB -> Icon(NovaIcon.MUSIC, Color.White, side * .63f)
                                    else -> MusicGlyph(s.title, Color.White, side * .63f)
                                }
                            }
                            StockWord(s.title, if (active) c.onKey else c.ink, if (width < 150.dp) StockType.Small else StockType.Title)
                            if (active) Icon(NovaIcon.DONE, c.onKey, 28.dp) else Spacer(Modifier.height(28.dp))
                        }
                    }
                }
            }
        }
    }
}
