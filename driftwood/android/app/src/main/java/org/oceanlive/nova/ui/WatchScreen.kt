package org.oceanlive.nova.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.AppInstaller
import org.oceanlive.nova.icc.Store
import org.oceanlive.nova.media.PrimeVideo

/** The installed packages Watch read last, kept for the process so a later visit has them at once. */
internal object WatchInstalled { @Volatile var last: Set<String>? = null }

/** One way to watch: an app (installed from Nova's store when missing) or a website opened in Firefox. */
private sealed interface Source { val name: String; val line: String; val color: Color }
private data class AppSource(override val name: String, override val line: String, override val color: Color, val pkg: String) : Source
private data class WebSource(override val name: String, override val line: String, override val color: Color, val url: String) : Source
/** Prime Video: full screen like the app, in Driftwood's player or Firefox's web app (PrimeLaunch, media/PrimeVideo.kt). */
private data class PrimeSource(override val name: String, override val line: String, override val color: Color) : Source

private const val FIREFOX = "org.mozilla.fennec_fdroid"
private const val AUTOKIT = "cn.manstep.phonemirrorBox"

private val SECTIONS: List<Pair<String, List<Source>>> = listOf(
    "Video" to listOf(
        AppSource("YouTube", "NewPipe · no ads, audio-only while driving", Color(0xFFFF5A5A), "org.schabi.newpipe"),
        AppSource("YouTube (LibreTube)", "Another YouTube app, if you prefer its look", Color(0xFFFF8A7A), "com.github.libretube"),
        AppSource("Twitch", "Xtra · live streams and videos", Color(0xFFA06BFF), "com.github.andreyasadchy.xtra"),
    ),
    "Prime Video" to listOf(
        PrimeSource("Prime Video", "Full screen, like the app · sign in once", Color(0xFF3AA8FF)),
    ),
    "Streaming services · in Firefox" to listOf(
        WebSource("Netflix", "netflix.com · may not play on this car", Color(0xFFE50914), "https://www.netflix.com"),
        WebSource("Disney+", "disneyplus.com", Color(0xFF2E6BFF), "https://www.disneyplus.com"),
        WebSource("Max", "max.com", Color(0xFF5B4BFF), "https://www.max.com"),
        WebSource("Pluto TV", "pluto.tv · free live TV", Color(0xFFF6C977), "https://pluto.tv"),
        WebSource("Tubi", "tubitv.com · free films and shows", Color(0xFFFFA24C), "https://tubitv.com"),
    ),
    "Your own videos" to listOf(
        AppSource("Jellyfin", "Your home media server", Color(0xFF8B5CF6), "org.jellyfin.mobile"),
        AppSource("VLC", "Files on a USB stick or the car", Color(0xFFFF8800), "org.videolan.vlc"),
        AppSource("mpv", "A light player for any file", Color(0xFF7EE0B5), "is.xyz.mpv"),
    ),
)

/**
 * Everything for watching in one place. Apps come from Nova's store (Intel builds that run on the ICC); the paid
 * services are their websites in Firefox, since their apps don't run here. The car's driving lock keeps all of it
 * to Park; NewPipe's audio-only player keeps going while driving.
 */
