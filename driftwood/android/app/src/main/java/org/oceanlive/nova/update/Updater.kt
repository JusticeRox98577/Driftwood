package org.oceanlive.nova.update

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.SystemClock
import android.os.UpdateEngine
import android.os.UpdateEngineCallback
import android.util.Log
import org.json.JSONObject
import org.oceanlive.nova.BuildConfigInfo
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Prefs
import org.oceanlive.nova.icc.CoastPlayInstall
import org.oceanlive.nova.icc.CoastPlayInstall.Supplier
import org.oceanlive.nova.icc.CoastPlaySwap
import org.oceanlive.nova.icc.CoastPlayUpdateAsk
import org.oceanlive.nova.icc.CoastPlayUpdateNow
import org.oceanlive.nova.link.Flasher
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Msg
import org.oceanlive.nova.link.NovaState
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/** One release offered by hardware.oceanlive.org (GET /api/updates). */
data class Release(
    val target: String, val id: Long, val version: Long, val label: String, val size: Long, val sha256: String,
    val url: String, val payloadOffset: Long? = null, val payloadSize: Long? = null, val headers: List<String> = emptyList(),
    /** A followed link (a companion app's "newest build" download): checked by Nova itself, see CoastPlayInstall. */
    val follow: Boolean = false, val signer: String = "", val followKey: String = "",
) {
    companion object {
        fun parse(json: String, base: String): Release? {
            val u = JSONObject(json).optJSONObject("update") ?: return null
            val p = u.optJSONObject("payload")
            val h = p?.optJSONArray("headers")
            return Release(
                u.getString("target"), u.getLong("id"), u.getLong("version"), u.optString("label"), u.getLong("size"),
                u.optString("sha256"), u.getString("url").let { if (it.startsWith("https://")) it else base + it },
                p?.getLong("offset"), p?.getLong("size"), (0 until (h?.length() ?: 0)).map { h!!.getString(it) },
                u.optBoolean("follow"), u.optString("signer"),
            )
        }
    }
}

/**
 * Over-the-air updates for everything on the box (docs/updates.md, "Self-updates"):
 *   supervisor and video card firmware: signed .nova images, flashed over the Nova link (link/Flasher.kt);
 *   the Nova app itself: an APK, installed with PackageInstaller;
 *   Android: an A/B OTA streamed by update_engine; it takes effect at the next start of the box.
 * Checks every 6 hours. Firmware and the app install only in Park; a developer's firmware is never
 * replaced automatically.
 */
/**
 * [role]: which Updater of the process this is, for what it keeps across a restart ([nextCheckKey]): the ICC runs two,
 * AppUpdates' ("app": the Nova app and CoastPlay, see [tickApp]) and NovaService's ("box": the box firmware, see [tick]).
 */
