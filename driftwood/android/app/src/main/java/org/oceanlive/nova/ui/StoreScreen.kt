package org.oceanlive.nova.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.ApkFile
import org.oceanlive.nova.icc.AppInstaller
import org.oceanlive.nova.icc.AppLibrary
import org.oceanlive.nova.icc.Store
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.FilterChip
import org.oceanlive.nova.ui.kit.SecondButton
import org.oceanlive.nova.update.InstallCenter
import org.oceanlive.nova.update.InstallJob
import org.oceanlive.nova.update.InstallKind
import org.oceanlive.nova.update.InstallPhase
import org.oceanlive.nova.update.InstallText
import kotlin.concurrent.thread

private enum class StoreView(val label: String) { LIBRARY("Your library"), BROWSE("Browse"), UPDATES("Updates") }

private const val LOADING_STORE = "Loading the store…"
private const val LOADING_LIBRARY = "Loading your library…"

/** One row the list shows, from the owner's library or the catalog. */
private data class Row(val pkg: String, val name: String, val line: String, val versionCode: Long, val url: String, val sha256: String)

/**
 * A light app store for the head unit: the owner's library (apps.ts) and F-Droid's apps that run on the
 * ICC (Store.kt). Plain text rows, no pictures: it stays quick on a slow head unit. Installs go through
 * the car's own ADB (AppInstaller), one at a time, and report to Nova's installer (update/InstallCenter.kt): the
 * floating card and a bar on the app's own row show the same job.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StoreScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var view by rememberKept(Tab.STORE, "StoreScreen.view") { StoreView.LIBRARY }
    var catalog by remember { mutableStateOf<Store.Catalog?>(null) }
    var library by remember { mutableStateOf<List<AppLibrary.App>>(emptyList()) }
    var storeMsg by remember { mutableStateOf(LOADING_STORE) }
    var libraryMsg by remember { mutableStateOf(LOADING_LIBRARY) }
    var loading by remember { mutableStateOf(false) }
    val msg = listOf(storeMsg, libraryMsg).filter { it.isNotEmpty() }.joinToString("\n")
    var query by rememberKept(Tab.STORE, "StoreScreen.query") { "" }
    var category by rememberKept<String?>(Tab.STORE, "StoreScreen.category") { null }
    val jobs by InstallCenter.jobs.collectAsState()
    // Store installs run on Nova's installer (they go on when the Store is left); the row of the one running shows its bar.
    val storeJobs = remember(jobs) { jobs.mapNotNull { j -> Store.pkgOfJob(j.id)?.let { it to j } }.toMap() }
    var handing by remember { mutableStateOf<String?>(null) }   // a picked APK being handed to Android's installer
    // package being downloaded or installed (one at a time). One that only waits on Android's install screen doesn't
    // hold the others up: that screen may be left open for a long time.
    val busy: String? = handing ?: storeJobs.entries.firstOrNull { storeBusy(it.value.phase) }?.key
    var status by remember { mutableStateOf("") }
    var installedTick by remember { mutableIntStateOf(0) }        // bump to re-read installed versions
    val nova by Hub.state.collectAsState()
    val driving = Driving.knownDriving(nova.vehicle)
    var picked by remember { mutableStateOf<ApkFile.Picked?>(null) }  // an APK or app bundle from a file, waiting for the owner's OK
    var reading by remember { mutableStateOf(false) }
    val left = remember { java.util.concurrent.atomic.AtomicBoolean() }
    DisposableEffect(Unit) { onDispose { left.set(true); ApkFile.discard(picked?.files) } }   // leaving the Store drops an unconfirmed copy

    // From the floating Nova (DriveOverlay) the picker is refused and the real Nova opens instead: uri is null then.
    val pickApk = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        reading = true; status = ""
        val app = context.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        // not in the screen's scope: a copy that ends after the Store was left still has to be deleted
        thread(isDaemon = true, name = "nova-store-pick") {
            // copying (with a bar) and checking show on the installer card; a failure stays there with its reason
            val r = ApkFile.load(app, uri)
            main.post {
                reading = false
                r.onSuccess {
                    if (left.get()) ApkFile.discard(it.files)
                    else { picked?.let { old -> ApkFile.discard(old.files) }; picked = it }
                }
            }
        }
    }
    fun installPicked(p: ApkFile.Picked) {
        picked = null; handing = p.info.pkg; status = ""
        scope.launch {
            // the card follows it: opening Android's installer, "Tap Install on Android's screen", then the result
            withContext(Dispatchers.IO) { ApkFile.install(context, p.files, p.info) }
            handing = null; installedTick++
        }
    }
    // a finished install (also one Android's screen finished later) changes what's installed: read it again
    val finished = jobs.filter { it.phase is InstallPhase.Done }.map { it.id to it.updatedAt }
    LaunchedEffect(finished) { if (finished.isNotEmpty()) installedTick++ }

    fun load(refresh: Boolean) {
        if (loading) return
        loading = true; storeMsg = LOADING_STORE; libraryMsg = LOADING_LIBRARY
        scope.launch {
            // side by side: the catalog shows as soon as it's read, whatever the library's request does
            val store = launch {
                if (catalog == null) withContext(Dispatchers.IO) { Store.stale(context) }?.let { catalog = it }
                val c = withContext(Dispatchers.IO) { Store.load(context, refresh) }
                c.onSuccess { catalog = it }
                storeMsg = c.exceptionOrNull()?.let { "Store: ${it.message}" }.orEmpty()
            }
            val lib = launch {
                val l = withContext(Dispatchers.IO) { AppLibrary.list(context) }
                l.onSuccess { library = it }
                libraryMsg = l.exceptionOrNull()?.let { "Library: ${it.message}" }.orEmpty()
            }
            store.join(); lib.join()
            loading = false
        }
    }
    // nothing is loaded for a picture test
    val preview = androidx.compose.ui.platform.LocalInspectionMode.current
    LaunchedEffect(Unit) { if (!preview) load(false) }

    // read off the main thread (the whole package list over binder is slow on the head unit)
    var installed: Map<String, Long> by remember { mutableStateOf(emptyMap()) }
    LaunchedEffect(installedTick) {
        installed = withContext(Dispatchers.IO) {
            @Suppress("DEPRECATION")
            runCatching { context.packageManager.getInstalledPackages(0).associate { it.packageName to it.versionCode.toLong() } }.getOrNull()
        } ?: installed
    }

    val rows: List<Row> = remember(view, catalog, library, query, category, installed) {
        val cat = catalog?.apps.orEmpty()
        when (view) {
            StoreView.LIBRARY -> library.map { Row(it.pkg, it.label, "${it.size / 1_000_000} MB", it.version, it.url, it.sha256) }
            StoreView.BROWSE -> Store.search(cat, query, category).take(300).map {
                Row(it.pkg, it.name, it.summary + " · ${it.version} · ${it.size / 1_000_000} MB", it.versionCode, it.url, it.sha256) }
            // one row per app, also when both lists have a newer version of it
            StoreView.UPDATES -> Store.newest(cat.filter { a -> installed[a.pkg]?.let { it < a.versionCode } == true }.map {
                Row(it.pkg, it.name, "New: ${it.version} · ${it.size / 1_000_000} MB", it.versionCode, it.url, it.sha256) } +
                library.filter { a -> installed[a.pkg]?.let { it < a.version } == true }.map {
                    Row(it.pkg, it.label, "New version · ${it.size / 1_000_000} MB", it.version, it.url, it.sha256) }, { it.pkg }, { it.versionCode })
        }
    }

    fun install(r: Row) {
        status = ""
        val id = Store.jobId(r.pkg)
        // a second quick tap (before the screen redraws) finds the job running and does nothing
        if (InstallCenter.jobs.value.any { Store.pkgOfJob(it.id) != null && storeBusy(it.phase) }) return
        // downloaded, and Android's screen held for a tap (Prime Video's "Get Firefox"): that, not the download again
        if (storeAction(InstallCenter.job(id), null, r.versionCode) == StoreAction.OPEN_INSTALLER) { InstallCenter.retry(id); return }
        val target = AppInstaller.Target(r.name, id, InstallKind.STORE_APP, r.pkg, r.sha256)
        InstallCenter.start(r.name, InstallKind.STORE_APP, id = id)   // marks it busy now; fromUrl restarts the same card
        // not tied to this screen: the download goes on (and shows on the card) when the owner switches tabs
        thread(isDaemon = true, name = "nova-store-install") { AppInstaller.fromUrl(context.applicationContext, r.url, target) {} }
    }

    val fromFile: @Composable () -> Unit = {
        if (!driving) {
            SecondButton(enabled = busy == null && !reading && picked == null,
                onClick = { runCatching { pickApk.launch(ApkFile.PICK_TYPES) }.onFailure { status = "Couldn't open the file picker: ${it.message}" } }) {
                Text(if (reading) "Reading…" else "Install from file")
            }
        } else {
            Text("Install from file: not while driving", if (Stock.on) Modifier.padding(vertical = 22.dp) else Modifier, color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
    }
    val refresh: @Composable () -> Unit = { SecondButton(enabled = busy == null && !loading, onClick = { load(true) }) { Text("Refresh") } }
    Column(Modifier.fillMaxSize()) {
        // on Stock the header over the page has its name already: the three lists and both buttons in one line
        if (Stock.on) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            StockSegments(StoreView.entries.map { it.label }, view.ordinal) { view = StoreView.entries[it] }
            fromFile(); refresh()
        } else Row(verticalAlignment = Alignment.CenterVertically) {
            Label("Store")
            Spacer(Modifier.weight(1f))
            fromFile()
            Spacer(Modifier.width(8.dp))
            refresh()
        }
        picked?.let { p ->
            ApkConfirm(p, driving = driving, busy = busy != null,
                install = { installPicked(p) }, cancel = { ApkFile.discard(p.files); picked = null })
        }
        if (!Stock.on) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StoreView.entries.forEach { v ->
                FilterChip(selected = view == v, onClick = { view = v }, label = { Text(v.label) })
            }
        }
        if (view == StoreView.BROWSE) {
            if (Stock.on) StockSearch(query, { query = it }, "Search ${catalog?.apps?.size ?: ""} apps".replace("  ", " "), Modifier.fillMaxWidth().padding(top = 14.dp))
            else OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                label = { Text("Search ${catalog?.apps?.size ?: ""} apps") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            LazyRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item { FilterChip(selected = category == null, onClick = { category = null }, label = { Text("All") }) }
                items(catalog?.categories.orEmpty().take(20)) { c ->
                    FilterChip(selected = category == c, onClick = { category = if (category == c) null else c }, label = { Text(c) })
                }
            }
        }
        PrimeVideoTile(catalog?.apps?.firstOrNull { it.pkg == FENNEC }?.let { Row(it.pkg, it.name, "", it.versionCode, it.url, it.sha256) },
            busy = busy, installed = installed, install = { install(it) }, say = { status = it })
        // what "Install from file" or a tile above has to say, also where the list is empty
        val said: @Composable () -> Unit = { if (status.isNotEmpty()) Text(status, color = NovaColors.Muted, fontSize = NovaType.Secondary, maxLines = 2, modifier = Modifier.padding(top = 6.dp)) }
        if (Stock.on && rows.isEmpty()) {
            said()
            // the first frame hasn't asked yet
            val asking = loading || storeMsg == LOADING_STORE || libraryMsg == LOADING_LIBRARY
            StockNoStore(when {
                asking -> "Loading the store" to null
                msg.isNotEmpty() -> "The store didn't load" to msg
                view == StoreView.LIBRARY -> "Your library is empty" to "Every app of the store is under Browse"
                view == StoreView.UPDATES -> "Everything is up to date" to null
                else -> "Nothing matches" to null
            }, if (asking) null else if (msg.isNotEmpty()) "Try again" else if (view != StoreView.BROWSE) "Browse" else null) { if (msg.isNotEmpty()) load(true) else view = StoreView.BROWSE }
            return@Column
        }
        if (msg.isNotEmpty()) Text(msg, color = NovaColors.Warn, fontSize = NovaType.Body, modifier = Modifier.padding(top = 6.dp))
        said()
        if (rows.isEmpty() && msg.isEmpty()) {
            Text(when (view) {
                StoreView.LIBRARY -> "Your library is empty."
                StoreView.UPDATES -> "Everything is up to date."
                StoreView.BROWSE -> "Nothing matches."
            }, color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 16.dp))
        }
        LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp)) {
            items(rows, key = { it.pkg + view.name }) { r ->
                val have = installed[r.pkg]
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(40.dp).clip(CircleShape).background(NovaColors.Panel), contentAlignment = Alignment.Center) {
                        Text(r.name.take(1).uppercase(), color = NovaColors.Cyan, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                    }
                    val job = storeJobs[r.pkg]?.takeIf { it.phase !is InstallPhase.Done }
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(r.name, fontSize = NovaType.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (job == null) Text(r.line, color = NovaColors.Muted, fontSize = NovaType.Secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        else RowProgress(job)
                    }
                    val action = storeAction(job, have, r.versionCode)
                    Button(enabled = (busy == null || busy == r.pkg) && action.enabled, onClick = {
                        when (action) {
                            StoreAction.OPEN -> status = OpenApp.launch(context, r.pkg, r.name).orEmpty()
                            StoreAction.CANCEL -> InstallCenter.cancel(Store.jobId(r.pkg))
                            StoreAction.RETRY, StoreAction.OPEN_INSTALLER -> InstallCenter.retry(Store.jobId(r.pkg))
                            StoreAction.WAITING, StoreAction.INSTALLING -> Unit
                            StoreAction.INSTALL, StoreAction.UPDATE -> if (busy == null) install(r)
                        }
                    }) { Text(action.label) }
                    Spacer(Modifier.width(4.dp))
                }
            }
        }
    }
}

/**
 * The bar on a Store row while its app downloads and installs: the same InstallCenter job the floating card shows,
 * determinate with the size when it's known, then the phase in words ("Tap Install on Android's screen", "Failed: …").
 */