@Composable
fun WatchScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("") }
    // What's installed, read off the main thread (the whole package list over binder is slow on the head unit); the
    // last list read is shown at once on a later visit. Null until the first read: taps wait for it.
    var installedOrNull by remember { mutableStateOf(WatchInstalled.last) }
    LaunchedEffect(tick) {
        installedOrNull = withContext(Dispatchers.IO) {
            runCatching { context.packageManager.getInstalledPackages(0).mapTo(HashSet()) { it.packageName } as Set<String> }.getOrNull()
        }?.also { WatchInstalled.last = it } ?: installedOrNull ?: emptySet()
    }
    val installed = installedOrNull ?: emptySet()
    // Re-read what's installed when coming back from Android's installer, and when an app comes or goes.
    OnAppsChanged { tick++ }

    fun installThen(pkg: String, name: String, after: () -> Unit) {
        busy = pkg; status = "Getting $name…"
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                val catalog = Store.load(context).getOrElse { return@withContext "Couldn't reach Driftwood's store: ${it.message ?: "no internet"}" }
                val app = catalog.apps.firstOrNull { it.pkg == pkg }
                    ?: return@withContext "$name isn't in Driftwood's store right now."
                AppInstaller.fromUrl(context, app.url, AppInstaller.Target(pkg = app.pkg, sha256 = app.sha256)) { s -> scope.launch { status = "$name: $s" } }
            }
            busy = null; tick++; status = r
            if (isInstalled(context, pkg)) { status = ""; after() }
        }
    }

    val box = LocalPlatform.current == org.oceanlive.nova.Platform.AI_BOX
    var primeEngine by remember { mutableStateOf(PrimeLaunch.engine(context)) }
    // the player's "Use Firefox" and Firefox's web-app request (PrimePinActivity) change it from other screens
    OnResume { primeEngine = PrimeLaunch.engine(context) }

    fun launch(pkg: String, name: String) { status = OpenApp.launch(context, pkg, name).orEmpty() }
    fun web(url: String, browser: String?, name: String) {
        status = OpenApp.view(context, Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(browser), "Couldn't open $name.").orEmpty()
    }

    fun open(s: Source) {
        if (installedOrNull == null) return                 // what's installed isn't read yet (a moment after opening)
        // On an AI box: its own Play Store for missing apps, its own browser for the websites.
        if (box) {
            when (s) {
                is AppSource -> if (s.pkg in installed) launch(s.pkg, s.name) else playStore(context, s.pkg)
                is WebSource -> web(s.url, null, s.name)
                is PrimeSource -> web(PrimeVideo.HOME, null, s.name)
            }
            return
        }
        when (s) {
            is AppSource -> if (s.pkg in installed) launch(s.pkg, s.name) else installThen(s.pkg, s.name) { launch(s.pkg, s.name) }
            is WebSource -> if (FIREFOX in installed) web(s.url, FIREFOX, s.name) else installThen(FIREFOX, "Firefox") { web(s.url, FIREFOX, s.name) }
            // Driftwood's player needs nothing installed; Firefox's web app needs Firefox (Fennec from the Store)
            is PrimeSource -> if (primeEngine == PrimeVideo.Engine.FIREFOX && PrimeLaunch.firefox(context) == null)
                installThen(FIREFOX, "Firefox") { PrimeLaunch.open(context)?.let { status = it } }
                else PrimeLaunch.open(context)?.let { status = it }
        }
    }

    val gearRead by rememberGearRead()
    Column(Modifier.fillMaxSize()) {
        // on Stock the header over the page has its name already
        if (!Stock.on) Label("Watch")
        Text((if (box) "Plays in Park. Missing apps open in the box's Play Store." else "Plays in Park. While driving, the car blocks video; NewPipe's audio-only player keeps going.") +
            (if (gearRead) "" else " ${org.oceanlive.nova.car.Driving.NO_GEAR}"),
            color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = if (Stock.on) 0.dp else 10.dp))
        // On the ICC: an AI box's screen, by Nova Link (Nova on the box, same Wi-Fi) or AutoKit when it's there.
        if (!box) Row(
            Modifier.fillMaxWidth().padding(top = 12.dp).then(if (Stock.on) Modifier.heightIn(min = 96.dp) else Modifier.height(96.dp)).glass(rounded(26.dp))
                .padding(horizontal = 18.dp, vertical = if (Stock.on) 10.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(58.dp).background(badgeFill(NovaColors.Cyan), CircleShape), contentAlignment = Alignment.Center) {
                Text("AI", color = Color.White, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 22.sp)
            }
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text("AI box", fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 21.sp, color = NovaColors.Ink)
                Text("USB: plug the box in with USB debugging on. Wi-Fi: Driftwood on the box. AutoKit: CarPlay.", fontSize = NovaType.Secondary, color = NovaColors.Muted)
            }
            Text("USB", color = pillInk(true), fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body,
                modifier = Modifier.background(pillFill(true), PillShape).press {
                    context.startActivity(Intent(context, org.oceanlive.nova.cast.BoxMirrorActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.padding(horizontal = 16.dp, vertical = 9.dp))
            Text("Wi-Fi", color = pillInk(false), fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body,
                modifier = Modifier.padding(start = 8.dp).background(pillFill(false), PillShape).press {
                    context.startActivity(Intent(context, org.oceanlive.nova.cast.BoxViewActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.padding(horizontal = 14.dp, vertical = 9.dp))
            if (AUTOKIT in installed) Text("AutoKit", color = pillInk(false), fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body,
                modifier = Modifier.padding(start = 8.dp).background(pillFill(false), PillShape).press { launch(AUTOKIT, "AutoKit") }
                    .padding(horizontal = 14.dp, vertical = 9.dp))
        }
        if (status.isNotEmpty()) Text(liveNumbers(status, live = busy != null), color = NovaColors.Warn, fontSize = NovaType.Label, maxLines = 2, modifier = Modifier.padding(top = 8.dp))
        // wider cards on Driftwood, so names and their lines at the car's text sizes aren't cut short; Stock's are larger still
        LazyVerticalGrid(GridCells.Adaptive(LocalNovaLook.current.let { if (it.stock) 500.dp else if (it.scenery) 380.dp else 300.dp }), Modifier.padding(top = 8.dp).weight(1f),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SECTIONS.forEach { (title, sources) ->
                item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle(title) }
                items(sources, key = { it.name }) { s ->
                    val ready = when (s) {
                        is AppSource -> s.pkg in installed; is WebSource -> FIREFOX in installed
                        is PrimeSource -> primeEngine == PrimeVideo.Engine.DRIFTWOOD || PrimeVideo.FIREFOX_PACKAGES.any { it in installed }
                    }
                    val mine = busy != null && (busy == (s as? AppSource)?.pkg || (s !is AppSource && busy == FIREFOX))
                    Row(
                        Modifier.fillMaxWidth().height(112.dp).glass(rounded(26.dp))
                            .press { if (busy == null) open(s) }.padding(horizontal = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // white initials on the source's colour darkened until they read at 4.5:1 (badgeFill), by day and at night
                        // Prime Video shows the site's own icon once fetched (media/PrimeIcon.kt); everything else, an initial
                        val siteIcon = if (s is PrimeSource) org.oceanlive.nova.media.rememberPrimeIcon() else null
                        if (siteIcon != null) androidx.compose.foundation.Image(siteIcon, contentDescription = null,
                            modifier = Modifier.size(58.dp).clip(CircleShape))
                        else Box(Modifier.size(58.dp).background(badgeFill(s.color), CircleShape), contentAlignment = Alignment.Center) {
                            Text(s.name.take(1), color = Color.White, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 26.sp)
                        }
                        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                            Text(s.name, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 21.sp, color = NovaColors.Ink,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(s.line, fontSize = NovaType.Secondary, color = NovaColors.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        // one tap between the two engines: Driftwood's player (default) and Firefox's web app
                        if (s is PrimeSource && !box) Text(if (primeEngine == PrimeVideo.Engine.FIREFOX) "Firefox" else "Driftwood",
                            color = pillInk(false), fontWeight = FontWeight.SemiBold, fontSize = NovaType.Label,
                            modifier = Modifier.padding(end = 8.dp).background(pillFill(false), PillShape).press {
                                primeEngine = if (primeEngine == PrimeVideo.Engine.FIREFOX) PrimeVideo.Engine.DRIFTWOOD else PrimeVideo.Engine.FIREFOX
                                PrimeLaunch.setEngine(context, primeEngine)
                                status = if (primeEngine == PrimeVideo.Engine.FIREFOX) "Prime Video now opens in Firefox. Tap again for Driftwood's player."
                                    else "Prime Video now opens in Driftwood's player."
                            }.padding(horizontal = 12.dp, vertical = 7.dp))
                        Text(when { mine -> "…"; ready || (box && s !is AppSource) -> "Open"; box -> "Get"; s !is AppSource -> "Get Firefox"; else -> "Install" },
                            color = pillInk(ready), fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body,
                            modifier = Modifier.background(pillFill(ready), PillShape)
                                .padding(horizontal = 16.dp, vertical = 9.dp))
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(12.dp)) }
        }
    }
}

private fun isInstalled(c: Context, pkg: String) = runCatching { c.packageManager.getPackageInfo(pkg, 0) }.isSuccess

private fun playStore(c: Context, pkg: String) {
    runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
}

/** Runs [act] when an app was installed, updated or removed, and each time the screen comes back (from Android's installer). */
@Composable
internal fun OnAppsChanged(act: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val latest by rememberUpdatedState(act)
    OnResume { latest() }
    DisposableEffect(Unit) {
        val watch = object : android.content.BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { latest() } }
        val ok = runCatching {
            app.registerReceiver(watch, android.content.IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED); addAction(Intent.ACTION_PACKAGE_REPLACED); addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
            })
        }.isSuccess
        onDispose { if (ok) runCatching { app.unregisterReceiver(watch) } }
    }
}

/** Runs [act] each time the screen comes back (ON_RESUME), e.g. to re-read a setting another screen may have changed. */
@Composable
internal fun OnResume(act: () -> Unit) {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val latest by rememberUpdatedState(act)
    DisposableEffect(lifecycle) {
        val watch = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) latest()
        }
        lifecycle.addObserver(watch)
        onDispose { lifecycle.removeObserver(watch) }
    }
}