class Updater(private val context: Context, private val role: String = "box", private val flash: (target: Int, image: ByteArray) -> Unit) {
    /** Checks, downloads, APK parsing and installs: below the UI's priority (the head unit's CPU is weak). */
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "Updater").apply { priority = Thread.NORM_PRIORITY - 2 } }
    private val prefs = Prefs(context)
    /** This car's id for the owner's channel ([deviceHash]); "" in every build but the owner's test build. Never logged. */
    private val device: String by lazy { ownDeviceHash(context) }
    /** Every extra header for a request to [url] for [target]; the Library ID only while Beta updates are on. */
    private fun headersFor(target: String, url: String): Map<String, String> = privateHeaders(target, url, OWNER_KEY, device) +
        libraryHeaders(target, url, if (prefs.channel == "beta") org.oceanlive.nova.icc.AppLibrary.id(context) else "")
    private val dir = File(context.filesDir, "updates").apply { mkdirs() }
    /** When the next check is due (elapsedRealtime; 0 = at the next tick). Set from each check's outcome: 6 h after a
     *  good one, sooner after a failure or a cancel (see [nextCheckDelay]). */
    @Volatile private var nextCheckAt = 0L
    /** Checks that failed in a row (for the back-off). */
    @Volatile private var checkFailures = 0
    /** The owner asked for a check ("Check for updates now", Retry): it runs even with automatic updates off. */
    @Volatile private var checkAsked = false
    /** The download running now, so a Cancel can stop it at once (not after the next read times out). */
    @Volatile private var activeConn: HttpURLConnection? = null
    /** Downloads that wait to install, by target. Every Updater of the process records its files in [heldFiles], so
     *  the start-up clean-up of orphaned followed downloads never takes one another Updater still has. */
    @Volatile private var ready: Map<String, Pair<Release, File>> = emptyMap()
    private val readyLock = Any()

    /**
     * Records (or, with null, forgets) [target]'s waiting download. One target at a time: a check runs for minutes while
     * the link thread installs, and one that wrote back all it had read at its start brought finished updates back.
     */
    private fun setReady(target: String, entry: Pair<Release, File>?) = synchronized(readyLock) {
        val before = ready[target]
        if (entry != null) heldFiles.add(entry.second.path)
        ready = if (entry == null) ready - target else ready + (target to entry)
        if (before != null && before.second.path != entry?.second?.path) heldFiles.remove(before.second.path)
    }

    /** Failed installs in a row by target, and when the next try may start (see [mayTry]). */
    private class Tries(val release: Long, val failures: Int, val notBefore: Long)
    private val tries = java.util.concurrent.ConcurrentHashMap<String, Tries>()

    /** Whether [target]'s release [release] may be installed now: not within the wait after a failure, unless it's another release. */
    private fun mayTry(target: String, release: Long, now: Long): Boolean =
        tries[target]?.let { it.release != release || now >= it.notBefore } ?: true

    /** Counts a failed install of [release] on [target]; returns the wait before the next try. */
    private fun installFailed(target: String, release: Long): Long {
        val n = (tries[target]?.takeIf { it.release == release }?.failures ?: 0) + 1
        val wait = installRetryDelay(n)
        tries[target] = Tries(release, n, SystemClock.elapsedRealtime() + wait)
        return wait
    }
    @Volatile private var busy: String? = null
    @Volatile private var androidStarted = false
    @Volatile private var coastNotBefore = 0L
    /** After an Install screen was opened (declined, abandoned), the next one waits [APP_RETRY_MS]. */
    @Volatile private var promptNotBefore = 0L
    /** Settings, "Install CoastPlay now" / "Update CoastPlay now": deal with CoastPlay right away, even with automatic updates off. */
    @Volatile private var coastNow = false
    /** CoastPlay's install screen was opened since Driftwood started: a first install isn't offered by itself again (CoastPlayInstall.mayOffer). */
    @Volatile private var coastOffered = false
    /** The version of the installed CoastPlay that answered it can't update itself (-1: none): this Updater downloads its updates. */
    @Volatile private var coastOld = -1L
    /** The last look for a session in an old CoastPlay ([lookForSession]): when it ended (elapsedRealtime, 0: none that counts), and its answer. */
    @Volatile private var sessionAt = 0L
    @Volatile private var sessionBusy = false
    @Volatile private var sessionLooking = false
    /** The target whose download the owner cancelled on the progress card (the download loop stops on it). */
    @Volatile private var cancelDownload: String? = null
    /** Run after a Retry on the progress card (AppUpdates: a tick right away instead of within the minute). */
    @Volatile var onRetry: (() -> Unit)? = null
    /** Run when a CoastPlay download is ready to be dealt with, or the look for its session ended (AppUpdates: a tick right away). */
    @Volatile var onTick: (() -> Unit)? = null
    /**
     * The owner tapped Install on a "Update ready – tap to install" card of the Nova app: the next tick opens it. Only
     * for [TAP_FRESH_MS]: a tap whose install couldn't start then (the car moved off) doesn't make a later automatic
     * install open over another app.
     */
    @Volatile private var appTappedAt = 0L
    private val appTapped: Boolean get() = appTappedAt > 0 && SystemClock.elapsedRealtime() - appTappedAt < TAP_FRESH_MS
    /** The release whose ready card was made here (so a card the owner hid isn't brought back every minute). */
    @Volatile private var readyCardFor: Map<String, Long> = emptyMap()

    init {
        announceUpdated()
        val wall = System.currentTimeMillis()
        io.execute { runCatching { cleanUp(wall) } }         // before the first check; off the thread that starts Nova
        // the next check as this Updater's last one set it, across a restart (each restart used to check, and download, again)
        val np = context.getSharedPreferences("nova", Context.MODE_PRIVATE)
        restoredCheckAt(np.getLong(nextCheckKey(role), 0), wall, SystemClock.elapsedRealtime())?.let { nextCheckAt = it }
        np.edit().remove(LEGACY_NEXT_CHECK_WALL).apply()     // one key for both Updaters: each took on the other's schedule
        // settings of the removed quiet (ADB) install route: every update now opens Android's Install screen in Park
        context.getSharedPreferences("nova", Context.MODE_PRIVATE).edit()
            .remove("updateWhileDriving").remove("novaSilentFails").remove("novaSilentFailsFor").remove("novaSilentWhy").apply()
    }

    /** Deletes what a restart left in the updates folder. */
    private fun cleanUp(wall: Long) {
        // a download stopped by a restart (or a Nova update) left its part behind; nothing resumes it
        // (only old ones: the other Updater on the ICC, AppUpdates or NovaService's, may be writing one right now)
        dir.listFiles()?.filter { stalePart(it.name, wall - it.lastModified()) }?.forEach { it.delete() }
        // followed downloads (CoastPlay's newest build, up to 300 MB each) only live in memory: one from before a
        // restart is never installed and was never deleted (a new name each time, so they piled up)
        // (but not the one saved as waiting for Park: the next check takes it up again, see CoastPlayInstall.fetchFollowed;
        // with another build of CoastPlay there no check looks at it, so it goes too)
        val kept = if (coastSupplier() == Supplier.NOBODY) emptySet()
            else org.oceanlive.nova.icc.CoastPlayInstall.keptFollowFiles(context)
        dir.listFiles()?.filter { orphanFollowed(it.name, wall - it.lastModified(), it.path in heldFiles || it.name in kept) }?.forEach { it.delete() }
    }

    /** Call from the link thread every few seconds with the latest state. */
    fun tick(state: NovaState, flashing: Boolean, nrf: NovaState = NovaState()) {
        val looking = checkAsked
        if (!prefs.autoUpdate && !looking) { dropWaiting(ready.keys); return }   // turned off after a download: its card would wait forever
        val now = SystemClock.elapsedRealtime()
        if (looking && !state.linkUp) {
            // a Retry or "Check now" with the box away: its "Checking…" card says so instead of waiting forever
            checkAsked = false
            endAskedChecks("Can't check now: Driftwood's box isn't connected")
        }
        if (state.linkUp && now >= nextCheckAt) {
            nextCheckAt = now + CHECK_MS                     // until this check says when the next one is
            val have = installed(state, nrf)
            // with automatic updates off, an asked check only looks (nothing is downloaded)
            val lookOnly = if (prefs.autoUpdate) emptySet() else have.keys
            io.execute {
                val results = check(have, lookOnly)
                checkAsked = false
                val delay = scheduleNext(results)
                boxCheckStatus(results.values, delay)?.let { status(it) }
            }
        }
        if (!prefs.autoUpdate) { dropWaiting(ready.keys); return }
        if (flashing || busy != null) return
        // the progress cards of what's downloaded but held by the Park rule (only cards that are there: none is made here)
        // (only with a known gear: an unknown one isn't "not in Park")
        // (never over a card that's doing something: a newer download, Android's install screen)
        if (state.vehicle?.let { it.gear != Gear.P } == true) for (k in ready.keys) if (!k.startsWith("coastplay")) {
            val id = installJobFor(k).id
            if (parkWaitApplies(InstallCenter.job(id)?.phase, held.containsKey(id))) InstallCenter.phase(id, InstallPhase.WaitingForPark())
        }
        // what failed a short while ago waits its turn, and doesn't hold the others up
        val waiting = ready
        val decision = Policy.next(waiting.filter { (k, v) -> mayTry(k, v.first.id, now) }.keys, state, nrf)
        val (rel, file) = waiting[decision ?: return] ?: return
        when (decision) {
            "supervisor", "card", "nrf-light", "nrf-nova" -> {
                val image = try { file.readBytes() } catch (e: Exception) { lost(decision, rel, e); return }
                busy = decision
                status("Installing ${name(decision)} ${rel.label}…")
                begin(decision, rel, retry = retryFor(decision)).installing()
                flash(targetOf(decision), image)
            }
            "app" -> {
                if (now < promptNotBefore && !appTapped) return      // declined or failed a short while ago
                // never Android's install screen over another app by itself: a card to tap instead
                if (!NovaFront.mayOpenInstaller(appTapped, NovaFront.now(context))) { holdForTap("app", rel); return }
                appTappedAt = 0L
                promptNotBefore = now + APP_RETRY_MS
                busy = decision; io.execute { installReady(decision, auto = true, decidedAt = now) }
            }
        }
    }

    /**
     * Runs on [io], maybe after a check that was still going: installs the Nova app download that waits now, not the one
     * the tick saw. [decidedAt]: when the tick decided it (gear, speed, what's in front). A check can take minutes and the
     * car may drive by then, so an old decision isn't carried out: the next tick decides again.
     */
    private fun installReady(target: String, auto: Boolean, decidedAt: Long) {
        if (!decisionHolds(decidedAt, SystemClock.elapsedRealtime())) {
            promptNotBefore = 0L                                  // no install screen was opened: no wait before the next one
            busy = null
            onTick?.invoke()
            return
        }
        val (rel, file) = ready[target]?.takeIf { it.second.exists() } ?: run {
            busy = null
            promptNotBefore = 0L
            ready[target]?.let { lost(target, it.first, null) }
            return
        }
        installApk(rel, file, auto)
    }

    /** [target]'s download can't be read any more: forgotten, said on its card, and fetched again by a check right away. */
    private fun lost(target: String, rel: Release, e: Exception?) {
        Log.w(TAG, "the download for $target is gone", e)
        setReady(target, null)
        begin(target, rel, retry = retryFor(target)).fail("The download is gone. Driftwood fetches it again")
        nextCheckAt = 0
    }

    /**
     * Boxes without Nova hardware (the Ocean's ICC): only the Nova app itself, from this build's own
     * release target (R.string.update_app_target). [gear]: the car's gear (null: no car data yet); [speedCentiKmh]: its
     * speed (null: unknown). Android's Install screen opens unless the car is known to be driving (the owner taps
     * Install), see [appInstallWay]. [asked]: the owner just tapped Retry on the card. Call every minute or so.
     */
    fun tickApp(gear: Gear?, asked: Boolean = false, speedCentiKmh: Int? = null) {
        val manual = coastNow
        val looking = checkAsked
        if (!prefs.autoUpdate && !manual && !looking) { dropIdle(ready.keys); return }   // turned off after a download
        val target = context.getString(org.oceanlive.nova.R.string.update_app_target)
        val coast = org.oceanlive.nova.icc.CoastPlayInstall.target(target)
        val withCoast = org.oceanlive.nova.icc.CoastPlayInstall.enabled(context)
        val coastBy = if (withCoast) coastSupplier() else Supplier.NOBODY
        val now = SystemClock.elapsedRealtime()
        // a CoastPlay download that isn't for this car any more goes ("Install CoastPlay" off, it is installed by now, or
        // the CoastPlay there updates itself), before a check could take it up again. `ready` changes on the io thread only
        val coastHad = ready[coast]
        val coastGot = coastHad?.takeIf { (r, _) -> CoastPlayInstall.keepsDownload(coastBy, r.version, CoastPlayInstall.installedVersion(context.packageManager)) }
        if (coastHad != null && coastGot == null && busy == null)
            io.execute { if (ready[coast] === coastHad) { dropWaiting(listOf(coast)); setReady(coast, null); coastHad.second.delete() } }
        if (now >= nextCheckAt) {
            nextCheckAt = now + CHECK_MS                     // until this check says when the next one is
            // CoastPlay: downloaded when it isn't installed (its first install) and for a CoastPlay that can't update
            // itself, both the public stable build; any other one updates itself on the track chosen in CoastPlay, and
            // this check only asks it to look (CoastPlayUpdateAsk). Another build of CoastPlay is left alone. With
            // automatic updates off, "Install CoastPlay now" / "Update CoastPlay now" deals only with CoastPlay, and
            // "Check for updates now" only looks whether there's a newer Nova app.
            val auto = prefs.autoUpdate
            val pm = context.packageManager
            val coastLoads = auto || manual
            val have = mutableMapOf<String, Long>()
            if (auto || looking) have[target] = BuildConfigInfo.versionCode(context)
            if (coastLoads && (coastBy == Supplier.NOVA_FIRST || coastBy == Supplier.NOVA_UPDATE)) have[coast] = CoastPlayInstall.installedVersion(pm)
            val askPkg = if (coastBy == Supplier.COASTPLAY && (coastLoads || looking)) CoastPlaySwap.installed(pm) else null
            val lookOnly = if (auto) emptySet() else setOf(target)
            io.execute {
                val results = LinkedHashMap(check(have, lookOnly))
                // (after the Nova app's own check: a CoastPlay that is slow to answer never holds that up)
                val coastLine = if (askPkg != null) askCoast(askPkg, coast, coastLoads, results)
                    else if (coastBy == Supplier.NOVA_UPDATE && !coastLoads) CoastPlayUpdateAsk.statusLine(null) else null
                checkAsked = false
                val delay = scheduleNext(results)
                when {
                    manual && coastLine != null -> {
                        coastNow = false
                        status(coastLine)
                        installJobFor(coast).id.let { if (InstallCenter.job(it)?.phase == InstallPhase.Checking) InstallCenter.fail(it, coastLine, retryFor(coast)) }
                    }
                    manual && ready[coast] == null -> {
                        coastNow = false
                        status(coastCheckStatus(results[coast]))
                    }
                    manual -> onTick?.invoke()   // ready: the install below says what happens
                    // every check ends in a clear line: up to date, downloaded (and how it installs), failed or cancelled
                    // (and when Nova tries again); never "Checking…" left over
                    else -> status(afterCheckStatus(results[target], results[coast], delay, coastLine,
                        coastUpdate = coastSupplier() != Supplier.NOVA_FIRST))
                }
            }
        }
        if (busy != null) return
        // CoastPlay's install (CoastPlayInstall.step): never while the car is known to be driving, nor over a CoastPlay in
        // use. "Install CoastPlay now" / "Update CoastPlay now" opens Android's install screen as soon as that allows it, by
        // itself Driftwood only with Driftwood in front and not again and again (CoastPlayInstall.mayOffer); the download
        // is kept for the button. The Nova app goes first when both are ready. An installer that didn't open waits [COAST_RETRY_MS].
        // the Nova app's next step, and whether it can start now (a declined Install screen waits before the next one)
        val appRel = ready[target]
        val tapped = asked || appTapped
        val step = appRel?.let { appInstallWay(gear, tapped, speedCentiKmh) }
        val novaFront = NovaFront.now(context)
        val appDue = prefs.autoUpdate && step == AppInstallStep.PROMPT && now >= promptNotBefore &&
            NovaFront.mayOpenInstaller(tapped, novaFront)
        // due, but another app is in front: its card says "Update ready – tap to install" (whatever CoastPlay does next)
        if (appRel != null && prefs.autoUpdate && step == AppInstallStep.PROMPT && now >= promptNotBefore && !appDue) holdForTap(target, appRel.first)
        // (the Nova app goes first only while it has a real chance now)
        val coastReady = if (!appDue && now >= coastNotBefore) coastGot else null
        val coastUpdate = coastBy == Supplier.NOVA_UPDATE
        var coastWait = CoastPlayInstall.IN_USE
        var coastStep = coastReady?.let { (r, _) ->
            val mayOffer = prefs.autoUpdate && CoastPlayInstall.mayOffer(coastUpdate, r.version, CoastPlayInstall.offeredVersion(context, coast),
                coastOffered, System.currentTimeMillis(), CoastPlayInstall.offeredAt(context, coast))
            val inUse = coastUpdate && org.oceanlive.nova.icc.BackButtonService.let { CoastPlayInstall.inUse(it.frontPackage, novaFront, it.coastActive()) }
            CoastPlayInstall.step(manual, mayOffer, gear, speedCentiKmh, novaFront, inUse)
        }
        // a CarPlay or Android Auto session (a call, directions) in an old CoastPlay behind Driftwood: the install would end
        // it. Looked for last, on its own thread (several ADB calls), after a tap too: that one stays valid while it waits
        if (coastStep == CoastPlayInstall.Step.OPEN && coastUpdate && org.oceanlive.nova.Platform.isIcc(context)) {
            val session = sessionVerdict(now) ?: run { lookForSession(); return }
            sessionAt = 0L                                         // used: the next one looks again
            if (session) {
                coastNotBefore = now + SESSION_RETRY_MS
                coastStep = CoastPlayInstall.Step.WAIT_CLOSED
                coastWait = CoastPlayInstall.SESSION_WAIT
                if (manual) status(coastWait)
            }
        }
        when (coastStep) {
            // only the button installs it now: no card that waits for nothing
            CoastPlayInstall.Step.KEEP -> dropIdle(listOf(coast))
            CoastPlayInstall.Step.WAIT_PARK, CoastPlayInstall.Step.WAIT_CLOSED -> installJobFor(coast).id.let { id ->
                val why = if (coastStep == CoastPlayInstall.Step.WAIT_CLOSED) coastWait else ""
                if (parkWaitApplies(InstallCenter.job(id)?.phase, held.containsKey(id))) InstallCenter.phase(id, InstallPhase.WaitingForPark(why))
            }
            org.oceanlive.nova.icc.CoastPlayInstall.Step.CARD -> { holdForTap(coast, coastReady!!.first); return }
            else -> {}
        }
        if (coastReady != null && coastStep == org.oceanlive.nova.icc.CoastPlayInstall.Step.OPEN) {
            val (rel, file) = coastReady
            busy = coast
            io.execute {
                // waited behind a long check: the car may drive by now, so the next tick decides again (see installReady)
                if (!decisionHolds(now, SystemClock.elapsedRealtime())) { busy = null; onTick?.invoke(); return@execute }
                // a newer build was downloaded meanwhile: a new tick takes that one (a tap still counts)
                if (ready[coast]?.second != file) { busy = null; onTick?.invoke(); return@execute }
                var keep = false
                var keepFile = false
                var job: InstallBoard.Handle? = null
                try {
                    if (!file.exists() || !org.oceanlive.nova.icc.CoastPlayInstall.enabled(context)) return@execute
                    status("Installing CoastPlay ${rel.label}…")
                    job = begin(coast, rel, retry = retryFor(coast)).also { it.installing() }
                    val since = System.currentTimeMillis()
                    when (val r = org.oceanlive.nova.icc.CoastPlayInstall.install(context, file, rel, auto = !manual)) {
                        is org.oceanlive.nova.icc.CoastPlayInstall.Outcome.Done -> { status("CoastPlay ${rel.label} installed"); job.done() }
                        is org.oceanlive.nova.icc.CoastPlayInstall.Outcome.Asked -> {
                            status("CoastPlay ${rel.label}: tap Install on the screen Android shows")
                            // the screen may still be held for the owner's tap and lost to another install: a Retry then
                            // finds the file here (checkOne); the check after the install deletes it
                            keepFile = !manual && !rel.follow
                            // InstallResult reports the answer to the same card (and may already have held Android's
                            // screen on it, "tap to install", when another app came to the front: that card stays)
                            job.waitingForYou()
                            // ... or this does, when the screen is left with Home (8.1 sends no answer then)
                            org.oceanlive.nova.icc.AppInstaller.followAndroid(context, r.pkg, job, since)
                            keep = true                          // for "Install CoastPlay now", until CoastPlay is there
                            coastOffered = true
                        }
                        is org.oceanlive.nova.icc.CoastPlayInstall.Outcome.Later -> {
                            keep = true
                            coastNotBefore = SystemClock.elapsedRealtime() + COAST_RETRY_MS
                            // on CoastPlay's card; the general Updates line only when the owner asked
                            if (manual) status("CoastPlay update waits: ${r.why}")
                            job.fail(r.why)
                        }
                        is org.oceanlive.nova.icc.CoastPlayInstall.Outcome.Refused -> {
                            status("CoastPlay didn't install: ${r.why}")
                            failFinal(coast, rel, r.why)         // remembered: a Retry would refuse it again
                        }
                    }
                } catch (e: Exception) {
                    status("CoastPlay didn't install: ${e.message}")   // dropped: the next check fetches it again
                    (job ?: begin(coast, rel)).fail(e.message ?: e.javaClass.simpleName, retryFor(coast))
                } finally {
                    if (!keep && ready[coast]?.second == file) { setReady(coast, null); if (!keepFile) file.delete() }
                    coastNow = false                         // the tap was dealt with; a later try is an automatic one
                    busy = null
                }
            }
            return
        }
        val novaJob = installJobFor(target).id
        if (!prefs.autoUpdate) {
            // turned off after a download: its card would wait forever
            InstallCenter.job(novaJob)?.takeIf { !it.phase.finished && ready[target] != null }?.let { InstallCenter.dismiss(novaJob) }
            return
        }
        val rel = appRel?.first ?: return
        when (step) {
            AppInstallStep.WAIT_PARK -> {
                // the card says what it waits for (not over one that's doing something, nor over a failure's reason,
                // nor over the "Checking…" of a check the owner asked for: its own result comes first)
                val phase = InstallCenter.job(novaJob)?.phase
                if (parkWaitApplies(phase, held.containsKey(novaJob)) && !(phase == InstallPhase.Checking && checkAsked)) {
                    // only while a drive gear or a speed is actually read: it ends when the car stops in Park
                    InstallCenter.phase(novaJob, InstallPhase.WaitingForPark(waitParkReason(step)))
                }
                return
            }
            else -> {}
        }
        if (step == AppInstallStep.PROMPT && !NovaFront.mayOpenInstaller(tapped, novaFront)) {
            // downloaded and due, but another app is in front: a card to tap, never the install screen over that app
            if (now >= promptNotBefore) holdForTap(target, rel)
            return
        }
        if (!appDue) return
        if (step == AppInstallStep.PROMPT) promptNotBefore = now + APP_RETRY_MS   // a declined screen isn't reopened every minute
        appTappedAt = 0L
        busy = target
        io.execute { installReady(target, auto = !tapped, decidedAt = now) }
    }

    /** Who brings CoastPlay's next build to this car (CoastPlayInstall.supplier). */
    private fun coastSupplier(): Supplier {
        val pm = context.packageManager
        val pkg = CoastPlaySwap.installed(pm)
        val old = pkg != null && (!CoastPlayUpdateAsk.hasProvider(pm, pkg) ||
            CoastPlayInstall.installedVersion(pm) == coastOld)
        return CoastPlayInstall.supplier(CoastPlaySwap.present(pm), pkg, old, CoastPlayInstall.hidden(pm))
    }

    /**
     * On [io]: asks the installed CoastPlay [pkg] to check for its update and returns its status line. For one that is too
     * old to be asked, Nova checks and downloads its update itself, as 2.3.2 did (into [results], with [load]): null then.
     */
    private fun askCoast(pkg: String, coast: String, load: Boolean, results: MutableMap<String, CheckResult>): String? {
        val answer = CoastPlayUpdateAsk.ask(context, pkg)
        if (answer.status != null) {                      // it updates itself: a build downloaded for it before is of no use
            CoastPlayInstall.forgetWaiting(context, coast)
            leftovers(coast, null)
        }
        if (!answer.old) return answer.line
        val installed = CoastPlayInstall.installedVersion(context.packageManager)
        coastOld = installed
        if (coastSupplier() != Supplier.NOVA_UPDATE)      // a test build that doesn't know the method
            return CoastPlayUpdateAsk.statusLine("")
        if (!load) return answer.line
        results += check(mapOf(coast to installed))
        return null
    }

    /** [dropWaiting] for downloads the tick doesn't install by itself, but not the way to a held install screen ([keepsHeldCard]). */
    private fun dropIdle(targets: Collection<String>) =
        dropWaiting(targets.filterNot { keepsHeldCard(it, held.containsKey(installJobFor(it).id), CoastPlayInstall.enabled(context)) })

    /**
     * An automatic install held because Nova isn't in front: its card says "Update ready – tap to install" (made once
     * per release when it isn't there; one the owner hid stays hidden), and the tap opens Android's install screen.
     */
    private fun holdForTap(target: String, rel: Release) {
        val id = installJobFor(target).id
        if (InstallCenter.job(id) == null) {
            if (readyCardFor[target] == rel.id) return
            begin(target, rel)
        }
        readyCardFor = readyCardFor + (target to rel.id)
        val phase = InstallCenter.job(id)?.phase
        if (phase == null || parkWaitApplies(phase) || phase == InstallPhase.ReadyToInstall) InstallCenter.ready(id, tapInstall(target))
    }

    /** The ready card's Install: open Android's install screen now (the owner is here), skipping the retry waits. */
    private fun tapInstall(target: String): () -> Unit = tapActions.getOrPut(target) {
        {
            tries.remove(target)
            if (target.startsWith("coastplay")) { coastNow = true; coastNotBefore = 0 }
            else { appTappedAt = SystemClock.elapsedRealtime(); promptNotBefore = 0 }
            onRetry?.invoke()
        }
    }
    private val tapActions = java.util.concurrent.ConcurrentHashMap<String, () -> Unit>()

    /** The answer of the last look for a session, null when there is none from the last [SESSION_FRESH_MS]. */
    private fun sessionVerdict(now: Long): Boolean? = if (sessionAt > 0 && now - sessionAt < SESSION_FRESH_MS) sessionBusy else null

    /** Looks for a session in the installed CoastPlay on its own thread (never the install thread, nor this tick); [onTick] runs when it ends. */
    private fun lookForSession() {
        if (sessionLooking) return
        sessionLooking = true
        kotlin.concurrent.thread(name = "nova-coast-session", isDaemon = true) {
            try {
                sessionBusy = runCatching { CoastPlayInstall.sessionBlocks(context) }.getOrDefault(false)
                sessionAt = SystemClock.elapsedRealtime()
            } finally {
                sessionLooking = false
            }
            onTick?.invoke()
        }
    }

    /** Sets when the next check runs from [results] (and counts failures in a row); returns the wait. */
    private fun scheduleNext(results: Map<String, CheckResult>): Long {
        checkFailures = if (results.values.any { it is CheckResult.Failed }) checkFailures + 1 else 0
        val delay = nextCheckDelay(results.values, checkFailures)
        nextCheckAt = SystemClock.elapsedRealtime() + delay
        // kept for a restart (this Updater's own key), but only with nothing waiting to install in any Updater of the
        // process: after a restart a waiting download must be picked up again soon, not hours later
        runCatching {
            context.getSharedPreferences("nova", Context.MODE_PRIVATE).edit()
                .putLong(nextCheckKey(role), keptNextCheck(ready.isNotEmpty() || heldFiles.isNotEmpty(), System.currentTimeMillis(), delay)).apply()
        }
        return delay
    }

    /**
     * Settings, "Check for updates now": the next tick checks the server, also with automatic updates off (then it only
     * says whether there's a newer Nova app), and an install that waits its retry time is tried again now.
     */
    fun checkNow() {
        nextCheckAt = 0
        checkAsked = true
        promptNotBefore = 0
        tries.clear()
        // a card that's downloading or installing keeps its bar and Cancel: the check runs after it
        if (mayShowChecking(InstallCenter.job(installJobFor("app").id)?.phase)) {
            status("Checking for updates…")
            checking("app")
        } else status("Checking for updates after the current download or install…")
    }

    /**
     * Settings, "Install CoastPlay now" / "Update CoastPlay now": turns CoastPlay on and checks now. With no CoastPlay
     * installed, or one that can't update itself, Nova downloads the stable build and installs it in Park (skipping the
     * retry wait); any other CoastPlay updates itself and its card shows how far it is (CoastPlayUpdateNow). Another build
     * of CoastPlay can't be replaced: the card says why.
     */
    fun installCoastPlayNow() {
        CoastPlayInstall.setEnabled(context, true)
        CoastPlayInstall.forgetBeta(context)
        when (coastSupplier()) {
            Supplier.COASTPLAY ->
                CoastPlaySwap.installed(context.packageManager)?.let { pkg ->
                    CoastPlayUpdateNow.start(context, pkg, ::status) {
                        coastOld = CoastPlayInstall.installedVersion(context.packageManager)
                        fetchCoastNow()
                        onTick?.invoke()
                    }
                }
            Supplier.NOBODY -> {
                val why = if (CoastPlayInstall.hidden(context.packageManager)) CoastPlayInstall.HIDDEN else CoastPlayInstall.OTHER_BUILD
                status(why)
                failFinal("coastplay", null, why)
            }
            else -> fetchCoastNow()
        }
    }

    /** The next tick downloads CoastPlay's stable build and installs it (CoastPlayInstall.step), whatever automatic updates say. */
    private fun fetchCoastNow() {
        coastNow = true
        coastNotBefore = 0
        nextCheckAt = 0
        status("Downloading CoastPlay…")
        checking("coastplay")
    }

    /** NovaService calls this when a firmware update ends. */
    fun flashed(target: Int, ok: Boolean, why: String) {
        val key = busy ?: when (target) { Msg.TARGET_SUPERVISOR -> "supervisor"; Msg.TARGET_CARD -> "card"; else -> "nrf" }
        busy = null
        val id = installJobFor(key).id
        if (ok) {
            tries.remove(key)
            val old = ready[key]?.second
            setReady(key, null)
            old?.delete()
            status("${name(key)} updated")
            InstallCenter.done(id)
        } else {
            // not right away: each try restarts the chip (the factory picture flickers) and wears its flash
            val wait = installFailed(key, ready[key]?.first?.id ?: 0)
            // a look at the server before that: the release may be replaced, or known by now to be there already
            nextCheckAt = minOf(nextCheckAt, SystemClock.elapsedRealtime() + wait / 2)
            status("${name(key)} update failed: $why. Trying again in ${waitText(wait)}.")
            InstallCenter.fail(id, "$why. Trying again in ${waitText(wait)}", retryFor(key))
        }
    }

    private fun targetOf(key: String) = when (key) {
        "supervisor" -> Msg.TARGET_SUPERVISOR
        "card" -> Msg.TARGET_CARD
        else -> Msg.TARGET_NRF
    }

    /** What's on the box now, per target (0 = no working firmware: always offer). A chip whose version isn't known is left out. */
    private fun installed(s: NovaState, nrf: NovaState): Map<String, Long> {
        val m = HashMap<String, Long>()
        s.bootHello?.takeIf { !it.developerFirmware }?.let { m["supervisor"] = if (it.firmwareValid) it.firmwareVersion else 0 }
        s.cardBootHello?.takeIf { !it.developerFirmware }?.let { m["card"] = if (it.firmwareValid) it.firmwareVersion else 0 }
        m["app"] = BuildConfigInfo.versionCode(context)
        m["android"] = Build.TIME / 1000
        // nRF9151 (SuperNova): the SuperNova build of the Nova firmware
        NrfLine.of(prefs.product)?.let { line -> nrfVersion(nrf)?.let { m["nrf-$line"] = it } }
        return m
    }

    /**
     * Checks [have] (target -> installed version) and downloads what's new. Returns each target's outcome; each
     * target's "Checking…" card ends as soon as that target is done (not after a long download of another one).
     * [lookOnly] targets are only looked for (automatic updates off): nothing is downloaded.
     */
    private fun check(have: Map<String, Long>, lookOnly: Set<String> = emptySet()): Map<String, CheckResult> {
        // per target: one target's failure must not fail another's "Checking…" card
        val results = LinkedHashMap<String, CheckResult>()
        for ((target, version) in have) {
            var rel: Release? = null
            cancelDownload = null
            val r: CheckResult? = try {
                // CoastPlay: the public stable build at its maintainer's link, not this server
                if (target.startsWith("coastplay")) {
                    rel = org.oceanlive.nova.icc.CoastPlayInstall.stableRelease(target)
                    checkOne(target, rel, version, false)
                } else {
                    val q = "$BASE/api/updates?target=$target&have=$version&channel=${prefs.channel}"
                    val body = get(q, headersFor(target, q)).decodeToString()
                    // the owner's test build on a car that isn't the owner's: the server offers the move to public Nova
                    val paused = target == OWNER_TARGET && org.oceanlive.nova.BuildConfig.NOVA_ICC_TEST &&
                        org.oceanlive.nova.handover.SwitchOffer.switchSent(body)
                    if (target == OWNER_TARGET && org.oceanlive.nova.BuildConfig.NOVA_ICC_TEST)
                        runCatching { org.oceanlive.nova.handover.SwitchOut.onCheck(context, body) }
                    rel = Release.parse(body, BASE)
                    // the server sent the move instead of updates: say so in the update row, never "up to date" (an owner's
                    // car whose id changed, a reset say, would otherwise stop getting updates without a sign)
                    if (paused) { drop(target); CheckResult.Refused(org.oceanlive.nova.handover.UPDATES_PAUSED) }
                    else checkOne(target, rel, version, target in lookOnly)
                }
            } catch (e: Exception) {
                // a Cancel disconnects the download, so its read fails with an IOException: still a cancel
                val cancelled = e is java.util.concurrent.CancellationException || cancelDownload == target
                val err = if (cancelled) "download cancelled" else e.message ?: e.javaClass.simpleName
                Log.i(TAG, "update check for $target: ${e.message}")
                if (cancelled) {
                    // the card (removed by the Cancel) comes back saying so and when Nova tries again, with Retry
                    begin(target, rel, retry = retryFor(target)).fail(CANCELLED_TEXT)
                    CheckResult.Cancelled
                } else {
                    // a card that's downloading says why it stopped (a Checking one ends below)
                    // (not a Queued one: that's a finished download waiting to install, still good)
                    InstallCenter.job(installJobFor(target).id)?.takeIf {
                        it.phase is InstallPhase.Downloading || it.phase is InstallPhase.Verifying
                    }?.let { InstallCenter.fail(it.id, "Download failed: $err", retryFor(target)) }
                    CheckResult.Failed(err)
                }
            } finally {
                activeConn = null
            }
            if (r != null) { results[target] = r; endChecking(target, rel, r) }
        }
        return results
    }

    /**
     * Forgets [target]'s waiting download, its file and its waiting card: the server offers nothing (a withdrawn release,
     * or it is installed by now). An install of it that is queued finds nothing ([installReady]); a running one has its copy.
     */
    private fun drop(target: String) {
        val had = ready[target]
        setReady(target, null)
        had?.second?.delete()
        leftovers(target, null)
        if (had != null) InstallCenter.job(installJobFor(target).id)?.takeIf { waitsToInstall(it.phase) }?.let { held.remove(it.id); InstallCenter.dismiss(it.id) }
    }

    /** Deletes [target]'s earlier downloads (42 MB each), all but [keep]. */
    private fun leftovers(target: String, keep: File?) {
        val old = Regex(Regex.escape(target) + "-\\d+")
        dir.listFiles()?.filter { it != keep && old.matches(it.name) && it.path !in heldFiles }?.forEach { it.delete() }
    }

    /**
     * One target: [rel] is what the server offers (null: nothing newer), [installed] what is there. Null when the target
     * reports by itself (Android).
     */
    private fun checkOne(target: String, rel: Release?, installed: Long, lookOnly: Boolean): CheckResult? {
        // an older signed firmware is still signed: never put back over a newer one, whatever the server says
        if (rel == null || isDowngrade(target, installed, rel.version)) { drop(target); return CheckResult.UpToDate }
        if (lookOnly) return CheckResult.Available(rel.label)
        if (target == "android") {
            if (!androidStarted) startAndroid(rel)
            return null
        }
        if (rel.follow) {
            // a link that always serves the newest build: Nova checks it for a change, then the download itself
            val waiting = ready[target]
            // the card starts only when a download really starts (most checks find nothing new)
            val fetched = org.oceanlive.nova.icc.CoastPlayInstall.fetchFollowed(context, rel, dir, waiting,
                job = {
                    status("Downloading ${name(target)}…")
                    begin(target, rel, cancel = cancelFor(target))
                },
                cancelled = { cancelDownload == target }, conn = { activeConn = it }, force = checkAsked || coastNow)
            if (fetched == null) { drop(target); return CheckResult.UpToDate }
            setReady(target, fetched)
            if (waiting != null && waiting.second != fetched.second) waiting.second.delete()
            if (fetched === waiting) return CheckResult.AlreadyWaiting(fetched.first.label)
            status("${name(target)} ${fetched.first.label} ready to install")
            begin(target, fetched.first)        // downloaded: no Cancel any more; the Park rule's tick says what's next
            return CheckResult.Downloaded(fetched.first.label)
        }
        if (ready[target]?.let { it.first.id == rel.id && it.second.exists() } == true) return CheckResult.AlreadyWaiting(rel.label)
        if (target.startsWith("coastplay") && org.oceanlive.nova.icc.CoastPlayInstall.refused(context, rel)) return CheckResult.UpToDate
        val f = File(dir, "$target-${rel.version}")
        // downloaded before a restart (ready is only in memory): the same file, checked again, isn't fetched again
        if (!sameFile(f, rel)) {
            if (!downloadFits(dir.usableSpace, rel.size)) {
                val why = "not enough free space in the car (it needs about ${InstallText.size(spaceNeeded(rel.size))})"
                begin(target, rel, retry = retryFor(target)).fail("Not downloaded: $why")
                return CheckResult.Refused(why)
            }
            status("Downloading ${name(target)} ${rel.label}…")
            val job = begin(target, rel, cancel = cancelFor(target))
            job.downloading(0, rel.size)
            download(rel, f, headersFor(target, rel.url), { cancelDownload == target }) { b -> job.downloading(b, rel.size); if (b >= rel.size) job.verifying() }
            if (!target.startsWith("app") && !target.startsWith("coastplay") && Flasher.imageVersion(f.readBytes(), targetOf(target)) != rel.version) {
                f.delete()
                failFinal(target, rel, "the download isn't the right firmware image")
                return CheckResult.Refused("the download isn't the right firmware image")
            }
        }
        setReady(target, rel to f)
        leftovers(target, f)            // of no use any more, and nobody is told of them now
        status("${name(target)} ${rel.label} ready to install")
        begin(target, rel)                              // downloaded: no Cancel any more; the Park rule's tick says what's next
        return CheckResult.Downloaded(rel.label)
    }

    /** Whether [f] already holds [rel] (its size and SHA-256). */
    private fun sameFile(f: File, rel: Release): Boolean {
        if (!f.exists() || f.length() != rel.size) return false
        if (rel.sha256.isEmpty()) return true                 // only verified downloads are ever renamed to this name
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { inp -> val buf = ByteArray(64 * 1024); while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) } == rel.sha256
    }

    /** The card's Cancel for [target]'s download: stops it now (the connection is closed, off the main thread). */
    private fun cancelFor(target: String): () -> Unit = {
        cancelDownload = target
        activeConn?.let { c -> Thread { runCatching { c.disconnect() } }.start() }
    }

    /** Ends [target]'s "Checking…" card with what the check found (only a card that still says Checking). */
    private fun endChecking(target: String, rel: Release?, r: CheckResult) {
        val id = installJobFor(target).id
        if (InstallCenter.job(id)?.phase != InstallPhase.Checking) return
        when (val p = checkingEnd(r)) {
            InstallPhase.Queued -> begin(target, rel)          // downloaded: the next tick says Waiting for Park, Installing…
            is InstallPhase.Done -> InstallCenter.done(id, p.message)
            is InstallPhase.Failed -> InstallCenter.fail(id, p.message, retryFor(target))
            else -> Unit
        }
    }

    /** GET [url] with [headers] (see [privateHeaders]). */
    private fun get(url: String, headers: Map<String, String> = emptyMap()): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        withHeaders(c, headers)
        if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
        return c.inputStream.use { it.readBytes() }
    }

    private fun download(rel: Release, f: File, headers: Map<String, String> = emptyMap(), cancelled: () -> Boolean = { false },
                         progress: (Long) -> Unit = {}) {
        val tmp = File(f.path + ".part")
        val md = MessageDigest.getInstance("SHA-256")
        val c = URL(rel.url).openConnection() as HttpURLConnection
        activeConn = c
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        withHeaders(c, headers)
        if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
        // the stated size is a hard limit: a link elsewhere must not fill the car's storage
        if (c.contentLengthLong >= 0 && c.contentLengthLong != rel.size) { c.disconnect(); throw IllegalStateException("download has the wrong size") }
        try {
            c.inputStream.use { inp ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > rel.size) throw IllegalStateException("download is bigger than stated")
                        if (cancelled()) throw java.util.concurrent.CancellationException("download cancelled")
                        md.update(buf, 0, n)
                        out.write(buf, 0, n)
                        progress(total)
                    }
                }
            }
        } catch (e: Exception) { tmp.delete(); throw e }
        val sum = md.digest().joinToString("") { "%02x".format(it) }
        if (tmp.length() != rel.size || (rel.sha256.isNotEmpty() && sum != rel.sha256)) {
            tmp.delete()
            throw IllegalStateException("download damaged")
        }
        if (!tmp.renameTo(f)) { tmp.delete(); throw IllegalStateException("can't keep the download") }
    }

    /**
     * Puts [headers] on [c]. A request carrying the owner's key doesn't follow redirects: Android would send the key
     * on to wherever it points (a redirect then fails like any other non-200 answer; app-icc files are never redirected).
     */
    private fun withHeaders(c: HttpURLConnection, headers: Map<String, String>) {
        if (headers.isEmpty()) return
        c.instanceFollowRedirects = false
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
    }

    /* ---- the Nova app ---- */

    private fun installApk(rel: Release, f: File, auto: Boolean = false) {
        // Android's own install screen (the owner taps Install), the only way Nova installs itself: in Park it always
        // works (the car's driving lock hides it outside Park, so it isn't opened there; see appInstallWay).
        val job = begin("app", rel, retry = retryFor("app"))
        try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            status("Installing the Driftwood app ${rel.label}… (it restarts)")
            job.installing()                                   // staging; InstallResult moves it to "Tap Install"
            rememberUpdating(rel)
            val since = System.currentTimeMillis()
            commitSession(context, params, listOf(f),
                Intent(context, InstallResult::class.java).putExtra(EXTRA_JOB_ID, job.id).putExtra(EXTRA_AUTO, auto))
            // an install screen left with Home sends no answer on 8.1: this ends the card then (cancelled, or 20 min)
            org.oceanlive.nova.icc.AppInstaller.followAndroid(context, context.packageName, job, since)
        } catch (e: Exception) {
            status("Driftwood app update failed: ${e.message}. Trying again in ${waitText(APP_RETRY_MS)}")
            forgetUpdating()
            job.fail(e.message ?: e.javaClass.simpleName)
        } finally {
            busy = null
        }
    }

    /* ---- Android (A/B, streamed; takes effect at the next start) ---- */

    /** update_engine, bound once at a time: each binding left behind would report to its own, long finished card. */
    private var otaEngine: UpdateEngine? = null
    private fun unbindOta() { otaEngine?.let { runCatching { it.unbind() } }; otaEngine = null }

    @SuppressLint("NewApi")
    private fun startAndroid(rel: Release) {
        val offset = rel.payloadOffset ?: return
        val size = rel.payloadSize ?: return
        // the owner asked (Retry on the Android card): a failure to start is told, not hidden
        val asked = InstallCenter.job(installJobFor("android").id)?.phase == InstallPhase.Checking
        var job: InstallBoard.Handle? = null
        try {
            unbindOta()
            val engine = UpdateEngine().also { otaEngine = it }
            engine.bind(object : UpdateEngineCallback() {
                override fun onStatusUpdate(status: Int, percent: Float) {
                    if (status == UpdateEngine.UpdateStatusConstants.UPDATED_NEED_REBOOT) {
                        status("Android ${rel.label} installed: it starts the next time the car wakes up")
                    } else if (percent > 0f) {
                        status("Downloading Android ${rel.label}: ${(percent * 100).toInt()} %")
                    }
                    val j = job ?: return
                    when (status) {
                        OTA_DOWNLOADING -> j.downloading((percent.coerceIn(0f, 1f) * size).toLong(), size)
                        OTA_VERIFYING -> j.verifying()
                        OTA_FINALIZING -> j.installing()
                        UpdateEngine.UpdateStatusConstants.UPDATED_NEED_REBOOT -> j.done("Installed: starts the next time the car wakes up")
                    }
                }

                override fun onPayloadApplicationComplete(errorCode: Int) {
                    androidStarted = errorCode == UpdateEngine.ErrorCodeConstants.SUCCESS ||
                        errorCode == UpdateEngine.ErrorCodeConstants.UPDATED_BUT_NOT_ACTIVE
                    if (!androidStarted) {
                        status("Android update failed (code $errorCode); trying again later")
                        job?.fail("code $errorCode; trying again later", retryFor("android"))
                    } else job?.done("Installed: starts the next time the car wakes up")
                    runCatching { engine.unbind() }
                    if (otaEngine === engine) otaEngine = null
                }
            })
            job = begin("android", rel).also { it.downloading(0, size) }
            engine.applyPayload(rel.url, offset, size, rel.headers.toTypedArray())
            androidStarted = true
        } catch (t: Throwable) {
            unbindOta()
            if (asked) job?.fail("Android can't take the update now (it may need a restart first)")
            else job?.let { InstallCenter.dismiss(it.id) }
            // not a privileged app in the Nova image (e.g. a development install): no system updates
            Log.i(TAG, "system updates unavailable: ${t.message}")
        }
    }

    private fun status(s: String) = Hub.setUpdateStatus(s)

    private fun name(t: String) = updateTargetName(t)

    /* ---- the progress card (InstallCenter): one card per target, keyed by installJobFor(target).id ---- */

    /** (Re)starts [target]'s card for [rel]: a fresh state in the same place. [retry] is what Android's install result
     *  (InstallResult) offers when it fails, as it can't know the updater. */
    private fun begin(target: String, rel: Release?, retry: (() -> Unit)? = null, cancel: (() -> Unit)? = null): InstallBoard.Handle {
        val r = installJobFor(target)
        return InstallCenter.start(r.title, r.kind, r.id, rel?.let { releaseDetail(it.label) }, retry = retry, cancel = cancel)
    }

    /** A failure a Retry can't fix (a refused build): a card without the Retry button. */
    private fun failFinal(target: String, rel: Release?, why: String) {
        val detail = InstallCenter.job(installJobFor(target).id)?.detail
        begin(target, rel).also { if (rel == null) it.detail(detail) }.fail(why)
    }

    /** A "Checking for updates…" card; the end of the check turns it into a download, "Up to date" or a failure. Its ✕
     *  hides it (with no link or automatic updates off, nothing checks). [what] is a second line, when it adds anything. */
    private fun checking(target: String, what: String? = null) {
        val r = installJobFor(target)
        InstallCenter.start(r.title, r.kind, r.id, detail = what, phase = InstallPhase.Checking)
    }

    /** Ends every updater card still on "Checking…" with [why] (and Retry): the check it waits for isn't coming. */
    private fun endAskedChecks(why: String) {
        for (j in InstallCenter.jobs.value) if (isUpdaterJob(j.id) && j.phase == InstallPhase.Checking)
            InstallCenter.fail(j.id, why, retryFor(targetOfJob(j.id)))
    }

    /** Hides the cards of downloaded [targets] that only wait (Queued, Waiting for Park, tap to install): nothing will install them now. */
    private fun dropWaiting(targets: Collection<String>) {
        if (busy != null) return
        for (t in targets) {
            val j = InstallCenter.job(installJobFor(t).id) ?: continue
            if (waitsToInstall(j.phase)) { held.remove(j.id); InstallCenter.dismiss(j.id) }
        }
    }

    /** What Retry on [target]'s failed card does: check (and install, in Park) again right away. */
    private fun retryFor(target: String): () -> Unit = {
        tries.remove(target)
        when {
            target.startsWith("coastplay") -> installCoastPlayNow()
            target.startsWith("app") -> checkNow()           // also tries the install again now (the counts stay)
            else -> {
                if (target == "android") androidStarted = false
                nextCheckAt = 0
                checkAsked = true
                if (mayShowChecking(InstallCenter.job(installJobFor(target).id)?.phase)) checking(target)
            }
        }
        onRetry?.invoke()
    }

    /** The version a Nova app install goes to, so the new Nova can say "Updated" (the old one is gone by then). */
    private fun rememberUpdating(rel: Release) = context.getSharedPreferences("nova", Context.MODE_PRIVATE).edit()
        .putLong(UPDATING_TO, rel.version).putString(UPDATING_LABEL, rel.label).apply()
    private fun forgetUpdating() = forgetUpdating(context)

    /** The new Nova after its own update: "Updated to …" on the card for a few seconds. */
    private fun announceUpdated() {
        val p = context.getSharedPreferences("nova", Context.MODE_PRIVATE)
        val to = p.getLong(UPDATING_TO, 0)
        if (to <= 0 || BuildConfigInfo.versionCode(context) < to) return
        val label = p.getString(UPDATING_LABEL, null).orEmpty()
        forgetUpdating()
        val r = installJobFor("app")
        InstallCenter.start(r.title, r.kind, r.id, releaseDetail(label), phase = InstallPhase.Done("Updated ✓"))
    }

    companion object Installer {
        /** The files every Updater of this process has waiting to install (see [ready]). */
        private val heldFiles: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        private const val LEGACY_NEXT_CHECK_WALL = "updNextCheckWall"

        /** Opens Android's install screen for [f] (a PackageInstaller session; InstallResult shows the prompt). */
        /** [jobId]: the progress card (InstallCenter) Android's answer goes to ("Tap Install", then Done or Failed);
         *  without it, the card of [installJobId] for the package, when there is one. */
        fun installWithAndroid(context: Context, f: File, pkg: String? = null, bridgeId: String? = null, jobId: String? = null,
                               auto: Boolean = false) {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            if (pkg != null) params.setAppPackageName(pkg)
            // no [pkg] (an APK picked by hand): InstallResult names the app from Android's result
            val intent = Intent(context, InstallResult::class.java).apply {
                if (pkg != null) putExtra(EXTRA_PKG, pkg); if (bridgeId != null) putExtra(EXTRA_BRIDGE_ID, bridgeId)
                if (jobId != null) putExtra(EXTRA_JOB_ID, jobId)
                if (auto) putExtra(EXTRA_AUTO, true)
            }
            commitSession(context, params, listOf(f), intent)
        }

        /** [installWithAndroid] for a split app ("Install from file" with an .apks/.xapk/.apkm bundle): base + splits in one session. */
        fun installWithAndroid(context: Context, files: List<File>, pkg: String, jobId: String? = null) {
            if (files.size == 1) return installWithAndroid(context, files[0], pkg, jobId = jobId)
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(pkg)
            val intent = Intent(context, InstallResult::class.java).putExtra(EXTRA_PKG, pkg)
            if (jobId != null) intent.putExtra(EXTRA_JOB_ID, jobId)
            commitSession(context, params, files, intent)
        }

        /** Sessions this process abandoned: their "aborted" result isn't news (a newer session replaced them). */
        private val abandoned: MutableSet<Int> = java.util.Collections.synchronizedSet(HashSet())

        /**
         * Stages [files] (one APK, or a split app's base and splits) in one new session and commits it; Android's install screen follows (InstallResult). Each session holds
         * a full copy of the APK, so none is left behind: older open sessions (an install screen left with Home stays
         * open on 8.1; only Back or Cancel ends it) are abandoned first (InstallSessions), and so is one that fails here.
         */
        private fun commitSession(context: Context, params: PackageInstaller.SessionParams, files: List<File>, result: Intent) {
            require(files.isNotEmpty()) { "no APK to install" }
            val pi = context.packageManager.packageInstaller
            // every inactive session of this app, any package (an old CoastPlay update left on Android's screen would
            // come back instead of the new one), and a stale install screen still open; active sessions are left alone
            val gone = InstallSessions.abandonInactive(pi, abandoned)
            heldEnded(context, gone, result.getStringExtra(EXTRA_JOB_ID) ?: installJobId(result.getStringExtra(EXTRA_PKG), context.packageName))
            InstallSessions.stopStaleInstaller()
            val id = InstallSessions.created { pi.createSession(params) }
            try {
                pi.openSession(id).use { s ->
                    files.forEachIndexed { i, f ->
                        s.openWrite(if (files.size == 1) "app.apk" else "part$i.apk", 0, f.length()).use { out ->
                            f.inputStream().use { it.copyTo(out) }; s.fsync(out)
                        }
                    }
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                    s.commit(PendingIntent.getBroadcast(context, id, result, flags).intentSender)
                }
            } catch (e: Exception) {
                runCatching { pi.abandonSession(id) }
                throw e
            } finally {
                InstallSessions.finished(id)
            }
        }
        const val EXTRA_PKG = "org.oceanlive.nova.pkg"
        /** update_engine's status codes (UpdateEngine.UpdateStatusConstants; the SDK stubs leave these out). */
        private const val OTA_DOWNLOADING = 3
        private const val OTA_VERIFYING = 4
        private const val OTA_FINALIZING = 5
        /** The InstallCenter card an install's result goes to. */
        const val EXTRA_JOB_ID = "org.oceanlive.nova.installJob"
        /** An automatic install (no tap): Android's install screen opens only with Nova in front (NovaFront). */
        const val EXTRA_AUTO = "org.oceanlive.nova.installAuto"
        /** An install starts only while the tick that decided it (gear, speed, what's in front) is this young. */
        const val DECISION_FRESH_MS = 30_000L
        /** A look for a session in an old CoastPlay decides its update for this long; one that found a session is made again after this. */
        const val SESSION_FRESH_MS = 90_000L
        const val SESSION_RETRY_MS = 5 * 60_000L
        /** An Install tap on a ready card counts as the owner's for this long. */
        const val TAP_FRESH_MS = 120_000L
        /** An install screen held for the owner's tap (another app was in front, or the car left Park): its session, and
         *  the card's own Retry and second line. */
        private class Held(val session: Int, val confirm: Intent, val retry: (() -> Unit)?, val detail: String?)
        /** The held ones, by card id. */
        private val held = java.util.concurrent.ConcurrentHashMap<String, Held>()
        /** The second line of a card whose install screen is held because the car left Park. */
        private const val OPENS_IN_PARK = "Android's install screen opens in Park"

        /** Whether the install screen for card [job] may not open now, see [screenWaitsForPark]. */
        private fun waitsForPark(context: Context, job: String?, tapped: Boolean): Boolean {
            val v = Hub.state.value.vehicle
            return screenWaitsForPark(job == installJobId(context.packageName, context.packageName), tapped, v?.gear, v?.speedCentiKmh,
                org.oceanlive.nova.car.Driving.reversing(v))
        }

        /**
         * The car left Park, and nothing can hold the screen of [session] until it is back: no card, or CoastPlay brought
         * Driftwood's update ([bridgeId]) and waits for the answer (its request would block the next one for 20 minutes).
         * [said]: the status line's words, with the app's name.
         */
        private fun endOutOfPark(context: Context, session: Int, job: String?, bridgeId: String?, said: String) {
            if (session >= 0) {
                abandoned += session                             // its "aborted" result says nothing new
                runCatching { context.packageManager.packageInstaller.abandonSession(session) }
            }
            Hub.setUpdateStatus(said)
            if (job == installJobId(context.packageName, context.packageName)) forgetUpdating(context)
            if (job == "coastplay") CoastPlayInstall.installLost(context)
            if (bridgeId != null) org.oceanlive.nova.icc.UpdateBridge.installFailed(context, bridgeId, "the car left Park")
        }

        /** The Install tap on card [job] with the held screen [h]: opens it; out of Park the card goes on waiting for the next tap. */
        private fun openHeld(context: Context, job: String, h: Held) {
            if (waitsForPark(context, job, tapped = true)) {
                InstallCenter.detail(job, OPENS_IN_PARK)
                InstallCenter.ready(job) { openHeld(context, job, h) }
            } else if (held.remove(job, h)) {
                if (InstallCenter.job(job)?.detail == OPENS_IN_PARK) InstallCenter.detail(job, h.detail)
                openConfirm(context, h.confirm, job, h.retry)
            } else InstallCenter.fail(job, "This install can't open any more", h.retry)
        }

        /** The held screens whose session is among [gone] can't open any more: their cards say so, with a Retry that
         *  starts over. [own]: the card of the install that takes their place, which goes on. */
        private fun heldEnded(context: Context, gone: Collection<Int>, own: String?) {
            for ((id, h) in held.entries.toList()) if (h.session in gone && held.remove(id, h) && id != own) {
                if (id == "coastplay") org.oceanlive.nova.icc.CoastPlayInstall.installLost(context)
                InstallCenter.fail(id, "Another install came first. Retry installs it", h.retry)
            }
        }

        /** Opens Android's install screen [confirm] for card [job] and says so there; false (and a failed card) when it can't. */
        private fun openConfirm(context: Context, confirm: Intent, job: String?, retry: (() -> Unit)?): Boolean {
            val e = runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.exceptionOrNull()
            if (job != null) {
                // (the card's Install tap took its action away: with [retry] back, a declined install offers Retry)
                if (e == null) InstallCenter.phase(job, InstallPhase.WaitingForYou, retry)
                else InstallCenter.fail(job, "Android's install screen didn't open", retry)
            }
            if (e != null) Log.w(TAG, "install screen", e)
            return e == null
        }
        private const val UPDATING_TO = "novaUpdatingTo"
        private const val UPDATING_LABEL = "novaUpdatingLabel"
        internal fun forgetUpdating(context: Context) =
            context.getSharedPreferences("nova", Context.MODE_PRIVATE).edit().remove(UPDATING_TO).remove(UPDATING_LABEL).apply()
        /** An install CoastPlay carried (UpdateBridge): its request id, so a failure goes back to that request only. */
        const val EXTRA_BRIDGE_ID = "org.oceanlive.nova.bridgeId"
        const val TAG = "Updater"
        const val BASE = "https://hardware.oceanlive.org"
        /** The owner's key for his private channel ([OWNER_TARGET]): only in his iccFast build, empty in every other. Never logged. */
        private val OWNER_KEY: String = org.oceanlive.nova.BuildConfig.NOVA_OWNER_KEY
        const val CHECK_MS = 6 * 60 * 60 * 1000L
        /** A CoastPlay install that couldn't happen (the installer didn't open) waits this long before trying again. */
        const val COAST_RETRY_MS = 15 * 60 * 1000L
        /** After the Install screen was opened for the Nova app (declined, abandoned), the next one waits this long. */
        const val APP_RETRY_MS = 30 * 60 * 1000L
        /** After a cancelled download, the next check waits this long (Retry downloads it at once). */
        const val CANCEL_RECHECK_MS = 60 * 60 * 1000L
        const val CANCELLED_TEXT = "Cancelled. Driftwood tries again within the hour; Retry downloads it now"
    }

    class InstallResult : BroadcastReceiver() {
        private fun pkg(intent: Intent): String? =
            intent.getStringExtra(EXTRA_PKG) ?: intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)
        private fun label(context: Context, pkg: String?): String? = pkg?.let {
            runCatching { context.packageManager.let { pm -> pm.getApplicationInfo(it, 0).loadLabel(pm).toString() } }.getOrNull()
        }
        private fun text(context: Context, intent: Intent, ok: Boolean, why: String? = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)): String =
            pkg(intent).let { p -> installResultText(p, context.packageName, label(context, p), ok, why) }
        override fun onReceive(context: Context, intent: Intent) {
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            if (status != PackageInstaller.STATUS_SUCCESS && abandoned.remove(intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1))) return
            // the progress card this install belongs to (calls for a card that isn't there are ignored)
            val job = intent.getStringExtra(EXTRA_JOB_ID) ?: installJobId(pkg(intent), context.packageName)
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    // not privileged: Android asks the user to confirm
                    @Suppress("DEPRECATION")
                    (intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))?.let { confirm ->
                        val auto = intent.getBooleanExtra(EXTRA_AUTO, false)
                        val bridge = intent.getStringExtra(EXTRA_BRIDGE_ID)
                        val session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
                        // staging takes a few seconds. The car left Park meanwhile: no install screen now, least of all
                        // over the camera (the owner's tap on Driftwood's own update keeps its rule, see screenWaitsForPark)
                        val parkWait = waitsForPark(context, job, tapped = !auto && bridge == null)
                        if (parkWait && (bridge != null || job == null || InstallCenter.job(job) == null)) {
                            endOutOfPark(context, session, job, bridge, text(context, intent, ok = false, why = "the car left Park. Try again in Park"))
                            return
                        }
                        if (parkWait || !NovaFront.mayOpenInstaller(!auto, NovaFront.now(context))) {
                            // that, or an automatic install while another app came to the front: held on its card until the
                            // owner taps Install, never opened over that app
                            if (job != null) {
                                val card = InstallCenter.job(job)
                                val h = Held(session, confirm, card?.retry, card?.detail)
                                held[job] = h
                                if (parkWait) InstallCenter.detail(job, OPENS_IN_PARK)
                                InstallCenter.ready(job) { openHeld(context, job, h) }
                            }
                            return
                        }
                        if (!openConfirm(context, confirm, job, null)) {
                            Hub.setUpdateStatus(text(context, intent, ok = false, why = "Android's install screen didn't open"))
                            if (job == installJobId(context.packageName, context.packageName)) forgetUpdating(context)
                            bridge?.let { org.oceanlive.nova.icc.UpdateBridge.installFailed(context, it, "Android's install screen didn't open") }
                        }
                    }
                }
                PackageInstaller.STATUS_SUCCESS -> {
                    Hub.setUpdateStatus(text(context, intent, ok = true))
                    job?.let { InstallCenter.done(it, org.oceanlive.nova.icc.BridgeSetup.installedWord(pkg(intent))) }
                }
                else -> {
                    Hub.setUpdateStatus(text(context, intent, ok = false))
                    if (job == installJobId(context.packageName, context.packageName)) forgetUpdating(context)
                    job?.let { InstallCenter.fail(it, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "declined") }
                    intent.getStringExtra(EXTRA_BRIDGE_ID)?.let { id ->
                        org.oceanlive.nova.icc.UpdateBridge.installFailed(context, id,
                            "install failed: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "declined"}")
                    }
                }
            }
        }
    }

}

