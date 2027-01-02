package org.oceanlive.nova.icc

import org.oceanlive.nova.ui.PanelShortcut
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.TextView
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Floating Back and Home buttons over every app, for head units without a navigation bar (the Ocean's ICC
 * with Android's own launcher). Back: tap Back, long press the car's home. Home: tap opens Nova, long press
 * the car's home. Drag any button to move them all together; on release the group snaps to the nearest spot on the
 * left or right edge (FloatingGroup.kt), which is remembered.
 *
 * It is an accessibility service because that is the only way an ordinary app may press Back in other
 * apps (performGlobalAction), and its overlay needs no further permission. The owner turns it on once in
 * Android's Settings, Accessibility, "Nova back button". It reads the screen only for "Open FiPilot's speed
 * warning on start" (FiPilotShortcut.kt) and "Set climate to Auto at start" (ClimateAutoOnStart.kt), and only inside
 * Fisker's app (plus a check for notices in other windows during the climate run). Which app has the screen it asks once,
 * when it starts ([lookForFront]).
 */
class BackButtonService : AccessibilityService() {
    private val buttons = mutableListOf<View>()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val size get() = dp(64)
    /** Top to top of two buttons in the stack. */
    private val step get() = dp(80)
    /** The group's top-left now (moved by drags and snaps). */
    private var groupX = 0; private var groupY = 0
    private var snapAnim: android.animation.ValueAnimator? = null

    /** What a drag needs, worked out once when the finger goes down and reused for every move and the snap. */
    private class DragGeometry(val views: List<View>, val size: Int, val step: Int, val gh: Int, val w: Int, val h: Int)
    private fun dragGeometry(): DragGeometry {
        val m = resources.displayMetrics
        return DragGeometry(stack(), size, step, groupHeight(), m.widthPixels, m.heightPixels)
    }

    private fun landscape() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /** The screen and what Nova keeps clear: the status bar on top, in portrait the climate strip / dock below. */
    private fun area(): FloatingGroup.Area {
        val m = resources.displayMetrics
        val sb = resources.getIdentifier("status_bar_height", "dimen", "android").takeIf { it != 0 }
            ?.let { runCatching { resources.getDimensionPixelSize(it) }.getOrNull() } ?: 0
        val bottom = if (landscape()) 0 else runCatching { AppMargin.px(this) }.getOrDefault(0)
        return FloatingGroup.Area(m.widthPixels, m.heightPixels, top = sb, bottom = bottom, margin = dp(12))
    }

    /** The buttons from the top of the stack down, without what is left out over OV Oops' pages. */
    private fun stack(): List<View> = FloatingGroup.ordered(buttons.map { it.tag as? String ?: "" }).filter { oops == null || it !in FloatingGroup.LEFT_OUT }
        .mapNotNull { t -> buttons.firstOrNull { it.tag == t } }
    private fun groupHeight() = FloatingGroup.groupHeight(stack().size, size, step)

    /** The places of OV Oops' menu and car on the screen while Driftwood itself is in front in that look, and whether its [map] page is open; null: any other time. */
    private data class Oops(val menu: FloatingGroup.Rect, val car: FloatingGroup.Rect?, val map: Boolean)
    private var oops: Oops? = null

    private fun oopsNow(): Oops? {
        if (!org.oceanlive.nova.ui.Stock.on || !org.oceanlive.nova.update.NovaFront.now(this)) return null
        val m = resources.displayMetrics
        val tab = org.oceanlive.nova.ui.OpenTab.flow.value ?: org.oceanlive.nova.ui.Tab.HOME
        val z = org.oceanlive.nova.ui.StockSizes.of(m.widthPixels / m.density, m.heightPixels / m.density, org.oceanlive.nova.ui.StockKey.entries.size - if (org.oceanlive.nova.phone.Calls.OFFERED) 0 else 1,
            org.oceanlive.nova.ui.StockSizes.slot(tab), org.oceanlive.nova.ui.DockLift.flow(this).value.toFloat(), DriveSide.rhd)
        fun px(b: org.oceanlive.nova.ui.FrameBox) = FloatingGroup.Rect((b.x * m.density).toInt(), (b.y * m.density).toInt(), (b.w * m.density).toInt(), (b.h * m.density).toInt())
        return Oops(px(z.menu), z.car?.let(::px), tab == org.oceanlive.nova.ui.Tab.NAVIGATE)
    }

    /** Driftwood came to the front in OV Oops, or left it, or its page changed: what is left out, and where the rest stands. Main thread. */
    private fun besideMenu() {
        val now = runCatching { oopsNow() }.getOrNull()
        if (now == oops) return
        oops = now
        settle()
        placeGroup()
    }

    /** The saved anchor; before the first drag the old Back spot (if any) picks the nearest one, else the driver's edge. */
    private fun anchor(): FloatingGroup.Anchor {
        val prefs = getSharedPreferences("back_button", MODE_PRIVATE)
        FloatingGroup.decode(prefs.getString(ANCHOR, null))?.let { return it }
        if (prefs.contains("x") && prefs.contains("y")) {
            // the old spot was Back's own: move up by Back's place in the stack so the group lands where Back was
            val backIndex = FloatingGroup.ordered(buttons.map { it.tag as? String ?: "" }).indexOf("")
            val a = FloatingGroup.migrateOldSpot(prefs.getInt("x", 0), prefs.getInt("y", 0), backIndex, step, area(), size, groupHeight())
            prefs.edit().putString(ANCHOR, a.encode()).apply()
            return a
        }
        return FloatingGroup.defaultAnchor(DriveSide.rhd)
    }

    /**
     * Puts every button where its place in the stack says, with the group's top-left at [x], [y]. During a drag the
     * stack and step come from its [DragGeometry]; the same as FloatingGroup.buttonSpots, without a list per move.
     */
    private fun moveGroup(x: Int, y: Int, views: List<View> = stack(), step: Int = this.step) {
        val wm = windowManager ?: return
        groupX = x; groupY = y
        for (i in views.indices) {
            val v = views[i]; val lp = v.layoutParams as? WindowManager.LayoutParams ?: continue
            val by = y + i * step
            if (lp.x != x || lp.y != by) { lp.x = x; lp.y = by; if (v.isAttachedToWindow) runCatching { wm.updateViewLayout(v, lp) } }
        }
    }
    private val windowManager by lazy { getSystemService(WindowManager::class.java) }

    /** The group to its anchor (buttons added or removed, a rotation, the driving side, a reset). */
    private fun placeGroup() {
        snapAnim?.cancel(); snapAnim = null
        endHints()                                                // the words stand beside the old place
        val o = oops
        val chosen = anchor().takeIf { o == null || getSharedPreferences("back_button", MODE_PRIVATE).contains(ANCHOR) }
        val (x, y) = if (o == null) FloatingGroup.anchorSpot(chosen!!, area(), size, groupHeight())
            else FloatingGroup.besideMenu(chosen, area(), o.menu, o.car, size, groupHeight(), DriveSide.rhd, low = o.map)
        moveGroup(x, y)
    }

    /** A drag ended: the group slides to the nearest anchor, which is remembered ([g] from the drag's start). */
    private fun snapGroup(g: DragGeometry) {
        val area = area()
        val a = FloatingGroup.nearestAnchor(groupX, groupY, area, g.size, g.gh, oops?.menu)
        getSharedPreferences("back_button", MODE_PRIVATE).edit().putString(ANCHOR, a.encode()).apply()
        MiniRadarOverlay.replace(this)   // the owner's mini radar keeps to the other edge (no-op when it isn't up)
        val (tx, ty) = FloatingGroup.anchorSpot(a, area, g.size, g.gh)
        val fx = groupX; val fy = groupY
        snapAnim?.cancel()
        snapAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = FloatingGroup.SNAP_MS
            addUpdateListener { va ->
                val f = va.animatedValue as Float
                moveGroup(fx + Math.round((tx - fx) * f), fy + Math.round((ty - fy) * f), g.views, g.step)
            }
            start()
        }
    }

    /** The screen rotated: the group goes to its anchor in the new orientation. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        endHints()
        main.post {
            besideMenu()
            placeGroup()
            frontPackage?.let { AppMargin.onFront(this, it) }   // the bottom margin is for portrait only
        }
    }

    override fun onServiceConnected() {
        org.oceanlive.nova.CarSource.init(this)   // the floating Nova can start the process before MainActivity
        running = java.lang.ref.WeakReference(this)
        frontIs(frontPackage)
        DriveLog.init(this)
        org.oceanlive.nova.LaunchRaceGuard.ensure()
        DriveLog.add("Launch race net: ${org.oceanlive.nova.LaunchRaceGuard.status}")
        DriveLog.add("Nova buttons service started")
        lookForFront()
        main.postDelayed({ if (org.oceanlive.nova.ui.HomeProjection.freeform(this)) homeUnderCoastPlay() }, 1_500)
        DriveOverlay.needsActivity = { main.post { pauseAlwaysForActivity() } }
        DriveOverlay.needsPanel = { main.post { pauseForPanel() } }
        NovaLaunch.refreshHome(this)   // who the default home is, read before the first window change (off the main thread)
        // Android restarted this service (a Nova update, a crash): what was in front is still in front
        alwaysFrontOk = getSharedPreferences("back_button", MODE_PRIVATE).let { p ->
            if (p.getString("alwaysFrontBootId", null) == bootId() && p.contains("alwaysFront")) p.getBoolean("alwaysFront", true) else null
        }
        connectedAt = android.os.SystemClock.elapsedRealtime()
        startupSettled = false
        val connection = connectedAt
        main.postDelayed({
            if (!destroyed && connectedAt == connection) {
                DriveLog.add("Home startup: owner=${NovaLaunch.homeFlow.value} gear=${gearNow()} " +
                    "activity=${org.oceanlive.nova.update.NovaFront.activityResumed} overlay=${DriveOverlay.showing} " +
                    "lock=$lockUp climate=${ClimateOverlay.shown.value} bridge=${VhalBridge.availableCached()} " +
                    "coastChosen=$coastChosen coastShowing=$coastShowing")
            }
        }, 15_000)
        main.postDelayed(alwaysWatch, 2000)
        DriveSide.init(this)
        // Switching the driving side moves the buttons to the other edge.
        DriveSide.onChange = { main.post { mirrorButtons() } }
        ButtonsHide.load(this)
        // Back: tap Back, long press Android's home (the car's own home screen).
        ProjectionKeys.onOwnerBack = { ownerTapped("a Back key") }
        addButton("back", "‹", 34f, "Back",
            // with the quick settings sheet up over an app, Back closes the sheet first (QuickStrip.kt)
            // over AutoKit Driftwood's key window has the focus (ProjectionKeys.kt): it steps aside so Back reaches the app
            tap = { ownerTapped("Back")
                // the Cameras page: Driftwood's floating window hears no Back from Android
                if (!QuickStrip.close() && !LiveCamera.back() && !InlayTest.back() && !ProjectionKeys.backPast(this) { performGlobalAction(GLOBAL_ACTION_BACK) })
                performGlobalAction(GLOBAL_ACTION_BACK) },
            long = { openFisker() })
        // Home: tap opens Nova, long press the car's own home screen.
        addButton("home", "⌂", 28f, "Home",
            tap = {
                QuickStrip.close()
                LiveCamera.leave()
                val placed = org.oceanlive.nova.ui.OreoPanel.usable()      // as [swap]
                if (!panelTap(returnOnly = true) || !placed) openNova("Nova button")
            },
            long = { openFisker() })
        // Swap: Nova <-> CoastPlay, also while driving (CoastPlaySwap.kt). Only while CoastPlay is installed.
        refreshSwapButton()
        // Voice: the listening panel shows in this service's own window, over other apps and the driving lock
        // (ui/VoiceOverlay.kt); the mic button above Back starts a voice command. Only while voice is on (Settings, Voice).
        // (Both overlays wait in a safe start after repeated crashes, CrashGuard.kt: the home screen's notice resumes them.)
        if (!org.oceanlive.nova.SafeStart.paused) org.oceanlive.nova.ui.VoiceOverlayWindow.install(this)
        // A phone call over other apps and the driving lock (ui/CallWindow.kt), where the Phone page is offered and on.
        org.oceanlive.nova.phone.Calls.start(this)
        if (!org.oceanlive.nova.SafeStart.paused) org.oceanlive.nova.ui.CallWindow.install(this)
        refreshMicButton()
        // Quick settings over other apps: the thin strip along the top edge, pull down for the sheet (QuickStrip.kt)
        if (!org.oceanlive.nova.SafeStart.paused) { QuickStrip.install(this); ChargeCard.install(this) }
        // "Hey Nova" (opt-in, Settings, Voice): follows the screen, calls and other recorders; listens only when allowed.
        // (after the first frame: when it listens it loads the voice model, which the start doesn't need)
        val svc = this
        org.oceanlive.nova.perf.Perf.afterFirstFrame { if (!destroyed) runCatching { org.oceanlive.nova.voice.WakeListener.start(svc) } }
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(this, packages, android.content.IntentFilter().apply {
                addAction(android.content.Intent.ACTION_PACKAGE_ADDED); addAction(android.content.Intent.ACTION_PACKAGE_REMOVED)
                addAction(android.content.Intent.ACTION_PACKAGE_CHANGED)          // turned off or on (CoastPlayOff)
                addAction(android.content.Intent.ACTION_PACKAGE_REPLACED); addDataScheme("package")
                addAction(android.content.Intent.ACTION_PACKAGE_CHANGED)      // CoastPlay may change its icon without an update
            }, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        }.onFailure { android.util.Log.w("NovaSwap", "package receiver", it) }
        runCatching {
            contentResolver.registerContentObserver(android.provider.Settings.Secure.getUriFor(android.provider.Settings.Secure.DEFAULT_INPUT_METHOD), false, imeObserver)
            contentResolver.registerContentObserver(android.provider.Settings.Secure.getUriFor(android.provider.Settings.Secure.ENABLED_INPUT_METHODS), false, imeObserver)
            imeObserved = true
        }
        runCatching {
            // sent by CoastPlay, a separate app, so it must be exported (goes with CoastPlaySwap.SHOW_NOVA)
            androidx.core.content.ContextCompat.registerReceiver(this, fromCoastPlay,
                android.content.IntentFilter(CoastPlaySwap.SHOW_NOVA), androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
        }.onFailure { android.util.Log.w("NovaSwap", "SHOW_NOVA receiver", it) }
        // Android restarted this service while CoastPlay was chosen: put it back the way it was, once the gear is
        // known (an unknown gear is not taken as Drive here). While driving the car's lock also brings it back.
        if (coastChosen) main.postDelayed(restore, 1500)
        // the car just started (this service starts with Android): climate AUTO, then FiPilot's speed warning page,
        // one after the other (climate hands over when it is done or skipped), each only if asked and in Park
        val fiPilotNext: () -> Boolean = { FiPilotShortcut.atStart(this, alive = { !destroyed }) { openFisker() } }
        ClimateAutoOnStart.attach(this, launch = { launchFiskerForAutomation() }, restore = { b, p -> restoreAfterAutomation(b, p) })
        // (never because only Driftwood started again: an update isn't a car start, CarStart.kt; nor later in the drive,
        // because Android connects this service once more)
        if (startOver || !CarStart.isStart(this)) DriveLog.add("Driftwood started again, not the car: what is set for a car start is left out")
        else if (ClimateAutoOnStart.enabled(this)) ClimateAutoOnStart.atStart(this, next = fiPilotNext)
        else if (FiPilotShortcut.enabled(this)) main.postDelayed({ if (!destroyed) fiPilotNext() }, ClimateAutoOnStart.START_DELAY_MS)
        main.postDelayed({ startOver = true }, START_OVER_MS)      // (not when this service ends before: the next one still has the start to do)
        CampingWindows.again()                                    // camping mode's windows, through this service from now on
    }

    /**
     * The owner asked for Fisker's screen (long press): Nova stays out of the way until it is opened again. Kept in
     * the preferences, so it holds if Android restarts this service while Fisker's app is in front.
     */
    private var fiskerChosen: Boolean
        get() {
            val p = getSharedPreferences("back_button", MODE_PRIVATE)
            // only for this start of the car: a new start begins on Nova again
            return p.getBoolean("fiskerChosen", false) && p.getString("fiskerChosenBootId", null) == bootId()
        }
        set(v) { getSharedPreferences("back_button", MODE_PRIVATE).edit().putBoolean("fiskerChosen", v).putString("fiskerChosenBootId", bootId()).apply() }
    /** This start of Android: the kernel's boot id, which a clock change does not move (wall-clock fallback). */
    private val bootIdCached: String by lazy {
        runCatching { java.io.File("/proc/sys/kernel/random/boot_id").readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: runCatching { android.provider.Settings.Global.getInt(contentResolver, android.provider.Settings.Global.BOOT_COUNT).toString() }.getOrNull()
            ?: ((System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime()) / 60_000).toString()
    }
    private fun bootId() = bootIdCached
    /**
     * CoastPlay was chosen with the swap button (or opened in Park): Nova's Drive overlay stays away. Kept like
     * [fiskerChosen], for this start of the car only.
     */
    private var coastChosen: Boolean
        get() {
            val p = getSharedPreferences("back_button", MODE_PRIVATE)
            return p.getBoolean("coastChosen", false) && p.getString("coastChosenBootId", null) == bootId()
        }
        set(v) { getSharedPreferences("back_button", MODE_PRIVATE).edit().putBoolean("coastChosen", v).putString("coastChosenBootId", bootId()).apply() }
    /** CoastPlay's drive window by its last answer to SHOW, and since when it has declined (CoastPlaySwap.DriveWindow). */
    private val driveWindow = CoastPlaySwap.DriveWindow { if (it != coastUpState.value) frontAtMs = android.os.SystemClock.elapsedRealtime(); coastUpState.value = it }
    /** CoastPlay confirmed its drive window is up. */
    private var coastShowing by driveWindow::showing
    /** Fisker's screen was the choice before CoastPlay, to go back to if CoastPlay can't show. */
    private var coastFromFisker = false
    /** The last time CoastPlay was opened from Driftwood, it was as an app with the gear unread (the Stock look's own keys). */
    private var coastUnreadApp = false
    /** A SHOW is waiting for CoastPlay's answer (a newer one replaces it). */
    private var showSeq = 0
    private var showPending = 0
    /** A SHOW went out since the last HIDE: CoastPlay's window may be up even without a confirmation. */
    private var showSent = false
    private var destroyed = false

    /** When the gear first read P during [restore] (elapsedRealtime), 0 while it doesn't. */
    private var restoreParkedSince = 0L
    /**
     * After Android restarted this service (a Driftwood update, a crash or ANR kill) with CoastPlay chosen: once the
     * gear is known, SHOW if driving, HIDE only on a P that holds (CoastPlaySwap.restoreStep), else look again. No
     * try limit: it used to give up silently after 60 s without car data. The 500 ms watch (alwaysWatch,
     * CoastPlaySwap.showDue) also brings SHOW back on its own.
     */
    private val restore: Runnable = object : Runnable {
        override fun run() {
            if (!coastChosen || destroyed) return
            val v = org.oceanlive.nova.Hub.state.value.vehicle
            val now = android.os.SystemClock.elapsedRealtime()
            val parkedNow = parked()
            if (!parkedNow) restoreParkedSince = 0L else if (restoreParkedSince == 0L) restoreParkedSince = now
            when (CoastPlaySwap.restoreStep(v != null, v != null && drivingKnown(), parkedNow, if (parkedNow) now - restoreParkedSince else 0L)) {
                CoastPlaySwap.Restore.SHOW -> { DriveLog.add("restart with CoastPlay chosen: driving, asking for its window"); if (!coastShowing && showPending == 0) coastWindow() }
                CoastPlaySwap.Restore.HIDE -> sendHide()   // a drive window left from before goes; CoastPlay may still be open as an app
                CoastPlaySwap.Restore.WAIT -> main.postDelayed(this, 2000)
            }
        }
    }
    /** When the last SHOW went out (elapsedRealtime; 0: none yet in this service). */
    private var lastShowAt = 0L

    /** The CoastPlay build the owner actually opened (both may be installed), else the first installed one. */
    private var coastPkg: String?
        get() = getSharedPreferences("back_button", MODE_PRIVATE).getString("coastPkg", null)
        set(v) { getSharedPreferences("back_button", MODE_PRIVATE).edit().putString("coastPkg", v).apply() }
    private fun coastPackage(): String? {
        // cached until a CoastPlay package is added, replaced or removed ([packages]) or the chosen build changes:
        // it was a PackageManager call on the main thread on every window change and heartbeat
        val chosen = coastPkg
        coastCache?.let { (forChosen, pkg) -> if (forChosen == chosen) return pkg }
        val pkg = chosen?.takeIf { p -> CoastPlaySwap.genuine(packageManager, p) } ?: CoastPlaySwap.installed(packageManager)
        coastCache = chosen to pkg
        return pkg
    }
    /** (coastPkg it was worked out for, the answer), or null: see [coastPackage]. */
    @Volatile private var coastCache: Pair<String?, String?>? = null
    /** Whether a CoastPlay package can show its drive window, per package; cleared with [coastCache]. */
    private val canDriveCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    /** Whether a package is CoastPlay itself (its maintainer's signature), per package; cleared with [coastCache]. */
    private val genuineCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private fun genuineCoast(pkg: String) = genuineCache.getOrPut(pkg) { CoastPlaySwap.genuine(packageManager, pkg) }

    /** Tells CoastPlay ([to], or the build in use) to take its drive window away (safe to repeat). */
    private fun sendHide(to: String? = null) {
        showSent = false
        val pkg = to ?: coastPackage() ?: return
        runCatching { sendBroadcast(CoastPlaySwap.intent(pkg, show = false, parked = parked(), from = packageName)) }
    }
    private fun coastCanDrive() = coastPackage()?.let { canDrive(it) } == true
    private fun canDrive(pkg: String) = canDriveCache.getOrPut(pkg) { CoastPlaySwap.canDrive(packageManager, pkg) }
    private val front get() = when {
        coastChosen -> CoastPlaySwap.Front.COASTPLAY
        fiskerChosen -> CoastPlaySwap.Front.FISKER
        else -> CoastPlaySwap.Front.NOVA
    }
    private var lastBounce = 0L        // when Nova last handed back to Fisker's screen
    /**
     * Nova is being opened on purpose (Home button, back in Park, car start): until it is in front, another app the
     * owner opens instead is, or [NOVA_ASKED_MS] passed (it never came up: a later one is not on purpose any more).
     */
    private var novaAsked: Boolean
        get() = novaAskedAt != 0L && android.os.SystemClock.elapsedRealtime() - novaAskedAt < NOVA_ASKED_MS
        set(v) { novaAskedAt = if (v) android.os.SystemClock.elapsedRealtime() else 0L }
    private var novaAskedAt = 0L

    /**
     * Every activity this service opens goes to the main screen (display 0), named explicitly: these launches also
     * come from the climate display strip (page 2, icc/ClimateOverlay.kt), and the climate display must never get one.
     */
    private fun startMain(i: android.content.Intent) {
        // the main screen already there: to the front as it is, not a second task beside it (icc/MainTasks.kt)
        if (MainTasks.frontExisting(this, i)) return
        i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        if (android.os.Build.VERSION.SDK_INT >= 26)
            startActivity(i, android.app.ActivityOptions.makeBasic().setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY).toBundle())
        else startActivity(i)
    }

    /** [askedBy]: the CoastPlay build that asked for it ("show_fisker"), null for the owner's own press in Driftwood. */
    private fun openFisker(askedBy: String? = null) {
        // Fisker's launcher hidden (or gone): there is no Fisker screen to hand over to. Nothing changes (not
        // "Fisker chosen", which would switch off Driftwood's drive overlay and keep-on-top for the rest of the boot)
        val i = runCatching { packageManager.getLaunchIntentForPackage(FISKER) }.getOrNull()
        if (i == null) {
            DriveLog.add("Fisker's screen asked for, but Fisker's launcher isn't on this car: nothing changed")
            org.oceanlive.nova.message.Messages.show(this, FISKER_MISSING)
            return
        }
        LiveCamera.leave()                                      // a side camera's late close would end a view opened on Fisker's screen
        leaveCoastPlay()
        // also for a window CoastPlay put up without being asked, which Driftwood doesn't know of (leaveCoastPlay sends no
        // HIDE then): Fisker's screen would open under it
        if (askedBy != null) sendHide(askedBy)
        asked()
        fiskerChosen = true
        novaAsked = false
        DriveOverlay.hide(this)
        // nothing opens over the camera: CoastPlay may ask just as the car goes into Reverse. (In a car without CoastPlay only
        // the owner's own long press gets here: at once, as ever.)
        if (reversing() && (askedBy != null || coastPackage() != null)) {
            DriveLog.add("-> not now (Reverse, the camera shows): Fisker's screen once out of Reverse")
            askedInReverse = CoastPlaySwap.Front.FISKER; askedInReverseBy = askedBy
            return
        }
        askedInReverse = null
        keepBluetoothPlaying()
        if (runCatching { startMain(i) }.isFailure) {
            performGlobalAction(GLOBAL_ACTION_HOME)
        }
    }

    /**
     * Nova or Fisker's screen, asked for in Reverse, when nothing may open: done once out of it ([alwaysWatch]), in any gear.
     * Without it the car's lock goes in Park and CoastPlay's app, under it, is what comes up. The last wish counts, and so
     * does an app the owner opens meanwhile (P can be read up to 10 s late). Not kept over a restart of this service.
     */
    private var askedInReverse: CoastPlaySwap.Front? = null
        set(v) { field = v; raisedInReverse = null }
    /** The CoastPlay build that asked for Fisker's screen, see [openFisker]. */
    private var askedInReverseBy: String? = null
    /** Nobody asked for Nova: it would have come up by itself ([openNova], auto), for this reason. Set after [askedInReverse]. */
    private var raisedInReverse: String? = null

    /** Out of Reverse: what was asked for in it. */
    private fun doneAfterReverse() {
        val front = askedInReverse ?: return
        val by = askedInReverseBy; val byItself = raisedInReverse
        askedInReverse = null; askedInReverseBy = null
        DriveLog.add("-> out of Reverse: $front, " + (byItself ?: "as asked in it"))
        if (front == CoastPlaySwap.Front.FISKER) openFisker(by)
        else if (byItself != null) {
            // still an automatic raise: through its one gate (it would fight a home screen that isn't Driftwood), and never
            // over a CoastPlay opened meanwhile. Where the car's lock covers apps, Nova's window
            if (coastChosen) return
            if (onlyWindowsShow()) NovaLaunch.auto(this, byItself) { prepareNova(byItself); showOverlay() }
            else openNova(byItself, auto = true)
        } else if (CoastPlaySwap.novaCanShow(onlyWindowsShow(), DriveOverlay.enabled(this), org.oceanlive.nova.SafeStart.paused)) novaFromCoast()
    }

    /**
     * Fisker's app to the front for an automation (climate AUTO): unlike [openFisker] it changes nothing the owner
     * chose (Fisker's screen, Nova, CoastPlay), so Nova's own front-app logic is as before once the run ends.
     */
    private fun launchFiskerForAutomation() {
        LiveCamera.leave()
        keepBluetoothPlaying()
        val i = packageManager.getLaunchIntentForPackage(FISKER) ?: return
        runCatching { startMain(i) }
    }

    /**
     * After an automation: back to what was in front before. Nothing while not in Park (the driving logic owns the
     * screen then). Fisker's screen stays only if it was really the choice (chosen, floating Nova over it, or Nova
     * not replacing Fisker's home); at car start Fisker's home may have come up by itself, and Nova takes over then.
     */
    private fun restoreAfterAutomation(before: String?, openedPanel: Boolean): String {
        if (!parked()) return "not in Park: the screen is left to the driving logic"
        val fiskerActive = runCatching { rootInActiveWindow }.getOrNull()?.let { r ->
            try { r.packageName?.toString() == FISKER } finally { runCatching { r.recycle() } }
        } == true
        return when {
            before == FISKER && (fiskerChosen || floating() || !DriveOverlay.replacesHome(this)) ->
                if (openedPanel && fiskerActive) { performGlobalAction(GLOBAL_ACTION_BACK); "Back (Fisker's screen was in front)" }
                else "Fisker's screen stays"
            before == null || before == packageName || before == FISKER ->
                if (openNova("climate AUTO done", auto = true)) "Driftwood" else "Fisker's screen stays (Driftwood isn't the home screen)"
            else -> {
                val i = packageManager.getLaunchIntentForPackage(before)
                if (i != null && runCatching { startMain(i) }.isSuccess) "back to $before"
                else { openNova("climate AUTO done, $before didn't open", auto = true); "Driftwood ($before didn't open)" }
            }
        }
    }

    /**
     * Fisker's app switches the car's audio to its own last source when it comes to the front, which stops
     * Bluetooth. If Bluetooth was playing, it's started again once Fisker's app has opened (and checked again).
     */
    private fun keepBluetoothPlaying() {
        val wasPlaying = org.oceanlive.nova.media.BluetoothAudio.source.value == org.oceanlive.nova.media.BluetoothAudio.Source.BLUETOOTH &&
            org.oceanlive.nova.media.Media.now.value?.playing == true
        if (!wasPlaying) return
        for (delay in listOf(1500L, 4000L)) main.postDelayed({
            if (org.oceanlive.nova.media.Media.now.value?.playing != true) org.oceanlive.nova.media.BluetoothAudio.play()
        }, delay)
    }

    /**
     * Nova's main screen to the front. [auto]: nobody tapped anything (Fisker's home came up by itself, back in Park,
     * after an automation, a rotation wait): it goes only if NovaLaunch's arbiter agrees (Driftwood is the default
     * home, no home fight going on; HomeArbiter.kt), and nothing else changes when it doesn't; in Reverse once out of it
     * ([doneAfterReverse]). The owner's own taps (Home button, swap, quick settings) always go. Returns whether Nova is
     * coming up.
     */
    private fun openNova(reason: String, auto: Boolean = false): Boolean {
        if (auto && reversing()) {
            // what the owner asked for in this Reverse comes first
            if (askedInReverse == null) {
                DriveLog.add("-> not now (Reverse, the camera shows): Nova once out of Reverse ($reason)")
                askedInReverse = CoastPlaySwap.Front.NOVA; raisedInReverse = reason
            }
            return true
        }
        if (!auto) ownerTapped(reason)                   // the owner's own tap: AutoKit no longer waits to come back
        val i = packageManager.getLaunchIntentForPackage(packageName) ?: return false
        i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        if (auto) {
            // one gate for every automatic raise: never fights a default home that isn't Driftwood (NovaLaunch.auto)
            return NovaLaunch.auto(this, reason) { prepareNova(reason); startMain(i) }
        }
        prepareNova(reason)
        // one launch per moment: a burst (Home tapped twice, the sheet's tab and the Home button) is one (NovaLaunch.kt)
        return NovaLaunch.start { startMain(i) }
    }

    private fun prepareNova(reason: String) {
        android.util.Log.i("NovaFront", "Nova to the front: $reason (last in front: $lastPkg)")
        DriveLog.add("-> Nova to the front: $reason")
        asked()
        leaveCoastPlay()
        fiskerChosen = false
        novaAsked = true
        askedInReverse = null
    }

    private fun parked() = org.oceanlive.nova.car.Driving.parked(org.oceanlive.nova.Hub.state.value.vehicle)

    /** Back in Park for CoastPlay's drive window: not a P still read just after the lock came up (CoastPlaySwap.parkHeld). */
    private fun coastParked() = CoastPlaySwap.parkHeld(parked(), coastShowing, lockUp, android.os.SystemClock.elapsedRealtime() - lockUpAt)

    /** Driving is KNOWN (gear D or a real speed, held; car/DriveConfirm), read fresh from the car's latest data. */
    private fun drivingKnown(): Boolean {
        val v = org.oceanlive.nova.Hub.state.value.vehicle
        val was = org.oceanlive.nova.car.DriveConfirm.now.driving
        val now = org.oceanlive.nova.car.DriveConfirm.update(v?.gear, v?.speedCentiKmh, android.os.SystemClock.elapsedRealtime())
        if (now != was) DriveLog.add(if (now) "driving confirmed (gear ${gearNow()})" else "driving no longer confirmed (gear ${gearNow()})")
        return now
    }

    /** See [CoastPlaySwap.onlyWindowsShow]. In Reverse always: with Demo on the gear below is the sample car's P. */
    private fun onlyWindowsShow(): Boolean {
        val v = org.oceanlive.nova.Hub.state.value.vehicle
        return reversing() || CoastPlaySwap.onlyWindowsShow(v?.gear, v?.speedCentiKmh, lockUp)
    }
    /** The same, and with the lock up whatever the gear says: Demo's sample car always reads P. */
    private fun windowOnly() = lockUp || onlyWindowsShow()
    private fun gearNow() = org.oceanlive.nova.Hub.state.value.vehicle?.gear ?: "none"

    /** The swap button: CoastPlay if Nova (or Fisker's screen) is in front, else Nova. */
    // In the freeform layout the activity owns both sizes. A second launch would
    // just focus its current task and leave the size and return controls unchanged.
    private fun panelTap(returnOnly: Boolean): Boolean =
        panelReachable() && PanelShortcut.current.tap(returnOnly)

    /** Apps show here, also while driving as long as the car's lock isn't up, and nothing of ours lies over them. */
    private fun panelReachable() = !lockUp && !reversing() && !DriveOverlay.showing && !coastShowing

    /** CoastPlay stands in Driftwood's own window and can be seen there: it needs no driving window. */
    private fun panelHolds() = org.oceanlive.nova.ui.HeldPanel.held && !lockUp

    /** ... and that screen is in front, or CoastPlay goes back there by itself ([panelDue]): nothing else of either is opened for it. */
    private fun panelKeeps() = CoastPlaySwap.panelKeeps(org.oceanlive.nova.ui.HeldPanel.held, panelCovered, lockUp, ownInFront())

    private fun swap() {
        LiveCamera.leave()                                      // the car's picture would lie over CoastPlay
        val placed = org.oceanlive.nova.ui.OreoPanel.usable()
        if (panelTap(returnOnly = false)) {
            if (!placed) openNova("swap button")                // the gear isn't read: out of full screen without CoastPlay's place in the page
            return
        }
        if (tallPanel()) return
        if (toDriftwood()) novaFromCoast() else openCoastPlay()
    }

    /**
     * CoastPlay from the floating Nova, or from a page of Driftwood's that has no panel: also then in Driftwood's own tall window,
     * above the climate bar. False: not now, it opens as ever.
     */
    private fun tallPanel(): Boolean {
        val projection = org.oceanlive.nova.ui.HomeProjection
        if (!projection.localPanel() || front != CoastPlaySwap.Front.NOVA || lockUp || coastShowing ||
            org.oceanlive.nova.SafeStart.paused || org.oceanlive.nova.Demo.gearIsSample || coastPackage() == null ||
            !org.oceanlive.nova.ui.OreoPanel.usable() || !DriveOverlay.showing && !org.oceanlive.nova.update.NovaFront.activityResumed) return false
        forgetPanel()
        projection.hostComes(tall = true)
        if (DriveOverlay.showing) pauseForPanel()
        return true
    }

    /** Where a tap on the swap button leads. A CoastPlay in Home's panel, touched or not, gets the whole screen. */
    private fun toDriftwood(): Boolean {
        val inPanel = CoastPlaySwap.inPanel(look, android.os.SystemClock.elapsedRealtime(), org.oceanlive.nova.ui.HomeProjection.inPanel, coastShowing)
        return CoastPlaySwap.target(shown(), inPanel) == CoastPlaySwap.Front.NOVA
    }

    /** What the driver sees now ([CoastPlaySwap.shown]). */
    private fun shown() = CoastPlaySwap.shown(look, front, askedAt, android.os.SystemClock.elapsedRealtime(), DriveOverlay.showing, coastShowing, packageName)
    /** CoastPlay is the choice, or it is what is on the screen. */
    private fun onCoast() = coastChosen || shown() == CoastPlaySwap.Front.COASTPLAY
    /** When one of the two (or Fisker's screen) was last opened from here. */
    @Volatile private var askedAt = 0L
    private fun asked() { askedAt = android.os.SystemClock.elapsedRealtime() }

    /** What Android last said is on the screen. */
    @Volatile private var look: CoastPlaySwap.Look? = null
    private var lookSaid: String? = null
    private val looking = java.util.concurrent.atomic.AtomicBoolean()
    private val looker = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "swap-look").apply { isDaemon = true } }
    /** Whose each window is, by its number: that is asked of the app itself, so once per window only. Used in [looker] alone. */
    private val owners = HashMap<Int, String>()

    /** Asks Android what is on the screen (never on the main thread: an app may be slow to answer); the swap button follows. */
    private fun lookAgain() {
        if (destroyed || buttons.none { it.tag == "swap_" } || !looking.compareAndSet(false, true)) return
        runCatching {
            looker.execute {
                val got = runCatching { lookNow() }.getOrNull()
                looking.set(false)
                if (got != null) main.post {
                    if (destroyed) return@post
                    look = got; swapLabel()
                    // for the kept log: where what is on the screen isn't what was opened from here
                    val word = "${shown()} (chosen $front, uppermost ${got.app}${if (got.coastWindow) ", CoastPlay's window" else ""})"
                    if (shown() != front && word != lookSaid) DriveLog.add("on the screen: $word")
                    lookSaid = if (shown() != front) word else null
                }
            }
        }.onFailure { looking.set(false) }
    }

    private fun lookNow(): CoastPlaySwap.Look {
        val at = android.os.SystemClock.elapsedRealtime()
        val all = windows
        try {
            val high = resources.displayMetrics.heightPixels
            val ids = HashSet<Int>()
            val seen = all.mapNotNull { w ->
                val app = w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
                if (!app && w.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM) return@mapNotNull null
                val tall = android.graphics.Rect().also { w.getBoundsInScreen(it) }.height()
                if (!app && tall < high / 2) return@mapNotNull null          // bars and notices
                ids += w.id
                val owner = owners[w.id] ?: w.root?.let { r -> try { r.packageName?.toString() } finally { r.recycle() } }?.also { owners[w.id] = it }
                Triple(w.type, w.layer, owner) to tall
            }
            owners.keys.retainAll(ids)
            val app = DriveOverlay.frontOf(seen.map { it.first })
            return CoastPlaySwap.Look(app,
                coastWindow = seen.any { it.first.first != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && it.first.third in CoastPlaySwap.PACKAGES },
                whole = (seen.filter { it.first.third == app }.maxByOrNull { it.first.second }?.second ?: 0) >= high * 9 / 10, at = at)
        } finally { all.forEach { runCatching { it.recycle() } } }
    }

    /** Back to Nova from CoastPlay. While driving the lock is already in front, so Nova's window comes up at once. */
    private fun novaFromCoast() {
        if (!onlyWindowsShow() || panelHolds() && !reversing()) { DriveOverlay.hide(this); openNova("swap button"); return }
        // a window CoastPlay put up without being asked: leaveCoastPlay knows of none and sends no HIDE
        if (!coastChosen && look?.coastWindow == true) sendHide()
        asked()
        leaveCoastPlay()
        fiskerChosen = false
        novaAsked = true
        askedInReverse = if (reversing()) CoastPlaySwap.Front.NOVA else null
        showOverlay()
    }

    /**
     * CoastPlay to the front. In Park it opens as an app; while driving the car's lock covers apps, so CoastPlay is
     * asked to show its own window, and Nova's goes once CoastPlay confirms. [unreadAsPark]: a gear that isn't read
     * opens the app too, unless the car is known to drive or its lock is up ([windowOnly]).
     */
    /** [fromPage]: a page of Driftwood's asks, not the floating button: then never over the car's camera. */
    private fun openCoastPlay(unreadAsPark: Boolean = false, fromPage: Boolean = false) {
        val pkg = coastPackage() ?: return
        coastPkg = pkg
        askedInReverse = null
        if (!lockUp) forgetPanel()                              // the driver's own choice now
        asked()
        coastUnreadApp = unreadAsPark && !parked() && !windowOnly()
        if (parked() || coastUnreadApp) {
            val i = packageManager.getLaunchIntentForPackage(pkg)
            if (fromPage && carsCamera()) { askedAt = 0L; return }      // (looking it up takes a moment)
            if (i == null || runCatching { startMain(i) }.isFailure) {
                DriveLog.add("-> CoastPlay ($pkg) didn't open")   // the plain launch would fail the same way
                askedAt = 0L
                return
            }
            chooseCoast()
            coastPressedAt = android.os.SystemClock.uptimeMillis()
            stepAsideFor(pkg, whole = true)
        } else if (!canDrive(pkg)) {
            // the button itself says so: a toast would be hidden under Nova's Drive overlay
            buttons.firstOrNull { it.tag == "swap_" }?.let { b ->
                b.foreground = null; (b as? TextView)?.let { it.text = org.oceanlive.nova.ui.Lang.t("P"); style(it, size) }; b.contentDescription = org.oceanlive.nova.ui.Lang.t("CoastPlay opens in Park only")
                swapSaysPark = true
                main.removeCallbacks(swapSaid); main.postDelayed(swapSaid, 2000)
            }
        } else {
            if (fromPage && carsCamera()) { askedAt = 0L; return }
            chooseCoast()
            coastWindow()
        }
    }
    private fun carsCamera() = reversing() || org.oceanlive.nova.ui.OreoPanel.carShowsCamera()

    /** When the driver last opened CoastPlay as an app here (uptime, as an event's own time). */
    private var coastPressedAt = 0L

    private fun chooseCoast() {
        main.removeCallbacks(rotationWatch); main.removeCallbacks(novaOverCoast)
        // Fisker's own screen is what is under the lock only when the swap comes from it while driving
        coastFromFisker = fiskerChosen && !parked() && lastPkg == FISKER
        fiskerChosen = false; novaAsked = false
        coastChosen = true
        driveWindow.settled(); main.removeCallbacks(askAgain)   // a new choice: its own time to wait for CoastPlay
        swapLabel()
    }

    /**
     * While driving: asks CoastPlay for its window. Nova's own window stays (or comes up) until CoastPlay confirms;
     * without a confirmation within [CoastPlaySwap.SHOW_TIMEOUT_MS], Nova stays. While CoastPlay's window is up the same request
     * repeats every [CoastPlaySwap.HEARTBEAT_MS] as a check that it is still there: a CoastPlay that crashed or was updated is
     * started again and shows its window again, or Nova comes back. Back in Park, CoastPlay opens as an app.
     */
    private fun coastWindow() {
        DriveLog.add("-> asking CoastPlay for its drive window")
        val pkg = coastPackage()
        if (pkg == null || !canDrive(pkg)) { coastFailed(); return }
        if (reversing()) {
            // never over the camera (heartbeat, a lock repeat, the swap button): asked again once out of Reverse
            DriveLog.add("-> not now (Reverse, the camera shows): CoastPlay's window once out of Reverse")
            coastAside()                                             // the window may be up already (heartbeat)
            return
        }
        val seq = ++showSeq
        showPending = seq
        // never just the lock screen while waiting (Fisker's own screen, allowed while driving, stays instead). Only
        // if CoastPlay hasn't answered within COVER_AFTER_MS: building Nova's full window on the main thread just to
        // cover a wait that CoastPlay usually answers in well under a second blocked touches for seconds (the ANR of
        // 15 Dec, 2.0, right after the self-update while Android was still compiling Driftwood).
        if (!coastShowing && !DriveOverlay.showing) {
            main.postDelayed({
                if (!destroyed && showPending == seq && coastChosen && !coastShowing && !coastParked()) coverAsking()
            }, COVER_AFTER_MS)
        }
        val result = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) {
                if (destroyed) return
                val ok = resultCode == android.app.Activity.RESULT_OK
                if (seq != showPending || !coastChosen) {
                    // a late answer (timed out, or the owner went elsewhere): a window it put up must not stay
                    if (ok && showPending == 0 && !coastShowing) sendHide()
                    if (seq == showPending) showPending = 0
                    return
                }
                showPending = 0
                if (!ok && !driveWindow.declined) DriveLog.add("CoastPlay SHOW not confirmed, result=$resultCode lock=$lockUp overlay=${DriveOverlay.showing}")
                driveWindow.answered(ok, android.os.SystemClock.elapsedRealtime())
                if (!ok) { coastDeclined(); return }
                main.removeCallbacks(askAgain)
                if (reversing()) { coastAside(); return }             // Reverse came first: not over the camera until the next look at the gear
                if (parked()) { main.post(watchParkCoast); return }   // Park came first: app instead
                DriveOverlay.hide(this@BackButtonService)
                main.removeCallbacks(heartbeat); main.postDelayed(heartbeat, CoastPlaySwap.HEARTBEAT_MS)   // counted from the answer
            }
        }
        showSent = true
        lastShowAt = android.os.SystemClock.elapsedRealtime()
        if (runCatching {
                sendOrderedBroadcast(CoastPlaySwap.intent(pkg, show = true, parked = false, from = packageName),
                    null, result, main, android.app.Activity.RESULT_CANCELED, null, null)
            }.isFailure) { showPending = 0; coastFailed(); return }
        main.postDelayed({ if (!destroyed && showPending == seq) { showPending = 0; coastFailed() } }, CoastPlaySwap.SHOW_TIMEOUT_MS)
        main.removeCallbacks(watchParkCoast); main.postDelayed(watchParkCoast, 1000)
    }

    /** While CoastPlay's window is up and the car drives: is it still there? */
    private val heartbeat: Runnable = Runnable {
        if (coastChosen && coastShowing && !parked() && showPending == 0) coastWindow()
    }

    /**
     * CoastPlay answered SHOW with something other than OK: it has nothing to show (no phone session yet, or it ended
     * while its window was up, which the heartbeat's SHOW finds out). While
     * driving the choice stays for a while (CoastPlaySwap.declinedStep): Nova's window covers the lock, no HIDE, and
     * SHOW goes again every heartbeat until CoastPlay answers OK, in Reverse once out of it. Back in Park it opens as an
     * app ([coastAsApp]). Too long: as before ([coastFailed]).
     */
    private fun coastDeclined() {
        main.removeCallbacks(heartbeat)                              // [askAgain] asks from here on
        if (declinedNext() != CoastPlaySwap.Declined.ASK_AGAIN) return
        DriveLog.add("-> CoastPlay has no drive window yet: asking again in ${CoastPlaySwap.HEARTBEAT_MS / 1000} s")
        coverAsking()
        main.removeCallbacks(askAgain); main.postDelayed(askAgain, CoastPlaySwap.HEARTBEAT_MS)
    }

    /** See [coastDeclined]. */
    private val askAgain: Runnable = Runnable {
        if (destroyed || !coastChosen || showPending != 0 || !driveWindow.declined || coastAfterReverse) return@Runnable
        if (declinedNext() == CoastPlaySwap.Declined.ASK_AGAIN) coastWindow()
    }

    /** What a declined drive window comes to now (CoastPlaySwap.declinedStep): done here, but for ASK_AGAIN, the caller's. */
    private fun declinedNext(): CoastPlaySwap.Declined {
        val step = CoastPlaySwap.declinedStep(coastParked(), reversing(), driveWindow.declinedForMs(android.os.SystemClock.elapsedRealtime()),
            asApp = coastIsApp())
        when (step) {
            CoastPlaySwap.Declined.ASK_AGAIN -> {}
            CoastPlaySwap.Declined.PARK -> coastAsApp()               // also over Fisker's screen, without Nova's window
            CoastPlaySwap.Declined.AFTER_REVERSE -> coastAside()
            // ending the choice later would do it under the open app, and Fisker's screen would come up over it
            CoastPlaySwap.Declined.IS_APP -> { driveWindow.settled(); coastFromFisker = false; main.removeCallbacks(askAgain) }
            CoastPlaySwap.Declined.GIVE_UP -> coastFailed()
        }
        return step
    }

    /** Nova's window while CoastPlay's is asked for (CoastPlaySwap.coverWhileAsking). Just after the lock came up, P may still be read. */
    private fun coverAsking() {
        if (settingsAskedAt != 0L && android.os.SystemClock.elapsedRealtime() - settingsAskedAt < SETTINGS_ASKS_MS) return
        if (CoastPlaySwap.coverWhileAsking(lockUp || onlyWindowsShow(), coastFromFisker, lastPkg == FISKER, lockUp, coastIsApp())) showOverlay()
    }
    /** When a question of Android's Settings (a phone's pairing code) came up while CoastPlay's window was asked for, 0 once it's gone. */
    private var settingsAskedAt = 0L

    /** CoastPlay's own app is what is on screen (CoastPlaySwap.openAsApp). */
    private fun coastIsApp() = CoastPlaySwap.openAsApp(lastPkg, lockUp, DriveOverlay.showing)

    /** CoastPlay's window is asked for and none of it is on screen. */
    private fun coastAsked() = coastChosen && !coastShowing && (driveWindow.declined || showPending != 0)

    /**
     * Reverse: CoastPlay never looks at the gear, so its drive window (up, about to come up, or left from before Driftwood
     * restarted) goes for the camera. It is asked for again once out of Reverse ([alwaysWatch]).
     */
    private fun coastAside() {
        sendHide()
        coastShowing = false; showPending = 0
        main.removeCallbacks(heartbeat); main.removeCallbacks(askAgain)
        hiddenThisReverse = true
        coastAfterReverse = true
    }
    /**
     * HIDE went in this Reverse. Apart from [coastAfterReverse], which an app the driver opens clears: P can be read up to
     * 10 s after Reverse, and a second [coastAside] then would bring CoastPlay up over that app.
     */
    private var hiddenThisReverse = false

    /**
     * CoastPlay did not show its window: back to what was there before (Fisker's screen, or Nova), so the owner
     * never sees just the lock screen.
     */
    private fun coastFailed() {
        DriveLog.add("-> CoastPlay didn't show its drive window")
        if (coastShowing || showSent) sendHide()                     // also a window that might still come up late
        coastChosen = false; coastShowing = false
        driveWindow.settled(); main.removeCallbacks(askAgain)
        main.removeCallbacks(heartbeat)
        swapLabel()
        // Fisker's app is allowed while driving, but nothing opens in Reverse (Nova's window waits for the end of it)
        if (coastFromFisker && !parked() && !reversing()) { coastFromFisker = false; openFisker(); return }
        coastFromFisker = false
        if (onlyWindowsShow() && !coastIsApp()) showOverlay()
    }

    /** Back in Park with CoastPlay's drive window up, or still asked for: CoastPlay opens as an app ([coastAsApp]). */
    private val watchParkCoast: Runnable = object : Runnable {
        override fun run() {
            if (!coastChosen) return
            if (panelCovered && !lockUp && ownInFront()) { if (coastParked()) panelOwed = true; main.postDelayed(this, 1000); return }   // back to its window instead (panelDue)
            if (!coastParked()) { main.postDelayed(this, 1000); return }
            if (!driveWindow.wanted) return                           // already an app (or never a window)
            coastAsApp()
        }
    }

    /**
     * In Park: CoastPlay opens as an app, as chosen, then its drive window (or one that might still come up) goes.
     * Whichever watch saw Park first does it, once: an [askAgain] still due would end the choice under the open app.
     */
    private fun coastAsApp() {
        if (panelKeeps()) {
            DriveLog.add("-> parked: CoastPlay stays in Driftwood's window")
            if (org.oceanlive.nova.ui.HeldPanel.held) { leaveCoastPlay(); DriveOverlay.hide(this) }   // (else [panelBack] does both)
            else panelOwed = true
            return
        }
        showPending = 0
        coastPackage()?.let { pkg -> packageManager.getLaunchIntentForPackage(pkg)?.let {
            // Nova's window goes here: a CoastPlay already in front changes no window, so no event would take it away
            runCatching { startMain(it) }.onSuccess { DriveOverlay.hide(this) }
        } }
        coastShowing = false; driveWindow.settled(); coastAfterReverse = false
        coastFromFisker = false                                       // CoastPlay is what is under the lock from now on
        main.removeCallbacks(watchPark); main.removeCallbacks(watchParkCoast)
        main.removeCallbacks(askAgain); main.removeCallbacks(heartbeat)
        sendHide()
    }

    /** Leaving CoastPlay for Nova or Fisker's screen: CoastPlay takes its drive window away. */
    private fun leaveCoastPlay() {
        coastAfterReverse = false      // left while it had stepped aside for the camera: it doesn't come back after Reverse
        if (!coastChosen && !coastShowing && !showSent) return
        coastChosen = false; coastShowing = false; showPending = 0; coastFromFisker = false
        driveWindow.settled(); main.removeCallbacks(askAgain)
        main.removeCallbacks(heartbeat)
        swapLabel()
        sendHide()
    }

    /**
     * This service just started and nobody has switched apps since (Driftwood updated itself with Apple Music in front):
     * Android is asked which app has the screen, for [frontApp] only (whose the car's keys are: icc/CarKeyLogReader.kt);
     * [frontPackage] waits for the next window as before. Only the window's owner is read, nothing in it.
     */
    private fun lookForFront(tries: Int = 5) {
        if (destroyed || lastPkg != null) return                       // a window came up since: that says it
        val found = appInFront()
        if (found != null) { frontIs(found); DriveLog.add("in front as the service started: $found") }
        else if (tries > 0) main.postDelayed({ lookForFront(tries - 1) }, 1_000)
    }

    /**
     * Driftwood started again while CoastPlay stood in Home's panel: Android leaves it there alone, over the wallpaper.
     * Home comes back under it, once the gear is read and only in Park. A CoastPlay on the whole screen stays.
     */
    private fun homeUnderCoastPlay(tries: Int = 10) {
        if (destroyed || org.oceanlive.nova.ui.HomeProjection.home != null) return
        val gear = org.oceanlive.nova.Hub.state.value.vehicle?.gear
        if (gear == null || gear == org.oceanlive.nova.link.Gear.UNKNOWN) {
            if (tries > 0) main.postDelayed({ homeUnderCoastPlay(tries - 1) }, 1_000)
            return
        }
        if (CoastPlaySwap.homeMissing(parked(), appInFront(), frontHeight(), resources.displayMetrics.heightPixels)) openNova("CoastPlay's panel without Home", auto = true)
    }

    /** How high the uppermost app window is. */
    private fun frontHeight(): Int? = runCatching {
        val all = windows
        try {
            all.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }
                ?.let { w -> android.graphics.Rect().also { w.getBoundsInScreen(it) }.height() }
        } finally { all.forEach { runCatching { it.recycle() } } }
    }.getOrNull()

    /** The app whose screen is uppermost, asked of Android itself (it may have to wait for that app). Null: not known. */
    private fun appInFront(): String? = runCatching {
        val all = windows
        try {
            DriveOverlay.frontOf(all.map { w ->
                Triple(w.type, w.layer, if (w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) w.root?.let { r -> try { r.packageName?.toString() } finally { r.recycle() } } else null)
            })
        } finally { all.forEach { runCatching { it.recycle() } } }
    }.getOrNull()

    /**
     * CoastPlay was opened as an app in Park, under Nova's floating window. That goes with the event of CoastPlay's screen,
     * which Android brings a second late (back_button_service.xml), and one that ran already only says that some view of its
     * has the focus, which ends nothing: asked here instead. Never while driving: there CoastPlay's own window says when it
     * is up ([coastWindow]). [whole]: chosen by the driver, so one that stands in Home's panel gets the whole screen.
     */
    private fun stepAsideFor(pkg: String, whole: Boolean = false) {
        val panel = whole && org.oceanlive.nova.ui.HomeProjection.localPanel()
        if (!CoastPlaySwap.stepsAside(DriveOverlay.showing, coastChosen, parked()) && !panel) return
        // the event of the screen that a press waits for changes nothing
        if (!whole && android.os.SystemClock.elapsedRealtime() < asideUntil) return
        val turn = ++asideTurn
        asideUntil = android.os.SystemClock.elapsedRealtime() + COAST_LOOKS_MS
        if (panel) org.oceanlive.nova.ui.HomeProjection.leavePanel()       // one still being placed would take it back
        kotlin.concurrent.thread(isDaemon = true, name = "coast-front") {
            fun mine() = !destroyed && turn == asideTurn && coastChosen
            val enlarged = panel && mine() && kotlinx.coroutines.runBlocking { org.oceanlive.nova.ui.OreoPanel.enlarge() }
            if (!enlarged) Thread.sleep(COAST_FIRST_MS)           // CoastPlay's first screen only starts its CarPlay one
            val until = android.os.SystemClock.elapsedRealtime() + COAST_LOOKS_MS
            while (mine() && (panel || DriveOverlay.showing) && android.os.SystemClock.elapsedRealtime() < until) {
                // (a notice of Android's own over it hides its name: moved out of the panel, Home without the focus says it too)
                if (appInFront() == pkg || (enlarged && org.oceanlive.nova.ui.HomeProjection.home?.focused == false)) {
                    main.post {
                        if (!mine() || !parked()) return@post
                        asideUntil = 0L
                        if (panel) org.oceanlive.nova.ui.HomeProjection.full = true   // the panel comes back with Home
                        if (!DriveOverlay.showing) return@post
                        frontAllowsNova(false)                    // else the floating window is put back at its next look
                        DriveLog.add("CoastPlay is in front: the floating Nova steps aside")
                        DriveOverlay.hide(this)
                    }
                    return@thread
                }
                Thread.sleep(COAST_LOOK_MS)
            }
            if (mine() && DriveOverlay.showing) DriveLog.add("CoastPlay didn't come to the front: the floating Nova stays")
        }
    }
    /** The newest [stepAsideFor]: an older one stops. */
    @Volatile private var asideTurn = 0
    private var asideUntil = 0L

    /** Whether what is in front may have the floating Nova over it, kept for the next start of the service. */
    private fun frontAllowsNova(ok: Boolean) {
        alwaysFrontOk = ok
        getSharedPreferences("back_button", MODE_PRIVATE).edit().putBoolean("alwaysFront", ok).putString("alwaysFrontBootId", bootId()).apply()
    }

    /** CoastPlay installed, updated or removed: the swap button follows. */
    private val packages = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) {
            if (i.data?.schemeSpecificPart in CoastPlaySwap.PACKAGES) { coastCache = null; canDriveCache.clear(); genuineCache.clear(); main.post { swapIcons.forget(); refreshSwapButton() } }
        }
    }

    /** CoastPlay's own "back to Nova", from a CoastPlay that doesn't call "show_nova" yet ([novaFromCoastPlay]). */
    private val fromCoastPlay = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) { if (onCoast()) novaFromCoast() }
    }

    /** Adds the swap button while CoastPlay is installed (and the button is on), removes it otherwise. */
    private fun refreshSwapButton() {
        val want = CoastPlaySwap.enabled(this) && CoastPlaySwap.installed(packageManager) != null
        val have = buttons.firstOrNull { it.tag == "swap_" }
        if (want && have == null) {
            swapWears = null
            addButton("swap", "", 26f, "", tap = { swap() }, long = { openFisker() })
            swapLabel()
            if (DriveOverlay.showing) raiseButtons() else { CampingWindows.again(); CameraCrossRunner.again() }
        } else if (!want && have != null) {
            runCatching { getSystemService(WindowManager::class.java)?.removeView(have) }
            buttons.remove(have)
            placeGroup()
            if (coastChosen) { coastChosen = false; coastShowing = false; if (onlyWindowsShow()) showOverlay() }
        } else if (want) swapLabel()
    }

    /**
     * Adds the mic button while voice commands are on (Settings, Voice), removes it otherwise. Tap: talk (the panel
     * opens and listens until you stop speaking; tap again to finish at once). Hold: Nova's Settings, where Voice is.
     */
    private fun refreshMicButton() {
        val want = org.oceanlive.nova.ui.VoicePrefs.enabled(this)
        val have = buttons.firstOrNull { it.tag == "mic_" }
        if (want && have == null) {
            addButton("mic", "", 20f, "Voice command",
                tap = { org.oceanlive.nova.ui.VoiceUi.toggle(this) },
                long = { org.oceanlive.nova.voice.VoiceActions.openTab(this, org.oceanlive.nova.ui.Tab.SETTINGS) })
            buttons.firstOrNull { it.tag == "mic_" }?.foreground = MicDrawable(resources.displayMetrics.density)
            if (DriveOverlay.showing) raiseButtons() else { CampingWindows.again(); CameraCrossRunner.again() }
        } else if (!want && have != null) {
            runCatching { getSystemService(WindowManager::class.java)?.removeView(have) }
            buttons.remove(have)
            placeGroup()
        }
    }

    /** The swap button wears the icon of the app a tap opens (SwapIcon.kt); arrows, or Driftwood's letter, where it can't be read. */
    internal fun swapLabel() {
        val b = buttons.firstOrNull { it.tag == "swap_" } as? TextView ?: return
        if (swapSaysPark) return
        val panel = if (!panelReachable()) null else PanelShortcut.current.expanded()
        val toDriftwood = panel ?: toDriftwood()
        b.contentDescription = if (toDriftwood) "Open Driftwood" else "Open CoastPlay"
        val coast = coastPackage()?.let { it to swapIcons.get(it, size) }     // both, so the other one is there at the next swap
        val own = packageName to swapIcons.get(packageName, size)
        val (pkg, icon) = if (toDriftwood) own else coast ?: return
        // the one for a new look is on its way: the old one stays that long
        if (icon == null && swapWears == pkg && swapIcons.making(pkg, size)) return
        swapWears = pkg.takeIf { icon != null }
        b.foreground = icon
        if (icon != null) b.background = null else style(b, size)            // the icon is the whole button
        b.text = if (icon != null) "" else if (toDriftwood) SWAP_TO_NOVA else SWAP_TO_COAST
    }
    private val swapIcons = SwapIcons(this) { if (!destroyed) swapLabel() }
    /** Whose icon the swap button wears; null: none, or its "P" is there. */
    private var swapWears: String? = null
    /** The swap button's "P" is there: CoastPlay opens in Park only. */
    private var swapSaysPark = false
    private val swapSaid = Runnable { swapSaysPark = false; swapWears = null; swapLabel() }

    // ---- what the buttons do, a word beside each (ButtonHints.kt) ----

    private val hintsOnce = ButtonHints.Once()
    private var hints: ButtonHintsView? = null
    /** Follows the gear while the words are up, so they go at once and not at the next look. */
    private var hintsGear: kotlinx.coroutines.Job? = null
    private var hintsSeen: Boolean? = null
        get() = field ?: getSharedPreferences("back_button", MODE_PRIVATE).getBoolean(ButtonHints.SEEN, false).also { field = it }

    private fun hintsLook(): ButtonHints.Look {
        val v = org.oceanlive.nova.Hub.state.value.vehicle
        return ButtonHints.Look(
            ocean = org.oceanlive.nova.Platform.get(this) == org.oceanlive.nova.Platform.ICC,
            awake = getSystemService(android.os.PowerManager::class.java)?.isInteractive != false,
            parked = parked() && (v?.speedCentiKmh ?: 0) == 0, reverse = reversing(), lock = lockUp,
            camera = LiveCamera.open.value || (CarButtonsRunner.viewSent(HINTS_VIEW_MS) ?: 0) != 0,
            call = org.oceanlive.nova.phone.Calls.live, question = settingsAskedAt != 0L,
            own = org.oceanlive.nova.update.NovaFront.now(this) && !coastShowing && showPending == 0,
            busy = org.oceanlive.nova.ui.Tour.flow(this).value != false || org.oceanlive.nova.ui.VoiceUi.panel.value.open || QuickStrip.sheetOpen() ||
                org.oceanlive.nova.profile.Profiles.state.value.picker || CampingMode.busy || ClimateAutoOnStart.busy() || org.oceanlive.nova.SafeStart.paused,
            // (hidden until the next touch is fine: they come up for it)
            still = snapAnim?.isRunning != true && !finger && ButtonsHide.after != ButtonsHide.OFF && stack().let { s -> s.isNotEmpty() && s.all { it.isAttachedToWindow && it.width > 0 } })
    }

    /** From [alwaysWatch]: the words go when something else needs the screen, and come up once when nothing does. */
    private fun watchHints() {
        if (hints != null) { if (!ButtonHints.clear(hintsLook())) endHints(); return }
        if (hintsSeen == true) return
        val gear = org.oceanlive.nova.Hub.state.value.vehicle?.gear
        val left = gear != null && gear != org.oceanlive.nova.link.Gear.UNKNOWN && gear != org.oceanlive.nova.link.Gear.P
        val clear = parked() && ButtonHints.clear(hintsLook())
        if (clear) touched()                                      // the words are about them: up before it
        if (hintsOnce.due(clear, seen = false, left = left, now = android.os.SystemClock.elapsedRealtime())) showHints()
    }

    private fun showHints() {
        if (hints != null) return
        val wm = getSystemService(WindowManager::class.java) ?: return
        val views = stack()
        val at = views.map { v -> val p = IntArray(2).also { v.getLocationOnScreen(it) }; FloatingGroup.Rect(p[0], p[1], v.width, v.height) }
        val tags = views.map { it.tag as? String ?: "" }
        org.oceanlive.nova.ui.Themes.load(this)
        hintsOnce.shown()
        val v = ButtonHintsView(this, at, tags.map { ButtonHints.word(it, toDriftwood()).orEmpty() }, ButtonHints.holds(tags, fiskerOpenable(this)), area(),
            shown = { hintsSeen = true; getSharedPreferences("back_button", MODE_PRIVATE).edit().putBoolean(ButtonHints.SEEN, true).apply() },
            touched = { endHints() })
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT,
        ).apply { title = "Driftwood: what the buttons do" }
        if (runCatching { wm.addView(v, lp) }.isFailure) return
        raiseButtons(call = false)                                // the buttons stay over it, and work
        hints = v
        settle()
        hintsGear = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
            org.oceanlive.nova.Hub.state.first { s -> !parked() || (s.vehicle?.speedCentiKmh ?: 0) != 0 }
            if (hints === v) endHints()
        }
    }

    private fun endHints() {
        val v = hints ?: return
        hints = null
        hintsGear?.cancel(); hintsGear = null
        runCatching { getSystemService(WindowManager::class.java)?.removeView(v) }
    }

    /** One round floating button in the group; a drag on it moves the whole group (see [snapGroup]). */
    @SuppressLint("ClickableViewAccessibility")
    private fun addButton(key: String, label: String, textSp: Float, description: String,
                          tap: () -> Unit, long: () -> Unit) {
        val wm = getSystemService(WindowManager::class.java) ?: return
        val px = if (key == "back") "" else "${key}_"           // the Back button's tag stays "" (old saved spot)
        val size = size
        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = groupX
            y = groupY
        }
        val v = FloatingSign(this).apply {
            text = label
            textSize = textSp
            gravity = Gravity.CENTER
            // in the chosen look (Settings, Theme): its shape, and dark or white
            org.oceanlive.nova.ui.Themes.load(this@BackButtonService)
            style(this, size)
            contentDescription = description
            tag = px
        }
        val density = resources.displayMetrics.density           // a bump in a moving car is not a drag (FloatingGroup.SLOP_DP)
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragging = false; var downAt = 0L
        var g: DragGeometry? = null
        v.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { finger = false; touched() }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    finger = true; touched()
                    endHints()                                      // and the button does its job
                    snapAnim?.end(); snapAnim = null                // a snap still running jumps to its spot first
                    downX = e.rawX; downY = e.rawY; startX = groupX; startY = groupY; dragging = false; downAt = e.eventTime
                    g = null
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (dragging || FloatingGroup.startsDrag(dx, dy, density)) {
                        dragging = true
                        val dg = g ?: dragGeometry().also { g = it }
                        val (gx, gy) = FloatingGroup.dragTo(startX, startY, dx, dy, dg.size, dg.gh, dg.w, dg.h)
                        moveGroup(gx, gy, dg.views, dg.step)
                    }
                }
                MotionEvent.ACTION_UP -> when (FloatingGroup.release(dragging, e.eventTime - downAt)) {
                    FloatingGroup.Release.DROP -> snapGroup(g ?: dragGeometry())
                    FloatingGroup.Release.LONG -> long()
                    FloatingGroup.Release.TAP -> tap()
                }
                MotionEvent.ACTION_CANCEL -> if (dragging) snapGroup(g ?: dragGeometry())
            }
            true
        }
        if (oops != null && px in FloatingGroup.LEFT_OUT) v.visibility = View.GONE
        runCatching { wm.addView(v, lp) }.onSuccess { buttons += v; placeGroup(); touched() }
    }

    // ---- hidden until the next touch (ButtonsHide.kt) ----

    private var touchedAt = 0L
    /** A finger is on one of the buttons. */
    private var finger = false
    /** The buttons out of the way of a tap Driftwood makes itself ([hideButtonsAt]). */
    private var offSpot: List<View> = emptyList()
    private val settleAgain = Runnable { settle() }

    /** The screen was touched, or something wants the buttons up: their time starts again. */
    private fun touched() { touchedAt = android.os.SystemClock.elapsedRealtime(); settle() }

    /** What keeps the buttons up: a finger on one, the words about them, the tour, the voice listening, and what the swap button has to say. */
    private fun held() = finger || hints != null || swapSaysPark || org.oceanlive.nova.ui.VoiceUi.panel.value.open || org.oceanlive.nova.ui.Tour.flow(this).value == true

    /** Shows and hides each button, and looks again when the time is up. Also twice a second from [alwaysWatch], for what holds them. Main thread. */
    private fun settle() {
        main.removeCallbacks(settleAgain)
        if (destroyed) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (held()) touchedAt = now
        val after = ButtonsHide.after
        val wayHome = after != ButtonsHide.OFF || org.oceanlive.nova.update.NovaFront.now(this) || DriveOverlay.showing || CarButtonsRunner.opensHome(this)
        var next = Long.MAX_VALUE
        for (v in buttons) {
            val left = ButtonsHide.left(ButtonsHide.of(v.tag as? String ?: "", after, wayHome), now - touchedAt)
            val want = when {
                left == 0L || oops != null && v.tag in FloatingGroup.LEFT_OUT -> View.GONE      // no window to draw or to touch
                v in offSpot -> View.INVISIBLE
                else -> View.VISIBLE
            }
            if (v.visibility != want) v.visibility = want
            if (left in 1 until next) next = left
        }
        if (next != Long.MAX_VALUE) main.postDelayed(settleAgain, next)
        watchTouches()
    }

    /** One clear pixel that takes no touch itself: Android tells it of each touch on the screen, which goes to the app as always. */
    private val watcher by lazy {
        View(this).apply { setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) touched(); false } }
    }
    private fun watchTouches(raise: Boolean = false) {
        val wm = windowManager ?: return
        val want = !destroyed && ButtonsHide.after != ButtonsHide.ALWAYS
        if (watcher.parent != null && (raise || !want)) runCatching { wm.removeViewImmediate(watcher) }
        if (!want || watcher.parent != null) return
        runCatching { wm.addView(watcher, WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH, PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; title = "Driftwood: touches for the floating buttons" }) }
    }

    /** A floating button in the current look's shape: round on looks with round pills, else the look's square. */
    private fun style(v: TextView, size: Int) = styleFloatingButton(v, size)

    /** The driving side was switched: the group goes to the same height on the other edge (a saved anchor follows). */
    private fun mirrorButtons() {
        val prefs = getSharedPreferences("back_button", MODE_PRIVATE)
        FloatingGroup.decode(prefs.getString(ANCHOR, null))?.let { prefs.edit().putString(ANCHOR, FloatingGroup.mirror(it).encode()).apply() }
        placeGroup()                                  // with nothing saved yet the default follows the new side
        MiniRadarOverlay.replace(this)                // the owner's mini radar to the other edge too
    }

    private var lastPkg: String? = null
    /** The car's driving lock is in front (since its last window, until a real app's): a repeat is not a new lock. */
    @Volatile private var lockUp = false
    /** When the lock last came up (elapsedRealtime), for [coastParked]. */
    @Volatile private var lockUpAt = 0L
    /** Counts the lock's coming up over a real app, for the CoastPlay update notice (once per lock). */
    private var lockSeq = 0
    private var noticeSeq = -1
    private var noticeAt: Long? = null
    /** The lock came up over CoastPlay in Reverse: its drive window once out of Reverse, never over the camera. */
    private var coastAfterReverse = false

    // ---- a projection app (AutoKit) in front, like CoastPlay: back to it after the car took it away (ProjectionFront.kt) ----

    /** When P was last read (elapsedRealtime; MIN_VALUE / 2: not this start). */
    private var lastParkedAt = Long.MIN_VALUE / 2
    /** The projection app waiting to come back, and when the window that covered it came up. */
    private var projCovered: String? = null
    private var projCoveredAt = 0L
    /** When a projection app was last brought back (MIN_VALUE / 2: never). */
    private var projReturnedAt = Long.MIN_VALUE / 2
    /** When the owner last tapped Back or opened Driftwood on purpose (MIN_VALUE / 2: not this start). */
    private var ownerTapAt = Long.MIN_VALUE / 2

    /**
     * The owner's own Back or Home (floating buttons, quick settings): a return waiting for AutoKit ends, and Driftwood
     * coming up just after it ([ProjectionFront.OWNER_TAP_MS]: Back out of AutoKit) is the owner's, not the car's.
     */
    private fun ownerTapped(what: String) {
        ownerTapAt = android.os.SystemClock.elapsedRealtime()
        val pkg = projCovered ?: return
        projCovered = null; main.removeCallbacks(projWatch)
        DriveLog.add("-> $pkg stays behind (the owner tapped $what)")
    }

    /**
     * A window came up by itself over [covered] (Driftwood's home, Fisker's home, the driving lock; [asked]: something
     * was opened on purpose): if that is the car leaving Park over AutoKit, AutoKit comes back once out of Park
     * ([projWatch]). Driftwood's own window still comes up meanwhile, as before, and goes when AutoKit is in front.
     */
    private fun projectionCovered(covered: String?, asked: Boolean, parkedNow: Boolean, why: String) {
        if (covered == null || coastChosen || fiskerChosen || projCovered != null) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - ownerTapAt in 0 until ProjectionFront.OWNER_TAP_MS) return   // the owner's Back / Home, not the car
        val sinceParked = (now - lastParkedAt).takeIf { lastParkedAt != Long.MIN_VALUE / 2 }
        val sinceReturn = (now - projReturnedAt).takeIf { projReturnedAt != Long.MIN_VALUE / 2 }
        if (!ProjectionFront.coveredByCar(covered, asked, parkedNow, sinceParked, sinceReturn)) {
            if (ProjectionFront.isProjection(covered) && !asked && sinceReturn != null && sinceReturn < ProjectionFront.MIN_GAP_MS)
                DriveLog.add("-> $why over $covered again right after it came back: left as it is (the car may refuse it)")
            return
        }
        DriveLog.add("-> $why over $covered (gear ${gearNow()}): it comes back once the car is out of Park")
        projCovered = covered; projCoveredAt = now
        main.removeCallbacks(projWatch); main.postDelayed(projWatch, ProjectionFront.REOPEN_AFTER_MS)
    }

    private val projWatch: Runnable = object : Runnable {
        override fun run() {
            val pkg = projCovered ?: return
            if (destroyed) return
            val now = android.os.SystemClock.elapsedRealtime()
            val moved = ProjectionFront.ownerMoved(lastPkg, pkg, packageName, novaAsked || coastChosen || fiskerChosen)
            when (ProjectionFront.step(now - projCoveredAt, parked(), reversing(), moved)) {
                ProjectionFront.Step.WAIT -> main.postDelayed(this, 500)
                ProjectionFront.Step.DROP -> {
                    projCovered = null
                    DriveLog.add("-> $pkg stays behind (" + if (moved) "the owner opened something else)" else "still in Park)")
                }
                ProjectionFront.Step.REOPEN -> {
                    projCovered = null; projReturnedAt = now
                    val i = runCatching { packageManager.getLaunchIntentForPackage(pkg) }.getOrNull()
                    if (i == null || runCatching { startMain(i) }.isFailure) DriveLog.add("-> $pkg didn't open again")
                    else DriveLog.add("-> out of Park (gear ${gearNow()}): $pkg back in front")
                }
            }
        }
    }

    /** Driftwood's key window over a projection app (ProjectionKeys.kt): up while one is in front, ICC only. */
    private fun projectionKeys() {
        val want = runCatching {
            org.oceanlive.nova.Platform.get(this) == org.oceanlive.nova.Platform.ICC &&
                ProjectionFront.keysWanted(ProjectionKeys.enabled(this), CarButtonsRunner.enabled(this), frontPackage,
                    DriveOverlay.showing, reversing(), ProjectionKeys.aside())
        }.getOrDefault(false)
        runCatching { ProjectionKeys.update(this, want) }
    }

    /**
     * The lock just came up over CoastPlay, the last real app in front, opened some other way than the swap button
     * (Fisker's launcher, or with the swap button off): CoastPlay's drive window, as if the swap button chose it.
     * The rest is the swap button's: Nova's window covers the lock while CoastPlay is asked, Nova stays if it
     * doesn't answer. A CoastPlay too old for a drive window: Nova, and the update notice once.
     */
    private fun lockOverCoast(covered: String?) {
        if (coastChosen || covered == null || covered !in CoastPlaySwap.PACKAGES || !genuineCoast(covered)) return
        val can = canDrive(covered)
        when (CoastPlaySwap.lockStep(true, covered, can, parked(), reversing())) {
            CoastPlaySwap.LockStep.DRIVE_WINDOW -> {
                DriveLog.add("-> the lock covered CoastPlay: its drive window")
                coastPkg = covered
                chooseCoast()                  // the lock handling below asks for the window (front is CoastPlay now)
            }
            CoastPlaySwap.LockStep.AFTER_REVERSE -> { coastAfterReverse = true; coastPkg = covered }
            CoastPlaySwap.LockStep.WAIT -> {
                // the gear lags the lock (as for fiskerOverCoast): Nova covers the lock meanwhile, never a CoastPlay
                // window over the camera when the car is backing out
                lockCovered = covered
                main.removeCallbacks(lockSettled); main.postDelayed(lockSettled, 1500)
            }
            CoastPlaySwap.LockStep.UPDATE_NOTICE -> {
                DriveLog.add("-> the lock covered CoastPlay, which has no drive window: update notice")
                showCoastNotice()
            }
            CoastPlaySwap.LockStep.NONE -> {}
        }
    }
    private var lockCovered: String? = null

    /** See lockOverCoast: the gear has settled since the lock came up over CoastPlay. */
    private val lockSettled = Runnable {
        val covered = lockCovered ?: return@Runnable
        lockCovered = null
        if (destroyed || !lockUp || coastChosen || fiskerChosen) return@Runnable
        val can = canDrive(covered)
        when (CoastPlaySwap.lockStep(true, covered, can, parked(), reversing())) {
            CoastPlaySwap.LockStep.DRIVE_WINDOW -> {
                DriveLog.add("-> the lock covered CoastPlay: its drive window")
                coastPkg = covered; chooseCoast(); coastWindow()
            }
            CoastPlaySwap.LockStep.AFTER_REVERSE -> { coastAfterReverse = true; coastPkg = covered }
            else -> {}                         // still Park: nothing to do
        }
    }

    private fun reversing() = org.oceanlive.nova.car.Driving.reversing(org.oceanlive.nova.Hub.state.value.vehicle)

    /** The CoastPlay update notice, above Nova's window and the lock. */
    private fun showCoastNotice() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!CoastPlaySwap.noticeDue(lockSeq, noticeSeq, now, noticeAt)) return
        noticeSeq = lockSeq; noticeAt = now
        org.oceanlive.nova.message.Messages.show(this, CoastPlaySwap.UPDATE_NOTICE, org.oceanlive.nova.message.MessageIcon.DOWNLOAD)
    }

    /** See onAccessibilityEvent: driving now means CoastPlay's window; still in Park means the owner left CoastPlay. */
    private val fiskerOverCoast = Runnable {
        if (!coastChosen) return@Runnable
        if (onlyWindowsShow()) { if (coastCanDrive()) { if (!coastShowing && showPending == 0) coastWindow() } else { leaveCoastPlay(); showOverlay() } }
        else { leaveCoastPlay(); if (DriveOverlay.replacesHome(this)) openNova("Home over CoastPlay in Park", auto = true) }
    }

    /** Another screen is over CoastPlay's app, which was opened with the gear unread: whether the owner left it for that (CoastPlaySwap.backOnNova). */
    private fun leftUnreadApp() = coastChosen &&
        CoastPlaySwap.backOnNova(coastUnreadApp, windowOnly(), driveWindow.wanted, showPending != 0, coastAfterReverse)
    private val novaOverCoast = Runnable {
        if (destroyed || !leftUnreadApp()) return@Runnable
        DriveLog.add("-> Driftwood in front of CoastPlay's app (gear ${gearNow()}): CoastPlay is no longer the choice")
        leaveCoastPlay()
        nowInFront(packageName, org.oceanlive.nova.ui.MainActivity::class.java.name)
    }

    /** [pkg]'s screen [cls] is what is in front now. */
    private fun nowInFront(pkg: String, cls: String?) {
        if (pkg != lastPkg) getSharedPreferences("back_button", MODE_PRIVATE).edit().putString(LAST_FRONT, pkg).apply()
        lastPkg = pkg; frontPackage = pkg; AppMargin.onFront(this, pkg)
        projectionKeys()                                         // the car's keys over AutoKit: at once, not at the next tick
        besideMenu()
        // Settings, Close background apps (icc/BackgroundCloser.kt): only windows that change the main screen
        // (never the climate strip on the other display, which fires while the owner's app stays in front)
        if (BackgroundClose.countsAsFront(pkg, cls)) BackgroundCloser.onFront(this, pkg)
    }

    /** Keeps Nova on screen when the car's driving lock covers it (DriveOverlay.kt). */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString(); val cls = event.className?.toString()
        val parked = org.oceanlive.nova.car.Driving.parked(org.oceanlive.nova.Hub.state.value.vehicle)
        if (parked) lastParkedAt = android.os.SystemClock.elapsedRealtime()
        val imes = imePackages()
        val type = windowTypeOf(event)
        val keyboard = DriveOverlay.isKeyboard(pkg, cls, type, imes)
        DriveLog.add("window $pkg/${DriveLog.short(cls)} gear=${org.oceanlive.nova.Hub.state.value.vehicle?.gear ?: "none"} " +
            "front=$front overlay=${DriveOverlay.showing} coast=${if (coastChosen) "chosen" else "-"}${if (coastShowing) ",showing" else ""}" +
            if (keyboard) " keyboard (ignored)" else "")
        lookAgain()
        // the keyboard coming up (typing in the floating Nova, a Settings field) says nothing about what's in front: it
        // must never hide or end the overlay (each hide used to start the floating Nova again on Home)
        if (keyboard) return
        if (hints != null) main.post { if (!destroyed) watchHints() }      // another window came up: not at the next look
        // FiskerCameraTap: what Fisker's app shows now on the main screen (its climate strip is on the other display)
        if (pkg == FISKER && cls?.contains("ButtonBar") != true) fiskerWindowCls = cls
        if (DriveOverlay.isDrivingLock(cls)) DriveLog.lockSeen(this, "$pkg/$cls")
        // climate AUTO is pressing through Fisker's app: no unasked-home, bounce or overlay reaction to its windows
        // (the driving lock still counts: leaving Park stops the run, and the overlay logic takes over after it)
        if (ClimateAutoOnStart.busy() && !DriveOverlay.isDrivingLock(cls)) return
        // the home-fight detector (NovaLaunch / HomeArbiter.kt): which real screen is in front now, before any reaction
        // below raises Driftwood again (an automatic raise that keeps losing the front pauses them all for 2 minutes)
        if (DriveOverlay.endsOverlay(pkg, cls, imes, type)) NovaLaunch.onFront(pkg == packageName && cls?.contains("MainActivity") == true)
        val alwaysFront = DriveOverlay.alwaysFront(pkg, cls, packageName, imes, type)
        if (alwaysFront != null && alwaysFront != alwaysFrontOk) {
            frontAllowsNova(alwaysFront)
            DriveLog.add("floating Nova: front ok=$alwaysFront, set by $pkg/${DriveLog.short(cls)}")
        }
        if (CoastPlaySwap.isCoastPlay(pkg, cls)) {
            coastSeenAt = android.os.SystemClock.elapsedRealtime()
            // CoastPlay opened as an app (swap button or Nova's app list in Park), only with the swap button on
            // (not where it stands in Driftwood's window: chosen, the car leaving Park would put its full driving window over that)
            if (!coastChosen && !panelHolds() && buttons.any { it.tag == "swap_" } && genuineCoast(pkg!!)) { coastPkg = pkg; chooseCoast() }
            else if (coastChosen && pkg != coastPkg && genuineCoast(pkg!!)) { if (coastShowing || showSent) sendHide(); coastPkg = pkg }   // the other build
        } else if (pkg == packageName && cls?.contains("MainActivity") == true) {
            // Fisker's app sends the car "home" (Nova) by itself: while Fisker's screen is chosen, give way
            val now = android.os.SystemClock.elapsedRealtime()
            if (DriveOverlay.novaBouncedBack(fiskerChosen, novaAsked, now - lastBounce)) {
                lastBounce = now
                val fi = runCatching { packageManager.getLaunchIntentForPackage(FISKER) }.getOrNull()
                if (fi != null) {
                    runCatching { startMain(fi) }
                    return
                }
                // no Fisker screen to give way to (its launcher hidden): the owner is on Driftwood, not Fisker's
                fiskerChosen = false
            }
            if (coastChosen && !novaAsked && CoastPlaySwap.choiceStays(driveWindow.wanted, showPending != 0, coastAfterReverse, parked)) {
                // Nova came up by itself while CoastPlay's drive window is up or asked for (the car's lock went as it
                // parked, or Fisker's app sent "home" while driving): CoastPlay stays chosen and opens as an app in Park
                // (one that stood in this very screen before the lock goes back there once the lock stays away: panelDue)
                if (panelCovered) { lockUp = false; nowInFront(packageName, cls); return }
                if (parked) main.post(watchParkCoast)                 // (parked out of Reverse: alwaysWatch opens it)
                else if (leftUnreadApp()) { main.removeCallbacks(novaOverCoast); main.postDelayed(novaOverCoast, CoastPlaySwap.HOME_SETTLE_MS) }
                return
            }
            // Driftwood came up by itself over AutoKit (the car sends "home" as it leaves Park): AutoKit comes back
            projectionCovered(lastPkg, novaAsked, parked, "Driftwood came up by itself")
            // Nova in Park otherwise (Back from CoastPlay, CoastPlay closed): the owner is on Nova now
            // (not one that came up before CoastPlay was pressed: Android tells it a second late)
            if (coastChosen && CoastPlaySwap.homeEndsCoast(event.eventTime, coastPressedAt)) leaveCoastPlay()
            fiskerChosen = false; novaAsked = false
        }
        // Android's Settings, opened (for Bluetooth, say) or asking something (a pairing code) while CoastPlay is only asked for:
        // never behind Nova's window. Its screens are where the owner is now; a question leaves the choice
        val settings = CoastPlaySwap.settingsScreen(pkg, cls)
        val settingsAsks = CoastPlaySwap.settingsDialog(pkg, cls)
        val askedUnderSettings = coastAsked() && (settings || settingsAsks)
        if (settingsAsks) settingsAskedAt = android.os.SystemClock.elapsedRealtime()
        else if (settings || DriveOverlay.isDrivingLock(cls) || DriveOverlay.endsOverlay(pkg, cls, imes, type)) settingsAskedAt = 0L
        if (DriveOverlay.isDrivingLock(cls)) {
            // a new lock (not a repeat while it stays) over CoastPlay, the last real app in front: CoastPlay's window
            if (!lockUp) { if (org.oceanlive.nova.ui.HeldPanel.held) panelCovered = true; lockUp = true; lockUpAt = android.os.SystemClock.elapsedRealtime(); lockSeq++; lockOverCoast(lastPkg); projectionCovered(lastPkg, novaAsked, parked, "the driving lock") }
            if (coastChosen && !coastCanDrive()) leaveCoastPlay()     // can't show while driving: Nova, and the label says so
            if (CoastPlaySwap.novaOverlayOnLock(front, coastChosen)) showOverlay()
            else if (coastChosen && !coastShowing && showPending == 0) coastWindow()   // the lock covered CoastPlay: its window
        } else if (coastChosen && !parked && DriveOverlay.fiskerHomeUnasked(pkg, cls, fiskerChosen) && coastCanDrive()) {
            // Fisker's home came up by itself while driving with CoastPlay chosen (the car left Park): CoastPlay's window
            if (!coastShowing && showPending == 0) coastWindow()
        } else if (coastChosen && parked && CoastPlaySwap.PACKAGES.contains(lastPkg) && DriveOverlay.fiskerHomeUnasked(pkg, cls, fiskerChosen)) {
            // Fisker's home over CoastPlay with the gear still reading P: the car may be leaving Park (the gear lags
            // the window), or the owner pressed the strip's Home. Decide once the gear has had time to change.
            main.removeCallbacks(fiskerOverCoast); main.postDelayed(fiskerOverCoast, 1500)
        } else if (DriveOverlay.fiskerHomeUnasked(pkg, cls, fiskerChosen) && !FiskerCameraTap.running) {
            // (never while Driftwood is opening Fisker's camera view on purpose: FiskerCameraTap.kt)
            if (coastChosen) leaveCoastPlay()
            projectionCovered(lastPkg, novaAsked, parked, "Fisker's home came up by itself")   // AutoKit back once out of Park
            // Setup tour not finished and Driftwood isn't the home screen (the owner picked Fisker in Android's chooser):
            // the real Driftwood once per car start, in Park only (icc/HomeRecovery.kt), so the tour can make it home
            if (parked && !drivingKnown() && HomeRecovery.onFiskerHome(this)) novaAsked = true
            // Fisker's home came up by itself: the car left Park, or just started, or the strip's Home button. Only a
            // KNOWN drive state counts as driving: an unknown gear (this ICC often can't read P) used to float Nova's
            // window here, which then stayed over the next app the owner opened in Park.
            else when (DriveOverlay.fiskerHomeReaction(drivingKnown(), floating(), DriveOverlay.replacesHome(this), lastPkg == packageName,
                    reversing())) {
                DriveOverlay.HomeReaction.OVERLAY -> showOverlay()   // driving, or always on top: nothing switches
                // From Nova, this is the strip's Home button: holding it rotates the screen in Fisker's app, so wait
                // for that; at car start (nothing in front yet) Nova takes over at once
                DriveOverlay.HomeReaction.WAIT_ROTATION -> waitForRotation()
                DriveOverlay.HomeReaction.OPEN_NOVA -> openNova("Fisker home unasked" + if (parked) " in Park" else " (gear ${gearNow()})", auto = true)
                DriveOverlay.HomeReaction.NONE -> {}
            }
        } else if (DriveOverlay.showing && (if (floating()) alwaysFront == false else askedUnderSettings || DriveOverlay.endsOverlay(pkg, cls, imes, type))) {
            // a real app is in front: Nova in Park, Fisker's home; floating, any other screen (also Nova's own video screens)
            DriveOverlay.hide(this)
        } else if (pkg != null && pkg == coastPkg && CoastPlaySwap.stepsAside(DriveOverlay.showing, coastChosen, parked)) {
            // a CoastPlay that ran already came to the front: only a view of it says so, no Activity
            stepAsideFor(pkg)
        }
        if (settings) askedInReverse = null
        if (askedUnderSettings && settings) leaveCoastPlay()
        if (DriveOverlay.endsOverlay(pkg, cls, imes, type)) {
            lockUp = false; coastAfterReverse = false
            // what was asked for in Reverse is there, or the owner opened something else (CoastPlay's app comes up by itself)
            if (CoastPlaySwap.otherApp(pkg, packageName, FISKER) || (pkg == packageName && askedInReverse == CoastPlaySwap.Front.NOVA)) askedInReverse = null
            // the owner opened something else before Nova came up: Nova coming up later is not what was asked for
            // (Fisker's home on its way here, or a dialog of the app Nova is opened over, says nothing about that)
            if (pkg != lastPkg && pkg != packageName && pkg != FISKER) novaAsked = false
            main.removeCallbacks(novaOverCoast)                  // something else came up, or CoastPlay again
            nowInFront(pkg!!, cls)
            // another app opened in Park, or while CoastPlay's window is only asked for: the CoastPlay choice ends there
            // (also where the Stock look's key opened CoastPlay as in Park, and the gear still isn't read)
            if (coastChosen && CoastPlaySwap.otherAppEnds(pkg, packageName, FISKER, parked || leftUnreadApp(), driveWindow.declined)) leaveCoastPlay()
        }
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * The keyboards Android knows: the default one and every enabled one. Read once and again only when Android's
     * keyboard settings change ([imeObserver]): every window change used to read the setting and ask the input method
     * service (binder calls on the main thread, several per Park-to-Drive change).
     */
    @Volatile private var imeCache: Set<String>? = null
    private val imeObserver = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { imeCache = null }
    }
    private var imeObserved = false
    private fun imePackages(): Set<String> = if (!imeObserved) readImePackages() else imeCache ?: readImePackages().also { imeCache = it }
    private fun readImePackages(): Set<String> {
        val set = HashSet<String>()
        DriveOverlay.imePackageOf(runCatching {
            android.provider.Settings.Secure.getString(contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)
        }.getOrNull())?.let { set += it }
        runCatching {
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.enabledInputMethodList?.forEach { set += it.packageName }
        }
        return set
    }

    /** The type of the window [event] came from (AccessibilityWindowInfo.TYPE_*), when Android lists it, else null. */
    private fun windowTypeOf(event: AccessibilityEvent): Int? = runCatching {
        val all = windows
        try { all.firstOrNull { it.id == event.windowId }?.type } finally { all.forEach { runCatching { it.recycle() } } }
    }.getOrNull()

    private fun landscapeNow(): Boolean {
        val d = getSystemService(android.hardware.display.DisplayManager::class.java)?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
            ?: return false
        val p = android.graphics.Point(); @Suppress("DEPRECATION") d.getRealSize(p)
        return p.x > p.y
    }

    /** The owner pressed Home on the strip while in Nova: let Fisker's app rotate the screen, then come back. */
    private fun waitForRotation() {
        main.removeCallbacks(rotationWatch)
        val start = android.os.SystemClock.elapsedRealtime()
        val was = landscapeNow()
        var rotated = false; var changedAt = start; var last = was
        rotationWatch = object : Runnable {
            override fun run() {
                if (fiskerChosen || coastChosen || lastPkg != FISKER && lastPkg != packageName) return   // the owner chose something else
                val now = android.os.SystemClock.elapsedRealtime()
                val l = landscapeNow()
                if (l != last) { rotated = true; changedAt = now; last = l }
                if (DriveOverlay.homeWaitDone(now - start, rotated, now - changedAt)) { openNova("after Home rotation", auto = true); return }
                main.postDelayed(this, 500)
            }
        }
        main.postDelayed(rotationWatch, 500)
    }
    private var rotationWatch: Runnable = Runnable {}

    private fun showOverlay() {
        if (reversing()) {
            // the camera must show: never over it, whoever asks; back once out of Reverse (alwaysWatch)
            if (!reversedAway) DriveLog.add("-> Drive overlay: not up (Reverse, the camera shows)")
            reversedAway = true
            return
        }
        if (DriveOverlay.showing) { main.removeCallbacks(watchPark); main.postDelayed(watchPark, 1000); return }
        if (org.oceanlive.nova.SafeStart.paused) {
            if (overlayFailed != SAFE_START) DriveLog.add("-> Drive overlay: not up (safe start after repeated crashes)")
            overlayFailed = SAFE_START
            alwaysRetryAt = android.os.SystemClock.elapsedRealtime() + ALWAYS_RETRY_MS
            return
        }
        if (org.oceanlive.nova.ui.HeldPanel.held) panelCovered = true   // before Driftwood's own screen is taken down under it
        DriveOverlay.show(this) { raiseButtons() }
        if (DriveOverlay.showing) { overlayFailed = null; DriveLog.add("-> Drive overlay: up") }
        else {
            val why = DriveOverlay.whyNot(this)
            if (why != overlayFailed) DriveLog.add("-> Drive overlay: not up ($why)")   // a repeated failure once
            overlayFailed = why
            alwaysRetryAt = android.os.SystemClock.elapsedRealtime() + ALWAYS_RETRY_MS
        }
        main.removeCallbacks(watchPark); main.postDelayed(watchPark, 1000)
    }
    /** The last reason the overlay didn't come up (null once it did), and when alwaysWatch may try again. */
    private var overlayFailed: String? = null
    private var alwaysRetryAt = 0L
    private var connectedAt = 0L
    private var startupSettled = false

    private fun recoverStartingHome(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (startupSettled || now < alwaysRetryAt || now - connectedAt > 60_000) return false
        if (DriveOverlay.showing || org.oceanlive.nova.update.NovaFront.activityResumed || parked()) {
            startupSettled = true
            return false
        }
        return DriveOverlay.recoverHome(now - connectedAt, org.oceanlive.nova.Hub.state.value.vehicle?.gear,
            NovaLaunch.homeFlow.value == HomeOwner.DRIFTWOOD, frontApp.value == packageName,
            alwaysPaused || coastChosen || fiskerChosen || projCovered != null || LiveCamera.open.value ||
                org.oceanlive.nova.Demo.gearIsSample || org.oceanlive.nova.SafeStart.paused ||
                ClimateAutoOnStart.busy() || !DriveOverlay.enabled(this))
    }

    /** Back in Park: the real Nova comes back (its window then closes the overlay). */
    private val watchPark: Runnable = object : Runnable {
        override fun run() {
            if (!DriveOverlay.showing) return
            if (!org.oceanlive.nova.car.Driving.parked(org.oceanlive.nova.Hub.state.value.vehicle)) { main.postDelayed(this, 1000); return }
            if (coastChosen) {
                if (!coastParked()) { main.postDelayed(this, 1000); return }   // the lock just came up: the car may be leaving Park
                // parked while CoastPlay was being asked for its window: CoastPlay as an app, as chosen
                coastAsApp()
                return
            }
            if (alwaysOn() && !alwaysPaused) return     // always on top: the floating Nova simply stays
            if (!CoastPlaySwap.novaMayTakeFront(lastPkg)) {
                // CoastPlay was opened some other way and is in front: Nova only takes its drive window away
                android.util.Log.i("NovaFront", "parked with CoastPlay in front: Nova stays behind")
                DriveOverlay.hide(this@BackButtonService)
                return
            }
            // Driftwood not the default home (or a home fight): the overlay goes, the home screen underneath shows
            if (!openNova("parked after driving", auto = true)) DriveOverlay.hide(this@BackButtonService)
        }
    }

    // ---- Nova always on top (DriveOverlay.alwaysOnTop) ----
    /** A picker or permission screen asked for the real Nova: floating pauses until the car next leaves Park. */
    private var alwaysPaused = false
    private var pausedParked = false
    /** Not while CoastPlay stands in Driftwood's own screen: the floating Nova would lie over both as the car leaves Park. */
    private fun alwaysOn() = DriveOverlay.enabled(this) && DriveOverlay.alwaysOnTop(this) && !coastChosen && !fiskerChosen && !panelHolds()
    /** Floating now: always on top and not paused for a picker. */
    private fun floating() = alwaysOn() && !alwaysPaused
    /**
     * Floating Nova: whether Nova's main screen or Fisker's app is in front (true), another screen (false), or nothing
     * seen yet this start of the car (null: the car just started, Nova comes up). See DriveOverlay.alwaysFront.
     */
    private var alwaysFrontOk: Boolean? = null

    private fun pauseAlwaysForActivity() {
        if (destroyed || !DriveOverlay.showing || !parked() || reversing() || LiveCamera.open.value ||
            org.oceanlive.nova.Demo.gearIsSample || org.oceanlive.nova.SafeStart.paused) return
        alwaysPaused = true; pausedParked = true
        DriveLog.add("-> floating Nova paused: something needs the real Nova (tap it again there)")
        DriveOverlay.hide(this)
        openNova("needs an activity")
    }

    /** When floating paused outside Park for CoastPlay's window (elapsedRealtime). */
    private var panelPausedAt = 0L
    /**
     * "Open CoastPlay here" on the floating Nova: only the screen under it can hold the window. In Park too the pause lasts until
     * the window is there or didn't come, not until the car leaves Park, which may be a moment later.
     */
    private fun pauseForPanel() {
        if (destroyed || !DriveOverlay.showing || lockUp || reversing() || LiveCamera.open.value ||
            org.oceanlive.nova.Demo.gearIsSample || org.oceanlive.nova.SafeStart.paused) return
        alwaysPaused = true; pausedParked = false; panelPausedAt = android.os.SystemClock.elapsedRealtime()
        DriveLog.add("-> floating Nova steps aside for CoastPlay's window (gear ${gearNow()})")
        DriveOverlay.hide(this, until = panelUp())
        openNova("CoastPlay's window")
    }

    /**
     * CoastPlay stood in Driftwood's own window as the car's lock or the floating Nova came over it. That window's place is
     * forgotten while Driftwood's screen is covered (UnlessCovered), so it is kept here, until it is back or the car is in Park.
     */
    private var panelCovered = false
    /** For [DriveOverlay.hide]: CoastPlay stood in Driftwood's own screen for a moment, or something else is due there. */
    private fun panelUp(): () -> Boolean {
        var since = 0L
        return {
            val now = android.os.SystemClock.elapsedRealtime()
            if (!org.oceanlive.nova.ui.HeldPanel.held) since = 0L else if (since == 0L) since = now
            lockUp || reversing() || LiveCamera.open.value || since != 0L && now - since >= PANEL_SEEN_MS
        }
    }
    /** Since when it could come back ([DriveOverlay.panelReturns]); 0: it can't. */
    private var panelFreeAt = 0L
    /** When it was asked back; 0: it wasn't. Kept until it is there, the lock came up again, or it took too long. */
    private var panelTriedAt = 0L
    private val panelReturns = DriveOverlay.PanelReturns()
    /** CoastPlay was to open as an app, and was left to its window in Driftwood ([coastAsApp]): it does after all if that never comes. */
    private var panelOwed = false
    private fun forgetPanel() { panelOwed = false; panelCovered = false; panelFreeAt = 0L; panelTriedAt = 0L }
    private val PANEL_SEEN_MS = 500L
    private fun ownInFront() = lastPkg == packageName || lastPkg in CoastPlaySwap.PACKAGES

    /** One look (alwaysWatch): whether CoastPlay's window comes back now. */
    private fun panelDue(): Boolean {
        if (!panelCovered) return false
        val now = android.os.SystemClock.elapsedRealtime()
        // it stands there and nothing lies over it, or the driver went elsewhere: nothing is owed any more
        if (fiskerChosen || panelHolds() && !DriveOverlay.showing && !coastChosen && !coastShowing) { forgetPanel(); return false }
        if (lockUp) panelTriedAt = 0L                                 // the lock again before it was back: once more after it
        else if (panelTriedAt != 0L && now - panelTriedAt >= DriveOverlay.PANEL_WAIT_MS) {
            val owed = panelOwed && parked() && !reversing() && ownInFront()
            DriveLog.add("CoastPlay's window in Driftwood didn't come back" + if (owed) ": as an app" else ""); forgetPanel()
            if (owed) openCoastPlay()
            return false
        }
        if (!DriveOverlay.panelReturns(panelCovered, panelTriedAt != 0L, lockUp, org.oceanlive.nova.ui.OreoPanel.usable(), ownInFront())) { panelFreeAt = 0L; return false }
        if (panelFreeAt == 0L) panelFreeAt = now
        if (now - panelFreeAt < DriveOverlay.UNCOVER_MS) return false
        if (panelReturns.may(now)) return true
        DriveLog.add("CoastPlay's window in Driftwood was covered by the lock again and again: not back by itself before Park"); forgetPanel()
        return false
    }
    private fun panelBack() {
        panelFreeAt = 0L; panelTriedAt = android.os.SystemClock.elapsedRealtime()
        panelReturns.came(panelTriedAt)
        DriveLog.add("-> CoastPlay's window in Driftwood comes back (overlay=${DriveOverlay.showing} coast=$coastShowing)")
        leaveCoastPlay()                                              // its driving window, which came up over the lock
        alwaysPaused = true; pausedParked = false; panelPausedAt = android.os.SystemClock.elapsedRealtime()
        org.oceanlive.nova.ui.HomeProjection.hostComes()
        DriveOverlay.hide(this, until = panelUp())
        if (lastPkg != packageName) openNova("CoastPlay's window", auto = true)   // CoastPlay alone is in front: the screen that holds it
    }

    /** Keeps the floating Nova up while it should be, and out of the way in Reverse. */
    private val alwaysWatch: Runnable = object : Runnable {
        override fun run() {
            if (destroyed) return
            val v = org.oceanlive.nova.Hub.state.value.vehicle
            val reverse = org.oceanlive.nova.car.Driving.reversing(v)
            val parkedNow = org.oceanlive.nova.car.Driving.parked(v)
            if (parkedNow) { lastParkedAt = android.os.SystemClock.elapsedRealtime(); if (!lockUp) panelReturns.parked() }
            if (alwaysPaused && DriveOverlay.pauseEnds(pausedParked, parkedNow, v != null, panelHolds(),
                    android.os.SystemClock.elapsedRealtime() - panelPausedAt)) { alwaysPaused = false; pausedParked = false }   // floating again
            if (!reverse && !ClimateAutoOnStart.busy()) doneAfterReverse()
            val novaInFront = alwaysFrontOk != false || DriveOverlay.showing
            val drivingNow = drivingKnown()
            val panelDue = panelDue()
            // it stood in Driftwood's window all through Reverse, under the camera: nothing comes back over it
            if (!reverse && coastAfterReverse && panelHolds() && ownInFront()) leaveCoastPlay()
            val want = DriveOverlay.alwaysWanted(alwaysOn(), novaInFront, reverse, alwaysPaused)
            if (CoastPlaySwap.coastAsideInReverse(reverse, coastChosen, coastShowing, showPending != 0, hiddenThisReverse)) {
                DriveLog.add("-> Reverse: CoastPlay's window steps aside for the camera")
                val wanted = driveWindow.wanted || showPending != 0 || coastAfterReverse
                coastAside()
                if (!CoastPlaySwap.coastReturns(wanted, otherInFront = !lockUp && CoastPlaySwap.otherApp(lastPkg, packageName, FISKER))) coastAfterReverse = false
            }
            if (reverse && DriveOverlay.showing && (alwaysOn() || !parkedNow)) {
                DriveLog.add("-> Reverse: Nova steps aside for the camera"); DriveOverlay.hide(this@BackButtonService); reversedAway = true
            } else if (!panelKeeps() && CoastPlaySwap.coastBackAfterReverse(reverse, coastAfterReverse, parkedNow, fiskerChosen)) {
                coastAfterReverse = false                  // CoastPlay stepped aside in Reverse: its window now
                when {
                    coastChosen && coastCanDrive() -> coastWindow()
                    coastChosen -> { leaveCoastPlay(); showOverlay() }
                    coastCanDrive() -> { chooseCoast(); coastWindow() }
                    else -> showOverlay()
                }
            } else if (panelDue) {
                panelBack()
            } else if (want && !DriveOverlay.showing && android.os.SystemClock.elapsedRealtime() >= alwaysRetryAt) {
                showOverlay()                              // after a failure, again only every ALWAYS_RETRY_MS
            } else if (!reverse && recoverStartingHome() && drivingNow) {
                DriveLog.add("Drive Home startup recovery after missed foreground event")
                showOverlay()
                startupSettled = DriveOverlay.showing
            // (with Demo on the gear is the sample car's: the real one may be moving, so Nova covers as if it were)
            } else if (org.oceanlive.nova.car.DriveConfirm.coverVideo(drivingNow || org.oceanlive.nova.Demo.gearIsSample, lastPkg, DriveOverlay.showing, reverse) &&
                !coastChosen && android.os.SystemClock.elapsedRealtime() >= alwaysRetryAt) {
                // NO VIDEO WHILE DRIVING, Nova's own guard on top of the car's lock: a video app in front while the car
                // is KNOWN to move (never on an unknown or flickering reading) goes under Nova's window; its audio goes on
                showOverlay()
                if (DriveOverlay.showing) DriveLog.add("-> driving with $lastPkg in front: Nova covers it")
            } else if (reversedAway && !reverse && !DriveOverlay.showing && !parkedNow && !coastChosen && !fiskerChosen && projCovered == null && !panelKeeps()) {
                showOverlay()                              // out of Reverse while driving: back as before (AutoKit waiting: it comes back instead)
            }
            // SHOW watchdog: CoastPlay chosen, driving known, no window confirmed or the heartbeat chain broke (a restart,
            // a main-thread stall, a late answer): ask again by itself, without waiting for a new driving lock
            if (CoastPlaySwap.showDue(coastChosen, drivingNow, reverse, showPending != 0, coastAfterReverse, coastShowing,
                    android.os.SystemClock.elapsedRealtime() - lastShowAt) && !ClimateAutoOnStart.busy()) {
                DriveLog.add("-> SHOW watchdog: " + if (coastShowing) "heartbeat stopped, asking again" else "no drive window yet, asking")
                if (coastCanDrive()) coastWindow() else { leaveCoastPlay(); showOverlay() }
            }
            plainCover(drivingNow || org.oceanlive.nova.Demo.gearIsSample, parkedNow, reverse)   // Demo on: as in the cover above
            if (CoastPlaySwap.coastAppAfterReverse(reverse, coastAfterReverse, parkedNow, coastChosen, fiskerChosen) && !ClimateAutoOnStart.busy()) {
                DriveLog.add("-> parked out of Reverse: CoastPlay opens as an app")
                coastAsApp()
            }
            // out of Reverse (into Park, or the branch above ran): a stale "after Reverse" must never open CoastPlay later
            if (!reverse) { reversedAway = false; coastAfterReverse = false; hiddenThisReverse = false }
            projectionKeys()
            besideMenu()
            settle()
            lookAgain()
            runCatching { watchHints() }.onFailure { android.util.Log.w("NovaHints", "the words beside the buttons", it) }
            main.postDelayed(this, 500)
        }
    }
    private var reversedAway = false

    /**
     * Safe start keeps Nova's own window away (its Compose screens may be what crashed), but not the no-video rule: a
     * video app in front while driving is known goes under a plain black view instead (DriveConfirm.plainCover).
     */
    private var plainCoverView: View? = null
    private var drivingSeenAt = 0L
    private fun plainCover(drivingNow: Boolean, parkedNow: Boolean, reverse: Boolean) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (drivingNow) drivingSeenAt = now
        val confirm = org.oceanlive.nova.car.DriveConfirm
        val covers = org.oceanlive.nova.SafeStart.paused && !coastChosen && !DriveOverlay.showing
        val want = covers && confirm.plainCover(
            wanted = confirm.coverVideo(drivingNow, lastPkg, DriveOverlay.showing, reverse), up = plainCoverView != null,
            blocked = confirm.blockedWhileDriving(lastPkg, org.oceanlive.nova.car.AppKinds.cache, org.oceanlive.nova.car.Driving.updaterWhileDriving),
            parked = parkedNow, reverse = reverse, sinceDrivingMs = now - drivingSeenAt)
        val wm = getSystemService(WindowManager::class.java) ?: return
        val up = plainCoverView
        if (!want) {
            if (up != null) { runCatching { wm.removeView(up) }; plainCoverView = null }
            return
        }
        if (up != null) return
        val v = TextView(this).apply {
            text = org.oceanlive.nova.ui.Lang.t("Covered while driving")
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(0xFFB0B0B0.toInt()); setBackgroundColor(0xFF000000.toInt())
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.OPAQUE)
        runCatching { wm.addView(v, lp) }.onSuccess {
            plainCoverView = v
            DriveLog.add("-> driving with $lastPkg in front: covered (safe start: a plain view)")
            raiseButtons()
        }
    }

    /** The class of the last window Fisker's app showed (FiskerCameraTap: its home screen, or something else). */
    @Volatile private var fiskerWindowCls: String? = null

    /** Where Driftwood's floating buttons are on screen (FiskerCameraTap: their windows don't count as covering). */
    private fun buttonBoxes(): List<FiskerCameraTap.Box> = buttons.filter { it.isAttachedToWindow }.map { v ->
        val at = IntArray(2).also { v.getLocationOnScreen(it) }
        FiskerCameraTap.Box(at[0], at[1], at[0] + v.width, at[1] + v.height)
    }

    /** The main screen's (display 0) real size in px, or null. */
    private fun mainSize(): Pair<Int, Int>? = runCatching {
        val p = android.graphics.Point()
        @Suppress("DEPRECATION") getSystemService(WindowManager::class.java)!!.defaultDisplay.getRealSize(p)
        p.x to p.y
    }.getOrNull()?.takeIf { it.first > 0 && it.second > 0 }

    /**
     * For a tap Driftwood makes on Fisker's screen at [x], [y] (FiskerCameraTap.kt): the floating buttons over that spot
     * stop taking touches and hide. Returns what puts them back (safe to call more than once).
     */
    private fun hideButtonsAt(x: Int, y: Int): () -> Unit {
        val wm = getSystemService(WindowManager::class.java) ?: return {}
        val margin = (FiskerCameraTap.BUTTON_MARGIN * resources.displayMetrics.widthPixels / FiskerCameraTap.REF_W.toFloat()).toInt()
        val hidden = buttons.filter { v ->
            val lp = v.layoutParams as? WindowManager.LayoutParams ?: return@filter false
            val at = IntArray(2).also { if (v.isAttachedToWindow) v.getLocationOnScreen(it) else { it[0] = lp.x; it[1] = lp.y } }
            FiskerCameraTap.covers(at[0], at[1], v.width.takeIf { it > 0 } ?: size, v.height.takeIf { it > 0 } ?: size, x, y, margin)
        }
        offSpot = hidden
        settle()
        hidden.forEach { v ->
            val lp = v.layoutParams as WindowManager.LayoutParams
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            runCatching { wm.updateViewLayout(v, lp) }
        }
        if (hidden.isNotEmpty()) DriveLog.add("floating buttons off the spot for a tap: ${hidden.size}")
        var back = false
        return {
            if (!back) {
                back = true
                offSpot = emptyList()
                settle()
                hidden.forEach { v ->
                    val lp = v.layoutParams as? WindowManager.LayoutParams
                    if (lp != null) lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                    if (lp != null && v.isAttachedToWindow) runCatching { wm.updateViewLayout(v, lp) }
                }
            }
        }
    }

    /** Puts the floating buttons, and the CoastPlay update notice, back above the Drive overlay (and camping mode's windows above them). */
    private fun raiseButtons(call: Boolean = true) {
        endHints()                                                // another window came up over the words
        val wm = getSystemService(WindowManager::class.java) ?: return
        if (call) org.oceanlive.nova.ui.CallWindow.again()       // a phone call lies over Driftwood's window, under the buttons
        buttons.forEach { v -> if (v.parent != null) runCatching { wm.removeView(v) } }
        finger = false                                            // a touch doesn't go on in a window that was taken down
        raiseTries = 0
        addMissing()
    }

    /**
     * Adds every floating button that isn't up. One that Android refuses is tried again each second,
     * up to [RAISE_TRIES] times: without its Back and Home the head unit has no way back.
     */
    private fun addMissing() {
        main.removeCallbacks(addAgain)
        if (destroyed) return
        val wm = getSystemService(WindowManager::class.java) ?: return
        var failed: Throwable? = null; var added = false
        for (v in buttons) if (v.parent == null) runCatching { wm.addView(v, v.layoutParams) }.onSuccess { added = true }.onFailure { failed = it }
        // above the buttons, also when one was only put back by a later try; a try that adds nothing leaves them (they'd flicker)
        if (added || raiseTries == 0) { CampingWindows.again(); CameraCrossRunner.again(); watchTouches(raise = true) }   // (the watcher hears only what is under it)
        val e = failed ?: run { if (raiseTries > 0) DriveLog.add("floating buttons: back up"); return }
        if (raiseTries == 0) DriveLog.add("floating buttons: couldn't be put back (${e.javaClass.simpleName}), trying again")
        if (raiseTries++ < RAISE_TRIES) main.postDelayed(addAgain, 1_000) else DriveLog.add("floating buttons: gave up putting them back")
    }
    private val addAgain = Runnable { addMissing() }
    private var raiseTries = 0

    override fun onInterrupt() {}

    companion object {
        const val FISKER = "com.tomtom.ivi.fisker.product.fiskerapp"
        const val FISKER_MISSING = "Fisker's screen isn't on this car"
        /** This service has run long enough, once in this process, for what is set for a car start (it waits for the gear, and for Fisker's app). */
        private var startOver = false
        private const val START_OVER_MS = 2 * 60_000L

        /** Whether Fisker's own app can be opened (its launcher not hidden or removed). */
        fun fiskerOpenable(c: android.content.Context): Boolean =
            runCatching { c.packageManager.getLaunchIntentForPackage(FISKER) != null }.getOrDefault(false)
        /** Whether CoastPlay is chosen with the swap button or showing its drive window (false without the service). */
        fun isRunning(): Boolean = running?.get() != null
        /** The running service, for windows above the floating Driftwood (CampingWindows.kt); null: not running. */
        internal fun overlayService(): BackButtonService? = running?.get()?.takeIf { !it.destroyed }
        fun coastActive(): Boolean = running?.get()?.let { it.coastChosen || it.coastShowing } ?: false
        /** The app last seen in front (null until this service has seen one), for the updater. */
        @Volatile var frontPackage: String? = null
            set(v) { field = v; frontIs(v) }
        /** When [frontApp] or [coastUp] last changed (since boot). */
        @Volatile var frontAtMs = 0L
            private set
        private fun frontIs(v: String?) { if (v != frontState.value) frontAtMs = android.os.SystemClock.elapsedRealtime(); frontState.value = v }
        private val frontState = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
        /**
         * [frontPackage] as it changes (at first what [lookForFront] found), null while this service doesn't run (nobody says
         * then), and whether CoastPlay's drive window is up: who has the car's keys now (CarKeyLogReader).
         */
        val frontApp: kotlinx.coroutines.flow.StateFlow<String?> get() = frontState
        private val coastUpState = kotlinx.coroutines.flow.MutableStateFlow(false)
        val coastUp: kotlinx.coroutines.flow.StateFlow<Boolean> get() = coastUpState
        /** Saved app last in front: an update restarts Nova's process, and UpdatedReceiver still needs to know. */
        const val LAST_FRONT = "lastFront"
        fun lastFront(context: android.content.Context): String? = frontPackage
            ?: context.getSharedPreferences("back_button", android.content.Context.MODE_PRIVATE).getString(LAST_FRONT, null)
        /** The floating buttons' saved anchor (FloatingGroup.Anchor.encode). */
        const val ANCHOR = "floatAnchor"

        /** Settings' "Reset floating buttons position": back to the driver's edge, middle; old per-button spots go too. */
        fun resetFloatingPosition(context: android.content.Context) {
            val e = context.getSharedPreferences("back_button", android.content.Context.MODE_PRIVATE).edit().remove(ANCHOR)
            for (tag in FloatingGroup.ORDER) for (axis in listOf("x", "y")) { e.remove("$tag$axis"); e.remove("$tag${axis}_land") }
            e.apply()
            val s = running?.get() ?: return
            s.main.post { if (!s.destroyed) s.placeGroup() }
        }

        /** A driver profile put another anchor in place (profile/Profiles.kt): the group moves to it. */
        fun floatingAnchorChanged() {
            val s = running?.get() ?: return
            s.main.post { if (!s.destroyed) s.placeGroup() }
        }

        private const val SWAP_TO_COAST = "⇄"
        private const val SWAP_TO_NOVA = "N"
        /** How long CoastPlay may take to answer a SHOW before Nova's own window covers the driving lock. */
        private const val COVER_AFTER_MS = 1_000L
        private const val ALWAYS_RETRY_MS = 30_000L
        /** [stepAsideFor]: the first look, the time between two, and for how long (a car that just started is slow). */
        private const val COAST_FIRST_MS = 250L
        private const val COAST_LOOK_MS = 80L
        private const val COAST_LOOKS_MS = 8_000L
        /** How long Nova's window stays off a question of Android's Settings (a pairing code), if its end isn't seen. */
        private const val SETTINGS_ASKS_MS = 30_000L
        /** How long an opening of Nova on purpose counts (a cold start of its screen takes several seconds here). */
        private const val NOVA_ASKED_MS = 20_000L
        private const val RAISE_TRIES = 30
        /** How old the car's word on its cameras may be for [hintsLook]. */
        private const val HINTS_VIEW_MS = 2_500L
        /** The running service, to restyle its buttons when the look changes. */
        @Volatile private var running: java.lang.ref.WeakReference<BackButtonService>? = null

        /**
         * Fisker's screen to the front on purpose (pairing a phone: only Fisker's app can confirm the code), so Nova
         * doesn't take over again when Fisker's home appears. False when the service isn't running, or Fisker's launcher is
         * hidden or gone. [askedBy]: the CoastPlay build that asked (UpdateBridge), see [openFisker].
         */
        fun showFisker(askedBy: String? = null): Boolean =
            running?.get()?.takeIf { fiskerOpenable(it) }?.let { s -> s.main.post { s.openFisker(askedBy) }; true } ?: false

        /**
         * CoastPlay's own "back to Nova" (UpdateBridge, which checked that it is CoastPlay): the swap button's way.
         * False when the service isn't running or CoastPlay isn't the chosen app.
         */
        fun novaFromCoastPlay(): Boolean = running?.get()?.takeIf { it.onCoast() }?.let { s ->
            s.main.post { if (!s.destroyed && s.onCoast()) s.novaFromCoast() }; true } ?: false

        /**
         * Nova back in front of whatever is there, as a tap on the swap button does it. Outside Park when Nova's window can't
         * come up ("Use Driftwood while driving" off, a safe start), nothing (CoastPlaySwap.novaCanShow): CoastPlay's window
         * would only make way for the car's lock. In Reverse, once out of it. False when the service isn't running.
         */
        fun backToNova(): Boolean = running?.get()?.let { s ->
            s.main.post {
                if (s.destroyed) return@post
                if (s.reversing()) s.askedInReverse = CoastPlaySwap.Front.NOVA    // also when Nova's window can't come up: as an app, if Park follows
                if (CoastPlaySwap.novaCanShow(s.onlyWindowsShow(), DriveOverlay.enabled(s), org.oceanlive.nova.SafeStart.paused))
                    s.novaFromCoast()
            }
            true
        } ?: false

        /**
         * CoastPlay ([pkg]) opened from inside Nova: the swap button's way (an app in Park, its drive window while
         * driving). False when the service isn't running.
         */
        fun openCoastPlay(pkg: String, unreadAsPark: Boolean = false): Boolean = running?.get()?.let { s ->
            s.main.post { if (!s.destroyed && !s.carsCamera()) { s.coastPkg = pkg; s.openCoastPlay(unreadAsPark, fromPage = true) } }; true } ?: false

        /** What stands between a tap on the Stock menu's CoastPlay key and CoastPlay, a moment after it (CoastPlaySwap.whyNotUp). */
        fun coastState(): CoastPlaySwap.KeyState {
            val v = org.oceanlive.nova.Hub.state.value.vehicle
            val s = running?.get()?.takeIf { !it.destroyed }
            return CoastPlaySwap.KeyState(
                gearRead = org.oceanlive.nova.car.Driving.gearRead(v), reverse = org.oceanlive.nova.car.Driving.reversing(v),
                windowsOnly = s?.windowOnly() ?: org.oceanlive.nova.car.Driving.knownDriving(v), showing = s?.coastShowing == true,
                canDrive = s?.coastCanDrive() != false, noPhone = s?.driveWindow?.declined == true,
                // (declined, it is asked again every few seconds: the phone is what is missing then, not the answer)
                pending = s != null && s.showPending != 0 && !s.driveWindow.declined, floating = DriveOverlay.showing)
        }
        /** When a screen of CoastPlay's last came to the front (elapsedRealtime; 0: not since this start). */
        @Volatile private var coastSeenAt = 0L
        /** Whether one did after [since]; without the service, which sees it: null. */
        fun coastCame(since: Long): Boolean? = if (isRunning()) coastSeenAt > since else null

        /** CoastPlay just got a window in Driftwood's screen: a choice from before must not open its driving window over it. */
        internal fun panelTaken() {
            running?.get()?.let { s -> s.main.post { if (!s.destroyed && s.coastChosen && !s.coastShowing && s.panelHolds()) s.leaveCoastPlay() } }
        }

        /** Whose window has the driver's touches now, Android's own included; null: not known. Off the main thread: the app in front answers, as slowly as it is. */
        @Suppress("DEPRECATION")
        internal fun usedPackage(): String? = running?.get()?.takeIf { !it.destroyed }?.let { s ->
            runCatching { s.rootInActiveWindow?.let { root -> root.packageName?.toString().also { root.recycle() } } }.getOrNull()
        }

        /** Driftwood's own screen is what is seen, with CoastPlay in its window, whichever of the two was touched last (main thread). */
        internal fun panelInView(): Boolean = running?.get()?.let { !it.destroyed && it.panelHolds() && it.ownInFront() } ?: false

        /** Whether an app's screen can be seen now: the car's lock isn't up and it isn't in Reverse. */
        internal fun appsShow(): Boolean = running?.get()?.let { !it.destroyed && !it.lockUp && !it.reversing() } ?: false

        /** The driver hid CoastPlay's window: it doesn't come back by itself. */
        internal fun panelDismissed() { running?.get()?.let { s -> s.main.post { s.forgetPanel() } } }

        /** The floating CoastPlay button, where Driftwood's own window for it can't open after all. */
        internal fun openCoastPlayWhole() { running?.get()?.let { s -> s.main.post { if (!s.destroyed) s.openCoastPlay() } } }

        internal fun panelChanged() {
            running?.get()?.let { service ->
                service.main.post { if (!service.destroyed) service.swapLabel() }
            }
        }

        /** CoastPlay was turned off or on (CoastPlayOff): its swap button goes or comes at once. */
        fun coastPlayChanged() { running?.get()?.let { s -> s.main.post { if (!s.destroyed) { s.coastCache = null; s.canDriveCache.clear(); s.genuineCache.clear(); s.refreshSwapButton() } } } }
        /** The CoastPlay update notice (once per lock event). False when the service isn't running. */
        fun coastUpdateNotice(): Boolean = running?.get()?.let { s -> s.main.post { if (!s.destroyed) s.showCoastNotice() }; true } ?: false

        /**
         * The dock strip's Climate and Defrost (ui/DockStrip.kt): Fisker's app to the front, as the long press does;
         * in Park Driftwood then taps Fisker's Climate button once (FiskerClimateOpen.kt). Not in Park it taps nothing
         * and the driver taps Climate. False when the service isn't running.
         */
        fun openFiskerClimate(): Boolean = running?.get()?.takeIf { fiskerOpenable(it) }?.let { s ->
            s.main.post { if (!s.destroyed) { if (!s.parked() || !FiskerClimateOpen.run(s) { s.openFisker() }) s.openFisker() } }; true } ?: false

        /**
         * The dock strip's FiPilot shortcut: Fisker's FiPilot page at Speed Limit Assistance (FiPilotShortcut.kt), in any
         * gear but Reverse. Driftwood never taps the switch. False when the service isn't running or the car is in Reverse.
         */
        fun openFiPilot(): Boolean = running?.get()?.takeIf { fiskerOpenable(it) }?.let { s ->
            if (s.reversing()) false else { s.main.post { if (!s.destroyed && !s.reversing()) FiPilotShortcut.run(s, asked = true) { s.openFisker() } }; true }
        } ?: false

        /**
         * The dock strip's Surround view and 3D view: Fisker's app to the front (as the long press does, so Driftwood
         * stays out of its way) and, in Park, one tap on that button of Fisker's home screen (FiskerCameraTap.kt).
         * Returns why it didn't start (shown to the owner), or null.
         */
        fun openFiskerCamera(t: FiskerCameraTap.Target): String? {
            val s = running?.get()?.takeIf { !it.destroyed } ?: return "Turn on the Driftwood back button first"
            if (!s.parked()) return "Park only"
            if (!fiskerOpenable(s)) return FISKER_MISSING
            val (w, h) = s.mainSize() ?: return "Fisker's ${t.what} button isn't known on this screen"
            FiskerCameraTap.refusal(w, h, t)?.let { return it }
            fun start() = !s.destroyed && s.parked() && FiskerCameraTap.run(s, t, w, h, open = { s.openFisker() },
                hide = { x, y -> s.hideButtonsAt(x, y) }, fiskerClass = { s.fiskerWindowCls }, mine = { s.buttonBoxes() })
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
                return if (start()) null else "Fisker's ${t.what} didn't start (Park only, or Driftwood is busy in Fisker's app)"
            s.main.post {
                if (!start()) {
                    DriveLog.add("dock ${t.what}: didn't start (not in Park, or busy)")
                    org.oceanlive.nova.message.Messages.show(s, "Fisker's ${t.what} didn't start", org.oceanlive.nova.message.MessageIcon.CAMERA)
                }
            }
            return null
        }

        /** Nova back to the front by itself (the phone is paired, the car's start is done). */
        fun showNova(reason: String): Boolean = running?.get()?.let { s -> s.main.post { s.openNova(reason, auto = true) }; true } ?: false

        /**
         * Nova to the front from the quick settings sheet over another app: the app in Park (or with the gear unknown),
         * its drive overlay while driving is known (the car's lock covers apps then; never over the camera), but not over a CoastPlay
         * that stands in Driftwood's own screen: that screen is there, in Reverse too, under the camera. Otherwise in Reverse nothing comes up over the camera, also standing still: [showOverlay] waits until it is out of it.
         */
        fun showNovaAnywhere(reason: String): Boolean = running?.get()?.let { s ->
            s.main.post { if (!s.destroyed) { if (s.reversing()) { if (!s.panelKeeps()) s.showOverlay() } else if (s.drivingKnown() && !s.panelHolds()) s.showOverlay() else s.openNova(reason) } }; true } ?: false

        /** Safe start ended (the home screen's Resume, CrashGuard.kt): the voice panel and quick settings strip come back. */
        fun resumeAfterSafeStart() {
            val s = running?.get() ?: return
            s.main.post {
                if (s.destroyed) return@post
                runCatching { org.oceanlive.nova.ui.VoiceOverlayWindow.install(s) }
                runCatching { org.oceanlive.nova.ui.CallWindow.install(s) }
                runCatching { QuickStrip.install(s) }
                s.overlayFailed = null; s.alwaysRetryAt = 0L
            }
        }

        private const val SAFE_START = "safe start"

        /** Whether the car's driving lock is in front (the quick settings strip stays off over it: QuickStrip.kt). */
        fun lockShowing(): Boolean = running?.get()?.let { s -> !s.destroyed && s.lockUp } ?: false

        /** The lock came up just now: the car is leaving Park, though the gear may still read P. */
        fun lockJustCame(): Boolean = running?.get()?.let { s -> !s.destroyed && s.lockUp && android.os.SystemClock.elapsedRealtime() - s.lockUpAt < LOCK_NEW_MS } ?: false
        private const val LOCK_NEW_MS = 4_000L

        /** Whether a floating button leads back from the full-screen CoastPlay: Home, or the swap button. One that hid itself counts while the next touch is heard of and brings it back. */
        internal fun buttonsLeadBack(): Boolean = running?.get()?.let { s ->
            !s.destroyed && s.buttons.any { it.isAttachedToWindow && (it.visibility == View.VISIBLE || s.watcher.parent != null) && ButtonsHide.leadsBack(it.tag as? String ?: "", ButtonsHide.after, leftOut = s.oops != null && it.tag in FloatingGroup.LEFT_OUT) } } ?: false

        /** The voice panel's window was just added: the floating buttons go back on top, so the mic's tap still finishes. */
        fun raiseFloating() {
            val s = running?.get() ?: return
            s.main.post { if (!s.destroyed) s.raiseButtons() }
        }

        /** A phone call's window was just added: only the buttons go back over it. */
        fun raiseOverCall() {
            val s = running?.get() ?: return
            s.main.post { if (!s.destroyed) s.raiseButtons(call = false) }
        }

        /** Settings' "Floating buttons" was changed: they show, and the new time starts. */
        fun hideAfterChanged() {
            val s = running?.get() ?: return
            s.main.post { if (!s.destroyed) s.touched() }
        }

        /** Whether the floating mic button is there, up or hidden until a touch (then Nova's top bar leaves its own mic out). */
        fun micFloating(): Boolean = ButtonsHide.after != ButtonsHide.OFF && running?.get()?.let { s -> !s.destroyed && s.buttons.any { it.tag == "mic_" } } ?: false

        /** Voice commands were switched on or off (Settings, Voice): the mic button follows. */
        fun refreshVoice() {
            val s = running?.get() ?: return
            s.main.post { if (!s.destroyed) s.refreshMicButton() }
        }

        /** Redraws the floating buttons in the current look (Settings, Theme; Night Sky's accent each quarter hour). */
        fun restyle() {
            val s = running?.get() ?: return
            s.main.post {
                s.buttons.forEach { v -> (v as? TextView)?.let { s.style(it, it.width.takeIf { w -> w > 0 } ?: (64 * s.resources.displayMetrics.density).toInt()) } }
                if (!s.destroyed) { s.swapLabel(); s.hints?.invalidate() }      // the icon in the look's shape
            }
        }

        /** Help's button: what the floating buttons do, a word beside each. In Park only. Returns why not (shown to the owner), or null. */
        fun explainButtons(): String? {
            val s = running?.get()?.takeIf { !it.destroyed } ?: return "Turn on the Driftwood back button first"
            if (ButtonsHide.after == ButtonsHide.OFF) return "Floating buttons are off"
            if (!s.parked()) return "Park only"
            if (!ButtonHints.clear(s.hintsLook())) return "Not now, try again in a moment"
            s.touched()
            s.main.postDelayed({ if (!s.destroyed && ButtonHints.clear(s.hintsLook())) s.showHints() }, 150)      // hidden ones are up by then
            return null
        }
    }

    override fun onDestroy() {
        snapAnim?.cancel(); snapAnim = null
        endHints()
        if (running?.get() === this) { running = null; frontIs(null) }
        DriveSide.onChange = null
        main.removeCallbacks(watchPark)
        main.removeCallbacks(rotationWatch)
        main.removeCallbacks(alwaysWatch)
        looker.shutdown()
        main.removeCallbacks(lockSettled)
        DriveOverlay.needsActivity = null
        DriveOverlay.needsPanel = null
        ProjectionKeys.onOwnerBack = null
        runCatching { ProjectionKeys.stop(this) }
        destroyed = true
        ClimateAutoOnStart.detach(this)
        main.removeCallbacksAndMessages(null)                     // this service's own timers only (its own Handler)
        runCatching { unregisterReceiver(packages) }; runCatching { unregisterReceiver(fromCoastPlay) }
        runCatching { contentResolver.unregisterContentObserver(imeObserver) }
        // CoastPlay's window never outlives this service; the choice is kept and restored when it starts again
        if (coastShowing || showSent || showPending != 0) sendHide()
        coastShowing = false; showPending = 0
        DriveOverlay.hide(this)
        org.oceanlive.nova.ui.VoiceOverlayWindow.uninstall()
        org.oceanlive.nova.ui.CallWindow.uninstall()
        QuickStrip.uninstall()
        ChargeCard.uninstall()
        org.oceanlive.nova.voice.WakeListener.stop()
        val wm = getSystemService(WindowManager::class.java)
        buttons.forEach { b -> runCatching { wm?.removeView(b) } }
        buttons.clear()
        watchTouches()
        plainCoverView?.let { runCatching { wm?.removeView(it) } }; plainCoverView = null
        CampingWindows.again()                                    // camping mode's windows go on without this service
        CameraCrossRunner.again()
        super.onDestroy()
    }
}

