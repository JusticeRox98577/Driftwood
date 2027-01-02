package org.oceanlive.nova.icc

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.oceanlive.nova.car.AppKinds
import org.oceanlive.nova.car.DriveConfirm
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.link.Gear

/**
 * Settings, "Start with the car": apps the owner wants started when the car starts, in the owner's order, so they
 * already have their data when the owner switches to them (some apps only update while their screen has been open).
 *
 * Nothing changes for anyone who doesn't set it up: the default list is empty, so the car starts exactly as before.
 *
 * For each app, one after the other, [GAP_MS] apart (so the head unit isn't asked to start everything at once):
 * - "In background" and the app has one service another app may start ([pickService]): that service is started.
 *   If Android refuses (Android 8 keeps idle apps from being started that way), the app's screen opens instead.
 * - Otherwise its screen opens for a moment; the next app, and at the end Driftwood, comes up over it.
 * At the end Driftwood comes to the front (its home), unless the owner chose another app to "show first": that one
 * opens last and stays.
 *
 * Safety, enforced by [plan] and checked again by [allowed] right before every step:
 * - Video apps (car/DriveConfirm.isVideoApp) are never started outside Park (gear P known; unknown is not Park).
 * - Outside Park no app screen opens unless car/Driving.mayOpen allows it (no video, games or browsers);
 *   Driftwood isn't brought to the front either (the driving logic owns the screen then).
 * - No screen opens in Reverse (the camera shows): the step, and what follows it, waits for the end of it ([outOfReverse]).
 * - No screen opens while CoastPlay's drive window is chosen or showing, nor while one of Driftwood's own start
 *   automations (climate AUTO, the FiPilot page, Fisker's climate or camera) is using Fisker's screen.
 * - Once per car start (Android's boot id); "Run now" in Settings for trying it, not while driving.
 * Nothing here sends anything to the car.
 */
object StartWithCar {
    private const val PREFS = "nova"
    private const val KEY_LIST = "startWithCar"
    private const val KEY_FRONT = "startWithCarFront"
    private const val KEY_BOOT = "startWithCarBootId"
    /** The bridge was switched on once for everybody ([withBridge]). */
    private const val KEY_BRIDGE = "startWithCarBridge"
    private const val KEY_BRIDGE_SEEN = "startWithCarBridgeSwitch"
    const val BRIDGE = BridgeSetup.PKG

    /** Between two starts. */
    const val GAP_MS = 1_500L
    /** From the service start (boot) until the first app: Fisker's home, CoastPlay's own start and Driftwood settle. */
    const val START_DELAY_MS = 10_000L
    /** Extra wait when climate AUTO at start or the FiPilot page is on: they go first (they use Fisker's screen). */
    const val AUTOMATION_DELAY_MS = 20_000L
    /** The longest wait for the car's gear (it often comes a few seconds after boot); then it counts as not parked. */
    const val GEAR_WAIT_MS = 90_000L
    /** Longest wait for the installed apps' kinds (AppKinds.cache) at car start; without them only the old rule opens apps outside Park. */
    const val KINDS_WAIT_MS = 30_000L
    /** The longest wait for a start automation that is using the screen; the run is given up after that. */
    const val BUSY_WAIT_MS = 60_000L

    /** One app in the owner's list. [background]: start its service where possible, rather than its screen. */
    data class Entry(val pkg: String, val on: Boolean = false, val background: Boolean = true)

    /** The owner's list, in order, and the app to show first ([front]; null: Driftwood). */
    data class Config(val entries: List<Entry> = emptyList(), val front: String? = null)

    /** What the planner knows about an installed app: whether it has a screen, and a service it may start. */
    data class AppFacts(val launchable: Boolean, val service: String? = null)

    /** A service another app declares, as PackageManager reads it. */
    data class Svc(val name: String, val exported: Boolean, val enabled: Boolean, val permission: String?)

    enum class How {
        /** Start the app's service; nothing on screen. */
        SERVICE,
        /** Open the app's screen for a moment; something else comes up over it. */
        OPEN,
        /** Open the app's screen and leave it in front (the owner's "show first"). */
        FRONT,
        /** Driftwood to the front (its home). */
        NOVA,
    }