/**
 * The nRF9151 firmware this box installs. There is one Nova firmware with two builds (docs/nrf.md):
 *   "nova"  (release target nrf-nova): the SuperNova build, for the nRF9151 inside a SuperNova;
 *   "light" (release target nrf-light): the Light build, for a Nova Light board.
 * Only a SuperNova has an nRF9151 on this box's link, so only it installs one (always the SuperNova
 * build: the Light build's pin map is the Light board's). Flare and Quasar pair with a separate Nova
 * Light, which is not on this link: null.
 */
object NrfLine {
    fun of(product: String): String? = if (product == "supernova") "nova" else null
}

/** When to install what. Pure, so it is tested on the PC. */
object Policy {
    /** The next thing to install now, or null. Video card first, then the supervisor, then the app. */
    fun next(ready: Set<String>, s: NovaState, nrf: NovaState = NovaState()): String? {
        if (!s.linkUp) return null
        // The supervisor waits in its bootloader without working firmware (an update was cut off): only the bootloader
        // answers, so no gear ever comes, and Park can't be waited for. It holds the factory picture and CAN transmit
        // off, whatever the car does. Never with a gear that is known, nor once its firmware answers (a status).
        val empty = s.vehicle == null && s.status == null && s.bootHello?.let { !it.firmwareValid && !it.developerFirmware } == true
        if (empty && "supervisor" in ready) return "supervisor"
        val parked = s.vehicle?.gear == Gear.P
        if (!parked) return null
        // the supervisor relays the card's update, so do the card while the supervisor is the known one
        if ("card" in ready && s.cardBootHello?.developerFirmware != true && s.card != null) return "card"
        if ("supervisor" in ready && s.bootHello?.developerFirmware != true) return "supervisor"
        // the nRF9151 has its own link; never replace a developer's build there either (one not known yet shows itself
        // when its bootloader answers, before anything is erased: link/Flasher.onHello)
        ready.firstOrNull { it.startsWith("nrf-") }?.let { if (nrf.linkUp && nrf.bootHello?.developerFirmware != true) return it }
        if ("app" in ready) return "app"
        return null
    }
}