@Composable
private fun RowProgress(job: InstallJob) {
    val phase = job.phase
    val tone = when (phase) {
        is InstallPhase.Failed -> NovaColors.Bad
        is InstallPhase.WaitingForPark, InstallPhase.WaitingForYou -> NovaColors.Warn
        else -> NovaColors.Cyan
    }
    if (phase !is InstallPhase.Failed) {
        val m = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp).height(6.dp).clip(CircleShape)
        val fraction = InstallText.fraction(phase)
        if (fraction != null) {
            val shown by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(450), label = "storeRow")
            LinearProgressIndicator(gapSize = 0.dp, drawStopIndicator = {}, progress = { shown }, modifier = m, color = tone, trackColor = NovaColors.Panel, strokeCap = StrokeCap.Round)
        } else {
            LinearProgressIndicator(modifier = m, color = tone, trackColor = NovaColors.Panel, strokeCap = StrokeCap.Round)
        }
    }
    Text(liveNumbers(storeProgressText(job), live = phase is InstallPhase.Downloading), color = tone, fontSize = NovaType.Body, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

/** Pure: the words under a Store row's bar. An install screen held out of Park also says when it opens (the card's second line). */
internal fun storeProgressText(job: InstallJob): String {
    val pct = (job.phase as? InstallPhase.Downloading)?.let { InstallText.percent(it.bytes, it.total) }
    return listOfNotNull(InstallText.phaseLabel(job.phase, job.kind), pct?.let { "$it%" }, InstallText.progressLine(job),
        job.detail?.takeIf { job.phase == InstallPhase.ReadyToInstall && it.isNotBlank() }).joinToString(" · ") { Lang.t(it) }
}

/** What a Store row's button does, with its word. */
internal enum class StoreAction(val label: String, val enabled: Boolean = true) {
    INSTALL("Install"), UPDATE("Update"), OPEN("Open"), CANCEL("Cancel"), RETRY("Retry"),
    /** Android's install screen is held because the car left Park: the tap opens it. The floating card, which has this button too, isn't shown on the Store tab. */
    OPEN_INSTALLER("Tap to install"),
    WAITING("Waiting", enabled = false), INSTALLING("Installing", enabled = false),
}

/** Pure: a row's button, from its install [job] (null: none, or done), the version installed ([have], null: none) and the Store's [version]. */
internal fun storeAction(job: InstallJob?, have: Long?, version: Long): StoreAction {
    val phase = job?.phase
    return when {
        job != null && phase is InstallPhase.Failed && job.retry != null -> StoreAction.RETRY
        job != null && phase?.finished == false -> when {
            job.cancel != null -> StoreAction.CANCEL
            phase == InstallPhase.ReadyToInstall && job.retry != null -> StoreAction.OPEN_INSTALLER
            phase == InstallPhase.WaitingForYou -> StoreAction.WAITING
            else -> StoreAction.INSTALLING
        }
        have == null -> StoreAction.INSTALL
        have < version -> StoreAction.UPDATE
        else -> StoreAction.OPEN
    }
}

/** The short confirmation before Android's install screen: name, version, size, new install or update. Not while driving. */
@Composable
private fun ApkConfirm(p: ApkFile.Picked, driving: Boolean, busy: Boolean, install: () -> Unit, cancel: () -> Unit) {
    val kind = ApkFile.kind(p.installed?.first, p.info.versionCode)
    Column(Modifier.fillMaxWidth().padding(top = 10.dp).background(NovaColors.Panel, rounded(18.dp)).padding(14.dp)) {
        Text(p.info.label, fontSize = NovaType.Body, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull(p.info.pkg, p.fileName).joinToString(" · "), color = NovaColors.Muted, fontSize = NovaType.Secondary,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(ApkFile.summary(p.info, p.installed?.first, p.installed?.second, p.parts), color = NovaColors.Muted, fontSize = NovaType.Secondary,
            modifier = Modifier.padding(top = 4.dp))
        p.note?.let { Text(it, color = NovaColors.Warn, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 4.dp)) }
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(enabled = !driving && !busy, onClick = install) { Text(ApkFile.actionText(kind)) }
            Spacer(Modifier.width(8.dp))
            SecondButton(onClick = cancel) { Text("Cancel") }
            if (driving) Text("Not while driving", color = NovaColors.Warn, fontSize = NovaType.Label, modifier = Modifier.padding(start = 10.dp))
        }
    }
}