    data class Step(val pkg: String, val how: How, val atMs: Long, val service: String? = null)

    data class Plan(val steps: List<Step>, val skipped: List<Pair<String, String>>)

    // ---- pure ----

    /** Pure: the one service of an app that another app may start: exported, enabled, no permission. Several or none: null. */
    fun pickService(services: List<Svc>): String? =
        services.filter { it.exported && it.enabled && it.permission.isNullOrEmpty() }.map { it.name }.distinct().singleOrNull()

    /**
     * Pure: whether a step may run now. Video apps only in Park. Outside Park, a screen opens only for an always-allowed
     * driving app ([mayOpenDriving]) and Driftwood isn't raised; CoastPlay then opens only as the "show first" app
     * (its drive window, the swap button's way), never for a moment. No screen at all while the screen is busy
     * ([screenBusy]: CoastPlay's drive window, or a start automation using Fisker's screen), nor in Reverse ([reverse]).
     */
    fun allowed(how: How, pkg: String, parked: Boolean, isVideo: Boolean, mayOpenDriving: Boolean, screenBusy: Boolean, reverse: Boolean): Boolean = when {
        isVideo && !parked -> false
        how == How.SERVICE -> true
        screenBusy || reverse -> false
        how == How.NOVA -> parked
        how == How.OPEN && !parked && pkg in CoastPlaySwap.PACKAGES -> false
        else -> parked || mayOpenDriving
    }

    /**
     * Pure: [action] after [delayMs], by [post]; while the car is in Reverse ([reversing]) it is put off, a second at a time,
     * for as long as it takes. What comes after it is only posted by it, so that waits too.
     */
    internal fun outOfReverse(delayMs: Long, reversing: () -> Boolean, post: (Long, () -> Unit) -> Unit, action: () -> Unit) {
        post(delayMs) { if (reversing()) outOfReverse(1_000L, reversing, post, action) else action() }
    }

    /**
     * Pure: the run, from the owner's [config] (made out of Reverse: [outOfReverse]). Only installed apps ([apps]), each once, never Driftwood itself ([nova]).
     * Steps are [GAP_MS] apart starting at 0. Ends with the "show first" app, or with Driftwood when any screen opened
     * (only services: the screen is left as it is, unless one falls back to its screen at run time: [closeWithNova]). Steps that may not run now ([allowed]) are left out, with the reason.
     */
    fun plan(config: Config, apps: Map<String, AppFacts>, nova: String, parked: Boolean,
             isVideo: (String) -> Boolean, mayOpenDriving: (String) -> Boolean, screenBusy: Boolean = false): Plan {
        val steps = ArrayList<Step>()
        val skipped = ArrayList<Pair<String, String>>()
        fun ok(how: How, pkg: String) = allowed(how, pkg, parked, isVideo(pkg), mayOpenDriving(pkg), screenBusy, reverse = false)
        fun why(pkg: String) = when {
            isVideo(pkg) && !parked -> "video app, not in Park"
            screenBusy -> "the screen is busy"
            pkg in CoastPlaySwap.PACKAGES && mayOpenDriving(pkg) -> "not in Park (outside Park CoastPlay opens only as Show first)"
            else -> "not in Park"
        }
        val front = config.front?.takeIf { f -> f != nova && f != BRIDGE && apps[f]?.launchable == true && config.entries.any { it.pkg == f } }
        val seen = HashSet<String>()
        for (e in config.entries) {
            if (!e.on || e.pkg == nova || e.pkg == BRIDGE || e.pkg == front || !seen.add(e.pkg)) continue
            val facts = apps[e.pkg]
            if (facts == null) { skipped += e.pkg to "not installed"; continue }
            val svc = if (e.background) facts.service else null
            val how = when {
                svc != null -> How.SERVICE
                facts.launchable -> How.OPEN
                else -> { skipped += e.pkg to "nothing to start"; continue }
            }
            if (!ok(how, e.pkg)) { skipped += e.pkg to why(e.pkg); continue }
            steps += Step(e.pkg, how, steps.size * GAP_MS, svc)
        }
        val frontOk = front != null && ok(How.FRONT, front)
        if (front != null && !frontOk) skipped += front to why(front)
        when {
            frontOk -> steps += Step(front!!, How.FRONT, steps.size * GAP_MS)
            steps.any { it.how == How.OPEN } && ok(How.NOVA, nova) -> steps += Step(nova, How.NOVA, steps.size * GAP_MS)
        }
        return Plan(steps, skipped)
    }