/** Pure: whether an install decided at [decidedAt] may still start at [now] (elapsedRealtime), see [Updater.DECISION_FRESH_MS]. */
internal fun decisionHolds(decidedAt: Long, now: Long): Boolean = now - decidedAt in 0..Updater.DECISION_FRESH_MS

/** Pure: whether [offered] would put an older (or the same) firmware on a chip that runs [installed] (0: it has no working one). */
fun isDowngrade(target: String, installed: Long, offered: Long): Boolean =
    (target == "supervisor" || target == "card" || target.startsWith("nrf")) && installed > 0 && offered <= installed

/**
 * Pure: the firmware version on the nRF9151: what the running firmware says (NRF_STATUS), else its bootloader's HELLO; 0
 * with no working firmware; null when it isn't known, or a developer's build runs there (never replaced).
 */
fun nrfVersion(nrf: NovaState): Long? = nrf.bootHello.let { h ->
    when {
        h?.developerFirmware == true -> null
        h != null && !h.firmwareValid -> 0L
        else -> nrf.nrf?.firmwareVersion?.takeIf { it > 0 } ?: h?.firmwareVersion
    }
}

/** Pure: the wait after [failures] failed installs in a row: 5, 15, 30, then 60 min. */
fun installRetryDelay(failures: Int): Long = when {
    failures <= 1 -> 5 * 60_000L
    failures == 2 -> 15 * 60_000L
    failures == 3 -> 30 * 60_000L
    else -> 60 * 60_000L
}

