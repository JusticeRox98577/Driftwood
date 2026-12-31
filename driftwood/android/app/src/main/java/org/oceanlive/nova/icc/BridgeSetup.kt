package org.oceanlive.nova.icc

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Sets up the vehicle-data bridge on the car, in one place (Settings, and the first-start tour's Permissions step).
 *
 * The bridge is a small separate app, the owner's injector ([PKG]). Driftwood downloads it from the store server
 * (the public `app-bridge` release target), the owner taps Install on Android's own screen, and then Driftwood starts
 * it. The bridge connects to the car's own ADB once and stands up a shell on 127.0.0.1:8899 that runs as the system
 * user and stays up after the car's ADB closes. Driftwood then grants its own permissions through that shell
 * ([Grants] routes them to [VhalBridge.grant]), which is why a grant sticks where the plain ADB shell's didn't.
 *
 * Nothing here runs any command but Driftwood's own fixed grant lines: [VhalBridge.grant] refuses anything else.
 * Everything blocks, so call it off the main thread.
 */
object BridgeSetup {
    /** The bridge app (the owner's injector). */
    const val PKG = "org.oceanlive.injector"
    private const val SERVICE = "org.oceanlive.injector.BridgeService"
    const val BASE = "https://hardware.oceanlive.org"
    private const val INFO = "$BASE/api/updates?target=app-bridge&have=0"

    /** What the server offers for the bridge download. */
    data class Info(val url: String, val sha256: String, val version: Int, val size: Long)

    /** Pure: the download the server's `{update:...}` reply names, or null (no build yet, or an unreadable reply). */
    fun parse(body: String?): Info? = runCatching {
        val u = JSONObject(body ?: return null).optJSONObject("update") ?: return null
        val url = u.optString("url").ifBlank { return null }
        Info(url, u.optString("sha256"), u.optInt("version"), u.optLong("size"))
    }.getOrNull()

    /** Pure: the absolute download address ([Info.url] may be a path on the store server). */
    fun fullUrl(info: Info): String = if (info.url.startsWith("http")) info.url else BASE + info.url

    fun installed(context: Context): Boolean =
        BridgeInject.hasDex(context) ||
        runCatching { context.packageManager.getPackageInfo(PKG, 0); true }.getOrDefault(false)

    /**
     * Pulse's companion app is on this screen. It has a bridge of its own in the same updater, and each start of one ends
     * the other: with both, the updater's black page came up twice a minute (the ICC, 2026-12-30). So the bridge never
     * starts while that app may run: the driver chooses which of the two has the car's data ([PulseCompanionOff]).
     */
    fun companionHere(context: Context): Boolean = appOn(context, PulseCompanionOff.PKG) == true
    const val COMPANION_HAS_IT = "Off: the car's data goes to Pulse Companion"

    /** Whether the bridge is answering now (the cached availability, safe anywhere). */
    fun bridgeUp(): Boolean = runCatching { VhalBridge.available() }.getOrDefault(false)

    /** The latest bridge download, or null when the server has none yet or can't be reached. Blocking. */
    fun latest(): Info? = runCatching {
        val c = URL(INFO).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 15_000
        try { if (c.responseCode == 200) parse(c.inputStream.bufferedReader().readText()) else null }
        finally { c.disconnect() }
    }.getOrNull()

    /**
     * Downloads the bridge and opens Android's install screen (the owner taps Install). The APK is checked against the
     * package name and the store's checksum before it installs ([AppInstaller]). Returns a status line.
     */
    fun download(context: Context, progress: (String) -> Unit): String {
        val info = latest() ?: return NO_DOWNLOAD
        return installApk(context, info, progress = progress)
    }

    /** Installs one [Info] (the newer bridge, or the first one): the checksum must be there, then Android's installer. */
    private fun installApk(context: Context, info: Info, auto: Boolean = false, progress: (String) -> Unit): String {
        // the bridge isn't pinned to a signing key here, so its checksum is the only proof the download is the real one
        if (info.sha256.isBlank()) return NO_CHECKSUM
        return AppInstaller.fromUrl(context, fullUrl(info),
            AppInstaller.Target(title = "Car data bridge", id = "bridge", pkg = PKG, sha256 = info.sha256.ifBlank { null }, auto = auto),
            progress)
    }

    /** The installed bridge's versionCode, or 0 if it isn't installed. */
    fun installedVersion(context: Context): Long = runCatching {
        val pi = context.packageManager.getPackageInfo(PKG, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    }.getOrDefault(0L)

    /** Pure: whether the server's [latest] is a newer bridge than the one installed ([installed]). */
    fun isNewer(latest: Info?, installed: Long): Boolean = latest != null && latest.version > installed

    /**
     * The bridge as Settings shows it. [installed]: the installed version (0: none); [up]: whether it answers; [running]:
     * the version that answers (null: it doesn't say). A bridge just updated runs its old self until the car's screen
     * is restarted, so the two can differ.
     */
    data class Look(val installed: Long, val up: Boolean, val running: Int?) {
        /** The newest the car has: the running one's own word or the installed app, so an update isn't offered twice meanwhile. */
        val have: Long get() = maxOf(running?.toLong() ?: 0L, installed)
        /** An update is installed that isn't running yet. */
        val waits: Boolean get() = up && running != null && running < installed
        val line: String get() = when {
            installed == 0L && up -> "Version ${running ?: 1} is running"
            installed == 0L -> NOT_THERE
            !up -> "Version $installed, not running"
            running == null -> "Version $installed, running"
            running.toLong() == installed -> "Version $installed, running"
            waits -> "Version $installed installed, version $running still runs. $RESTART"
            else -> "Version $installed installed, version $running runs"
        }
    }

    /** The bridge now. Asks it, so off the main thread. */
    fun look(context: Context): Look {
        val up = bridgeUp()
        return Look(installedVersion(context.applicationContext), up, if (up) runCatching { CameraBridge.running() }.getOrNull() else null)
    }

    /** What the check by itself did: whether the store answered (else it is asked again sooner). */
    enum class Checked { NOT_HERE, NO_ANSWER, NOTHING_NEW, OFFERED_LATELY, OFFERED, FAILED }

    /**
     * The bridge's own over-the-air update: if it's installed and the store (the public `app-bridge` channel, which the
     * owner publishes to from Cloudflare) offers a newer version, downloads it and opens Android's installer (the owner
     * taps Update), like Driftwood's own updates. The same version is tried by itself once a day at most ([offer]).
     * Does nothing on a car without the bridge (installing it is the setup flow, not an update). Off the main thread.
     */
    fun updateIfNewer(context: Context, progress: (String) -> Unit): Checked {
        val app = context.applicationContext
        if (!installed(app)) return Checked.NOT_HERE
        val info = latest() ?: return Checked.NO_ANSWER
        if (!isNewer(info, look(app).have)) return Checked.NOTHING_NEW
        val p = app.getSharedPreferences("bridge_update", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        return offer(info.version, p.getInt("version", 0), p.getLong("at", 0L), now,
            tried = { v, at -> p.edit().putInt("version", v).putLong("at", at).apply() }) {
            progress("Updating the car data bridge…")
            installApk(app, info, auto = true, progress)
        }
    }

    /**
     * [updateIfNewer] without Android: offers [version] when it may, and notes it ([tried]) however it went. One that
     * failed counts too, or every start of Driftwood would download it and show its error card again; the button in
     * Settings doesn't ask.
     */
    internal fun offer(version: Int, lastVersion: Int, lastAt: Long, now: Long, tried: (Int, Long) -> Unit, install: () -> String): Checked {
        if (!mayOffer(version, lastVersion, lastAt, now)) return Checked.OFFERED_LATELY
        val said = runCatching(install).getOrNull()
        tried(version, now)
        return if (said == AppInstaller.OPENED) Checked.OFFERED else Checked.FAILED
    }

    /** Pure: whether [version] may be offered by itself now: another than last time, or a day later (either way: the car's clock can jump). */
    fun mayOffer(version: Int, lastVersion: Int, lastAt: Long, now: Long): Boolean =
        version != lastVersion || kotlin.math.abs(now - lastAt) >= OFFER_AGAIN_MS
    const val OFFER_AGAIN_MS = 24 * 3600_000L

    /** Pure: whether to look for a newer bridge at [now]; [free]: [mayStartNow], the rule for what comes by itself. */
    fun checkDue(now: Long, next: Long, gear: org.oceanlive.nova.link.Gear?, free: Boolean): Boolean =
        now >= next && mayUpdate(gear) && free

    /** Pure: until the next look: six hours, or a quarter of an hour when the car wasn't online yet (just started). */
    fun checkAgainIn(did: Checked): Long = if (did == Checked.NO_ANSWER) 15 * 60_000L else 6 * 3600_000L

    /**
     * The button in Settings: checks and updates now, whatever was offered before; without a bridge it installs it. Park
     * only: a car known to drive gets [IN_PARK]. Returns what happened, for the driver. Off the main thread.
     */
    fun updateNow(context: Context, progress: (String) -> Unit): String {
        val app = context.applicationContext
        if (!mayUpdate(org.oceanlive.nova.Hub.state.value.vehicle?.gear)) return IN_PARK
        progress("Checking…")
        val look = look(app)
        val info = latest()
        answer(look, info)?.let { return it }
        // a car without one: it is started as well once it is in
        if (look.installed == 0L && !look.up) return setUp(app, progress = progress) ?: DONE
        return installApk(app, info!!, progress = progress)
    }

    /** Pure: what to say instead of installing [info] over [look]; null: install it. */
    fun answer(look: Look, info: Info?): String? = when {
        info == null -> if (look.installed == 0L) NO_DOWNLOAD else NO_ANSWER
        look.installed == 0L -> null            // the old one may still run, but it is gone after the next restart of the screen
        isNewer(info, look.have) -> null
        look.waits -> "Up to date. $RESTART"
        else -> "Up to date"
    }

    /** Pure: the bridge is updated in Park; an unknown gear isn't waited on. */
    fun mayUpdate(gear: org.oceanlive.nova.link.Gear?): Boolean =
        gear == null || gear == org.oceanlive.nova.link.Gear.P || gear == org.oceanlive.nova.link.Gear.UNKNOWN

    /** What the installer's card says once [pkg] is in: a bridge that was running goes on running its old self. */
    fun installedWord(pkg: String?, up: Boolean? = VhalBridge.availableCached()): String =
        if (pkg == PKG && up == true) "Installed. $RESTART" else ""

    const val NOT_THERE = "Not installed. It gives Driftwood the car's live data"
    const val RESTART = "Restart the screen to use the new one"
    const val IN_PARK = "Put the car in Park first"
    const val NO_ANSWER = "Couldn't check. Try again when the car is online"
    const val NO_DOWNLOAD = "The bridge download isn't ready yet. Please try again later."
    const val NO_CHECKSUM = "The bridge download is missing its checksum, so it wasn't installed."
    const val NOT_INSTALLED = "Install the car data bridge first."
    const val DID_NOT_START = "The bridge didn't answer. Make sure the car is in Park, then try again."
    const val DONE = "The car data bridge is set up."
    const val NO_UPDATER = "Fisker's own update app isn't on this screen, and the bridge can't start without it."
    const val UPDATER_OFF = "Fisker's own update app is switched off, and the bridge can't start without it. Switch it on in Android's settings, Apps, then try again."
    const val NO_ADB = "The car's ADB didn't answer. Restart the screen, wait a minute, then tap Start."
    const val EARLY_SCREEN = "This screen has early software that the bridge can't reach yet. Please send us a report."
    const val ADB_LOCKED = "The car's ADB asks for a key, so the bridge can't start. Please send us a report."
    const val UPDATER_BUSY = "Fisker's update app didn't let the bridge start. Restart the screen, wait a minute, then tap Start."
    /** The bridge's own lines in Android's log. */
    private const val LOG = "logcat -d -v raw -s DWINJECT:V | tail -n 60"

    /** Whether an app is there and may run; null: it isn't there. */
    private fun appOn(app: Context, pkg: String): Boolean? =
        runCatching { app.packageManager.getApplicationInfo(pkg, 0).enabled }.getOrNull()

    /** Why the bridge didn't come up, for the driver. Blocking: asks the car's ADB. */
    private fun whyNot(app: Context): String {
        val updater = appOn(app, org.oceanlive.nova.car.Driving.FISKER_UPDATER)
        val adb = runCatching { LocalAdb.available() }.getOrDefault(false)
        val log = if (adb && updater == true) runCatching { LocalAdb.exec(LOG, 8_000) }.getOrDefault("") else ""
        return whyNot(updater, adb, LocalAdb.early, log)
    }

    /** Pure: [updater]: Fisker's update app (null: not there, false: switched off); [adb]: the car's ADB answers; [log]: the bridge's lines, newest last. */
    internal fun whyNot(updater: Boolean?, adb: Boolean, early: Boolean, log: String): String {
        if (updater == null) return NO_UPDATER
        if (!updater) return UPDATER_OFF
        if (!adb) return NO_ADB
        // only the newest try counts: each ends with "done: ..."
        val lines = log.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("---------") }
        val last = lines.dropLastWhile { it.startsWith("done:") }.takeLastWhile { !it.startsWith("done:") }.joinToString("\n")
        return when {
            "requires AUTH" in last -> ADB_LOCKED
            "connect to adbd failed" in last -> if (early) EARLY_SCREEN else NO_ADB
            "OTA process did not start" in last || "jdwp inject failed" in last -> UPDATER_BUSY
            else -> DID_NOT_START
        }
    }
    private const val WAIT_MS = 25_000L

    /**
     * If the bridge app is installed but not answering yet, starts it and waits briefly for it to come up (the
     * cold-install case: the Pico's Setup app put the bridge on the car, and Driftwood's first run brings it up before
     * granting). Returns whether the bridge is up. Off the main thread.
     */
    fun ensureStarted(context: Context): Boolean = synchronized(starting) {
        val app = context.applicationContext
        if (bridgeUp()) return true
        if (!installed(app) || companionHere(app)) return false
        VhalBridge.ownPackage = app.packageName
        start(app)
        val until = SystemClock.elapsedRealtime() + WAIT_MS
        while (!bridgeUp() && SystemClock.elapsedRealtime() < until) Thread.sleep(1_000)
        return finishStartup(bridgeUp(), { BridgeInject.hasDex(app) }) { BridgeInject.removeOldInjector(app) }
    }

    // The standalone app may be the very bridge that answered. Only retire it if we have its replacement.
    internal fun finishStartup(up: Boolean, hasDex: () -> Boolean, removeOldInjector: () -> Unit): Boolean {
        if (up && hasDex()) runCatching { removeOldInjector() }
        return up
    }

    /** [companionHere], and the driver is told why the car data stops: once, and again only after that app was gone. */
    private fun leftToCompanion(app: Context): Boolean {
        val here = companionHere(app)
        val p = app.getSharedPreferences("nova", Context.MODE_PRIVATE)
        if (here != p.getBoolean(TOLD, false)) {
            if (here) {
                if (!org.oceanlive.nova.update.NovaFront.activityResumed) return true      // told when the driver can read it
                org.oceanlive.nova.message.Messages.show(app, COMPANION_WHY, org.oceanlive.nova.message.MessageIcon.WARNING)
                DriveLog.add("bridge: left off, Pulse Companion is on")
            }
            p.edit().putBoolean(TOLD, here).apply()
        }
        return here
    }
    private const val TOLD = "bridgeCompanionTold"
    internal const val COMPANION_WHY = "Pulse Companion and Driftwood's car data bridge can't run together. The bridge is off now. Choose which one gets the car's data in Settings, Updates."

    /**
     * Starts the installed bridge by itself, which has no start of its own, after a car restart and whenever it is gone (the
     * car slept, an update), unless the driver switched it off in "Start with the car". A start goes over the car's ADB, which
     * may not be ready so early, so it is tried again and again. Blocks as long as [wanted]. Off the main thread.
     */
    fun keepRunning(context: Context, wanted: () -> Boolean) {
        val app = context.applicationContext
        keepRunning(wanted, on = { installed(app) && StartWithCar.bridgeOn(StartWithCar.load(app)) && !leftToCompanion(app) }, up = ::bridgeUp,
            may = { mayTry(mayStartNow() && org.oceanlive.nova.update.NovaFront.steady(), ::mayStartOverCarHome, LocalAdb::answersNow) }, start = { ensureStarted(app) }, sleep = Thread::sleep)
    }

    /**
     * Pure: whether a try by itself has a chance now; until then it waits, and no try is used up. The car's driving lock is on
     * from the start of the screen until the first speed is read, which can take minutes. With Fisker's launcher removed it
     * closes Driftwood's screen several times a second all that time (2026-12-31), and tries made then left a pause of
     * minutes for when the lock was gone. [adb]: the car's ADB answers, which the start goes over; asked last.
     */
    internal fun mayTry(steadyInFront: Boolean, overCarHome: () -> Boolean, adb: () -> Boolean): Boolean =
        (steadyInFront || overCarHome()) && adb()

    /** [keepRunning] without Android. After [TRY_PAUSES_MS] it goes on with one try every [LATER_MS]; once it was up, all tries are there again. */
    internal fun keepRunning(wanted: () -> Boolean, on: () -> Boolean, up: () -> Boolean, may: () -> Boolean, start: () -> Boolean, sleep: (Long) -> Unit) {
        var pauses = TRY_PAUSES_MS
        while (wanted()) {
            if (on()) {
                // asked twice: one answer that got lost must not start it again (its start presses Home)
                if (up() || run { sleep(LOOK_MS); up() }) pauses = TRY_PAUSES_MS
                else { tryToStart({ wanted() && on() }, may, up, start, pauses, sleep); pauses = listOf(LATER_MS) }
            }
            sleep(CHECK_MS)
        }
    }

    /** The car's own home screen shows (Fisker's launcher is still the home), in a Park that is read: nothing is lost by a press of Home there. */
    private fun mayStartOverCarHome(): Boolean {
        val v = org.oceanlive.nova.Hub.state.value.vehicle
        return BackButtonService.frontPackage == org.oceanlive.nova.update.NovaFront.CAR_HOME && org.oceanlive.nova.car.Driving.parked(v) &&
            !org.oceanlive.nova.car.Driving.reversing(v) && !org.oceanlive.nova.Demo.gearIsSample
    }

    /** [mayStartByItself], as it is now. */
    fun mayStartNow(): Boolean {
        val v = org.oceanlive.nova.Hub.state.value.vehicle
        val driving = org.oceanlive.nova.car.Driving
        return mayStartByItself(org.oceanlive.nova.update.NovaFront.activityResumed, driving.knownDriving(v), driving.reversing(v), org.oceanlive.nova.Demo.gearIsSample)
    }

    /**
     * Pure: whether the bridge may be started without anyone asking. Its start presses Home at the end, and may show
     * Fisker's updater for a few seconds. So never over the reverse camera or another app, and never on the road: only
     * while Driftwood's own screen shows ([inFront]) and the car isn't known to drive. An unread gear doesn't hold it back:
     * with Fisker's launcher removed only the bridge can tell it. With Demo on the gear is made up ([sampleGear]).
     */
    fun mayStartByItself(inFront: Boolean, driving: Boolean, reverse: Boolean, sampleGear: Boolean): Boolean =
        inFront && !driving && !reverse && !sampleGear

    /** The pause before each try: five in about a quarter of an hour, then one every [LATER_MS]. */
    val TRY_PAUSES_MS = listOf(0L, 20_000L, 60_000L, 180_000L, 600_000L)
    /** How often it looks whether it may start now. */
    const val LOOK_MS = 5_000L
    const val LATER_MS = 15 * 60_000L
    /** How often it looks whether the bridge still runs. */
    const val CHECK_MS = 30_000L

    /** One round of tries; returns how many. */
    internal fun tryToStart(wanted: () -> Boolean, may: () -> Boolean, up: () -> Boolean, start: () -> Boolean,
                            pauses: List<Long> = TRY_PAUSES_MS, sleep: (Long) -> Unit): Int {
        var tries = 0
        for (pause in pauses) {
            if (pause > 0) sleep(pause)
            while (wanted() && !may()) sleep(LOOK_MS)
            if (!wanted() || up()) return tries
            tries++
            if (start()) return tries
        }
        return tries
    }

    /** One start at a time: the setup's and the one by itself. */
    private val starting = Any()

    /** Starts the bridge: direct injection if bridge.dex is available, else falls back to the old injector app. */
    fun start(context: Context): Boolean {
        val app = context.applicationContext
        if (BridgeInject.hasDex(app)) {
            kotlin.concurrent.thread(name = "bridge-inject", isDaemon = true) { BridgeInject.run(app) }
            return true
        }
        return runCatching {
            val i = Intent().setClassName(PKG, SERVICE)
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i) else app.startService(i)
            true
        }.getOrDefault(false)
    }

    /** Starts the bridge (it must be installed) and, once it answers, grants Driftwood's permissions through it. */
    fun startAndGrant(context: Context, progress: (String) -> Unit): String? {
        val app = context.applicationContext
        if (!installed(app)) return NOT_INSTALLED
        VhalBridge.ownPackage = app.packageName
        progress("Starting the bridge…")
        if (!ensureStarted(app)) return if (companionHere(app)) COMPANION_HAS_IT else whyNot(app)
        progress("Setting permissions…")
        return Grants.grantNow(app)            // now routed through the bridge's system shell
    }

    /**
     * The whole way: downloads the bridge if it isn't there, opens Android's install screen, waits for the driver's one tap on
     * Install, then starts the bridge and grants. null once it runs, else a line that says why not. Blocking, for minutes.
     */
    fun setUp(context: Context, auto: Boolean = false, progress: (String) -> Unit): String? {
        val app = context.applicationContext
        if (BridgeInject.hasDex(app)) {
            if (bridgeUp()) return null
            return startAndGrant(app, progress)
        }
        return wholeWay(installed = { installed(app) }, up = ::bridgeUp, may = ::mayStartNow,
            install = {
                progress("Downloading the bridge…")
                if (downloadDex(app)) AppInstaller.OPENED
                else latest()?.let { installApk(app, it, auto = auto, progress = progress) } ?: NO_DOWNLOAD
            },
            start = { startAndGrant(app, progress) }, progress = progress, sleep = Thread::sleep)
    }

    private fun downloadDex(context: Context): Boolean = runCatching {
        val c = URL("$BASE/api/updates?target=app-bridge&have=0").openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 30_000
        try {
            if (c.responseCode != 200) return@runCatching false
            val info = parse(c.inputStream.bufferedReader().readText()) ?: return@runCatching false
            val dc = URL(fullUrl(info)).openConnection() as HttpURLConnection
            dc.connectTimeout = 15_000; dc.readTimeout = 60_000
            try {
                if (dc.responseCode != 200) return@runCatching false
                val bytes = dc.inputStream.readBytes()
                if (bytes.size < 100) return@runCatching false
                BridgeInject.saveDex(context, bytes)
                true
            } finally { dc.disconnect() }
        } finally { c.disconnect() }
    }.getOrDefault(false)

    /** [setUp] without Android. */
    internal fun wholeWay(installed: () -> Boolean, up: () -> Boolean, may: () -> Boolean, install: () -> String, start: () -> String?,
                          progress: (String) -> Unit, sleep: (Long) -> Unit): String? {
        if (up()) return null
        if (!installed()) {
            val said = install()
            if (said != AppInstaller.OPENED) return said
            progress(TAP_INSTALL)
            if (!waitFor(TAP_MS, sleep, installed)) return NOT_TAPPED
        }
        // its start presses Home: not over Android's screen, another app or the reverse camera, and not on the road
        progress("Starting the bridge…")
        if (!waitFor(TAP_MS, sleep) { up() || may() }) return DID_NOT_START
        return if (up()) null else start()
    }

    private fun waitFor(most: Long, sleep: (Long) -> Unit, there: () -> Boolean): Boolean {
        var left = most
        while (!there()) { if (left <= 0) return false; sleep(TAP_LOOK_MS); left -= TAP_LOOK_MS }
        return true
    }

    const val TAP_INSTALL = "Tap Install on Android's screen. Driftwood does the rest"
    const val NOT_TAPPED = "Not installed yet. Tap the button to try again"
    /** So long it waits for the tap on Install, and then for a moment to start. */
    const val TAP_MS = 10 * 60_000L
    const val TAP_LOOK_MS = 1_000L

    /** What [setUpByItself] is doing or came to; null: nothing yet, or done. */
    data class SetUp(val busy: Boolean = false, val said: String? = null)
    private val setUpState = kotlinx.coroutines.flow.MutableStateFlow(SetUp())
    val settingUp: kotlinx.coroutines.flow.StateFlow<SetUp> get() = setUpState
    @Volatile private var began = false

    /**
     * The first-start tour's step "Setting up" is on screen: installs and starts the bridge without anyone asking, once in a
     * process. [byHand]: its button, which always tries. In Park; an unread gear isn't waited on. It goes on when the driver
     * goes on in the tour.
     */
    fun setUpByItself(context: Context, byHand: Boolean = false) {
        val app = context.applicationContext
        synchronized(this) {
            if (setUpState.value.busy || (began && !byHand)) return
            if (!mayUpdate(org.oceanlive.nova.Hub.state.value.vehicle?.gear)) { if (byHand) setUpState.value = SetUp(said = IN_PARK); return }
            began = true
            setUpState.value = SetUp(busy = true, said = "Working…")
        }
        kotlin.concurrent.thread(name = "bridge-setup", isDaemon = true) {
            val said = runCatching { setUp(app, auto = !byHand) { p -> setUpState.value = SetUp(busy = true, said = p) } }.getOrElse { DID_NOT_START }
            // set up here, it also starts with the car from now on; only the Pulse Companion mode keeps it off
            if (said == null && !PulseCompanion.active(app)) runCatching { StartWithCar.bridgeOnAgain(app) }
            setUpState.value = SetUp(said = said)
        }
    }
}