/** See [BackButtonService]'s buttons: [v]'s sign and line in the current look's shape, dark in a light look and white in a dark one, and clear inside. */
internal fun styleFloatingButton(v: TextView, size: Int) {
    val look = org.oceanlive.nova.ui.Themes.current
    v.setTextColor(LookDrawables.signs(look).sign)
    v.background = LookDrawables.ring(look, v.resources.displayMetrics.density, size)
}

/** Pure: a floating button's spot moved so the whole [size] button is on a [w] x [h] screen. */
internal fun clampSpot(x: Int, y: Int, size: Int, w: Int, h: Int): Pair<Int, Int> =
    FloatingGroup.clampGroup(x, y, size, size, w, h)

/** A floating button's sign with its thin rim under it (LookDrawables.signs), as the mic has. */
internal class FloatingSign(context: android.content.Context) : TextView(context) {
    override fun onDraw(canvas: android.graphics.Canvas) {
        val p = paint                                              // (setTextColor in a draw would ask for the next one)
        p.style = android.graphics.Paint.Style.STROKE; p.strokeJoin = android.graphics.Paint.Join.ROUND
        p.strokeWidth = 3.2f * resources.displayMetrics.density
        p.colorFilter = android.graphics.PorterDuffColorFilter(LookDrawables.signs(org.oceanlive.nova.ui.Themes.current).rim, android.graphics.PorterDuff.Mode.SRC_IN)
        super.onDraw(canvas)
        // a little stronger than the font's, or its rim alone would look like a sign of its own (a « of ‹)
        p.style = android.graphics.Paint.Style.FILL_AND_STROKE; p.strokeWidth = .9f * resources.displayMetrics.density; p.colorFilter = null
        super.onDraw(canvas)
    }
}