/** Pure: the free space a download of [size] bytes needs: the file, Android's own copy while it installs, and some to spare. */
fun spaceNeeded(size: Long): Long = size * 2 + 50L * 1024 * 1024

/** Pure: whether a download of [size] bytes fits in [usable] free bytes. */
fun downloadFits(usable: Long, size: Long): Boolean = usable >= spaceNeeded(size)

/**
 * Pure: whether [target]'s card stays although nothing installs its download by itself: CoastPlay's, while Android's install
 * screen is [held] on it for the owner's tap (InstallResult). It counts as offered by then, so the card is the only way to
 * it left. Not with "Install CoastPlay" off ([coastOn]).
 */
fun keepsHeldCard(target: String, held: Boolean, coastOn: Boolean): Boolean = target.startsWith("coastplay") && held && coastOn

/** Pure: whether a card in [phase] only waits for its install to start. */
fun waitsToInstall(phase: InstallPhase): Boolean =
    phase == InstallPhase.Queued || phase is InstallPhase.WaitingForPark || phase == InstallPhase.ReadyToInstall

/**
 * Pure: what an install result says. Nova's own and CoastPlay's packages keep their update wording; any other app
 * (an APK from a USB stick, the Store) is named by its [label], or its package name when Android has no label for it.
 */
fun installResultText(pkg: String?, own: String, label: String?, ok: Boolean, why: String?): String {
    val name = when (pkg) {
        null, own -> "Driftwood app"
        in org.oceanlive.nova.icc.CoastPlaySwap.PACKAGES -> "CoastPlay"
        else -> return if (ok) "${label ?: pkg} installed" else "${label ?: pkg} didn't install: ${why ?: "declined"}"
    }
    return if (ok) "$name updated" else "$name update failed: ${why ?: "declined"}"
}