private const val FENNEC = "org.mozilla.fennec_fdroid"
/**
 * Prime Video on the ICC: Amazon's website full screen, like the app, in Driftwood's player (default) or Firefox's
 * web app (ui/PrimeLaunch.kt, media/PrimeVideo.kt). The app itself can't be used: the newest version that runs here
 * (3.0.74, the last universal build for Android 8.1; the car is x86 with no ARM translation) makes you update before
 * it plays, and every newer one is ARM-only or needs Android 10 (its automotive player).
 */
@Composable
private fun PrimeVideoTile(fennecRow: Row?, busy: String?, installed: Map<String, Long>, install: (Row) -> Unit, say: (String) -> Unit) {
    val context = LocalContext.current
    val firefox = org.oceanlive.nova.media.PrimeVideo.FIREFOX_PACKAGES.any { it in installed }
    var engine by remember { mutableStateOf(PrimeLaunch.engine(context)) }
    OnResume { engine = PrimeLaunch.engine(context) }
    val inFirefox = engine == org.oceanlive.nova.media.PrimeVideo.Engine.FIREFOX
    val siteIcon = org.oceanlive.nova.media.rememberPrimeIcon()
    Row(Modifier.fillMaxWidth().padding(top = 10.dp).background(NovaColors.Panel, rounded(18.dp)).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (siteIcon != null) {
            androidx.compose.foundation.Image(siteIcon, contentDescription = null,
                modifier = Modifier.size(44.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp)))
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text("Prime Video", fontSize = NovaType.Body, fontWeight = FontWeight.SemiBold)
            Text(when {
                "com.amazon.avod.thirdpartyclient" in installed ->
                    "Uninstall the old Prime Video app first: it only asks to update. Then watch here."
                inFirefox && !firefox -> "Plays in Firefox's Prime Video app (installs Firefox first). Plays in Park."
                inFirefox -> "Plays full screen in Firefox's Prime Video app. Plays in Park."
                else -> "Plays full screen in Driftwood's player, like the app. Plays in Park."
            }, color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
        SecondButton(onClick = {
            engine = if (inFirefox) org.oceanlive.nova.media.PrimeVideo.Engine.DRIFTWOOD else org.oceanlive.nova.media.PrimeVideo.Engine.FIREFOX
            PrimeLaunch.setEngine(context, engine)
        }) { Text(if (inFirefox) "Use Driftwood" else "Use Firefox") }
        Spacer(Modifier.width(8.dp))
        Button(enabled = busy == null && (!inFirefox || firefox || fennecRow != null), onClick = {
            if (inFirefox && !firefox) fennecRow?.let(install)
            else PrimeLaunch.open(context)?.let(say)
        }) { Text(if (inFirefox && !firefox) "Get Firefox" else "Watch") }
    }
}

/** Whether a Store job holds the other rows (downloading or installing); one waiting on Android's screen doesn't. */
private fun storeBusy(p: InstallPhase): Boolean =
    p == InstallPhase.Queued || p == InstallPhase.Checking || p is InstallPhase.Downloading ||
        p == InstallPhase.Verifying || p == InstallPhase.Installing