    /**
     * Pure: whether Driftwood still has to come back to the front once the last step ran: some step opened a screen
     * (a SERVICE step falls back to the app's screen when Android refuses the start) and no "show first" app or
     * Driftwood step put a screen in front afterwards ([endShown]). The Driftwood step is still checked with [allowed].
     */
    fun closeWithNova(opened: Boolean, endShown: Boolean): Boolean = opened && !endShown

    /**
     * Pure: the rows Settings shows: the saved order first (installed apps only), then every other installed app
     * ([installed], already in display order), switched off. Driftwood itself is never in the list, nor its bridge, which has a
     * switch of its own above it: the bridge is in Driftwood now, so no installed app stands for it.
     */
    fun rows(config: Config, installed: List<String>, nova: String): List<Entry> {
        val have = installed.toSet()
        val saved = config.entries.filter { it.pkg in have && it.pkg != nova && it.pkg != BRIDGE }.distinctBy { it.pkg }
        val known = saved.map { it.pkg }.toSet()
        return saved + installed.filter { it !in known && it != nova && it != BRIDGE }.distinct().map { Entry(it) }
    }

    /** Pure: what is saved for the [shown] rows: with what [before] had and they don't show (the bridge, an app that is gone for now). */
    fun kept(shown: List<Entry>, before: List<Entry>): List<Entry> = shown + before.filter { e -> shown.none { it.pkg == e.pkg } }