/** Pure: a release target's name, as the status text and the progress card say it. */
fun updateTargetName(t: String): String = when (t) {
    "supervisor" -> "Supervisor firmware"; "card" -> "Video card firmware"; "app", "app-icc" -> "Driftwood app"
    "nrf-light" -> "nRF9151 (Driftwood firmware, Light build)"; "nrf-nova" -> "nRF9151 (Driftwood firmware)"
    "coastplay-icc", "coastplay-box" -> "CoastPlay"
    "nrf" -> "nRF9151 firmware"
    else -> if (t.startsWith("app")) "Driftwood app" else if (t.startsWith("coastplay")) "CoastPlay" else "Android"
}

/** Which progress card (InstallCenter) a release target reports to: one per target, so a re-check reuses it. */
data class InstallJobRef(val id: String, val kind: InstallKind, val title: String)

/** Pure: the card for release [target]: "nova", "coastplay", "android", or "firmware:<target>". */
fun installJobFor(target: String): InstallJobRef = when {
    target.startsWith("app") -> InstallJobRef("nova", InstallKind.NOVA_APP, updateTargetName(target))
    target.startsWith("coastplay") -> InstallJobRef("coastplay", InstallKind.COAST_PLAY, updateTargetName(target))
    target == "android" -> InstallJobRef("android", InstallKind.ANDROID_OTA, updateTargetName(target))
    else -> InstallJobRef("firmware:$target", InstallKind.FIRMWARE, updateTargetName(target))
}