/**
 * The mic on the floating voice button, in the look's colour for the signs with their rim, read
 * at each draw so a new look (restyle) applies at once.
 */
internal class MicDrawable(private val density: Float) : android.graphics.drawable.Drawable() {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeCap = android.graphics.Paint.Cap.ROUND
    }
    private val oval = android.graphics.RectF()

    override fun draw(canvas: android.graphics.Canvas) {
        val b = bounds
        val u = minOf(b.width(), b.height()) / 24f * 0.62f            // a 24-unit icon, about 60 % of the button
        val cx = b.exactCenterX(); val top = b.exactCenterY() - 12f * u
        val line = maxOf(2f * density, 2f * u)
        val c = LookDrawables.signs(org.oceanlive.nova.ui.Themes.current)
        paint.color = c.rim; paint.strokeWidth = line + 2.5f * density; mic(canvas, cx, top, u)
        paint.color = c.sign; paint.strokeWidth = line; mic(canvas, cx, top, u)
    }

    private fun mic(canvas: android.graphics.Canvas, cx: Float, top: Float, u: Float) {
        // the capsule
        oval.set(cx - 3.5f * u, top + 2f * u, cx + 3.5f * u, top + 15f * u)
        canvas.drawRoundRect(oval, 3.5f * u, 3.5f * u, paint)
        // the holder: a U around the lower half
        oval.set(cx - 7f * u, top + 4f * u, cx + 7f * u, top + 18f * u)
        canvas.drawArc(oval, 0f, 180f, false, paint)
        // the stem and the foot
        canvas.drawLine(cx, top + 18f * u, cx, top + 22f * u, paint)
        canvas.drawLine(cx - 4f * u, top + 22f * u, cx + 4f * u, top + 22f * u, paint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}