    /** Pure: [pkg] one place up (or down) in [rows]; the ends stay. */
    fun move(rows: List<Entry>, pkg: String, up: Boolean): List<Entry> {
        val i = rows.indexOfFirst { it.pkg == pkg }
        val j = if (up) i - 1 else i + 1
        if (i < 0 || j !in rows.indices) return rows
        return rows.toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t }
    }

    /** Pure: switches [pkg] on or off; switching the "show first" app off gives the front back to Driftwood. */
    fun setOn(config: Config, pkg: String, on: Boolean): Config =
        config.copy(entries = config.entries.map { if (it.pkg == pkg) it.copy(on = on) else it },
            front = if (!on && config.front == pkg) null else config.front)

    /** Pure: [pkg] to show first (switched on with it), or Driftwood again (null). */
    fun setFront(config: Config, pkg: String?): Config =
        if (pkg == null) config.copy(front = null)
        else config.copy(entries = config.entries.map { if (it.pkg == pkg) it.copy(on = true) else it }, front = pkg)

    /** Pure: the saved form, one app per line: package, on, background. */
    fun encode(entries: List<Entry>): String =
        entries.joinToString("\n") { "${it.pkg}\t${if (it.on) 1 else 0}\t${if (it.background) 1 else 0}" }

    /** Pure: [encode] read back; broken lines are left out. */
    fun decode(s: String?): List<Entry> = s.orEmpty().lines().mapNotNull { line ->
        val p = line.split('\t')
        val pkg = p.getOrNull(0)?.trim().orEmpty()
        if (pkg.isEmpty() || !PKG.matches(pkg)) null
        else Entry(pkg, on = p.getOrNull(1) == "1", background = p.getOrNull(2) != "0")
    }.distinctBy { it.pkg }

    private val PKG = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+""")

    // ---- Android ----

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(c: Context): Config {
        val p = prefs(c)
        val config = withoutTools(Config(decode(p.getString(KEY_LIST, null)), p.getString(KEY_FRONT, null)))
        // Its switch was gone with the old bridge app, also where it was off: on once more there. Not during Pulse Companion's mode.
        val look = !p.getBoolean(KEY_BRIDGE_SEEN, false) && !PulseCompanion.active(c)
        val again = !p.getBoolean(KEY_BRIDGE, false) || (look && BridgeSetup.installedVersion(c) == 0L)
        return withBridge(config, again).also {
            if (again || look) p.edit().apply {
                if (again) putString(KEY_LIST, encode(it.entries)).putBoolean(KEY_BRIDGE, true)
                if (look) putBoolean(KEY_BRIDGE_SEEN, true)
            }.apply()
        }
    }

    /**
     * Pure: [config] with Driftwood's own bridge in it, on unless the driver switched it off. [again]: on whatever is saved,
     * once: any other change to the list used to save it as off, without anyone having said so.
     */
    fun withBridge(config: Config, again: Boolean): Config {
        val has = config.entries.any { it.pkg == BRIDGE }
        val entries = if (!has) listOf(Entry(BRIDGE, on = true)) + config.entries
            else config.entries.map { if (it.pkg == BRIDGE && again) it.copy(on = true) else it }
        return config.copy(entries = entries, front = config.front?.takeUnless { it == BRIDGE })
    }

    /** Pure: whether the bridge starts by itself ([BridgeSetup.keepRunning] does it, not [plan]: its start has rules of its own). */
    fun bridgeOn(config: Config): Boolean = config.entries.firstOrNull { it.pkg == BRIDGE }?.on ?: true

    /** Switches the bridge on in the list, if it was off. */
    fun bridgeOnAgain(c: Context) {
        val config = load(c)
        if (!bridgeOn(config)) save(c, setOn(config, BRIDGE, true))
    }

    /** Pure: [config] without the maker's test tools ([WorkshopTools]), also where one was picked before. */
    fun withoutTools(config: Config): Config =
        Config(config.entries.filterNot { WorkshopTools.isOne(it.pkg) }, config.front?.takeUnless { WorkshopTools.isOne(it) })

    fun save(c: Context, config: Config) {
        prefs(c).edit().putString(KEY_LIST, encode(config.entries)).apply {
            if (config.front == null) remove(KEY_FRONT) else putString(KEY_FRONT, config.front)
        }.apply()
    }

    /** Installed apps with a screen, by package, as the Apps tab lists them. */
    fun launchable(pm: PackageManager): List<android.content.pm.ResolveInfo> = runCatching {
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
    }.getOrDefault(emptyList()).distinctBy { it.activityInfo.packageName }.filterNot { WorkshopTools.isOne(it.activityInfo.packageName) }

    @Suppress("DEPRECATION")
    private fun facts(pm: PackageManager, pkg: String): AppFacts? {
        val launch = pm.getLaunchIntentForPackage(pkg) != null
        val info = runCatching { pm.getPackageInfo(pkg, PackageManager.GET_SERVICES) }.getOrNull() ?: return null
        val svc = pickService(info.services.orEmpty().map { Svc(it.name, it.exported, it.enabled, it.permission) })
        return AppFacts(launch, svc)
    }

    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile var running = false
        private set
    @Volatile var status: String = ""
        private set

    private val bootId: String by lazy {
        runCatching { java.io.File("/proc/sys/kernel/random/boot_id").readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: ((System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 60_000).toString()
    }

    private fun vehicle() = org.oceanlive.nova.Hub.state.value.vehicle
    private fun later(delayMs: Long, action: () -> Unit) =
        outOfReverse(delayMs, { Driving.reversing(vehicle()) }, { ms, a -> main.postDelayed(a, ms) }, action)
    private fun automationBusy() =
        ClimateAutoOnStart.running || FiPilotShortcut.running || FiskerClimateOpen.running || FiskerCameraTap.running
    /** CoastPlay was opened by this run (in Park it then counts as chosen): that doesn't hold the next steps back. */
    @Volatile private var openedCoast = false
    private fun screenBusy() = (BackButtonService.coastActive() && !openedCoast) || automationBusy()

    /**
     * NovaService started (boot, car start): once per car start, when the owner switched any app on. Waits
     * [START_DELAY_MS] (more when a start automation goes first), then for the gear (up to [GEAR_WAIT_MS]; never read
     * counts as not parked), for the end of Reverse, outside Park for the installed apps' kinds (up to [KINDS_WAIT_MS]),
     * and while a start automation uses the screen.
     */
    fun atServiceStart(context: Context, alive: () -> Boolean) {
        val c = context.applicationContext
        val config = load(c)
        if (config.entries.none { it.on && it.pkg != BRIDGE } && config.front == null) return
        if (!CarStart.isStart(c)) return                              // only Driftwood started again (an update, a crash)
        if (prefs(c).getString(KEY_BOOT, null) == bootId) return
        val automations = ClimateAutoOnStart.enabled(c) || FiPilotShortcut.enabled(c)
        val started = SystemClock.elapsedRealtime()
        val wait = START_DELAY_MS + if (automations) AUTOMATION_DELAY_MS else 0L
        val check = object : Runnable {
            override fun run() {
                if (!alive()) return
                val waited = SystemClock.elapsedRealtime() - started
                val v = vehicle()
                val gearKnown = v != null && v.gear != Gear.UNKNOWN
                if (!gearKnown && waited < wait + GEAR_WAIT_MS) { main.postDelayed(this, 1_000); return }
                // before the start counts as done (KEY_BOOT): backing out of the garage doesn't cost the owner his apps
                if (Driving.reversing(v)) { main.postDelayed(this, 1_000); return }
                // outside Park the plan asks Driving.mayOpen, which needs the installed apps' kinds read first
                if (!Driving.parked(v) && AppKinds.cache == null && waited < wait + KINDS_WAIT_MS) { main.postDelayed(this, 1_000); return }
                if (automationBusy()) {
                    if (waited < wait + GEAR_WAIT_MS + BUSY_WAIT_MS) { main.postDelayed(this, 1_000); return }
                    DriveLog.add("start with the car: skipped, a start automation is still using the screen"); return
                }
                prefs(c).edit().putString(KEY_BOOT, bootId).apply()
                // several package-manager calls per app, with the system at its busiest: never on the main thread here
                kotlin.concurrent.thread(name = "start-with-car", isDaemon = true) {
                    val apps = runCatching { appFacts(c) }.getOrDefault(emptyMap())
                    later(0) { if (alive()) run(c, "car start", apps) }
                }
            }
        }
        main.postDelayed(check, wait)
    }

    /** Settings, "Run now": not while driving, as the apps open over the screen. Returns why it didn't start, or null. */
    fun runNow(context: Context): String? {
        if (running) return "Already starting the apps"
        if (Driving.knownDriving(vehicle())) return "Not while driving"
        if (automationBusy()) return "Another start automation is running; try again in a moment"
        val app = context.applicationContext
        val bridge = bridgeOn(load(app)) && BridgeSetup.installed(app) && VhalBridge.availableCached() != true
        if (bridge) kotlin.concurrent.thread(name = "bridge-now", isDaemon = true) { runCatching { BridgeSetup.ensureStarted(app) } }
        return if (run(app, "Run now") || bridge) null else "Nothing to start: switch an app on first"
    }

    /** What Android says about the apps the owner chose. */
    private fun appFacts(c: Context): Map<String, AppFacts> {
        val config = load(c)
        val wanted = (config.entries.filter { it.on }.map { it.pkg } + listOfNotNull(config.front)).distinct()
        return wanted.mapNotNull { p -> facts(c.packageManager, p)?.let { p to it } }.toMap()
    }

    /** Plans with the car's state now and runs the steps on the main thread, each checked again right before it runs. */
    private fun run(c: Context, why: String, apps: Map<String, AppFacts> = appFacts(c)): Boolean {
        if (running) return false
        val config = load(c)
        val v = vehicle()
        val p = plan(config, apps, c.packageName, Driving.parked(v), DriveConfirm::isVideoApp, { Driving.mayOpen(it, v) }, screenBusy())
        for ((pkg, reason) in p.skipped) DriveLog.add("start with the car: $pkg skipped ($reason)")
        if (p.steps.isEmpty()) { status = "Nothing started ($why)"; return false }
        running = true
        openedCoast = false
        DriveLog.add("start with the car ($why): ${p.steps.joinToString { "${it.pkg} ${it.how.name.lowercase()}" }}")
        status = "Starting ${p.steps.size} (${why})…"
        // main thread only: which steps put a screen up
        var opened = false
        var endShown = false
        fun done() { running = false; status = "Done ($why)" }
        fun go(i: Int) {
            val s = p.steps[i]
            var closing = false
            try {
                val shown = runCatching { step(c, s) }
                    .onFailure { DriveLog.add("start with the car: ${s.pkg} failed: ${it.message}") }.getOrDefault(false)
                if (shown) {
                    if (s.how == How.FRONT || s.how == How.NOVA) endShown = true else { opened = true; endShown = false }
                }
                if (i == p.steps.lastIndex && closeWithNova(opened, endShown)) {
                    closing = true
                    later(GAP_MS) {
                        try {
                            runCatching { step(c, Step(c.packageName, How.NOVA, 0)) }
                                .onFailure { DriveLog.add("start with the car: Driftwood to the front failed: ${it.message}") }
                        } finally { done() }
                    }
                }
            } finally {
                if (i < p.steps.lastIndex) later(p.steps[i + 1].atMs - s.atMs) { go(i + 1) } else if (!closing) done()
            }
        }
        later(p.steps.first().atMs) { go(0) }
        return true
    }

    /** One step, checked again first. Returns whether a screen opened. */
    private fun step(c: Context, s: Step): Boolean {
        val v = vehicle()
        val parked = Driving.parked(v)
        val video = DriveConfirm.isVideoApp(s.pkg)
        val mayOpen = Driving.mayOpen(s.pkg, v)
        val reverse = Driving.reversing(v)
        if (!allowed(s.how, s.pkg, parked, video, mayOpen, screenBusy(), reverse)) {
            DriveLog.add("start with the car: ${s.pkg} ${s.how.name.lowercase()} skipped (not allowed now)")
            return false
        }
        return when (s.how) {
            How.SERVICE -> {
                val ok = s.service != null && runCatching {
                    c.startService(Intent().setComponent(ComponentName(s.pkg, s.service)))
                }.getOrNull() != null
                if (ok) { DriveLog.add("start with the car: ${s.pkg} service started"); false }
                // Android refused (an idle app on Android 8): its screen instead, under the same rules
                else if (allowed(How.OPEN, s.pkg, parked, video, mayOpen, screenBusy(), reverse)) open(c, s.pkg, front = false)
                else { DriveLog.add("start with the car: ${s.pkg} service refused"); false }
            }
            How.OPEN -> open(c, s.pkg, front = false)
            How.FRONT -> open(c, s.pkg, front = true)
            How.NOVA -> {
                if (!BackButtonService.showNova("start with the car done")) {
                    val i = c.packageManager.getLaunchIntentForPackage(c.packageName)
                        ?.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    if (i != null) NovaLaunch.auto(c, i, "start with the car done", mainDisplay = true)
                }
                true
            }
        }
    }

    private fun open(c: Context, pkg: String, front: Boolean): Boolean {
        // CoastPlay always goes the swap button's way, as everywhere else in Driftwood (its drive window once driving;
        // [allowed] keeps a for-a-moment CoastPlay to Park)
        if (pkg in CoastPlaySwap.PACKAGES) {
            openedCoast = true
            if (CoastPlaySwap.openFromNova(c, pkg)) {
                DriveLog.add("start with the car: $pkg opened" + if (front) " (shown first)" else "")
                return true
            }
        }
        val i = c.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        val ok = org.oceanlive.nova.ui.startOnMainDisplay(c, i)
        DriveLog.add("start with the car: $pkg opened" + (if (front) " (shown first)" else "") + if (ok) "" else " failed")
        return ok
    }
}