/**
 * Pure: the card an install result for [pkg] goes to when the install named none (Updater.EXTRA_JOB_ID): Nova's own
 * ("nova"), CoastPlay's ("coastplay"), any other app "app:<package>"; null when Android didn't say which app.
 */
fun installJobId(pkg: String?, own: String): String? = when (pkg) {
    null -> null
    own -> "nova"
    in org.oceanlive.nova.icc.CoastPlaySwap.PACKAGES -> "coastplay"
    else -> "app:$pkg"
}

/** Pure: the card's second line for a release label ("Version 0.1.42", "Beta build"), or null with none. */
fun releaseDetail(label: String): String? = label.trim().let { l ->
    when {
        l.isEmpty() -> null
        l.equals("beta", ignoreCase = true) -> "Beta build"
        l.startsWith("v", ignoreCase = true) && l.drop(1).firstOrNull()?.isDigit() == true -> "Version ${l.drop(1)}"
        l.first().isDigit() -> "Version $l"
        else -> l
    }
}

/** How the Nova app update goes now: Android's Install screen, or not yet (and why). */
enum class AppInstallStep { PROMPT, WAIT_PARK }

/**
 * Pure: how to install a ready Nova app update now. Always with Android's Install screen (the owner taps Install;
 * the car's ADB is never used for it). Opened in a real Park, and also when the gear isn't read ([gear] null or
 * UNKNOWN) and [speedCentiKmh] reads 0 or is unknown: this ICC may never read P, and a missing reading is never waited
 * on. Waits for Park only when the car is known to be driving: a known gear other than P (D, R, N) or a speed above 0
 * (the driving lock would cover the screen), see [org.oceanlive.nova.car.Driving.knownDriving]. When the owner just
 * tapped Retry or "Check now" ([asked]): the Install screen whatever the gear reads, since the owner is there to tap
 * Install (a car whose Park reads as another gear would never update otherwise). The caller spaces automatic screens
 * (a declined one isn't reopened every minute).
 */
fun appInstallWay(gear: Gear?, asked: Boolean = false, speedCentiKmh: Int? = null): AppInstallStep = when {
    asked -> AppInstallStep.PROMPT
    org.oceanlive.nova.car.Driving.knownDriving(gear, speedCentiKmh) -> AppInstallStep.WAIT_PARK
    else -> AppInstallStep.PROMPT
}

/**
 * Pure: whether the car is out of Park for CoastPlay's updates and for install screens ([screenWaitsForPark]): known to
 * be driving (as in [appInstallWay], so an unknown gear standing still isn't), or in Reverse ([reversing] also knows the
 * real gear behind the Demo car's, Driving.reversing).
 */
fun outOfPark(gear: Gear?, speedCentiKmh: Int?, reversing: Boolean): Boolean =
    reversing || org.oceanlive.nova.car.Driving.knownDriving(gear, speedCentiKmh)

/** [outOfPark] for the car's latest data. */
fun outOfPark(v: org.oceanlive.nova.link.Vehicle?): Boolean = outOfPark(v?.gear, v?.speedCentiKmh, org.oceanlive.nova.car.Driving.reversing(v))

/**
 * Pure: whether Android's install screen, ready seconds after the install was decided, waits on its card because the car
 * left Park meanwhile. The owner's tap ([tapped]) on Driftwood's [own] update keeps its rule, decided in [appInstallWay]:
 * the screen opens whatever the gear reads (a Park read as D or N). Never in Reverse, where the camera shows.
 */
fun screenWaitsForPark(own: Boolean, tapped: Boolean, gear: Gear?, speedCentiKmh: Int?, reversing: Boolean): Boolean =
    reversing || (outOfPark(gear, speedCentiKmh, reversing) && !(own && tapped))

/** Pure: the update target an updater card [id] belongs to (see [installJobFor]). */
fun targetOfJob(id: String): String = when {
    id == "nova" -> "app"
    id.startsWith("firmware:") -> id.removePrefix("firmware:")
    else -> id
}

/** Pure: whether a file in the updates folder is a download part no one writes any more ([ageMs] since its last write). */
fun stalePart(name: String, ageMs: Long): Boolean = name.endsWith(".part") && ageMs > 10 * 60_000L

/**
 * Pure: whether a file in the updates folder is a followed download (coastplay...-follow-<key>.apk, or its part) that no
 * Updater of this process holds ([held]) and that isn't being written now (2 min since its last write).
 */
fun orphanFollowed(name: String, ageMs: Long, held: Boolean): Boolean =
    !held && name.contains("-follow-") && (name.endsWith(".apk") || name.endsWith(".apk.part")) && ageMs > 2 * 60_000L

/**
 * Pure: when the next update check is due (elapsedRealtime) after a restart, from the wall-clock time the last check set
 * ([storedWall], 0 = none): null (check as usual) when none was kept, it is already due, or the wall clock is off (more
 * than 12 h ahead, a clock changed by GPS).
 */
fun restoredCheckAt(storedWall: Long, nowWall: Long, nowElapsed: Long): Long? {
    if (storedWall <= 0) return null
    val wait = storedWall - nowWall
    if (wait <= 0 || wait > 12 * 3_600_000L) return null
    return nowElapsed + wait
}

/** Pure: the pref key that keeps [role]'s next check across a restart (one per Updater of the process). */
fun nextCheckKey(role: String): String = "updNextCheckWall:$role"

/** Pure: the next check's wall-clock time to keep for a restart: 0 (check soon) while anything waits to install. */
fun keptNextCheck(anyWaiting: Boolean, nowWall: Long, delay: Long): Long = if (anyWaiting) 0L else nowWall + delay

/** Pure: "15 min", "about 6 h": a wait in words. */
fun waitText(ms: Long): String =
    if (ms >= 60 * 60_000L) "about ${Math.round(ms / 3_600_000.0)} h" else "${Math.round(ms / 60_000.0).coerceAtLeast(1)} min"

/** Pure: the "Waiting for Park" card's second line for [step] (WAIT_PARK: a drive gear or a speed is read). */
@Suppress("UNUSED_PARAMETER")
fun waitParkReason(step: AppInstallStep): String = "Driftwood updates when the car is in Park: tap Install on Android's screen then"


/** What one update check found for one target. */
sealed class CheckResult {
    /** Nothing newer. */
    object UpToDate : CheckResult() { override fun toString() = "UpToDate" }
    /** A newer build, downloaded now. */
    data class Downloaded(val label: String) : CheckResult()
    /** A newer build that was downloaded already and waits to install. */
    data class AlreadyWaiting(val label: String) : CheckResult()
    /** A newer build, only looked for (automatic updates off). */
    data class Available(val label: String) : CheckResult()
    /** The check or the download failed (no connection, a server error): tried again soon. */
    data class Failed(val why: String) : CheckResult()
    /** The download was refused (not the right image): not again before the usual 6 h. */
    data class Refused(val why: String) : CheckResult()
    /** The owner cancelled the download. */
    object Cancelled : CheckResult() { override fun toString() = "Cancelled" }
}

/**
 * Pure: when the next check runs after one with [results]: the usual 6 h when it went well, sooner after a failure
 * ([failures] in a row: 5, 15, 30, then 60 min), 1 h after a cancelled download. The soonest of the targets.
 */
fun nextCheckDelay(results: Collection<CheckResult>, failures: Int): Long = results.minOfOrNull {
    when (it) {
        is CheckResult.Failed -> installRetryDelay(failures)
        CheckResult.Cancelled -> Updater.CANCEL_RECHECK_MS
        else -> Updater.CHECK_MS
    }
} ?: Updater.CHECK_MS

/** Pure: what a "Checking…" card turns into once its target is checked (Queued: downloaded, the install takes over). */
fun checkingEnd(r: CheckResult): InstallPhase = when (r) {
    CheckResult.UpToDate -> InstallPhase.Done("Up to date ✓")
    is CheckResult.Available -> InstallPhase.Done("Version ${r.label} is available")
    is CheckResult.Failed -> InstallPhase.Failed("Couldn't check: ${r.why}")
    is CheckResult.Refused -> InstallPhase.Failed(r.why)
    CheckResult.Cancelled -> InstallPhase.Failed(Updater.CANCELLED_TEXT)
    is CheckResult.Downloaded, is CheckResult.AlreadyWaiting -> InstallPhase.Queued
}

/** The status line's words for a Driftwood that is up to date; what CoastPlay answered may stand after them. */
internal const val NEWEST_APP = "No update: this is the newest Driftwood app"

/**
 * Pure: the Settings status line after a check, from the Nova app's result [app] and CoastPlay's [coast] (null: Nova
 * didn't look for it), [coastAsked] (the installed CoastPlay's answer when asked to check, CoastPlayUpdateAsk);
 * [retryInMs]: when the next check runs; [coastUpdate]: a CoastPlay is installed (the button's name). Never "Checking…".
 */
fun afterCheckStatus(app: CheckResult?, coast: CheckResult?, retryInMs: Long, coastAsked: String? = null, coastUpdate: Boolean = false): String {
    val how = "it installs in Park: tap Install on Android's screen"
    val button = if (coastUpdate) "Update CoastPlay now" else "Install CoastPlay now"
    val coastWaiting = when (coast) {
        is CheckResult.Downloaded -> "CoastPlay ${coast.label} is downloaded: $button installs it in Park"
        is CheckResult.AlreadyWaiting -> "CoastPlay ${coast.label} is downloaded: $button installs it in Park"
        is CheckResult.Failed -> "CoastPlay check failed: ${coast.why}. Trying again in ${waitText(retryInMs)}"
        CheckResult.Cancelled -> "CoastPlay download cancelled; next try in ${waitText(retryInMs)}"
        else -> null
    }
    return when (app) {
        is CheckResult.Downloaded -> "Driftwood app ${app.label} is downloaded: $how"
        is CheckResult.AlreadyWaiting -> "Driftwood app ${app.label} is downloaded: $how"
        is CheckResult.Available -> "Driftwood app ${app.label} is available. Turn on \"Install updates by themselves\" to install it"
        is CheckResult.Failed -> "Update check failed: ${app.why}. Trying again in ${waitText(retryInMs)}"
        is CheckResult.Refused -> if (app.why == org.oceanlive.nova.handover.UPDATES_PAUSED) app.why else "Driftwood app update refused: ${app.why}"
        CheckResult.Cancelled -> "Driftwood app download cancelled; next try in ${waitText(retryInMs)} (Retry on the card downloads it now)"
        CheckResult.UpToDate, null -> coastWaiting
            ?: if (app == null) coastAsked ?: "Checked for updates"
            else listOfNotNull(NEWEST_APP, coastAsked).joinToString(". ")
    }
}

/** Pure: the status line when "Install CoastPlay now" ends with nothing to install, from CoastPlay's own result [coast]. */
internal fun coastCheckStatus(coast: CheckResult?): String = when (coast) {
    is CheckResult.Failed -> "CoastPlay check failed: ${coast.why}"
    is CheckResult.Refused -> "CoastPlay wasn't downloaded: ${coast.why}"
    CheckResult.Cancelled -> "CoastPlay download cancelled"
    else -> "CoastPlay is up to date"
}

/** Pure: the status line after a check on a box with Nova hardware: null when the downloads already said it. */
fun boxCheckStatus(results: Collection<CheckResult>, retryInMs: Long): String? {
    results.filterIsInstance<CheckResult.Failed>().firstOrNull()?.let { return "Update check failed: ${it.why}. Trying again in ${waitText(retryInMs)}" }
    if (CheckResult.Cancelled in results) return "Download cancelled; next try in ${waitText(retryInMs)}"
    return if (results.all { it == CheckResult.UpToDate }) "Up to date" else null
}

/**
 * Pure: whether "Check for updates now" may turn the card [phase] into "Checking…": not while it's downloading,
 * checking the download, installing or waiting for the owner on Android's screen (it'd lose its bar and Cancel).
 */
fun mayShowChecking(phase: InstallPhase?): Boolean = when (phase) {
    null, InstallPhase.Queued, InstallPhase.Checking, is InstallPhase.WaitingForPark, InstallPhase.ReadyToInstall,
    is InstallPhase.Done, is InstallPhase.Failed -> true
    else -> false
}

/**
 * Pure: whether a "Waiting for Park" may replace the card [phase]: only one that waits or is about to start. Not one that
 * holds Android's install screen ([held]): its Install button is the way to it, and would not come back in Park.
 */
fun parkWaitApplies(phase: InstallPhase?, held: Boolean = false): Boolean = when (phase) {
    InstallPhase.ReadyToInstall -> !held
    null, InstallPhase.Queued, InstallPhase.Checking, is InstallPhase.WaitingForPark -> true
    else -> false
}

/** The owner's private update channel (his test-key builds): the server serves it only with [OWNER_KEY_HEADER]. */
const val OWNER_TARGET = "app-icc"
const val OWNER_KEY_HEADER = "X-Nova-Owner-Key"

/**
 * Pure: the extra headers for a request to [url] for update [target]: the owner's [key] only for [OWNER_TARGET], only
 * when there is one, and only to the update server itself (https, its host, its default port); else none.
 */
fun ownerKeyHeaders(target: String, url: String, key: String): Map<String, String> {
    if (target != OWNER_TARGET || key.isEmpty()) return emptyMap()
    return if (isUpdateServer(url)) mapOf(OWNER_KEY_HEADER to key) else emptyMap()
}

/** Pure: whether [url] goes to the update server itself: https, its host, its default port, no user info. */
fun isUpdateServer(url: String): Boolean {
    val u = runCatching { java.net.URI(url) }.getOrNull() ?: return false
    val home = java.net.URI(Updater.BASE)
    return u.scheme == "https" && u.userInfo == null && u.host != null && u.host.equals(home.host, ignoreCase = true) && u.port == -1
}

/**
 * This car's id on the owner's channel: lets the update server tell the owner's own car from the other cars a test build
 * reached (docs/nova-switch.md). Sent only by the owner's test build (BuildConfig.NOVA_ICC_TEST), only with
 * [OWNER_TARGET], only to the update server. CoastPlay gets it too, for the phone that fetches this car's update
 * (icc/UpdateBridge.kt, device_id). Never logged.
 */
const val DEVICE_HEADER = "X-Nova-Device"

/** This car's id ([deviceHash] of its ANDROID_ID) in the owner's test build only; "" in every other build. Never logged. */
fun ownDeviceHash(context: android.content.Context): String =
    if (!org.oceanlive.nova.BuildConfig.NOVA_ICC_TEST) ""
    else deviceHash(runCatching { android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.ANDROID_ID) }.getOrNull())

/**
 * Pure: the device ID shown on screen (Settings, Updates; owner's test build only): the first 12 hex digits of [hash], the
 * same as /admin shows next to each device, so the owner can find their own car's row. "" without a hash.
 */
fun deviceIdShown(hash: String): String = if (Regex("[0-9a-f]{64}").matches(hash)) hash.take(12) else ""

/** Pure: the device id sent in [DEVICE_HEADER]: hex SHA-256 of "nova-device-v1:" + Android's ANDROID_ID; "" without one. */
fun deviceHash(androidId: String?): String {
    val id = androidId?.trim().orEmpty()
    if (id.isEmpty()) return ""
    return java.security.MessageDigest.getInstance("SHA-256").digest("nova-device-v1:$id".toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

/** Pure: [DEVICE_HEADER] for a request to [url] for [target]: only for [OWNER_TARGET], only with a [device] id, only to the update server. */
fun deviceHeaders(target: String, url: String, device: String): Map<String, String> {
    if (target != OWNER_TARGET || !Regex("[0-9a-f]{64}").matches(device)) return emptyMap()
    return if (isUpdateServer(url)) mapOf(DEVICE_HEADER to device) else emptyMap()
}

/** Pure: every extra header for a request to [url] for [target]: the owner's key ([ownerKeyHeaders]) and this car's id ([deviceHeaders]). */
fun privateHeaders(target: String, url: String, key: String, device: String): Map<String, String> =
    ownerKeyHeaders(target, url, key) + deviceHeaders(target, url, device)

/** The public ICC build's update target, and the header with this car's Library ID that goes with it ([libraryHeaders]). */
const val PUBLIC_TARGET = "app-icc-public"
const val LIBRARY_HEADER = "X-Nova-Library"

/**
 * Pure: [LIBRARY_HEADER] for a request to [url] for [target]: only for [PUBLIC_TARGET], only with a Library ID ([library],
 * empty while Beta updates are off), only to the update server itself. A car on Ocean Live's list of testers then gets
 * the test builds; for every other car the answer is the same as without it. The ID works like a password: never logged.
 */
fun libraryHeaders(target: String, url: String, library: String): Map<String, String> {
    if (target != PUBLIC_TARGET || !Regex("[0-9a-f]{32}").matches(library)) return emptyMap()
    return if (isUpdateServer(url)) mapOf(LIBRARY_HEADER to library) else emptyMap()
}

/** Pure: whether progress card [id] is one of the updater's own (Nova, CoastPlay, firmware, Android), see [installJobFor]. */
fun isUpdaterJob(id: String): Boolean = id == "nova" || id == "coastplay" || id == "android" || id.startsWith("firmware:")
